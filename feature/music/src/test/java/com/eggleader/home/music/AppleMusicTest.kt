package com.eggleader.home.music

import com.eggleader.home.model.MusicLibraryRoutes
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AppleMusicTest {
    private val origin = "https://family.invalid:8443"
    private val ticket = "a".repeat(43)
    private fun reply(url: String = origin) =
        JSONObject().put("ticket", ticket).put("origin", url).put("expires_in", 300)

    @Test
    fun opensOnlyExactTrustedOriginWithShortFragment() {
        assertEquals("$origin/music/apple#am=$ticket", appleHandoffUrl(origin, reply()))
        for (unsafe in listOf("http://family.invalid", "https://unsafe@family.invalid", "https://family.invalid/path",
            "https://family.invalid?next=...", "https://family.invalid#test", "https://family.invalid:0", "file:///tmp/test")) {
            assertNull(appleHandoffUrl(unsafe, reply(unsafe)))
        }
        assertNull(appleHandoffUrl(origin, reply("https://family.invalid:443")))
        assertNull(appleHandoffUrl(origin, reply().put("expires_in", 660)))
        assertNull(appleHandoffUrl(origin, reply().put("ticket", "a".repeat(42) + "&")))
    }

    @Test
    fun carriesOnlyExplicitSelectionAndKeepsFilterWhenRefreshing() {
        val f = AppleFilters()
        f.refresh("a".repeat(32))
        repeat(23) { f.toggle(it.toString().padStart(32, '0')) }
        assertEquals(20, f.selected.size)
        assertEquals("apple", f.selection().getString("direction"))
        assertEquals(3, f.selection().length())
        f.choose("apple")
        f.toggle("d".repeat(32))
        f.refresh("a".repeat(32))
        assertEquals(1, f.selected.size)
        assertEquals("local", f.selection().getString("direction"))
        f.refresh("b".repeat(32))
        assertEquals("apple", f.bucket)
        assertTrue(f.selected.isEmpty())
        assertTrue(f.query().contains("bucket=apple"))
        f.choose("review")
        assertTrue(runCatching { f.selection() }.isFailure)
    }

    @Test
    fun phoneCannotAccessWebAuthorizationOrWriteEndpoints() {
        assertTrue(MusicLibraryRoutes.mayRead("music/apple/differences"))
        assertTrue(MusicLibraryRoutes.mayRead("music/apple/state"))
        for (name in listOf("developer-token","authorize","playlists","compare","preview","confirm","verify","exchange")) {
            val route = "music/apple/$name"
            assertFalse(MusicLibraryRoutes.mayRead(route))
            assertFalse(route in MusicLibraryRoutes.applePosts)
            assertNull(MusicLibraryRoutes.action(route, "POST"))
        }
    }
}
