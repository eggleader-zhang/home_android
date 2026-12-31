package com.eggleader.home.music

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogPagingTest {
    @Test
    fun playlistWindowRetainsAbsoluteIndicesWhenLastItemIsRemoved() {
        assertEquals((0..499).toList(), (0..16).flatMap { playlistIndices(500, it) })
        assertEquals(30..59, playlistIndices(60, 2))
        assertTrue(playlistIndices(0, 2).isEmpty())
    }

    @Test
    fun catalogRejectsOverlappingOrInvalidFinalPages() {
        val block = JSONObject("""{"offset":20,"next_offset":22,"items":[{},{}],"total":22,"has_more":false}""")
        assertEquals(22, block.catalogNext(20, 30))
        for (position in listOf(19, 20, 21, 23, "22", 22.5, JSONObject.NULL)) {
            block.put("next_offset", position)
            assertTrue(runCatching { block.catalogNext(20, 30) }.isFailure)
        }
        block.put("next_offset", 22).put("has_more", true)
        assertTrue(runCatching { block.catalogNext(20, 30) }.isFailure)
    }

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
