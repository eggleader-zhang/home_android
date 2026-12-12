package com.eggleader.home.data

import com.eggleader.home.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One outstanding mutation per account. The marker never contains credentials or a replayable
 * request.
 */
class Operations(
    private val owner: String,
    private val db: Cache,
    private val ensureCurrent: () -> Unit,
) {
    private val lock = Mutex()

    suspend fun pending() = db.pending(owner)?.value()

    suspend fun <T> perform(p: Pending, write: suspend () -> T): Change<T> {
        if (!lock.tryLock()) return Change.Rejected("上一项操作尚未完成")
        try {
            ensureCurrent()
            pending()?.let {
                return Change.Uncertain(it)
            }
            db.start(PendingAction(owner, p.type, p.id, p.hash, p.goal, p.since))
            return try {
                ensureCurrent()
                val result = write()
                ensureCurrent()
                db.finish(owner)
                Change.Applied(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is Fault && e.status in setOf(400, 401, 403, 404, 409, 422, 429)) {
                    db.finish(owner)
                    Change.Rejected(e.message)
                } else Change.Uncertain(p)
            }
        } finally {
            lock.unlock()
        }
    }

    suspend fun resolve(read: suspend (Pending) -> String): String = lock.withLock {
        val intent = pending() ?: return@withLock "没有待核对的操作"
        ensureCurrent()
        val current = read(intent)
        ensureCurrent()
        db.finish(owner)
        current
    }

    suspend fun invalidate() = lock.withLock { db.finish(owner) }
}
