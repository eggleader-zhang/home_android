package com.eggleader.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eggleader.home.data.*
import com.eggleader.home.model.*

fun Page.icon(): ImageVector =
    when (this) {
        Page.Home -> Icons.Rounded.Dashboard
        Page.Hub -> Icons.Rounded.Hub
        Page.Runs -> Icons.Rounded.Inventory2
        Page.Downloads -> Icons.Rounded.CloudDownload
        Page.Torrents -> Icons.Rounded.SwapVert
        Page.Films -> Icons.Rounded.Movie
        Page.Library -> Icons.Rounded.Subscriptions
        Page.Music -> Icons.Rounded.Headphones
        Page.Sites -> Icons.Rounded.Language
        Page.Settings -> Icons.Rounded.Person
        Page.Inbox -> Icons.Rounded.NotificationsNone
        Page.Members -> Icons.Rounded.Group
    }

@Composable
fun Caption(text: String, modifier: Modifier = Modifier, accent: Color = palette.onSurfaceVariant) {
    if (text.isNotBlank())
        Text(
            text,
            modifier,
            color = accent,
            style = MaterialTheme.typography.bodyMedium,
            lineHeight = 21.sp,
        )
}

@Composable
fun Title(text: String, sub: String = "") {
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Caption(sub)
    }
}

@Composable
fun Tag(text: String, color: Color = palette.primary) {
    Text(
        text,
        Modifier.clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = .11f))
            .padding(horizontal = 9.dp, vertical = 5.dp),
        color = color,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    onTap: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = MaterialTheme.shapes.large
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.surface)
            .border(1.dp, palette.outlineVariant, shape)
            .then(if (onTap == null) Modifier else Modifier.clickable(onClick = onTap))
            .padding(17.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
fun Line(
    title: String,
    note: String = "",
    icon: ImageVector? = null,
    status: String = "",
    tap: (() -> Unit)? = null,
) {
    Panel(onTap = tap) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (icon != null) Icon(icon, null, tint = palette.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    title.ifBlank { "未命名" },
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleMedium,
                )
                Caption(note)
            }
            if (status.isNotBlank()) Box(Modifier.widthIn(max = 106.dp)) { Tag(status) }
            if (tap != null)
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    null,
                    Modifier.size(18.dp),
                    tint = palette.onSurfaceVariant,
                )
        }
    }
}

@Composable
fun Blank(text: String = "暂无记录") {
    Box(Modifier.fillMaxWidth().padding(vertical = 30.dp), contentAlignment = Alignment.Center) {
        Caption(text)
    }
}

