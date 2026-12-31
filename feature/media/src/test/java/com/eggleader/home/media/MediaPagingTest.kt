package com.eggleader.home.media

import com.eggleader.home.model.Fault
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MediaPagingTest {
    @Test
    fun libraryKeepsServerTotalsAcrossPages() {
        val filter = mediaLibraryFilterByKey("episodes_missing")
        assertEquals("media-library/simple?status=all&issue=episodes_missing&page=2&limit=20",
            libraryPagePath(filter, 2))
        val page = parseMediaLibrarySnapshot(JSONObject("""{"items":[],"total":21}"""))
        assertTrue(page.hasMore(1))
        assertFalse(page.hasMore(2))
        assertFalse(page.copy(total = 20).hasMore(1))
    }

    @Test
    fun deferredSeasonsDoNotInventMissingEpisodes() {
        val summary = parseTvComparison(JSONObject("""{"missing_episode_count":99,"episodes":{"deferred":true,"seasons":[{"season_number":1},{"season_number":12}],"in_library_count":2}}"""))
        assertEquals(listOf(1, 12), summary.seasons)
        assertEquals(0, summary.missingCount)
        assertFalse(summary.allInLibrary)
        val unavailable = parseTvComparison(JSONObject("""{"episodes":{"tmdb_error":"failed","missing_count":10}}"""))
        assertFalse(unavailable.allInLibrary)
        assertTrue(unavailable.unavailable)
        assertEquals(0, unavailable.missingCount)
    }

    @Test
    fun failedOrPartialDoesNotAdvanceClock() {
        val partial = JSONObject("""{"complete":false}""")
        val good = JSONObject("""{"complete":true}""")
        assertFalse(librarySyncResult(partial, JSONObject("""{"status":"SUCCESS"}""")).complete)
        for (state in listOf("FAILED", "INTERRUPTED", "STOPPING")) {
            val status = JSONObject().put("status", state).put("error_message", "/private/file")
            val result = librarySyncResult(good, status)
            assertFalse(result.complete)
            assertFalse(result.text.contains("private"))
            assertEquals(state == "STOPPING", result.running)
        }
        assertTrue(librarySyncResult(good, null).complete)
        assertFalse(librarySyncResult(null, JSONObject("""{"status":"SUCCESS"}""")).complete)
    }

    @Test
    fun redactedFailuresAreStillFailures() {
        val receipt = JSONObject("""{"complete":true}""")
        for (field in listOf("error_message", "error")) {
            val status = JSONObject("""{"status":"SUCCESS"}""").put(field, "https://private/file")
            val result = librarySyncResult(receipt, status)
            assertFalse(result.complete)
            assertFalse(result.text.contains("private"))
        }
        assertTrue(librarySyncResult(receipt, JSONObject("""{"status":"SUCCESS","error_message":null}""")).complete)
    }

    @Test
    fun onlyDefiniteRejectionEndsAnUnobservedWrite() = runBlocking {
        for (code in listOf(403, 408, 422, 503)) {
            var writes = 0
            var reads = 0
            val result = synchronizeLibrary(
                read = { reads++; JSONObject("""{"status":"FAILED","started_at":"old"}""") },
                submit = { writes++; throw Fault(code, "private") },
                report = {},
                checkOnly = false,
            )
            val rejected = code == 403 || code == 422
            assertEquals(!rejected, result.uncertain)
            assertEquals(rejected, result.text.contains("被拒绝"))
            assertFalse(result.text.contains("private"))
            assertEquals(1, writes)
            assertEquals(if (rejected) 1 else 2, reads)
        }
    }

    @Test
    fun changedStartTimeCanConfirmACompletedWrite() = runBlocking {
        var reads = 0
        val result = synchronizeLibrary(
            read = { JSONObject("""{"status":"SUCCESS"}""").put("started_at", ++reads) },
            submit = { throw IOException() }, report = {}, checkOnly = false,
        )
        assertTrue(result.complete)
        assertEquals(2, reads)
    }

    @Test
    fun timeoutRechecksReadOnlyAndDoesNotReuseOldSuccess() = runBlocking {
        var writes = 0
        var reads = 0
        suspend fun status(): JSONObject {
            reads++
            return JSONObject("""{"status":"SUCCESS","started_at":"old"}""")
        }
        val result = synchronizeLibrary(::status, { writes++; throw IOException() }, {}, false)
        assertTrue(result.uncertain)
        assertEquals(1, writes)
        assertEquals(2, reads)
        synchronizeLibrary(::status, { error("must not submit") }, {}, true)
        assertEquals(3, reads)
    }
}
