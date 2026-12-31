package com.eggleader.home.data

import com.eggleader.home.model.*
import com.eggleader.home.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

class CardStore
internal constructor(
    private val db: Layers,
    private val owner: String,
    private val api: HomeApi,
    private val check: () -> Unit,
) {
    private val local = MutableStateFlow(CardLayout.initial)
    private val remote = MutableStateFlow<CardLayout?>(null)
    val layout = local.asStateFlow()
    val conflict = remote.asStateFlow()
    private val lock = Mutex()
    private val domains = listOf("subscriptions", "downloads").associateWith { Mutex() }

    private fun now() = System.currentTimeMillis()

    private val cloud
        get() = api.transport.has("layout")

    private suspend fun keep(layout: CardLayout) {
        check()
        db.save(listOf(CachedValue(owner, "layout", "home", layout.toJson().toString(), now())))
        check()
        local.value = layout
        remote.value = null
    }

    suspend fun refresh() = lock.withLock {
        check()
        db.prune(now() - 7 * 86400000L)
        val saved = db.get(owner, "layout", "home")
        if (saved != null) local.value = JSONObject(saved.json).toLayout()
        if (cloud && !local.value.local) {
            val latest = api.sync.layout()
            if (latest.revision >= local.value.revision) keep(latest)
        }
    }

    suspend fun save(value: CardLayout, deviceOnly: Boolean = false): String = lock.withLock {
        check()
        val draft = value.normalize().copy(local = true)
        if (!deviceOnly && cloud) {
            try {
                keep(api.sync.save(draft))
                return@withLock "首页已同步"
            } catch (e: Fault) {
                if (e.status == 412) {
                    val other = api.sync.layout()
                    keep(draft)
                    remote.value = other
                    return@withLock "另一台设备更新了布局，请对比后选择"
                }
                if (e.status !in 500..599) throw e
            } catch (_: java.io.IOException) {
                /* Keep a draft, never retry PUT automatically. */
            }
        }
        keep(draft)
        "已保存到本机"
    }

    fun defer() {
        remote.value = null
    }

    suspend fun adopt() = lock.withLock { keep(requireNotNull(remote.value)) }

    suspend fun rows(domain: String): List<Row> {
        if (domain !in domains) return emptyList()
        check()
        val stamp = db.get(owner, domain, "@cursor") ?: return emptyList()
        if (now() - stamp.fetched !in 0..7 * 86400000L) return emptyList()
        return db.items(owner, domain).mapNotNull { row ->
            val data = JSONObject(row.json)
            if (domain == "subscriptions" && data.optString("detail").endsWith(" · archived"))
                return@mapNotNull null
            Row(
                row.item.toLong(),
                data.getString("title"),
                data.getString("status"),
                data.getString("detail"),
            )
        }
    }

    suspend fun sync(domain: String, force: Boolean = false) {
        if (!api.transport.has("changes")) return
        requireNotNull(domains[domain]).withLock {
            check()
            val last = db.get(owner, domain, "@cursor")
            if (!force && last != null && now() - last.fetched in 0..29_999) return@withLock
            var cursor = last?.json
            var reset = false
            do {
                val page =
                    try {
                        api.sync.changes(domain, cursor)
                    } catch (e: Fault) {
                        if (e.status in setOf(403, 410)) db.discard(owner, domain)
                        if (e.status != 410 || reset) throw e
                        reset = true
                        api.sync.changes(domain, null)
                    }
                val time = now()
                val deleted = page.entries.filter { it.deleted }.map { it.id.toString() }
                val values =
                    page.entries
                        .filterNot { it.deleted }
                        .map {
                            val row = requireNotNull(it.card)
                            val data =
                                JSONObject()
                                    .put("title", row.title)
                                    .put("status", row.status)
                                    .put("detail", row.detail)
                            CachedValue(owner, domain, row.id.toString(), data.toString(), time)
                        }
                check()
                require(!page.more || cursor != page.cursor)
                db.apply(owner, domain, values, deleted, page.cursor, time)
                cursor = page.cursor
            } while (page.more)
        }
    }

    suspend fun clear() {
        lock.withLock {
            domains.getValue("subscriptions").withLock {
                domains.getValue("downloads").withLock { db.clear() }
            }
        }
    }
}

internal class SharedReads(private val scope: CoroutineScope) {
    private val pending = mutableMapOf<String, Deferred<*>>()

    @Suppress("UNCHECKED_CAST")
    suspend fun <T> run(key: String, read: suspend () -> T): T {
        val result =
            synchronized(pending) {
                pending[key] as? Deferred<T>
                    ?: scope
                        .async(start = CoroutineStart.LAZY) { read() }
                        .also { next ->
                            pending[key] = next
                            next.invokeOnCompletion {
                                synchronized(pending) {
                                    if (pending[key] === next) pending.remove(key)
                                }
                            }
                        }
            }
        return result.await()
    }
}
