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

/** 轻量远程状态容器：统一承载加载、成功与失败降级信息。 */
internal sealed interface HubRemote<out T> {
    data object Loading : HubRemote<Nothing>

    data class Ok<T>(val value: T) : HubRemote<T>

    data class Error(val message: String, val status: Int = 0) : HubRemote<Nothing>
}

/** 读取远程数据并在 key/version 变化时重试；协程取消会继续向上传播。 */
@Composable
internal fun <T> rememberHubRemote(
    key: Any?,
    version: Any?,
    block: suspend () -> T,
): HubRemote<T> {
    val state =
        androidx.compose.runtime.key(key, version) {
            produceState<HubRemote<T>>(initialValue = HubRemote.Loading, key, version) {
            value = HubRemote.Loading
            try {
                val loaded = block()
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                value = HubRemote.Ok(loaded)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                value = HubRemote.Error(e.friendly(), (e as? Fault)?.status ?: 0)
            }
            }
        }
    return state.value
}

/** 读取分页/多字段包装中的对象数组，兼容 items、candidates、policies 等不同字段名。 */
internal fun jsonRows(obj: JSONObject, vararg keys: String): List<JSONObject> {
    val names = if (keys.isEmpty()) arrayOf("items") else keys
    for (name in names) {
        val array = obj.optJSONArray(name) ?: continue
        val list = ArrayList<JSONObject>(array.length())
        for (i in 0 until array.length()) array.optJSONObject(i)?.let(list::add)
        return list
    }
    return emptyList()
}

/** 兼容多个候选数值字段，依次返回第一个有效长整数值。 */
internal fun JSONObject.anyLong(vararg keys: String): Long? {
    for (key in keys) {
        if (isNull(key)) continue
        val value = opt(key)
        when (value) {
            is Number -> return value.toLong()
            is String ->
                value.trim().toLongOrNull()?.let { return it }
                    ?: value.trim().toDoubleOrNull()?.toLong()?.let { return it }
        }
    }
    return null
}

/** 兼容多个候选浮点字段，依次返回第一个有效数值。 */
internal fun JSONObject.anyDouble(vararg keys: String): Double? {
    for (key in keys) {
        if (isNull(key)) continue
        val value = opt(key)
        when (value) {
            is Number -> return value.toDouble()
            is String -> value.trim().toDoubleOrNull()?.let { return it }
        }
    }
    return null
}

/** 兼容多个候选字符串字段，跳过空值与 JSON null。 */
internal fun JSONObject.anyString(vararg keys: String): String {
    for (key in keys) {
        if (isNull(key)) continue
        val value = opt(key)
        if (value is String && value.isNotBlank()) return value
        if (value is Number || value is Boolean) return value.toString()
    }
    return ""
}

/** 兼容多个候选布尔字段，缺失或格式异常时回退默认值。 */
internal fun JSONObject.anyBool(default: Boolean = false, vararg keys: String): Boolean {
    for (key in keys) {
        if (isNull(key)) continue
        val value = opt(key)
        when (value) {
            is Boolean -> return value
            is Number -> return value.toInt() != 0
            is String -> {
                val text = value.trim().lowercase(Locale.ROOT)
                if (text in setOf("true", "1", "yes", "on")) return true
                if (text in setOf("false", "0", "no", "off")) return false
            }
        }
    }
    return default
}

/** 将秒/毫秒时间戳、数字字符串与 ISO 时间统一转换为毫秒时间。 */
internal fun parseFlexibleTimeMs(value: Any?): Long {
    return when (value) {
        null,
        JSONObject.NULL -> 0L
        is Number -> {
            val n = value.toLong()
            if (n <= 0L) 0L else if (n < 100_000_000_000L) n * 1000L else n
        }
        is String -> {
            val text = value.trim()
            if (text.isEmpty()) 0L
            else
                text.toLongOrNull()?.let { n ->
                    if (n <= 0L) 0L else if (n < 100_000_000_000L) n * 1000L else n
                } ?: parseTime(text)
        }
        else -> 0L
    }
}

/** 读取对象中的首个时间字段并转换为毫秒。 */
internal fun JSONObject.anyTime(vararg keys: String): Long {
    for (key in keys) {
        if (isNull(key)) continue
        val value = parseFlexibleTimeMs(opt(key))
        if (value > 0L) return value
    }
    return 0L
}

/** 格式化字节数：按二进制单位展示 B / KiB / MiB / GiB / TiB，负数回退为占位符。 */
internal fun humanBytes(bytes: Long): String {
    if (bytes < 0L) return "—"
    if (bytes < 1024L) return "$bytes B"
    val kib = bytes / 1024.0
    if (kib < 1024.0) return String.format(Locale.ROOT, "%.1f KiB", kib)
    val mib = kib / 1024.0
    if (mib < 1024.0) return String.format(Locale.ROOT, "%.1f MiB", mib)
    val gib = mib / 1024.0
    if (gib < 1024.0) return String.format(Locale.ROOT, "%.2f GiB", gib)
    return String.format(Locale.ROOT, "%.2f TiB", gib / 1024.0)
}

/** 格式化实时传输速率，例如 B/s、KiB/s 与 MiB/s。 */
internal fun humanRate(bytesPerSecond: Long): String =
    if (bytesPerSecond < 0L) "—" else humanBytes(bytesPerSecond) + "/s"

/** 格式化带正负号的字节变化量。 */
internal fun signedBytes(delta: Long): String =
    when {
        delta > 0L -> "+" + humanBytes(delta)
        delta < 0L -> "-" + humanBytes(kotlin.math.abs(delta))
        else -> humanBytes(0L)
    }

/** 格式化魔力/积分，较大数值使用千分位便于阅读。 */
internal fun formatBonus(value: Double): String {
    if (!value.isFinite()) return "—"
    return if (kotlin.math.abs(value) >= 1000.0)
        String.format(Locale.ROOT, "%,.0f", value)
    else String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')
}

/** 格式化带正负号的魔力变化量。 */
internal fun signedBonus(delta: Double): String =
    when {
        !delta.isFinite() -> "—"
        delta > 0.0 -> "+" + formatBonus(delta)
        delta < 0.0 -> "-" + formatBonus(kotlin.math.abs(delta))
        else -> formatBonus(0.0)
    }

/** 格式化分享率，异常数值统一显示占位符。 */
internal fun formatRatio(value: Double): String =
    if (!value.isFinite() || value < 0.0) "—" else String.format(Locale.ROOT, "%.2f", value)

/** 格式化毫秒耗时：1 秒内显示 ms，否则保留一位小数的 s。 */
internal fun formatDurationMs(ms: Long): String =
    when {
        ms < 0L -> "—"
        ms < 1000L -> "$ms ms"
        else -> String.format(Locale.ROOT, "%.1f s", ms / 1000.0)
    }

/** 格式化秒数时长，用于恢复延迟与倒计时展示。 */
internal fun humanSeconds(seconds: Long): String =
    when {
        seconds < 0L -> "未知"
        seconds < 60L -> "$seconds 秒"
        seconds < 3600L -> "${seconds / 60} 分 ${seconds % 60} 秒"
        else -> "${seconds / 3600} 小时 ${seconds % 3600 / 60} 分"
    }

/** 短日期标签：ISO 日期截取 MM-dd，其他格式原样保留。 */
internal fun shortDay(day: String): String {
    val text = day.trim()
    return if (text.length >= 10 && text[4] == '-' && text[7] == '-') text.substring(5, 10)
    else text
}

/** 统一状态文案：补齐常见成功/运行语义，其余交由 friendlyState 处理。 */
internal fun hubStateLabel(state: String): String =
    when (state.trim().lowercase(Locale.ROOT)) {
        "success",
        "succeeded",
        "completed",
        "applied",
        "done",
        "ok" -> "正常"
        "running",
        "processing",
        "scanning",
        "busy" -> "运行中"
        "failed",
        "error",
        "fail" -> "失败"
        "pending",
        "queued",
        "waiting" -> "等待中"
        "skipped" -> "已跳过"
        else -> friendlyState(state)
    }

/** 统一状态色调分类：ok / running / warning / danger / muted。 */
internal fun hubStateKind(state: String): String =
    when (state.trim().lowercase(Locale.ROOT)) {
        "success",
        "succeeded",
        "completed",
        "applied",
        "done",
        "ok",
        "available",
        "normal",
        "healthy",
        "active" -> "ok"
        "running",
        "processing",
        "scanning",
        "busy" -> "running"
        "failed",
        "error",
        "fail",
        "auth_required",
        "unauthorized" -> "danger"
        "pending",
        "queued",
        "waiting",
        "warning",
        "partial",
        "stale",
        "timeout" -> "warning"
        else -> "muted"
    }

/** 统一顶部 KPI 卡片数据。 */
internal data class HubMetric(
    val label: String,
    val value: String,
    val note: String = "",
    val color: Color,
)

