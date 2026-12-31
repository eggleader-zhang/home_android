package com.eggleader.home

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import java.util.Locale
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

private val SitesTabs = listOf("数据总览", "站点管理", "执行记录")

/** 站点数据总览汇总模型。 */
internal data class SiteAnalyticsSummary(
    val totalUploadBytes: Long,
    val totalDownloadBytes: Long,
    val totalSeedingSizeBytes: Long,
    val totalSeedingCount: Int,
    val totalBonus: Double,
    val periodUploadDeltaBytes: Long,
    val periodDownloadDeltaBytes: Long,
    val periodBonusDelta: Double,
)

/** 全站每日增量模型。 */
internal data class SiteDailyTotal(
    val day: String,
    val uploadDeltaBytes: Long,
    val downloadDeltaBytes: Long,
    val bonusDelta: Double,
)

/** 单站趋势点模型。 */
internal data class SiteSeriesPoint(
    val day: String,
    val uploadBytes: Long,
    val bonus: Double,
)

/** 站点统计中的单站条目模型。 */
internal data class SiteAnalyticsEntry(
    val siteId: Long,
    val name: String,
    val uploadBytes: Long,
    val downloadBytes: Long,
    val ratio: Double,
    val bonus: Double,
    val seedingCount: Int,
    val seedingSizeBytes: Long,
    val unreadMessageCount: Int,
    val userLevel: String,
    val periodUploadDelta: Long,
    val periodDownloadDelta: Long,
    val periodBonusDelta: Double,
    val health: String,
    val series: List<SiteSeriesPoint>,
)

/** 站点数据分析整体模型。 */
internal data class SiteAnalytics(
    val summary: SiteAnalyticsSummary,
    val dailyTotals: List<SiteDailyTotal>,
    val sites: List<SiteAnalyticsEntry>,
)

/** 解析站点趋势序列，兼容数组、对象映射与嵌套 day/value 结构。 */
internal fun parseSiteSeries(value: Any?): List<SiteSeriesPoint> {
    val list = ArrayList<SiteSeriesPoint>()
    fun parseArray(array: JSONArray) {
        for (i in 0 until array.length()) {
            when (val item = array.opt(i)) {
                is Number -> list.add(SiteSeriesPoint("", item.toLong(), item.toDouble()))
                is String -> item.toLongOrNull()?.let { list.add(SiteSeriesPoint("", it, it.toDouble())) }
                is JSONObject -> {
                    val day = item.anyString("day", "date", "label")
                    val upload =
                        item.anyLong(
                                "upload_delta_bytes",
                                "upload_bytes",
                                "upload_delta",
                                "upload",
                                "total_upload",
                                "value",
                            )?.coerceAtLeast(0L) ?: 0L
                    val bonus =
                        item.anyDouble("bonus_delta", "bonus", "bonus_value", "points")
                            ?: 0.0
                    list.add(SiteSeriesPoint(day, upload, bonus))
                }
            }
        }
    }
    when (value) {
        is JSONArray -> parseArray(value)
        is JSONObject -> {
            val items = value.optJSONArray("items") ?: value.optJSONArray("series")
            if (items != null) parseArray(items)
            else
                value.keys().asSequence().sorted().forEach { key ->
                    val item = value.opt(key)
                    when (item) {
                        is Number -> list.add(SiteSeriesPoint(key, item.toLong(), item.toDouble()))
                        is String -> item.toLongOrNull()?.let { list.add(SiteSeriesPoint(key, it, it.toDouble())) }
                        is JSONObject -> {
                            val upload =
                                item.anyLong(
                                        "upload_delta_bytes",
                                        "upload_bytes",
                                        "upload",
                                        "value",
                                    )?.coerceAtLeast(0L) ?: 0L
                            val bonus =
                                item.anyDouble("bonus_delta", "bonus", "points") ?: 0.0
                            list.add(SiteSeriesPoint(key, upload, bonus))
                        }
                    }
                }
        }
    }
    return list
}

