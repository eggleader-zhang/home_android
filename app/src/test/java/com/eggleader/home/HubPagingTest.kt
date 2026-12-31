package com.eggleader.home

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HubPagingTest {
    @Test
    fun usesOriginalCountAndServerContinuationForPagedLists() {
        val pager = HubPager(30)
        val data = JSONObject("""{"items":[{}],"total":31}""")
        assertTrue(pager.parse(data) { emptyList<Int>() }.more)
        assertFalse(pager.parse(data.put("total", 30)) { listOf(1) }.more)
        assertTrue(pager.parse(data.put("has_more", true)) { listOf(1) }.more)
        assertEquals("brush/candidates?policy_id=77&page=1", pager.path("brush/candidates?policy_id=77", true))
        assertEquals("jobs/history?skip=0&limit=50&job_type=media_sync",
            jobPagePath(HubPager(50), "history", "media_sync"))
    }

    @Test
    fun jobLogPaginationAnchorsAtTheLastRawId() {
        val pager = HubPager(100)
        val data = JSONObject("""{"items":[{"id":123},{"id":100}],"cursor_supported":true,"more":true}""")
        pager.next(pager.parse(data) { listOf(123) })
        assertEquals("jobs/logs?before_id=100&limit=100&job_type=a+b", jobPagePath(pager, "logs", "a b"))
        assertFalse(pager.parse(data) { listOf(123) }.more)
    }

    @Test
    fun brushCandidateUsesServerObservationAndPolicy() {
        val data = JSONObject("""{"items":[{"id":9,"observation":{"title":"item","size":10},"eligible":false,"reasons":["duplicate"]}],"policy_id":77}""")
        val row = parseBrushCandidates(data).single()
        assertEquals("item", row.title)
        assertEquals(77L, row.policyId)
        assertEquals("duplicate", row.reason)
    }
}