@Composable
fun Failure(text: String, retry: () -> Unit) {
    Panel {
        Caption(text, accent = palette.error)
        OutlinedButton(retry) { Text("重新加载") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Shell(ws: Workspace, mode: String, design: String, logout: () -> Unit) {
    val route by ws.screen.collectAsStateWithLifecycle()
    UpdatePrompt(ws.updater)
    HomeDialogs(ws)
    val cards by ws.repo.cards.layout.collectAsStateWithLifecycle()
    val network by ws.repo.paths.connection.collectAsStateWithLifecycle()
    var address by remember { mutableStateOf(false) }
    val cfg = LocalConfiguration.current
    val wide = cfg.screenWidthDp >= 600 && cfg.fontScale <= 1.25f
    if (address)
        AlertDialog(
            onDismissRequest = { address = false },
            title = { Text("当前连接") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(network.active)
                    Caption(network.note)
                    if (network.checked != 0L) Caption("最近检查 · " + stamp(network.checked))
                    Caption("登录、播放和写入始终使用登录地址。")
                }
            },
            confirmButton = {
                TextButton({
                    address = false
                    ws.go(Page.Settings)
                }) {
                    Text("连接设置")
                }
            },
            dismissButton = { TextButton({ address = false }) { Text("关闭") } },
        )
    val feed by ws.feed.collectAsStateWithLifecycle()
    val dashboard by ws.home.collectAsStateWithLifecycle()
    val offline by ws.repo.offline.collectAsStateWithLifecycle()
    val dialog by ws.dialog.collectAsStateWithLifecycle()
    val notice by ws.feedback.collectAsStateWithLifecycle()
    val pending by ws.pending.collectAsStateWithLifecycle()
    val writing by ws.writing.collectAsStateWithLifecycle()
    val player by ws.app.player.state.collectAsStateWithLifecycle()
    val tabs =
        (if (ws.repo.supports("media"))
                listOf(Page.Home, Page.Films, Page.Music, Page.Hub, Page.Settings)
            else listOf(Page.Home, Page.Hub, Page.Library, Page.Music, Page.Settings))
            .filter(ws.repo::maySee)
    val page = route.page
    val canWrite = !writing && feed.error.isBlank() && !feed.busy
    BackHandler(enabled = page != Page.Home) { ws.back() }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(notice) {
        if (notice.isNotEmpty()) {
            snackbar.showSnackbar(notice, duration = SnackbarDuration.Short)
            ws.feedback.value = ""
        }
    }
    dialog?.let { prompt ->
        AlertDialog(
            onDismissRequest = { ws.dialog.value = null },
            title = { Text(prompt.title) },
            text = { Text(prompt.description) },
            confirmButton = {
                TextButton({
                    ws.dialog.value = null
                    prompt.execute()
                }) {
                    Text(prompt.confirm)
                }
            },
            dismissButton = { TextButton({ ws.dialog.value = null }) { Text("取消") } },
        )
    }
    Scaffold(
        containerColor = palette.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Row(
                Modifier.fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (page == Page.Home) {
                    Text(
                        "EGG & Ping",
                        Modifier.weight(1f).padding(start = 4.dp),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton({ address = true }, contentPadding = PaddingValues(4.dp)) {
                        Text(
                            if (offline) "离线" else if (network.secondary) "备用" else "主站",
                            maxLines = 1,
                        )
                    }
                    IconButton({ ws.overview.editing.value = true }) {
                        Icon(Icons.Rounded.Tune, "编辑首页")
                    }
                } else {
                    IconButton(ws::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") }
                    Text(
                        when {
                            page == Page.Music && ws.studio.top != null -> ws.studio.top!!.name
                            page == Page.Films -> ws.cinema.current?.kind ?: page.label
                            route.id != null && page == Page.Library -> "追踪详情"
                            route.id != null && page == Page.Runs -> "入库详情"
                            else -> page.label
                        },
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
                if (page != Page.Home) Spacer(Modifier.weight(1f))
                if (page != Page.Inbox && ws.repo.mobile)
                    IconButton({ ws.go(Page.Inbox) }) { Icon(Page.Inbox.icon(), "收件箱") }
                IconButton({ if (page == Page.Hub) ws.repo.reconnect() else ws.load() }) {
                    Icon(Icons.Rounded.Refresh, "刷新")
                }
            }
        },
        bottomBar = {
            Column(Modifier.background(palette.surface)) {
                if (page != Page.Music && player.title.isNotBlank()) {
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { ws.go(Page.Music) }
                            .padding(start = 22.dp, end = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.GraphicEq, null, tint = palette.primary)
                        Text(
                            player.title,
                            Modifier.weight(1f).padding(start = 12.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        IconButton(ws.app.player::toggle) {
                            Icon(
                                if (player.playing) Icons.Rounded.Pause
                                else Icons.Rounded.PlayArrow,
                                "播放或暂停",
                            )
                        }
                    }
                }
                NavigationBar(containerColor = palette.surface, tonalElevation = 0.dp) {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = page == tab,
                            onClick = {
                                if (page == Page.Films && tab == page) ws.cinema.home()
                                if (page == Page.Music && tab == page) ws.studio.home()
                                ws.go(tab)
                            },
                            label = { Text(tab.label) },
                            icon = { Icon(tab.icon(), null) },
                            colors =
                                NavigationBarItemDefaults.colors(
                                    selectedIconColor = palette.primary,
                                    selectedTextColor = palette.primary,
                                    indicatorColor = palette.primaryContainer,
                                ),
                        )
                    }
                }
            }
        },
    ) { insets ->
        Box(
            Modifier.fillMaxSize().padding(insets).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            if (page == Page.Music && ws.repo.supports("music"))
                Box(Modifier.widthIn(max = 920.dp).fillMaxSize().padding(horizontal = 16.dp)) {
                    com.eggleader.home.music.MusicScreen(ws.studio)
                }
            else if (page == Page.Films)
                Column(Modifier.widthIn(max = 920.dp).fillMaxSize().padding(horizontal = 16.dp)) {
                    if (pending != null) OutlinedButton(ws::reconcile) { Text("有未确认的操作 · 核对状态") }
                    com.eggleader.home.media.CinemaScreen(ws.cinema)
                }
            else
                key(route.copy(query = "")) {
                    PullToRefreshBox(
                        isRefreshing = false,
                        onRefresh = { if (page == Page.Hub) ws.repo.reconnect() else ws.load() },
                        modifier = Modifier.widthIn(max = 920.dp).fillMaxSize(),
                    ) {
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            contentPadding =
                                PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 10.dp,
                                    bottom = 32.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (offline)
                                item { Caption("上次身份检查未连接，部分数据可能过期", accent = palette.tertiary) }
                            if (writing) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                            pending?.let { request ->
                                item {
                                    Panel {
                                        Text(
                                            "操作结果待核对",
                                            fontWeight = FontWeight.Bold,
                                            color = palette.tertiary,
                                        )
                                        Caption("${stamp(request.since)} 的操作可能已生效。核对只读取服务器状态。")
                                        OutlinedButton(ws::reconcile, enabled = !writing) {
                                            Text("核对状态")
                                        }
                                    }
                                }
                            }
                            if (page != Page.Home && feed.error.isNotBlank())
                                item { Failure(feed.error) { ws.load() } }
                            when (page) {
                                Page.Home -> overview(ws, dashboard, cards, wide, player)
                                Page.Hub -> item { HubContent(ws, writing) }
                                Page.Settings -> settings(ws, feed, mode, design, canWrite, logout)
                                Page.Music -> music(ws, route, feed, player)
                                else -> records(ws, route, feed, canWrite)
                            }
                            if (page != Page.Home && feed.busy)
                                item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                            if (feed.more && !feed.busy)
                                item {
                                    OutlinedButton(
                                        { ws.load(more = true) },
                                        Modifier.fillMaxWidth(),
                                    ) {
                                        Text("加载更多")
                                    }
                                }
                        }
                    }
                }
        }
    }
}

@Composable
fun Metrics(values: List<Metric>) {
    values.forEachIndexed { index, m ->
        if (index > 0) HorizontalDivider(color = palette.outlineVariant)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(m.name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Tag(
                m.value,
                if (m.value in listOf("需授权", "失败", "暂不可用", "余量偏低", "离线", "已达上限")) palette.tertiary
                else palette.primary,
            )
        }
        m.fraction?.let {
            LinearProgressIndicator({ it.coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
        }
        Caption(m.note)
    }
}

@Composable
private fun HubContent(ws: Workspace, writing: Boolean) {
    key(ws.repo) {
        val devices by ws.repo.devices.collectAsStateWithLifecycle()
        val usage by ws.repo.usage.collectAsStateWithLifecycle()
        val phase by ws.repo.currentPhase.collectAsStateWithLifecycle()
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Title("开发机", devices.note)
            devices.items?.let { Panel { if (it.isEmpty()) Caption("暂无设备") else Metrics(it) } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Title("订阅额度", usage.note) }
                if (ws.repo.account.can("HOME_HUB_CONTROL"))
                    OutlinedButton(ws::refreshHub, enabled = !writing) { Text("请求更新") }
            }
            if (phase.id.isNotBlank()) Caption("本次更新 · ${friendlyState(phase.state)}")
            usage.items?.let {
                if (it.isEmpty()) Blank("暂无 AI 订阅")
                else it.forEach { m -> Panel { Metrics(listOf(m)) } }
            }
        }
    }
}