/** 解析站点分析接口，字段缺失时使用安全默认值。 */
internal fun parseSiteAnalytics(data: JSONObject): SiteAnalytics {
    val summaryObj = data.optJSONObject("summary") ?: data
    val summary =
        SiteAnalyticsSummary(
            totalUploadBytes =
                summaryObj.anyLong("total_upload_bytes", "upload_bytes", "total_upload")
                    ?.coerceAtLeast(0L) ?: 0L,
            totalDownloadBytes =
                summaryObj.anyLong("total_download_bytes", "download_bytes", "total_download")
                    ?.coerceAtLeast(0L) ?: 0L,
            totalSeedingSizeBytes =
                summaryObj.anyLong("total_seeding_size_bytes", "seeding_size_bytes", "seeding_size")
                    ?.coerceAtLeast(0L) ?: 0L,
            totalSeedingCount =
                (summaryObj.anyLong("total_seeding_count", "seeding_count") ?: 0L)
                    .coerceAtLeast(0L)
                    .toInt(),
            totalBonus =
                summaryObj.anyDouble("total_bonus", "bonus") ?: 0.0,
            periodUploadDeltaBytes =
                summaryObj.anyLong("period_upload_delta_bytes", "upload_delta_bytes", "upload_delta")
                    ?: 0L,
            periodDownloadDeltaBytes =
                summaryObj.anyLong(
                        "period_download_delta_bytes",
                        "download_delta_bytes",
                        "download_delta",
                    )
                    ?: 0L,
            periodBonusDelta =
                summaryObj.anyDouble("period_bonus_delta", "bonus_delta") ?: 0.0,
        )
    val dailyRows = jsonRows(data, "daily_totals", "daily", "trend")
    val dailyTotals =
        dailyRows.map { row ->
            SiteDailyTotal(
                day = row.anyString("day", "date", "label"),
                uploadDeltaBytes =
                    row.anyLong(
                            "upload_delta_bytes",
                            "upload_bytes",
                            "upload_delta",
                            "upload",
                        ) ?: 0L,
                downloadDeltaBytes =
                    row.anyLong(
                            "download_delta_bytes",
                            "download_bytes",
                            "download_delta",
                            "download",
                        ) ?: 0L,
                bonusDelta =
                    row.anyDouble("bonus_delta", "bonus", "bonus_delta_value") ?: 0.0,
            )
        }
    val siteRows = jsonRows(data, "sites", "items", "site_series")
    val sites =
        siteRows.mapNotNull { row ->
            val siteId = row.anyLong("site_id", "id") ?: return@mapNotNull null
            val latest =
                row.optJSONObject("latest")
                    ?: row.optJSONObject("latest_snapshot")
                    ?: row
            val period =
                row.optJSONObject("period_delta")
                    ?: row.optJSONObject("delta")
                    ?: JSONObject()
            val healthObj = row.optJSONObject("health")
            val health =
                when {
                    healthObj != null ->
                        healthObj.anyString("status", "state", "label", "message").ifBlank {
                            if (healthObj.anyBool(false, "ok", "healthy")) "ok" else ""
                        }
                    else -> row.anyString("health", "status")
                }
            SiteAnalyticsEntry(
                siteId = siteId,
                name = row.anyString("name", "site_name").ifBlank { latest.anyString("name") },
                uploadBytes =
                    latest.anyLong("upload_bytes", "upload", "total_upload")
                        ?.coerceAtLeast(0L) ?: 0L,
                downloadBytes =
                    latest.anyLong("download_bytes", "download", "total_download")
                        ?.coerceAtLeast(0L) ?: 0L,
                ratio = latest.anyDouble("ratio", "share_ratio") ?: 0.0,
                bonus = latest.anyDouble("bonus", "bonus_points") ?: 0.0,
                seedingCount =
                    (latest.anyLong("seeding_count", "seeding") ?: 0L)
                        .coerceAtLeast(0L)
                        .toInt(),
                seedingSizeBytes =
                    latest.anyLong("seeding_size_bytes", "seeding_size")
                        ?.coerceAtLeast(0L) ?: 0L,
                unreadMessageCount =
                    (latest.anyLong("unread_message_count", "unread_messages") ?: 0L)
                        .coerceAtLeast(0L)
                        .toInt(),
                userLevel = latest.anyString("user_level", "level"),
                periodUploadDelta =
                    period.anyLong(
                            "upload_delta_bytes",
                            "upload_bytes",
                            "upload_delta",
                            "upload",
                        ) ?: row.anyLong("period_upload_delta_bytes") ?: 0L,
                periodDownloadDelta =
                    period.anyLong(
                            "download_delta_bytes",
                            "download_bytes",
                            "download_delta",
                            "download",
                        ) ?: 0L,
                periodBonusDelta =
                    period.anyDouble("bonus_delta", "bonus")
                        ?: row.anyDouble("period_bonus_delta") ?: 0.0,
                health = health,
                series = parseSiteSeries(row.opt("series")),
            )
        }
    return SiteAnalytics(summary, dailyTotals, sites)
}

/** 站点能力列表/最新动作的宽容解析，支持数组字符串、对象与布尔映射。 */
internal fun parseJsonStringList(value: Any?): List<String> =
    when (value) {
        is JSONArray ->
            (0 until value.length()).mapNotNull { index ->
                when (val item = value.opt(index)) {
                    is String -> item.trim().takeIf { it.isNotBlank() }
                    is JSONObject ->
                        listOf(
                                item.anyString("action_type", "type", "action"),
                                hubStateLabel(item.anyString("status", "state")).takeIf {
                                    it.isNotBlank() && it != "未知"
                                }.orEmpty(),
                                item.anyString("message", "detail"),
                            )
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                            .takeIf { it.isNotBlank() }
                    else -> null
                }
            }
        is JSONObject ->
            value.keys().asSequence().filter { value.optBoolean(it, false) }.toList()
        is String -> value.split(',').map { it.trim() }.filter { it.isNotBlank() }
        else -> emptyList()
    }

/** 站点管理列表模型：对应后端 TrackerSiteOverviewRead。 */
data class TrackerSite(
    val id: Long,
    val name: String,
    val domain: String,
    val adapter: String,
    val active: Boolean,
    val enableCheckin: Boolean,
    val capabilities: List<String>,
    val uploadBytes: Long,
    val downloadBytes: Long,
    val ratio: Double,
    val bonus: Double,
    val seedingCount: Int,
    val seedingSizeBytes: Long,
    val unreadMessageCount: Int,
    val userLevel: String,
    val lastStatus: String,
    val averageLatencyMs: Long,
    val consecutiveFailures: Int,
    val hasSnapshot: Boolean,
    val latestActions: List<String>,
)

/** 解析 GET sites 列表，兼容 site/latest_snapshot/statistic 嵌套结构。 */
internal fun parseTrackerSites(data: JSONObject): List<TrackerSite> {
    val rows = jsonRows(data, "items", "sites", "results")
    return rows.mapNotNull { row ->
        val siteObj = row.optJSONObject("site") ?: row
        val id = siteObj.anyLong("id", "site_id") ?: return@mapNotNull null
        val snap = row.optJSONObject("latest_snapshot")
        val statistic = row.optJSONObject("statistic") ?: row.optJSONObject("stats")
        val actionsRaw = row.opt("latest_actions")
        val actions =
            when (actionsRaw) {
                is JSONArray -> parseJsonStringList(actionsRaw)
                else -> parseJsonStringList(actionsRaw)
            }
        TrackerSite(
            id = id,
            name = siteObj.anyString("name", "title").ifBlank { "站点 #$id" },
            domain = siteObj.anyString("domain", "url", "base_url"),
            adapter = siteObj.anyString("adapter", "type", "driver"),
            active = siteObj.anyBool(default = true, "is_active", "active", "enabled"),
            enableCheckin =
                siteObj.anyBool(false, "enable_checkin", "checkin_enabled", "check_in"),
            capabilities = parseJsonStringList(siteObj.opt("capabilities")),
            uploadBytes =
                snap?.anyLong("upload_bytes", "upload", "uploaded_bytes")
                    ?.coerceAtLeast(0L) ?: 0L,
            downloadBytes =
                snap?.anyLong("download_bytes", "download", "downloaded_bytes")
                    ?.coerceAtLeast(0L) ?: 0L,
            ratio = snap?.anyDouble("ratio", "share_ratio") ?: 0.0,
            bonus = snap?.anyDouble("bonus", "bonus_points") ?: 0.0,
            seedingCount =
                (snap?.anyLong("seeding_count", "seeding") ?: 0L)
                    .coerceAtLeast(0L)
                    .toInt(),
            seedingSizeBytes =
                snap?.anyLong("seeding_size_bytes", "seeding_size")
                    ?.coerceAtLeast(0L) ?: 0L,
            unreadMessageCount =
                (snap?.anyLong("unread_message_count", "unread_messages") ?: 0L)
                    .coerceAtLeast(0L)
                    .toInt(),
            userLevel = snap?.anyString("user_level", "level") ?: "",
            lastStatus =
                statistic?.anyString("last_status", "status", "state")
                    ?: snap?.anyString("last_status", "status")
                    ?: "",
            averageLatencyMs =
                statistic?.anyLong("average_latency_ms", "latency_ms", "avg_latency_ms")
                    ?.coerceAtLeast(0L) ?: 0L,
            consecutiveFailures =
                (statistic?.anyLong("consecutive_failures", "failures") ?: 0L)
                    .coerceAtLeast(0L)
                    .toInt(),
            hasSnapshot = snap != null,
            latestActions = actions,
        )
    }
}

