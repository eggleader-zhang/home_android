package com.eggleader.home.media

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

internal fun episodesOf(r: JSONObject): Map<Int, Set<Int>> {
    val values = r.optJSONObject("episode_scope") ?: return emptyMap()
    return values.keys().asSequence().associate { s ->
        s.toInt() to values.strings(s).map { it.toInt() }.toSet()
    }
}

internal fun scopeLabel(r: JSONObject): String {
    if (r.text("media_type") == "movie") return "电影"
    val selected = episodesOf(r)
    return if (selected.isNotEmpty())
        selected
            .toSortedMap()
            .flatMap { (s, episodes) -> episodes.sorted().map { keyOf(s, it) } }
            .joinToString("、")
    else r.strings("seasons").joinToString("、") { "第 $it 季" }.ifBlank { "全部正片季" }
}

internal fun keyOf(s: Int, e: Int) = "S%02dE%03d".format(java.util.Locale.ROOT, s, e)

internal fun stateName(v: String) =
    when (v) {
        "unknown",
        "review" -> "待核实"
        "pending" -> "正在处理"
        "upcoming",
        "future" -> "尚未播出"
        "in_library" -> "在库"
        "missing" -> "缺集"
        "playable" -> "已可播放"
        "indexed_pending",
        "imported" -> "已入库，等待索引"
        "aired" -> "已播出"
        "awaiting_import" -> "等待整理"
        "import_failed" -> "入库失败"
        "import_paused" -> "整理暂停"
        "unrouted" -> "等待入库方案"
        else -> friendlyState(v)
    }

/** 从 JSON 对象读取首个存在的字符串字段，兼容后端字段命名差异。 */
private fun JSONObject.firstText(vararg keys: String): String {
    for (key in keys) {
        if (has(key) && !isNull(key)) {
            val value = opt(key)
            return when (value) {
                null,
                JSONObject.NULL -> ""
                is String -> value
                is Number,
                is Boolean -> value.toString()
                else -> ""
            }
        }
    }
    return ""
}

/** 从 JSON 对象或嵌套的资源对象中读取首个存在的字段值。 */
private fun JSONObject.lookup(vararg keys: String): Any? {
    val nested =
        listOfNotNull(
            optJSONObject("resource"),
            optJSONObject("torrent"),
            optJSONObject("details"),
            optJSONObject("meta"),
        )
    for (key in keys) {
        if (has(key) && !isNull(key)) return opt(key)
        for (child in nested) {
            if (child.has(key) && !child.isNull(key)) return child.opt(key)
        }
    }
    return null
}

/** 将任意 JSON 数值/字符串安全转换为 Long；空值或非法值返回 null。 */
private fun JSONObject.lookupLong(vararg keys: String): Long? {
    return when (val value = lookup(*keys)) {
        is Number -> value.toLong()
        is String -> value.trim().toLongOrNull()
        else -> null
    }
}

/** 将任意 JSON 数值/字符串安全转换为 Double；空值或非法值返回 null。 */
private fun JSONObject.lookupDouble(vararg keys: String): Double? {
    return when (val value = lookup(*keys)) {
        is Number -> value.toDouble()
        is String -> value.trim().toDoubleOrNull()
        else -> null
    }
}

/** 读取候选资源的做种人数；缺失或非法值返回 null，排序时统一置后。 */
internal fun candidateSeeders(row: JSONObject): Long? =
    row.lookupLong("seeders", "seeds", "seed", "seeder_count", "seeders_count")
        ?.takeIf { it >= 0 }

/** 读取候选资源体积（字节）；缺失或非法值返回 null，排序时统一置后。 */
internal fun candidateSize(row: JSONObject): Long? =
    row.lookupLong("size", "size_bytes", "total_size", "bytes")?.takeIf { it >= 0 }

/** 读取候选资源促销优先级：免费/低下载系数返回更小值，未知返回 null。 */
internal fun candidatePromotion(row: JSONObject): Double? {
    val freeValue = row.lookup("free", "is_free", "free_only")
    val free =
        when (freeValue) {
            is Boolean -> freeValue
            is Number -> freeValue.toInt() != 0
            is String ->
                freeValue.trim().lowercase() in setOf("true", "1", "yes", "free", "免费")
            else -> false
        }
    val factor = row.lookupDouble("download_factor", "downloadFactor", "discount", "promotion_factor")
    if (factor != null && factor >= 0.0) return if (free) 0.0 else factor
    if (free) return 0.0
    val label =
        row.firstText("promotion", "promo", "discount_label", "tag", "price_label").lowercase()
    if (
        label.contains("免费") ||
            label.contains("free") ||
            label.contains("0元") ||
            label.contains("0x")
    )
        return 0.0
    return null
}

/** 候选资源本地稳定排序：支持默认、做种最多、体积最小、促销优先，空值始终置后。 */
internal fun sortCandidates(rows: List<JSONObject>, mode: String): List<JSONObject> {
    val normalized =
        when (mode) {
            "做种最多",
            "seeders",
            "seeds" -> "seeders"
            "体积最小",
            "size",
            "smallest" -> "size"
            "促销优先",
            "promotion",
            "promo" -> "promotion"
            else -> return rows.toList()
        }
    return rows.withIndex()
        .map { indexed ->
            val value =
                when (normalized) {
                    "seeders" -> candidateSeeders(indexed.value)?.toDouble()
                    "size" -> candidateSize(indexed.value)?.toDouble()
                    else -> candidatePromotion(indexed.value)
                }
            Triple(indexed, indexed.index, value)
        }
        .sortedWith { a, b ->
            val left = a.third
            val right = b.third
            when {
                left == null && right == null -> a.second.compareTo(b.second)
                left == null -> 1
                right == null -> -1
                else -> {
                    // 做种最多与促销优先按数值降序（数值越小越优先），体积按升序。
                    val compared =
                        if (normalized == "size") left.compareTo(right)
                        else right.compareTo(left)
                    if (compared != 0) compared else a.second.compareTo(b.second)
                }
            }
        }
        .map { it.first.value }
}

/** 全局下载策略模型：字段缺失时使用安全默认值，兼容旧版下载目标接口。 */
internal data class DownloadPolicy(
    val automaticDownload: Boolean = false,
    val resolutions: List<String> = listOf("1080p"),
    val freeOnly: Boolean = true,
    val originalDisc: String = "any",
    val hdr: String = "any",
    val dolbyVision: String = "any",
    val dolbyAtmos: String = "any",
    val minSeeders: Int = 1,
    val maxSizeGb: Double = 40.0,
)

/** 三态质量字段的合法取值集合。 */
internal val triStateValues = setOf("any", "require", "exclude")

/** 将三态质量字段规范化：兼容旧布尔值，合法字符串原样保留。 */
internal fun normalizeTriState(value: Any?): String =
    when (value) {
        is Boolean -> if (value) "require" else "any"
        is Number -> if (value.toInt() != 0) "require" else "any"
        is String ->
            when (value.trim().lowercase()) {
                "any",
                "require",
                "exclude" -> value.trim().lowercase()
                "true",
                "1",
                "yes" -> "require"
                "false",
                "0",
                "no" -> "any"
                else -> "any"
            }
        else -> "any"
    }

/** 从 JSON 对象读取三态字段，缺失或非法值回退到默认值。 */
internal fun parseTriState(
    source: JSONObject,
    key: String,
    default: String = "any",
): String =
    if (source.has(key) && !source.isNull(key)) normalizeTriState(source.opt(key))
    else normalizeTriState(default)

/** 将最低做种人数规范到后端允许的 1..10000 区间。 */
internal fun normalizeMinSeeders(value: Int): Int = value.coerceIn(1, 10000)

/** 检查质量三态组合冲突：排除 HDR 时不能同时要求杜比视界。 */
internal fun qualityConflictMessage(hdr: String, dolbyVision: String): String =
    if (normalizeTriState(hdr) == "exclude" && normalizeTriState(dolbyVision) == "require")
        "已排除 HDR 时不能同时要求杜比视界，请调整其中一项。"
    else ""

/** 单个可用入库方案。 */
internal data class DownloadTarget(
    val id: Long,
    val name: String,
    val version: String,
)

/** 下载目标接口响应模型，包含全局自动策略与默认追剧方式。 */
internal data class DownloadTargets(
    val items: List<DownloadTarget> = emptyList(),
    val automatic: Boolean = false,
    val defaultSubscriptionMode: String = "auto",
    val defaultTvSearchMode: String = "episodes",
    val policy: DownloadPolicy = DownloadPolicy(),
) {
    /** 优先选择 id == 0 的全局默认方案，否则取列表首个带版本号的有效方案。 */
    fun preferredTarget(): DownloadTarget? =
        items.firstOrNull { it.id == 0L && it.version.isNotBlank() }
            ?: items.firstOrNull { it.version.isNotBlank() }
}

/** 兼容解析全局下载策略，字段缺失或非法时回退到安全默认值。 */
internal fun parseDownloadPolicy(
    row: JSONObject?,
    fallbackAutomatic: Boolean = false,
): DownloadPolicy {
    val source = row ?: return DownloadPolicy(automaticDownload = fallbackAutomatic)
    val resolutions =
        if (source.has("resolutions") && !source.isNull("resolutions")) {
            source.optJSONArray("resolutions")
                ?.let { array ->
                    (0 until array.length()).mapNotNull { index ->
                        array.optString(index).trim().takeIf { it.isNotEmpty() }
                    }
                }
                ?: emptyList()
        } else listOf("1080p")
    val maxSize =
        source.optDouble("max_size_gb", 40.0).takeIf { it.isFinite() && it > 0.0 } ?: 40.0
    return DownloadPolicy(
        automaticDownload =
            if (source.has("automatic_download")) source.optBoolean("automatic_download")
            else fallbackAutomatic,
        resolutions = resolutions,
        freeOnly = if (source.has("free_only")) source.optBoolean("free_only") else true,
        originalDisc = parseTriState(source, "original_disc"),
        hdr = parseTriState(source, "hdr"),
        dolbyVision = parseTriState(source, "dolby_vision"),
        dolbyAtmos = parseTriState(source, "dolby_atmos"),
        minSeeders =
            if (source.has("min_seeders") && !source.isNull("min_seeders"))
                normalizeMinSeeders(source.optInt("min_seeders", 1))
            else 1,
        maxSizeGb = maxSize,
    )
}

/** 将后端追剧方式规范为 season_complete 或 episodes。 */
internal fun normalizeTvSearchMode(value: String?): String =
    if (value?.trim()?.lowercase() == "season_complete") "season_complete" else "episodes"

/** 解析下载目标响应，兼容旧响应缺少 policy/默认字段的情况。 */
internal fun parseDownloadTargets(row: JSONObject?): DownloadTargets {
    val source = row ?: JSONObject()
    val automatic = source.optBoolean("automatic", false)
    val items =
        source.rows("items")
            .mapNotNull { item ->
                if (!item.has("id")) return@mapNotNull null
                val id = item.optLong("id", Long.MIN_VALUE)
                if (id == Long.MIN_VALUE) return@mapNotNull null
                val version = item.text("version").trim()
                val name =
                    item.text("name").trim().ifBlank {
                        if (id == 0L) "全局默认" else "入库方案"
                    }
                DownloadTarget(id = id, name = name, version = version)
            }
    val mode =
        source.text("default_subscription_mode", "auto").trim().lowercase().let {
            if (it == "manual") "manual" else "auto"
        }
    val tvMode = normalizeTvSearchMode(source.text("default_tv_search_mode", "episodes"))
    return DownloadTargets(
        items = items,
        automatic = automatic,
        defaultSubscriptionMode = mode,
        defaultTvSearchMode = tvMode,
        policy = parseDownloadPolicy(source.optJSONObject("policy"), automatic),
    )
}