/** 双列 KPI 网格：统一卡片强调色、等宽数字与省略规则。 */
@Composable
internal fun HubMetricGrid(metrics: List<HubMetric>, modifier: Modifier = Modifier) {
    val tokens = LocalHomeTokens.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        metrics.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { metric ->
                    HomeCard(modifier = Modifier.weight(1f), accentBarColor = metric.color) {
                        Text(
                            metric.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            metric.value,
                            style =
                                MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = HomeMonoFont,
                                    fontWeight = FontWeight.Bold,
                                ),
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (metric.note.isNotBlank())
                            Text(
                                metric.note,
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.textTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                    }
                }
                if (row.size < 2) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** 下载器实例模型。 */
internal data class DownloaderInstance(
    val id: Long,
    val name: String,
    val active: Boolean,
    val version: String = "",
)

/** 解析下载器实例列表，兼容 items/downloaders 包装并过滤无效数字 ID。 */
internal fun parseDownloaders(data: JSONObject): List<DownloaderInstance> {
    val rawRows = jsonRows(data, "items", "downloaders", "servers", "instances")
    val rows = rawRows.ifEmpty { if (data.has("id")) listOf(data) else emptyList() }
    return rows.mapNotNull { row ->
        val id = row.anyLong("id", "server_id") ?: return@mapNotNull null
        if (id <= 0L) return@mapNotNull null
        DownloaderInstance(
            id = id,
            name = row.anyString("name", "title", "label").ifBlank { "下载器 #$id" },
            active = row.anyBool(default = true, "is_active", "active", "enabled"),
            version = row.anyString("version", "client_version", "app_version"),
        )
    }
}

/** 下载器汇总传输信息模型。 */
internal data class TransferInfo(
    val uploadSpeed: Long,
    val downloadSpeed: Long,
    val activeTorrents: Int?,
    val uploadedBytes: Long,
    val downloadedBytes: Long,
    val connectionStatus: String,
)

/** 解析传输汇总接口，兼容不同后端字段命名。 */
internal fun parseTransfer(data: JSONObject): TransferInfo {
    val obj = data.optJSONObject("transfer") ?: data.optJSONObject("summary") ?: data
    val upload =
        obj.anyLong("upload_speed", "upspeed", "up_info_speed", "upload_rate", "up_bps")
            ?.coerceAtLeast(0L) ?: 0L
    val download =
        obj.anyLong("download_speed", "dlspeed", "dl_info_speed", "download_rate", "down_bps")
            ?.coerceAtLeast(0L) ?: 0L
    val active =
        obj.anyLong(
                "active_torrents",
                "active_count",
                "torrents_active",
                "active_count_torrents",
                "active",
            )
            ?.coerceAtLeast(0L)
            ?.toInt()
    return TransferInfo(
        uploadSpeed = upload,
        downloadSpeed = download,
        activeTorrents = active,
        uploadedBytes = obj.anyLong("uploaded_bytes", "uploaded", "up_info_data")?.coerceAtLeast(0L) ?: 0L,
        downloadedBytes = obj.anyLong("downloaded_bytes", "downloaded", "dl_info_data")?.coerceAtLeast(0L) ?: 0L,
        connectionStatus = obj.anyString("connection_status", "status", "state"),
    )
}

/** 种子任务模型：包含进度、速率、大小、分享率与保护标记。 */
internal data class TorrentItem(
    val hash: String,
    val name: String,
    val state: String,
    val progress: Float,
    val downloadSpeed: Long,
    val uploadSpeed: Long,
    val size: Long,
    val ratio: Float,
    val purpose: String,
    val protected: Boolean,
    val protectionReasons: List<String>,
) {
    /** 根据 qBittorrent 状态判断是否已暂停。 */
    val paused: Boolean
        get() = isTorrentStatePaused(state)

    /** 中文状态文案。 */
    val statusLabel: String
        get() = friendlyState(state)
}

/** 判断种子是否处于暂停/停止状态。 */
internal fun isTorrentStatePaused(state: String): Boolean {
    val value = state.trim().lowercase(Locale.ROOT)
    return value.startsWith("paused") ||
        value.startsWith("stopped") ||
        value.contains("pause") ||
        value == "held"
}

/** 归一化下载进度，兼容 0..1 与 0..100 两种后端表示。 */
internal fun normalizeProgress(raw: Double): Float {
    if (!raw.isFinite() || raw <= 0.0) return 0f
    val normalized = if (raw > 1.0) raw / 100.0 else raw
    return normalized.toFloat().coerceIn(0f, 1f)
}

/** 解析种子任务列表，兼容数组包装、不同字段名及保护原因列表。 */
internal fun parseTorrents(data: JSONObject): List<TorrentItem> {
    val rows = jsonRows(data, "items", "torrents", "list", "results")
    return rows.mapNotNull { row ->
        val hash = row.anyString("hash", "info_hash", "infohash").trim()
        if (hash.isEmpty()) return@mapNotNull null
        val state = row.anyString("state", "status")
        val progress =
            normalizeProgress(
                row.anyDouble("progress", "percent", "progress_percent") ?: 0.0
            )
        val downloadSpeed =
            row.anyLong("dlspeed", "download_speed", "dl_speed", "dlspeed_bytes")
                ?.coerceAtLeast(0L) ?: 0L
        val uploadSpeed =
            row.anyLong("upspeed", "upload_speed", "up_speed", "upspeed_bytes")
                ?.coerceAtLeast(0L) ?: 0L
        val size =
            row.anyLong("size", "total_size", "totalSize", "size_bytes")
                ?.coerceAtLeast(0L) ?: 0L
        val ratio =
            (row.anyDouble("ratio", "share_ratio", "upload_ratio") ?: 0.0)
                .let { if (it.isFinite() && it >= 0.0) it else 0.0 }
        val purpose = row.anyString("purpose", "category", "type").trim()
        val reasonsArray = row.optJSONArray("protection_reasons") ?: row.optJSONArray("reasons")
        val reasons =
            if (reasonsArray != null)
                (0 until reasonsArray.length()).mapNotNull { index ->
                    when (val item = reasonsArray.opt(index)) {
                        is String -> item.trim().takeIf { it.isNotBlank() }
                        is JSONObject -> item.anyString("reason", "message", "label", "code").takeIf { it.isNotBlank() }
                        else -> null
                    }
                }
            else emptyList()
        val protected =
            row.anyBool(false, "protected", "is_protected", "read_only") ||
                reasons.isNotEmpty() ||
                (purpose.isNotBlank() && !purpose.equals("media", ignoreCase = true))
        TorrentItem(
            hash = hash,
            name = row.anyString("name", "title").ifBlank { hash.take(8) },
            state = state,
            progress = progress,
            downloadSpeed = downloadSpeed,
            uploadSpeed = uploadSpeed,
            size = size,
            ratio = ratio.toFloat(),
            purpose = purpose,
            protected = protected,
            protectionReasons = reasons,
        )
    }
}

/** 刷流策略模型。 */
internal data class BrushPolicy(
    val id: Long,
    val name: String,
    val revision: Long,
    val status: String,
    val reason: String,
    val scanEnabled: Boolean,
    val addEnabled: Boolean,
    val cleanupEnabled: Boolean,
    val committedBytes: Long,
    val activeTasks: Int,
    val seedingTasks: Int,
    val downloadingTasks: Int,
    val uploadBps: Long,
    val uploadedBytes: Long,
    val downloadedBytes: Long,
    val budgetBytes: Long,
    val reserveBytes: Long,
)

/** 刷流概览模型：包含策略列表与汇总指标。 */
internal data class BrushOverview(
    val policies: List<BrushPolicy>,
    val reasons: Map<String, String>,
    val totalUploadBps: Long,
    val totalUploadedBytes: Long,
    val totalDownloadedBytes: Long,
    val totalCommittedBytes: Long,
    val totalBudgetBytes: Long,
    val totalReserveBytes: Long,
)

/** 解析刷流概览：兼容策略字段缺失、reasons 映射与顶层汇总兜底。 */
internal fun parseBrushOverview(data: JSONObject): BrushOverview {
    val reasons =
        data.optJSONObject("reasons")
            ?.let { obj ->
                obj.keys().asSequence().associateWith { key ->
                    when (val value = obj.opt(key)) {
                        is String -> value
                        is JSONObject -> value.anyString("message", "label", "text", "summary").ifBlank { key }
                        else -> key
                    }
                }
            }
            .orEmpty()
    val rows = jsonRows(data, "policies", "items")
    val policies =
        rows.mapNotNull { row ->
            val id = row.anyLong("id", "policy_id") ?: return@mapNotNull null
            val summary = row.optJSONObject("summary")
            val traffic =
                row.optJSONObject("downloader_traffic")
                    ?: row.optJSONObject("traffic")
                    ?: row.optJSONObject("observation")
            val config = row.optJSONObject("config") ?: row.optJSONObject("configuration")
            val budget = row.optJSONObject("budget")
            val committed =
                row.anyLong("policy_committed_bytes", "committed_bytes")?.coerceAtLeast(0L)
                    ?: budget?.anyLong("committed_bytes", "used_bytes", "used")?.coerceAtLeast(0L)
                    ?: 0L
            val budgetBytes =
                config?.anyLong("policy_budget_bytes", "budget_bytes", "limit_bytes")?.coerceAtLeast(0L)
                    ?: budget?.anyLong("policy_budget_bytes", "limit_bytes", "total_bytes", "budget_bytes")?.coerceAtLeast(0L)
                    ?: row.anyLong("policy_budget_bytes", "budget_bytes")?.coerceAtLeast(0L)
                    ?: 0L
            val reserve =
                config?.anyLong("reserve_bytes", "reserve")?.coerceAtLeast(0L)
                    ?: budget?.anyLong("reserve_bytes", "reserve")?.coerceAtLeast(0L)
                    ?: 0L
            val uploadBps =
                summary?.anyLong("upload_bps", "upload_speed", "upspeed")?.coerceAtLeast(0L)
                    ?: row.anyLong("upload_bps")?.coerceAtLeast(0L)
                    ?: 0L
            val uploaded =
                summary?.anyLong("uploaded", "uploaded_bytes")?.coerceAtLeast(0L)
                    ?: traffic?.anyLong("uploaded_bytes", "uploaded", "upload")?.coerceAtLeast(0L)
                    ?: 0L
            val downloaded =
                traffic?.anyLong("downloaded_bytes", "downloaded", "download")?.coerceAtLeast(0L)
                    ?: summary?.anyLong("downloaded", "downloaded_bytes")?.coerceAtLeast(0L)
                    ?: 0L
            val activeTasks =
                row.anyLong("active_tasks", "active")?.toInt()
                    ?: summary?.anyLong("tasks", "active_tasks")?.toInt()
                    ?: 0
            val seedingTasks = row.anyLong("seeding_tasks", "seeding")?.toInt() ?: 0
            val downloadingTasks =
                row.anyLong("downloading_tasks", "downloading")?.toInt()
                    ?: summary?.anyLong("downloading", "downloading_tasks")?.toInt()
                    ?: 0
            val rawReason = row.anyString("reason")
            val reasonText = reasons[rawReason] ?: rawReason
            BrushPolicy(
                id = id,
                name = row.anyString("name", "title").ifBlank { "策略 #$id" },
                revision = row.anyLong("revision", "rev")?.coerceAtLeast(0L) ?: 0L,
                status = row.anyString("status", "state"),
                reason = reasonText,
                scanEnabled = row.anyBool(false, "scan_enabled", "scan"),
                addEnabled = row.anyBool(false, "add_enabled", "add"),
                cleanupEnabled = row.anyBool(false, "cleanup_enabled", "cleanup"),
                committedBytes = committed,
                activeTasks = activeTasks.coerceAtLeast(0),
                seedingTasks = seedingTasks.coerceAtLeast(0),
                downloadingTasks = downloadingTasks.coerceAtLeast(0),
                uploadBps = uploadBps,
                uploadedBytes = uploaded,
                downloadedBytes = downloaded,
                budgetBytes = budgetBytes,
                reserveBytes = reserve,
            )
        }
    val topSummary = data.optJSONObject("summary")
    val topTraffic = data.optJSONObject("downloader_traffic")
    val topBudget = data.optJSONObject("budget")
    val totalUploadBps =
        if (policies.isNotEmpty()) policies.sumOf { it.uploadBps }
        else topSummary?.anyLong("upload_bps", "upload_speed")?.coerceAtLeast(0L) ?: 0L
    val totalUploaded =
        if (policies.isNotEmpty()) policies.sumOf { it.uploadedBytes }
        else
            topSummary?.anyLong("uploaded", "uploaded_bytes")?.coerceAtLeast(0L)
                ?: topTraffic?.anyLong("uploaded_bytes", "uploaded")?.coerceAtLeast(0L)
                ?: 0L
    val totalDownloaded =
        if (policies.isNotEmpty()) policies.sumOf { it.downloadedBytes }
        else
            topTraffic?.anyLong("downloaded_bytes", "downloaded")?.coerceAtLeast(0L)
                ?: topSummary?.anyLong("downloaded", "downloaded_bytes")?.coerceAtLeast(0L)
                ?: 0L
    val committedSum = policies.sumOf { it.committedBytes }
    val budgetSum =
        policies.sumOf { it.budgetBytes }.takeIf { it > 0L }
            ?: topBudget?.anyLong("policy_budget_bytes", "budget_bytes", "total_bytes", "limit_bytes")?.coerceAtLeast(0L)
            ?: data.anyLong("policy_budget_bytes", "budget_bytes")?.coerceAtLeast(0L)
            ?: 0L
    val reserveSum =
        policies.sumOf { it.reserveBytes }.takeIf { it > 0L }
            ?: topBudget?.anyLong("reserve_bytes", "reserve")?.coerceAtLeast(0L)
            ?: 0L
    return BrushOverview(
        policies = policies,
        reasons = reasons,
        totalUploadBps = totalUploadBps,
        totalUploadedBytes = totalUploaded,
        totalDownloadedBytes = totalDownloaded,
        totalCommittedBytes = committedSum.coerceAtLeast(0L),
        totalBudgetBytes = budgetSum.coerceAtLeast(0L),
        totalReserveBytes = reserveSum.coerceAtLeast(0L),
    )
}

/** 刷流托管任务模型。 */
internal data class BrushTask(
    val id: Long,
    val policyId: Long,
    val revision: Long,
    val state: String,
    val hold: Boolean,
    val title: String,
    val size: Long,
    val hrStatus: String,
    val protectionReasons: List<String>,
    val uploadBps: Long,
    val uploadedBytes: Long,
    val downloadedBytes: Long,
    val ratio: Float,
    val progress: Float,
) {
    /** 是否处于暂停状态。 */
    val paused: Boolean
        get() = isBrushTaskPaused(state)
}

/** 判断刷流任务是否已暂停/停止。 */
internal fun isBrushTaskPaused(state: String): Boolean {
    val value = state.trim().lowercase(Locale.ROOT)
    return value.startsWith("paused") ||
        value.startsWith("stopped") ||
        value == "paused" ||
        value == "stopped" ||
        value == "held"
}

/** 解析刷流托管任务，兼容观测对象缺失与保护原因字段。 */
internal fun parseBrushTasks(data: JSONObject): List<BrushTask> {
    val rows = jsonRows(data, "items", "tasks", "results")
    return rows.mapNotNull { row ->
        val id = row.anyLong("id", "task_id") ?: return@mapNotNull null
        val observation =
            row.optJSONObject("observation")
                ?: row.optJSONObject("stats")
                ?: row.optJSONObject("progress_stats")
        val reasonsArray = row.optJSONArray("protection_reasons") ?: row.optJSONArray("reasons")
        val reasons =
            if (reasonsArray != null)
                (0 until reasonsArray.length()).mapNotNull { index ->
                    when (val item = reasonsArray.opt(index)) {
                        is String -> item.trim().takeIf { it.isNotBlank() }
                        is JSONObject -> item.anyString("reason", "message", "label", "code").takeIf { it.isNotBlank() }
                        else -> null
                    }
                }
            else emptyList()
        val ratio =
            observation?.anyDouble("ratio", "share_ratio")
                ?: row.anyDouble("ratio", "share_ratio")
                ?: 0.0
        val progress =
            normalizeProgress(
                observation?.anyDouble("progress", "percent")
                    ?: row.anyDouble("progress", "percent")
                    ?: 0.0
            )
        BrushTask(
            id = id,
            policyId = row.anyLong("policy_id", "policy")?.coerceAtLeast(0L) ?: 0L,
            revision = row.anyLong("revision", "rev")?.coerceAtLeast(0L) ?: 0L,
            state = row.anyString("state", "status"),
            hold = row.anyBool(false, "hold", "is_hold", "held"),
            title = row.anyString("title", "name").ifBlank { "任务 #$id" },
            size = row.anyLong("size", "size_bytes", "total_size")?.coerceAtLeast(0L) ?: 0L,
            hrStatus = row.anyString("hr_status", "hr", "hit_and_run"),
            protectionReasons = reasons,
            uploadBps =
                observation?.anyLong("upload_bps", "upload_speed", "upspeed")?.coerceAtLeast(0L)
                    ?: 0L,
            uploadedBytes =
                observation?.anyLong("uploaded", "uploaded_bytes")?.coerceAtLeast(0L) ?: 0L,
            downloadedBytes =
                observation?.anyLong("downloaded", "downloaded_bytes")?.coerceAtLeast(0L) ?: 0L,
            ratio = if (ratio.isFinite() && ratio >= 0.0) ratio.toFloat() else 0f,
            progress = progress,
        )
    }
}

/** 刷流候选种子模型。 */
internal data class BrushCandidate(
    val id: String,
    val title: String,
    val site: String,
    val size: Long,
    val seeders: Int?,
    val leechers: Int?,
    val status: String,
    val reason: String,
    val policyId: Long?,
    val createdAt: Long,
)

/** 解析候选种子列表，兼容 candidate/resource 嵌套及不同计数字段。 */
internal fun parseBrushCandidates(data: JSONObject): List<BrushCandidate> {
    val rows = jsonRows(data, "items", "candidates", "results", "list")
    return rows.mapIndexed { index, outer ->
        val row = outer.optJSONObject("candidate") ?: outer.optJSONObject("resource")
            ?: outer.optJSONObject("observation") ?: outer
        BrushCandidate(
            id =
                outer.anyString("id", "candidate_id", "hash").ifBlank {
                    row.anyString("id", "hash").ifBlank { index.toString() }
                },
            title =
                row.anyString("title", "name", "torrent_title").ifBlank { "候选 ${index + 1}" },
            site = row.anyString("site", "site_name", "tracker"),
            size = row.anyLong("size", "size_bytes", "total_size")?.coerceAtLeast(0L) ?: 0L,
            seeders = row.anyLong("seeders", "seeding", "seed_count")?.toInt(),
            leechers = row.anyLong("leechers", "downloading", "leech_count")?.toInt(),
            status = row.anyString("status", "state").ifBlank {
                if (!outer.has("eligible")) "" else if (outer.optBoolean("eligible")) "eligible" else "rejected"
            },
            reason = row.anyString("reason", "message", "reject_reason").ifBlank {
                parseJsonStringList(outer.opt("reasons")).joinToString("、")
            },
            policyId = outer.anyLong("policy_id") ?: data.anyLong("policy_id") ?: row.anyLong("policy_id", "policy"),
            createdAt = outer.anyTime("observed_at").takeIf { it > 0 } ?: row.anyTime("created_at", "created", "at", "time"),
        )
    }
}

/** 刷流扫描执行记录模型。 */
internal data class BrushRun(
    val id: String,
    val policyId: Long?,
    val policyName: String,
    val status: String,
    val startedAt: Long,
    val durationMs: Long,
    val scanned: Int?,
    val candidates: Int?,
    val reason: String,
    val message: String,
)

/** 解析刷流扫描记录，兼容分页包装与多种字段命名。 */
internal fun parseBrushRuns(data: JSONObject): List<BrushRun> {
    val rows = jsonRows(data, "items", "runs", "records", "results")
    return rows.mapIndexed { index, row ->
        val startedAt =
            row.anyTime("started_at", "started", "at", "time", "created_at", "finished_at")
        val startedMs = parseFlexibleTimeMs(row.opt("started_at") ?: row.opt("started"))
        val finishedMs =
            parseFlexibleTimeMs(row.opt("finished_at") ?: row.opt("finished"))
        val duration =
            row.anyLong("duration_ms", "duration")?.coerceAtLeast(0L)
                ?: if (startedMs > 0L && finishedMs > startedMs) finishedMs - startedMs else 0L
        BrushRun(
            id =
                row.anyString("id", "run_id").ifBlank {
                    (if (startedAt > 0L) startedAt.toString() else index.toString())
                },
            policyId = row.anyLong("policy_id", "policy"),
            policyName = row.anyString("policy_name", "name", "policy_title"),
            status = row.anyString("status", "state"),
            startedAt = startedAt,
            durationMs = duration,
            scanned =
                row.anyLong("scanned", "scanned_count", "total", "count")?.toInt(),
            candidates =
                row.anyLong("candidates", "candidate_count", "added", "added_count", "matched_count")
                    ?.toInt(),
            reason = row.anyString("reason", "error", "error_message"),
            message = row.anyString("message", "detail", "summary"),
        )
    }
}

/** 限速保护媒体源模型。 */
internal data class ProtectionSource(val name: String, val detail: String)

/** 限速保护事件模型。 */
internal data class ProtectionEvent(val at: Long, val label: String, val detail: String)

/** 限速保护状态模型。 */
internal data class PlaybackProtection(
    val enabled: Boolean,
    val uploadLimitBytes: Long?,
    val uploadLimitText: String,
    val restoreDelaySeconds: Long,
    val protectUnknown: Boolean,
    val status: String,
    val triggerCount: Int,
    val remainingSeconds: Long,
    val stale: Boolean,
    val restorePending: Boolean,
    val observations: String,
    val sources: List<ProtectionSource>,
    val events: List<ProtectionEvent>,
)

/** 将任意值的观测字段压缩成可读摘要。 */
private fun summarizeObservations(value: Any?): String =
    when (value) {
        null,
        JSONObject.NULL -> ""
        is JSONArray -> "${value.length()} 项观测"
        is JSONObject -> {
            val nested = value.optJSONArray("items")
            if (nested != null) "${nested.length()} 项观测" else "${value.length()} 项观测"
        }
        is Number -> value.toString()
        is String -> value
        else -> ""
    }

/** 解析上传限速阈值：数值按字节/秒格式化，字符串原样保留。 */
private fun parseUploadLimit(data: JSONObject): Pair<Long?, String> {
    val raw = if (!data.isNull("upload_limit")) data.opt("upload_limit") else data.opt("upload_limit_bytes")
    return when (raw) {
        null,
        JSONObject.NULL -> null to ""
        is Number -> {
            val value = raw.toLong()
            if (value <= 0L) null to "未设置" else value to humanRate(value)
        }
        is String -> {
            val text = raw.trim()
            if (text.isEmpty()) null to ""
            else
                text.toLongOrNull()?.let { value ->
                    if (value <= 0L) null to "未设置" else value to humanRate(value)
                } ?: (null to text)
        }
        else -> null to ""
    }
}

/** 解析媒体源列表，兼容数组/对象包装与纯字符串条目。 */
private fun parseProtectionSources(data: JSONObject): List<ProtectionSource> {
    val raw = data.opt("sources")
    val list = ArrayList<ProtectionSource>()
    fun addArray(array: JSONArray) {
        for (i in 0 until array.length()) {
            when (val item = array.opt(i)) {
                is String -> item.trim().takeIf { it.isNotBlank() }?.let { list.add(ProtectionSource(it, "")) }
                is JSONObject -> {
                    val name =
                        item.anyString("name", "title", "path", "source", "id").ifBlank { "媒体源" }
                    val detail =
                        item.anyString("type", "kind", "status", "url", "detail", "description")
                    list.add(ProtectionSource(name, detail))
                }
            }
        }
    }
    when (raw) {
        is JSONArray -> addArray(raw)
        is JSONObject -> {
            val nested = raw.optJSONArray("items")
            if (nested != null)
                addArray(nested)
            else
                raw.keys().forEach { key ->
                    val value = raw.opt(key)
                    val detail =
                        when (value) {
                            is String -> value
                            is JSONObject -> value.anyString("type", "kind", "status", "url", "detail")
                            else -> ""
                        }
                    list.add(ProtectionSource(key, detail))
                }
        }
    }
    return list
}

/** 解析最近保护事件列表，兼容字符串与对象条目。 */
private fun parseProtectionEvents(data: JSONObject): List<ProtectionEvent> {
    val array =
        data.optJSONArray("events")
            ?: data.optJSONArray("history")
            ?: data.optJSONArray("items")
            ?: return emptyList()
    val list = ArrayList<ProtectionEvent>()
    for (i in 0 until array.length()) {
        when (val item = array.opt(i)) {
            is String -> item.trim().takeIf { it.isNotBlank() }?.let { list.add(ProtectionEvent(0L, it, "")) }
            is JSONObject -> {
                val label =
                    item.anyString("event", "type", "status", "label", "name").ifBlank { "事件" }
                val detail = item.anyString("message", "detail", "reason", "source", "note")
                val at = item.anyTime("at", "time", "timestamp", "created_at", "occurred_at")
                list.add(ProtectionEvent(at, label, detail))
            }
        }
    }
    return list
}

/** 解析限速保护只读状态，缺失状态对象时使用安全默认值。 */
internal fun parsePlaybackProtection(data: JSONObject): PlaybackProtection {
    val state = data.optJSONObject("state") ?: data.optJSONObject("status") ?: JSONObject()
    val limit = parseUploadLimit(data)
    val status = state.anyString("status", "state", "mode").ifBlank { data.anyString("status") }
    val stateObservations =
        state.opt("observations") ?: data.opt("observations")
    return PlaybackProtection(
        enabled = data.anyBool(false, "enabled", "is_enabled", "active"),
        uploadLimitBytes = limit.first,
        uploadLimitText = limit.second,
        restoreDelaySeconds =
            data.anyLong("restore_delay", "restore_delay_seconds", "recovery_delay")
                ?.coerceAtLeast(0L) ?: 0L,
        protectUnknown = data.anyBool(false, "protect_unknown", "unknown_source_protection"),
        status = status,
        triggerCount =
            state.anyLong("trigger_count", "triggers", "count")?.coerceAtLeast(0L)?.toInt() ?: 0,
        remainingSeconds =
            state.anyLong("remaining_seconds", "remaining", "restore_remaining_seconds")
                ?.coerceAtLeast(0L) ?: 0L,
        stale = state.anyBool(false, "stale", "is_stale"),
        restorePending = state.anyBool(false, "restore_pending", "pending_restore"),
        observations = summarizeObservations(stateObservations),
        sources = parseProtectionSources(data),
        events = parseProtectionEvents(data),
    )
}

/** 限速保护状态中文摘要与色调分类。 */
internal fun protectionStatus(data: PlaybackProtection): Pair<String, String> {
    if (!data.enabled) return "未启用" to "muted"
    val status = data.status.trim().lowercase(Locale.ROOT)
    val suffix = if (data.stale) " · 数据可能过期" else ""
    val (label, kind) =
        when (status) {
            "playing",
            "playback",
            "throttled",
            "limiting",
            "limited",
            "enforcing" -> "播放限速生效中" to "warning"
            "restoring",
            "restore",
            "restore_pending",
            "cooldown",
            "recovering" ->
                if (data.remainingSeconds > 0L)
                    "恢复倒计时 ${data.remainingSeconds} 秒" to "warning"
                else "正在恢复限速" to "warning"
            "error",
            "failed" -> "监控异常" to "danger"
            "stale" -> "状态过期" to "warning"
            else -> {
                if (data.restorePending)
                    "恢复待确认" to "warning"
                else if (data.remainingSeconds > 0L)
                    "恢复倒计时 ${data.remainingSeconds} 秒" to "warning"
                else "监控待命" to "ok"
            }
        }
    return (label + suffix) to kind
}

private val DownloadsTabs = listOf("下载器任务", "刷流管理", "限速保护", "历史与下载记录")
private val BrushTabs = listOf("概览与策略", "托管任务", "候选与扫描")

/** 下载与刷流中心：按 RBAC 过滤四个视图，兼容 Page.Torrents 与 Page.Downloads 默认页签。 */
@Composable
fun DownloadsHub(
    ws: Workspace,
    route: Screen,
    feed: Feed,
    enabled: Boolean,
    initialTab: String,
) {
    val tokens = LocalHomeTokens.current
    val repo = ws.repo
    val canDownloadRead = repo.can("DOWNLOAD_READ")
    val canBrushRead = repo.can("BRUSH_READ")
    val canDownloadControl = repo.can("DOWNLOAD_CONTROL")
    val canBrushControl = repo.can("BRUSH_CONTROL")
    val canHistory = repo.can("MEDIA_DISCOVERY_READ")
    val visibleTabs =
        buildList {
            if (canDownloadRead) add("下载器任务")
            if (canBrushRead) add("刷流管理")
            if (canDownloadRead) add("限速保护")
            if (canHistory) add("历史与下载记录")
        }
    val firstTab =
        if (initialTab in visibleTabs) initialTab else visibleTabs.firstOrNull().orEmpty()
    var tab by remember { mutableStateOf(firstTab) }
    // 初始页签不可见时回退到第一个有权限的页签，权限变化后也保持选中项有效。
    LaunchedEffect(initialTab, visibleTabs) {
        if (tab !in visibleTabs) {
            tab = if (initialTab in visibleTabs) initialTab else visibleTabs.firstOrNull().orEmpty()
        }
    }
    val activeTab = if (tab in visibleTabs) tab else visibleTabs.firstOrNull().orEmpty()
    var tick by remember { mutableIntStateOf(0) }
    var selectedDownloaderId by remember { mutableLongStateOf(-1L) }
    val feedVersion =
        Triple(feed.busy, feed.error, feed.rows.size + feed.entries.size)
    val version = feedVersion to tick

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HomePageHeader(
            eyebrow = "DOWNLOADS / BRUSH & QB",
            title = "下载与刷流",
            modifier = Modifier.fillMaxWidth(),
            rightContent = {
                IconButton({ tick++ }) {
                    Icon(Icons.Rounded.Refresh, "刷新下载与刷流", tint = tokens.accent)
                }
            },
        )
        if (visibleTabs.isEmpty()) {
            HomeCard(accentBarColor = tokens.warning) {
                Text(
                    "当前账号暂无下载或刷流查看权限",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.textPrimary,
                )
                Detail("需要 DOWNLOAD_READ、BRUSH_READ 或 MEDIA_DISCOVERY_READ 权限后即可查看对应视图。")
            }
        } else {
            HomeSectionTabs(
                items = visibleTabs,
                selected = activeTab,
                label = { it },
                onSelect = { tab = it },
                modifier = Modifier.fillMaxWidth(),
            )
            val needDownloaders =
                canDownloadRead && (activeTab == "下载器任务" || activeTab == "限速保护")
            val instancesLoad: HubRemote<List<DownloaderInstance>> =
                if (needDownloaders)
                    rememberHubRemote("downloaders", version) {
                        parseDownloaders(repo.read("qbittorrent"))
                    }
                else HubRemote.Ok(emptyList())
            val instances = (instancesLoad as? HubRemote.Ok)?.value.orEmpty()
            val selectedDownloader =
                instances.firstOrNull { it.id == selectedDownloaderId }
                    ?: instances.firstOrNull { it.active }
                    ?: instances.firstOrNull()
            when (activeTab) {
                "下载器任务" ->
                    DownloaderTasksTab(
                        ws = ws,
                        instances = instances,
                        instancesLoad = instancesLoad,
                        selected = selectedDownloader,
                        canControl = canDownloadControl,
                        enabled = enabled,
                        version = version,
                        onSelect = { selectedDownloaderId = it },
                        onRefresh = { tick++ },
                    )
                "刷流管理" ->
                    BrushTab(
                        ws = ws,
                        canControl = canBrushControl,
                        enabled = enabled,
                        version = version,
                        onRefresh = { tick++ },
                    )
                "限速保护" ->
                    PlaybackProtectionTab(
                        ws = ws,
                        instances = instances,
                        instancesLoad = instancesLoad,
                        selected = selectedDownloader,
                        version = version,
                        onSelect = { selectedDownloaderId = it },
                        onRefresh = { tick++ },
                    )
                "历史与下载记录" ->
                    DownloadHistoryTab(
                        ws = ws,
                        route = route,
                        feed = feed,
                        enabled = enabled,
                        onRefresh = { tick++ },
                    )
            }
        }
    }
}

/** 下载器任务视图：实例切换、传输 KPI、种子列表与受控暂停/恢复。 */
@Composable
private fun DownloaderTasksTab(
    ws: Workspace,
    instances: List<DownloaderInstance>,
    instancesLoad: HubRemote<List<DownloaderInstance>>,
    selected: DownloaderInstance?,
    canControl: Boolean,
    enabled: Boolean,
    version: Any?,
    onSelect: (Long) -> Unit,
    onRefresh: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    when (instancesLoad) {
        HubRemote.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取下载器实例")
        }
        is HubRemote.Error -> {
            val message =
                when (instancesLoad.status) {
                    403 -> "当前账号无权读取下载器实例"
                    404 -> "当前后端不支持下载器接口"
                    else -> "下载器实例读取失败 · ${instancesLoad.message}"
                }
            FailureLine(message, onRefresh)
        }
        is HubRemote.Ok -> {
            if (instances.isEmpty()) {
                HomeCard(accentBarColor = tokens.border) {
                    Text(
                        "暂无下载器实例",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.textPrimary,
                    )
                    Detail("请确认家庭服务已配置 qBittorrent 下载器并处于启用状态。")
                }
            } else if (selected != null) {
                HomeSectionTabs(
                    items = instances,
                    selected = selected,
                    label = { it.name },
                    onSelect = { onSelect(it.id) },
                    modifier = Modifier.fillMaxWidth(),
                )
                val transferLoad =
                    rememberHubRemote("transfer-${selected.id}", version) {
                        parseTransfer(ws.repo.read("qbittorrent/${selected.id}/transfer"))
                    }
                val torrentsLoad =
                    rememberHubRemote("torrents-${selected.id}", version) {
                        parseTorrents(ws.repo.read("qbittorrent/${selected.id}/torrents"))
                    }
                val transfer = (transferLoad as? HubRemote.Ok)?.value
                val torrents = (torrentsLoad as? HubRemote.Ok)?.value.orEmpty()
                val uploadSpeed = transfer?.uploadSpeed ?: torrents.sumOf { it.uploadSpeed }
                val downloadSpeed = transfer?.downloadSpeed ?: torrents.sumOf { it.downloadSpeed }
                val activeCount =
                    transfer?.activeTorrents
                        ?: torrents.count {
                            !it.paused &&
                                (it.uploadSpeed > 0L ||
                                    it.downloadSpeed > 0L ||
                                    it.progress < 1f)
                        }
                HubMetricGrid(
                    listOf(
                        HubMetric(
                            "实时上传",
                            humanRate(uploadSpeed),
                            selected.name,
                            tokens.success,
                        ),
                        HubMetric(
                            "实时下载",
                            humanRate(downloadSpeed),
                            selected.name,
                            tokens.accent,
                        ),
                        HubMetric(
                            "活跃种子",
                            activeCount.toString(),
                            "共 ${torrents.size} 个任务",
                            tokens.purple,
                        ),
                        HubMetric(
                            "受保护任务",
                            torrents.count { it.protected }.toString(),
                            if (canControl) "可控制普通任务" else "只读模式",
                            tokens.warning,
                        ),
                    )
                )
                if (transferLoad is HubRemote.Error) {
                    val hint =
                        when (transferLoad.status) {
                            403 -> "当前账号无权读取实时传输速率"
                            404 -> "实时传输接口不可用，已尝试从种子列表估算速率"
                            else -> "实时传输读取失败 · ${transferLoad.message}"
                        }
                    Detail(hint, error = transferLoad.status !in setOf(403, 404))
                }
                var pendingControl by remember { mutableStateOf<Pair<TorrentItem, Boolean>?>(null) }
                var busyHash by remember { mutableStateOf("") }
                val scope = rememberCoroutineScope()
                fun submitControl(torrent: TorrentItem, pause: Boolean) {
                    if (!enabled || !canControl || busyHash.isNotEmpty()) return
                    busyHash = torrent.hash
                    scope.launch {
                        val action = if (pause) "pause" else "resume"
                        try {
                            // 暂停/恢复只允许通过安全链路发送 hashes 数组，并刷新列表核对结果。
                            ws.repo.write(
                                "qbittorrent/${selected.id}/torrents/$action",
                                json("hashes" to listOf(torrent.hash)),
                                "POST",
                            )
                            ws.feedback.value =
                                (if (pause) "已提交暂停" else "已提交恢复") + " · ${torrent.name}"
                            onRefresh()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            ws.feedback.value = "操作未确认 · " + e.friendly()
                        } finally {
                            busyHash = ""
                        }
                    }
                }
                when (torrentsLoad) {
                    HubRemote.Loading -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Detail("正在读取种子任务")
                    }
                    is HubRemote.Error -> {
                        val message =
                            when (torrentsLoad.status) {
                                403 -> "当前账号无权读取种子任务列表"
                                404 -> "当前后端未提供种子列表接口，可能需要较新后端兼容提示"
                                else -> "种子任务读取失败 · ${torrentsLoad.message}"
                            }
                        FailureLine(message, onRefresh)
                    }
                    is HubRemote.Ok -> {
                        val items = torrentsLoad.value
                        if (items.isEmpty()) {
                            HomeCard(accentBarColor = tokens.border) {
                                Text(
                                    "暂无种子任务",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.textPrimary,
                                )
                                Detail("下载器当前没有返回任何种子任务。")
                            }
                        } else {
                            Text(
                                "共 ${items.size} 个任务 · 受保护 ${items.count { it.protected }} 个",
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.textTertiary,
                            )
                            items.forEach { torrent ->
                                key(torrent.hash) {
                                    TorrentTaskCard(
                                        torrent = torrent,
                                        canControl = canControl,
                                        enabled = enabled,
                                        busy = busyHash == torrent.hash,
                                        onControl = { pause ->
                                            pendingControl = torrent to pause
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                pendingControl?.let { (torrent, pause) ->
                    val label = if (pause) "暂停任务" else "恢复任务"
                    AlertDialog(
                        onDismissRequest = { if (busyHash.isEmpty()) pendingControl = null },
                        containerColor = tokens.bgDialog,
                        shape = RoundedCornerShape(tokens.cardRadius),
                        title = { Text(label) },
                        text = {
                            Text(
                                "${torrent.name}\n" +
                                    if (pause) "这会暂停下载器上的该种子任务。"
                                    else "这会恢复下载器上的该种子任务。"
                            )
                        },
                        confirmButton = {
                            Button(
                                {
                                    pendingControl = null
                                    submitControl(torrent, pause)
                                },
                                enabled = enabled && canControl && busyHash.isEmpty(),
                                shape = RoundedCornerShape(tokens.controlRadius),
                            ) {
                                Text("确认")
                            }
                        },
                        dismissButton = {
                            TextButton({ pendingControl = null }) { Text("取消") }
                        },
                    )
                }
            }
        }
    }
}

/** 种子任务卡片：展示进度、速率、大小、分享率与保护只读状态。 */
@Composable
private fun TorrentTaskCard(
    torrent: TorrentItem,
    canControl: Boolean,
    enabled: Boolean,
    busy: Boolean,
    onControl: (Boolean) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val tone =
        when {
            torrent.protected -> tokens.warning
            torrent.paused -> tokens.textTertiary
            torrent.statusLabel.contains("失败") -> tokens.danger
            torrent.progress >= 1f -> tokens.success
            else -> tokens.accent
        }
    val purposeLabel =
        when {
            torrent.purpose.equals("brush", ignoreCase = true) -> "刷流任务"
            torrent.protected -> "受保护任务"
            torrent.purpose.isNotBlank() && !torrent.purpose.equals("media", ignoreCase = true) ->
                torrent.purpose
            else -> ""
        }
    HomeCard(accentBarColor = tone) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                torrent.name,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = tokens.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            HomeBadge(text = torrent.statusLabel, color = tone, dot = true, mono = true)
        }
        if (torrent.protected || purposeLabel.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (torrent.protected)
                    HomeBadge(text = "受保护 · 只读", color = tokens.warning, mono = true)
                if (purposeLabel.isNotBlank())
                    HomeBadge(text = purposeLabel, color = tokens.purple, mono = true)
                torrent.protectionReasons.forEach { reason ->
                    HomeBadge(text = reason, color = tokens.textSecondary, mono = true)
                }
            }
        }
        HomeProgressBar(
            progress = torrent.progress,
            color = tone,
            modifier = Modifier.fillMaxWidth(),
            height = 6.dp,
        )
        Text(
            "进度 ${(torrent.progress * 100).toInt()}% · 大小 ${humanBytes(torrent.size)} · 分享率 ${formatRatio(torrent.ratio.toDouble())}",
            style =
                MaterialTheme.typography.labelSmall.copy(
                    fontFamily = HomeMonoFont,
                    fontWeight = FontWeight.Bold,
                ),
            color = tokens.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "↓ ${humanRate(torrent.downloadSpeed)}  ↑ ${humanRate(torrent.uploadSpeed)}",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
            color = tokens.textPrimary,
        )
        if (torrent.protected) {
            Detail("受保护的刷流/下载任务仅支持只读查看。")
        } else if (!canControl) {
            Detail("只读 · 需要 DOWNLOAD_CONTROL 权限才能暂停或恢复。")
        } else {
            val pause = !torrent.paused
            val label = if (pause) "暂停" else "恢复"
            OutlinedButton(
                onClick = { onControl(pause) },
                enabled = enabled && !busy,
                shape = RoundedCornerShape(tokens.controlRadius),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    if (busy) "处理中" else label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (enabled && !busy) tokens.accent else tokens.textTertiary,
                )
            }
        }
    }
}

/** 刷流管理视图：内部三页签分别承载概览策略、托管任务与候选扫描。 */
@Composable
private fun BrushTab(
    ws: Workspace,
    canControl: Boolean,
    enabled: Boolean,
    version: Any?,
    onRefresh: () -> Unit,
) {
    var subTab by remember { mutableStateOf("概览与策略") }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HomeSectionTabs(
            items = BrushTabs,
            selected = subTab,
            label = { it },
            onSelect = { subTab = it },
            modifier = Modifier.fillMaxWidth(),
        )
        when (subTab) {
            "概览与策略" ->
                BrushOverviewSection(ws, canControl, enabled, version, onRefresh)
            "托管任务" ->
                BrushTasksSection(ws, canControl, enabled, version, onRefresh)
            else -> BrushCandidatesSection(ws, version, onRefresh)
        }
    }
}

/** 刷流概览与策略：汇总速率、周期净增、预算进度与策略操作。 */
@Composable
private fun BrushOverviewSection(
    ws: Workspace,
    canControl: Boolean,
    enabled: Boolean,
    version: Any?,
    onRefresh: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val load =
        rememberHubRemote("brush-overview", version) {
            parseBrushOverview(ws.repo.read("brush/overview"))
        }
    when (load) {
        HubRemote.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取刷流概览与策略")
        }
        is HubRemote.Error -> {
            val message =
                when (load.status) {
                    403 -> "当前账号无权查看刷流概览"
                    404 -> "刷流接口需较新后端支持"
                    else -> "刷流概览读取失败 · ${load.message}"
                }
            FailureLine(message, onRefresh)
        }
        is HubRemote.Ok -> {
            val overview = load.value
            val netBytes = overview.totalUploadedBytes - overview.totalDownloadedBytes
            val budgetRatio =
                if (overview.totalBudgetBytes > 0L)
                    (overview.totalCommittedBytes.toFloat() / overview.totalBudgetBytes)
                        .coerceIn(0f, 1f)
                else 0f
            val budgetColor =
                when {
                    budgetRatio >= 0.9f -> tokens.danger
                    budgetRatio >= 0.75f -> tokens.warning
                    else -> tokens.accent
                }
            HubMetricGrid(
                listOf(
                    HubMetric(
                        "汇总上传",
                        humanRate(overview.totalUploadBps),
                        "策略 ${overview.policies.size} 个",
                        tokens.accent,
                    ),
                    HubMetric(
                        "周期上传净增",
                        signedBytes(netBytes),
                        "上传 ${humanBytes(overview.totalUploadedBytes)} · 下载 ${humanBytes(overview.totalDownloadedBytes)}",
                        if (netBytes >= 0L) tokens.success else tokens.warning,
                    ),
                    HubMetric(
                        "磁盘预算占用",
                        if (overview.totalBudgetBytes > 0L)
                            String.format(
                                Locale.ROOT,
                                "%.1f%%",
                                budgetRatio * 100f,
                            )
                        else "—",
                        "已占用 ${humanBytes(overview.totalCommittedBytes)} / 预算 ${humanBytes(overview.totalBudgetBytes)}",
                        budgetColor,
                    ),
                    HubMetric(
                        "保留空间",
                        humanBytes(overview.totalReserveBytes),
                        "预算外保留",
                        tokens.purple,
                    ),
                )
            )
            HomeCard(accentBarColor = budgetColor) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "总磁盘预算占用",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = HomeMonoFont),
                        color = tokens.textSecondary,
                    )
                    Text(
                        "${humanBytes(overview.totalCommittedBytes)} / ${humanBytes(overview.totalBudgetBytes)}",
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont,
                                fontWeight = FontWeight.Bold,
                            ),
                        color = tokens.textPrimary,
                    )
                }
                HomeProgressBar(
                    progress = budgetRatio,
                    color = budgetColor,
                    modifier = Modifier.fillMaxWidth(),
                    height = 8.dp,
                )
                Detail(
                    if (overview.totalBudgetBytes > 0L)
                        "预算占用 ${String.format(Locale.ROOT, "%.1f%%", budgetRatio * 100f)} · 保留 ${humanBytes(overview.totalReserveBytes)}"
                    else "后端暂未返回策略预算配置"
                )
            }
            if (overview.policies.isEmpty()) {
                HomeCard(accentBarColor = tokens.border) {
                    Text(
                        "暂无刷流策略",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.textPrimary,
                    )
                    Detail("请先在网页端配置刷流策略，移动端仅提供只读与受控操作。")
                }
            } else {
                var busyKey by remember { mutableStateOf("") }
                var pendingPolicy by remember { mutableStateOf<Pair<BrushPolicy, String>?>(null) }
                val scope = rememberCoroutineScope()
                fun perform(policy: BrushPolicy, action: String) {
                    if (!enabled || !canControl || busyKey.isNotEmpty()) return
                    busyKey = "${policy.id}:$action"
                    scope.launch {
                        val label =
                            when (action) {
                                "scan" -> "立即扫描"
                                "pause" -> "暂停策略"
                                else -> "恢复策略"
                            }
                        try {
                            // 策略写操作携带 expected_revision，防止覆盖其他客户端刚提交的变更。
                            ws.repo.write(
                                "brush/policies/${policy.id}/$action",
                                json("expected_revision" to policy.revision),
                                "POST",
                            )
                            ws.feedback.value = "$label 已提交 · ${policy.name}"
                            onRefresh()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            ws.feedback.value = "$label 未确认 · " + e.friendly()
                        } finally {
                            busyKey = ""
                        }
                    }
                }
                overview.policies.forEach { policy ->
                    key(policy.id) {
                        val stateKind = hubStateKind(policy.status)
                        val stateTone =
                            when (stateKind) {
                                "ok" -> tokens.success
                                "running" -> tokens.accent
                                "warning" -> tokens.warning
                                "danger" -> tokens.danger
                                else -> tokens.textTertiary
                            }
                        val statusLabel =
                            when (policy.status.trim().lowercase(Locale.ROOT)) {
                                "active",
                                "running",
                                "enabled",
                                "ok" -> "运行中"
                                "paused",
                                "stopped",
                                "disabled" -> "已暂停"
                                "idle" -> "空闲"
                                "scanning" -> "扫描中"
                                "error",
                                "failed" -> "异常"
                                else -> hubStateLabel(policy.status).ifBlank { "未知" }
                            }
                        HomeCard(accentBarColor = stateTone) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(
                                    Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        policy.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = tokens.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "策略 #${policy.id} · rev ${policy.revision}",
                                        style =
                                            MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = HomeMonoFont
                                            ),
                                        color = tokens.textTertiary,
                                        maxLines = 1,
                                    )
                                }
                                HomeBadge(
                                    text = statusLabel,
                                    color = stateTone,
                                    dot = true,
                                    mono = true,
                                )
                            }
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                HomeBadge(
                                    text = if (policy.scanEnabled) "扫描 开" else "扫描 关",
                                    color = if (policy.scanEnabled) tokens.success else tokens.textTertiary,
                                    mono = true,
                                )
                                HomeBadge(
                                    text = if (policy.addEnabled) "加种 开" else "加种 关",
                                    color = if (policy.addEnabled) tokens.success else tokens.textTertiary,
                                    mono = true,
                                )
                                HomeBadge(
                                    text = if (policy.cleanupEnabled) "回收 开" else "回收 关",
                                    color = if (policy.cleanupEnabled) tokens.success else tokens.textTertiary,
                                    mono = true,
                                )
                            }
                            Text(
                                "任务 活跃 ${policy.activeTasks} · 做种 ${policy.seedingTasks} · 下载 ${policy.downloadingTasks}",
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.textSecondary,
                            )
                            Text(
                                "实时上传 ${humanRate(policy.uploadBps)} · 周期上传 ${humanBytes(policy.uploadedBytes)} · 下载 ${humanBytes(policy.downloadedBytes)}",
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.textSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (policy.budgetBytes > 0L) {
                                val ratio =
                                    (policy.committedBytes.toFloat() / policy.budgetBytes)
                                        .coerceIn(0f, 1f)
                                val color =
                                    when {
                                        ratio >= 0.9f -> tokens.danger
                                        ratio >= 0.75f -> tokens.warning
                                        else -> tokens.accent
                                    }
                                HomeProgressBar(
                                    progress = ratio,
                                    color = color,
                                    modifier = Modifier.fillMaxWidth(),
                                    height = 5.dp,
                                )
                                Text(
                                    "已占用 ${humanBytes(policy.committedBytes)} / 预算 ${humanBytes(policy.budgetBytes)} · 预留 ${humanBytes(policy.reserveBytes)}",
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = HomeMonoFont
                                        ),
                                    color = tokens.textTertiary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (policy.reason.isNotBlank())
                                Detail("原因 · ${policy.reason}")
                            if (canControl) {
                                val paused = policy.status.trim().lowercase(Locale.ROOT) in
                                    setOf("paused", "stopped", "disabled")
                                val busyScan = busyKey == "${policy.id}:scan"
                                val busyPause = busyKey == "${policy.id}:pause"
                                val busyResume = busyKey == "${policy.id}:resume"
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = { perform(policy, "scan") },
                                        enabled = enabled && busyKey.isEmpty(),
                                        shape = RoundedCornerShape(tokens.controlRadius),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            if (busyScan) "扫描中" else "立即扫描",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (enabled && busyKey.isEmpty()) tokens.accent else tokens.textTertiary,
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { pendingPolicy = policy to "pause" },
                                        enabled = enabled && busyKey.isEmpty() && !paused,
                                        shape = RoundedCornerShape(tokens.controlRadius),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            if (busyPause) "处理中" else "暂停",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (enabled && busyKey.isEmpty() && !paused) tokens.warning else tokens.textTertiary,
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { pendingPolicy = policy to "resume" },
                                        enabled = enabled && busyKey.isEmpty() && paused,
                                        shape = RoundedCornerShape(tokens.controlRadius),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            if (busyResume) "处理中" else "恢复",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (enabled && busyKey.isEmpty() && paused) tokens.success else tokens.textTertiary,
                                        )
                                    }
                                }
                            } else {
                                Detail("只读 · 需要 BRUSH_CONTROL 权限才能扫描、暂停或恢复策略。")
                            }
                        }
                    }
                }
                pendingPolicy?.let { (policy, action) ->
                    val label = if (action == "pause") "暂停策略" else "恢复策略"
                    AlertDialog(
                        onDismissRequest = { if (busyKey.isEmpty()) pendingPolicy = null },
                        containerColor = tokens.bgDialog,
                        shape = RoundedCornerShape(tokens.cardRadius),
                        title = { Text(label) },
                        text = {
                            Text(
                                "${policy.name}\n" +
                                    if (action == "pause") "暂停后该策略不再自动扫描或加种，确定继续？"
                                    else "恢复后该策略将重新参与刷流调度，确定继续？"
                            )
                        },
                        confirmButton = {
                            Button(
                                {
                                    pendingPolicy = null
                                    perform(policy, action)
                                },
                                enabled = enabled && canControl && busyKey.isEmpty(),
                                shape = RoundedCornerShape(tokens.controlRadius),
                            ) {
                                Text("确认")
                            }
                        },
                        dismissButton = {
                            TextButton({ pendingPolicy = null }) { Text("取消") }
                        },
                    )
                }
            }
        }
    }
}