/** 站点健康状态文案与分类，供卡片与徽标统一使用。 */
internal fun siteHealthState(site: TrackerSite, analyticsHealth: String = ""): Pair<String, String> {
    if (!site.active) return "已停用" to "muted"
    val raw = site.lastStatus.ifBlank { analyticsHealth }.trim().lowercase(Locale.ROOT)
    if (
        site.consecutiveFailures >= 3 ||
            raw in setOf("failed", "error", "fail", "auth_required", "unauthorized")
    )
        return (if (raw.contains("auth")) "需登录" else "异常") to "danger"
    if (
        site.consecutiveFailures > 0 ||
            raw in setOf("warning", "partial", "stale", "timeout", "degraded")
    )
        return "需关注" to "warning"
    if (raw.isBlank()) return "未检查" to "muted"
    return if (raw in setOf("ok", "success", "available", "normal", "healthy", "active"))
        "正常" to "ok"
    else friendlyState(raw) to "warning"
}

/** 当分析接口不可用时，基于站点列表汇总总上传、总下载、总做种与总魔力。 */
internal fun summarizeSites(sites: List<TrackerSite>): SiteAnalyticsSummary =
    SiteAnalyticsSummary(
        totalUploadBytes = sites.sumOf { it.uploadBytes },
        totalDownloadBytes = sites.sumOf { it.downloadBytes },
        totalSeedingSizeBytes = sites.sumOf { it.seedingSizeBytes },
        totalSeedingCount = sites.sumOf { it.seedingCount },
        totalBonus = sites.sumOf { it.bonus },
        periodUploadDeltaBytes = 0L,
        periodDownloadDeltaBytes = 0L,
        periodBonusDelta = 0.0,
    )

/** 站点历史快照模型。 */
internal data class SiteSnapshot(
    val at: Long,
    val uploadBytes: Long,
    val downloadBytes: Long,
    val ratio: Double,
    val bonus: Double,
    val seedingCount: Int,
    val seedingSizeBytes: Long,
)

/** 解析站点历史快照列表，兼容 items/snapshots 包装与嵌套 snapshot 对象。 */
internal fun parseSiteSnapshots(data: JSONObject): List<SiteSnapshot> {
    val rows = jsonRows(data, "items", "snapshots", "results")
    return rows.map { row ->
        val raw = row.optJSONObject("snapshot") ?: row
        SiteSnapshot(
            at = raw.anyTime("collected_at", "created_at", "recorded_at", "time", "at", "timestamp"),
            uploadBytes =
                raw.anyLong("upload_bytes", "upload", "uploaded_bytes", "total_upload")
                    ?.coerceAtLeast(0L) ?: 0L,
            downloadBytes =
                raw.anyLong("download_bytes", "download", "downloaded_bytes")
                    ?.coerceAtLeast(0L) ?: 0L,
            ratio = raw.anyDouble("ratio", "share_ratio") ?: 0.0,
            bonus = raw.anyDouble("bonus", "bonus_points") ?: 0.0,
            seedingCount =
                (raw.anyLong("seeding_count", "seeding") ?: 0L)
                    .coerceAtLeast(0L)
                    .toInt(),
            seedingSizeBytes =
                raw.anyLong("seeding_size_bytes", "seeding_size")
                    ?.coerceAtLeast(0L) ?: 0L,
        )
    }
}

/** M-Team 站内信模型。 */
internal data class SiteMessage(
    val id: String,
    val title: String,
    val unread: Boolean,
    val content: String,
    val at: Long,
)

/** 解析 M-Team 站内信列表，兼容 unread/is_read/read 多种字段。 */
internal fun parseSiteMessages(data: JSONObject): List<SiteMessage> {
    val rows = jsonRows(data, "items", "messages", "results")
    return rows.mapIndexed { index, row ->
        val unread =
            when {
                !row.isNull("unread") -> row.anyBool(false, "unread")
                !row.isNull("is_read") -> !row.anyBool(false, "is_read")
                !row.isNull("read") -> !row.anyBool(false, "read")
                else -> row.anyString("status").equals("unread", ignoreCase = true)
            }
        SiteMessage(
            id = row.anyString("id", "message_id").ifBlank { index.toString() },
            title = row.anyString("title", "subject", "name").ifBlank { "站内信 ${index + 1}" },
            unread = unread,
            content = row.anyString("content", "message", "body", "summary", "text"),
            at = row.anyTime("created_at", "sent_at", "time", "at", "date"),
        )
    }
}

/** M-Team 资源/做种模型。 */
internal data class SiteResource(
    val id: String,
    val title: String,
    val size: Long,
    val seeders: Int,
    val leechers: Int,
    val promotion: String,
)

/** 解析 M-Team 资源列表，兼容 resource 嵌套与促销倍率标签。 */
internal fun parseSiteResources(data: JSONObject): List<SiteResource> {
    val rows = jsonRows(data, "items", "resources", "results", "torrents")
    return rows.mapIndexed { index, row ->
        val raw = row.optJSONObject("resource") ?: row
        val promoRaw = raw.anyString("promotion", "promotion_label", "discount", "tag")
        val promotion =
            when {
                promoRaw.isNotBlank() -> promoRaw
                raw.anyBool(false, "freeleech", "free") -> "免费"
                raw.anyBool(false, "half_down", "half_leech") -> "半价"
                else -> ""
            }
        SiteResource(
            id = raw.anyString("id", "resource_id").ifBlank { index.toString() },
            title = raw.anyString("title", "name").ifBlank { "资源 ${index + 1}" },
            size = raw.anyLong("size", "size_bytes", "total_size")?.coerceAtLeast(0L) ?: 0L,
            seeders =
                (raw.anyLong("seeders", "seeding", "seed_count") ?: 0L)
                    .coerceAtLeast(0L)
                    .toInt(),
            leechers =
                (raw.anyLong("leechers", "downloading", "leech_count") ?: 0L)
                    .coerceAtLeast(0L)
                    .toInt(),
            promotion = promotion,
        )
    }
}

