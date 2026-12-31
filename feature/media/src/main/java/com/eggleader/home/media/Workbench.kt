package com.eggleader.home.media

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** 工作台作品卡片展示模型：兼容后端多种字段命名并保证空值安全。 */
internal data class WorkbenchItem(
    val raw: JSONObject,
    val title: String,
    val year: String,
    val tmdbId: Long,
    val mediaType: String,
    val library: String,
    val statusCode: String,
    val statusLabel: String,
    val statusSummary: String,
    val bucket: String,
    val mappingId: Long,
    val fileIds: List<Long>,
    val fileCount: Int,
    val files: List<JSONObject>,
    val hasUnorganized: Boolean,
    val defaultTargets: Int,
)

/** 按后端字段差异读取嵌套对象来源，例如 work/record/details/meta/resource。 */
private fun JSONObject.nestedSources(): List<JSONObject> =
    listOfNotNull(
        optJSONObject("work"),
        optJSONObject("record"),
        optJSONObject("item"),
        optJSONObject("details"),
        optJSONObject("meta"),
        optJSONObject("resource"),
    )

private fun JSONObject.anyValue(key: String): Any? {
    if (has(key) && !isNull(key)) return opt(key)
    for (child in nestedSources()) {
        if (child.has(key) && !child.isNull(key)) return child.opt(key)
    }
    return null
}

private fun JSONObject.anyText(vararg keys: String): String {
    for (key in keys) {
        when (val value = anyValue(key)) {
            is String -> if (value.isNotBlank()) return value
            is Number,
            is Boolean -> return value.toString()
            else -> {}
        }
    }
    return ""
}

private fun JSONObject.anyLong(vararg keys: String): Long {
    for (key in keys) {
        when (val value = anyValue(key)) {
            is Number -> return value.toLong()
            is String -> value.trim().toLongOrNull()?.let { return it }
            else -> {}
        }
    }
    return 0L
}

private fun JSONObject.anyInt(vararg keys: String): Int = anyLong(*keys).toInt()

private fun JSONObject.anyBool(vararg keys: String): Boolean? {
    for (key in keys) {
        when (val value = anyValue(key)) {
            is Boolean -> return value
            is Number -> return value.toInt() != 0
            is String ->
                when (value.trim().lowercase()) {
                    "true",
                    "1",
                    "yes" -> return true
                    "false",
                    "0",
                    "no" -> return false
                }
        }
    }
    return null
}

private fun JSONObject.anyArray(key: String): JSONArray? {
    optJSONArray(key)?.let { return it }
    for (child in nestedSources()) child.optJSONArray(key)?.let { return it }
    return null
}

private fun JSONArray.toIdList(): List<Long> {
    val out = mutableListOf<Long>()
    for (i in 0 until length()) {
        val value = opt(i)
        val id =
            when (value) {
                is Number -> value.toLong()
                is String -> value.trim().toLongOrNull()
                else -> null
            }
        if (id != null && id > 0) out.add(id)
    }
    return out.distinct()
}

private fun JSONArray.toStringList(): List<String> {
    val out = mutableListOf<String>()
    for (i in 0 until length()) {
        val value = opt(i)
        when (value) {
            is String -> if (value.isNotBlank()) out.add(value)
            is Number,
            is Boolean -> out.add(value.toString())
            is JSONObject -> {
                val text = value.text("message", value.text("name", value.text("reason", "")))
                if (text.isNotBlank()) out.add(text)
            }
        }
    }
    return out
}

/** 从工作台响应中稳健提取作品列表，兼容 items/works/records/data 等字段差异。 */
internal fun workbenchRows(data: JSONObject): List<JSONObject> {
    val keys = listOf("items", "works", "records", "entries", "results")
    for (key in keys) {
        data.optJSONArray(key)?.let { array ->
            return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        }
    }
    for (key in keys + "data") {
        data.optJSONObject(key)?.let { nested ->
            val list = workbenchRows(nested)
            if (list.isNotEmpty() || key == "data") return list
        }
    }
    data.optJSONArray("data")?.let { array ->
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }
    return if (
        data.has("mapping_id") || data.has("mappingId") || data.has("file_ids") || data.has("files")
    )
        listOf(data)
    else emptyList()
}

