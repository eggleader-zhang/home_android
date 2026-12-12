package com.eggleader.home.network

import com.eggleader.home.model.*
import java.security.*
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import retrofit2.Retrofit

internal fun verifiedProof(
    envelope: JSONObject,
    publicKey: String,
    instance: String,
    expectedOrigin: String,
    kind: String,
    now: Long,
    nonce: String? = null,
): JSONObject {
    val decoder = Base64.getDecoder()
    val key = decoder.decode(publicKey)
    require(
        MessageDigest.getInstance("SHA-256").digest(key).joinToString("") { "%02x".format(it) } ==
            instance
    )
    val bytes = decoder.decode(envelope.getString("payload"))
    require(bytes.size in 1..8192)
    val verifier = Signature.getInstance("SHA256withECDSA")
    verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key)))
    verifier.update(bytes)
    require(verifier.verify(decoder.decode(envelope.getString("signature"))))
    val data = JSONObject(String(bytes, Charsets.UTF_8))
    require(
        data.getString("kind") == kind &&
            data.getString("instance") == instance &&
            data.getString("origin") == expectedOrigin &&
            origin(expectedOrigin) == expectedOrigin
    )
    require(data.getLong("expires") - now in 1L..(if (kind == "routes") 960L else 60L))
    if (kind == "routes") require(data.getInt("version") == 1)
    else require(kind == "probe" && nonce != null && data.getString("nonce") == nonce)
    return data
}

class TrustedPaths
internal constructor(private val transport: Transport, private val auth: suspend () -> String) {
    private class Ticket(val host: String, val value: String, val expiry: Long)

    private val primary = transport.origin

    private fun now() = System.currentTimeMillis() / 1000

    private val state = MutableStateFlow(ConnectionState(primary, "使用登录地址"))
    val connection = state.asStateFlow()
    private val epoch = AtomicLong()
    private val lock = Mutex()
    @Volatile private var active: Ticket? = null
    private var reserve: Ticket? = null
    private var changed = 0L

    private fun publish(ticket: Ticket?, reason: String) {
        val address = ticket?.host ?: primary
        if (state.value.active != address) {
            changed = System.nanoTime()
            epoch.incrementAndGet()
        }
        active = ticket
        state.value = ConnectionState(address, reason, ticket != null, System.currentTimeMillis())
    }

    private suspend fun readOnly(host: String, path: String, ticket: Ticket? = null): JSONObject {
        require(host == origin(host))
        require(
            if (ticket == null) path.matches(Regex("probe[?]nonce=[0-9a-f]{32}"))
            else
                ticket.host == host &&
                    now() < ticket.expiry &&
                    path.matches(
                        Regex("read/(attention|ai-hub|downloads|sites-ops|media|docker|tasks)")
                    )
        )
        val api =
            Retrofit.Builder()
                .baseUrl("$host/api/v1/mobile/")
                .client(transport.anonymous)
                .build()
                .create(Routes::class.java)
        val res = api.read(path, ticket?.let { "Bearer ${it.value}" })
        if (!res.isSuccessful) {
            res.errorBody()?.close()
            throw Fault(res.code(), "备用入口不可用")
        }
        return requireNotNull(res.body()).use {
            require(it.contentType()?.subtype?.contains("json") == true)
            val json = JSONObject(it.string())
            require(json.getInt("code") == 0)
            json.getJSONObject("data")
        }
    }

    private suspend fun healthy(host: String): Boolean =
        try {
            repeat(2) {
                val nonce = UUID.randomUUID().toString().replace("-", "")
                val reply = readOnly(host, "probe?nonce=$nonce")
                verifiedProof(
                    reply,
                    transport.routeKey,
                    transport.instance,
                    host,
                    "probe",
                    now(),
                    nonce,
                )
                if (it == 0) delay(250)
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }

    suspend fun check(enabled: Boolean) = lock.withLock {
        if (!enabled || !transport.has("routes")) {
            reserve = null
            publish(null, "使用登录地址")
            return@withLock
        }
        try {
            val packet = transport.read("mobile/routes", auth()) as JSONObject
            val info =
                verifiedProof(
                    packet,
                    transport.routeKey,
                    transport.instance,
                    primary,
                    "routes",
                    now(),
                )
            val list = info.getJSONArray("origins")
            require(list.length() in 2..4)
            val hosts =
                (0 until list.length())
                    .map { list.getString(it).also { h -> require(origin(h) == h) } }
                    .distinct()
            require(primary in hosts)
            reserve = null
            val online = coroutineScope {
                hosts
                    .map { host -> async { host to healthy(host) } }
                    .awaitAll()
                    .filter { it.second }
                    .map { it.first }
            }
            val target = online.firstOrNull { it != primary }
            if (target == null || info.getLong("expires") <= now())
                return@withLock publish(null, "未发现可用的备用入口")
            val proof =
                transport.mutate(
                    "mobile/routes/tickets",
                    auth(),
                    "POST",
                    JSONObject().put("origin", target),
                ) as JSONObject
            val ticket = Ticket(target, proof.getString("ticket"), proof.getLong("expires"))
            require(proof.getString("origin") == target && ticket.expiry - now() in 1..330)
            reserve = ticket
            val stable = changed == 0L || System.nanoTime() - changed >= 30_000_000_000L
            val want =
                if (!stable && state.value.active in online) state.value.active else online.first()
            if (want == target) publish(ticket, "备用入口两次验证通过，仅用于首页只读摘要")
            else publish(null, "首选入口已验证，备用入口可用")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val old = reserve
            if (
                e is java.io.IOException &&
                    e !is javax.net.ssl.SSLException &&
                    old != null &&
                    old.expiry > now() &&
                    healthy(old.host)
            )
                publish(old, "登录地址暂不可用，短期票据仅供读取")
            else {
                reserve = null
                publish(null, "无法验证备用入口，已回到登录地址")
            }
        }
    }

    internal suspend fun summary(section: String): JSONObject {
        repeat(2) {
            val version = epoch.get()
            val ticket = active
            val data =
                if (ticket == null) transport.read("dashboard/$section", auth()) as JSONObject
                else
                    try {
                        readOnly(ticket.host, "read/$section", ticket)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        lock.withLock {
                            if (active === ticket) {
                                reserve = null
                                publish(null, "备用入口已失效，回到登录地址")
                            }
                        }
                        return@repeat
                    }
            if (version == epoch.get()) return data
        }
        throw Fault(0, "网络已切换，请刷新")
    }

    suspend fun clear() = lock.withLock {
        reserve = null
        publish(null, "已退出")
        epoch.incrementAndGet()
    }
}