/** 刷流托管任务：任务状态、观察指标、锁定/解锁与带文件选项的安全删种。 */
@Composable
private fun BrushTasksSection(
    ws: Workspace,
    canControl: Boolean,
    enabled: Boolean,
    version: Any?,
    onRefresh: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val pager = rememberHubPager(ws.repo)
    val load =
        rememberHubRemote("brush-tasks" to pager.page, version) {
            pager.parse(ws.repo.read(pager.path("brush/tasks", true)), ::parseBrushTasks)
        }
    when (load) {
        HubRemote.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取托管任务")
        }
        is HubRemote.Error -> {
            val message =
                when (load.status) {
                    403 -> "当前账号无权查看刷流托管任务"
                    404 -> "刷流任务接口需较新后端支持"
                    else -> "托管任务读取失败 · ${load.message}"
                }
            FailureLine(message, onRefresh)
        }
        is HubRemote.Ok -> {
            val tasks = load.value
            if (tasks.isEmpty()) {
                HomeCard(accentBarColor = tokens.border) {
                    Text(
                        "暂无托管任务",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.textPrimary,
                    )
                    Detail("刷流策略扫描并加种后，托管任务会出现在这里。")
                }
            } else {
                var busyTask by remember { mutableStateOf("") }
                var deleteTarget by remember { mutableStateOf<BrushTask?>(null) }
                var deleteFiles by remember { mutableStateOf(false) }
                val scope = rememberCoroutineScope()
                fun submitTask(
                    task: BrushTask,
                    action: String,
                    body: JSONObject,
                    success: String,
                ) {
                    if (!enabled || !canControl || busyTask.isNotEmpty()) return
                    busyTask = "${task.id}:$action"
                    scope.launch {
                        try {
                            ws.repo.write("brush/tasks/${task.id}/$action", body, "POST")
                            ws.feedback.value = "$success · ${task.title}"
                            onRefresh()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            ws.feedback.value = "操作未确认 · " + e.friendly()
                        } finally {
                            busyTask = ""
                        }
                    }
                }
                tasks.forEach { task ->
                    key(task.id) {
                        val stateKind = hubStateKind(task.state)
                        val tone =
                            when (stateKind) {
                                "ok" -> tokens.success
                                "running" -> tokens.accent
                                "warning" -> tokens.warning
                                "danger" -> tokens.danger
                                else -> tokens.textTertiary
                            }
                        HomeCard(accentBarColor = tone) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(
                                    Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        task.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = tokens.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "任务 #${task.id} · 策略 #${task.policyId} · rev ${task.revision}",
                                        style =
                                            MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = HomeMonoFont
                                            ),
                                        color = tokens.textTertiary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                HomeBadge(
                                    text = hubStateLabel(task.state),
                                    color = tone,
                                    dot = true,
                                    mono = true,
                                )
                            }
                            if (task.hold || task.hrStatus.isNotBlank() || task.protectionReasons.isNotEmpty()) {
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (task.hold)
                                        HomeBadge("已锁定", tokens.warning, mono = true)
                                    if (task.hrStatus.isNotBlank())
                                        HomeBadge("H&R ${task.hrStatus}", tokens.danger, mono = true)
                                    task.protectionReasons.forEach { reason ->
                                        HomeBadge(reason, tokens.warning, mono = true)
                                    }
                                }
                            }
                            HomeProgressBar(
                                progress = task.progress,
                                color = tone,
                                modifier = Modifier.fillMaxWidth(),
                                height = 5.dp,
                            )
                            Text(
                                "大小 ${humanBytes(task.size)} · 分享率 ${formatRatio(task.ratio.toDouble())} · 进度 ${(task.progress * 100).toInt()}%",
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.textSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "实时上传 ${humanRate(task.uploadBps)} · 上传 ${humanBytes(task.uploadedBytes)} · 下载 ${humanBytes(task.downloadedBytes)}",
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (canControl) {
                                val busy = busyTask.isNotEmpty()
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            submitTask(
                                                task,
                                                "pause",
                                                json("expected_revision" to task.revision),
                                                "已提交暂停",
                                            )
                                        },
                                        enabled = enabled && !busy && !task.paused,
                                        shape = RoundedCornerShape(tokens.controlRadius),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            "暂停",
                                            style = MaterialTheme.typography.labelSmall,
                                            color =
                                                if (enabled && !busy && !task.paused) tokens.warning
                                                else tokens.textTertiary,
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            submitTask(
                                                task,
                                                "resume",
                                                json("expected_revision" to task.revision),
                                                "已提交恢复",
                                            )
                                        },
                                        enabled = enabled && !busy && task.paused,
                                        shape = RoundedCornerShape(tokens.controlRadius),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            "恢复",
                                            style = MaterialTheme.typography.labelSmall,
                                            color =
                                                if (enabled && !busy && task.paused) tokens.success
                                                else tokens.textTertiary,
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            submitTask(
                                                task,
                                                "hold",
                                                json(
                                                    "hold" to !task.hold,
                                                    "expected_revision" to task.revision,
                                                ),
                                                if (task.hold) "已提交解锁" else "已提交锁定",
                                            )
                                        },
                                        enabled = enabled && !busy,
                                        shape = RoundedCornerShape(tokens.controlRadius),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            if (task.hold) "解锁" else "锁定",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (enabled && !busy) tokens.accent else tokens.textTertiary,
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            deleteFiles = false
                                            deleteTarget = task
                                        },
                                        enabled = enabled && !busy,
                                        shape = RoundedCornerShape(tokens.controlRadius),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            "安全删种",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (enabled && !busy) tokens.danger else tokens.textTertiary,
                                        )
                                    }
                                }
                            } else {
                                Detail("只读 · 需要 BRUSH_CONTROL 权限才能操作托管任务。")
                            }
                        }
                    }
                }
                deleteTarget?.let { target ->
                    AlertDialog(
                        onDismissRequest = { if (busyTask.isEmpty()) deleteTarget = null },
                        containerColor = tokens.bgDialog,
                        shape = RoundedCornerShape(tokens.cardRadius),
                        title = { Text("安全删种") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("${target.title}\n删除后将通知下载器移除该任务，请确认。")
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Checkbox(
                                        checked = deleteFiles,
                                        onCheckedChange = { deleteFiles = it },
                                    )
                                    Text("同时删除本地文件", color = tokens.textPrimary)
                                }
                            }
                        },
                        confirmButton = {
                            Button(
                                {
                                    val files = deleteFiles
                                    deleteTarget = null
                                    submitTask(
                                        target,
                                        "delete",
                                        json(
                                            "delete_files" to files,
                                            "expected_revision" to target.revision,
                                        ),
                                        if (files) "已提交删种并删除文件" else "已提交安全删种",
                                    )
                                },
                                enabled = enabled && canControl && busyTask.isEmpty(),
                                shape = RoundedCornerShape(tokens.controlRadius),
                            ) {
                                Text("确认删除")
                            }
                        },
                        dismissButton = {
                            TextButton({ deleteTarget = null }) { Text("取消") }
                        },
                    )
                }
            }
        }
    }
    pager.Controls(load)
}

