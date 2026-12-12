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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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

@Composable
fun Shell(ws: Workspace, mode: String, design: String, logout: () -> Unit) {
    val route by ws.screen.collectAsStateWithLifecycle()
    UpdatePrompt(ws.updater)
    val feed by ws.feed.collectAsStateWithLifecycle()
    val dashboard by ws.home.collectAsStateWithLifecycle()
    val offline by ws.repo.offline.collectAsStateWithLifecycle()
    val dialog by ws.dialog.collectAsStateWithLifecycle()
    val notice by ws.feedback.collectAsStateWithLifecycle()
    val pending by ws.pending.collectAsStateWithLifecycle()
    val writing by ws.writing.collectAsStateWithLifecycle()
    val player by ws.app.player.state.collectAsStateWithLifecycle()
    val tabs =
        listOf(Page.Home, Page.Hub, Page.Library, Page.Music, Page.Settings).filter(ws.repo::maySee)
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
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "EGG & Ping",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "  HOME",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = palette.primary,
                        letterSpacing = 2.sp,
                    )
                } else {
                    IconButton(ws::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") }
                    Text(
                        when {
                            route.id != null && page == Page.Library -> "追踪详情"
                            route.id != null && page == Page.Runs -> "入库详情"
                            else -> page.label
                        },
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
                Spacer(Modifier.weight(1f))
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
                            onClick = { ws.go(tab) },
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
            key(route) {
                LazyColumn(
                    Modifier.widthIn(max = 760.dp).fillMaxSize(),
                    contentPadding =
                        PaddingValues(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (offline) item { Caption("上次身份检查未连接，部分数据可能过期", accent = palette.tertiary) }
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
                                OutlinedButton(ws::reconcile, enabled = !writing) { Text("核对状态") }
                            }
                        }
                    }
                    if (page != Page.Home && feed.error.isNotBlank())
                        item { Failure(feed.error) { ws.load() } }
                    when (page) {
                        Page.Home -> overview(ws, dashboard)
                        Page.Hub -> item { HubContent(ws, writing) }
                        Page.Settings -> settings(ws, feed, mode, design, canWrite, logout)
                        Page.Music -> music(ws, route, feed, player)
                        else -> records(ws, route, feed, canWrite)
                    }
                    if (page != Page.Home && feed.busy)
                        item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    if (feed.more && !feed.busy)
                        item {
                            OutlinedButton({ ws.load(more = true) }, Modifier.fillMaxWidth()) {
                                Text("加载更多")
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

fun LazyListScope.overview(ws: Workspace, state: Dashboard) {
    val snap = state.snapshot
    val data = snap?.data
    item {
        val shape = MaterialTheme.shapes.large
        val status =
            when {
                data == null && state.loading -> "正在检查"
                data == null -> "无法确认待办"
                snap.stale -> "上次有 ${data.count} 项待办"
                data.clear(true) -> "暂时没有待办"
                data.count > 0 -> "${data.count} 项待处理"
                else -> "部分状态未知"
            }
        Box(
            Modifier.fillMaxWidth()
                .clip(shape)
                .background(
                    Brush.horizontalGradient(
                        listOf(palette.primaryContainer, palette.surfaceVariant)
                    )
                )
        ) {
            val color = palette.primary
            Canvas(Modifier.size(146.dp).align(Alignment.CenterEnd).offset(x = 29.dp)) {
                repeat(4) { index ->
                    drawCircle(
                        color.copy(alpha = .13f),
                        size.width * (.19f + .099f * index),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(1.4.dp.toPx()),
                    )
                }
                drawCircle(color, 6.dp.toPx())
            }
            Column(Modifier.padding(21.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "你好，${ws.repo.account.label}",
                    color = palette.onPrimaryContainer,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    status,
                    fontSize = 27.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.onPrimaryContainer,
                )
                if (snap != null)
                    Caption(
                        (if (snap.stale) "旧摘要" else if (data!!.partial) "部分来源未更新" else "最近更新") +
                            " · " +
                            stamp(data!!.updated.takeIf { it > 0 } ?: snap.fetched),
                        accent = palette.onPrimaryContainer,
                    )
            }
        }
    }
    if (state.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
    if (state.error.isNotBlank()) item { Failure(state.error) { ws.load() } }
    items(data?.items.orEmpty()) { alert ->
        val to = destination(alert.key)?.takeIf(ws.repo::maySee)
        Line(
            alert.title,
            alert.detail,
            Icons.Rounded.Flag,
            "${alert.count} 项",
            to?.let { { ws.go(it) } },
        )
    }
    val quick = listOf(Page.Runs, Page.Downloads, Page.Torrents, Page.Sites).filter(ws.repo::maySee)
    if (quick.isNotEmpty())
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                quick.forEach { page ->
                    Column(
                        Modifier.weight(1f)
                            .clip(MaterialTheme.shapes.medium)
                            .background(palette.surface)
                            .clickable { ws.go(page) }
                            .padding(vertical = 15.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Icon(
                            page.icon(),
                            null,
                            tint = palette.secondary,
                            modifier = Modifier.size(25.dp),
                        )
                        Text(
                            page.label,
                            style = MaterialTheme.typography.labelMedium,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    if (ws.repo.sections.isNotEmpty()) item { Title("运行概况") }
    items(ws.repo.sections) { section ->
        val values = state.cards[section]
        val target =
            when (section) {
                "ai-hub" -> Page.Hub
                "downloads" -> Page.Torrents
                "sites-ops" -> if (ws.repo.maySee(Page.Sites)) Page.Sites else Page.Runs
                else -> null
            }
        if (!values.isNullOrEmpty())
            Panel(onTap = target?.let { { ws.go(it) } }) { Metrics(values) }
        else if (state.error.isBlank()) Caption("正在读取" + sectionName(section))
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