/** 推荐候选 / 全部结果中的单条资源模型。 */
internal data class SubscriptionCandidate(
    val runId: Long = 0,
    val resourceId: Long = 0,
    val title: String = "",
    val siteName: String = "",
    val resolution: String = "",
    val size: Long? = null,
    val seeders: Long? = null,
    val downloadFactor: Double? = null,
    val uploadFactor: Double? = null,
    val status: String = "candidate",
    val message: String = "",
    val rejectionReason: String = "",
    val outside: List<String> = emptyList(),
) {
    val isCandidate: Boolean
        get() = status.equals("candidate", ignoreCase = true)

    val rejectionText: String
        get() = rejectionReason.ifBlank { message }.trim()
}

/** 解析单条站点结果，兼容字段缺失及嵌套资源对象。 */
internal fun parseCandidate(row: JSONObject): SubscriptionCandidate {
    val status = row.text("status", "candidate").trim().ifBlank { "candidate" }
    return SubscriptionCandidate(
        runId = row.lookupLong("run_id") ?: row.optLong("run_id", 0),
        resourceId = row.lookupLong("resource_id") ?: row.optLong("resource_id", 0),
        title = row.text("title").trim().ifBlank { row.text("name").trim() },
        siteName = row.firstText("site_name", "site", "source_name").trim(),
        resolution = row.firstText("resolution", "quality").trim(),
        size = candidateSize(row),
        seeders = candidateSeeders(row),
        downloadFactor = row.lookupDouble("download_factor", "downloadFactor"),
        uploadFactor = row.lookupDouble("upload_factor", "uploadFactor"),
        status = status,
        message = row.firstText("message", "detail"),
        rejectionReason = row.firstText("rejection_reason", "rejected_reason", "reason"),
        outside = row.strings("outside"),
    )
}

/** 解析候选数组，忽略非对象元素。 */
internal fun parseCandidates(array: JSONArray?): List<SubscriptionCandidate> =
    if (array == null) emptyList()
    else (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(::parseCandidate) }

/** 计算候选促销优先级：免费为 0，折扣或上传加成折算为更小值，未知返回 null。 */
internal fun candidatePromotionValue(candidate: SubscriptionCandidate): Double? {
    val download = candidate.downloadFactor?.takeIf { it.isFinite() && it >= 0.0 }
    val upload = candidate.uploadFactor?.takeIf { it.isFinite() && it >= 0.0 }
    if (download == 0.0) return 0.0
    return when {
        download != null && download < 1.0 -> download
        upload != null && upload > 1.0 -> 1.0 / upload
        download != null -> download
        upload != null -> 1.0
        else -> null
    }
}

/** 生成候选促销文案，供列表徽标与元信息展示。 */
internal fun candidatePromotionLabel(candidate: SubscriptionCandidate): String {
    val download = candidate.downloadFactor
    val upload = candidate.uploadFactor
    return when {
        download == 0.0 -> "免费"
        download != null && download < 1.0 -> "促销 · 下载 ${factorText(download)}x"
        upload != null && upload > 1.0 -> "促销 · 上传 ${factorText(upload)}x"
        download != null && download != 1.0 -> "下载 ${factorText(download)}x"
        else -> ""
    }
}

