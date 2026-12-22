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
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

/** 根据播出/入库状态返回对应的主题语义色。 */
private fun mediaStateColor(tokens: HomeTokens, state: String): Color =
    when (state) {
        "playable",
        "in_library",
        "completed",
        "imported" -> tokens.success
        "import_failed",
        "missing",
        "stalled" -> tokens.danger
        "awaiting_import",
        "indexed_pending",
        "upcoming",
        "future" -> tokens.warning
        "pending" -> tokens.accent
        else -> tokens.textTertiary
    }

@Composable
internal fun Calendar(c: Cinema, refresh: Long) {
    val tokens = LocalHomeTokens.current
    val today = LocalDate.now()
    var month by remember { mutableStateOf(false) }
    var day by remember { mutableStateOf(today) }
    val start =
        if (month) day.withDayOfMonth(1)
        else day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val end = if (month) day.withDayOfMonth(day.lengthOfMonth()) else start.plusDays(6)
    var page by remember(start, month) { mutableIntStateOf(1) }
    var filter by remember(start, month, page) { mutableStateOf("") }
    fun shift(n: Long) {
        day = if (month) day.plusMonths(n) else day.plusWeeks(n)
    }
    val zone = ZoneId.systemDefault().id
    Stack {
        HomeSectionTabs(
            items = listOf(false, true),
            selected = month,
            label = { if (it) "月历" else "周历" },
            onSelect = { month = it },
        )
        // 日期范围导航条：等宽日期与清晰的前后切换。
        HomeCard {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton({ shift(-1) }) {
                    Icon(Icons.Rounded.ChevronLeft, "上一段日期", tint = tokens.accent)
                }
                TextButton({
                    day = today
                    filter = ""
                }) {
                    Text(
                        "$start 至 $end",
                        style =
                            MaterialTheme.typography.labelMedium.copy(fontFamily = HomeMonoFont),
                        color = tokens.textPrimary,
                    )
                }
                IconButton({ shift(1) }) {
                    Icon(Icons.Rounded.ChevronRight, "下一段日期", tint = tokens.accent)
                }
            }
            Text(
                "$zone · 点击日期范围回到今天。只有日期的剧集按原播出日展示。",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                color = tokens.textTertiary,
            )
        }
        Remote(
            c.app,
            "mobile/calendar?start=$start&end=$end&timezone=${query(zone)}&skip=${(page-1)*6}&limit=6",
            refresh,
        ) { data ->
            if (data.optBoolean("partial")) Detail("部分剧集待核实，稍后可以刷新。")
            val groups = data.rows().groupBy { it.text("date", "待定") }
            if (groups.isEmpty()) {
                HomeCard(accentBarColor = tokens.border) {
                    Text(
                        "这组订阅在所选日期内暂无播出",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textSecondary,
                    )
                }
            } else
                HomeSectionTabs(
                    items = listOf("") + groups.keys.toList(),
                    selected = filter,
                    label = { if (it.isBlank()) "全部日期" else it.takeLast(5) },
                    onSelect = { filter = it },
                    modifier = Modifier.fillMaxWidth(),
                )
            groups.forEach { (date, list) ->
                if (filter.isEmpty() || filter == date) {
                    Section(if (date == today.toString()) "今天 · $date" else date)
                    list.forEach { r ->
                        val state = r.text("status")
                        val download = r.optLong("download_id")
                        val click = {
                            when {
                                state == "playable" && c.video -> c.playPage(r)
                                download > 0 -> c.enterDownloads(download)
                                else -> c.openSubscription(r.getLong("id"))
                            }
                        }
                        HomeCard(
                            accentBarColor = mediaStateColor(tokens, state),
                            onClick = click,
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
                                        r.text("title", "未命名"),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = tokens.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val key = r.text("key")
                                    if (key.isNotBlank())
                                        Text(
                                            key,
                                            style =
                                                MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = HomeMonoFont
                                                ),
                                            color = tokens.textSecondary,
                                        )
                                }
                                HomeBadge(
                                    text = stateName(state),
                                    color = mediaStateColor(tokens, state),
                                    dot = true,
                                    mono = true,
                                )
                            }
                        }
                    }
                }
            }
            if (data.optBoolean("more") || page > 1) Detail("每页最多显示六个订阅，翻页查看其他剧集")
            Pager(page, data.optBoolean("more")) { page = it }
        }
    }
}

internal fun episodeOf(r: JSONObject) =
    if (r.optInt("season") > 0) keyOf(r.getInt("season"), r.optInt("episode")) else ""

internal fun watchLabel(r: JSONObject) =
    listOf(
            episodeOf(r),
            r.text("server"),
            if (r.optBoolean("completed")) "已看完"
            else timeText(r.optLong("position")) + " / " + timeText(r.optLong("duration")),
        )
        .filter { it.isNotBlank() }
        .joinToString(" · ")