/** 站点执行记录模型，对应后端 SiteActionRunRead。 */
internal data class SiteActionRun(
    val id: Long,
    val siteId: Long,
    val actionType: String,
    val triggerType: String,
    val runDay: String,
    val status: String,
    val message: String,
    val startedAt: Long,
    val durationMs: Long,
    val attemptCount: Int,
)

/** 解析站点执行记录列表，兼容分页包装与多种时间字段。 */
internal fun parseSiteRuns(data: JSONObject): List<SiteActionRun> {
    val rows = jsonRows(data, "items", "runs", "results")
    return rows.mapNotNull { row ->
        val id = row.anyLong("id", "run_id") ?: return@mapNotNull null
        SiteActionRun(
            id = id,
            siteId = row.anyLong("site_id", "site")?.coerceAtLeast(0L) ?: 0L,
            actionType = row.anyString("action_type", "action", "type"),
            triggerType = row.anyString("trigger_type", "trigger"),
            runDay = row.anyString("run_day", "day", "date"),
            status = row.anyString("status", "state"),
            message = row.anyString("message", "error", "detail"),
            startedAt = row.anyTime("started_at", "started", "at", "time", "created_at"),
            durationMs = row.anyLong("duration_ms", "duration")?.coerceAtLeast(0L) ?: 0L,
            attemptCount =
                (row.anyLong("attempt_count", "attempts") ?: 1L).coerceAtLeast(0L).toInt(),
        )
    }
}

/** 站点动作类型中文标签。 */
internal fun siteActionLabel(actionType: String): String =
    when (actionType.trim().lowercase(Locale.ROOT)) {
        "check-in",
        "check_in",
        "checkin" -> "签到"
        "refresh" -> "刷新"
        "test",
        "connectivity",
        "connect" -> "测试"
        "simulate-login",
        "simulate_login" -> "模拟登录"
        else -> actionType.ifBlank { "未知动作" }
    }

/** 将毫秒时间按短日期展示，供趋势图刻度使用。 */
private fun chartDate(ms: Long): String =
    if (ms <= 0L) "" else stamp(ms).take(5)

/** 状态分类映射为主题颜色。 */
private fun stateColor(kind: String, tokens: HomeTokens): Color =
    when (kind) {
        "ok" -> tokens.success
        "running" -> tokens.accent
        "warning" -> tokens.warning
        "danger" -> tokens.danger
        else -> tokens.textTertiary
    }

/** 我的站点中心：数据总览、站点管理与执行记录三页签。 */
@Composable
fun SitesHub(ws: Workspace, feed: Feed, enabled: Boolean) {
    val tokens = LocalHomeTokens.current
    val repo = ws.repo
    var tab by remember { mutableStateOf("数据总览") }
    val version = feed.siteRevision
    val sites = feed.sites
    val sitesLoad: HubRemote<List<TrackerSite>> = when {
        sites.isNotEmpty() -> HubRemote.Ok(sites)
        feed.busy -> HubRemote.Loading
        feed.error.isNotEmpty() -> HubRemote.Error(feed.error)
        else -> HubRemote.Ok(emptyList())
    }
    var selectedSite by remember { mutableStateOf<TrackerSite?>(null) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HomePageHeader(
            eyebrow = "PT SITES / ANALYTICS",
            title = "我的站点",
            modifier = Modifier.fillMaxWidth(),
            rightContent = {
                IconButton({ ws.load() }) {
                    Icon(Icons.Rounded.Refresh, "刷新我的站点", tint = tokens.accent)
                }
            },
        )
        if (!repo.can("SITE_READ")) {
            HomeCard(accentBarColor = tokens.warning) {
                Text(
                    "当前账号暂无站点查看权限",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.textPrimary,
                )
                Detail("需要 SITE_READ 权限后才能查看站点统计、站点管理与执行记录。")
            }
        } else {
            HomeSectionTabs(
                items = SitesTabs,
                selected = tab,
                label = { it },
                onSelect = { tab = it },
                modifier = Modifier.fillMaxWidth(),
            )
            when (tab) {
                "数据总览" ->
                    SitesOverviewTab(ws, sites, sitesLoad, version, onRefresh = { ws.load() })
                "站点管理" ->
                    SitesManageTab(
                        ws = ws,
                        sites = sites,
                        sitesLoad = sitesLoad,
                        version = version,
                        onRefresh = { ws.load() },
                        onOpenSite = { selectedSite = it },
                    )
                else ->
                    SitesRunsTab(
                        ws = ws,
                        sites = sites,
                        sitesLoad = sitesLoad,
                        version = version,
                        onRefresh = { ws.load() },
                    )
            }
            if (feed.more && !feed.busy && tab == "站点管理") {
                OutlinedButton({ ws.load(more = true) }, Modifier.fillMaxWidth()) { Text("加载更多站点") }
            }
        }
    }
    selectedSite?.let { chosen ->
        val current = sites.firstOrNull { it.id == chosen.id } ?: chosen
        SiteDetailDialog(
            ws = ws,
            site = current,
            enabled = enabled,
            onDismiss = { selectedSite = null },
            onRefresh = { ws.load() },
        )
    }
}