/** 将下载系数格式化为简洁文本。 */
private fun factorText(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString()
    else "%.2f".format(java.util.Locale.ROOT, value).trimEnd('0').trimEnd('.')

/** 对已解析候选进行稳定排序：支持默认、做种最多、体积最小、促销优先，空值置后。 */
internal fun sortSubscriptionCandidates(
    rows: List<SubscriptionCandidate>,
    mode: String,
): List<SubscriptionCandidate> {
    val normalized =
        when (mode) {
            "做种最多",
            "seeders",
            "seeds" -> "seeders"
            "体积最小",
            "size",
            "smallest" -> "size"
            "促销优先",
            "promotion",
            "promo" -> "promotion"
            else -> return rows.toList()
        }
    return rows.withIndex()
        .map { indexed ->
            val value =
                when (normalized) {
                    "seeders" -> indexed.value.seeders?.toDouble()
                    "size" -> indexed.value.size?.toDouble()
                    else -> candidatePromotionValue(indexed.value)
                }
            Triple(indexed, indexed.index, value)
        }
        .sortedWith { a, b ->
            val left = a.third
            val right = b.third
            when {
                left == null && right == null -> a.second.compareTo(b.second)
                left == null -> 1
                right == null -> -1
                else -> {
                    val compared =
                        if (normalized == "size") left.compareTo(right)
                        else right.compareTo(left)
                    if (compared != 0) compared else a.second.compareTo(b.second)
                }
            }
        }
        .map { it.first.value }
}

/** 入库流程日志条目，兼容对象与纯字符串两种后端格式。 */
internal data class WorkflowLog(
    val time: String = "",
    val stage: String = "",
    val status: String = "",
    val message: String = "",
)

/** 订阅关联的入库流程模型。 */
internal data class SubscriptionWorkflow(
    val id: Long = 0,
    val stage: String = "",
    val status: String = "",
    val message: String = "",
    val logs: List<WorkflowLog> = emptyList(),
)

/** 最新一轮检索记录模型。 */
internal data class LatestRun(
    val id: Long = 0,
    val status: String = "",
    val message: String = "",
    val finishedAt: String = "",
)

/** 解析单条流程日志，兼容对象与纯字符串元素。 */
internal fun parseWorkflowLog(value: Any?): WorkflowLog? =
    when (value) {
        is JSONObject ->
            WorkflowLog(
                time = value.firstText("time", "timestamp", "at", "created_at"),
                stage = value.firstText("stage", "phase"),
                status = value.firstText("status", "level"),
                message = value.firstText("message", "text", "detail"),
            )
        is String -> if (value.isBlank()) null else WorkflowLog(message = value)
        else -> null
    }

/** 解析订阅 workflow 字段，缺失或空对象返回 null。 */
internal fun parseWorkflow(row: JSONObject?): SubscriptionWorkflow? {
    if (row == null) return null
    val logs = buildList {
        val array = row.optJSONArray("logs")
        if (array != null) {
            for (index in 0 until array.length()) {
                parseWorkflowLog(array.opt(index))?.let(::add)
            }
        }
    }
    val id = row.optLong("id", 0)
    val stage = row.firstText("stage", "phase").trim()
    val status = row.firstText("status", "state").trim()
    val message = row.firstText("message", "detail")
    if (id <= 0 && stage.isBlank() && status.isBlank() && message.isBlank() && logs.isEmpty())
        return null
    return SubscriptionWorkflow(id = id, stage = stage, status = status, message = message, logs = logs)
}

/** 解析 latest_run 字段，兼容 null 与旧响应缺省。 */
internal fun parseLatestRun(row: JSONObject?): LatestRun? {
    if (row == null) return null
    val id = row.optLong("id", 0)
    val status = row.firstText("status", "state").trim()
    val message = row.firstText("message", "detail")
    val finished = row.firstText("finished_at", "finished", "updated_at")
    if (id <= 0 && status.isBlank() && message.isBlank() && finished.isBlank()) return null
    return LatestRun(id = id, status = status, message = message, finishedAt = finished)
}

/** 将后端阶段标识转换为中文展示名。 */
internal fun workflowStageName(stage: String?): String =
    when (stage?.trim()?.lowercase()) {
        "download",
        "downloading" -> "下载"
        "organize",
        "organising",
        "organizing" -> "整理"
        "scrape",
        "scraping" -> "刮削"
        "files",
        "file" -> "文件整理"
        "refresh",
        "refreshing" -> "刷库"
        "confirm",
        "confirming" -> "确认入库"
        "sync",
        "syncing" -> "同步"
        "completed",
        "complete",
        "done" -> "入库完成"
        "", null -> "处理中"
        else -> stage.trim()
    }

/** 拒因归类统计结果。 */
internal data class RejectionGroup(val label: String, val count: Int)

/** 将后端拒因文本归并为可读分组标签。 */
internal fun rejectionLabel(raw: String): String {
    val text = raw.trim()
    if (text.isEmpty()) return ""
    val lower = text.lowercase()
    return when {
        listOf("免费", "free", "付费", "paid", "促销", "折扣", "优惠").any {
            lower.contains(it.lowercase())
        } -> "非免费"
        listOf("清晰度", "分辨率", "resolution", "画质").any { lower.contains(it.lowercase()) } ->
            "清晰度不符"
        listOf("体积", "大小", "size").any { lower.contains(it.lowercase()) } -> "体积不符"
        listOf("做种", "seed").any { lower.contains(it.lowercase()) } -> "做种不足"
        listOf("原盘", "disc", "remux").any { lower.contains(it.lowercase()) } -> "原盘不符"
        listOf("杜比", "dolby", "vision", "atmos").any { lower.contains(it.lowercase()) } ->
            "杜比规格不符"
        lower.contains("hdr") -> "HDR 不符"
        listOf("范围", "季", "集", "season", "episode", "scope").any {
            lower.contains(it.lowercase())
        } -> "不在追踪范围"
        listOf("站点", "site").any { lower.contains(it.lowercase()) } -> "站点不符"
        listOf("冲突", "已存在", "conflict", "duplicate").any { lower.contains(it.lowercase()) } ->
            "存在冲突"
        else -> text.lineSequence().firstOrNull()?.trim()?.take(24).orEmpty()
    }
}

/** 对全部结果中的非候选条目按拒因归类、计数并按数量降序排列。 */
internal fun summarizeRejections(rows: List<SubscriptionCandidate>): List<RejectionGroup> {
    val counts = mutableMapOf<String, Int>()
    for (row in rows) {
        if (row.isCandidate) continue
        val reason = row.rejectionText
        if (reason.isEmpty()) continue
        val label = rejectionLabel(reason)
        if (label.isNotEmpty()) counts[label] = (counts[label] ?: 0) + 1
    }
    return counts.entries
        .map { RejectionGroup(label = it.key, count = it.value) }
        .sortedWith(compareByDescending<RejectionGroup> { it.count }.thenBy { it.label })
}

/** 拼接拒因摘要文本，例如“8 条非免费 · 3 条清晰度不符”。 */
internal fun formatRejectionSummary(groups: List<RejectionGroup>): String =
    groups.joinToString(" · ") { "${it.count} 条${it.label}" }

/** 按当前策略与入库模式生成一行默认规则摘要。 */
internal fun formatPolicySummary(policy: DownloadPolicy, automatic: Boolean): String {
    val parts = buildList {
        add(
            if (policy.resolutions.isEmpty()) "不限清晰度"
            else policy.resolutions.joinToString(" → ")
        )
        add(if (policy.freeOnly) "仅免费" else "允许付费")
        when (normalizeTriState(policy.originalDisc)) {
            "exclude" -> add("排除原盘")
            "require" -> add("仅原盘")
        }
        when (normalizeTriState(policy.hdr)) {
            "require" -> add("必须 HDR")
            "exclude" -> add("排除 HDR")
        }
        when (normalizeTriState(policy.dolbyVision)) {
            "require" -> add("必须 DV")
            "exclude" -> add("排除 DV")
        }
        when (normalizeTriState(policy.dolbyAtmos)) {
            "require" -> add("必须 Atmos")
            "exclude" -> add("排除 Atmos")
        }
        add(if (automatic) "自动入库" else "手动选种")
    }
    return parts.joinToString(" · ")
}

/** 构造 selection_overrides：三态字段严格提交字符串，最低做种限制在 1..10000。 */
internal fun buildSelectionOverrides(
    resolutions: List<String>,
    freeOnly: Boolean,
    originalDisc: String,
    hdr: String,
    dolbyVision: String,
    dolbyAtmos: String,
    minSeeders: Int,
    maxSizeGb: Double,
): JSONObject =
    JSONObject().apply {
        put("resolutions", JSONArray(resolutions))
        put("free_only", freeOnly)
        put("original_disc", normalizeTriState(originalDisc))
        put("hdr", normalizeTriState(hdr))
        put("dolby_vision", normalizeTriState(dolbyVision))
        put("dolby_atmos", normalizeTriState(dolbyAtmos))
        put("min_seeders", normalizeMinSeeders(minSeeders))
        put("max_size_gb", maxSizeGb)
    }

/** 极简订阅表单提交草稿。 */
internal data class SubscriptionPayloadInput(
    val tmdbId: Long,
    val mediaType: String,
    val automatic: Boolean,
    val tvSearchMode: String? = null,
    val seasons: List<Int> = emptyList(),
    val episodeScope: JSONObject? = null,
    val useAllSites: Boolean = true,
    val siteIds: List<Long> = emptyList(),
    val target: DownloadTarget? = null,
    val enabled: Boolean? = null,
    val automaticDownload: Boolean? = null,
    val selectionOverrides: JSONObject? = null,
    val limitOverrides: JSONObject? = null,
    val goal: JSONObject? = null,
    val notes: String? = null,
    val expectedState: String? = null,
    val confirmedEpisodeScope: JSONObject? = null,
)

/**
 * 构造订阅提交 payload：仅包含后端允许字段；未修改覆盖项时发送空对象，
 * use_all_sites 为 true 时不强制附带 site_ids。
 */
internal fun buildSubscriptionPayload(input: SubscriptionPayloadInput): JSONObject {
    val rules =
        JSONObject().apply {
            put("automatic_download", input.automaticDownload ?: input.automatic)
            put("seasons", JSONArray(input.seasons.sorted()))
            if (input.episodeScope != null) put("episode_scope", input.episodeScope)
            put("use_all_sites", input.useAllSites)
            if (!input.useAllSites) put("site_ids", JSONArray(input.siteIds.sorted()))
            put(
                "selection_overrides",
                input.selectionOverrides ?: JSONObject(),
            )
            put("limit_overrides", input.limitOverrides ?: JSONObject())
            if (input.mediaType == "tv" && !input.tvSearchMode.isNullOrBlank()) {
                put("tv_search_mode", normalizeTvSearchMode(input.tvSearchMode))
            }
            if (input.goal != null) put("goal", input.goal)
            if (!input.notes.isNullOrBlank()) put("notes", input.notes)
        }
    return JSONObject().apply {
        put("media_type", input.mediaType)
        put("tmdb_id", input.tmdbId)
        put("enabled", input.enabled ?: input.automatic)
        put("target_id", input.target?.id ?: JSONObject.NULL)
        put("target_version", input.target?.version?.ifBlank { null } ?: JSONObject.NULL)
        if (!input.expectedState.isNullOrBlank()) put("expected_state", input.expectedState)
        if (input.confirmedEpisodeScope != null) {
            put("confirmed_episode_scope", input.confirmedEpisodeScope)
        }
        put("rules", rules)
    }
}

/** 订阅详情的四阶段进度与双进度条展示模型。 */
internal data class SubscriptionProgressView(
    val label: String,
    val stage: Int,
    val tone: String,
    val downloadLabel: String,
    val downloadFraction: Float,
    val downloadNote: String,
    val goalLabel: String,
    val goalCount: String,
    val goalFraction: Float,
    val goalNote: String,
)

private val progressAttentionStates =
    listOf(
        "identity_review",
        "reconcile_required",
        "import_failed",
        "missing",
        "stalled",
        "import_paused",
        "unrouted",
        "abandoning",
        "failed",
    )

/** 解析订阅详情中的下载与个人目标进度；缺失字段时降级为状态推断，不抛异常。 */
internal fun subscriptionProgress(row: JSONObject): SubscriptionProgressView {
    val activity = row.optJSONObject("activity")
    val downloads = activity?.optJSONObject("downloads")
    val run = activity?.optJSONObject("latest_run")
    val states = downloads?.optJSONObject("states")
    val total = downloads?.optInt("total", 0)?.coerceAtLeast(0) ?: 0
    val imported = downloads?.optInt("imported", 0)?.coerceAtLeast(0) ?: 0
    val downloaded = downloads?.optInt("downloaded", 0)?.coerceAtLeast(0) ?: 0
    val attention =
        progressAttentionStates.firstOrNull { key -> (states?.optInt(key, 0) ?: 0) > 0 }
    val running = run?.text("status").orEmpty() in setOf("queued", "running")
    val runStatus = run?.text("status").orEmpty()
    val status = row.text("status")
    val enabled = row.optBoolean("enabled")
    var label = if (enabled) "等待检索资源" else "仅记录想看"
    var stage = 0
    var tone = "neutral"
    if (total > 0) {
        if (attention != null) {
            label = stateName(attention)
            stage =
                if (attention in setOf("import_failed", "import_paused", "unrouted")) 2 else 1
            tone = "attention"
        } else if (imported >= total) {
            label = if (row.text("media_type") == "tv") "已下载剧集已入库" else "下载任务已入库"
            stage = 3
            tone = "good"
        } else if (
            (states?.optInt("awaiting_import", 0) ?: 0) > 0 &&
                listOf("downloading", "active", "submitted", "submitting").any {
                    (states?.optInt(it, 0) ?: 0) > 0
                }
        ) {
            label = "下载与入库进行中"
            stage = 1
            tone = "active"
        } else if (
            (states?.optInt("awaiting_import", 0) ?: 0) > 0 ||
                (downloaded > 0 && downloaded >= total)
        ) {
            label = "正在整理 / 等待入库"
            stage = 2
            tone = "active"
        } else {
            label =
                if ((states?.optInt("submitting", 0) ?: 0) > 0) "正在提交下载" else "正在下载"
            stage = 1
            tone = "active"
        }
    } else if (running) {
        label = if (runStatus == "queued") "等待开始检索" else "正在检索资源"
        stage = 0
        tone = "active"
    } else if (runStatus in setOf("failed", "interrupted")) {
        label = "检索失败，等待处理"
        stage = 0
        tone = "attention"
    } else if (runStatus in setOf("matched", "preview")) {
        label = "检索完成，可查看资源"
        stage = 0
        tone = "active"
    } else if (runStatus == "no_match") {
        label = "暂无匹配资源，继续等待"
    } else if (runStatus == "waiting_season" && enabled) {
        label = "等待本季完结"
    } else {
        // 缺少活动记录时按订阅状态推断所处阶段。
        when (status) {
            "completed",
            "in_library",
            "playable" -> {
                label = if (enabled) "已入库" else "历史记录已入库"
                stage = 3
                tone = "good"
            }
            "awaiting_import",
            "import_failed",
            "import_paused",
            "unrouted",
            "indexed_pending" -> {
                label = stateName(status)
                stage = 2
                tone = if (status == "indexed_pending") "active" else "attention"
            }
            "pending",
            "downloading",
            "downloaded",
            "stalled",
            "missing",
            "reconcile_required" -> {
                label = stateName(status)
                stage = 1
                tone = if (status in setOf("downloaded", "stalled", "missing")) "attention" else "active"
            }
            else -> {
                if (status.isNotBlank()) {
                    val mapped = stateName(status)
                    if (mapped.isNotBlank()) label = mapped
                }
            }
        }
    }

    val goal = row.optJSONObject("goal_progress")
    val knowledge = goal?.text("fulfillment_knowledge").orEmpty()
    val fulfillment = goal?.text("fulfillment").orEmpty()
    val summary = goal?.optJSONObject("fulfillment_summary")
    val required = summary?.optInt("required", 0) ?: 0
    val satisfied = summary?.optInt("satisfied", 0) ?: 0
    val future = summary?.optInt("future", 0) ?: 0
    val unit = if (row.text("media_type") == "tv") "集" else "部"
    val known = knowledge == "known"
    val validGoal =
        known && required > 0 && satisfied in 0..required &&
            (satisfied < required || fulfillment == "satisfied")
    val goalLabels =
        mapOf(
            "satisfied" to "当前目标已满足",
            "partial" to "目标部分完成",
            "acquiring" to "目标获取中",
            "pending" to "目标待补全",
            "conflict" to "目标证据有冲突",
        )
    val goalLabel =
        when {
            knowledge == "restricted" -> "目标进度无读取权限"
            known || knowledge == "conflict" -> goalLabels[fulfillment] ?: "目标待核对"
            row.optJSONObject("rules")?.optJSONObject("goal") != null -> "目标待核对"
            else -> "未设置质量目标"
        }
    val goalCount = if (validGoal) "$satisfied / $required $unit" else ""
    val goalFraction = if (validGoal) (satisfied.toFloat() / required.toFloat()).coerceIn(0f, 1f) else 0f
    val asOf = goal?.text("fulfillment_as_of").orEmpty()
    val goalNote =
        buildString {
                if (validGoal && future > 0) append("另有 $future ${unit}尚未播出，未计入当前进度。")
                if (asOf.isNotBlank()) {
                    if (isNotEmpty()) append(' ')
                    append("目标核对：")
                    append(asOf.take(16).replace('T', ' '))
                } else if (row.optJSONObject("rules")?.optJSONObject("goal") == null && goal == null) {
                    append("可在订阅设置中配置完成条件。")
                }
            }
            .trim()
    if (known && fulfillment == "satisfied" && total == 0) {
        label = "当前目标已满足"
        stage = 3
        tone = "good"
    }

    // 下载进度：优先读取后端 activity.downloads.percent，其次兼容直接字段与完成比例。
    val percent =
        downloads?.optDouble("percent", Double.NaN)?.takeIf { it.isFinite() && it in 0.0..100.0 }
            ?: row.optDouble("download_progress", Double.NaN)
                .takeIf { it.isFinite() && it in 0.0..100.0 }
            ?: row.optDouble("progress", Double.NaN)
                .takeIf { it.isFinite() && it in 0.0..100.0 }
            ?: if (total > 0 && (downloaded > 0 || imported > 0)) {
                (maxOf(downloaded, imported) * 100.0 / total).coerceIn(0.0, 100.0)
            } else null
    val downloadFraction =
        when {
            percent != null -> (percent / 100.0).toFloat().coerceIn(0f, 1f)
            total > 0 && imported >= total -> 1f
            else -> 0f
        }
    val downloadLabel =
        when {
            percent != null -> "${percent.toInt().coerceIn(0, 100)}%"
            total > 0 -> "待核对"
            else -> "暂无任务"
        }
    val downloadNote =
        when {
            total > 0 ->
                "本订阅 $total 个任务 · 下载完成 $downloaded · 已入库 $imported" +
                    ((downloads?.optInt("attention", 0) ?: 0).let {
                        if (it > 0) " · $it 个待处理" else ""
                    })
            running -> if (runStatus == "queued") "新一轮检索已排队" else "正在检索新的资源"
            else -> "下载记录会在这里汇总；完成下载后仍需确认入库。"
        }
    return SubscriptionProgressView(
        label = label,
        stage = stage.coerceIn(0, 3),
        tone = tone,
        downloadLabel = downloadLabel,
        downloadFraction = downloadFraction,
        downloadNote = downloadNote,
        goalLabel = goalLabel,
        goalCount = goalCount,
        goalFraction = goalFraction,
        goalNote = goalNote,
    )
}

/** 电影专属五步线性进度节点名称。 */
internal val movieProgressSteps = listOf("选种", "下载", "整理刮削", "刷库", "入库")

/** 电影五步线性进度模型。 */
internal data class MovieProgressView(
    val step: Int,
    val label: String,
    val tone: String,
    val failed: Boolean,
    val paused: Boolean,
    val needsAttention: Boolean,
)

/**
 * 根据 workflow、订阅状态与下载状态计算电影五步进度：
 * 0 选种 → 1 下载 → 2 整理刮削 → 3 刷库 → 4 入库，并标识失败/暂停/需处理。
 */
internal fun movieProgress(row: JSONObject): MovieProgressView {
    val workflow = parseWorkflow(row.optJSONObject("workflow"))
    val latestRun = parseLatestRun(row.optJSONObject("latest_run"))
    val stage = workflow?.stage.orEmpty().trim().lowercase()
    val workflowStatus = workflow?.status.orEmpty().trim().lowercase()
    val status = row.text("status").trim().lowercase()
    val activity = row.optJSONObject("activity")
    val downloads = activity?.optJSONObject("downloads")
    val states = downloads?.optJSONObject("states")
    val total = downloads?.optInt("total", 0)?.coerceAtLeast(0) ?: 0
    val imported = downloads?.optInt("imported", 0)?.coerceAtLeast(0) ?: 0
    val downloadRows = row.rows("downloads")
    val attentionStates =
        progressAttentionStates.filter { key -> (states?.optInt(key, 0) ?: 0) > 0 }
    val downloadStatuses =
        downloadRows.map { r -> (r.text("status") + " " + r.text("stage")).lowercase() }
    val downloadStages =
        downloadRows.map { r -> r.text("stage").trim().lowercase() }.filter { it.isNotEmpty() }
    val failed =
        workflowStatus in setOf("failed", "error", "recovery_required") ||
            status in setOf("failed", "import_failed", "error") ||
            attentionStates.any { it == "import_failed" || it == "failed" || it == "reconcile_required" } ||
            downloadStatuses.any { value ->
                listOf("failed", "error", "missing", "stalled").any { value.contains(it) }
            }
    val paused =
        workflowStatus == "paused" ||
            status == "import_paused" ||
            attentionStates.any { it == "import_paused" } ||
            downloadStatuses.any { value -> value.contains("paused") } ||
            (states?.optInt("paused", 0) ?: 0) > 0
    val runFailed = latestRun?.status?.trim()?.lowercase() in setOf("failed", "interrupted")
    val needsAttention =
        failed ||
            paused ||
            runFailed ||
            status in
                setOf(
                    "stalled",
                    "missing",
                    "reconcile_required",
                    "identity_review",
                    "unrouted",
                ) ||
            attentionStates.isNotEmpty() ||
            downloadStatuses.any { value ->
                listOf("failed", "error", "paused", "stalled", "missing").any {
                    value.contains(it)
                }
            }

    fun stageStep(value: String): Int? =
        when (value) {
            "completed",
            "complete",
            "done" -> 4
            "refresh",
            "confirm",
            "sync" -> 3
            "organize",
            "scrape",
            "files" -> 2
            "download",
            "downloading" -> 1
            else -> null
        }

    val latestDownloadStage = downloadStages.lastOrNull { stageStep(it) != null }
    val activeStates =
        setOf(
            "downloading",
            "active",
            "submitted",
            "submitting",
            "queued",
            "pending",
            "paused",
            "stalled",
            "failed",
            "error",
            "missing",
        )
    val downloadActive =
        downloadRows.any { r -> r.text("status").trim().lowercase() in activeStates } ||
            (states != null && activeStates.any { states.optInt(it, 0) > 0 })
    val awaitingImport =
        (states?.optInt("awaiting_import", 0) ?: 0) > 0 ||
            (total > 0 &&
                (downloads?.optInt("downloaded", 0) ?: 0) >= total &&
                imported < total) ||
            downloadRows.any { r ->
                r.text("status").trim().lowercase() in
                    setOf("downloaded", "awaiting_import", "importing")
            }

    // 完成状态优先级最高，确保 workflow 与订阅状态中的完成信号都能落到第 5 步。
    var step: Int =
        when {
            workflowStatus in setOf("completed", "complete", "done") ||
                stageStep(stage) == 4 ||
                status in setOf("completed", "in_library", "playable") -> 4
            stageStep(stage) != null -> stageStep(stage)!!
            else -> -1
        }
    if (step < 0 && total > 0 && imported >= total) step = 4
    if (step < 0 && latestDownloadStage != null) step = stageStep(latestDownloadStage) ?: -1
    if (step < 0 && awaitingImport) step = 2
    if (step < 0 && downloadActive) step = 1
    if (step < 0) {
        step =
            when (status) {
                "awaiting_import",
                "import_failed",
                "import_paused",
                "unrouted",
                "indexed_pending" -> 2
                "pending",
                "downloading",
                "downloaded",
                "stalled",
                "missing",
                "reconcile_required" -> 1
                else -> 0
            }
    }
    step = step.coerceIn(0, 4)
    val runStatus = latestRun?.status.orEmpty().trim().lowercase()
    val label =
        when {
            failed ->
                workflow?.message?.takeIf { it.isNotBlank() }
                    ?: stateName(status).takeIf { it.isNotBlank() }
                    ?: downloadRows
                        .firstOrNull { row ->
                            val value = row.text("status").lowercase()
                            value.contains("failed") || value.contains("error")
                        }
                        ?.text("message")
                        ?.takeIf { it.isNotBlank() }
                    ?: "处理失败，等待人工确认"
            paused ->
                workflow?.message?.takeIf { it.isNotBlank() }
                    ?: stateName(status).takeIf { it.isNotBlank() }
                    ?: "流程已暂停"
            step == 4 ->
                workflow?.message?.takeIf { it.isNotBlank() }
                    ?: if (status.isNotBlank()) stateName(status) else "已入库"
            step == 3 -> workflow?.message?.takeIf { it.isNotBlank() } ?: "正在刷库"
            step == 2 -> workflow?.message?.takeIf { it.isNotBlank() } ?: "正在整理刮削"
            step == 1 -> workflow?.message?.takeIf { it.isNotBlank() } ?: "正在下载"
            runStatus in setOf("queued", "running", "pending") ->
                if (runStatus == "queued") "等待开始检索" else "正在检索资源"
            runStatus in setOf("failed", "interrupted") -> "检索失败，等待处理"
            runStatus == "no_match" -> "暂无匹配资源，继续等待"
            else ->
                workflow?.message?.takeIf { it.isNotBlank() }
                    ?: if (status.isNotBlank()) stateName(status).ifBlank { "等待选种" }
                    else "等待选种"
        }
    val tone =
        when {
            failed || paused || needsAttention -> "attention"
            step == 4 -> "good"
            step > 0 -> "active"
            runStatus in setOf("queued", "running", "pending", "matched", "preview") -> "active"
            else -> "neutral"
        }
    return MovieProgressView(
        step = step,
        label = label,
        tone = tone,
        failed = failed,
        paused = paused,
        needsAttention = needsAttention,
    )
}

@Composable
private fun StageIndicator(stage: Int) {
    val tokens = LocalHomeTokens.current
    val steps = listOf("1.选种", "2.下载", "3.整理", "4.入库")
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        steps.forEachIndexed { index, label ->
            val current = index == stage
            val reached = index <= stage
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    Modifier.fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(tokens.controlRadius))
                        .background(
                            when {
                                current -> tokens.accent
                                reached -> tokens.accent.copy(alpha = 0.45f)
                                else -> tokens.border
                            }
                        )
                )
                Text(
                    label,
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = HomeMonoFont,
                            fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                        ),
                    color =
                        when {
                            current -> tokens.textPrimary
                            reached -> tokens.textSecondary
                            else -> tokens.textTertiary
                        },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 电影五步线性进度指示器：支持完成、当前与异常/暂停状态着色。 */
@Composable
private fun MovieStageIndicator(progress: MovieProgressView) {
    val tokens = LocalHomeTokens.current
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        movieProgressSteps.forEachIndexed { index, label ->
            val current = index == progress.step
            val reached = index <= progress.step
            val attention = current && (progress.failed || progress.paused || progress.needsAttention)
            val activeColor = if (progress.failed) tokens.danger else tokens.warning
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    Modifier.fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(tokens.controlRadius))
                        .background(
                            when {
                                attention -> activeColor
                                current -> tokens.accent
                                reached -> tokens.accent.copy(alpha = 0.45f)
                                else -> tokens.border
                            }
                        )
                )
                Text(
                    label,
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = HomeMonoFont,
                            fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                        ),
                    color =
                        when {
                            attention -> activeColor
                            current -> tokens.textPrimary
                            reached -> tokens.textSecondary
                            else -> tokens.textTertiary
                        },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun progressTone(tokens: HomeTokens, tone: String): Color =
    when (tone) {
        "good" -> tokens.success
        "attention" -> tokens.warning
        "active" -> tokens.accent
        else -> tokens.textTertiary
    }

@Composable
private fun PrimaryPlayButton(label: String, onClick: () -> Unit) {
    val tokens = LocalHomeTokens.current
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(48.dp),
        shape = RoundedCornerShape(tokens.controlRadius),
        colors =
            ButtonDefaults.buttonColors(
                containerColor = tokens.accent,
                contentColor = tokens.textOnAccent,
            ),
    ) {
        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
internal fun MovieDetail(c: Cinema, p: MoviePage, refresh: Long) {
    val tokens = LocalHomeTokens.current
    val type = p.type
    val id = p.id
    Stack {
        if (!c.discovery) {
            Section(p.title)
            if (c.video && type == "movie")
                Button({ c.open(p.copy(kind = "播放版本")) }) { Text("选择播放版本") }
            if (type == "tv" && c.video) {
                var s by remember { mutableStateOf("1") }
                var e by remember { mutableStateOf("1") }
                OutlinedTextField(
                    s,
                    { s = it.filter(Char::isDigit).take(2) },
                    shape = RoundedCornerShape(tokens.controlRadius),
                    label = { Text("季号") },
                )
                OutlinedTextField(
                    e,
                    { e = it.filter(Char::isDigit).take(3) },
                    shape = RoundedCornerShape(tokens.controlRadius),
                    label = { Text("集号") },
                )
                Button(
                    { c.open(p.copy(kind = "播放版本", season = s.toInt(), episode = e.toInt())) },
                    enabled = (s.toIntOrNull() ?: 0) > 0 && (e.toIntOrNull() ?: 0) > 0,
                ) {
                    Text("查找可播版本")
                }
            }
            return@Stack
        }
        Remote(c.app, "media-discovery/media/$type/$id", refresh) { data ->
            val title = data.text("title", p.title)
            val year = data.text("date", data.text("release_date")).take(4)
            val inLibrary = data.optBoolean("in_library")
            Stack {
                // 沉浸式头图：大图背景 + 左侧小海报 + 标题/年份/评分 + 媒体库徽标。
                MediaHeroHeader(
                    app = c.app,
                    posterPath = data.text("poster_path"),
                    title = title,
                    subtitle = data.text("original_title"),
                    meta = listOf(year, rating(data)).filter { it.isNotBlank() }.joinToString(" · "),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HomeBadge(
                            text = if (type == "movie") "电影" else "剧集",
                            color = tokens.accent,
                            mono = true,
                        )
                        if (c.library)
                            HomeBadge(
                                text = if (inLibrary) "在库" else "未在库",
                                color = if (inLibrary) tokens.success else tokens.textTertiary,
                                dot = true,
                                mono = true,
                            )
                    }
                }
                if (c.video)
                    PrimaryPlayButton("Media3 原画直放") {
                        c.open(
                            p.copy(
                                kind = "播放版本",
                                season = if (type == "tv") p.season.takeIf { it > 0 } ?: 1 else 0,
                                episode = if (type == "tv") p.episode.takeIf { it > 0 } ?: 1 else 0,
                            )
                        )
                    }
                // 统一状态条：紧凑展示在库与订阅状态，并提供详情入口。
                Remote(c.app, "mobile/media/subscriptions?media_type=$type&tmdb_id=$id", refresh) {
                    mine ->
                    val row = mine.rows().firstOrNull()
                    HomeCard(
                        accentBarColor =
                            when {
                                row == null -> tokens.border
                                row.optBoolean("enabled") -> tokens.accent
                                else -> tokens.warning
                            }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    HomeBadge(
                                        text = if (inLibrary) "媒体库 · 在库" else "媒体库 · 未在库",
                                        color =
                                            if (inLibrary) tokens.success else tokens.textTertiary,
                                        dot = true,
                                        mono = true,
                                    )
                                    HomeBadge(
                                        text =
                                            if (row != null) friendlyState(row.text("status"))
                                            else "未订阅",
                                        color =
                                            if (row != null && row.optBoolean("enabled")) tokens.accent
                                            else tokens.warning,
                                        dot = row != null,
                                        mono = true,
                                    )
                                }
                                Detail(
                                    if (row != null) scopeLabel(row)
                                    else "尚未建立追踪订阅，设置后可自动检索候选资源。"
                                )
                            }
                            if (row != null)
                                TextButton({ c.openSubscription(row.getLong("id")) }) {
                                    Text("订阅详情", color = tokens.accent)
                                }
                            else if (c.subscribe)
                                Button(
                                    { c.open(p.copy(kind = "订阅设置")) },
                                    shape = RoundedCornerShape(tokens.controlRadius),
                                    colors =
                                        ButtonDefaults.buttonColors(
                                            containerColor = tokens.accent,
                                            contentColor = tokens.textOnAccent,
                                        ),
                                ) {
                                    Text("设置订阅")
                                }
                        }
                    }
                }
                if (data.text("overview").isNotBlank())
                    HomeCard {
                        Section("剧情简介")
                        Detail(data.text("overview"))
                    }
                if (c.site)
                    OutlinedButton(
                        { c.open(p.copy(kind = "搜索站点")) },
                        Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(tokens.controlRadius),
                    ) {
                        Text("选择站点搜资源")
                    }
                val seasons = data.rows("seasons").filter { it.optInt("season_number") > 0 }
                if (type == "tv" && seasons.isNotEmpty()) {
                    var season by remember {
                        mutableIntStateOf(
                            p.season.takeIf { it > 0 } ?: seasons.first().getInt("season_number")
                        )
                    }
                    Section("季集", "选择一集查看版本。库不可用时保留待核实状态。")
                    HomeSectionTabs(
                        items = seasons.map { it.getInt("season_number") }.distinct(),
                        selected = season,
                        label = { "第 $it 季" },
                        onSelect = { season = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Remote(c.app, "mobile/media/tv/$id/seasons/$season", refresh) { list ->
                        val episodes = list.rows("episodes")
                        if (episodes.isEmpty()) Detail("本季暂无剧集信息")
                        episodes.forEach { r ->
                            val n = r.getInt("episode_number")
                            ActionLine(
                                r.text("key") + "   " + r.text("title"),
                                r.text("air_date", "播出日期待定"),
                                stateName(r.text("status")),
                                if (c.video) {
                                    {
                                        c.open(
                                            p.copy(
                                                kind = "播放版本",
                                                season = season,
                                                episode = n,
                                            )
                                        )
                                    }
                                } else null,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Subscription(c: Cinema, p: MoviePage, refresh: Long) {
    val id = p.subscription
    val tokens = LocalHomeTokens.current
    // 并行合并订阅详情与媒体元数据，缺少海报或年份时仍可正常展示。
    Remote(
        c.app,
        "subscription-$id",
        refresh,
        fetch = {
            val row = c.app.read("mobile/media/subscriptions/$id")
            val type = row.text("media_type", "movie")
            val tmdb = row.optLong("tmdb_id")
            val media =
                if (tmdb > 0)
                    runCatching { c.app.read("media-discovery/media/$type/$tmdb") }.getOrNull()
                else null
            JSONObject().apply {
                put("row", row)
                if (media != null) put("media", media)
            }
        },
    ) { bundle ->
        val row = bundle.optJSONObject("row")
        if (row != null) {
            val media = bundle.optJSONObject("media")
            val type = row.text("media_type", "movie")
            val isMovie = type == "movie"
            val title = row.text("title")
            val tmdb = row.optLong("tmdb_id")
            val detail = MoviePage("作品详情", tmdb, type, title = title)
            val progress = subscriptionProgress(row)
            val movieProgress = movieProgress(row)
            val workflow = parseWorkflow(row.optJSONObject("workflow"))
            val latestRun = parseLatestRun(row.optJSONObject("latest_run"))
            val rules = row.optJSONObject("rules")
            val candidates = parseCandidates(row.optJSONArray("candidates"))
            val allResults = parseCandidates(row.optJSONArray("all_results"))
            val defaultTab =
                if (p.pickMode && candidates.isEmpty() && allResults.isNotEmpty()) "all"
                else "recommended"
            var tab by remember(id, p.pickMode) { mutableStateOf(defaultTab) }
            var sort by remember { mutableStateOf("默认") }
            val active = if (tab == "all") allResults else candidates
            val sortedCandidates =
                remember(active, sort) { sortSubscriptionCandidates(active, sort) }
            val pickerRequester = remember { BringIntoViewRequester() }
            val coroutineScope = rememberCoroutineScope()
            val rejectionGroups = summarizeRejections(allResults)
            val rejectionSummary = formatRejectionSummary(rejectionGroups)
            val downloadTotal =
                row.optJSONObject("activity")
                    ?.optJSONObject("downloads")
                    ?.optInt("total", 0) ?: 0
            val hasDownloadTasks = downloadTotal > 0 || row.rows("downloads").isNotEmpty()
            val runStatus = latestRun?.status.orEmpty().trim().lowercase()
            val runBusy = runStatus in setOf("queued", "running", "pending")
            val showRejectionCard = !hasDownloadTasks && !runBusy && rejectionGroups.isNotEmpty()
            val showGoal = !isMovie || rules?.optJSONObject("goal") != null
            val searchingPick =
                p.pickMode &&
                    (latestRun == null ||
                        runStatus in
                            setOf("queued", "running", "pending", "failed", "interrupted"))
            var autoPolls by remember(id, p.pickMode) { mutableIntStateOf(0) }
            // 手动选种保存后若检索尚未完成，自动进行有限次数短轮询刷新。
            LaunchedEffect(id, p.pickMode, latestRun?.id, runStatus, autoPolls) {
                if (
                    p.pickMode &&
                        autoPolls < 3 &&
                        (latestRun == null || runStatus in setOf("queued", "running", "pending"))
                ) {
                    delay(1500)
                    autoPolls += 1
                    c.reload()
                }
            }
            // 手动选种模式进入时自动聚焦选种区；数据到达后优先展示有结果的 Tab。
            LaunchedEffect(id, p.pickMode) {
                if (p.pickMode) {
                    delay(350)
                    runCatching { pickerRequester.bringIntoView() }
                }
            }
            LaunchedEffect(p.pickMode, candidates.isEmpty(), allResults.isEmpty()) {
                if (p.pickMode && candidates.isEmpty() && allResults.isNotEmpty()) tab = "all"
            }
            Stack {
                MediaHeroHeader(
                    app = c.app,
                    posterPath =
                        media?.text("poster_path").orEmpty().ifBlank {
                            row.text("poster_path")
                        },
                    title = title,
                    subtitle = scopeLabel(row),
                    meta =
                        listOf(
                                media?.text("date").orEmpty().take(4),
                                if (type == "movie") "电影" else "剧集",
                                if (row.optBoolean("enabled")) "追踪中" else "已暂停",
                            )
                            .filter { it.isNotBlank() }
                            .joinToString(" · "),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HomeBadge(
                            text = if (row.optBoolean("enabled")) "追踪中" else "已暂停",
                            color = if (row.optBoolean("enabled")) tokens.success else tokens.warning,
                            dot = true,
                            mono = true,
                        )
                        HomeBadge(
                            text = if (row.optBoolean("automatic")) "自动下载" else "手动确认",
                            color = if (row.optBoolean("automatic")) tokens.accent else tokens.textSecondary,
                            mono = true,
                        )
                        if (media?.optBoolean("in_library") == true)
                            HomeBadge(text = "在库", color = tokens.success, dot = true, mono = true)
                    }
                }
                if (c.video && tmdb > 0)
                    PrimaryPlayButton("Media3 原画直放") {
                        c.open(detail.copy(kind = "播放版本"))
                    }
                // 订阅进度卡：电影展示五步线性进度，剧集保留四阶段进度；按需展示目标进度条。
                val tone = if (isMovie) movieProgress.tone else progress.tone
                HomeCard(accentBarColor = progressTone(tokens, tone)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                if (isMovie) movieProgress.label else progress.label,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = tokens.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                (if (row.optBoolean("enabled")) "自动追踪已开启" else "自动追踪已关闭") +
                                    " · " +
                                    stateName(row.text("status")) +
                                    (if (row.optBoolean("automatic")) " · 自动下载" else " · 手动确认"),
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.textSecondary,
                            )
                        }
                        HomeBadge(
                            text =
                                when {
                                    isMovie && movieProgress.failed -> "需处理"
                                    isMovie && movieProgress.paused -> "已暂停"
                                    else -> stateName(row.text("status")).ifBlank { "状态未知" }
                                },
                            color = progressTone(tokens, tone),
                            dot = true,
                            mono = true,
                        )
                    }
                    if (isMovie) MovieStageIndicator(movieProgress) else StageIndicator(progress.stage)
                    // 下载进度条。
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "下载进度",
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = HomeMonoFont
                                ),
                            color = tokens.textSecondary,
                        )
                        Text(
                            progress.downloadLabel,
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = HomeMonoFont,
                                    fontWeight = FontWeight.Bold,
                                ),
                            color = tokens.accent,
                        )
                    }
                    HomeProgressBar(
                        progress = progress.downloadFraction,
                        color = tokens.accent,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Detail(progress.downloadNote)
                    // 电影未显式配置质量目标时隐藏个人目标进度条，避免冗余信息。
                    if (showGoal) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                progress.goalLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.textSecondary,
                            )
                            if (progress.goalCount.isNotBlank())
                                Text(
                                    progress.goalCount,
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = HomeMonoFont,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                    color = tokens.purple,
                                )
                        }
                        HomeProgressBar(
                            progress = progress.goalFraction,
                            color = tokens.purple,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (progress.goalNote.isNotBlank()) Detail(progress.goalNote)
                    }
                    // 内联入库流程摘要与最新日志，等宽字体展示便于快速定位阶段。
                    if (workflow != null) {
                        val blockShape = RoundedCornerShape(tokens.controlRadius)
                        Column(
                            Modifier.fillMaxWidth()
                                .clip(blockShape)
                                .background(tokens.bgInner)
                                .border(1.dp, tokens.border, blockShape)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                HomeBadge(
                                    text = workflowStageName(workflow.stage),
                                    color = progressTone(tokens, tone),
                                    mono = true,
                                )
                                Text(
                                    workflow.message.ifBlank {
                                        if (workflow.status.isNotBlank()) workflow.status
                                        else "入库流程进行中"
                                    },
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            workflow.logs.takeLast(3).forEach { log ->
                                val line =
                                    listOf(
                                            log.time
                                                .take(19)
                                                .replace('T', ' ')
                                                .trim(),
                                            workflowStageName(log.stage).takeIf {
                                                log.stage.isNotBlank()
                                            }.orEmpty(),
                                            log.message.ifBlank { log.status },
                                        )
                                        .filter { it.isNotBlank() }
                                        .joinToString("  ")
                                if (line.isNotBlank())
                                    Text(
                                        line,
                                        style =
                                            MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = FontFamily.Monospace
                                            ),
                                        color = tokens.textSecondary,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                            }
                        }
                    }
                    val next = row.text("next_run_at").take(16).replace('T', ' ')
                    if (next.isNotEmpty())
                        Text(
                            "下次检查 · $next",
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = HomeMonoFont
                                ),
                            color = tokens.textTertiary,
                        )
                }
                // 未命中自动规则时的内联拒因摘要卡与一键手动挑选入口。
                if (showRejectionCard) {
                    HomeCard(accentBarColor = tokens.warning) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    "本轮未自动命中",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = tokens.textPrimary,
                                )
                                Detail("自动筛选未产生下载，共过滤：" + rejectionSummary)
                            }
                            HomeBadge(text = "规则过滤", color = tokens.warning, dot = true, mono = true)
                        }
                        Button(
                            {
                                tab = "all"
                                coroutineScope.launch {
                                    delay(60)
                                    runCatching { pickerRequester.bringIntoView() }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(tokens.controlRadius),
                            colors =
                                ButtonDefaults.buttonColors(
                                    containerColor = tokens.accent,
                                    contentColor = tokens.textOnAccent,
                                ),
                        ) {
                            Text("直接手动挑选种子")
                        }
                    }
                }
                // 手动选种进入且检索尚未完成时展示友好提示，并支持一键刷新与有限轮询。
                if (searchingPick) {
                    HomeCard(accentBarColor = tokens.accent) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    if (runBusy || latestRun == null) "正在检索候选资源"
                                    else "本轮检索尚未完成",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = tokens.textPrimary,
                                )
                                Detail(
                                    when {
                                        latestRun == null || runStatus == "queued" ->
                                            "订阅已保存，系统正在排队检索；稍后会自动刷新候选结果。"
                                        runStatus == "running" ->
                                            "正在匹配站点资源，完成后会显示推荐候选与全部结果。"
                                        runStatus in setOf("failed", "interrupted") ->
                                            "本轮检索未成功，可点击刷新或重新检查候选资源。"
                                        else -> "检索仍在处理中，可手动刷新查看最新结果。"
                                    }
                                )
                            }
                            HomeBadge(text = "检索中", color = tokens.accent, dot = true, mono = true)
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                { c.reload() },
                                shape = RoundedCornerShape(tokens.controlRadius),
                            ) {
                                Text("立即刷新")
                            }
                            if (autoPolls > 0)
                                Text(
                                    "已自动刷新 $autoPolls/3 次",
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = HomeMonoFont
                                        ),
                                    color = tokens.textTertiary,
                                )
                        }
                    }
                }
                // 订阅操作区：保留追踪调整、范围规则、重新检索、提醒与作品入口。
                HomeCard {
                    OutlinedButton(
                        { c.tracking(id) },
                        Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(tokens.controlRadius),
                    ) {
                        Text("查看与调整追踪状态")
                    }
                    if (c.subscribe) {
                        Button(
                            { c.open(detail.copy(kind = "订阅设置", subscription = id)) },
                            Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(tokens.controlRadius),
                        ) {
                            Text("修改订阅范围与规则")
                        }
                        TextButton({
                            c.ask("重新检索", "按当前站点和规则预览，不会下发下载。", "开始检索") {
                                if (
                                    c.submit(
                                        "candidate",
                                        id,
                                        "mobile/media/subscriptions/$id/scan",
                                    ) != null
                                ) {
                                    c.notice("已加入检索，请稍后刷新")
                                    c.reload()
                                }
                            }
                        }) {
                            Text("检查候选资源")
                        }
                    }
                    if (type == "tv" && c.app.supports("calendar"))
                        Toggle("到达与缺集提醒", row.optBoolean("reminders")) { value ->
                            c.execute {
                                c.app.write(
                                    "mobile/media/subscriptions/$id/reminders",
                                    json("enabled" to value, "timezone" to ZoneId.systemDefault().id),
                                    "PUT",
                                )
                                c.reload()
                            }
                        }
                    TextButton({ c.open(detail) }) { Text("查看作品与播放版本") }
                }
                if (c.subscribe) {
                    Section("选种", "从推荐候选或全部结果中挑选版本，提交前会核对实际覆盖。")
                    Column(
                        Modifier.fillMaxWidth().bringIntoViewRequester(pickerRequester),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        HomeSectionTabs(
                            items = listOf("recommended", "all"),
                            selected = tab,
                            label = {
                                if (it == "recommended") "推荐候选 (${candidates.size})"
                                else "全部结果 (${allResults.size})"
                            },
                            onSelect = { tab = it },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (active.isEmpty()) {
                            HomeCard {
                                Text(
                                    if (tab == "recommended" && allResults.isNotEmpty())
                                        "推荐候选为空，可切换到「全部结果」手动挑选。"
                                    else "暂无可确认的资源",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tokens.textSecondary,
                                )
                                if (row.optBoolean("enabled"))
                                    Text(
                                        "可点击「检查候选资源」重新检索，或稍后下拉刷新。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.textTertiary,
                                    )
                                if (tab == "recommended" && allResults.isNotEmpty())
                                    TextButton({ tab = "all" }) {
                                        Text(
                                            "查看全部结果 (${allResults.size})",
                                            color = tokens.accent,
                                        )
                                    }
                            }
                        } else {
                            // 排序切换条：默认 / 做种最多 / 体积最小 / 促销优先。
                            HomeSectionTabs(
                                items = listOf("默认", "做种最多", "体积最小", "促销优先"),
                                selected = sort,
                                label = { it },
                                onSelect = { sort = it },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            sortedCandidates.forEach { r ->
                                CandidateCard(c, detail, id, r)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 候选资源卡片：展示清晰度、促销标签、做种、体积与站点，超规则条目提示拒因。 */
@Composable
private fun CandidateCard(
    c: Cinema,
    detail: MoviePage,
    subscriptionId: Long,
    r: SubscriptionCandidate,
) {
    val tokens = LocalHomeTokens.current
    val override = !r.isCandidate
    val promotion = candidatePromotionLabel(r)
    val meta =
        listOfNotNull(
                r.siteName.takeIf { it.isNotBlank() },
                r.seeders?.let { "做种 $it" },
                r.size?.let { bytes(it) },
                r.outside.joinToString("、").takeIf { it.isNotBlank() }?.let { "范围外 · $it" },
            )
            .joinToString(" · ")
    HomeCard(
        accentBarColor = if (override) tokens.warning else tokens.accent,
        onClick =
            if (r.resourceId > 0) {
                {
                    c.open(
                        detail.copy(
                            kind = "核对下载",
                            subscription = subscriptionId,
                            resource = r.resourceId,
                            run = r.runId,
                            title = r.title,
                            allowRuleOverride = override,
                        )
                    )
                }
            } else null,
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    r.title.ifBlank { "未命名资源" },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (r.resolution.isNotBlank())
                        HomeBadge(text = r.resolution, color = tokens.accent, mono = true)
                    if (promotion.isNotBlank())
                        HomeBadge(
                            text = promotion,
                            color = if (promotion == "免费") tokens.success else tokens.purple,
                            mono = true,
                        )
                    if (override && r.rejectionText.isNotBlank())
                        HomeBadge(text = r.rejectionText, color = tokens.warning, mono = true)
                }
                if (meta.isNotBlank())
                    Text(
                        meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                if (!override && r.message.isNotBlank())
                    Text(
                        r.message,
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textTertiary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
            }
            HomeBadge(
                text = if (override) "超规则" else "预检",
                color = if (override) tokens.warning else tokens.accent,
                mono = true,
            )
        }
    }
}

@Composable
internal fun SubscriptionForm(c: Cinema, p: MoviePage, refresh: Long) {
    if (!c.subscribe) return
    val id = p.id
    val type = p.type
    Remote(
        c.app,
        "subscription-form-$id-${p.subscription}",
        refresh,
        fetch = {
            coroutineScope {
                val d = async { c.app.read("media-discovery/media/$type/$id") }
                val targets = async { c.app.read("mobile/download-targets?media_type=$type") }
                val sites = async { c.app.read("media-discovery/sources") }
                val existing =
                    if (p.subscription > 0)
                        c.app.read("mobile/media/subscriptions/${p.subscription}")
                    else null
                json(
                    "media" to d.await(),
                    "targets" to targets.await(),
                    "sites" to sites.await(),
                    "existing" to existing,
                )
            }
        },
    ) { bundle ->
        key(bundle) { Editor(c, p, bundle) }
    }
}

internal fun validatedScope(
    seasons: Set<Int>,
    episodes: Map<Int, Set<Int>>,
    individual: Boolean,
): JSONObject? {
    if (!individual) return null
    require(seasons.isNotEmpty() && seasons.all { !episodes[it].isNullOrEmpty() })
    require(seasons.sumOf { episodes.getValue(it).size } <= 500)
    return JSONObject().apply {
        for (s in seasons.sorted()) {
            require(s in 1..99 && episodes.getValue(s).all { it in 1..999 })
            put(s.toString(), org.json.JSONArray(episodes.getValue(s).sorted()))
        }
    }
}

@Composable
private fun Editor(c: Cinema, p: MoviePage, bundle: JSONObject) {
    val tokens = LocalHomeTokens.current
    val media = bundle.optJSONObject("media") ?: JSONObject()
    val old = bundle.optJSONObject("existing")
    val base = old?.optJSONObject("rules") ?: JSONObject()
    val targets = parseDownloadTargets(bundle.optJSONObject("targets"))
    val policy = targets.policy
    val usableTarget = targets.preferredTarget()
    val sources =
        bundle
            .optJSONObject("sites")
            ?.rows()
            .orEmpty()
            .filter { it.optBoolean("is_active") && it.optBoolean("enabled") }
    val series = p.type == "tv"
    val seasons =
        media.rows("seasons").map { it.optInt("season_number") }.filter { it in 1..99 }
    val quality = base.optJSONObject("selection_overrides") ?: JSONObject()
    val limits = base.optJSONObject("limit_overrides") ?: JSONObject()
    val oldAuto =
        old?.let { row ->
            row.optBoolean("automatic") ||
                (row.optBoolean("enabled") &&
                    row.optJSONObject("rules")?.optBoolean("automatic_download", false) == true)
        } ?: false
    val canAutoGlobal = targets.automatic && usableTarget != null
    val initialMode =
        when {
            !canAutoGlobal -> "manual"
            old != null -> if (oldAuto) "auto" else "manual"
            targets.defaultSubscriptionMode == "manual" -> "manual"
            else -> "auto"
        }
    var mode by remember { mutableStateOf(initialMode) }
    var tracking by remember { mutableStateOf(old?.optBoolean("enabled") ?: (mode == "auto")) }
    val oldTargetId =
        old?.optLong("target_id", -1L)?.takeIf { id ->
            targets.items.any { it.id == id && it.version.isNotBlank() }
        }
    var targetId by remember { mutableLongStateOf(oldTargetId ?: usableTarget?.id ?: -1L) }
    val selectedTarget =
        targets.items.firstOrNull { it.id == targetId }?.takeIf { it.version.isNotBlank() }
    val canAuto = targets.automatic && selectedTarget != null
    var selected by remember {
        mutableStateOf(
            base.strings("seasons").mapNotNull { it.toIntOrNull() }.toSet()
        )
    }
    var individual by remember { mutableStateOf(base.optJSONObject("episode_scope") != null) }
    var episodes by remember { mutableStateOf(episodesOf(base)) }
    var tvSearchMode by remember {
        mutableStateOf(
            normalizeTvSearchMode(base.text("tv_search_mode", targets.defaultTvSearchMode))
        )
    }
    var useAllSites by remember {
        mutableStateOf(
            if (old != null && base.has("use_all_sites")) base.optBoolean("use_all_sites")
            else if (old != null && base.strings("site_ids").isNotEmpty()) false
            else true
        )
    }
    var sites by remember {
        mutableStateOf(
            base
                .strings("site_ids")
                .mapNotNull { it.toLongOrNull() }
                .toSet()
                .intersect(sources.map { it.getLong("id") }.toSet())
        )
    }
    var expanded by remember { mutableStateOf(false) }
    var selectionTouched by remember {
        mutableStateOf((base.optJSONObject("selection_overrides")?.length() ?: 0) > 0)
    }
    var limitsTouched by remember {
        mutableStateOf((base.optJSONObject("limit_overrides")?.length() ?: 0) > 0)
    }
    val oldResolutions = quality.strings("resolutions")
    var preferred by remember {
        mutableStateOf(
            oldResolutions.firstOrNull() ?: policy.resolutions.firstOrNull() ?: "1080p"
        )
    }
    var strict by remember { mutableStateOf(oldResolutions.size == 1) }
    var free by remember {
        mutableStateOf(if (quality.has("free_only")) quality.optBoolean("free_only") else policy.freeOnly)
    }
    var hdr by remember { mutableStateOf(parseTriState(quality, "hdr", policy.hdr)) }
    var dolbyVision by remember {
        mutableStateOf(parseTriState(quality, "dolby_vision", policy.dolbyVision))
    }
    var dolbyAtmos by remember {
        mutableStateOf(parseTriState(quality, "dolby_atmos", policy.dolbyAtmos))
    }
    var originalDisc by remember {
        mutableStateOf(parseTriState(quality, "original_disc", policy.originalDisc))
    }
    var minSeeders by remember {
        mutableStateOf(
            if (quality.has("min_seeders") && !quality.isNull("min_seeders"))
                normalizeMinSeeders(quality.optInt("min_seeders", policy.minSeeders)).toString()
            else normalizeMinSeeders(policy.minSeeders).toString()
        )
    }
    var size by remember {
        mutableStateOf(
            numberText(
                if (quality.has("max_size_gb")) quality.optDouble("max_size_gb", policy.maxSizeGb)
                else policy.maxSizeGb
            )
        )
    }
    var daily by remember {
        mutableStateOf(
            (if (limits.has("max_downloads_per_day")) limits.optInt("max_downloads_per_day", 3)
            else 3)
                .toString()
        )
    }
    var reserve by remember {
        mutableStateOf(
            (if (limits.has("min_free_space_gb")) limits.optInt("min_free_space_gb", 20) else 20)
                .toString()
        )
    }
    var goal by remember { mutableStateOf(base.optJSONObject("goal")?.text("target") ?: "") }
    val scope = runCatching { validatedScope(selected, episodes, individual) }.getOrNull()
    val summary =
        if (!series) "电影"
        else if (individual && scope == null) "每季至少选一集，共不超过 500 集"
        else scopeLabel(json("seasons" to selected.sorted(), "episode_scope" to scope))
    val sizeValue = size.toDoubleOrNull()
    val minSeedersValue = minSeeders.toIntOrNull()
    val conflictMessage = qualityConflictMessage(hdr, dolbyVision)
    val ready =
        (selectedTarget != null || targetId == -1L) &&
            (!individual || scope != null) &&
            (useAllSites || sites.isNotEmpty()) &&
            (mode != "auto" || canAuto) &&
            conflictMessage.isBlank() &&
            (daily.toIntOrNull() ?: 0) in 1..30 &&
            (reserve.toIntOrNull() ?: -1) in 0..100000 &&
            (sizeValue ?: 0.0) in 0.1..2048.0 &&
            (minSeedersValue ?: -1) in 1..10000
    val mediaTitle = media.text("title", p.title)
    val year = media.text("date", media.text("release_date")).take(4)
    val seasonCount = media.rows("seasons").count { it.optInt("season_number") in 1..99 }
    val policySummary = formatPolicySummary(policy, automatic = mode == "auto")
    val ruleStep = if (series) 3 else 2
    val advancedStep = if (series) 4 else 3
    Stack {
        // 顶部作品摘要卡：标题、媒体类型、年份与季数。
        HomeCard(accentBarColor = tokens.accent) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        mediaTitle.ifBlank { p.title.ifBlank { "未命名作品" } },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HomeBadge(
                            text = if (series) "剧集" else "电影",
                            color = tokens.accent,
                            mono = true,
                        )
                        if (year.isNotBlank())
                            HomeBadge(text = year, color = tokens.textSecondary, mono = true)
                        if (series && seasonCount > 0)
                            HomeBadge(
                                text = "共 $seasonCount 季",
                                color = tokens.purple,
                                mono = true,
                            )
                    }
                    Text(
                        (if (old != null) "编辑订阅 · " else "新建订阅 · ") + summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                }
            }
        }
        Section("1. 获取与入库方式", "选择自动入库或先订阅后手动挑选种子")
        // 自动入库卡片：需要全局自动下载开启且存在可用入库方案。
        HomeCard(
            accentBarColor =
                when {
                    mode == "auto" -> tokens.accent
                    !canAuto -> tokens.border
                    else -> tokens.border
                },
            focus = mode == "auto",
            onClick =
                if (canAuto) {
                    {
                        mode = "auto"
                        tracking = true
                    }
                } else null,
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "自动入库（默认推荐）",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = tokens.textPrimary,
                        )
                        if (mode == "auto")
                            HomeBadge(text = "已选", color = tokens.accent, dot = true, mono = true)
                        if (!canAuto)
                            HomeBadge(text = "不可用", color = tokens.warning, mono = true)
                    }
                    Text(
                        "命中全局规则后自动下载并入库，无需手动确认。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                    when {
                        !targets.automatic ->
                            Detail(
                                "全局自动下载未开启：请先在服务端开启自动下载，或改用手动选种。",
                                true,
                            )
                        usableTarget == null ->
                            Detail(
                                "暂无可用入库方案：请先在服务端配置入库方案，或改用手动选种。",
                                true,
                            )
                        !canAuto ->
                            Detail(
                                "当前未选择可用入库方案，请恢复默认方案或改用手动选种。",
                                true,
                            )
                        else ->
                            Detail(
                                "将绑定入库方案「${selectedTarget.name}」，沿用全局默认筛选策略。"
                            )
                    }
                }
            }
        }
        // 手动选种卡片：仍尽量绑定可用入库方案，便于保存后直接预检选种。
        HomeCard(
            accentBarColor = if (mode == "manual") tokens.accent else tokens.border,
            focus = mode == "manual",
            onClick = {
                mode = "manual"
                tracking = false
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "手动选种（自选版本）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    if (mode == "manual")
                        HomeBadge(text = "已选", color = tokens.accent, dot = true, mono = true)
                }
                Text(
                    "保存后进入订阅详情页，从推荐候选或全部结果中挑选种子，先预检再下载。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                )
                Detail(
                    if (selectedTarget != null)
                        "仍会绑定入库方案「${selectedTarget.name}」，便于保存后直接预检选种。"
                    else "当前没有可用入库方案，可先保存订阅，待服务端配置方案后再选种。"
                )
            }
        }
        if (series) {
            Section("2. 追剧方式", "按季整包或按集逐集追更")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // 按季追剧卡片。
                HomeCard(
                    modifier = Modifier.weight(1f),
                    accentBarColor =
                        if (tvSearchMode == "season_complete") tokens.accent else tokens.border,
                    focus = tvSearchMode == "season_complete",
                    onClick = { tvSearchMode = "season_complete" },
                ) {
                    Text(
                        "按季追剧",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    Text(
                        "整季包",
                        style =
                            MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                        color =
                            if (tvSearchMode == "season_complete") tokens.accent
                            else tokens.textSecondary,
                    )
                    Detail("按整季检索完整季包，适合补番。")
                }
                // 按集追剧卡片。
                HomeCard(
                    modifier = Modifier.weight(1f),
                    accentBarColor =
                        if (tvSearchMode == "episodes") tokens.accent else tokens.border,
                    focus = tvSearchMode == "episodes",
                    onClick = { tvSearchMode = "episodes" },
                ) {
                    Text(
                        "按集追剧",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    Text(
                        "逐集追更",
                        style =
                            MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                        color =
                            if (tvSearchMode == "episodes") tokens.accent
                            else tokens.textSecondary,
                    )
                    Detail("按集检索与更新，适合追新剧。")
                }
            }
            Text(
                "季筛选（不选即表示全部正片季）",
                style = MaterialTheme.typography.labelMedium,
                color = tokens.textSecondary,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                seasons.forEach { n ->
                    FilterChip(
                        n in selected,
                        {
                            selected = if (n in selected) selected - n else selected + n
                        },
                        label = { Text("第 $n 季") },
                    )
                }
            }
            if (individual && selected.isEmpty())
                Detail("已开启逐集选择，请先在上方选择要筛选的季。", true)
        }
        Section("$ruleStep. 生效默认规则", "未展开高级自定义时严格沿用全局策略")
        HomeCard(accentBarColor = tokens.border) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    policySummary,
                    Modifier.weight(1f),
                    style =
                        MaterialTheme.typography.bodyMedium.copy(fontFamily = HomeMonoFont),
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.textPrimary,
                )
                HomeBadge(
                    text = if (mode == "auto") "自动入库" else "手动选种",
                    color = if (mode == "auto") tokens.accent else tokens.warning,
                    mono = true,
                )
            }
            Detail(
                if (!selectionTouched && !limitsTouched)
                    "尚未修改任何高级覆盖项，提交时会发送空覆盖对象并动态沿用全部活跃搜索站点。"
                else "高级覆盖项已修改，将在提交时一并保存。"
            )
        }
        // 默认折叠的高级自定义区。
        SurfaceCard(click = { expanded = !expanded }) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        "$advancedStep. 高级自定义（覆盖全局规则/站点/方案）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    Detail(if (expanded) "点击收起" else "默认沿用全局策略，点击展开")
                }
                HomeBadge(
                    text = if (expanded) "收起" else "展开",
                    color = tokens.accent,
                    mono = true,
                )
            }
        }
        if (expanded) {
            HomeCard {
                if (series) {
                    Section("剧集逐集范围（episode_scope）")
                    // 使用 FlowRow 而非横向滚动 Row，避免仅两项选项出现嵌套横向滚动并确保滚动定位准确。
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            !individual,
                            { individual = false },
                            label = { Text("按季追踪") },
                        )
                        FilterChip(
                            individual,
                            {
                                individual = true
                                // 后端规定逐集选择仅支持按集追剧模式，开启时自动切回按集模式避免冲突。
                                tvSearchMode = "episodes"
                            },
                            label = { Text("逐集选择") },
                        )
                    }
                    if (individual) {
                        if (selected.isEmpty()) Detail("请先在上方选择要逐集筛选的季")
                        else
                            for (n in selected.sorted()) {
                                Text(
                                    "第 $n 季 · 已选 ${episodes[n].orEmpty().size} 集",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.textSecondary,
                                )
                                Remote(c.app, "mobile/media/tv/${p.id}/seasons/$n") { data ->
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        data.rows("episodes").forEach { item ->
                                            val k = item.optInt("episode_number")
                                            val group = episodes[n].orEmpty()
                                            FilterChip(
                                                k in group,
                                                {
                                                    episodes =
                                                        episodes +
                                                            (n to
                                                                if (k in group) group - k
                                                                else group + k)
                                                },
                                                label = {
                                                    Text(
                                                        "第 $k 集 · " +
                                                            stateName(item.text("status"))
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                    } else {
                        Detail("按季范围追踪全部正片集；开启逐集选择可精确指定集数。")
                    }
                }
                Section("站点、方案与追踪")
                Toggle("动态沿用全部活跃搜索站点", useAllSites) { useAllSites = it }
                if (useAllSites) {
                    Detail("将自动使用全部当前活跃的搜索站点，无需单独选择。")
                } else {
                    if (sources.isEmpty())
                        Detail("没有可搜索的站点，请先在家庭服务中配置")
                    sources.forEach { row ->
                        val siteId = row.getLong("id")
                        Toggle(row.text("name"), siteId in sites) {
                            sites = if (it) sites + siteId else sites - siteId
                        }
                    }
                }
                Section("入库方案")
                Chips(
                    buildList {
                        add(-1L to "暂无方案")
                        targets.items
                            .filter { it.version.isNotBlank() }
                            .forEach { add(it.id to it.name) }
                    },
                    targetId,
                ) { value ->
                    targetId = value
                    if (value < 0L && mode == "auto") {
                        mode = "manual"
                        tracking = false
                    }
                }
                Toggle("开启独立追踪（enabled）", tracking) { tracking = it }
            }
            HomeCard {
                Section(
                    "质量与限制覆盖",
                    if (!selectionTouched && !limitsTouched) "当前沿用全局默认规则，修改任意项后才会提交覆盖"
                    else "已修改覆盖项",
                )
                Detail("全局默认 · $policySummary")
                Chips(
                    listOf("1080p", "2160p", "720p").map { it to it },
                    preferred,
                ) {
                    preferred = it
                    selectionTouched = true
                }
                Toggle("必须满足所选分辨率（仅保留该清晰度）", strict) {
                    strict = it
                    selectionTouched = true
                }
                Chips(
                    listOf(
                        "any" to "不限 HDR",
                        "require" to "必须 HDR",
                        "exclude" to "排除 HDR",
                    ),
                    hdr,
                ) {
                    hdr = it
                    selectionTouched = true
                }
                Chips(
                    listOf(
                        "any" to "不限 DV",
                        "require" to "必须 DV",
                        "exclude" to "排除 DV",
                    ),
                    dolbyVision,
                ) {
                    dolbyVision = it
                    selectionTouched = true
                }
                Chips(
                    listOf(
                        "any" to "不限 Atmos",
                        "require" to "必须 Atmos",
                        "exclude" to "排除 Atmos",
                    ),
                    dolbyAtmos,
                ) {
                    dolbyAtmos = it
                    selectionTouched = true
                }
                Toggle("仅免费资源", free) {
                    free = it
                    selectionTouched = true
                }
                Chips(
                    listOf(
                        "any" to "不限原盘",
                        "require" to "仅原盘",
                        "exclude" to "排除原盘",
                    ),
                    originalDisc,
                ) {
                    originalDisc = it
                    selectionTouched = true
                }
                Numeric("最低做种人数", minSeeders) {
                    minSeeders = it
                    selectionTouched = true
                }
                if (conflictMessage.isNotBlank()) Detail(conflictMessage, true)
                Numeric("单个资源上限 GB", size, decimal = true) {
                    size = it
                    selectionTouched = true
                }
                Numeric("每日下载上限", daily) {
                    daily = it
                    limitsTouched = true
                }
                Numeric("剩余空间下限 GB", reserve) {
                    reserve = it
                    limitsTouched = true
                }
            }
            HomeCard {
                Section("完成条件（Goal）")
                Chips(
                    buildList {
                        add("" to "不设质量目标")
                        if (c.library) add("library" to "媒体库")
                        if (c.app.can("MEDIA_ORGANIZER_READ")) add("local" to "本地文件")
                    },
                    goal,
                ) {
                    goal = it
                }
                if (goal.isEmpty())
                    Detail("未配置目标时，电影详情页不显示个人目标进度条。")
            }
        }
        if (!ready) Detail("请核对选集、站点、方案与数值限制", true)
        val saveLabel =
            when {
                mode == "manual" -> "订阅并挑选种子"
                old != null -> "保存订阅设置"
                else -> "确认订阅并自动入库"
            }
        // 底部通栏主按钮：直接提交保存，不再弹出长文本二次确认弹窗。
        Button(
            {
                val selection =
                    if (selectionTouched) {
                        val order =
                            if (strict) listOf(preferred)
                            else
                                (listOf(preferred) +
                                        policy.resolutions +
                                        listOf("1080p", "2160p", "720p"))
                                    .distinct()
                        buildSelectionOverrides(
                            resolutions = order,
                            freeOnly = free,
                            originalDisc = originalDisc,
                            hdr = hdr,
                            dolbyVision = dolbyVision,
                            dolbyAtmos = dolbyAtmos,
                            minSeeders = minSeeders.toIntOrNull() ?: policy.minSeeders,
                            maxSizeGb = size.toDoubleOrNull() ?: policy.maxSizeGb,
                        )
                    } else JSONObject()
                val caps =
                    if (limitsTouched) {
                        JSONObject().apply {
                            put("max_downloads_per_day", daily.toIntOrNull() ?: 3)
                            put("min_free_space_gb", reserve.toIntOrNull() ?: 20)
                        }
                    } else JSONObject()
                val goalObject =
                    if (goal.isEmpty()) null
                    else
                        JSONObject((base.optJSONObject("goal") ?: JSONObject()).toString())
                            .apply {
                                put("target", goal)
                                put("hdr", normalizeTriState(hdr))
                                put(
                                    "resolutions",
                                    JSONArray(if (strict) listOf(preferred) else emptyList<String>()),
                                )
                            }
                val body =
                    buildSubscriptionPayload(
                        SubscriptionPayloadInput(
                            tmdbId = p.id,
                            mediaType = p.type,
                            automatic = mode == "auto",
                            tvSearchMode = if (series) tvSearchMode else null,
                            seasons = selected.sorted(),
                            episodeScope = scope,
                            useAllSites = useAllSites,
                            siteIds = sites.sorted(),
                            target = selectedTarget,
                            enabled = tracking,
                            automaticDownload = mode == "auto",
                            selectionOverrides = selection,
                            limitOverrides = caps,
                            goal = goalObject,
                            expectedState = old?.text("expected_state")?.takeIf { it.isNotBlank() },
                            confirmedEpisodeScope = old?.optJSONObject("episode_scope"),
                        )
                    )
                c.execute {
                    val savedId =
                        c.submit(
                            "subscription",
                            p.id,
                            "mobile/media/subscriptions" +
                                if (old != null) "/${p.subscription}" else "",
                            body,
                            if (old != null) "PUT" else "POST",
                        )
                    if (savedId != null) {
                        c.preference =
                            json(
                                "selection_overrides" to selection,
                                "limit_overrides" to caps,
                                "site_ids" to sites.toList(),
                                "use_all_sites" to useAllSites,
                            )
                        c.back()
                        c.openSubscription(savedId, pickMode = mode == "manual")
                        c.reload()
                    }
                }
            },
            enabled = ready,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(tokens.controlRadius),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = tokens.accent,
                    contentColor = tokens.textOnAccent,
                ),
        ) {
            Text(
                saveLabel,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

/** 将数值格式化为输入框文本，整数不显示小数位。 */
private fun numberText(value: Double): String =
    when {
        !value.isFinite() || value <= 0.0 -> ""
        value == value.toLong().toDouble() -> value.toLong().toString()
        else -> "%.2f".format(java.util.Locale.ROOT, value).trimEnd('0').trimEnd('.')
    }

@Composable
internal fun Numeric(
    label: String,
    value: String,
    decimal: Boolean = false,
    change: (String) -> Unit,
) {
    OutlinedTextField(
        value,
        {
            var next = it.filter { ch -> ch.isDigit() || (decimal && ch == '.') }.take(8)
            if (decimal && next.count { ch -> ch == '.' } > 1) {
                next = next.substringBefore('.') + "." + next.substringAfter('.').replace(".", "")
            }
            change(next)
        },
        singleLine = true,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions =
            androidx.compose.foundation.text.KeyboardOptions(
                keyboardType =
                    if (decimal) androidx.compose.ui.text.input.KeyboardType.Decimal
                    else androidx.compose.ui.text.input.KeyboardType.Number
            ),
    )
}
