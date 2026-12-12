package com.eggleader.home.data

import com.eggleader.home.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class RecoveryTest {
    @Test
    fun reconnectAndTimeoutOnlyAffectTheRequestedRefresh() = runTest {
        val phases = RefreshPhases(this)
        phases.receive(Live.Phase("a", "querying"))
        phases.follow("a")
        phases.receive(Live.Phase("b", "done"))
        assertEquals(Phase("a", "querying"), phases.current.value)
        phases.receive(Live.Phase("a", "partial"))
        delay(80_000)
        assertEquals(Phase("a", "partial"), phases.current.value)
        phases.follow("c")
        delay(80_000)
        assertTrue(phases.current.value.state.contains("未知"))
        phases.receive(Live.Phase("c", "done"))
        assertEquals(Phase("c", "done"), phases.current.value)
    }

    @Test
    fun concurrentWakeupsReadTheCommittedCursorOnceAndDoNotCrossLogins() = runTest {
        val sync = InboxSync()
        var active = true
        var cursor = 0L
        val requests = mutableListOf<Long>()
        var notifications = 0
        suspend fun run() =
            sync.fetch(
                { active },
                { cursor },
                { after ->
                    requests.add(after)
                    delay(100)
                    val notice = Notice(4, "", "", null, null, 0, false)
                    Batch(if (after == 0L) listOf(notice) else emptyList(), false)
                },
            ) { id, unread ->
                if (unread) notifications++
                cursor = id
            }
        listOf(launch { run() }, launch { run() }).joinAll()
        assertEquals(listOf(0L, 4L), requests)
        assertEquals(1, notifications)
        cursor = 0L
        val stale = launch { run() }
        delay(10)
        active = false
        stale.join()
        assertEquals(0L, cursor)
        assertEquals(1, notifications)
    }
}