/** 数据总览页签：周期切换、KPI、全站趋势图与 404 降级汇总。 */
@Composable
private fun SitesOverviewTab(
    ws: Workspace,
    sites: List<TrackerSite>,
    sitesLoad: HubRemote<List<TrackerSite>>,
    version: Any?,
    onRefresh: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    var days by remember { mutableIntStateOf(7) }
    var metric by remember { mutableStateOf("upload") }
    val analyticsLoad =
        rememberHubRemote("analytics-$days", version) {
            parseSiteAnalytics(ws.repo.read("sites/analytics?days=$days"))
        }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HomeSectionTabs(
            items = listOf(7, 30),
            selected = days,
            label = { "$it 天" },
            onSelect = { days = it },
            modifier = Modifier.fillMaxWidth(),
        )
        when (analyticsLoad) {
            HubRemote.Loading -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Detail("正在读取站点数据总览")
            }
            is HubRemote.Error -> {
                if (analyticsLoad.status == 401) {
                    FailureLine("登录凭据无效或已过期", onRefresh)
                } else {
                    // 404/旧后端降级：使用 GET sites 汇总总上传、总下载与总魔力。
                    when (sitesLoad) {
                        HubRemote.Loading -> {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Detail("趋势接口暂不可用，正在读取站点列表汇总")
                        }
                        is HubRemote.Error -> {
                            val message =
                                when (sitesLoad.status) {
                                    403 -> "当前账号无权查看站点数据"
                                    404 -> "站点列表接口需较新后端支持"
                                    else -> "站点列表读取失败 · ${sitesLoad.message}"
                                }
                            FailureLine(message, onRefresh)
                        }
                        is HubRemote.Ok -> {
                            val summary = summarizeSites(sites)
                            Detail("统计接口不可用，仅汇总已加载的 ${sites.size} 个站点。")
                            HubMetricGrid(
                                listOf(
                                    HubMetric(
                                        "已加载站点上传",
                                        humanBytes(summary.totalUploadBytes),
                                        "由站点列表汇总",
                                        tokens.accent,
                                    ),
                                    HubMetric(
                                        "总下载",
                                        humanBytes(summary.totalDownloadBytes),
                                        "由站点列表汇总",
                                        tokens.purple,
                                    ),
                                    HubMetric(
                                        "总做种量",
                                        humanBytes(summary.totalSeedingSizeBytes),
                                        "${summary.totalSeedingCount} 个做种",
                                        tokens.success,
                                    ),
                                    HubMetric(
                                        "总魔力/积分",
                                        formatBonus(summary.totalBonus),
                                        "周期数据不可用",
                                        tokens.warning,
                                    ),
                                )
                            )
                            HomeCard(accentBarColor = tokens.warning) {
                                Text(
                                    "趋势接口需较新后端支持",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.textPrimary,
                                )
                                Detail(
                                    "站点数据分析接口不可用，已降级为站点列表汇总；升级后端后可查看每日趋势图。"
                                )
                                TextButton(onClick = onRefresh) {
                                    Text("重新尝试", color = tokens.accent)
                                }
                            }
                        }
                    }
                }
            }
            is HubRemote.Ok -> {
                val analytics = analyticsLoad.value
                val summary = analytics.summary
                HubMetricGrid(
                    listOf(
                        HubMetric(
                            "全站总上传",
                            humanBytes(summary.totalUploadBytes),
                            "总下载 ${humanBytes(summary.totalDownloadBytes)}",
                            tokens.accent,
                        ),
                        HubMetric(
                            "周期上传净增",
                            signedBytes(summary.periodUploadDeltaBytes),
                            "周期下载 ${signedBytes(summary.periodDownloadDeltaBytes)}",
                            if (summary.periodUploadDeltaBytes >= 0L) tokens.success else tokens.warning,
                        ),
                        HubMetric(
                            "总做种量",
                            humanBytes(summary.totalSeedingSizeBytes),
                            "${summary.totalSeedingCount} 个做种",
                            tokens.purple,
                        ),
                        HubMetric(
                            "总魔力/积分",
                            formatBonus(summary.totalBonus),
                            "周期 ${signedBonus(summary.periodBonusDelta)}",
                            tokens.warning,
                        ),
                    )
                )
                val daily = analytics.dailyTotals
                val labels = daily.map { shortDay(it.day) }
                HomeCard(accentBarColor = tokens.accent) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            if (metric == "upload") "全站每日上传净增" else "全站每日魔力净增",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = tokens.textPrimary,
                        )
                        Text(
                            "近 $days 天",
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = HomeMonoFont
                                ),
                            color = tokens.textTertiary,
                        )
                    }
                    HomeSectionTabs(
                        items = listOf("upload", "bonus"),
                        selected = metric,
                        label = { if (it == "upload") "上传净增" else "魔力净增" },
                        onSelect = { metric = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (metric == "upload") {
                        val points = daily.map { it.uploadDeltaBytes.toFloat() }
                        val max = daily.maxOfOrNull { it.uploadDeltaBytes } ?: 0L
                        val current = daily.lastOrNull()?.uploadDeltaBytes ?: 0L
                        HomeTrendChart(
                            points = points,
                            labels = labels,
                            color = tokens.accent,
                            height = 160.dp,
                            maxText = if (max < 0L) signedBytes(max) else humanBytes(max),
                            currentText = signedBytes(current),
                            emptyText = "暂无每日上传趋势数据",
                        )
                    } else {
                        val points = daily.map { it.bonusDelta.toFloat() }
                        val max = daily.maxOfOrNull { it.bonusDelta } ?: 0.0
                        val current = daily.lastOrNull()?.bonusDelta ?: 0.0
                        HomeTrendChart(
                            points = points,
                            labels = labels,
                            color = tokens.purple,
                            height = 160.dp,
                            maxText = if (max < 0.0) signedBonus(max) else formatBonus(max),
                            currentText = signedBonus(current),
                            emptyText = "暂无每日魔力趋势数据",
                        )
                    }
                }
            }
        }
    }
}

