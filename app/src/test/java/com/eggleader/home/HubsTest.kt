package com.eggleader.home

import com.eggleader.home.designsystem.homeTrendRange
import com.eggleader.home.designsystem.homeTrendTickIndexes
import com.eggleader.home.insights.isAgyCliReporter
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Phase 4 下载与刷流、站点与图表纯函数单元测试。 */
class HubsTest {
    @Test
    fun formatsBytesRatesDurationAndBonus() {
        assertEquals("0 B", humanBytes(0))
        assertEquals("—", humanBytes(-1))
        assertEquals("1023 B", humanBytes(1023))
        assertEquals("1.0 KiB", humanBytes(1024))
        assertEquals("1.5 KiB", humanBytes(1536))
        assertEquals("1.0 MiB", humanBytes(1048576))
        assertEquals("5.0 MiB", humanBytes(5L * 1024 * 1024))
        assertEquals("1.00 GiB", humanBytes(1L * 1024 * 1024 * 1024))

        assertEquals("—", humanRate(-1))
        assertEquals("0 B/s", humanRate(0))
        assertEquals("1.0 KiB/s", humanRate(1024))
        assertEquals("5.0 MiB/s", humanRate(5L * 1024 * 1024))

        assertEquals("420 ms", formatDurationMs(420))
        assertEquals("1.8 s", formatDurationMs(1800))
        assertEquals("—", formatDurationMs(-1))
        assertEquals("45 秒", humanSeconds(45))
        assertEquals("1 分 30 秒", humanSeconds(90))
        assertEquals("1 小时 1 分", humanSeconds(3660))

        assertEquals("+1.0 KiB", signedBytes(1024))
        assertEquals("-1.0 KiB", signedBytes(-1024))
        assertEquals("0 B", signedBytes(0))
        assertEquals("—", formatBonus(Double.NaN))
        assertEquals("12.5", formatBonus(12.5))
        assertEquals("+2.5", signedBonus(2.5))
        assertEquals("-2.5", signedBonus(-2.5))
        assertEquals("05-01", shortDay("2024-05-01"))
        assertEquals("5 月", shortDay("5 月"))
    }

    @Test
    fun agyCliBadgeOnlyMatchesAntigravityOrExplicitCliSource() {
        // Antigravity provider 或明确 CLI 来源才显示徽标。
        assertTrue(isAgyCliReporter("google.antigravity", "api"))
        assertTrue(isAgyCliReporter("ANTIGRAVITY", ""))
        assertTrue(isAgyCliReporter("", "agy_cli"))
        assertTrue(isAgyCliReporter("custom", "AGY_CLI"))
        assertTrue(isAgyCliReporter("", "antigravity_cli"))
        // Codex / ChatGPT 等普通账号即使本地采集也不误显示 agy CLI 标签。
        assertFalse(isAgyCliReporter("openai.codex", "local_cli"))
        assertFalse(isAgyCliReporter("chatgpt", "api"))
        assertFalse(isAgyCliReporter("openai.codex", "cli"))
        assertFalse(isAgyCliReporter("kimi", "local"))
    }

