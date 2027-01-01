package com.eggleader.home.music

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

/** 离线音乐配额：与服务端及离线管理页保持一致。 */
internal const val OFFLINE_QUOTA_BYTES = 2L * 1024 * 1024 * 1024

@Composable
internal fun Group(content: @Composable ColumnScope.() -> Unit) =
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )

@Composable
internal fun Step(page: Int, more: Boolean, select: (Int) -> Unit) {
    val tokens = LocalHomeTokens.current
    if (page > 0 || more)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton({ select(page - 1) }, enabled = page > 0) { Text("上一页") }
            Text(
                "第 ${page+1} 页",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                color = tokens.textSecondary,
            )
            TextButton({ select(page + 1) }, enabled = more) { Text("下一页") }
        }
}

@Composable
fun MusicScreen(st: Studio) {
    val tokens = LocalHomeTokens.current
    val state by st.audio.state.collectAsStateWithLifecycle()
    val p = st.top
    BackHandler(enabled = st.full || p != null) { st.back() }
    if (st.full) PlayerSheet(st, state)
    MusicDialogs(st)
    if (st.enhanced) RefreshLibraryAccess(st)
    val section = if (st.enhanced) st.section else "我的音乐"
    val key = p ?: when {
        section != "我的音乐" -> Shelf(section)
        st.personal -> Shelf(st.tab)
        st.libraryAccess?.optBoolean("listen") == true -> Shelf("曲库")
        else -> Shelf("未授权音乐库")
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (p == null) {
            // 音乐中心顶层标题：Cyberpunk 等宽眉标 + Liquid Glass 柔和标题。
            HomePageHeader(
                eyebrow = "AUDIO / PLEX STUDIO",
                title = if (st.enhanced) "音乐库" else "音乐中心",
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                rightContent = {
                    HomeBadge(
                        text = if (state.playing) "播放中" else "待播放",
                        color = if (state.playing) tokens.success else tokens.textTertiary,
                        dot = state.playing,
                        mono = true,
                    )
                },
            )
            if (st.enhanced) {
                HomeSectionTabs(
                    items = librarySections,
                    selected = section,
                    label = { it },
                    onSelect = { st.section = it },
                    itemHorizontalPadding = 5.dp,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (section == "我的音乐" && st.personal) HomeSectionTabs(
                items = listOf("推荐", "曲库", "收藏", "歌单", "最近", "离线"),
                selected = st.tab,
                label = { it },
                onSelect = { st.tab = it },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (st.busy || state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.error.isNotBlank()) FailureLine(state.error) { st.audio.toggle() }
        key(key) {
            LazyColumn(
                Modifier.fillMaxSize(),
                state = st.lists.getOrPut(key) { LazyListState() },
                contentPadding = PaddingValues(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (key.name) {
                    in libraryScreens -> item { MusicLibraryPage(st, key) }
                    "推荐" -> {
                        item { MusicHero(st) }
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
                                        Icon(
                                            Icons.Rounded.RemoveCircleOutline,
                                            "移出队列",
                                            tint = tokens.textSecondary,
                                        )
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

/** Plex 音乐 Hero 卡片：曲库状态、离线配额进度与关键能力徽标。 */
@Composable
private fun MusicHero(st: Studio) {
    val tokens = LocalHomeTokens.current
    val cache by st.audio.cache.collectAsStateWithLifecycle()
    var serverLine by remember { mutableStateOf("正在读取 Plex 音乐服务状态…") }
    LaunchedEffect(st.refresh) {
        try {
            val servers = st.api.read("music/servers").rows()
            val first = servers.firstOrNull()
            val name = first?.text("name").orEmpty().trim()
            val status = first?.text("status").orEmpty().trim()
            serverLine =
                if (servers.isEmpty())
                    "尚未连接 Plex 音乐服务，请先在家庭服务中配置并授权。"
                else
                    listOf(
                            "当前曲库 · " + name.ifBlank { "Plex 音乐服务" },
                            status.ifBlank { "已连接" },
                            if (servers.size > 1) "${servers.size} 个服务" else "",
                        )
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 403/404 等接口不可用时优雅降级为待核对文案，不展示红屏报错卡。
            serverLine = "曲库状态待核对 · 接口暂不可用"
        }
    }
    val usedFraction =
        (cache.used.toFloat() / OFFLINE_QUOTA_BYTES.toFloat()).coerceIn(0f, 1f)
    val shape = RoundedCornerShape(if (tokens.isLiquid) 28.dp else tokens.cardRadius)
    Box(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(if (tokens.isLiquid) tokens.bgSurface else tokens.bgCard)
            .border(1.dp, tokens.border, shape)
            .then(
                if (!tokens.isLiquid) Modifier.cyberFocusFrame(tokens.accent, tokens.danger)
                else Modifier
            )
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        "PLEX MUSIC",
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont,
                                fontWeight = FontWeight.Bold,
                            ),
                        color = if (tokens.isLiquid) tokens.textTertiary else tokens.accent,
                    )
                    Text(
                        "家庭曲库",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                }
                HomeBadge(
                    text = if (cache.secure) "离线已加密" else "离线未启用",
                    color = if (cache.secure) tokens.success else tokens.warning,
                    dot = true,
                    mono = true,
                )
            }
            Text(
                serverLine,
                style = MaterialTheme.typography.bodyMedium,
                color =
                    if (
                        serverLine.startsWith("曲库状态待核对") ||
                            serverLine.startsWith("尚未连接")
                    )
                        tokens.warning
                    else tokens.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "离线曲库",
                    style =
                        MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textSecondary,
                )
                Text(
                    "已离线 ${cache.songs.size} 首 · ${bytes(cache.used)} / 2 GB",
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = HomeMonoFont,
                            fontWeight = FontWeight.Bold,
                        ),
                    color = tokens.accent,
                )
            }
            HomeProgressBar(
                progress = usedFraction,
                color = tokens.accent,
                modifier = Modifier.fillMaxWidth(),
                height = 6.dp,
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HomeBadge(
                    text = if (cache.wifi) "仅 Wi-Fi" else "允许移动数据",
                    color = if (cache.wifi) tokens.success else tokens.warning,
                    dot = true,
                    mono = true,
                )
                HomeBadge(
                    text = "Android Auto 就绪",
                    color = tokens.accent,
                    dot = true,
                    mono = true,
                )
                if (cache.secure) HomeBadge(text = "本机加密", color = tokens.purple, mono = true)
                if (cache.busy)
                    HomeBadge(text = "正在下载", color = tokens.warning, dot = true, mono = true)
            }
            if (cache.message.isNotBlank())
                Text(
                    cache.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                )
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton({ st.tab = "离线" }) { Text("管理离线", color = tokens.accent) }
                TextButton({ st.tab = "曲库" }) { Text("浏览曲库", color = tokens.accent) }
                TextButton({ st.tab = "最近" }) { Text("最近播放", color = tokens.accent) }
            }
        }
    }
}

@Composable
private fun Summary(st: Studio, label: String, suffix: String, tab: String) {
    val tokens = LocalHomeTokens.current
    Group {
        Headline(label, extra = { TextButton({ st.tab = tab }) { Text("全部", color = tokens.accent) } })
        Remote(st.api, "mobile/music/$suffix", st.refresh) { r ->
            if (r.rows().isEmpty()) Detail(if (label == "继续收听") "还没有听歌记录，可从曲库选择歌曲" else "暂无内容")
            else Strip(st, r.rows())
        }
    }
}

@Composable
private fun Recent(st: Studio) {
    val tokens = LocalHomeTokens.current
    Group {
        Headline("最近添加", extra = { TextButton({ st.tab = "曲库" }) { Text("选择音乐库", color = tokens.accent) } })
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
    val tokens = LocalHomeTokens.current
    val rows = raw.filter { it.optLong("server_id") > 0 && it.optLong("id") > 0 }
    if (rows.isEmpty()) {
        Detail("暂无内容")
        return
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        itemsIndexed(rows) { i, r ->
            val song = r.song()
            val done = r.optBoolean("done")
            val position = r.optLong("position")
            Box(Modifier.width(148.dp)) {
                HomeCard(
                    accentBarColor =
                        if (!done && position > 0) tokens.accent else tokens.border,
                    onClick = { st.menu = song },
                ) {
                    Box(Modifier.fillMaxWidth()) {
                        Artwork(
                            st.api,
                            song.artwork,
                            Modifier.fillMaxWidth().aspectRatio(1f),
                            song.version,
                        )
                        if (!done && position > 0)
                            HomeBadge(
                                text = "续播",
                                color = tokens.accent,
                                modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                                dot = true,
                                mono = true,
                            )
                        FilledTonalIconButton(
                            {
                                st.audio.play(
                                    rows.map { it.song() },
                                    i,
                                    if (done) 0 else position,
                                )
                            },
                            Modifier.align(Alignment.BottomEnd).padding(6.dp).size(36.dp),
                            colors =
                                IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = tokens.accent,
                                    contentColor = tokens.textOnAccent,
                                ),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, "播放" + song.title)
                        }
                    }
                    Text(
                        song.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textPrimary,
                    )
                    Text(
                        song.artist,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style =
                            MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                        color = tokens.textSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun Collection(st: Studio, history: Boolean) {
    val tokens = LocalHomeTokens.current
    var page by rememberSaveable { mutableIntStateOf(0) }
    var sort by rememberSaveable { mutableStateOf("recent") }
    val url = "mobile/music/" + if (history) "history" else "favorites"
    Group {
        if (history)
            HomeSectionTabs(
                items = listOf("recent", "frequent"),
                selected = sort,
                label = { if (it == "recent") "最近播放" else "常听" },
                onSelect = {
                    sort = it
                    page = 0
                },
                modifier = Modifier.fillMaxWidth(),
            )
        Remote(
            st.api,
            url + "?offset=${page*30}&limit=30" + if (history) "&sort=$sort" else "",
            st.refresh,
        ) { r ->
            if (history) {
                HomeCard {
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
                        Text("清空记录", color = tokens.danger)
                    }
                }
            }
            Songs(st, r.rows(), "单曲", history)
            Step(page, r.optBoolean("more")) { page = it }
        }
    }
}

// Plex offsets count raw records including those filtered by the server.
internal fun JSONObject.catalogNext(offset: Int, limit: Int): Int {
    require(offset in 0..1_000_000 && limit in 1..100)
    fun integer(key: String, fallback: Int): Int {
        if (!has(key)) return fallback
        return when (val raw = opt(key)) {
            is Int -> raw
            is Long -> Math.toIntExact(raw)
            else -> error("曲库分页位置无效")
        }
    }
    require(integer("offset", offset) == offset)
    val count = optJSONArray("items")?.length() ?: 0
    val more = optBoolean("has_more")
    val next = integer("next_offset", offset + limit)
    require(next in (offset + count)..(offset + limit))
    require(!more || (next > offset && next <= 1_000_000))
    if (has("next_offset") && !isNull("total")) {
        val total = integer("total", next)
        require(next <= total && (!more || next < total))
    }
    return next
}

@Composable
private fun Catalog(st: Studio, p: Shelf) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.controlRadius)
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
                    HomeCard(
                        accentBarColor = tokens.accent,
                        onClick = {
                            st.open(
                                if (server == 0L) Shelf("音乐库", id, title = name)
                                else Shelf("分类", server, id, title = name)
                            )
                        },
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
                                    name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = tokens.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Detail(entry.text("type").ifBlank { if (server == 0L) "音乐库" else "音乐服务" })
                            }
                            HomeBadge(
                                text = if (server == 0L) "音乐库" else "浏览",
                                color = tokens.accent,
                                mono = true,
                            )
                        }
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
        var offsets by rememberSaveable(p, type, sort, q) { mutableStateOf(listOf(0)) }
        val page = offsets.lastIndex
        LaunchedEffect(text) {
            delay(300)
            if (text != q) {
                q = text
            }
        }
        if (root) {
            OutlinedTextField(
                text,
                { text = it.take(150) },
                Modifier.fillMaxWidth(),
                singleLine = true,
                shape = shape,
                label = { Text("搜索当前音乐库") },
                colors =
                    OutlinedTextFieldDefaults.colors(
                        focusedTextColor = tokens.textPrimary,
                        unfocusedTextColor = tokens.textPrimary,
                        focusedContainerColor = tokens.bgInput,
                        unfocusedContainerColor = tokens.bgInput,
                        cursorColor = tokens.accent,
                        focusedBorderColor = tokens.accent,
                        unfocusedBorderColor = tokens.border,
                    ),
            )
            HomeSectionTabs(
                items = listOf("artist", "album", "track"),
                selected = type,
                label =
                    mapOf("artist" to "艺术家", "album" to "专辑", "track" to "歌曲")
                        .let { names -> { key: String -> names[key] ?: key } },
                onSelect = {
                    type = it
                },
                modifier = Modifier.fillMaxWidth(),
            )
            HomeSectionTabs(
                items = listOf("title", "year", "recent"),
                selected = sort,
                label =
                    mapOf("title" to "名称", "year" to "年份", "recent" to "最近添加")
                        .let { names -> { key: String -> names[key] ?: key } },
                onSelect = {
                    sort = it
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val path =
            if (root)
                "music/servers/$server/libraries/${p.library}/items?kind=$type&query=${query(q)}&sort=$sort"
            else "music/servers/$server/items/${p.id}/children?kind=$type"
        val currentOffset = offsets.last()
        Remote(st.api, "$path&offset=$currentOffset&limit=30", st.refresh) { data ->
            val position = runCatching { data.catalogNext(currentOffset, 30) }.getOrNull()
            if (position == null) {
                Detail("曲库分页异常，请刷新后重试")
                Step(page, false) {
                    if (it < page && offsets.lastIndex == page) offsets = offsets.dropLast(1)
                }
                return@Remote
            }
            val rows = data.rows()
            if (type == "track") {
                if (p.name == "专辑" && (data.optBoolean("has_more") || page > 0)) {
                    TextButton({
                        st.run {
                            val all = mutableListOf<Song>()
                            var offset = 0
                            do {
                                val batch = st.api.read("$path&offset=$offset&limit=100")
                                val next = batch.catalogNext(offset, 100)
                                all += batch.rows().map { it.song() }
                                if (!batch.optBoolean("has_more")) break
                                offset = next
                                require(offset < 1000)
                            } while (true)
                            require(all.isNotEmpty() && all.size < 1000)
                            st.preview =
                                st.audio.preview(all, "专辑 · " + p.title + " #$server/${p.id}")
                        }
                    }) {
                        Text("离线整张专辑", color = tokens.accent)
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
                    HomeCard(
                        accentBarColor = tokens.border,
                        onClick = {
                            st.open(Shelf(next, server, p.library, row.text("id"), name, type))
                        },
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Artwork(st.api, row.text("cover_url"), Modifier.size(64.dp))
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val meta =
                                    listOf(
                                            row.text("artist").takeIf { it != name }.orEmpty(),
                                            row.text("year"),
                                        )
                                        .filter(String::isNotBlank)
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
                            }
                            HomeBadge(text = next, color = tokens.accent, mono = true)
                            Icon(
                                Icons.Rounded.ChevronRight,
                                "打开$next",
                                tint = tokens.textSecondary,
                            )
                        }
                    }
                }
            }
            Step(page, data.optBoolean("has_more")) {
                if (offsets.lastIndex == page)
                    offsets = if (it < page) offsets.dropLast(1) else offsets + position
            }
        }
    }
}

@Composable
internal fun Songs(st: Studio, rows: List<JSONObject>, group: String, history: Boolean = false) {
    val tokens = LocalHomeTokens.current
    if (rows.isEmpty()) {
        Detail("还没有曲目")
        return
    }
    val tracks = rows.map { it.song() }
    var selected by remember(rows) { mutableStateOf(emptySet<Int>()) }
    val choices = if (selected.isEmpty()) tracks else tracks.filterIndexed { i, _ -> i in selected }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton({ st.audio.play(choices, 0) }) {
            Text(
                if (selected.isEmpty()) "播放本页" else "播放选中 ${selected.size} 首",
                color = tokens.accent,
                fontWeight = FontWeight.Bold,
            )
        }
        if (st.personal) TextButton({ st.addTo = choices }) { Text("加入歌单") }
        if (st.personal && st.api.supports("offline_music"))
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
    val tokens = LocalHomeTokens.current
    HomeCard(
        accentBarColor = if (active) tokens.accent else null,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(50.dp).clip(RoundedCornerShape(tokens.controlRadius)).clickable {
                    st.menu = song
                }
            ) {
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
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    song.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold,
                    color = if (active) tokens.accent else tokens.textPrimary,
                )
                Text(
                    listOf(song.artist, note.ifEmpty { stampTime(song.duration) })
                        .filter(String::isNotBlank)
                        .joinToString(" · "),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (active) tokens.accent.copy(alpha = 0.85f) else tokens.textSecondary,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                )
            }
            extra()
        }
    }
}

@Composable
internal fun More(st: Studio, song: Song) {
    val tokens = LocalHomeTokens.current
    IconButton({ st.menu = song }) {
        Icon(Icons.Rounded.MoreVert, "曲目操作", tint = tokens.textSecondary)
    }
}

@Composable
internal fun Reorder(index: Int, count: Int, move: (Int, Int) -> Unit) {
    val tokens = LocalHomeTokens.current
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
                    if (delta != 0f) tokens.accent
                    else tokens.textSecondary,
            )
        }
        if (delta != 0f)
            Text(
                "第 ${(index+kotlin.math.round(delta/row).toInt()).coerceIn(0,count-1)+1} 首",
                style =
                    MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                color = tokens.accent,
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