/** 刷流候选与扫描记录：并排展示候选种子列表与最近扫描执行情况。 */
@Composable
private fun BrushCandidatesSection(
    ws: Workspace,
    version: Any?,
    onRefresh: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val canView = ws.repo.can("SITE_READ")
    val policiesLoad = rememberHubRemote("candidate-policies", version) {
        if (canView) parseBrushOverview(ws.repo.read("brush/overview")).policies
        else emptyList()
    }
    val policies = (policiesLoad as? HubRemote.Ok)?.value.orEmpty().filter { it.id > 0 }
    var selected by remember { mutableLongStateOf(0L) }
    val policy = policies.firstOrNull { it.id == selected } ?: policies.firstOrNull()
    val candidates = rememberHubPager(policy?.id)
    val candidatesLoad: HubRemote<HubPage<BrushCandidate>> = when {
        policiesLoad is HubRemote.Error -> policiesLoad
        policiesLoad == HubRemote.Loading -> HubRemote.Loading
        policy == null -> HubRemote.Ok(HubPage(emptyList(), false, 0L))
        else -> rememberHubRemote(policy.id to candidates.page, version) {
            val path = candidates.path("brush/candidates?policy_id=${policy.id}", true)
            candidates.parse(ws.repo.read(path), ::parseBrushCandidates)
        }
    }
    val runs = rememberHubPager(ws.repo)
    val runsLoad = rememberHubRemote("brush-runs" to runs.page, version) {
        runs.parse(ws.repo.read(runs.path("brush/runs", true)), ::parseBrushRuns)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "候选种子",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = tokens.textPrimary,
        )
        if (policy != null)
            HomeSectionTabs(items = policies, selected = policy, label = { it.name },
                onSelect = { selected = it.id }, modifier = Modifier.fillMaxWidth())
        when (candidatesLoad) {
            HubRemote.Loading -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Detail("正在读取候选种子")
            }
            is HubRemote.Error -> {
                val message =
                    when (candidatesLoad.status) {
                        403 -> "当前账号无权查看候选种子"
                        404 -> "候选种子接口需较新后端支持"
                        else -> "候选种子读取失败 · ${candidatesLoad.message}"
                    }
                FailureLine(message, onRefresh)
            }
            is HubRemote.Ok -> {
                val candidates = candidatesLoad.value
                if (candidates.isEmpty()) {
                    HomeCard(accentBarColor = tokens.border) {
                        Detail(when {
                            !canView -> "当前账号无权查看候选种子"
                            policy == null -> "暂无可用的刷流策略"
                            else -> "暂无候选种子"
                        })
                    }
                } else {
                    candidates.forEach { candidate ->
                        key(candidate.id + candidate.title) {
                            val tone =
                                when (hubStateKind(candidate.status)) {
                                    "ok" -> tokens.success
                                    "warning" -> tokens.warning
                                    "danger" -> tokens.danger
                                    else -> tokens.accent
                                }
                            HomeCard(accentBarColor = tone) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        candidate.title,
                                        Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = tokens.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (candidate.status.isNotBlank())
                                        HomeBadge(
                                            text = hubStateLabel(candidate.status),
                                            color = tone,
                                            mono = true,
                                        )
                                }
                                val meta =
                                    buildList {
                                            if (candidate.site.isNotBlank()) add("站点 ${candidate.site}")
                                            if (candidate.size > 0L) add(humanBytes(candidate.size))
                                            candidate.seeders?.let { add("做种 $it") }
                                            candidate.leechers?.let { add("下载 $it") }
                                            candidate.policyId?.let { add("策略 #$it") }
                                        }
                                        .joinToString(" · ")
                                if (meta.isNotBlank())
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
                                if (candidate.reason.isNotBlank())
                                    Detail(candidate.reason)
                                if (candidate.createdAt > 0L)
                                    Text(
                                        stamp(candidate.createdAt),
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
        candidates.Controls(candidatesLoad)
        Text(
            "最近扫描记录",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = tokens.textPrimary,
        )
        when (runsLoad) {
            HubRemote.Loading -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Detail("正在读取扫描记录")
            }
            is HubRemote.Error -> {
                val message =
                    when (runsLoad.status) {
                        403 -> "当前账号无权查看扫描记录"
                        404 -> "扫描记录接口需较新后端支持"
                        else -> "扫描记录读取失败 · ${runsLoad.message}"
                    }
                FailureLine(message, onRefresh)
            }
            is HubRemote.Ok -> {
                val runs = runsLoad.value
                if (runs.isEmpty()) {
                    HomeCard(accentBarColor = tokens.border) {
                        Detail("暂无扫描执行记录")
                    }
                } else {
                    runs.forEach { run ->
                        key(run.id + run.startedAt) {
                            val tone =
                                when (hubStateKind(run.status)) {
                                    "ok" -> tokens.success
                                    "running" -> tokens.accent
                                    "warning" -> tokens.warning
                                    "danger" -> tokens.danger
                                    else -> tokens.textSecondary
                                }
                            HomeCard(accentBarColor = tone) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        run.policyName.ifBlank {
                                            run.policyId?.let { "策略 #$it" } ?: "刷流扫描"
                                        },
                                        Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = tokens.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    HomeBadge(
                                        text = hubStateLabel(run.status),
                                        color = tone,
                                        dot = true,
                                        mono = true,
                                    )
                                }
                                val meta =
                                    buildList {
                                            if (run.startedAt > 0L) add(stamp(run.startedAt))
                                            if (run.durationMs > 0L)
                                                add(formatDurationMs(run.durationMs))
                                            run.scanned?.let { add("扫描 $it") }
                                            run.candidates?.let { add("候选 $it") }
                                        }
                                        .joinToString(" · ")
                                if (meta.isNotBlank())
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
                                val detail = listOf(run.reason, run.message).filter { it.isNotBlank() }.joinToString(" · ")
                                if (detail.isNotBlank()) Detail(detail)
                            }
                        }
                    }
                }
            }
        }
        runs.Controls(runsLoad)
    }
}

