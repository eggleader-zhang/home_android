package com.eggleader.home.media

import com.eggleader.home.domain.json
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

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

    @Test
    fun downloadTargetsParsingIsBackwardCompatible() {
        val parsed =
            parseDownloadTargets(
                json(
                    "items" to
                        JSONArray(
                            listOf(
                                json("id" to 2, "name" to "4K 方案", "version" to "v2"),
                                json("id" to 0, "name" to "全局默认", "version" to "v0"),
                            )
                        ),
                    "automatic" to true,
                    "default_subscription_mode" to "manual",
                    "default_tv_search_mode" to "season_complete",
                    "policy" to
                        json(
                            "automatic_download" to true,
                            "resolutions" to JSONArray(listOf("2160p", "1080p")),
                            "free_only" to true,
                            "original_disc" to false,
                            "hdr" to false,
                            "dolby_vision" to false,
                            "dolby_atmos" to false,
                            "min_seeders" to 2,
                            "max_size_gb" to 40.0,
                        ),
                )
            )
        assertTrue(parsed.automatic)
        assertEquals("manual", parsed.defaultSubscriptionMode)
        assertEquals("season_complete", parsed.defaultTvSearchMode)
        assertEquals(listOf("2160p", "1080p"), parsed.policy.resolutions)
        // 旧布尔值 false 兼容映射为三态 "any"。
        assertEquals("any", parsed.policy.originalDisc)
        assertEquals("any", parsed.policy.hdr)
        assertEquals("any", parsed.policy.dolbyVision)
        assertEquals("any", parsed.policy.dolbyAtmos)
        assertEquals(2, parsed.policy.minSeeders)
        assertEquals(40.0, parsed.policy.maxSizeGb, 0.001)
        assertEquals(0L, parsed.preferredTarget()?.id)

        // 旧版响应缺少 policy 与默认字段时仍应安全解析。
        val legacy =
            parseDownloadTargets(
                json(
                    "items" to
                        JSONArray(listOf(json("id" to 5, "name" to "旧方案", "version" to "v5")))
                )
            )
        assertFalse(legacy.automatic)
        assertEquals("auto", legacy.defaultSubscriptionMode)
        assertEquals("episodes", legacy.defaultTvSearchMode)
        assertEquals(listOf("1080p"), legacy.policy.resolutions)
        assertTrue(legacy.policy.freeOnly)
        assertEquals(5L, legacy.preferredTarget()?.id)
    }

    @Test
    fun triStatePolicyParsingSupportsStringsAndLegacyBooleans() {
        val parsed =
            parseDownloadPolicy(
                json(
                    "resolutions" to JSONArray(emptyList<String>()),
                    "original_disc" to "exclude",
                    "hdr" to true,
                    "dolby_vision" to false,
                    "dolby_atmos" to "require",
                    "min_seeders" to 0,
                )
            )
        // 后端明确返回空数组时表示不限清晰度，不能回退为 1080p。
        assertEquals(emptyList<String>(), parsed.resolutions)
        assertEquals("exclude", parsed.originalDisc)
        assertEquals("require", parsed.hdr)
        assertEquals("any", parsed.dolbyVision)
        assertEquals("require", parsed.dolbyAtmos)
        // min_seeders 下限对齐后端 1..10000，0 被抬升到 1。
        assertEquals(1, parsed.minSeeders)

        val literal =
            parseDownloadPolicy(
                json(
                    "original_disc" to "any",
                    "hdr" to "exclude",
                    "dolby_vision" to "require",
                    "dolby_atmos" to "exclude",
                    "min_seeders" to 20000,
                )
            )
        assertEquals("any", literal.originalDisc)
        assertEquals("exclude", literal.hdr)
        assertEquals("require", literal.dolbyVision)
        assertEquals("exclude", literal.dolbyAtmos)
        assertEquals(10000, literal.minSeeders)

        // 三态规范化与最低做种边界保持稳定。
        assertEquals("require", normalizeTriState(true))
        assertEquals("any", normalizeTriState(false))
        assertEquals("exclude", normalizeTriState("EXCLUDE"))
        assertEquals(1, normalizeMinSeeders(0))
        assertEquals(1, normalizeMinSeeders(1))
        assertEquals(10000, normalizeMinSeeders(10000))
        assertEquals(10000, normalizeMinSeeders(10001))
    }

    @Test
    fun movieProgressMapsWorkflowStagesAndFailures() {
        fun row(stage: String? = null, workflowStatus: String = "running", status: String = "pending") =
            json(
                "status" to status,
                "workflow" to
                    stage?.let {
                        json(
                            "id" to 1,
                            "stage" to it,
                            "status" to workflowStatus,
                            "message" to "阶段 $it",
                        )
                    },
            )

        assertEquals(1, movieProgress(row("download")).step)
        assertEquals(2, movieProgress(row("organize")).step)
        assertEquals(2, movieProgress(row("scrape")).step)
        assertEquals(3, movieProgress(row("refresh")).step)
        assertEquals(3, movieProgress(row("confirm")).step)
        assertEquals(3, movieProgress(row("sync")).step)
        assertEquals(4, movieProgress(row("completed")).step)
        assertEquals(4, movieProgress(row("organize", workflowStatus = "completed")).step)
        assertEquals(4, movieProgress(json("status" to "completed")).step)

        // 无 workflow 且尚未下载时停留在选种阶段。
        assertEquals(0, movieProgress(json()).step)
        assertEquals(0, movieProgress(json("status" to "unknown")).step)
        assertEquals(
            0,
            movieProgress(json("latest_run" to json("id" to 9, "status" to "running"))).step,
        )

        // 失败、暂停与入库失败等需处理状态。
        val failed = movieProgress(row("organize", workflowStatus = "failed"))
        assertEquals(2, failed.step)
        assertTrue(failed.failed)
        assertTrue(failed.needsAttention)
        assertEquals("attention", failed.tone)

        val paused = movieProgress(row("refresh", workflowStatus = "paused"))
        assertEquals(3, paused.step)
        assertTrue(paused.paused)
        assertTrue(paused.needsAttention)

        val importFailed = movieProgress(json("status" to "import_failed"))
        assertEquals(2, importFailed.step)
        assertTrue(importFailed.failed)
        assertTrue(importFailed.needsAttention)

        // workflow.logs 同时兼容对象与纯字符串元素。
        val workflow =
            parseWorkflow(
                json(
                    "id" to 3,
                    "stage" to "scrape",
                    "status" to "running",
                    "logs" to
                        JSONArray(
                            listOf(
                                json(
                                    "time" to "2026-01-01T00:00:00",
                                    "stage" to "scrape",
                                    "status" to "done",
                                    "message" to "刮削完成",
                                ),
                                "纯文本日志",
                            )
                        ),
                )
            )
        assertNotNull(workflow)
        assertEquals(2, workflow!!.logs.size)
        assertEquals("刮削完成", workflow.logs[0].message)
        assertEquals("纯文本日志", workflow.logs[1].message)
        assertEquals("刷库", workflowStageName("refresh"))
        assertEquals("入库完成", workflowStageName("completed"))
    }

    @Test
    fun rejectionSummaryGroupsAndSortsByCount() {
        val rows =
            listOf(
                parseCandidate(json("status" to "rejected", "rejection_reason" to "非免费资源")),
                parseCandidate(json("status" to "rejected", "rejection_reason" to "非免费")),
                parseCandidate(json("status" to "rejected", "rejection_reason" to "清晰度不符：需要 2160p")),
                parseCandidate(json("status" to "not_evaluated", "message" to "分辨率不满足")),
                parseCandidate(json("status" to "rejected", "message" to "体积超过上限")),
                parseCandidate(json("status" to "candidate", "rejection_reason" to "不应计入")),
            )
        val groups = summarizeRejections(rows)
        assertEquals(
            listOf(
                RejectionGroup("清晰度不符", 2),
                RejectionGroup("非免费", 2),
                RejectionGroup("体积不符", 1),
            ),
            groups,
        )
        assertEquals("2 条清晰度不符 · 2 条非免费 · 1 条体积不符", formatRejectionSummary(groups))

        // 全候选、无拒因或空列表均返回空摘要。
        assertTrue(
            summarizeRejections(
                listOf(parseCandidate(json("status" to "candidate", "message" to "ok")))
            )
                .isEmpty()
        )
        assertTrue(
            summarizeRejections(listOf(parseCandidate(json("status" to "rejected")))).isEmpty()
        )
        assertTrue(summarizeRejections(emptyList()).isEmpty())
        assertEquals("", formatRejectionSummary(emptyList()))
    }

    @Test
    fun policySummaryFormatsCombinations() {
        val policy =
            DownloadPolicy(
                resolutions = listOf("2160p", "1080p"),
                freeOnly = true,
                originalDisc = "exclude",
                hdr = "any",
                dolbyVision = "any",
                dolbyAtmos = "any",
            )
        assertEquals(
            "2160p → 1080p · 仅免费 · 排除原盘 · 自动入库",
            formatPolicySummary(policy, automatic = true),
        )

        val rich =
            DownloadPolicy(
                resolutions = listOf("1080p"),
                freeOnly = false,
                originalDisc = "require",
                hdr = "require",
                dolbyVision = "require",
                dolbyAtmos = "require",
            )
        assertEquals(
            "1080p · 允许付费 · 仅原盘 · 必须 HDR · 必须 DV · 必须 Atmos · 手动选种",
            formatPolicySummary(rich, automatic = false),
        )

        val excluded =
            DownloadPolicy(
                resolutions = emptyList(),
                originalDisc = "exclude",
                hdr = "exclude",
                dolbyVision = "exclude",
                dolbyAtmos = "exclude",
            )
        assertEquals(
            "不限清晰度 · 仅免费 · 排除原盘 · 排除 HDR · 排除 DV · 排除 Atmos · 自动入库",
            formatPolicySummary(excluded, automatic = true),
        )
        // 三态均为 any 时不展示对应质量片段。
        assertEquals(
            "不限清晰度 · 仅免费 · 自动入库",
            formatPolicySummary(DownloadPolicy(resolutions = emptyList()), automatic = true),
        )
    }

    @Test
    fun selectionOverridesSubmitTriStateStringsAndClampSeeders() {
        val overrides =
            buildSelectionOverrides(
                resolutions = listOf("2160p", "1080p"),
                freeOnly = true,
                originalDisc = "exclude",
                hdr = "exclude",
                dolbyVision = "any",
                dolbyAtmos = "require",
                minSeeders = 0,
                maxSizeGb = 40.0,
            )
        // 三态字段必须提交字符串，禁止写成布尔值。
        assertTrue(overrides.get("hdr") is String)
        assertTrue(overrides.get("original_disc") is String)
        assertTrue(overrides.get("dolby_vision") is String)
        assertTrue(overrides.get("dolby_atmos") is String)
        assertEquals("exclude", overrides.getString("hdr"))
        assertEquals("exclude", overrides.getString("original_disc"))
        assertEquals("any", overrides.getString("dolby_vision"))
        assertEquals("require", overrides.getString("dolby_atmos"))
        assertEquals(1, overrides.getInt("min_seeders"))
        val resolutions = overrides.getJSONArray("resolutions")
        assertEquals(2, resolutions.length())
        assertEquals("2160p", resolutions.getString(0))
        assertEquals("1080p", resolutions.getString(1))

        // 明确冲突组合能被校验函数识别，避免提交矛盾三态。
        assertTrue(qualityConflictMessage("exclude", "require").isNotBlank())
        assertEquals("", qualityConflictMessage("any", "require"))
    }

    @Test
    fun subscriptionPayloadHonorsMinimalDefaultsAndMode() {
        val target = DownloadTarget(0, "全局默认", "a".repeat(64))
        val tvAuto =
            buildSubscriptionPayload(
                SubscriptionPayloadInput(
                    tmdbId = 42,
                    mediaType = "tv",
                    automatic = true,
                    tvSearchMode = "season_complete",
                    seasons = listOf(2, 1),
                    useAllSites = true,
                    siteIds = listOf(3, 4),
                    target = target,
                )
            )
        val rules = tvAuto.getJSONObject("rules")
        assertEquals("tv", tvAuto.getString("media_type"))
        assertEquals(42L, tvAuto.getLong("tmdb_id"))
        assertTrue(tvAuto.getBoolean("enabled"))
        assertEquals(0L, tvAuto.getLong("target_id"))
        assertEquals("a".repeat(64), tvAuto.getString("target_version"))
        assertTrue(rules.getBoolean("automatic_download"))
        assertTrue(rules.getBoolean("use_all_sites"))
        assertFalse(rules.has("site_ids"))
        assertEquals("season_complete", rules.getString("tv_search_mode"))
        assertEquals("[1,2]", rules.getJSONArray("seasons").toString())
        assertEquals(0, rules.getJSONObject("selection_overrides").length())
        assertEquals(0, rules.getJSONObject("limit_overrides").length())
        val allowedTop =
            setOf(
                "media_type",
                "tmdb_id",
                "enabled",
                "target_id",
                "target_version",
                "expected_state",
                "confirmed_episode_scope",
                "rules",
            )
        val allowedRules =
            setOf(
                "automatic_download",
                "seasons",
                "episode_scope",
                "site_ids",
                "goal",
                "selection_overrides",
                "limit_overrides",
                "resolutions",
                "tv_search_mode",
                "use_all_sites",
                "notes",
            )
        assertTrue(tvAuto.keys().asSequence().all { it in allowedTop })
        assertTrue(rules.keys().asSequence().all { it in allowedRules })

        // 手动选种：enabled/automatic_download 关闭，但仍绑定可用入库方案。
        val tvManual =
            buildSubscriptionPayload(
                SubscriptionPayloadInput(
                    tmdbId = 42,
                    mediaType = "tv",
                    automatic = false,
                    tvSearchMode = "episodes",
                    useAllSites = false,
                    siteIds = listOf(2, 1),
                    target = target,
                )
            )
        val manualRules = tvManual.getJSONObject("rules")
        assertFalse(tvManual.getBoolean("enabled"))
        assertFalse(manualRules.getBoolean("automatic_download"))
        assertEquals("episodes", manualRules.getString("tv_search_mode"))
        assertFalse(manualRules.getBoolean("use_all_sites"))
        assertEquals("[1,2]", manualRules.getJSONArray("site_ids").toString())
        assertEquals(0L, tvManual.getLong("target_id"))

        // 无可用方案时 target_id / target_version 为 null，电影不携带 tv_search_mode。
        val movieManual =
            buildSubscriptionPayload(
                SubscriptionPayloadInput(
                    tmdbId = 7,
                    mediaType = "movie",
                    automatic = false,
                    target = null,
                )
            )
        val movieRules = movieManual.getJSONObject("rules")
        assertFalse(movieManual.getBoolean("enabled"))
        assertFalse(movieRules.getBoolean("automatic_download"))
        assertTrue(movieManual.isNull("target_id"))
        assertTrue(movieManual.isNull("target_version"))
        assertFalse(movieRules.has("tv_search_mode"))
    }
}
