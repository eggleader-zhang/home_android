package com.eggleader.home.data

import android.content.Context
import android.os.Build
import com.eggleader.home.model.*
import com.eggleader.home.network.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface Gate {
    data object Checking : Gate

    data class Locked(val reason: String) : Gate

    data class SignedOut(val reason: String = "") : Gate

    class Open(val repository: Repository) : Gate
}

class Sessions(
    context: Context,
    private val connect: (String) -> Transport = { Transport(it) },
    private val onClosed: (String) -> Unit = {},
) {
    private val app = context.applicationContext
    private val vault = Vault(app)
    private val database by lazy { LocalStore.open(app) }
    private val records by lazy { database.records() }
    private val lifecycle = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val state = MutableStateFlow<Gate>(Gate.Checking)
    val gate = state.asStateFlow()
    val preferences = Preferences(app)
    val current
        get() = (gate.value as? Gate.Open)?.repository

    suspend fun login(url: String, user: String, password: String, factor: String): Boolean =
        withContext(Dispatchers.IO) {
            lifecycle.withLock {
                check(state.value is Gate.SignedOut)
                val client = connect(url)
                val capability = client.capabilities()
                val key =
                    client.login(
                        capability != null,
                        app.installation(),
                        Build.MODEL,
                        user,
                        password,
                        factor,
                    ) ?: return@withLock false
                try {
                    if (key.mobile != (capability != null)) throw Fault(0, "登录协议与服务能力不符")
                    val account = HomeApi(client) { key.access }.account()
                    preferences.set("origin", client.origin)
                    val auth =
                        Identity(
                            client,
                            key,
                            account.id,
                            capability == true,
                            UUID.randomUUID().toString(),
                        )
                    auth.store()
                    publish(auth, account)
                    true
                } catch (e: Exception) {
                    client.clear()
                    throw e
                }
            }
        }

    // Used by the UI, push receiver and WorkManager. A cold process must validate before
    // publishing.
    suspend fun restore(): Repository? =
        withContext(Dispatchers.IO) {
            lifecycle.withLock {
                if (state.value is Gate.Open || state.value is Gate.SignedOut)
                    return@withLock current
                var pinned = ""
                val auth =
                    try {
                        val value =
                            vault.load()
                                ?: run {
                                    state.value = Gate.SignedOut()
                                    return@withLock null
                                }
                        pinned = value.optString("instance", "")
                        if (value.optBoolean("rotating")) throw Fault(401, "登录更新被中断")
                        Identity(
                            connect(value.getString("origin")),
                            SessionKey.from(value),
                            value.getLong("user"),
                            value.getBoolean("push"),
                            value.getString("generation"),
                        )
                    } catch (e: Exception) {
                        forget("请重新登录")
                        return@withLock null
                    }
                try {
                    auth.client.capabilities()
                    if (pinned.isNotBlank() && pinned != auth.client.instance)
                        throw Fault(0, "家庭实例的签名已变化，核实地址后请重新登录")
                    val account = auth.api.account()
                    if (pinned.isBlank()) auth.store()
                    if (account.id != auth.uid) throw Fault(401, "账号已变更")
                    publish(auth, account)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    auth.client.clear()
                    if (e is Fault && e.status in setOf(401, 403)) forget("登录已过期，请重新登录")
                    else state.value = Gate.Locked(e.friendly())
                }
                current
            }
        }

    private inner class Identity(
        val client: Transport,
        @Volatile var key: SessionKey,
        val uid: Long,
        val push: Boolean,
        val generation: String,
    ) {
        private val lock = Mutex()
        @Volatile private var closed = false

        fun store(rotating: Boolean = false) =
            vault.save(
                key.encode()
                    .put("origin", client.origin)
                    .put("instance", client.instance.takeUnless { it == client.origin } ?: "")
                    .put("user", uid)
                    .put("push", push)
                    .put("generation", generation)
                    .put("rotating", rotating)
            )

        init {
            if (key.mobile) client.renew = { failed -> access(failed) }
        }

        val api = HomeApi(client) { access() }

        private suspend fun access(failed: String? = null): String =
            withContext(Dispatchers.IO) {
                lock.withLock {
                    if (closed) throw CancellationException("会话已关闭")
                    if (
                        key.mobile &&
                            (key.access == failed ||
                                key.expiresAt <= System.currentTimeMillis() / 1000 + 60)
                    ) {
                        if (
                            app.getSystemService(android.net.ConnectivityManager::class.java)
                                .activeNetwork == null
                        )
                            throw java.io.IOException("无可用网络")
                        // An interrupted refresh may already have consumed its secret. Never
                        // replay it.
                        withContext(NonCancellable) {
                            try {
                                store(rotating = true)
                                val next = client.refresh(key.refresh)
                                require(next.sid == key.sid && next.refresh.isNotBlank())
                                key = next
                                store()
                            } catch (e: Exception) {
                                closed = true
                                scope.launch { expire(this@Identity) }
                                throw Fault(401, "登录已过期，请重新登录")
                            }
                        }
                    }
                    key.access
                }
            }

        suspend fun stop() = lock.withLock {
            closed = true
            client.denied = null
            client.renew = null
            client.clear()
        }
    }

    private var identity: Identity? = null

    private fun publish(auth: Identity, account: Account) {
        identity = auth
        val repo =
            Repository(
                account,
                auth.api,
                auth.key.sid,
                app.installation(),
                auth.push,
                auth.generation,
                records,
                database.layers(),
            )
        auth.client.denied = { token, status ->
            if (auth.key.access == token && current === repo)
                scope.launch {
                    if (status == 401) expire(auth, token) else verify(repo, forbidden = true)
                }
        }
        state.value = Gate.Open(repo)
    }

    private suspend fun expire(auth: Identity, token: String? = null) = lifecycle.withLock {
        if (identity === auth && (token == null || token == auth.key.access)) forget("登录已过期，请重新登录")
    }

    suspend fun verify(repo: Repository, forbidden: Boolean = false) =
        withContext(Dispatchers.IO) {
            if (current !== repo || !repo.verifying.tryLock()) return@withContext
            try {
                val account = repo.api.account()
                lifecycle.withLock {
                    if (current !== repo) return@withLock
                    if (account.id != repo.account.id) return@withLock forget("账号已更改，请重新登录")
                    if (account.permissions != repo.account.permissions) {
                        state.value = Gate.Checking
                        repo.close()
                        records.clear()
                        onClosed(repo.sid)
                        publish(requireNotNull(identity), account)
                    } else {
                        repo.account = account
                        repo.offline.value = false
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                repo.offline.value = true
                if (forbidden || e is Fault && e.status in setOf(401, 403))
                    lifecycle.withLock {
                        if (current === repo) forget("权限已变化，请重新登录")
                    }
            } finally {
                repo.verifying.unlock()
            }
        }

    /** Keep the last ownership check and a local side effect atomic with logout. */
    suspend fun ifCurrent(repo: Repository, block: () -> Unit) = lifecycle.withLock {
        if (current === repo) block()
    }

    suspend fun logout() =
        withContext(NonCancellable + Dispatchers.IO) {
            lifecycle.withLock {
                val repo = current
                val auth = identity
                val sid = repo?.sid.orEmpty()
                forget("", ready = false)
                val revoked =
                    if (sid.isEmpty() || auth == null) true
                    else
                        runCatching {
                            withTimeout(5000) {
                                HomeApi(auth.client) { auth.key.access }.revoke(sid)
                            }
                        }
                            .isSuccess
                state.value = Gate.SignedOut(if (revoked) "" else "本机已退出。远端撤销未确认，请从其他设备检查。")
            }
        }

    private suspend fun forget(reason: String, ready: Boolean = true) =
        withContext(NonCancellable) {
            val repo = current
            state.value = Gate.Checking
            identity?.stop()
            identity = null
            repo?.close()
            runCatching { vault.clear() }
            runCatching {
                records.clear()
                records.reset()
                database.layers().clear()
            }
            onClosed(repo?.sid.orEmpty())
            if (ready) state.value = Gate.SignedOut(reason)
        }
}