/** 限速保护视图：只读展示当前状态、上传阈值、恢复延迟、媒体源与最近事件。 */
@Composable
private fun PlaybackProtectionTab(
    ws: Workspace,
    instances: List<DownloaderInstance>,
    instancesLoad: HubRemote<List<DownloaderInstance>>,
    selected: DownloaderInstance?,
    version: Any?,
    onSelect: (Long) -> Unit,
    onRefresh: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    when (instancesLoad) {
        HubRemote.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取下载器实例")
        }
        is HubRemote.Error -> {
            val message =
                when (instancesLoad.status) {
                    403 -> "当前账号无权读取下载器实例"
                    404 -> "当前后端不支持下载器接口"
                    else -> "下载器实例读取失败 · ${instancesLoad.message}"
                }
            FailureLine(message, onRefresh)
        }
        is HubRemote.Ok -> {
            if (instances.isEmpty()) {
                HomeCard(accentBarColor = tokens.border) {
                    Text(
                        "暂无下载器实例",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.textPrimary,
                    )
                    Detail("请确认家庭服务已配置 qBittorrent 下载器后再查看限速保护。")
                }
            } else if (selected != null) {
                HomeSectionTabs(
                    items = instances,
                    selected = selected,
                    label = { it.name },
                    onSelect = { onSelect(it.id) },
                    modifier = Modifier.fillMaxWidth(),
                )
                val load =
                    rememberHubRemote("protection-${selected.id}", version) {
                        parsePlaybackProtection(
                            ws.repo.read("qbittorrent/${selected.id}/playback-protection")
                        )
                    }
                when (load) {
                    HubRemote.Loading -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Detail("正在读取限速保护状态")
                    }
                    is HubRemote.Error -> {
                        val message =
                            when (load.status) {
                                403 -> "当前账号无权查看限速保护状态"
                                404 -> "限速保护接口需较新后端支持"
                                else -> "限速保护读取失败 · ${load.message}"
                            }
                        FailureLine(message, onRefresh)
                    }
                    is HubRemote.Ok -> {
                        val protection = load.value
                        val (statusText, statusKind) = protectionStatus(protection)
                        val statusTone =
                            when (statusKind) {
                                "ok" -> tokens.success
                                "warning" -> tokens.warning
                                "danger" -> tokens.danger
                                else -> tokens.textTertiary
                            }
                        HomeCard(accentBarColor = statusTone) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "当前保护状态",
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = tokens.textPrimary,
                                )
                                HomeBadge(
                                    text = statusText,
                                    color = statusTone,
                                    dot = true,
                                    mono = true,
                                )
                            }
                            Text(
                                "上传限速阈值 ${protection.uploadLimitText.ifBlank { "未设置" }}",
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.textSecondary,
                            )
                            Text(
                                "恢复延迟 ${humanSeconds(protection.restoreDelaySeconds)} · 未知来源保护 ${if (protection.protectUnknown) "开启" else "关闭"}",
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.textSecondary,
                            )
                            if (protection.restorePending)
                                HomeBadge("恢复待确认", tokens.warning, mono = true)
                        }
                        HubMetricGrid(
                            listOf(
                                HubMetric(
                                    "触发次数",
                                    protection.triggerCount.toString(),
                                    selected.name,
                                    tokens.accent,
                                ),
                                HubMetric(
                                    "恢复倒计时",
                                    if (protection.remainingSeconds > 0L)
                                        humanSeconds(protection.remainingSeconds)
                                    else "—",
                                    if (protection.stale) "数据可能过期" else "实时状态",
                                    if (protection.remainingSeconds > 0L) tokens.warning
                                    else tokens.textTertiary,
                                ),
                                HubMetric(
                                    "监控媒体源",
                                    protection.sources.size.toString(),
                                    protection.observations.ifBlank { "只读观测" },
                                    tokens.purple,
                                ),
                                HubMetric(
                                    "保护模式",
                                    if (protection.enabled) "已启用" else "未启用",
                                    if (protection.protectUnknown) "未知来源也受保护" else "仅识别来源",
                                    if (protection.enabled) tokens.success else tokens.textTertiary,
                                ),
                            )
                        )
                        HomeCard(accentBarColor = tokens.purple) {
                            Text(
                                "监控媒体源概况",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = tokens.textPrimary,
                            )
                            if (protection.sources.isEmpty()) {
                                Detail("暂无已配置的媒体源")
                            } else {
                                protection.sources.forEach { source ->
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            source.name,
                                            Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = tokens.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (source.detail.isNotBlank())
                                            Text(
                                                source.detail,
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
                            }
                        }
                        HomeCard(accentBarColor = tokens.accent) {
                            Text(
                                "最近事件",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = tokens.textPrimary,
                            )
                            if (protection.events.isEmpty()) {
                                Detail("暂无保护事件记录")
                            } else {
                                protection.events.take(20).forEachIndexed { index, event ->
                                    if (index > 0) HorizontalDivider(color = tokens.borderLight)
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                event.label,
                                                Modifier.weight(1f),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = tokens.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (event.at > 0L)
                                                Text(
                                                    stamp(event.at),
                                                    style =
                                                        MaterialTheme.typography.labelSmall.copy(
                                                            fontFamily = HomeMonoFont
                                                        ),
                                                    color = tokens.textTertiary,
                                                )
                                        }
                                        if (event.detail.isNotBlank())
                                            Detail(event.detail)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 历史与下载记录视图：复用既有下载记录 API 与状态渲染，支持展开详情与分页加载。 */
@Composable
private fun DownloadHistoryTab(
    ws: Workspace,
    route: Screen,
    feed: Feed,
    enabled: Boolean,
    onRefresh: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val useFeed = route.page == Page.Downloads
    var rows by remember { mutableStateOf<List<Row>>(emptyList()) }
    var more by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(!useFeed) }
    var loadingMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var errorStatus by remember { mutableIntStateOf(0) }
    var localTick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    if (!useFeed) {
        LaunchedEffect(route.page, localTick) {
            loading = rows.isEmpty()
            error = ""
            errorStatus = 0
            try {
                val batch = ws.repo.downloads(0)
                rows = batch.items
                more = batch.more
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.friendly()
                errorStatus = (e as? Fault)?.status ?: 0
                if (e is Fault && e.status in setOf(401, 403)) rows = emptyList()
            } finally {
                loading = false
            }
        }
    }
    // Page.Downloads 由 Workspace.load 维护 feed.rows 与分页状态，这里直接衔接展示。
    val displayRows = if (useFeed) feed.rows else rows
    val displayMore = if (useFeed) feed.more else more
    val displayLoading = if (useFeed) feed.busy && feed.rows.isEmpty() else loading
    val displayError = if (useFeed) feed.error else error
    val displayErrorStatus = if (useFeed) 0 else errorStatus

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "我的下载记录",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                Detail("显示此账号发起的影视下载及处理进度，点击卡片展开完整说明。")
            }
            TextButton(
                onClick = {
                    if (useFeed) ws.load() else localTick++
                },
                enabled = enabled,
            ) {
                Text("刷新", color = tokens.accent)
            }
        }
        if (displayLoading) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取下载记录")
        } else if (displayError.isNotBlank() && displayRows.isEmpty()) {
            val message =
                when (displayErrorStatus) {
                    403 -> "当前账号无权查看下载记录"
                    404 -> "下载记录接口需较新后端支持"
                    else -> "下载记录读取失败 · $displayError"
                }
            FailureLine(message) {
                if (useFeed) ws.load() else localTick++
            }
        } else if (displayRows.isEmpty()) {
            HomeCard(accentBarColor = tokens.border) {
                Text(
                    "这里还没有可查看的下载",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.textPrimary,
                )
                Detail("提交下载后会在这里显示下载状态与处理进度。")
            }
        } else {
            displayRows.forEach { row ->
                key(row.id) { DownloadHistoryCard(row) }
            }
            if (!useFeed && displayMore) {
                OutlinedButton(
                    onClick = {
                        if (loadingMore) return@OutlinedButton
                        loadingMore = true
                        scope.launch {
                            try {
                                val batch = ws.repo.downloads(rows.size)
                                rows = (rows + batch.items).distinctBy { it.id }
                                more = batch.more
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                ws.feedback.value = "加载更多失败 · " + e.friendly()
                            } finally {
                                loadingMore = false
                            }
                        }
                    },
                    enabled = enabled && !loadingMore,
                    shape = RoundedCornerShape(tokens.controlRadius),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (loadingMore) "加载中" else "加载更多")
                }
            }
        }
    }
}