    @Test
    fun parsesDownloadersTransferAndTorrentsWithFallbacks() {
        val downloaders =
            parseDownloaders(
                JSONObject(
                    """{"items":[{"id":12,"name":"下载节点","is_active":true},{"id":0,"name":"无效"},{"id":15,"name":"停用节点","is_active":false}]}"""
                )
            )
        assertEquals(2, downloaders.size)
        assertEquals(12L, downloaders.first().id)
        assertEquals("下载节点", downloaders.first().name)
        assertTrue(downloaders.first().active)
        assertFalse(downloaders.last().active)
        val single =
            parseDownloaders(JSONObject().put("items", JSONArray().put(JSONObject().put("id", 7))))
        assertEquals("下载器 #7", single.single().name)

        val transfer =
            parseTransfer(
                JSONObject(
                    """{"upload_speed":1048576,"download_speed":512,"active_torrents":3}"""
                )
            )
        assertEquals(1048576L, transfer.uploadSpeed)
        assertEquals(512L, transfer.downloadSpeed)
        assertEquals(3, transfer.activeTorrents)
        // 兼容 qBittorrent 原生字段名。
        val qbit =
            parseTransfer(
                JSONObject("""{"up_info_speed":2048,"dl_info_speed":1024,"status":"connected"}""")
            )
        assertEquals(2048L, qbit.uploadSpeed)
        assertEquals(1024L, qbit.downloadSpeed)
        assertEquals("connected", qbit.connectionStatus)

        val torrents =
            parseTorrents(
                JSONObject(
                    """{"items":[
                      {"hash":"aaa","name":"普通任务","state":"downloading","progress":0.6,"dlspeed":2048,"upspeed":1024,"size":1048576,"ratio":1.25,"purpose":"media"},
                      {"hash":"bbb","name":"刷流任务","state":"pausedDL","progress":60,"purpose":"brush","protection_reasons":["H&R 观察期"]}
                    ]}"""
                )
            )
        assertEquals(2, torrents.size)
        val normal = torrents.first()
        assertEquals(0.6f, normal.progress)
        assertFalse(normal.protected)
        assertFalse(normal.paused)
        assertEquals(2048L, normal.downloadSpeed)
        assertEquals(1024L, normal.uploadSpeed)
        assertEquals(1048576L, normal.size)
        assertEquals(1.25f, normal.ratio)
        val brush = torrents.last()
        assertEquals(0.6f, brush.progress)
        assertTrue(brush.protected)
        assertTrue(brush.paused)
        assertEquals(listOf("H&R 观察期"), brush.protectionReasons)
        assertTrue(isTorrentStatePaused("stoppedUP"))
        assertFalse(isTorrentStatePaused("uploading"))
    }

    @Test
    fun torrentPagingKeepsServerTotalsAndFiltersLegacyRowsBeforeSlicing() {
        val all = JSONArray()
        repeat(1001) { all.put(JSONObject().put("hash", "h$it").put("name", "Task $it")) }
        val legacy = JSONObject().put("items", all)
        val first = torrentPage(legacy, HubPager(30), "")
        assertEquals(30, first.page.size)
        assertTrue(first.page.more)
        assertEquals(1001L, first.total)
        val hit = torrentPage(legacy, HubPager(30), "task 1000")
        assertEquals("h1000", hit.page.single().hash)
        assertFalse(hit.page.more)
        val paged = JSONObject("""{"items":[{"hash":"h"}],"more":true,"total":31,
            "summary":{"total":1001,"active":75,"protected":120,"upspeed":51,"dlspeed":68}}""")
        val result = torrentPage(paged, HubPager(30), "task")
        assertEquals(1001L, result.total)
        assertEquals(31L, result.page.total)
        assertTrue(result.page.more)
        assertEquals(120, result.protected)
        assertEquals(75, result.active)
        assertEquals(68L, result.downloadSpeed)
    }

