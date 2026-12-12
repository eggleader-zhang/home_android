package com.eggleader.home.media

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

@Composable
internal fun Calendar(c: Cinema, refresh: Long) {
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
        Chips(listOf(false to "周历", true to "月历"), month) { month = it }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton({ shift(-1) }) { Icon(Icons.Rounded.ChevronLeft, "上一段日期") }
            TextButton({
                day = today
                filter = ""
            }) {
                Text("$start 至 $end")
            }
            IconButton({ shift(1) }) { Icon(Icons.Rounded.ChevronRight, "下一段日期") }
        }
        Detail("$zone · 点击日期范围回到今天。只有日期的剧集按原播出日展示。")
        Remote(
            c.app,
            "mobile/calendar?start=$start&end=$end&timezone=${query(zone)}&skip=${(page-1)*6}&limit=6",
            refresh,
        ) { data ->
            if (data.optBoolean("partial")) Detail("部分剧集待核实，稍后可以刷新。")
            val groups = data.rows().groupBy { it.text("date", "待定") }
            if (groups.isEmpty()) Detail("这组订阅在所选日期内暂无播出")
            else
                Chips(listOf("" to "全部日期") + groups.keys.map { it to it.takeLast(5) }, filter) {
                    filter = it
                }
            groups.forEach { (date, list) ->
                if (filter.isEmpty() || filter == date) {
                    Section(if (date == today.toString()) "今天 · $date" else date)
                    list.forEach { r ->
                        val state = r.text("status")
                        val download = r.optLong("download_id")
                        ActionLine(r.text("title"), r.text("key"), stateName(state)) {
                            when {
                                state == "playable" && c.video -> c.playPage(r)
                                download > 0 -> c.enterDownloads(download)
                                else -> c.openSubscription(r.getLong("id"))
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
            if (listing.rows().isEmpty()) Detail("没有观看记录。观看满 30 秒后会在这里显示。")
            else TextButton({ erase(null) }) { Text("清空本人记录") }
            for (row in listing.rows()) SurfaceCard(click = { c.playPage(row) }) {
                Section(row.text("title"), watchLabel(row))
                LinearProgressIndicator(
                    progress = {
                        (row.optLong("position").toFloat() /
                                row.optLong("duration").coerceAtLeast(1))
                            .coerceIn(0f, 1f)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row {
                    TextButton({ c.playPage(row) }) {
                        Text(if (row.optBoolean("completed")) "重新观看" else "继续观看")
                    }
                    if (!row.optBoolean("completed"))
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
                    TextButton({ erase(row) }) { Text("移除") }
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
    SurfaceCard {
        Headline(
            if (resume) "继续观看" else "最近入库",
            extra = {
                TextButton({
                    c.home()
                    c.tab = if (resume) "观看记录" else "媒体库"
                    show()
                }) {
                    Text("全部")
                }
            },
        )
        Remote(c.app, route, refresh) { data ->
            if (data.rows().isEmpty()) Detail(if (resume) "暂无可续看的版本" else "暂无入库记录")
            data.rows().take(3).forEach { row ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable {
                            c.home()
                            if (resume) c.playPage(row) else c.detail(row)
                            show()
                        }
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!resume)
                        Artwork(
                            c.app,
                            row.text("poster_path"),
                            Modifier.width(42.dp).aspectRatio(.67f),
                        )
                    else
                        Icon(
                            Icons.Rounded.PlayCircle,
                            "续看",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    Column(Modifier.weight(1f)) {
                        Text(row.text("title"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Detail(if (resume) watchLabel(row) else row.text("year"))
                    }
                }
            }
        }
    }
}
