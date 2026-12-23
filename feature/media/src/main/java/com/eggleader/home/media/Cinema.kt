package com.eggleader.home.media

import androidx.activity.compose.BackHandler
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

data class MoviePage(
    val kind: String,
    val id: Long = 0,
    val type: String = "movie",
    val season: Int = 0,
    val episode: Int = 0,
    val title: String = "",
    val subscription: Long = 0,
    val resource: Long = 0,
    val run: Long = 0,
    val version: String = "",
    val pickMode: Boolean = false,
    val allowRuleOverride: Boolean = false,
)

data class Decision(
    val title: String,
    val info: String,
    val button: String,
    val perform: () -> Unit,
)

class Cinema(
    val app: Family,
    private val scope: CoroutineScope,
    val notice: (String) -> Unit,
    val verify: () -> Unit,
    val pauseMusic: () -> Unit,
    val tracking: (Long) -> Unit,
    val workflow: (Long) -> Unit,
) {
    val discovery = app.can("MEDIA_DISCOVERY_READ")
    val library = app.can("MEDIA_LIBRARY_READ")
    val video = app.can("SERVER_READ") && app.supports("video")
    val site = app.can("SITE_READ")
    val download = app.can("DOWNLOAD_CONTROL") && site && app.supports("media")
    val subscribe = download && app.can("MEDIA_SUBSCRIPTION_CONTROL")

    val tabs = buildList {
        if (discovery) add("发现")
        if (library) add("媒体库")
        if (discovery) add("追踪")
        if (discovery && app.supports("calendar")) add("日历")
        if (video) add("观看记录")
    }
    var tab by mutableStateOf(tabs.firstOrNull().orEmpty())
    var type by mutableStateOf("movie")
    var text by mutableStateOf("")
    var category by mutableStateOf("week")
    var year by mutableStateOf("")
    var genre by mutableIntStateOf(0)
    var stack = mutableStateListOf<MoviePage>()
    val current
        get() = stack.lastOrNull()

    val refresh = MutableStateFlow(0L)
    val sending = MutableStateFlow(false)
    var decision by mutableStateOf<Decision?>(null)
    val lists = mutableMapOf<String, LazyListState>()
    val searches = mutableStateMapOf<String, Int>()
    var playback by mutableStateOf<Screening?>(null)

    fun background(run: suspend () -> Unit) {
        scope.launch { run() }
    }

    var meteredAllowed = false
    var preference: JSONObject? = null

    fun open(p: MoviePage) {
        if (current != p) stack.add(p)
    }

    /** 用新页面替换栈顶页面，供媒体库详情不可用时平滑降级到作品详情。 */
    fun replace(p: MoviePage) {
        if (stack.isNotEmpty()) stack[stack.lastIndex] = p else stack.add(p)
    }

    fun home() {
        stack.clear()
        decision = null
    }

    fun back() {
        if (playback != null) playback = null
        else if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
    }

    fun reload() {
        refresh.update { it + 1 }
    }

    fun ask(title: String, detail: String, button: String, run: suspend () -> Unit) {
        if (!sending.value) decision = Decision(title, detail, button) { execute(run) }
    }

    fun execute(run: suspend () -> Unit) {
        if (!sending.compareAndSet(false, true)) return
        scope.launch {
            try {
                run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(e.friendly())
            } finally {
                sending.value = false
            }
        }
    }

    suspend fun submit(
        kind: String,
        id: Long,
        path: String,
        body: JSONObject = json(),
        verb: String = "POST",
    ): Long? {
        return when (val result = app.command(kind, id, path, body, verb)) {
            is Change.Applied -> result.value.getLong("resource_id")
            is Change.Rejected -> {
                notice(result.reason)
                null
            }
            is Change.Uncertain -> {
                notice("结果待核对，未重复发送")
                verify()
                null
            }
        }
    }

    fun detail(raw: JSONObject) {
        val kind = raw.text("media_type", type)
        val id = raw.optLong("tmdb_id")
        if (id <= 0 || kind !in listOf("tv", "movie")) {
            notice("缺少可靠的作品编号")
            return
        }
        open(MoviePage("作品详情", id, kind, title = raw.text("title")))
    }

    fun playPage(raw: JSONObject) {
        open(
            MoviePage(
                "播放版本",
                raw.optLong("tmdb_id"),
                raw.text("media_type", "tv"),
                raw.optInt("season"),
                raw.optInt("episode"),
                raw.text("title"),
                version = raw.text("version"),
            )
        )
    }

    fun openSubscription(id: Long, pickMode: Boolean = false) {
        open(MoviePage("订阅详情", subscription = id, pickMode = pickMode))
    }

    fun enterDownloads(id: Long = 0) {
        open(MoviePage("下载与入库", id = id))
    }
}

