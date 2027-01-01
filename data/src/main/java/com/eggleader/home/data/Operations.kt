package com.eggleader.home.data

import com.eggleader.home.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One outstanding mutation per resource and login generation. The marker never contains credentials
 * or a replayable request.
 */
class Operations(
    private val owner: String,
    private val db: Cache,
    private val ensureCurrent: () -> Unit,
) {
    private val lock = Mutex()

    suspend fun pending() = db.pending(owner).firstOrNull()?.value()

    // Metadata for recovery must not change the lock of an older pending operation.
    private fun key(p: Pending): String {
        val suffix = if (p.type in receiptOnly) "" else p.hash
        val lockType = if (p.type == "music_retry") "music_decide" else p.type
        return "$owner/$lockType/${p.id}/$suffix"
    }

    private val receiptOnly = setOf("subscription", "candidate", "download", "owned_download", "music_change", "music_decide", "music_retry", "music_scan", "music_confirm")

    suspend fun <T> perform(p: Pending, write: suspend () -> T): Change<T> {
        if (!lock.tryLock()) return Change.Rejected("上一项操作尚未完成")
        try {
            ensureCurrent()
            val resource = key(p)
            db.pending(owner)
                .firstOrNull { key(it.value()) == resource }
                ?.let {
                    return Change.Uncertain(it.value())
                }
            db.start(PendingAction(resource, p.type, p.id, p.hash, p.goal, p.since, p.requestKey))
            return try {
                ensureCurrent()
                val result = write()
                ensureCurrent()
                db.finish(resource)
                Change.Applied(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is Fault && e.status in setOf(400, 401, 403, 404, 409, 422, 429)) {
                    db.finish(resource)
                    Change.Rejected(e.message)
                } else Change.Uncertain(p)
            }
        } finally {
            lock.unlock()
        }
    }

    suspend fun resolve(read: suspend (Pending) -> String): String = lock.withLock {
        val rows = db.pending(owner)
        if (rows.isEmpty()) return@withLock "没有待核对的操作"
        var done = 0
        var last = ""
        var issue: Exception? = null
        for (row in rows) {
            ensureCurrent()
            val pending = row.value()
            val result =
                try {
                    read(pending)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A missing business record and a missing command receipt have different meanings.
                    when {
                        pending.type !in receiptOnly && pending.type != "music_subscribe" && e is Fault && e.status in setOf(404, 410) ->
                            "资源已不存在或不可见，未重发操作"
                        pending.type !in receiptOnly && pending.type != "music_subscribe" && e is Fault && e.status == 403 ->
                            "当前权限无法查看该资源，未重发操作"
                        else -> {
                            if (issue == null) issue = e
                            continue
                        }
                    }
                }
            ensureCurrent()
            db.finish(row.owner)
            last = result
            done++
        }
        ensureCurrent()
        if (done == 0 && issue != null) throw issue
        if (rows.size == 1) last
        else "已核对 $done 项，仍有 ${rows.size - done} 项待核对。未重发操作。"
    }

    suspend fun invalidate() = lock.withLock { db.pending(owner).forEach { db.finish(it.owner) } }
}
