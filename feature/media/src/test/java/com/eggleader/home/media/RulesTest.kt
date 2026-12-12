package com.eggleader.home.media

import com.eggleader.home.domain.json
import org.junit.Assert.*
import org.junit.Test

class RulesTest {
    @Test
    fun episodeIntentPreservesGapsAndNeverExpandsAnEmptySeason() {
        val s = setOf(1)
        val e = mapOf(1 to setOf(5, 3, 3), 2 to setOf(9))
        val scope = validatedScope(s, e, true)!!
        assertEquals("""{"1":[3,5]}""", scope.toString())
        assertEquals("S01E003、S01E005", scopeLabel(json("episode_scope" to scope)))
        assertThrows(IllegalArgumentException::class.java) { validatedScope(s + 3, e, true) }
        assertThrows(IllegalArgumentException::class.java) {
            validatedScope(s, mapOf(1 to (1..501).toSet()), true)
        }
        assertNull(validatedScope(s, e, false))
    }

    @Test
    fun noSpeculativeSpeedOrEta() {
        val r = json("sampled" to 10000, "speed" to 123, "eta" to 99)
        assertTrue(liveLabel(r, 10002).contains("剩余"))
        assertFalse(liveLabel(r, 10020).contains("剩余"))
        r.put("speed", 0)
        assertFalse(liveLabel(r, 10002).contains("剩余"))
    }

    @Test
    fun identityRequiresMediaTypeAndProviderId() {
        val r = json("tmdb_id" to 10, "title" to "月光")
        assertNotEquals(movieId(r, "movie"), movieId(r, "tv"))
        assertEquals("", rating(r))
        assertFalse("hevc" in supportedCodecs(setOf("video/avc", "audio/mp4a-latm")))
    }
}
