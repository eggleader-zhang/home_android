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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eggleader.home.data.*
import com.eggleader.home.designsystem.*
import com.eggleader.home.model.*
import com.eggleader.home.music.Shelf

/** 方案 A 底栏 / 侧栏入口：page 为 null 表示「更多」。 */
private data class ShellTab(val page: Page?, val label: String, val icon: ImageVector)

/** 更多功能分组定义。 */
private data class MoreGroup(
    val eyebrow: String,
    val title: String,
    val pages: List<Page>,
    val empty: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Shell(ws: Workspace, mode: String, design: String, logout: () -> Unit) {
    val route by ws.screen.collectAsStateWithLifecycle()
    UpdatePrompt(ws.updater)
    HomeDialogs(ws)
    val cards by ws.repo.cards.layout.collectAsStateWithLifecycle()
    val network by ws.repo.paths.connection.collectAsStateWithLifecycle()
    var address by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    val cfg = LocalConfiguration.current
    val density = LocalDensity.current
    val windowWidth = LocalWindowInfo.current.containerSize.width
    val wide = with(density) { windowWidth.toDp() >= 600.dp } && cfg.fontScale <= 1.25f
    val tokens = LocalHomeTokens.current
    val page = route.page
    // 外部跳转（如系统通知）切换页面时自动退出「更多」视图。
    LaunchedEffect(page) { if (showMore) showMore = false }
    if (address)
        AlertDialog(
            onDismissRequest = { address = false },
            containerColor = tokens.bgDialog,
            shape = RoundedCornerShape(tokens.cardRadius),
            title = { Text("当前连接") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(network.active, color = tokens.textPrimary)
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
    // 方案 A 固定主入口：看板 / 媒体 / 音乐 / AI 中枢 / 更多，按 RBAC 自动过滤。
    val mainNames =
        mapOf(
            Page.Home to "看板",
            Page.Films to "媒体",
            Page.Music to "音乐",
            Page.Hub to "AI 中枢",
        )
    val mainPages = listOf(Page.Home, Page.Films, Page.Music, Page.Hub).filter(ws.repo::maySee)
    val tabs =
        mainPages.map { ShellTab(it, mainNames[it] ?: it.label, it.icon()) } +
            ShellTab(null, "更多", Icons.Rounded.Apps)
    val moreSelected = showMore || page !in mainPages
    val canWrite = !writing && feed.error.isBlank() && !feed.busy
    val inboxUnread =
        (dashboard.snapshot?.data?.count ?: 0) > 0 || feed.messages.any { !it.read }
    val title =
        when {
            showMore -> "更多功能与个人中心"
            page == Page.Music && ws.studio.top != null -> ws.studio.top!!.name
            page == Page.Films -> ws.cinema.current?.kind ?: page.label
            route.id != null && page == Page.Library -> "追踪详情"
            route.id != null && page == Page.Runs -> "入库详情"
            else -> page.label
        }
    val selectTab: (ShellTab) -> Unit = { tab ->
        val target = tab.page
        if (target == null) {
            showMore = true
        } else {
            showMore = false
            if (page == Page.Films && target == Page.Films) ws.cinema.home()
            if (page == Page.Music && target == Page.Music) ws.studio.home()
            ws.go(target)
        }
    }
    BackHandler(enabled = showMore || page != Page.Home) {
        if (showMore) showMore = false else ws.back()
    }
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
            containerColor = tokens.bgDialog,
            shape = RoundedCornerShape(tokens.cardRadius),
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
    val maxWidth = if (wide) 1040.dp else 920.dp
    // 页面正文（居中限宽），在宽屏与窄屏布局中复用。
    val content: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            when {
                showMore ->
                    MoreScreen(
                        ws = ws,
                        mode = mode,
                        design = design,
                        onNavigate = { target ->
                            showMore = false
                            ws.go(target)
                        },
                        modifier = Modifier.widthIn(max = maxWidth).fillMaxSize(),
                    )
                page == Page.Music && ws.repo.supports("music") ->
                    Column(
                        Modifier.widthIn(max = maxWidth)
                            .fillMaxSize()
                            .padding(horizontal = 16.dp)
                    ) {
                        if (pending?.type in MusicLibraryRoutes.actions) {
                            Panel {
                                Caption("音乐操作结果待核对，核对期间不会重复提交。")
                                OutlinedButton(ws::reconcile, enabled = !writing) { Text("核对状态") }
                            }
                        }
                        com.eggleader.home.music.MusicScreen(ws.studio)
                    }
                page == Page.Films ->
                    Column(
                        Modifier.widthIn(max = maxWidth)
                            .fillMaxSize()
                            .padding(horizontal = 16.dp)
                    ) {
                        if (pending != null)
                            OutlinedButton(ws::reconcile) { Text("有未确认的操作 · 核对状态") }
                        com.eggleader.home.media.CinemaScreen(ws.cinema)
                    }
                else ->
                    key(route.copy(query = "")) {
                        PullToRefreshBox(
                            isRefreshing = false,
                            onRefresh = { if (page == Page.Hub) ws.refreshStreams() else ws.load() },
                            modifier = Modifier.widthIn(max = maxWidth).fillMaxSize(),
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
                                    item {
                                        Caption(
                                            "上次身份检查未连接，部分数据可能过期",
                                            accent = tokens.warning,
                                        )
                                    }
                                if (writing) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                                pending?.let { request ->
                                    item {
                                        Panel {
                                            Text(
                                                "操作结果待核对",
                                                fontWeight = FontWeight.Bold,
                                                color = tokens.warning,
                                            )
                                            Caption(
                                                "${stamp(request.since)} 的操作可能已生效。核对只读取服务器状态。"
                                            )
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
                                    // Phase 4：下载器与下载记录统一进入新版下载与刷流中心。
                                    Page.Torrents ->
                                        item(key = "downloads-hub") {
                                            DownloadsHub(
                                                ws = ws,
                                                route = route,
                                                feed = feed,
                                                enabled = !writing,
                                                initialTab = "下载器任务",
                                            )
                                        }
                                    Page.Downloads ->
                                        item(key = "downloads-hub") {
                                            DownloadsHub(
                                                ws = ws,
                                                route = route,
                                                feed = feed,
                                                enabled = !writing,
                                                initialTab = "历史与下载记录",
                                            )
                                        }
                                    Page.Sites ->
                                        item(key = "sites-hub") {
                                            SitesHub(ws = ws, feed = feed, enabled = !writing)
                                        }
                                    // Phase 5：设备巡检（Docker + 受管服务器只读）与定时任务中心。
                                    Page.Devices ->
                                        item(key = "devices-hub") {
                                            DevicesHub(ws = ws, enabled = !writing)
                                        }
                                    Page.Automation ->
                                        item(key = "automation-hub") {
                                            AutomationHub(ws = ws, enabled = !writing)
                                        }
                                    // 通知中心升级为四大视角，个人收件箱继续复用增量消息流。
                                    Page.Inbox ->
                                        item(key = "notifications-hub") {
                                            NotificationsHub(
                                                ws = ws,
                                                feed = feed,
                                                enabled = !writing,
                                            )
                                        }
                                    else -> records(ws, route, feed, canWrite)
                                }
                                if (page != Page.Home && feed.busy)
                                    item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                                if (feed.more && !feed.busy && page != Page.Sites)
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
    val topBar: @Composable () -> Unit = {
        ShellTopBar(
            ws = ws,
            page = page,
            showMore = showMore,
            title = title,
            offline = offline,
            secondary = network.secondary,
            inboxUnread = inboxUnread,
            onAddress = { address = true },
            onBack = { if (showMore) showMore = false else ws.back() },
            onInbox = {
                showMore = false
                ws.go(Page.Inbox)
            },
            onRefresh = { if (!showMore && page == Page.Hub) ws.refreshStreams() else ws.load() },
        )
    }
    val musicBar: @Composable () -> Unit = {
        if (player.title.isNotBlank()) {
            GlobalMusicBar(ws = ws, player = player, page = page)
        }
    }
    Scaffold(
        containerColor = Color.Transparent,
        // 背景透明时必须显式给出内容文字色，否则未着色的 Text 会回退为黑色。
        contentColor = tokens.textPrimary,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbar) },
    ) { insets ->
        // 使用 Scaffold 内边距参数满足无障碍与布局安全要求（当前根内边距为零）。
        Box(Modifier.fillMaxSize().padding(insets)) {
        if (wide) {
            // 宽屏：左侧 NavigationRail 替代底栏，正文居中限宽。
            Row(Modifier.fillMaxSize()) {
                NavigationRail(
                    containerColor = tokens.bgBar,
                    header = {
                        Box(
                            Modifier.padding(bottom = 8.dp)
                                .size(36.dp)
                                .clip(RoundedCornerShape(tokens.controlRadius))
                                .background(tokens.bgActive)
                                .border(1.dp, tokens.border, RoundedCornerShape(tokens.controlRadius)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(painterResource(R.drawable.mark), null, Modifier.size(26.dp))
                        }
                    },
                ) {
                    tabs.forEach { tab ->
                        val selected =
                            if (tab.page == null) moreSelected
                            else !showMore && page == tab.page
                        NavigationRailItem(
                            selected = selected,
                            onClick = { selectTab(tab) },
                            icon = { Icon(tab.icon, tab.label) },
                            label = { Text(tab.label, maxLines = 1) },
                            colors =
                                NavigationRailItemDefaults.colors(
                                    selectedIconColor = tokens.accent,
                                    selectedTextColor = tokens.accent,
                                    indicatorColor = tokens.bgActive,
                                    unselectedIconColor = tokens.textSecondary,
                                    unselectedTextColor = tokens.textSecondary,
                                ),
                        )
                    }
                }
                Column(
                    Modifier.weight(1f)
                        .fillMaxHeight()
                        .navigationBarsPadding()
                ) {
                    topBar()
                    Box(Modifier.weight(1f).fillMaxWidth()) { content() }
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        musicBar()
                    }
                }
            }
        } else {
            // 窄屏：顶栏 + 正文 + 全局音乐条 + 方案 A 固定底栏。
            Column(Modifier.fillMaxSize()) {
                topBar()
                Box(Modifier.weight(1f).fillMaxWidth()) { content() }
                musicBar()
                if (tokens.isLiquid) {
                    // Liquid Glass：保留 Material 3 柔和圆角胶囊高亮。
                    NavigationBar(containerColor = tokens.bgBar, tonalElevation = 0.dp) {
                        tabs.forEach { tab ->
                            val selected =
                                if (tab.page == null) moreSelected
                                else !showMore && page == tab.page
                            NavigationBarItem(
                                selected = selected,
                                onClick = { selectTab(tab) },
                                label = { Text(tab.label, maxLines = 1) },
                                icon = { Icon(tab.icon, tab.label) },
                                colors =
                                    NavigationBarItemDefaults.colors(
                                        selectedIconColor = tokens.accent,
                                        selectedTextColor = tokens.accent,
                                        indicatorColor = tokens.bgActive,
                                        unselectedIconColor = tokens.textSecondary,
                                        unselectedTextColor = tokens.textSecondary,
                                    ),
                            )
                        }
                    }
                } else {
                    // Cyberpunk：自定义 0dp 直角底栏，5 等分入口，选中项顶部 2dp 青色指示条。
                    Column(
                        Modifier.fillMaxWidth()
                            .background(tokens.bgBar)
                            .navigationBarsPadding()
                    ) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.border))
                        Row(Modifier.fillMaxWidth().height(64.dp)) {
                            tabs.forEach { tab ->
                                val selected =
                                    if (tab.page == null) moreSelected
                                    else !showMore && page == tab.page
                                Box(
                                    Modifier.weight(1f)
                                        .fillMaxHeight()
                                        .background(
                                            if (selected) tokens.accent.copy(alpha = 0.08f)
                                            else Color.Transparent
                                        )
                                        .clickable { selectTab(tab) }
                                ) {
                                    if (selected)
                                        Box(
                                            Modifier.align(Alignment.TopCenter)
                                                .fillMaxWidth()
                                                .height(2.dp)
                                                .background(tokens.accent)
                                        )
                                    Column(
                                        Modifier.fillMaxSize(),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center,
                                    ) {
                                        Icon(
                                            tab.icon,
                                            tab.label,
                                            Modifier.size(22.dp),
                                            tint =
                                                if (selected) tokens.accent
                                                else tokens.textSecondary,
                                        )
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            tab.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color =
                                                if (selected) tokens.accent
                                                else tokens.textSecondary,
                                            fontWeight =
                                                if (selected) FontWeight.Bold
                                                else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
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
}

/** 顶栏：首页品牌与连接状态；二级页返回与标题；统一收件箱与刷新。 */
@Composable
private fun ShellTopBar(
    ws: Workspace,
    page: Page,
    showMore: Boolean,
    title: String,
    offline: Boolean,
    secondary: Boolean,
    inboxUnread: Boolean,
    onAddress: () -> Unit,
    onBack: () -> Unit,
    onInbox: () -> Unit,
    onRefresh: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val home = page == Page.Home && !showMore
    Column(Modifier.fillMaxWidth().background(tokens.bgBar)) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (home) {
                val markShape = RoundedCornerShape(tokens.controlRadius)
                Box(
                    Modifier.size(30.dp)
                        .clip(markShape)
                        .background(tokens.bgActive)
                        .border(1.dp, tokens.border, markShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(painterResource(R.drawable.mark), null, Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(
                        "EGG / PING",
                        style =
                            MaterialTheme.typography.titleSmall.copy(
                                fontFamily = HomeMonoFont,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp,
                            ),
                        color = tokens.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "H O M E",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.accent,
                        letterSpacing = 2.sp,
                        maxLines = 1,
                    )
                }
                val connectionLabel =
                    if (offline) "离线" else if (secondary) "备用" else "主站"
                val connectionColor =
                    if (offline) tokens.danger
                    else if (secondary) tokens.warning
                    else tokens.success
                HomeBadge(
                    text = connectionLabel,
                    color = connectionColor,
                    modifier = Modifier.clickable(onClick = onAddress),
                    dot = true,
                    mono = true,
                )
                IconButton({ ws.overview.editing.value = true }) {
                    Icon(Icons.Rounded.Tune, "编辑首页", tint = tokens.textPrimary)
                }
            } else {
                IconButton(onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = tokens.textPrimary)
                }
                Text(
                    title,
                    Modifier.weight(1f).padding(horizontal = 2.dp),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleLarge,
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (ws.repo.mobile && (page != Page.Inbox || showMore)) {
                Box {
                    IconButton(onInbox) {
                        Icon(Page.Inbox.icon(), "收件箱", tint = tokens.textPrimary)
                    }
                    if (inboxUnread) {
                        Box(Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 8.dp)) {
                            HomeStatusLamp(color = tokens.danger, size = 6.dp)
                        }
                    }
                }
            }
            IconButton(onRefresh) {
                Icon(Icons.Rounded.Refresh, "刷新", tint = tokens.textPrimary)
            }
        }
        // Cyberpunk 顶栏底部细边框 + 青色强调短线；Liquid 使用高光细线。
        if (!tokens.isLiquid) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.border))
            Box(Modifier.padding(start = 14.dp).width(52.dp).height(2.dp).background(tokens.accent))
        } else {
            Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.borderLight))
        }
    }
}

/** 全局唯一悬浮音乐播放条：任何页面均可控制当前曲目。 */
@Composable
private fun GlobalMusicBar(
    ws: Workspace,
    player: NowPlaying,
    page: Page,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalHomeTokens.current
    val song = player.song
    val shape = RoundedCornerShape(tokens.cardRadius)
    // 点击整条：若不在音乐页先切页，随后直接打开全屏播放器。
    val openPlayer: () -> Unit = {
        if (ws.repo.maySee(Page.Music)) {
            if (page != Page.Music) ws.go(Page.Music)
            ws.studio.full = true
        }
    }
    // 队列：关闭全屏播放器并跳转音乐页打开播放队列。
    val openQueue: () -> Unit = {
        if (ws.repo.maySee(Page.Music)) {
            ws.studio.full = false
            if (page != Page.Music) ws.go(Page.Music)
            ws.studio.open(Shelf("播放队列"))
        }
    }
    Box(
        modifier.fillMaxWidth().padding(
            horizontal = if (tokens.isLiquid) 12.dp else 0.dp,
            vertical = if (tokens.isLiquid) 6.dp else 0.dp,
        )
    ) {
        Column(
            Modifier.fillMaxWidth()
                .clip(shape)
                .background(tokens.bgBar)
                .border(1.dp, tokens.border, shape)
                .clickable(onClick = openPlayer)
        ) {
            // 顶部 2dp 播放进度条。
            HomeProgressBar(
                progress =
                    if (player.duration > 0) player.position.toFloat() / player.duration.toFloat()
                    else 0f,
                color = tokens.accent,
                modifier = Modifier.fillMaxWidth(),
                height = 2.dp,
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Artwork(
                    ws.studio.api,
                    if (song?.offline == true) "" else song?.artwork.orEmpty(),
                    Modifier.size(42.dp),
                    song?.version.orEmpty(),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        player.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textPrimary,
                    )
                    val subtitle =
                        when {
                            song?.offline == true ->
                                "离线播放" +
                                    if (player.artist.isNotBlank()) " · " + player.artist else ""
                            player.artist.isNotBlank() -> player.artist
                            else -> ws.studio.top?.name ?: "音乐播放"
                        }
                    Text(
                        subtitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        color =
                            if (song?.offline == true) tokens.warning else tokens.textTertiary,
                    )
                }
                IconButton({ ws.app.player.toggle() }) {
                    Icon(
                        if (player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        "播放或暂停",
                        tint = tokens.accent,
                    )
                }
                IconButton(openQueue) {
                    Icon(
                        Icons.AutoMirrored.Rounded.QueueMusic,
                        "播放队列",
                        tint = tokens.textSecondary,
                    )
                }
            }
        }
    }
}

/** 「更多功能与个人中心」：按 RBAC 动态展示四大分组与外观快速入口。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoreScreen(
    ws: Workspace,
    mode: String,
    design: String,
    onNavigate: (Page) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalHomeTokens.current
    val repo = ws.repo
    val groups =
        listOf(
            MoreGroup(
                eyebrow = "DOWNLOADS / SITES",
                title = "下载与站点",
                pages = listOf(Page.Downloads, Page.Torrents, Page.Sites),
                empty = "当前账号没有下载或站点查看权限",
            ),
            MoreGroup(
                eyebrow = "DEVICES / INSPECTION",
                title = "设备巡检",
                pages = listOf(Page.Devices),
                empty = "当前账号暂无设备巡检权限",
            ),
            MoreGroup(
                eyebrow = "AUTOMATION / INBOX",
                title = "自动化与通知中心",
                pages = listOf(Page.Inbox, Page.Automation, Page.Runs, Page.Library),
                empty = "当前账号没有自动化或收件箱权限",
            ),
            MoreGroup(
                eyebrow = "ACCOUNT / PREFERENCES",
                title = "个人账户与偏好",
                pages = listOf(Page.Settings, Page.Members),
                empty = "当前账号没有可用的个人设置入口",
            ),
        )
    PullToRefreshBox(isRefreshing = false, onRefresh = { ws.load() }, modifier = modifier) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { HomePageHeader(eyebrow = "MORE / CONTROL CENTER", title = "更多功能与个人中心") }
            groups.forEach { group ->
                val pages = group.pages.filter(repo::maySee)
                item(key = "header-${group.title}") {
                    HomePageHeader(eyebrow = group.eyebrow, title = group.title)
                }
                item(key = "group-${group.title}") {
                    HomeCard(accentBarColor = tokens.accent) {
                        if (pages.isEmpty()) {
                            Caption(group.empty)
                        } else {
                            pages.forEachIndexed { index, target ->
                                if (index > 0) HorizontalDivider(color = tokens.borderLight)
                                MoreRow(target, onNavigate)
                            }
                        }
                    }
                }
            }
            item { ThemeQuickCard(ws, mode, design) }
        }
    }
}

/** 更多列表行：图标 + 页面名称 + 说明 + 箭头。 */
@Composable
private fun MoreRow(page: Page, onNavigate: (Page) -> Unit) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.controlRadius)
    Row(
        Modifier.fillMaxWidth()
            .clip(shape)
            .clickable { onNavigate(page) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(page.icon(), null, Modifier.size(22.dp), tint = tokens.accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                page.label,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleMedium,
                color = tokens.textPrimary,
            )
            Caption(moreDetail(page))
        }
        Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            null,
            Modifier.size(18.dp),
            tint = tokens.textTertiary,
        )
    }
}

private fun moreDetail(page: Page): String =
    when (page) {
        Page.Hub -> "开发机状态、订阅额度与本次更新"
        Page.Runs -> "入库任务与待处理流程"
        Page.Downloads -> "下载与刷流：历史下载记录、下载器任务与刷流管理"
        Page.Torrents -> "下载与刷流：下载器任务、刷流管理、限速保护与历史记录"
        Page.Library -> "订阅追踪与剧集日历"
        Page.Sites -> "我的站点：数据总览、站点管理与执行记录"
        Page.Inbox -> "收件箱与个人提醒"
        Page.Devices -> "设备巡检：Docker 应用栈升级与受管服务器只读状态"
        Page.Automation -> "定时任务、执行历史与实时日志"
        Page.Settings -> "账号、外观、连接与登录设备"
        Page.Members -> "家庭成员与访问权限"
        Page.Music -> "音乐库、歌单与播放队列"
        Page.Films -> "影视发现与片库"
        Page.Home -> "家庭服务总览"
    }

/** 个人中心内的主题/外观快速入口。 */
@Composable
private fun ThemeQuickCard(ws: Workspace, mode: String, design: String) {
    val tokens = LocalHomeTokens.current
    HomeCard(accentBarColor = tokens.purple) {
        Text(
            "外观快速切换",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = tokens.textPrimary,
        )
        Caption("主题与配色会立即应用到整个应用，并同步到桌面小组件。")
        HomeSectionTabs(
            items = listOf("dark", "light", "system"),
            selected = mode,
            label = {
                when (it) {
                    "dark" -> "深色"
                    "light" -> "浅色"
                    else -> "跟随系统"
                }
            },
            onSelect = { ws.setting("mode", it) },
            modifier = Modifier.fillMaxWidth(),
        )
        HomeSectionTabs(
            items = listOf("cyberpunk", "liquid"),
            selected = design,
            label = { if (it == "liquid") "流光玻璃" else "赛博霓虹" },
            onSelect = { ws.setting("style", it) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
fun Metrics(values: List<Metric>) {
    val tokens = LocalHomeTokens.current
    values.forEachIndexed { index, m ->
        if (index > 0) HorizontalDivider(color = tokens.borderLight)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                m.name,
                Modifier.weight(1f),
                fontWeight = FontWeight.SemiBold,
                color = tokens.textPrimary,
            )
            Tag(
                m.value,
                if (m.value in listOf("需授权", "失败", "暂不可用", "余量偏低", "离线", "已达上限"))
                    tokens.warning
                else tokens.accent,
            )
        }
        m.fraction?.let {
            HomeProgressBar(it.coerceIn(0f, 1f), tokens.accent, Modifier.fillMaxWidth())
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
        if (ws.repo.supports("insights")) {
            com.eggleader.home.insights.InsightsScreen(
                ws.insights,
                usage,
                devices,
                usage.live,
                if (ws.insights.tab == "开发机") "开发机 · " + devices.note
                else "额度 · " + usage.note + "　设备 · " + devices.note,
                if (phase.id.isNotBlank()) "本次更新 · " + friendlyState(phase.state) else "",
                writing,
                ws::refreshHub,
            )
        } else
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