/** 站点管理页签：站点卡片列表、聚合微趋势与点击打开详情。 */
@Composable
private fun SitesManageTab(
    ws: Workspace,
    sites: List<TrackerSite>,
    sitesLoad: HubRemote<List<TrackerSite>>,
    version: Any?,
    onRefresh: () -> Unit,
    onOpenSite: (TrackerSite) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    // 站点管理固定关联近 30 天序列作为每站微趋势；接口不可用时静默降级。
    val analyticsLoad =
        rememberHubRemote("analytics-manage", version) {
            parseSiteAnalytics(ws.repo.read("sites/analytics?days=30"))
        }
    val analyticsBySite =
        ((analyticsLoad as? HubRemote.Ok)?.value?.sites).orEmpty().associateBy { it.siteId }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (sitesLoad) {
            HubRemote.Loading -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Detail("正在读取站点列表")
            }
            is HubRemote.Error -> {
                val message =
                    when (sitesLoad.status) {
                        403 -> "当前账号无权查看站点列表"
                        404 -> "站点列表接口需较新后端支持"
                        else -> "站点列表读取失败 · ${sitesLoad.message}"
                    }
                FailureLine(message, onRefresh)
            }
            is HubRemote.Ok -> {
                if (sites.isEmpty()) {
                    HomeCard(accentBarColor = tokens.border) {
                        Text(
                            "暂无站点",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.textPrimary,
                        )
                        Detail("请先在网页端添加 PT 站点并完成登录配置。")
                    }
                } else {
                    val healthKinds =
                        sites.map { siteHealthState(it, analyticsBySite[it.id]?.health.orEmpty()).second }
                    Text(
                        "已加载 ${sites.size} 个站点 · 正常 ${healthKinds.count { it == "ok" }} · 需关注 ${healthKinds.count { it == "warning" }} · 异常 ${healthKinds.count { it == "danger" }}",
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont
                            ),
                        color = tokens.textTertiary,
                    )
                    if (analyticsLoad is HubRemote.Error) {
                        Detail("站点微趋势暂不可用，需要较新后端支持 analytics 接口。")
                    }
                    sites.forEach { site ->
                        key(site.id) {
                            SiteManageCard(
                                site = site,
                                analytics = analyticsBySite[site.id],
                                onClick = { onOpenSite(site) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 站点管理卡片：左侧语义状态条、徽标、等宽指标与内嵌微趋势。 */
@Composable
private fun SiteManageCard(
    site: TrackerSite,
    analytics: SiteAnalyticsEntry?,
    onClick: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val health = siteHealthState(site, analytics?.health.orEmpty())
    val tone = stateColor(health.second, tokens)
    val badgeText = if (site.enableCheckin) "签到 · ${health.first}" else "健康 · ${health.first}"
    val series = analytics?.series.orEmpty()
    val uploadPoints = series.map { it.uploadBytes.toFloat() }
    val bonusPoints = series.map { it.bonus.toFloat() }
    val points =
        if (uploadPoints.any { it != 0f }) uploadPoints
        else if (bonusPoints.any { it != 0f }) bonusPoints
        else uploadPoints
    val shape = RoundedCornerShape(tokens.cardRadius)
    Box(Modifier.fillMaxWidth().clip(shape)) {
        HomeCard(onClick = onClick) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        site.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta =
                        buildList {
                                if (site.domain.isNotBlank()) add(site.domain)
                                if (site.adapter.isNotBlank()) add(site.adapter)
                                if (site.userLevel.isNotBlank()) add("等级 ${site.userLevel}")
                                add("站点 #${site.id}")
                            }
                            .joinToString(" · ")
                    Text(
                        meta,
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont
                            ),
                        color = tokens.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                HomeBadge(text = badgeText, color = tone, dot = true, mono = true)
            }
            if (site.unreadMessageCount > 0 || !site.active)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (!site.active)
                        HomeBadge("已停用", tokens.textTertiary, mono = true)
                    if (site.unreadMessageCount > 0)
                        HomeBadge("未读 ${site.unreadMessageCount}", tokens.warning, mono = true)
                }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SiteMetric("上传", humanBytes(site.uploadBytes), Modifier.weight(1f))
                SiteMetric("下载", humanBytes(site.downloadBytes), Modifier.weight(1f))
                SiteMetric("分享率", formatRatio(site.ratio), Modifier.weight(1f))
                SiteMetric("魔力", formatBonus(site.bonus), Modifier.weight(1f))
            }
            val detail =
                buildList {
                        if (site.hasSnapshot) {
                            add("做种 ${site.seedingCount}")
                            add(humanBytes(site.seedingSizeBytes))
                        } else add("暂无快照")
                        if (site.averageLatencyMs > 0L) add("延迟 ${site.averageLatencyMs} ms")
                        if (site.consecutiveFailures > 0)
                            add("连续失败 ${site.consecutiveFailures} 次")
                    }
                    .joinToString(" · ")
            Text(
                detail,
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        fontFamily = HomeMonoFont
                    ),
                color =
                    if (site.consecutiveFailures > 0) tokens.danger else tokens.textTertiary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (site.latestActions.isNotEmpty())
                Text(
                    "最近动作 · ${site.latestActions.take(2).joinToString("、")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            if (points.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "近 30 天上传微趋势",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textTertiary,
                    )
                    HomeSparkline(
                        points = points,
                        color = tone,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        // 左侧 3dp 语义状态条，保持 Cyberpunk 直角与 Liquid 圆角裁切一致。
        Canvas(Modifier.matchParentSize()) {
            drawRect(color = tone, size = Size(3.dp.toPx(), size.height))
        }
    }
}

/** 站点等宽 KPI 小列。 */
@Composable
private fun SiteMetric(label: String, value: String, modifier: Modifier = Modifier) {
    val tokens = LocalHomeTokens.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = tokens.textTertiary,
            maxLines = 1,
        )
        Text(
            value,
            style =
                MaterialTheme.typography.labelSmall.copy(
                    fontFamily = HomeMonoFont,
                    fontWeight = FontWeight.Bold,
                ),
            color = tokens.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 站点详情弹窗：趋势详情、快捷操作与 M-Team 专属站内信/资源。 */
@Composable
private fun SiteDetailDialog(
    ws: Workspace,
    site: TrackerSite,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    var tick by remember(site.id) { mutableIntStateOf(0) }
    var chartMetric by remember(site.id) { mutableStateOf("upload") }
    var mteamTab by remember(site.id) { mutableStateOf("messages") }
    var busyAction by remember(site.id) { mutableStateOf("") }
    var actionMessage by remember(site.id) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val canControl = ws.repo.can("SITE_CONTROL")
    val isMTeam =
        site.adapter.equals("mteam", ignoreCase = true) ||
            site.domain.contains("m-team", ignoreCase = true)
    val health = siteHealthState(site)
    val tone = stateColor(health.second, tokens)
    val snapshots = rememberHubPager(site.id, 90)
    val snapshotsLoad =
        rememberHubRemote("snapshots-${site.id}" to snapshots.page, tick) {
            snapshots.parse(ws.repo.read(snapshots.path("sites/${site.id}/snapshots")), ::parseSiteSnapshots)
        }
    fun runAction(action: String, label: String) {
        if (!enabled || !canControl || busyAction.isNotBlank()) return
        busyAction = action
        actionMessage = "正在$label…"
        scope.launch {
            try {
                // 站点快捷操作只发送空 JSON 对象，由后端校验权限与执行条件。
                ws.repo.write("sites/${site.id}/$action", JSONObject(), "POST")
                actionMessage = "$label 请求已提交"
                ws.feedback.value = "${site.name} · $label 已提交"
                tick++
                onRefresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val hint =
                    when ((e as? Fault)?.status) {
                        403 -> "当前账号没有站点控制权限"
                        404 -> "后端不支持该站点操作"
                        else -> e.friendly()
                    }
                actionMessage = "操作未确认 · $hint"
                ws.feedback.value = actionMessage
            } finally {
                busyAction = ""
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (busyAction.isBlank()) onDismiss() },
        containerColor = tokens.bgDialog,
        shape = RoundedCornerShape(tokens.cardRadius),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    site.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    HomeBadge(
                        text = health.first,
                        color = tone,
                        dot = true,
                        mono = true,
                    )
                    if (site.domain.isNotBlank())
                        Text(
                            site.domain,
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = HomeMonoFont
                                ),
                            color = tokens.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                }
            }
        },
        text = {
            Column(
                Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "趋势详情",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                HomeSectionTabs(
                    items = listOf("upload", "bonus"),
                    selected = chartMetric,
                    label = { if (it == "upload") "上传量" else "魔力" },
                    onSelect = { chartMetric = it },
                    modifier = Modifier.fillMaxWidth(),
                )
                when (snapshotsLoad) {
                    HubRemote.Loading -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Detail("正在读取历史快照")
                    }
                    is HubRemote.Error -> {
                        val message =
                            when (snapshotsLoad.status) {
                                403 -> "当前账号无权查看该站历史快照"
                                404 -> "该站历史快照接口需较新后端支持"
                                else -> "历史快照读取失败 · ${snapshotsLoad.message}"
                            }
                        FailureLine(message) { tick++ }
                    }
                    is HubRemote.Ok -> {
                        val sorted = snapshotsLoad.value.sortedBy { it.at }
                        if (sorted.isEmpty()) {
                            Detail("暂无历史快照")
                        } else {
                            val labels = sorted.map { chartDate(it.at) }
                            val activeLabels =
                                if (labels.any { it.isNotBlank() }) labels else emptyList()
                            if (chartMetric == "upload") {
                                val max = sorted.maxOfOrNull { it.uploadBytes } ?: 0L
                                val current = sorted.lastOrNull()?.uploadBytes ?: 0L
                                HomeTrendChart(
                                    points = sorted.map { it.uploadBytes.toFloat() },
                                    labels = activeLabels,
                                    color = tokens.accent,
                                    height = 140.dp,
                                    maxText = humanBytes(max),
                                    currentText = humanBytes(current),
                                    emptyText = "暂无上传快照",
                                )
                            } else {
                                val max = sorted.maxOfOrNull { it.bonus } ?: 0.0
                                val current = sorted.lastOrNull()?.bonus ?: 0.0
                                HomeTrendChart(
                                    points = sorted.map { it.bonus.toFloat() },
                                    labels = activeLabels,
                                    color = tokens.purple,
                                    height = 140.dp,
                                    maxText = formatBonus(max),
                                    currentText = formatBonus(current),
                                    emptyText = "暂无魔力快照",
                                )
                            }
                        }
                    }
                }
                snapshots.Controls(snapshotsLoad)
                HorizontalDivider(color = tokens.borderLight)
                Text(
                    "快捷操作",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                if (canControl) {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val actionEnabled = enabled && busyAction.isBlank()
                        OutlinedButton(
                            onClick = { runAction("check-in", "签到") },
                            enabled = actionEnabled,
                            shape = RoundedCornerShape(tokens.controlRadius),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                if (busyAction == "check-in") "签到中" else "签到",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (actionEnabled) tokens.accent else tokens.textTertiary,
                            )
                        }
                        OutlinedButton(
                            onClick = { runAction("refresh", "刷新数据") },
                            enabled = actionEnabled,
                            shape = RoundedCornerShape(tokens.controlRadius),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                if (busyAction == "refresh") "刷新中" else "刷新数据",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (actionEnabled) tokens.accent else tokens.textTertiary,
                            )
                        }
                        OutlinedButton(
                            onClick = { runAction("test", "连通测试") },
                            enabled = actionEnabled,
                            shape = RoundedCornerShape(tokens.controlRadius),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                if (busyAction == "test") "测试中" else "连通测试",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (actionEnabled) tokens.accent else tokens.textTertiary,
                            )
                        }
                    }
                    if (busyAction.isNotBlank() || actionMessage.isNotBlank())
                        Text(
                            actionMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color =
                                if (actionMessage.startsWith("操作未确认")) tokens.warning
                                else tokens.textSecondary,
                        )
                } else {
                    Detail("只读 · 站点操作需要 SITE_CONTROL 权限。")
                }
                if (isMTeam) {
                    HorizontalDivider(color = tokens.borderLight)
                    Text(
                        "M-Team 专属",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    HomeSectionTabs(
                        items = listOf("messages", "resources"),
                        selected = mteamTab,
                        label = { if (it == "messages") "站内信" else "做种/资源" },
                        onSelect = { mteamTab = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (mteamTab == "messages")
                        MTeamMessagesSection(ws, site.id, tick)
                    else MTeamResourcesSection(ws, site.id, tick)
                }
            }
        },
        confirmButton = {
            TextButton({ if (busyAction.isBlank()) onDismiss() }) {
                Text("关闭", color = tokens.accent)
            }
        },
    )
}

/** M-Team 站内信只读子区，403/404 优雅降级。 */
@Composable
private fun MTeamMessagesSection(ws: Workspace, siteId: Long, tick: Int) {
    val tokens = LocalHomeTokens.current
    val pager = rememberHubPager(siteId, 50)
    val load =
        rememberHubRemote("messages-$siteId" to pager.page, tick) {
            pager.parse(ws.repo.read(pager.path("sites/$siteId/messages")), ::parseSiteMessages)
        }
    when (load) {
        HubRemote.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取站内信")
        }
        is HubRemote.Error -> {
            val message =
                when (load.status) {
                    403 -> "当前账号无权查看该站站内信"
                    404 -> "站内信接口需较新后端支持"
                    else -> "站内信读取失败 · ${load.message}"
                }
            Detail(message, error = load.status !in setOf(403, 404))
        }
        is HubRemote.Ok -> {
            val messages = load.value
            if (messages.isEmpty()) {
                Detail("暂无站内信")
            } else {
                messages.forEach { message ->
                    key(message.id) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    message.title,
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight =
                                        if (message.unread) FontWeight.Bold else FontWeight.Normal,
                                    color = tokens.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (message.unread)
                                    HomeBadge("未读", tokens.warning, dot = true, mono = true)
                            }
                            if (message.content.isNotBlank())
                                Text(
                                    message.content,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.textSecondary,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            if (message.at > 0L)
                                Text(
                                    stamp(message.at),
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = HomeMonoFont
                                        ),
                                    color = tokens.textTertiary,
                                )
                        }
                    }
                }
            }
        }
    }
    pager.Controls(load)
}

