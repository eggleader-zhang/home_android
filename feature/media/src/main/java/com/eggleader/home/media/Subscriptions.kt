package com.eggleader.home.media

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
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
            val title = row.text("title")
            val tmdb = row.optLong("tmdb_id")
            val detail = MoviePage("作品详情", tmdb, type, title = title)
            val progress = subscriptionProgress(row)
            val candidates = row.rows("candidates")
            var sort by remember { mutableStateOf("默认") }
            val sortedCandidates =
                remember(candidates.map { it.toString() }, sort) {
                    sortCandidates(candidates, sort)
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
                // 订阅进度卡：紧凑四阶段指示器 + 分离的下载进度与个人目标进度条。
                HomeCard(accentBarColor = progressTone(tokens, progress.tone)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                progress.label,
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
                            text = stateName(row.text("status")).ifBlank { "状态未知" },
                            color = progressTone(tokens, progress.tone),
                            dot = true,
                            mono = true,
                        )
                    }
                    StageIndicator(progress.stage)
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
                    // 个人目标进度条。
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
                    Section("本轮候选", "确认前会读取种子文件并核对实际覆盖。")
                    if (candidates.isEmpty()) {
                        HomeCard {
                            Text(
                                "暂无可确认的资源",
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.textSecondary,
                            )
                            if (row.optBoolean("enabled"))
                                Text(
                                    "可点击「检查候选资源」重新检索，或稍后下拉刷新。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.textTertiary,
                                )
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
                            val seeders = candidateSeeders(r)
                            val size = candidateSize(r)
                            val promotion = candidatePromotion(r)
                            val meta =
                                listOf(
                                        r.strings("outside").joinToString("、").let {
                                            if (it.isBlank()) "检查实际覆盖" else "范围外 · $it"
                                        },
                                        seeders?.let { "做种 $it" }.orEmpty(),
                                        size?.let { bytes(it) }.orEmpty(),
                                        when {
                                            promotion == 0.0 -> "免费/促销"
                                            promotion != null -> "下载系数 %.1f".format(promotion)
                                            else -> ""
                                        },
                                    )
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · ")
                            HomeCard(
                                onClick = {
                                    c.open(
                                        detail.copy(
                                            kind = "核对下载",
                                            subscription = id,
                                            resource = r.getLong("resource_id"),
                                            run = r.getLong("run_id"),
                                            title = r.text("title"),
                                        )
                                    )
                                }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(
                                        Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            r.text("title", "未命名资源"),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = tokens.textPrimary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            meta,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = tokens.textSecondary,
                                        )
                                    }
                                    HomeBadge(text = "预检", color = tokens.accent, mono = true)
                                }
                            }
                        }
                    }
                }
            }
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
    val media = bundle.getJSONObject("media")
    val old = bundle.optJSONObject("existing")
    val base = old?.optJSONObject("rules") ?: c.preference ?: JSONObject()
    val sources =
        bundle.getJSONObject("sites").rows().filter {
            it.optBoolean("is_active") && it.optBoolean("enabled")
        }
    val plans = bundle.getJSONObject("targets")
    val series = p.type == "tv"
    val seasons = media.rows("seasons").map { it.optInt("season_number") }.filter { it in 1..99 }
    var selected by remember {
        mutableStateOf(old?.strings("seasons").orEmpty().mapNotNull { it.toIntOrNull() }.toSet())
    }
    var individual by remember { mutableStateOf(old?.optJSONObject("episode_scope") != null) }
    var episodes by remember { mutableStateOf(episodesOf(old ?: JSONObject())) }
    var sites by remember {
        mutableStateOf(
            base
                .strings("site_ids")
                .mapNotNull { it.toLongOrNull() }
                .toSet()
                .intersect(sources.map { it.getLong("id") }.toSet())
        )
    }
    var tracking by remember { mutableStateOf(old?.optBoolean("enabled") ?: false) }
    var auto by remember { mutableStateOf(old?.optBoolean("automatic") == true) }
    var target by remember { mutableLongStateOf(old?.optLong("target_id", -1) ?: -1L) }
    val plan = plans.rows().find { it.getLong("id") == target }
    val quality = base.optJSONObject("selection_overrides") ?: JSONObject()
    val limits = base.optJSONObject("limit_overrides") ?: JSONObject()
    var preferred by remember {
        mutableStateOf(quality.strings("resolutions").firstOrNull() ?: "1080p")
    }
    var strict by remember { mutableStateOf(quality.strings("resolutions").size == 1) }
    var free by remember { mutableStateOf(quality.optBoolean("free_only", true)) }
    var hdr by remember { mutableStateOf(quality.text("hdr", "any")) }
    var size by remember { mutableStateOf(quality.optInt("max_size_gb", 80).toString()) }
    var daily by remember { mutableStateOf(limits.optInt("max_downloads_per_day", 3).toString()) }
    var reserve by remember { mutableStateOf(limits.optInt("min_free_space_gb", 20).toString()) }
    var goal by remember { mutableStateOf(base.optJSONObject("goal")?.text("target") ?: "") }
    val scope = runCatching { validatedScope(selected, episodes, individual) }.getOrNull()
    val summary =
        if (!series) "电影"
        else if (individual && scope == null) "每季至少选一集，共不超过 500 集"
        else scopeLabel(json("seasons" to selected.sorted(), "episode_scope" to scope))
    val resolution = if (strict) "仅 $preferred" else "优先 $preferred"
    val canAuto = tracking && plan != null && plans.optBoolean("automatic")
    Stack {
        Section(p.title, if (old != null) "保存前请核对新旧范围和质量限制" else "默认手动确认下载")
        if (series)
            SurfaceCard {
                Section("追踪范围", summary)
                Chips(listOf(false to "按季", true to "逐集选择"), individual) { individual = it }
                if (!individual) Detail("不选季时将追踪全部正片季")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    seasons.forEach { n ->
                        FilterChip(
                            n in selected,
                            { selected = if (n in selected) selected - n else selected + n },
                            label = { Text("第 $n 季") },
                        )
                    }
                }
                if (individual) {
                    for (n in selected.sorted()) {
                        Text("第 $n 季 · 已选 ${episodes[n].orEmpty().size} 集")
                        Remote(c.app, "mobile/media/tv/${p.id}/seasons/$n") { data ->
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                data.rows("episodes").forEach { item ->
                                    val k = item.getInt("episode_number")
                                    val group = episodes[n].orEmpty()
                                    FilterChip(
                                        k in group,
                                        {
                                            episodes =
                                                episodes +
                                                    (n to if (k in group) group - k else group + k)
                                        },
                                        label = {
                                            Text("第 $k 集 · " + stateName(item.text("status")))
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        SurfaceCard {
            Section("站点与目标")
            if (sources.isEmpty()) Detail("没有可搜索的站点，请先在家庭服务中配置")
            sources.forEach { row ->
                val id = row.getLong("id")
                Toggle(row.text("name"), id in sites) { sites = if (it) sites + id else sites - id }
            }
            Toggle("开启追踪", tracking) {
                tracking = it
                if (!it) auto = false
            }
            Chips(
                listOf(-1L to "暂无目标") + plans.rows().map { it.getLong("id") to it.text("name") },
                target,
            ) {
                target = it
                if (it < 0) auto = false
            }
            Section("完成条件")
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
        }
        SurfaceCard {
            Section("质量与限制", resolution)
            Chips(listOf("1080p", "2160p", "720p").map { it to it }, preferred) { preferred = it }
            Toggle("必须满足所选分辨率", strict) { strict = it }
            Chips(listOf("any" to "不限 HDR", "require" to "必须 HDR", "exclude" to "排除 HDR"), hdr) {
                hdr = it
            }
            Numeric("单个资源上限 GB", size) { size = it }
            Toggle("仅免费资源", free) { free = it }
            Numeric("每日下载上限", daily) { daily = it }
            Numeric("剩余空间下限 GB", reserve) { reserve = it }
            Toggle("自动下载", auto, enabled = canAuto || auto) { auto = it }
            if (!canAuto) Detail("需要开启全局自动下载、追踪并选择入库方案")
        }
        val ready =
            (!tracking || sites.isNotEmpty()) &&
                (!individual || scope != null) &&
                (!auto || canAuto) &&
                (daily.toIntOrNull() ?: 0) in 1..30 &&
                (reserve.toIntOrNull() ?: -1) in 0..100000 &&
                (size.toIntOrNull() ?: 0) in 1..2048 &&
                (target == -1L || plan != null)
        val description =
            listOfNotNull(
                    old?.let { "原范围 · " + scopeLabel(it) },
                    "新范围 · $summary",
                    resolution +
                        " · HDR " +
                        mapOf("any" to "不限", "require" to "必须", "exclude" to "排除")[hdr],
                    "站点 · " +
                        sources
                            .filter { it.getLong("id") in sites }
                            .joinToString { it.text("name") }
                            .ifEmpty { "未选" },
                    "入库 · " + (plan?.text("name") ?: "暂无目标"),
                    "追踪" + if (tracking) "开启" else "关闭",
                    if (auto) "允许自动下载" else "手动确认下载",
                    (if (free) "仅免费" else "允许非免费") +
                        " · 单项 $size GB · 每日 $daily 项 · 保留 $reserve GB",
                )
                .joinToString("\n")
        Section("确认订阅", description)
        if (!ready) Detail("请核对选集、站点、目标与数值限制", true)
        Button(
            {
                c.ask("保存订阅", description, if (auto) "确认并开启自动下载" else "确认保存") {
                    val order =
                        if (strict) listOf(preferred)
                        else (listOf(preferred, "1080p", "2160p", "720p")).distinct()
                    val selection =
                        JSONObject(quality.toString())
                            .put("resolutions", org.json.JSONArray(order))
                            .put("free_only", free)
                            .put("hdr", hdr)
                            .put("max_size_gb", size.toInt())
                    val caps =
                        JSONObject(limits.toString())
                            .put("max_downloads_per_day", daily.toInt())
                            .put("min_free_space_gb", reserve.toInt())
                    val rules =
                        json(
                            "selection_overrides" to selection,
                            "site_ids" to sites.sorted(),
                            "seasons" to selected.sorted(),
                            "episode_scope" to scope,
                            "limit_overrides" to caps,
                            "automatic_download" to auto,
                            "tv_search_mode" to
                                (if (individual) "episodes"
                                else base.text("tv_search_mode", "episodes")),
                            "goal" to
                                if (goal.isEmpty()) null
                                else
                                    JSONObject(
                                            (base.optJSONObject("goal") ?: JSONObject()).toString()
                                        )
                                        .put("target", goal)
                                        .put("hdr", hdr)
                                        .put(
                                            "resolutions",
                                            org.json.JSONArray(
                                                if (strict) listOf(preferred)
                                                else emptyList<String>()
                                            ),
                                        ),
                        )
                    val body =
                        json(
                            "tmdb_id" to p.id,
                            "media_type" to p.type,
                            "rules" to rules,
                            "target_id" to plan?.getLong("id"),
                            "target_version" to plan?.text("version"),
                            "enabled" to tracking,
                            "expected_state" to old?.text("expected_state"),
                            "confirmed_episode_scope" to old?.optJSONObject("episode_scope"),
                        )
                    val id =
                        c.submit(
                            "subscription",
                            p.id,
                            "mobile/media/subscriptions" +
                                if (old != null) "/${p.subscription}" else "",
                            body,
                            if (old != null) "PUT" else "POST",
                        )
                    if (id != null) {
                        c.preference =
                            json(
                                "selection_overrides" to selection,
                                "limit_overrides" to caps,
                                "site_ids" to sites.toList(),
                            )
                        c.back()
                        c.openSubscription(id)
                        c.reload()
                    }
                }
            },
            enabled = ready,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("核对并保存")
        }
    }
}

@Composable
internal fun Numeric(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(
        value,
        { change(it.filter(Char::isDigit).take(6)) },
        singleLine = true,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions =
            androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
            ),
    )
}
