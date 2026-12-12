package com.eggleader.home.data

import com.eggleader.home.model.Batch
import com.eggleader.home.model.Notice
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Periodic work, push wakeups and widget jobs share one forward-only cursor. */
class InboxSync {
    private val lock = Mutex()

    suspend fun fetch(
        enabled: () -> Boolean,
        cursor: () -> Long,
        page: suspend (Long) -> Batch<Notice>,
        commit: suspend (Long, Boolean) -> Unit,
    ) = lock.withLock {
        if (!enabled()) return@withLock
        var after = cursor()
        while (enabled()) {
            val result = page(after)
            if (result.items.isEmpty() || !enabled()) return@withLock
            val next = result.items.last().id
            require(next > after)
            commit(next, result.items.any { !it.read })
            if (!result.more) return@withLock
            after = next
        }
    }
}