private fun workbenchStatusLabel(code: String, provided: String = ""): String {
    if (provided.isNotBlank()) return provided
    return when (code.lowercase()) {
        "needs_identify",
        "review",
        "pending" -> "待确认影视"
        "nfo_conflict",
        "identity_conflict",
        "conflict",
        "metadata_conflict" -> "资料冲突"
        "file_conflict" -> "文件冲突"
        "needs_organize" -> "待整理"
        "needs_metadata" -> "缺本地资料"
        "recovery_required" -> "待核验恢复"
        "processing" -> "处理中"
        "ready",
        "scraped",
        "matched" -> "本地资料完整"
        "failed",
        "check_failed" -> "检查失败"
        "partial" -> "缺本地资料"
        else -> friendlyState(code).takeIf { it.isNotBlank() && it != code } ?: "待处理"
    }
}

private fun workbenchBucket(code: String, provided: String): String {
    if (provided.isNotBlank()) return provided
    return when (code.lowercase()) {
        "needs_identify",
        "nfo_conflict",
        "identity_conflict",
        "file_conflict",
        "check_failed",
        "failed",
        "conflict" -> "needs_attention"
        "processing",
        "recovery_required" -> "processing"
        "ready",
        "scraped",
        "matched" -> "ready"
        else -> "actionable"
    }
}

/** 解析单条工作台作品，字段缺失时按状态与文件信息降级推断。 */
internal fun parseWorkbenchItem(raw: JSONObject): WorkbenchItem {
    val filesArray = raw.anyArray("files")
    val files =
        filesArray?.let { array ->
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        }.orEmpty()
    val fileIds =
        buildList {
                raw.anyArray("file_ids")?.toIdList()?.let { addAll(it) }
                if (isEmpty()) raw.anyArray("fileIds")?.toIdList()?.let { addAll(it) }
                if (isEmpty()) {
                    files.forEach { file ->
                        val id = file.optLong("id", file.optLong("file_id", 0))
                        if (id > 0) add(id)
                    }
                }
                if (isEmpty()) {
                    val primary = raw.anyLong("primary_file_id", "primaryFileId")
                    if (primary > 0) add(primary)
                }
            }
            .distinct()
    val code = raw.anyText("status_code", "statusCode", "state", "status").lowercase()
    val providedLabel = raw.anyText("status_label", "statusLabel", "state_label")
    val statusLabel = workbenchStatusLabel(code, providedLabel)
    val bucket = workbenchBucket(code, raw.anyText("bucket"))
    val mediaType = raw.anyText("media_type", "mediaType", "kind").let {
        if (it == "tv" || it == "movie") it else "movie"
    }
    val missingAssets =
        raw.anyArray("missing_assets")?.toStringList().orEmpty().ifEmpty {
            files.flatMap { file ->
                file.optJSONArray("scrape_missing_assets")?.toStringList().orEmpty()
            }
        }
    val fileCount =
        raw.anyInt("file_count", "fileCount").takeIf { it > 0 } ?: fileIds.size.coerceAtLeast(files.size)
    val title =
        raw.anyText("title", "name", "media_title", "display_title").ifBlank { "待确认影视" }
    val summary =
        raw.anyText("status_summary", "statusSummary", "summary", "message", "reason").ifBlank {
            listOf(
                    if (fileCount > 0) "$fileCount 个视频文件" else "",
                    if (missingAssets.isNotEmpty())
                        "缺少" + missingAssets.distinct().joinToString("、")
                    else "",
                )
                .filter { it.isNotBlank() }
                .joinToString(" · ")
        }
    val hasUnorganized =
        raw.anyBool("has_unorganized_files", "hasUnorganizedFiles")
            ?: files.any { file ->
                val source = file.optBoolean("source_present", true)
                val target = file.optBoolean("target_present", false)
                source && !target
            }
    val defaultTargets =
        raw.anyArray("default_targets")?.length()
            ?: raw.anyArray("targets")?.length()
            ?: 0
    val year =
        raw.anyText("year", "release_year", "date").let { value ->
            if (value.matches(Regex("[0-9]{4}.*"))) value.take(4) else value
        }
    return WorkbenchItem(
        raw = raw,
        title = title,
        year = year,
        tmdbId = raw.anyLong("tmdb_id", "tmdbId"),
        mediaType = mediaType,
        library =
            raw.anyText("library_name", "libraryName", "mapping_name", "mappingName")
                .ifBlank { "本地文件" },
        statusCode = code.ifBlank { "pending" },
        statusLabel = statusLabel,
        statusSummary = summary,
        bucket = bucket,
        mappingId = raw.anyLong("mapping_id", "mappingId"),
        fileIds = fileIds,
        fileCount = fileCount,
        files = files,
        hasUnorganized = hasUnorganized,
        defaultTargets = defaultTargets,
    )
}