@Composable
internal fun History(c: Cinema, refresh: Long) {
    val tokens = LocalHomeTokens.current
    var page by remember { mutableIntStateOf(1) }
    val url = "mobile/playback/history"
    fun erase(item: JSONObject?) {
        c.ask(
            if (item == null) "清空我的观看记录" else "移除这条记录",
            (item?.text("title")?.plus("\n") ?: "") + "删除后其他设备也会同步移除，原有播放会话将失效。",
            "删除",
        ) {
            c.app.write(
                if (item == null) url else url + "/" + item.getString("id"),
                json(),
                "DELETE",
            )
            page = 1
            c.reload()
        }
    }
    Remote(c.app, "$url?skip=${(page-1)*30}&limit=30", refresh) { listing ->
        Stack {
            val rows = listing.rows()
            if (rows.isEmpty()) {
                HomeCard(accentBarColor = tokens.border) {
                    Text(
                        "没有观看记录",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.textPrimary,
                    )
                    Text(
                        "观看满 30 秒后会在这里显示，可继续播放或查看历史。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                }
            } else TextButton({ erase(null) }) { Text("清空本人记录", color = tokens.danger) }
            for (row in rows) {
                val completed = row.optBoolean("completed")
                val duration = row.optLong("duration").coerceAtLeast(1)
                val position = row.optLong("position")
                val progress = (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                HomeCard(
                    accentBarColor = if (completed) tokens.success else tokens.accent,
                    onClick = { c.playPage(row) },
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
                                row.text("title", "未命名"),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = tokens.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                watchLabel(row),
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.textSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        HomeBadge(
                            text = if (completed) "已看完" else "续播",
                            color = if (completed) tokens.success else tokens.accent,
                            dot = true,
                            mono = true,
                        )
                    }
                    HomeProgressBar(
                        progress = progress,
                        color = if (completed) tokens.success else tokens.accent,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton({ c.playPage(row) }) {
                            Text(if (completed) "重新观看" else "继续观看")
                        }
                        if (!completed)
                            TextButton({
                                c.ask("标记看完", row.text("title") + " · " + episodeOf(row), "标记看完") {
                                    val start = begin(c, row)
                                    if (start.optLong("revision") != row.optLong("revision"))
                                        c.notice("其他设备已更新位置，请重新核对")
                                    else {
                                        val duration = row.getLong("duration")
                                        c.app.write(
                                            "mobile/playback/progress/" + start.getString("id"),
                                            json(
                                                "sequence" to 1,
                                                "position" to duration,
                                                "duration" to duration,
                                                "revision" to start.getLong("revision"),
                                                "completed" to true,
                                            ),
                                            "PUT",
                                        )
                                    }
                                    c.reload()
                                }
                            }) {
                                Text("标记看完")
                            }
                        TextButton({ erase(row) }) { Text("移除", color = tokens.danger) }
                    }
                }
            }
            Pager(page, listing.optBoolean("more")) { page = it }
        }
    }
}

@Composable
fun MovieStrip(c: Cinema, resume: Boolean, refresh: Any, show: () -> Unit) {
    if (resume && !c.video || !resume && !c.library) return
    val route =
        if (resume) "mobile/playback/history?resume=true&limit=3"
        else "media-library/items?skip=0&limit=6"
    val tokens = LocalHomeTokens.current
    HomeCard(accentBarColor = if (resume) tokens.accent else tokens.warning) {
        Headline(
            if (resume) "继续观看" else "最近入库",
            extra = {
                TextButton({
                    c.home()
                    c.tab = if (resume) "观看记录" else "媒体库"
                    show()
                }) {
                    Text("全部", color = tokens.accent)
                }
            },
        )
        Remote(c.app, route, refresh) { data ->
            val rows = data.rows().take(6)
            if (rows.isEmpty()) {
                Text(
                    if (resume) "暂无可续看的版本" else "暂无入库记录",
                    color = tokens.textSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                // 横向海报卡片条：每张固定 118dp 宽，保持 0.68 的海报比例。
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    rows.forEach { row ->
                        PosterCard(c, row, resume) {
                            c.home()
                            if (resume) c.playPage(row) else c.detail(row)
                            show()
                        }
                    }
                }
            }
        }
    }
}

/** 首页海报卡片：顶部语义徽标、底部渐变压暗文字与续播进度条。 */
@Composable
private fun PosterCard(c: Cinema, row: JSONObject, resume: Boolean, onClick: () -> Unit) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.controlRadius)
    val duration = row.optLong("duration")
    val position = row.optLong("position")
    val progress =
        if (resume && duration > 0) (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        else 0f
    val meta =
        if (resume) {
            listOf(
                    episodeOf(row),
                    if (row.optBoolean("completed")) "已看完"
                    else timeText(position) + " / " + timeText(duration),
                )
                .filter { it.isNotBlank() }
                .joinToString(" · ")
        } else {
            row.text("year").ifBlank { row.text("date").take(4) }
        }
    Box(
        Modifier.width(118.dp)
            .aspectRatio(0.68f)
            .clip(shape)
            .border(1.dp, tokens.border, shape)
            .clickable(onClick = onClick)
    ) {
        Artwork(c.app, row.text("poster_path"), Modifier.fillMaxSize())
        HomeBadge(
            text = if (resume) "续播" else "新入库",
            color = if (resume) tokens.accent else tokens.warning,
            modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
            dot = true,
            mono = true,
        )
        Column(
            Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.Transparent,
                            tokens.bgApp.copy(alpha = 0.72f),
                            tokens.bgApp.copy(alpha = 0.96f),
                        )
                    )
                )
                .padding(start = 8.dp, end = 8.dp, top = 26.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                row.text("title", "未命名"),
                color = tokens.textPrimary,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (meta.isNotBlank())
                Text(
                    meta,
                    color = tokens.textSecondary,
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = HomeMonoFont,
                        ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            if (resume)
                HomeProgressBar(
                    progress = progress,
                    color = tokens.accent,
                    modifier = Modifier.fillMaxWidth(),
                    height = 3.dp,
                )
        }
    }
}
