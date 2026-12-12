package com.eggleader.home.music

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

@Composable
internal fun Group(content: @Composable ColumnScope.() -> Unit) =
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )

@Composable
internal fun Step(page: Int, more: Boolean, select: (Int) -> Unit) {
    if (page > 0 || more)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton({ select(page - 1) }, enabled = page > 0) { Text("上一页") }
            Detail("第 ${page+1} 页")
            TextButton({ select(page + 1) }, enabled = more) { Text("下一页") }
        }
}

@Composable
fun MusicScreen(st: Studio) {
    val state by st.audio.state.collectAsStateWithLifecycle()
    val p = st.top
    BackHandler(enabled = st.full || p != null) { st.back() }
    if (st.full) PlayerSheet(st, state)
    MusicDialogs(st)
    val key = p ?: Shelf(st.tab)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (p == null)
            Chips(listOf("推荐", "曲库", "收藏", "歌单", "最近", "离线").map { it to it }, st.tab) {
                st.tab = it
            }
        if (st.busy || state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.error.isNotBlank()) FailureLine(state.error) { st.audio.toggle() }
        if (state.title.isNotBlank())
            SurfaceCard(click = { st.full = true }) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Artwork(st.api, state.song?.artwork.orEmpty(), Modifier.size(46.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            state.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.Bold,
                        )
                        Detail(
                            if (state.restored) "继续收听 · " + stampTime(state.position)
                            else state.artist
                        )
                    }
                    IconButton(st.audio::toggle) {
                        Icon(
                            if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            "播放或暂停",
                        )
                    }
                    IconButton({ st.open(Shelf("播放队列")) }) {
                        Icon(Icons.Rounded.QueueMusic, "查看队列")
                    }
                }
            }
        key(key) {
            LazyColumn(
                Modifier.fillMaxSize(),
                state = st.lists.getOrPut(key) { LazyListState() },
                contentPadding = PaddingValues(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (key.name) {
                    "推荐" -> {
                        item { Summary(st, "继续收听", "history?limit=3", "最近") }
                        item { Recent(st) }
                        item { Summary(st, "常听", "history?sort=frequent&limit=5", "最近") }
                        item { Summary(st, "我的收藏", "favorites?limit=5", "收藏") }
                        item { Playlists(st, compact = true) }
                    }
                    "离线" -> item { OfflineContent(st) }
                    "最近",
                    "收藏" -> item { Collection(st, key.name == "最近") }
                    "歌单" -> item { Playlists(st) }
                    "歌单详情" -> item { MixDetail(st, key) }
                    "曲库",
                    "音乐库",
                    "分类",
                    "艺术家",
                    "专辑" -> item { Catalog(st, key) }
                    "播放队列" -> {
                        item { Section("${state.queue.size} 首", "长按拖动手柄调整播放顺序") }
                        itemsIndexed(state.queue) { index, s ->
                            TrackRow(
                                st,
                                s,
                                { st.audio.jump(index) },
                                active = index == state.index,
                                extra = {
                                    Reorder(index, state.queue.size, st.audio::move)
                                    IconButton({ st.audio.remove(index) }) {
                                        Icon(Icons.Rounded.RemoveCircleOutline, "移出队列")
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Summary(st: Studio, label: String, suffix: String, tab: String) {
    Group {
        Headline(label, extra = { TextButton({ st.tab = tab }) { Text("全部") } })
        Remote(st.api, "mobile/music/$suffix", st.refresh) { r ->
            if (r.rows().isEmpty()) Detail(if (label == "继续收听") "还没有听歌记录，可从曲库选择歌曲" else "暂无内容")
            else Strip(st, r.rows())
        }
    }
}

@Composable
private fun Recent(st: Studio) {
    Group {
        Headline("最近添加", extra = { TextButton({ st.tab = "曲库" }) { Text("选择音乐库") } })
        Remote(st.api, "music/servers", st.refresh) { r ->
            val server = r.rows().firstOrNull()?.getLong("id")
            if (server == null) Detail("暂无可用的 Plex 音乐服务")
            else
                Remote(st.api, "music/servers/$server/libraries", st.refresh) { libs ->
                    val lib = libs.rows().firstOrNull()
                    if (lib == null) Detail("此服务暂无音乐库")
                    else {
                        Detail(lib.text("name"))
                        Remote(
                            st.api,
                            "music/servers/$server/libraries/${lib.getLong("id")}/items?kind=track&sort=recent&limit=8",
                            st.refresh,
                        ) {
                            Strip(st, it.rows())
                        }
                    }
                }
        }
    }
}

@Composable
private fun Strip(st: Studio, raw: List<JSONObject>) {
    val rows = raw.filter { it.optLong("server_id") > 0 && it.optLong("id") > 0 }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        itemsIndexed(rows) { i, r ->
            val song = r.song()
            Column(
                Modifier.width(126.dp).clickable { st.menu = song },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box {
                    Artwork(st.api, song.artwork, Modifier.size(126.dp), song.version)
                    FilledTonalIconButton(
                        {
                            st.audio.play(
                                rows.map { it.song() },
                                i,
                                if (r.optBoolean("done")) 0 else r.optLong("position"),
                            )
                        },
                        Modifier.align(Alignment.BottomEnd).padding(4.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, "播放" + song.title)
                    }
                }
                Text(
                    song.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    song.artist,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun Collection(st: Studio, history: Boolean) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    var sort by rememberSaveable { mutableStateOf("recent") }
    val url = "mobile/music/" + if (history) "history" else "favorites"
    Group {
        if (history)
            Chips(listOf("recent" to "最近播放", "frequent" to "常听"), sort) {
                sort = it
                page = 0
            }
        Remote(
            st.api,
            url + "?offset=${page*30}&limit=30" + if (history) "&sort=$sort" else "",
            st.refresh,
        ) { r ->
            if (history) {
                Toggle("保留近 90 天的收听记录", r.optBoolean("enabled")) {
                    st.run {
                        st.api.write("$url/settings", json("enabled" to it), "PUT")
                        st.reload()
                    }
                }
                TextButton({
                    st.ask("清空收听记录", "将删除本人所有设备同步的记录，收藏和歌单会保留。") {
                        st.run {
                            st.api.write(url, json(), "DELETE")
                            page = 0
                            st.reload()
                        }
                    }
                }) {
                    Text("清空记录")
                }
            }
            Songs(st, r.rows(), "单曲", history)
            Step(page, r.optBoolean("more")) { page = it }
        }
    }
}

@Composable
private fun Catalog(st: Studio, p: Shelf) {
    val server = p.server
    Group {
        if (p.title.isNotEmpty()) Section(p.title)
        if (p.name == "曲库" || p.name == "音乐库") {
            Remote(
                st.api,
                if (server == 0L) "music/servers" else "music/servers/$server/libraries",
                st.refresh,
            ) { r ->
                if (r.rows().isEmpty()) Detail("此处暂无音乐，请先检查 Plex 服务和音乐库授权")
                r.rows().forEach { entry ->
                    val id = entry.getLong("id")
                    val name = entry.text("name")
                    ActionLine(name, "", if (server == 0L) "音乐库" else "浏览") {
                        st.open(
                            if (server == 0L) Shelf("音乐库", id, title = name)
                            else Shelf("分类", server, id, title = name)
                        )
                    }
                }
            }
            return@Group
        }
        val root = p.name == "分类"
        var type by rememberSaveable {
            mutableStateOf(if (root) "album" else if (p.name == "艺术家") "album" else "track")
        }
        var sort by rememberSaveable { mutableStateOf("recent") }
        var text by rememberSaveable { mutableStateOf("") }
        var q by remember { mutableStateOf(text) }
        var page by rememberSaveable { mutableIntStateOf(0) }
        LaunchedEffect(text) {
            delay(300)
            if (text != q) {
                q = text
                page = 0
            }
        }
        if (root) {
            OutlinedTextField(
                text,
                { text = it.take(150) },
                Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("搜索当前音乐库") },
            )
            Chips(listOf("artist" to "艺术家", "album" to "专辑", "track" to "歌曲"), type) {
                type = it
                page = 0
            }
            Chips(listOf("title" to "名称", "year" to "年份", "recent" to "最近添加"), sort) {
                sort = it
                page = 0
            }
        }
        val path =
            if (root)
                "music/servers/$server/libraries/${p.library}/items?kind=$type&query=${query(q)}&sort=$sort"
            else "music/servers/$server/items/${p.id}/children?kind=$type"
        Remote(st.api, "$path&offset=${page*30}&limit=30", st.refresh) { data ->
            val rows = data.rows()
            if (type == "track") {
                if (p.name == "专辑" && (data.optBoolean("has_more") || page > 0)) {
                    TextButton({
                        st.run {
                            val all = mutableListOf<Song>()
                            var offset = 0
                            do {
                                val batch = st.api.read("$path&offset=$offset&limit=100")
                                all += batch.rows().map { it.song() }
                                offset += 100
                            } while (batch.optBoolean("has_more") && offset < 1000)
                            require(all.size < 1000)
                            st.preview =
                                st.audio.preview(all, "专辑 · " + p.title + " #$server/${p.id}")
                        }
                    }) {
                        Text("离线整张专辑")
                    }
                }
                rows.forEach { it.put("server_id", server) }
                Songs(
                    st,
                    if (!root)
                        rows.sortedWith(compareBy({ it.optInt("disc") }, { it.optInt("index") }))
                    else rows,
                    if (root) "单曲" else "专辑 · " + p.title + " #$server/${p.id}",
                )
            } else {
                if (rows.isEmpty()) Detail("未找到匹配结果")
                for (row in rows) {
                    val name = row.text("title")
                    val next = if (type == "artist") "艺术家" else "专辑"
                    SurfaceCard(
                        click = {
                            st.open(Shelf(next, server, p.library, row.text("id"), name, type))
                        }
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Artwork(st.api, row.text("cover_url"), Modifier.size(64.dp))
                            Column(Modifier.weight(1f)) {
                                Text(name, fontWeight = FontWeight.SemiBold)
                                Detail(
                                    listOf(
                                            row.text("artist").takeIf { it != name }.orEmpty(),
                                            row.text("year"),
                                        )
                                        .filter(String::isNotBlank)
                                        .joinToString(" · ")
                                )
                            }
                            Icon(Icons.Rounded.ChevronRight, "打开$next")
                        }
                    }
                }
            }
            Step(page, data.optBoolean("has_more")) { page = it }
        }
    }
}

@Composable
internal fun Songs(st: Studio, rows: List<JSONObject>, group: String, history: Boolean = false) {
    if (rows.isEmpty()) {
        Detail("还没有曲目")
        return
    }
    val tracks = rows.map { it.song() }
    var selected by remember(rows) { mutableStateOf(emptySet<Int>()) }
    val choices = if (selected.isEmpty()) tracks else tracks.filterIndexed { i, _ -> i in selected }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton({ st.audio.play(choices, 0) }) {
            Text(if (selected.isEmpty()) "播放本页" else "播放选中 ${selected.size} 首")
        }
        TextButton({ st.addTo = choices }) { Text("加入歌单") }
        if (st.api.supports("offline_music"))
            TextButton({ st.offline(choices, group) }) { Text("离线 ${choices.size} 首") }
    }
    for ((i, song) in tracks.withIndex()) {
        TrackRow(
            st,
            song,
            {
                st.audio.play(
                    tracks,
                    i,
                    if (history && !rows[i].optBoolean("done")) rows[i].optLong("position") else 0,
                )
            },
            note = if (history) "听过 ${rows[i].optInt("plays")} 次" else "",
            extra = {
                Checkbox(i in selected, { selected = if (it) selected + i else selected - i })
                More(st, song)
            },
        )
    }
}

@Composable
internal fun TrackRow(
    st: Studio,
    song: Song,
    play: () -> Unit,
    active: Boolean = false,
    note: String = "",
    extra: @Composable RowScope.() -> Unit = { More(st, song) },
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 70.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(52.dp).clickable { st.menu = song }) {
            Artwork(
                st.api,
                if (song.offline) "" else song.artwork,
                Modifier.fillMaxSize(),
                song.version,
            )
        }
        Column(
            Modifier.weight(1f)
                .clickable(onClick = play)
                .padding(horizontal = 10.dp, vertical = 10.dp)
        ) {
            Text(
                song.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = FontWeight.SemiBold,
                color =
                    if (active) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                listOf(song.artist, note.ifEmpty { stampTime(song.duration) })
                    .filter(String::isNotBlank)
                    .joinToString(" · "),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        extra()
    }
}

@Composable
internal fun More(st: Studio, song: Song) {
    IconButton({ st.menu = song }) { Icon(Icons.Rounded.MoreVert, "曲目操作") }
}

@Composable
internal fun Reorder(index: Int, count: Int, move: (Int, Int) -> Unit) {
    val row = with(LocalDensity.current) { 70.dp.toPx() }
    var delta by remember(index) { mutableFloatStateOf(0f) }
    var menu by remember { mutableStateOf(false) }
    val latest by rememberUpdatedState(move)
    Box {
        IconButton(
            { menu = true },
            Modifier.pointerInput(index, count) {
                detectDragGesturesAfterLongPress(
                    onDragCancel = { delta = 0f },
                    onDragEnd = {
                        val target =
                            (index + kotlin.math.round(delta / row).toInt()).coerceIn(0, count - 1)
                        delta = 0f
                        if (index != target) latest(index, target)
                    },
                ) { change, offset ->
                    change.consume()
                    delta += offset.y
                }
            },
        ) {
            Icon(
                Icons.Rounded.DragHandle,
                "调整顺序",
                tint =
                    if (delta != 0f) MaterialTheme.colorScheme.primary
                    else LocalContentColor.current,
            )
        }
        if (delta != 0f)
            Text(
                "第 ${(index+kotlin.math.round(delta/row).toInt()).coerceIn(0,count-1)+1} 首",
                style = MaterialTheme.typography.labelSmall,
            )
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(
                { Text("上移") },
                {
                    menu = false
                    move(index, index - 1)
                },
                enabled = index > 0,
            )
            DropdownMenuItem(
                { Text("下移") },
                {
                    menu = false
                    move(index, index + 1)
                },
                enabled = index < count - 1,
            )
        }
    }
}
