package com.eggleader.home.music

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogPagingTest {
    @Test
    fun rawOffsetSurvivesFilteredAndShortPages() {
        val block = JSONObject("""{"items":[],"offset":30,"next_offset":41,"has_more":true}""")
        assertEquals(41, block.catalogNext(30, 30))
        assertEquals(60, JSONObject().catalogNext(30, 30))
        for (next in listOf(0, 30, 61)) {
            block.put("next_offset", next)
            assertTrue(runCatching { block.catalogNext(30, 30) }.isFailure)
        }
        assertTrue(runCatching { block.catalogNext(15, 30) }.isFailure)
    }
}
