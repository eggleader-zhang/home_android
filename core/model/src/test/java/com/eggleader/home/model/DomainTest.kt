package com.eggleader.home.model

import org.junit.Assert.*
import org.junit.Test

class DomainTest {
    @Test
    fun partialAndStaleNeverMeanClear() {
        val empty = Attention(emptyList(), false, true, 0)
        assertTrue(empty.clear(true))
        assertFalse(empty.clear(false))
        assertFalse(empty.copy(partial = true).clear(true))
        assertFalse(empty.copy(items = listOf(Alert("key", "title", 3))).clear(true))
    }

    @Test
    fun permissionsAndUnknownNotificationTargetsFailClosed() {
        val member = Account(1, "member", setOf("MEDIA_DISCOVERY_READ"))
        assertTrue(member.maySee(Page.Runs))
        assertFalse(member.maySee(Page.Sites))
        assertFalse(member.maySee(Page.Hub))
        assertFalse(member.maySee(Page.Members))
        assertFalse(member.can("MEDIA_SUBSCRIPTION_CONTROL"))
        assertTrue(member.copy(permissions = setOf("*")).maySee(Page.Hub))
        assertNull(destination("https://example.org"))
        assertNull(destination("members"))
        assertEquals(Page.Runs, destination("media_workflows"))
    }

    @Test
    fun localTimesAreShanghaiEvenOnForeignPhones() {
        assertEquals(parseTime("2026-11-02T16:03:00Z"), parseTime("2026-11-03T00:03:00"))
        assertEquals(0L, parseTime(""))
        assertEquals("未知", rate(-1))
        assertEquals("1.0 MiB/s", rate(1048576))
    }
}