/** M-Team 做种/资源只读子区，展示大小、做种/下载数与促销倍率标签。 */
@Composable
private fun MTeamResourcesSection(ws: Workspace, siteId: Long, tick: Int) {
    val tokens = LocalHomeTokens.current
    val pager = rememberHubPager(siteId)
    val load =
        rememberHubRemote("resources-$siteId" to pager.page, tick) {
            pager.parse(ws.repo.read(pager.path("sites/$siteId/resources", true)), ::parseSiteResources)
        }
    when (load) {
        HubRemote.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取资源列表")
        }
        is HubRemote.Error -> {
            val message =
                when (load.status) {
                    403 -> "当前账号无权查看该站资源列表"
                    404 -> "资源列表接口需较新后端支持"
                    else -> "资源列表读取失败 · ${load.message}"
                }
            Detail(message, error = load.status !in setOf(403, 404))
        }
        is HubRemote.Ok -> {
            val resources = load.value
            if (resources.isEmpty()) {
                Detail("暂无做种/资源数据")
            } else {
                resources.forEach { resource ->
                    key(resource.id) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    resource.title,
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (resource.promotion.isNotBlank())
                                    HomeBadge(
                                        text = resource.promotion,
                                        color = tokens.purple,
                                        mono = true,
                                    )
                            }
                            Text(
                                "大小 ${humanBytes(resource.size)} · 做种 ${resource.seeders} · 下载 ${resource.leechers}",
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.textSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
    pager.Controls(load)
}

/** 执行记录页签：站点名映射、动作类型、状态徽标、耗时与可展开消息。 */
@Composable
private fun SitesRunsTab(
    ws: Workspace,
    sites: List<TrackerSite>,
    sitesLoad: HubRemote<List<TrackerSite>>,
    version: Any?,
    onRefresh: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val names = rememberHubRemote("site-options", version) {
        jsonRows(ws.repo.read("sites/options")).associate { it.getLong("id") to it.getString("name") }
    }
    val siteNames = (names as? HubRemote.Ok)?.value ?: sites.associate { it.id to it.name }
    var site by remember { mutableLongStateOf(0) }
    var state by remember { mutableStateOf("") }
    val pager = rememberHubPager(site to state, 50)
    val load = rememberHubRemote(Triple(site, state, pager.page), version) {
        val route = pager.path("sites/runs") + (if (site > 0) "&site_id=$site" else "") +
            (if (state.isNotBlank()) "&status=$state" else "")
        pager.parse(ws.repo.read(route), ::parseSiteRuns)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HomeSectionTabs(items = listOf(0L) + siteNames.keys, selected = site,
            label = { siteNames[it] ?: "全部站点" }, onSelect = { site = it }, modifier = Modifier.fillMaxWidth())
        val filters = mapOf("" to "全部状态", "success" to "成功", "failed" to "失败",
            "running" to "执行中", "already_done" to "已执行", "unsupported" to "不支持")
        HomeSectionTabs(items = filters.keys.toList(), selected = state,
            label = { filters.getValue(it) }, onSelect = { state = it }, modifier = Modifier.fillMaxWidth())
        when (load) {
            HubRemote.Loading -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Detail("正在读取站点执行记录")
            }
            is HubRemote.Error -> {
                val message =
                    when (load.status) {
                        403 -> "当前账号无权查看站点执行记录"
                        404 -> "站点执行记录接口需较新后端支持"
                        else -> "站点执行记录读取失败 · ${load.message}"
                    }
                FailureLine(message, onRefresh)
            }
            is HubRemote.Ok -> {
                val runs = load.value
                if (runs.isEmpty()) {
                    HomeCard(accentBarColor = tokens.border) {
                        Text(
                            "暂无站点执行记录",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.textPrimary,
                        )
                        Detail("签到、刷新、连通测试与模拟登录执行后会出现在这里。")
                    }
                } else {
                    if (sitesLoad is HubRemote.Error)
                        Detail("站点列表暂不可用，站点名称将使用编号回退。")
                    runs.forEach { run ->
                        key(run.id) {
                            SiteRunCard(
                                run = run,
                                siteName = siteNames[run.siteId] ?: "站点 #${run.siteId}",
                            )
                        }
                    }
                }
            }
        }
        pager.Controls(load)
    }
}

/** 单条站点执行记录卡片，点击可展开完整 message 与错误信息。 */
@Composable
private fun SiteRunCard(run: SiteActionRun, siteName: String) {
    val tokens = LocalHomeTokens.current
    var expanded by remember(run.id) { mutableStateOf(false) }
    val tone = stateColor(hubStateKind(run.status), tokens)
    val timeText =
        if (run.startedAt > 0L) stamp(run.startedAt) else run.runDay.ifBlank { "—" }
    HomeCard(accentBarColor = tone, onClick = { expanded = !expanded }) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                siteName,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = tokens.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            HomeBadge(
                text = siteActionLabel(run.actionType),
                color = tokens.accent,
                mono = true,
            )
            HomeBadge(
                text = hubStateLabel(run.status),
                color = tone,
                dot = true,
                mono = true,
            )
        }
        Text(
            "耗时 ${formatDurationMs(run.durationMs)} · 时间 $timeText" +
                if (run.attemptCount > 1) " · 尝试 ${run.attemptCount} 次" else "",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
            color = tokens.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (run.message.isNotBlank())
            Text(
                run.message,
                style = MaterialTheme.typography.bodySmall,
                color = if (expanded) tokens.textPrimary else tokens.textSecondary,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
        if (expanded) {
            Text(
                "记录 #${run.id} · 动作 ${run.actionType.ifBlank { "—" }} · 触发 ${run.triggerType.ifBlank { "—" }} · 日期 ${run.runDay.ifBlank { "—" }}",
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        fontFamily = HomeMonoFont
                    ),
                color = tokens.textTertiary,
            )
        } else {
            Text(
                "点击展开完整信息",
                style = MaterialTheme.typography.labelSmall,
                color = tokens.textTertiary,
            )
        }
    }
}