@Composable
fun CinemaScreen(c: Cinema) {
    val tokens = LocalHomeTokens.current
    val p = c.current
    val refresh by c.refresh.collectAsStateWithLifecycle()
    val sending by c.sending.collectAsStateWithLifecycle()
    BackHandler(enabled = p != null) { c.back() }
    c.decision?.let { d ->
        Confirm(
            d.title,
            d.info,
            d.button,
            { c.decision = null },
            {
                c.decision = null
                d.perform()
            },
        )
    }
    c.playback?.let { VideoScreen(c, it) }
    val key = p?.toString() ?: c.tab
    val state = c.lists.getOrPut(key) { LazyListState() }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (p == null) {
            // 顶层标题与快捷入口：Cyberpunk 展示等宽眉标，Liquid Glass 展示柔和标题。
            HomePageHeader(
                eyebrow = "MEDIA / DISCOVERY",
                title = "媒体中心",
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                rightContent = {
                    if (c.discovery) {
                        val badgeShape = RoundedCornerShape(tokens.controlRadius)
                        Box(
                            Modifier.clip(badgeShape).clickable { c.enterDownloads() }
                        ) {
                            HomeBadge(
                                text = "下载与入库",
                                color = tokens.accent,
                                dot = true,
                                mono = true,
                            )
                        }
                    }
                },
            )
            // 根页视角切换：发现 / 媒体库 / 追踪 / 日历 / 观看记录。
            HomeSectionTabs(
                items = c.tabs,
                selected = c.tab,
                label = { it },
                onSelect = { c.tab = it },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        key(key) {
            LazyColumn(
                Modifier.fillMaxSize(),
                state = state,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 36.dp),
            ) {
                when (p?.kind) {
                    null ->
                        when (c.tab) {
                            "日历" -> item { Calendar(c, refresh) }
                            "观看记录" -> item { History(c, refresh) }
                            "媒体库" -> item { MediaLibrarySimple(c, refresh) }
                            else -> item { Browse(c, refresh) }
                        }
                    "作品详情" -> item { MovieDetail(c, p, refresh) }
                    "媒体库详情" -> item { MediaLibraryDetail(c, p, refresh) }
                    "订阅详情" -> item { Subscription(c, p, refresh) }
                    "订阅设置" -> item { SubscriptionForm(c, p, refresh) }
                    "搜索站点" -> item { SiteSearch(c, p, refresh) }
                    "核对下载" -> item { DownloadPreview(c, p, refresh) }
                    "下载与入库" -> item { Downloads(c, p, refresh) }
                    "播放版本" -> item { Versions(c, p, refresh) }
                }
            }
        }
    }
}

/**
 * 沉浸式作品头图：大幅海报作底、左侧小海报、标题/年份/评分与自定义徽标。
 * Cyberpunk 自动带玫粉角标焦点框，Liquid Glass 自动圆角玻璃边框。
 */
@Composable
internal fun MediaHeroHeader(
    app: Family,
    posterPath: String,
    title: String,
    subtitle: String = "",
    meta: String = "",
    footer: @Composable ColumnScope.() -> Unit = {},
) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(if (tokens.isLiquid) tokens.cardRadius else 0.dp)
    Box(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(tokens.bgCard)
            .border(1.dp, tokens.border, shape)
            .then(
                if (!tokens.isLiquid) Modifier.cyberFocusFrame(tokens.accent, tokens.danger)
                else Modifier
            )
    ) {
        Box(Modifier.fillMaxWidth().height(232.dp)) {
            Artwork(app, posterPath, Modifier.fillMaxSize())
            Box(
                Modifier.matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                tokens.bgApp.copy(alpha = 0.28f),
                                tokens.bgCard.copy(alpha = 0.90f),
                                tokens.bgCard,
                            )
                        )
                    )
            )
            Row(
                Modifier.align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Artwork(
                    app,
                    posterPath,
                    Modifier.width(92.dp).aspectRatio(0.68f),
                )
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        title.ifBlank { "未命名作品" },
                        color = tokens.textPrimary,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitle.isNotBlank())
                        Text(
                            subtitle,
                            color = tokens.textSecondary,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    if (meta.isNotBlank())
                        Text(
                            meta,
                            color = tokens.textSecondary,
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = HomeMonoFont
                                ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    footer()
                }
            }
        }
    }
}

