package com.eggleader.home.music

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogPagingTest {
    @Test
    fun subscriptionUsesOnlyValidatedPublicIdentitiesAndCurrentProfile() {
        val track = "00000000-0000-0000-0000-000000000002"
        val release = "00000000-0000-0000-0000-00000000000a"
        val page = Shelf("订阅范围", id = track, kind = "recording", editionId = release)
        val plan = JSONObject("""{"id":3,"revision":7,"workflow_rule_id":9,"site_ids":[1]}""")
        val body = subscriptionRequest(page, plan, true, false, true)
        assertEquals(7, body.getInt("profile_revision"))
        assertEquals(release, body.getString("release_id"))
        assertEquals(track, body.getJSONObject("identity").getString("external_id"))
        assertFalse(body.has("site_ids") || body.has("workflow_rule_id") || body.getBoolean("extras"))
        assertTrue(body.getBoolean("singles"))
        for (bad in listOf("../identity", release.uppercase(), "a-b-c-d-e")) {
            assertTrue(runCatching { subscriptionRequest(page.copy(id = bad), plan, false, true, false) }.isFailure)
        }
        assertTrue(runCatching { subscriptionRequest(page.copy(kind = "artist"), plan, false, true, false) }.isFailure)
    }

    @Test
    fun confirmRequiresOfferedCandidateAndUsesExpectedRevision() {
        val fingerprint = "a".repeat(64)
        val row = JSONObject("""{"id":19,"outcome":"review","fingerprint":"$fingerprint"}""")
        val run = JSONObject("""{"revision":5,"allowed_actions":["choose","reject"],"candidates":[$row]}""")
        val body = decisionBody(run, "choose", row)
        assertEquals(19, body.getLong("candidate_id"))
        assertEquals(fingerprint, body.getString("fingerprint"))
        assertEquals(5, body.getLong("expected_revision"))
        assertFalse(decisionBody(run, "reject", row).has("candidate_id"))
        assertTrue(runCatching { decisionBody(run, "retry") }.isFailure)
        assertTrue(runCatching { decisionBody(run, "choose", row.put("fingerprint", "b".repeat(64))) }.isFailure)
        assertTrue(JSONObject("""{"items":[{"runs":[{"stage":"verifying"}]}]}""").hasMusicActivity())
        assertTrue(JSONObject("""{"stage":"needs_review"}""").hasMusicActivity())
        assertTrue(JSONObject("""{"reviews":{"total":1},"items":[]}""").hasMusicActivity())
        assertFalse(JSONObject("""{"items":[{"stage":"confirmed"},{"stage":"waiting"}]}""").hasMusicActivity())
    }

    @Test
    fun pendingSingleHasOneManagementLinkAndPackageScopeUsesOnlyServerFlags() {
        val page = JSONObject(
            """{"items":[{"id":2,"stage":"needs_review","run_count":1},{"id":3,"stage":"needs_review","run_count":2},{"id":4,"stage":"waiting","run_count":1}]}"""
        )
        assertEquals(3, page.progressRows().size)
        page.put("reviews", JSONObject("""{"items":[{"subscriptions":[{"id":2},{"id":3}]}]}"""))
        assertEquals(listOf(3, 4), page.progressRows().map { it.getInt("id") })
        assertEquals("目标分轨", JSONObject("""{"selected":true}""").fileScopeLabel())
        assertEquals("跳过", JSONObject("""{"selected":false}""").fileScopeLabel())
        assertEquals("", JSONObject("""{"name":"01 - 同名文件.flac"}""").fileScopeLabel())
    }

    @Test
    fun skippedVersionsShowContentsWithoutPromisingADownload() {
        val row = JSONObject("""{"audio_count":4,"import_count":1,"outcome":"selected"}""")
        assertEquals("下载 4 首 · 仅入库 1 首", row.packageScopeLabel())
        for (state in listOf("skipped", "duplicate", "excluded", "rejected", "blocked", "eligible")) {
            assertEquals("资源包含 4 首", row.put("outcome", state).packageScopeLabel())
        }
        assertEquals("", JSONObject().packageScopeLabel())
    }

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