    @Test
    fun parsesBrushOverviewTasksCandidatesAndRuns() {
        val overview =
            parseBrushOverview(
                JSONObject(
                    """{
                      "reasons":{"budget_low":"预算接近上限"},
                      "policies":[{
                        "id":1,"name":"主策略","revision":4,"status":"active","reason":"budget_low",
                        "scan_enabled":true,"add_enabled":true,"cleanup_enabled":false,
                        "policy_committed_bytes":1073741824,
                        "active_tasks":2,"seeding_tasks":1,"downloading_tasks":1,
                        "summary":{"upload_bps":1048576,"uploaded":536870912,"tasks":2,"downloading":1},
                        "downloader_traffic":{"uploaded_bytes":536870912,"downloaded_bytes":268435456},
                        "config":{"policy_budget_bytes":2147483648,"reserve_bytes":1073741824},
                        "budget":{"committed_bytes":1073741824}
                      }]
                    }"""
                )
            )
        val policy = overview.policies.single()
        assertEquals(1L, policy.id)
        assertEquals(4L, policy.revision)
        assertEquals("预算接近上限", policy.reason)
        assertTrue(policy.scanEnabled)
        assertTrue(policy.addEnabled)
        assertFalse(policy.cleanupEnabled)
        assertEquals(1073741824L, policy.committedBytes)
        assertEquals(2147483648L, policy.budgetBytes)
        assertEquals(1073741824L, policy.reserveBytes)
        assertEquals(2, policy.activeTasks)
        assertEquals(1048576L, policy.uploadBps)
        assertEquals(536870912L, policy.uploadedBytes)
        assertEquals(268435456L, policy.downloadedBytes)
        assertEquals(1048576L, overview.totalUploadBps)
        assertEquals(536870912L, overview.totalUploadedBytes)
        assertEquals(268435456L, overview.totalDownloadedBytes)
        assertEquals("预算接近上限", overview.reasons["budget_low"])

        val tasks =
            parseBrushTasks(
                JSONObject(
                    """{"items":[{"id":9,"policy_id":1,"revision":2,"state":"seeding","hold":true,
                      "title":"种子A","size":1048576,"hr_status":"pending","protection_reasons":["H&R"],
                      "observation":{"upload_bps":2048,"uploaded":4096,"downloaded":1024,"ratio":2.5,"progress":0.75}}]}"""
                )
            )
        val task = tasks.single()
        assertEquals(9L, task.id)
        assertEquals(1L, task.policyId)
        assertEquals(2L, task.revision)
        assertTrue(task.hold)
        assertEquals("种子A", task.title)
        assertEquals(1048576L, task.size)
        assertEquals("pending", task.hrStatus)
        assertEquals(listOf("H&R"), task.protectionReasons)
        assertEquals(2048L, task.uploadBps)
        assertEquals(4096L, task.uploadedBytes)
        assertEquals(1024L, task.downloadedBytes)
        assertEquals(2.5f, task.ratio)
        assertEquals(0.75f, task.progress)

        val candidates =
            parseBrushCandidates(
                JSONObject(
                    """{"items":[{"id":"c1","title":"候选A","site":"站点","size":1024,"seeders":5,"leechers":2,
                      "status":"pending","reason":"等待","policy_id":1,"created_at":1700000000}]}"""
                )
            )
        val candidate = candidates.single()
        assertEquals("c1", candidate.id)
        assertEquals("候选A", candidate.title)
        assertEquals("站点", candidate.site)
        assertEquals(1024L, candidate.size)
        assertEquals(5, candidate.seeders)
        assertEquals(2, candidate.leechers)
        assertEquals("pending", candidate.status)
        assertEquals(1L, candidate.policyId)
        assertEquals(1700000000000L, candidate.createdAt)

        val runs =
            parseBrushRuns(
                JSONObject(
                    """{"items":[{"id":"r1","policy_id":1,"policy_name":"主策略","status":"success",
                      "started_at":1700000000,"duration_ms":1500,"scanned":10,"candidate_count":3,"message":"ok"}]}"""
                )
            )
        val run = runs.single()
        assertEquals("r1", run.id)
        assertEquals("主策略", run.policyName)
        assertEquals("success", run.status)
        assertEquals(1700000000000L, run.startedAt)
        assertEquals(1500L, run.durationMs)
        assertEquals(10, run.scanned)
        assertEquals(3, run.candidates)
    }

    @Test
    fun parsesPlaybackProtectionAndStatusSummary() {
        val protection =
            parsePlaybackProtection(
                JSONObject(
                    """{
                      "enabled":true,"upload_limit":5242880,"restore_delay":90,"protect_unknown":true,
                      "sources":[{"name":"plex","type":"plex"},"emby"],
                      "state":{"status":"playing","trigger_count":2,"remaining_seconds":0,"stale":false,
                        "restore_pending":false,"observations":[1,2,3]},
                      "events":[{"at":1700000000,"event":"playback_started","message":"Plex 开始播放"}]
                    }"""
                )
            )
        assertTrue(protection.enabled)
        assertEquals(5242880L, protection.uploadLimitBytes)
        assertEquals("5.0 MiB/s", protection.uploadLimitText)
        assertEquals(90L, protection.restoreDelaySeconds)
        assertTrue(protection.protectUnknown)
        assertEquals(2, protection.triggerCount)
        assertEquals("3 项观测", protection.observations)
        assertEquals(listOf("plex", "emby"), protection.sources.map { it.name })
        assertEquals("playback_started", protection.events.single().label)
        assertEquals(1700000000000L, protection.events.single().at)
        assertEquals("播放限速生效中" to "warning", protectionStatus(protection))

        // 未启用与空字段安全降级。
        val disabled = parsePlaybackProtection(JSONObject())
        assertFalse(disabled.enabled)
        assertEquals("" to "", disabled.uploadLimitText to disabled.status)
        assertEquals("未启用" to "muted", protectionStatus(disabled))
    }