/** 下载记录卡片：复用友好状态文案、进度条与可展开详情。 */
@Composable
private fun DownloadHistoryCard(row: Row) {
    val tokens = LocalHomeTokens.current
    var expanded by remember(row.id) { mutableStateOf(false) }
    val status = row.status
    val tone =
        when (hubStateKind(status)) {
            "ok" -> tokens.success
            "running" -> tokens.accent
            "warning" -> tokens.warning
            "danger" -> tokens.danger
            else -> tokens.textSecondary
        }
    HomeCard(accentBarColor = tone, onClick = { expanded = !expanded }) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                row.title.ifBlank { "下载记录 #${row.id}" },
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = tokens.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            HomeBadge(
                text = friendlyState(status),
                color = tone,
                dot = true,
                mono = true,
            )
        }
        row.progress?.let { progress ->
            HomeProgressBar(
                progress = progress,
                color = tone,
                modifier = Modifier.fillMaxWidth(),
                height = 5.dp,
            )
        }
        if (row.detail.isNotBlank())
            Text(
                row.detail,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textSecondary,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
        if (expanded)
            Text(
                "记录 #${row.id} · 状态 $status · 进度 ${row.progress?.let { "${(it.coerceIn(0f, 1f) * 100).toInt()}%" } ?: "—"}",
                style =
                    MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                color = tokens.textTertiary,
            )
    }
}
