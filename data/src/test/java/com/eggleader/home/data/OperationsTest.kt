package com.eggleader.home.data

import com.eggleader.home.model.*
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

private class Memory : Cache {
    val rows = mutableMapOf<String, PendingAction>()

    override suspend fun pending(owner: String) =
        rows.values.filter { it.owner == owner || it.owner.startsWith("$owner/") }.sortedBy { it.since }

    override suspend fun start(action: PendingAction) {
        check(rows.put(action.owner, action) == null)
    }

    override suspend fun finish(owner: String) {
        rows.remove(owner)
    }

    override suspend fun reset() {
        rows.clear()
    }

    override suspend fun summary(owner: String): Summary? = null

    override suspend fun save(row: Summary) {}

    override suspend fun discard(owner: String) {}

    override suspend fun clear() {}
}

class OperationsTest {
    @Test
    fun offlineMusicSummaryOnlyKeepsDisplayFields() {
        val page = JSONObject("""{"items":[{"stage":"waiting","title":"新作","allowed_actions":["retry"],"runs":[{"id":3}],"options":{"history":true}}],"total":1}""")
        val summary = JSONObject(musicSummary(page))
        assertEquals(1, summary.getInt("total"))
        val item = summary.getJSONArray("items").getJSONObject(0)
        assertEquals(setOf("title", "stage"), item.keys().asSequence().toSet())
        assertTrue(page.getJSONArray("items").getJSONObject(0).has("runs"))
    }

    private val memory = Memory()
    private val ops = Operations("one", memory) {}
    private val action = Pending("tracking", 42, goal = false)

    @Test
    fun pendingMusicDecisionBlocksRetryAndUnverifiedReceiptsAcrossRecreation() = runTest {
        val decide = Pending("music_decide", 31, goal = true)
        assertTrue(ops.perform(decide) { throw IOException() } is Change.Uncertain)
        val retry = Pending("music_retry", 31, goal = true)
        val restored = Operations("one", memory) {}
        assertTrue(restored.perform(retry) { fail("不得重复下发") } is Change.Uncertain)
        assertEquals(decide, restored.pending())
        assertNull(Operations("another", memory) {}.pending())
        assertTrue(runCatching { restored.resolve { throw Fault(404, "无回执") } }.isFailure)
        assertEquals(decide, restored.pending())
        assertEquals("verified", restored.resolve { "verified" })
        assertNull(restored.pending())
        val subscribe = Pending("music_subscribe", 7, "release", true)
        ops.perform(subscribe) { throw IOException() }
        assertTrue(runCatching { restored.resolve { throw Fault(403, "访问失效") } }.isFailure)
        assertEquals(subscribe, restored.pending())
    }

    @Test
    fun timeoutAndRestartOnlyReconcileByReading() = runTest {
        var writes = 0
        val result =
            ops.perform(action) {
                writes++
                throw IOException()
            }
        assertTrue(result is Change.Uncertain)
        val restored = Operations("one", memory) {}
        assertTrue(restored.perform(action) { writes++ } is Change.Uncertain)
        assertEquals(1, writes)
        assertNull(Operations("two", memory) {}.pending())
        runCatching { restored.resolve { throw IOException() } }
        assertEquals(action, restored.pending())
        assertEquals(
            "paused",
            restored.resolve {
                assertEquals(42L, it.id)
                "paused"
            },
        )
        assertNull(restored.pending())
    }

    @Test
    fun cancellationAfterDispatchPreservesMarkerAndRejectsDoubleTap() = runTest {
        val started = CompletableDeferred<Unit>()
        val job = launch {
            ops.perform(action) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        assertTrue(ops.perform(action) { error("duplicate") } is Change.Rejected)
        job.cancelAndJoin()
        assertEquals(action, ops.pending())
    }

    @Test
    fun explicitConflictClearsIntentAndIndeterminateErrorsKeepIt() = runTest {
        assertTrue(ops.perform(action) { throw Fault(400, "changed") } is Change.Rejected)
        assertNull(ops.pending())
        assertTrue(ops.perform(action) { throw Fault(503, "unavailable") } is Change.Uncertain)
        assertEquals(action, ops.pending())
    }

    @Test
    fun lateAccountChangeCannotPublishSuccess() = runTest {
        var valid = true
        val guarded = Operations("a", memory) { if (!valid) throw CancellationException() }
        val result = runCatching { guarded.perform(action) { valid = false } }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertNull(ops.pending())
    }

    @Test
    fun pendingResourcesAreIndependentAndMissingTargetsRetireWithoutReplay() = runTest {
        memory.start(PendingAction("one", "tracking", 42, "", true, 10))
        assertTrue(ops.perform(action) { error("duplicate") } is Change.Uncertain)
        assertTrue(ops.perform(action.copy(id = 43)) { "other" } is Change.Applied)
        assertTrue(ops.perform(action.copy(id = 44)) { throw IOException() } is Change.Uncertain)
        assertEquals(42L, ops.pending()?.id)
        val message = ops.resolve {
            if (it.id == 42L) throw Fault(404, "gone")
            throw Fault(503, "offline")
        }
        assertTrue(message.contains("未重发"))
        assertEquals(44L, ops.pending()?.id)
        runCatching { ops.resolve { throw Fault(503, "offline") } }
        assertEquals(44L, ops.pending()?.id)
        ops.resolve { throw Fault(403, "forbidden") }
        assertNull(ops.pending())
    }

    @Test
    fun unresolvedReceiptDoesNotBlockOtherResourcesOrReplayAnything() = runTest {
        for (id in 1L..3L) {
            memory.start(PendingAction("one/$id", "download", id, "", true, id))
        }
        val checked = mutableListOf<Long>()
        val message = ops.resolve {
            checked += it.id
            if (it.id == 1L) throw Fault(404, "missing receipt")
            if (it.id == 2L) "applied" else "failed"
        }
        assertEquals(listOf(1L, 2L, 3L), checked)
        assertTrue(message.contains("仍有 1 项"))
        assertEquals(listOf(1L), memory.pending("one").map { it.id })
    }

    @Test
    fun summaryNeverStoresTaskTextOrClaimsFreshness() {
        val snap =
            summary(
                "one",
                Attention(
                    listOf(
                        Alert("media_workflows", "secret", 3, "/private/item"),
                        Alert("unknown", "do-not-persist", 2),
                    ),
                    false,
                    false,
                    0,
                ),
                123,
            )
        assertFalse(snap.counts.contains("secret"))
        assertFalse(snap.counts.contains("private"))
        assertTrue(snap.restore().stale)
        assertEquals(3, snap.restore().data.count)
        assertEquals(123L, snap.restore().fetched)
    }
}