    @Test
    fun parsesSiteAnalyticsSitesSnapshotsMessagesResourcesAndRuns() {
        val analytics =
            parseSiteAnalytics(
                JSONObject(
                    """{
                      "summary":{"total_upload_bytes":1000,"total_download_bytes":200,
                        "total_seeding_size_bytes":500,"total_seeding_count":4,"total_bonus":123.5,
                        "period_upload_delta_bytes":-10,"period_download_delta_bytes":5,"period_bonus_delta":2.5},
                      "daily_totals":[
                        {"day":"2024-01-02","upload_delta_bytes":100,"download_delta_bytes":20,"bonus_delta":1.5},
                        {"day":"2024-01-03","upload_delta_bytes":-10,"download_delta_bytes":0,"bonus_delta":2.5}
                      ],
                      "sites":[{"site_id":1,"name":"站点A",
                        "latest":{"upload_bytes":1000,"download_bytes":200,"ratio":2.0,"bonus":123.5,
                          "seeding_count":4,"seeding_size_bytes":500,"unread_message_count":1,"user_level":"Power User"},
                        "period_delta":{"upload_delta_bytes":90},
                        "health":{"status":"ok"},
                        "series":[{"day":"2024-01-02","upload_bytes":100,"bonus":1.5},
                                  {"day":"2024-01-03","upload_bytes":200,"bonus":2.5}]}]
                    }"""
                )
            )
        assertEquals(1000L, analytics.summary.totalUploadBytes)
        assertEquals(200L, analytics.summary.totalDownloadBytes)
        assertEquals(4, analytics.summary.totalSeedingCount)
        assertEquals(-10L, analytics.summary.periodUploadDeltaBytes)
        assertEquals(2.5, analytics.summary.periodBonusDelta, 0.001)
        assertEquals(2, analytics.dailyTotals.size)
        assertEquals(100L, analytics.dailyTotals.first().uploadDeltaBytes)
        val entry = analytics.sites.single()
        assertEquals(1L, entry.siteId)
        assertEquals("站点A", entry.name)
        assertEquals(1000L, entry.uploadBytes)
        assertEquals("Power User", entry.userLevel)
        assertEquals(90L, entry.periodUploadDelta)
        assertEquals("ok", entry.health)
        assertEquals(2, entry.series.size)
        assertEquals(200L, entry.series.last().uploadBytes)

        val sites =
            parseTrackerSites(
                JSONObject(
                    """{"items":[
                      {"site":{"id":1,"name":"站点A","domain":"a.example","adapter":"mteam","is_active":true,
                        "enable_checkin":true,"capabilities":["checkin","message"]},
                       "latest_snapshot":{"upload_bytes":1000,"download_bytes":200,"ratio":2.0,"bonus":123.5,
                        "seeding_count":4,"seeding_size_bytes":500,"unread_message_count":2,"user_level":"Power User"},
                       "statistic":{"last_status":"ok","average_latency_ms":420,"consecutive_failures":0},
                       "latest_actions":[{"action_type":"check-in","status":"ok","message":"已签到"}]},
                      {"site":{"id":2,"name":"站点B","is_active":false},"latest_snapshot":null}
                    ]}"""
                )
            )
        assertEquals(2, sites.size)
        val site = sites.first()
        assertEquals("站点A", site.name)
        assertEquals("a.example", site.domain)
        assertEquals("mteam", site.adapter)
        assertTrue(site.active)
        assertTrue(site.enableCheckin)
        assertEquals(listOf("checkin", "message"), site.capabilities)
        assertEquals(1000L, site.uploadBytes)
        assertEquals(2.0, site.ratio, 0.001)
        assertEquals(123.5, site.bonus, 0.001)
        assertEquals(2, site.unreadMessageCount)
        assertEquals("Power User", site.userLevel)
        assertEquals("ok", site.lastStatus)
        assertEquals(420L, site.averageLatencyMs)
        assertTrue(site.hasSnapshot)
        assertTrue(site.latestActions.single().contains("已签到"))
        val disabled = sites.last()
        assertFalse(disabled.active)
        assertFalse(disabled.hasSnapshot)
        assertEquals("已停用" to "muted", siteHealthState(disabled))
        assertEquals("正常" to "ok", siteHealthState(site))

        // 分析接口 404 时降级为站点列表汇总。
        val summary = summarizeSites(sites)
        assertEquals(1000L, summary.totalUploadBytes)
        assertEquals(200L, summary.totalDownloadBytes)
        assertEquals(123.5, summary.totalBonus, 0.001)
        assertEquals(4, summary.totalSeedingCount)

        val snapshots =
            parseSiteSnapshots(
                JSONObject(
                    """{"items":[{"collected_at":1700000000,"upload_bytes":500,"bonus":10.5,"seeding_count":2},
                      {"collected_at":"2024-01-02T03:04:05Z","upload_bytes":800,"bonus":20.5}]}"""
                )
            )
        assertEquals(2, snapshots.size)
        assertEquals(1700000000000L, snapshots.first().at)
        assertEquals(500L, snapshots.first().uploadBytes)
        assertEquals(10.5, snapshots.first().bonus, 0.001)

        val messages =
            parseSiteMessages(
                JSONObject(
                    """{"items":[
                      {"id":1,"title":"未读信","unread":true,"content":"内容A","created_at":1700000000},
                      {"id":2,"title":"已读信","is_read":true,"content":"内容B"}
                    ]}"""
                )
            )
        assertEquals(2, messages.size)
        assertTrue(messages.first().unread)
        assertEquals("内容A", messages.first().content)
        assertFalse(messages.last().unread)

        val resources =
            parseSiteResources(
                JSONObject(
                    """{"items":[
                      {"id":"r1","title":"资源A","size":2048,"seeders":5,"leechers":1,"promotion":"50%"},
                      {"id":"r2","title":"资源B","size":4096,"seeders":2,"leechers":0,"freeleech":true}
                    ]}"""
                )
            )
        assertEquals(2, resources.size)
        assertEquals("50%", resources.first().promotion)
        assertEquals("免费", resources.last().promotion)
        assertEquals(2048L, resources.first().size)

        val runs =
            parseSiteRuns(
                JSONObject(
                    """{"items":[{"id":5,"site_id":1,"action_type":"check-in","trigger_type":"schedule",
                      "run_day":"2024-01-02","status":"success","message":"签到成功","started_at":1700000000,
                      "duration_ms":420,"attempt_count":1}]}"""
                )
            )
        val run = runs.single()
        assertEquals(5L, run.id)
        assertEquals(1L, run.siteId)
        assertEquals("check-in", run.actionType)
        assertEquals("签到", siteActionLabel(run.actionType))
        assertEquals("刷新", siteActionLabel("refresh"))
        assertEquals("测试", siteActionLabel("test"))
        assertEquals("模拟登录", siteActionLabel("simulate-login"))
        assertEquals(420L, run.durationMs)
        assertEquals(1700000000000L, run.startedAt)
        assertEquals("420 ms", formatDurationMs(run.durationMs))
    }