@Composable
internal fun Stack(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
private fun Browse(c: Cinema, refresh: Long) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.controlRadius)
    var queryText by remember { mutableStateOf(c.text.trim()) }
    val type = c.type
    LaunchedEffect(c.text) {
        delay(300)
        if (queryText != c.text.trim()) {
            queryText = c.text.trim()
            c.searches.clear()
        }
    }
    Stack {
        // 搜索框跟随主题令牌：背景 bgInput、边框 border/accent 与主题圆角。
        OutlinedTextField(
            c.text,
            { c.text = it.take(128) },
            Modifier.fillMaxWidth(),
            singleLine = true,
            shape = shape,
            leadingIcon = {
                Icon(Icons.Rounded.Search, null, tint = tokens.textSecondary)
            },
            placeholder = { Text("查询片名、媒体库与订阅", color = tokens.textTertiary) },
            trailingIcon = {
                if (c.text.isNotBlank())
                    IconButton({ c.text = "" }) {
                        Icon(Icons.Rounded.Clear, "清空搜索", tint = tokens.textSecondary)
                    }
            },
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
        // 电影 / 剧集切换条统一使用主题分段导航。
        HomeSectionTabs(
            items = listOf("movie", "tv"),
            selected = type,
            label = { if (it == "movie") "电影" else "剧集" },
            onSelect = {
                c.type = it
                c.genre = 0
                c.searches.clear()
            },
        )
        if (queryText.isEmpty() && c.tab == "发现") {
            HomeSectionTabs(
                items = listOf("week", "day", "popular", "top_rated", "upcoming"),
                selected = c.category,
                label =
                    mapOf(
                            "week" to "本周热门",
                            "day" to "今日热门",
                            "popular" to "热门",
                            "top_rated" to "高分",
                            "upcoming" to "即将上映",
                        )
                        .let { names -> { key: String -> names[key] ?: key } },
                onSelect = {
                    c.category = it
                    c.searches.clear()
                },
            )
            var filters by remember { mutableStateOf(false) }
            TextButton({ filters = !filters }) {
                Text(
                    "年份与类型" + if (c.genre > 0 || c.year.length == 4) " · 已筛选" else "",
                    color = tokens.accent,
                )
            }
            if (filters) {
                OutlinedTextField(
                    c.year,
                    {
                        c.year = it.filter(Char::isDigit).take(4)
                        c.searches.clear()
                    },
                    shape = shape,
                    label = { Text("上映年份") },
                    singleLine = true,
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
                Remote(c.app, "media-discovery/genres?media_type=$type", refresh) { g ->
                    val genres = g.rows().map { it.optInt("id") to it.text("name") }
                    val names = genres.toMap()
                    HomeSectionTabs(
                        items = listOf(0) + genres.map { it.first },
                        selected = c.genre,
                        label = { if (it == 0) "全部类型" else names[it] ?: "类型" },
                        onSelect = {
                            c.genre = it
                            c.searches.clear()
                        },
                    )
                }
            }
        }
        val sources =
            if (queryText.isEmpty()) listOf(c.tab)
            else c.tabs.filter { it in listOf("发现", "媒体库", "追踪") }
        val results =
            remember(queryText, type, c.category, c.year, c.genre, c.tab) {
                mutableStateMapOf<String, JSONObject>()
            }
        val failures = remember(results) { mutableStateMapOf<String, String>() }
        val retry = remember(results) { mutableStateMapOf<String, Int>() }
        for (src in sources) {
            val page = c.searches[src] ?: 1
            val q = query(queryText)
            val url =
                when (src) {
                    "媒体库" ->
                        "media-library/items?media_type=$type&search=$q&skip=${(page-1)*18}&limit=18"
                    "追踪" ->
                        "mobile/media/subscriptions?media_type=$type&q=$q&skip=${(page-1)*18}&limit=18"
                    else ->
                        "media-discovery/browse?media_type=$type&query=$q&category=${c.category}&page=$page" +
                            (if (c.year.length == 4 && queryText.isEmpty()) "&year=${c.year}"
                            else "") +
                            (if (c.genre > 0 && queryText.isEmpty()) "&genre=${c.genre}" else "")
                }
            LaunchedEffect(url, c.tab, c.category, c.genre, c.year, refresh, retry[src]) {
                failures.remove(src)
                results.remove(src)
                try {
                    val response = c.app.read(url)
                    ensureActive()
                    results[src] = response
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures[src] = e.friendly()
                }
            }
        }
        val seen = mutableSetOf<String>()
        val known = sources.flatMap { src -> results[src]?.rows().orEmpty().map { src to it } }
        for (source in sources) {
            val page = c.searches[source] ?: 1
            val data = results[source]
            val rows =
                data?.rows().orEmpty().filter {
                    it.optLong("tmdb_id") <= 0 || seen.add(movieId(it, type))
                }
            Section(
                if (source == "追踪") "我的订阅"
                else if (source == "发现") "TMDB · " + (if (type == "tv") "剧集" else "电影") else source
            )
            val error = failures[source]
            if (error != null) FailureLine(error) { retry[source] = (retry[source] ?: 0) + 1 }
            else if (data == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else {
                if (rows.isEmpty()) Detail(if (data.rows().isEmpty()) "本页暂无匹配" else "相同作品已合并到上方结果")
                if (source == "追踪")
                    rows.forEach { r ->
                        ActionLine(
                            r.text("title"),
                            scopeLabel(r),
                            friendlyState(r.text("status")),
                        ) {
                            c.openSubscription(r.getLong("id"))
                        }
                    }
                else MovieGrid(c, rows, known)
                val more =
                    data.optBoolean("more") ||
                        data.optInt("total_pages") > page ||
                        data.optInt("total") > page * 18
                Pager(page, more) { c.searches[source] = it }
            }
        }
        if (queryText.isNotBlank() && c.site && c.discovery)
            OutlinedButton(
                { c.open(MoviePage("搜索站点", type = type, title = queryText)) },
                Modifier.fillMaxWidth(),
                shape = shape,
            ) {
                Text("选择站点搜资源")
            }
    }
}

internal fun movieId(r: JSONObject, type: String) =
    r.text("media_type", type) + "/" + r.optLong("tmdb_id")

internal fun rating(r: JSONObject): String {
    val v = r.optDouble("rating", r.optDouble("vote_average", 0.0))
    return if (v > 0) "TMDB %.1f".format(v) else ""
}

@Composable
internal fun Pager(page: Int, more: Boolean, set: (Int) -> Unit) {
    val tokens = LocalHomeTokens.current
    if (page > 1 || more)
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton({ set(page - 1) }, enabled = page > 1) { Text("上一页") }
            Text(
                "第 $page 页",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                color = tokens.textSecondary,
            )
            TextButton({ set(page + 1) }, enabled = more) { Text("下一页") }
        }
}

@Composable
private fun MovieGrid(c: Cinema, rows: List<JSONObject>, known: List<Pair<String, JSONObject>>) {
    val tokens = LocalHomeTokens.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val count = (maxWidth.value / 112).toInt().coerceIn(2, 6)
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            rows.chunked(count).forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    line.forEach { movie ->
                        val sources =
                            known
                                .filter { movieId(it.second, c.type) == movieId(movie, c.type) }
                                .map { it.first }
                        val shape =
                            RoundedCornerShape(if (tokens.isLiquid) tokens.cardRadius else 0.dp)
                        Box(
                            Modifier.weight(1f)
                                .clip(shape)
                                .background(tokens.bgCard)
                                .border(
                                    1.dp,
                                    if (tokens.isLiquid) tokens.borderLight else tokens.border,
                                    shape,
                                )
                                .clickable { c.detail(movie) }
                        ) {
                            Box(Modifier.fillMaxWidth().aspectRatio(0.68f)) {
                                Artwork(
                                    c.app,
                                    movie.text("poster_path"),
                                    Modifier.fillMaxSize(),
                                )
                                val mark =
                                    if ("媒体库" in sources) "在库"
                                    else if (movie.optBoolean("subscribed") || "追踪" in sources)
                                        "已订阅"
                                    else ""
                                if (mark.isNotBlank())
                                    HomeBadge(
                                        text = mark,
                                        color =
                                            if (mark == "在库") tokens.success else tokens.accent,
                                        modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                                        dot = true,
                                        mono = true,
                                    )
                                // 底部暗角渐变：承载标题、年份与评分，保证海报上的可读性。
                                Column(
                                    Modifier.align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(
                                                    Color.Transparent,
                                                    tokens.bgApp.copy(alpha = 0.70f),
                                                    tokens.bgApp.copy(alpha = 0.96f),
                                                )
                                            )
                                        )
                                        .padding(
                                            start = 8.dp,
                                            end = 8.dp,
                                            top = 28.dp,
                                            bottom = 8.dp,
                                        ),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        movie.text("title", "未命名"),
                                        color = tokens.textPrimary,
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val meta =
                                        listOf(
                                                movie
                                                    .text("date", movie.text("release_date"))
                                                    .take(4),
                                                rating(movie),
                                            )
                                            .filter { it.isNotBlank() }
                                            .joinToString(" · ")
                                    if (meta.isNotBlank())
                                        Text(
                                            meta,
                                            color = tokens.textSecondary,
                                            style =
                                                MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = HomeMonoFont
                                                ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                }
                            }
                        }
                    }
                    repeat(count - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