/** 构造单条整理与刮削请求体，默认不覆盖已有资料。 */
internal fun workbenchExecuteBody(
    item: WorkbenchItem,
    canRefreshLibraries: Boolean,
): JSONObject {
    val organize =
        item.statusCode != "ready" &&
            (item.hasUnorganized ||
                item.statusCode in setOf("needs_organize", "needs_identify"))
    val refresh =
        canRefreshLibraries && item.defaultTargets > 0 && item.statusCode != "needs_identify"
    return json(
        "mapping_id" to item.mappingId,
        "file_ids" to item.fileIds,
        "organize" to organize,
        "scrape" to true,
        "overwrite_nfo" to false,
        "overwrite_images" to false,
        "refresh_libraries" to refresh,
        "episode_order_kind" to "aired",
        "confirm_high_risk" to false,
    )
}

@Composable
private fun bucketColor(tokens: HomeTokens, bucket: String): Color =
    when (bucket) {
        "needs_attention" -> tokens.warning
        "actionable" -> tokens.accent
        "processing" -> tokens.purple
        "ready" -> tokens.success
        else -> tokens.textTertiary
    }

/** 移动端精简版整理与刮削工作台：一键扫描 + 待确认/可执行作品列表，403/404 自动降级。 */
@Composable
internal fun Workbench(c: Cinema, refresh: Long) {
    val tokens = LocalHomeTokens.current
    val scope = rememberCoroutineScope()
    val canControl = c.app.can("MEDIA_ORGANIZER_CONTROL")
    val canRefreshLibraries = c.app.can("SERVER_READ") && c.app.can("SERVER_REFRESH")
    var items by remember { mutableStateOf<List<WorkbenchItem>?>(null) }
    var degraded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var scanning by remember { mutableStateOf(false) }
    var scanMessage by remember { mutableStateOf("") }
    var scanError by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<WorkbenchItem?>(null) }

    var page by remember(refresh, reload) { mutableIntStateOf(1) }
    var more by remember(refresh, reload) { mutableStateOf(false) }
    LaunchedEffect(refresh, reload, page) {
        items = null
        error = ""
        more = false
        try {
            val data = c.app.read("media-workbench/items?bucket=all&limit=20&skip=${(page - 1) * 20}")
            ensureActive()
            more = data.optBoolean("more")
            items = workbenchRows(data).map { parseWorkbenchItem(it) }
            degraded = false
            error = ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val status = (e as? Fault)?.status
            if (status == 403 || status == 404) {
                degraded = true
                items = null
                error = ""
            } else {
                error = e.friendly()
                items = null
            }
        }
    }

    pending?.let { item ->
        Confirm(
            title = "确认整理与刮削",
            detail =
                buildString {
                    append(item.title)
                    if (item.year.isNotBlank()) append("（${item.year}）")
                    append('\n')
                    append("媒体库 · ${item.library}")
                    append('\n')
                    append("文件 · ${item.fileCount} 个 · 当前状态 · ${item.statusLabel}")
                    if (item.statusSummary.isNotBlank()) {
                        append('\n')
                        append(item.statusSummary)
                    }
                    append('\n')
                    append("将执行整理未入库文件并刮削本地资料，默认不覆盖已有 NFO 与图片。")
                    if (item.statusCode == "needs_identify")
                        append("\n提示：该作品尚未确认影视身份，后端可能要求在网页端先完成确认。")
                },
            approve = "确认执行",
            dismiss = { pending = null },
            execute = {
                val target = item
                pending = null
                c.execute {
                    try {
                        val result =
                            c.app.write(
                                "media-workbench/execute",
                                workbenchExecuteBody(target, canRefreshLibraries),
                                "POST",
                            )
                        val mode = result.text("mode")
                        val status = result.text("status")
                        val message =
                            result.text("message").ifBlank {
                                when {
                                    mode == "async_completion" || status == "queued" ->
                                        "已加入后台处理队列"
                                    mode == "noop" -> "没有需要变更的文件"
                                    status == "completed" -> "整理与刮削已完成"
                                    else -> "整理请求已提交"
                                }
                            }
                        val runId = result.optLong("completion_run_id")
                        c.notice(
                            if (mode == "async_completion" && runId > 0) "$message · 任务 #$runId"
                            else message
                        )
                        reload++
                    } catch (e: Fault) {
                        if (e.status == 403 || e.status == 404) {
                            degraded = true
                            c.notice("工作台接口不可用，已切换到入库任务列表")
                        } else throw e
                    }
                }
            },
        )
    }

    Stack {
        if (degraded) {
            // 403/404 优雅降级：不展示报错红卡，仅保留入库任务列表。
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
                            "工作台接口暂不可用",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = tokens.textPrimary,
                        )
                        Detail("已自动降级为入库任务列表，下载与入库进度仍可正常查看。")
                    }
                    HomeBadge(text = "已降级", color = tokens.warning, dot = true, mono = true)
                }
            }
            Section("入库任务", "下载、整理与入库状态会在这里持续更新。")
            Downloads(c, MoviePage("下载与入库"), refresh)
            return@Stack
        }
        Section("整理与刮削", "移动端精简工作台：扫描新文件与变更，按作品确认执行。")
        // 顶部一键扫描操作条：调用 POST media-workbench/scan。
        HomeCard(accentBarColor = tokens.accent) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "一键扫描新文件与变更",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    Detail("核对整理方案并检查本地资料；不会自动覆盖已有资料或移动媒体库文件。")
                }
                if (scanning)
                    CircularProgressIndicator(
                        Modifier.size(26.dp),
                        color = tokens.accent,
                        strokeWidth = 3.dp,
                    )
            }
            Button(
                onClick = {
                    if (scanning || !canControl) return@Button
                    scanning = true
                    scanMessage = ""
                    scanError = ""
                    scope.launch {
                        try {
                            val result =
                                c.app.write(
                                    "media-workbench/scan",
                                    json(
                                        "adopt_target_only" to true,
                                        "sync_libraries" to false,
                                    ),
                                    "POST",
                                )
                            val warnings = result.optJSONArray("warnings")?.toStringList().orEmpty()
                            val errors = result.optJSONArray("errors")?.toStringList().orEmpty()
                            scanMessage =
                                buildString {
                                    append("扫描完成 · 方案 ")
                                    append(result.optInt("scanned_mappings"))
                                    append(" · 对账文件 ")
                                    append(result.optInt("reconciled_files"))
                                    append(" · 资料检查 ")
                                    append(result.optInt("metadata_checked"))
                                    if (result.optInt("metadata_failed") > 0) {
                                        append(" · 失败 ")
                                        append(result.optInt("metadata_failed"))
                                    }
                                    if (warnings.isNotEmpty()) {
                                        append("\n提示：")
                                        append(warnings.take(3).joinToString("；"))
                                    }
                                    if (errors.isNotEmpty()) {
                                        append("\n错误：")
                                        append(errors.take(3).joinToString("；"))
                                    }
                                }
                            reload++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            val status = (e as? Fault)?.status
                            if (status == 403 || status == 404) {
                                degraded = true
                                c.notice("工作台接口不可用，已切换到入库任务列表")
                            } else {
                                scanError = e.friendly()
                                c.notice(scanError)
                            }
                        } finally {
                            scanning = false
                        }
                    }
                },
                enabled = !scanning && canControl,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(tokens.controlRadius),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = tokens.accent,
                        contentColor = tokens.textOnAccent,
                    ),
            ) {
                Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    if (scanning) "正在扫描…" else "一键扫描新文件与变更",
                    fontWeight = FontWeight.Bold,
                )
            }
            if (!canControl)
                Detail("当前账号需要 MEDIA_ORGANIZER_CONTROL 权限才能扫描或执行整理。")
            if (scanMessage.isNotBlank())
                Text(
                    scanMessage,
                    style =
                        MaterialTheme.typography.bodySmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.success,
                )
            if (scanError.isNotBlank()) Detail(scanError, true)
        }
        val current = items
        when {
            error.isNotBlank() ->
                HomeCard(accentBarColor = tokens.warning) {
                    Text(
                        error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textSecondary,
                    )
                    TextButton({ reload++ }) { Text("重试", color = tokens.accent) }
                }
            current == null ->
                HomeCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            Modifier.size(20.dp),
                            color = tokens.accent,
                            strokeWidth = 2.dp,
                        )
                        Text(
                            "正在读取工作台作品…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.textSecondary,
                        )
                    }
                }
            current.isEmpty() ->
                HomeCard(accentBarColor = tokens.border) {
                    Text(
                        "工作台暂无待处理作品",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.textPrimary,
                    )
                    Text(
                        "可以点击上方「一键扫描新文件与变更」，发现的新文件与待补资料会出现在这里。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                }
            else -> {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "待确认 / 可执行作品",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    HomeBadge(
                        text = "${current.size} 部",
                        color = tokens.accent,
                        dot = true,
                        mono = true,
                    )
                }
                Detail("点击作品卡片可触发单条整理与刮削，确认后再提交。")
                current.forEachIndexed { index, item ->
                    key("${item.mappingId}-${item.fileIds.firstOrNull() ?: index}-$index") {
                        HomeCard(
                            accentBarColor = bucketColor(tokens, item.bucket),
                            onClick = { pending = item },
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
                                        item.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = tokens.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val meta =
                                        listOf(
                                                item.year,
                                                if (item.mediaType == "tv") "剧集" else "电影",
                                                "TMDB #${item.tmdbId}".takeIf { item.tmdbId > 0 }
                                                    .orEmpty(),
                                            )
                                            .filter { it.isNotBlank() }
                                            .joinToString(" · ")
                                    if (meta.isNotBlank())
                                        Text(
                                            meta,
                                            style =
                                                MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = HomeMonoFont
                                                ),
                                            color = tokens.textSecondary,
                                        )
                                    Text(
                                        "${item.library} · ${item.fileCount} 个文件" +
                                            if (item.hasUnorganized) " · 待整理" else "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.textSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    item.files.firstOrNull()?.let { file ->
                                        val path =
                                            file.text("relative_path")
                                                .ifBlank { file.text("source_path") }
                                                .ifBlank { file.text("target_path") }
                                        if (path.isNotBlank())
                                            Text(
                                                path,
                                                style =
                                                    MaterialTheme.typography.labelSmall.copy(
                                                        fontFamily = HomeMonoFont
                                                    ),
                                                color = tokens.textTertiary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                    }
                                    if (item.statusSummary.isNotBlank())
                                        Text(
                                            item.statusSummary,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = tokens.textSecondary,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                }
                                Column(
                                    horizontalAlignment = Alignment.End,
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    HomeBadge(
                                        text = item.statusLabel,
                                        color = bucketColor(tokens, item.bucket),
                                        dot = true,
                                        mono = true,
                                    )
                                    if (item.mappingId > 0 && item.fileIds.isNotEmpty())
                                        Text(
                                            if (item.statusCode == "ready") "重新刮削"
                                            else "整理与刮削",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = HomeMonoFont,
                                                fontWeight = FontWeight.Bold,
                                            ),
                                            color = tokens.accent,
                                        )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (current != null) Pager(page, more) { page = it }
    }
}