    @Test
    fun trendChartHelpersHandleEmptyFlatAndNonFiniteData() {
        assertEquals(0f to 1f, homeTrendRange(emptyList()))
        val zero = homeTrendRange(listOf(0f, 0f, 0f))
        assertTrue(zero.first.isFinite() && zero.second.isFinite())
        assertTrue(zero.second > zero.first)
        val flat = homeTrendRange(listOf(5f, 5f, 5f))
        assertTrue(flat.first.isFinite() && flat.second.isFinite())
        assertTrue(flat.first < 5f && flat.second > 5f)
        val single = homeTrendRange(listOf(10f))
        assertTrue(single.first.isFinite() && single.second.isFinite())
        assertTrue(single.second > single.first)
        val normal = homeTrendRange(listOf(10f, 30f))
        assertEquals(10f to 30f, normal)
        val dirty = homeTrendRange(listOf(Float.NaN, Float.POSITIVE_INFINITY, 10f))
        assertTrue(dirty.first.isFinite() && dirty.second.isFinite())
        assertTrue(dirty.second > dirty.first)

        assertEquals(emptyList<Int>(), homeTrendTickIndexes(0))
        assertEquals(listOf(0), homeTrendTickIndexes(1))
        assertEquals(listOf(0, 1), homeTrendTickIndexes(2))
        assertEquals(listOf(0, 2, 4), homeTrendTickIndexes(5))
        assertEquals(listOf(0, 15, 29), homeTrendTickIndexes(30))
    }

    @Test
    fun parsesFlexibleTimestamps() {
        assertEquals(1700000000000L, parseFlexibleTimeMs(1700000000))
        assertEquals(1700000000000L, parseFlexibleTimeMs(1700000000000L))
        assertEquals(1700000000000L, parseFlexibleTimeMs("1700000000"))
        assertEquals(0L, parseFlexibleTimeMs(null))
        assertEquals(0L, parseFlexibleTimeMs("not-a-time"))
    }
}
