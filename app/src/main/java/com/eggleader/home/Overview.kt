package com.eggleader.home

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eggleader.home.dashboard.*
import com.eggleader.home.designsystem.*
import com.eggleader.home.model.*

@Composable
fun HomeDialogs(ws: Workspace) {
    val control = ws.overview
    val editing by control.editing.collectAsStateWithLifecycle()
    val layout by ws.repo.cards.layout.collectAsStateWithLifecycle()
    val saving by control.saving.collectAsStateWithLifecycle()
    val other by ws.repo.cards.conflict.collectAsStateWithLifecycle()
    val motion by ws.app.sessions.preferences.motion.collectAsStateWithLifecycle(true)
    if (editing)
        LayoutEditor(
            layout,
            control.names,
            motion,
            ws.repo.supports("layout"),
            saving,
            { control.editing.value = false },
        ) { draft, deviceOnly ->
            control.save(draft, deviceOnly)
        }
    other?.let { cloud ->
        if (!editing)
            LayoutConflict(
                layout,
                cloud,
                control.names,
                { control.save(cloud, adopt = true) },
                { control.save(layout.copy(revision = cloud.revision)) },
                ws.repo.cards::defer,
            )
    }
}

@Composable
fun ConnectionSettings(ws: Workspace) {
    val routes by ws.app.sessions.preferences.routes.collectAsStateWithLifecycle(false)
    val motion by ws.app.sessions.preferences.motion.collectAsStateWithLifecycle(true)
    val request =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            ws.setting("routes", if (granted) "on" else "off")
            if (!granted) ws.feedback.value = "局域网权限未开启，请使用可达的公网入口"
        }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("首页重排动效", Modifier.weight(1f))
            Switch(motion, { ws.setting("motion", if (it) "on" else "off") })
        }
        if (ws.repo.mobile && ws.repo.supports("routes")) {
            val connection by ws.repo.paths.connection.collectAsStateWithLifecycle()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("可信备用入口", Modifier.weight(1f))
                Switch(
                    routes && ws.app.canUseLan(),
                    { enabled ->
                        if (enabled && Build.VERSION.SDK_INT >= 37 && !ws.app.canUseLan())
                            request.launch(android.Manifest.permission.ACCESS_LOCAL_NETWORK)
                        else ws.setting("routes", if (enabled) "on" else "off")
                    },
                )
            }
            Caption(connection.active)
            Caption(connection.note)
            Caption("仅在验证同一家庭实例后，使用五分钟票据读取首页摘要。")
        }
    }
}

private fun Workspace.openAlert(alert: Alert): (() -> Unit)? =
    destination(alert.key)?.takeIf(repo::maySee)?.let { { go(it) } }

private fun Alert.urgent() = level in setOf("critical", "error", "danger")

fun LazyListScope.overview(
    ws: Workspace,
    state: Dashboard,
    layout: CardLayout,
    wide: Boolean,
    now: NowPlaying,
) {
    if (state.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
    if (state.error.isNotBlank()) item { Failure(state.error) { ws.load() } }
    items(state.snapshot?.data?.items.orEmpty().filter { it.urgent() }) { alert ->
        Line(
            alert.title,
            alert.detail,
            Icons.Rounded.Warning,
            "${alert.count} 项",
            ws.openAlert(alert),
        )
    }
    val names = ws.overview.names
    val cards =
        layout.cards.filter {
            !it.hidden && it.id in names && (it.id != "music" || now.title.isNotBlank())
        }
    if (layout.local && ws.repo.supports("layout"))
        item {
            OutlinedButton({ ws.overview.save(layout) }, Modifier.fillMaxWidth()) {
                Text("将本机布局同步到其他设备")
            }
        }
    if (cards.isEmpty())
        item {
            Button({ ws.overview.editing.value = true }, Modifier.fillMaxWidth()) { Text("添加卡片") }
        }
    items(cards.chunked(if (wide) 2 else 1), key = { it.first().id }) { group ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            group.forEach { card ->
                Column(
                    Modifier.weight(1f).pointerInput(card.id) {
                        detectTapGestures(onLongPress = { ws.overview.editing.value = true })
                    },
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when (card.id) {
                        "attention" -> AttentionCard(ws, state, card.compact)
                        "shortcuts" -> Shortcuts(ws, card.compact)
                        "continue",
                        "recent" ->
                            com.eggleader.home.media.MovieStrip(
                                ws.cinema,
                                card.id == "continue",
                                state.snapshot ?: 0,
                            ) {
                                ws.go(Page.Films)
                            }
                        "music" ->
                            Line(
                                now.title,
                                if (card.compact) "" else now.artist,
                                Page.Music.icon(),
                                if (now.playing) "播放中" else "暂停",
                            ) {
                                ws.go(Page.Music)
                            }
                        else -> SectionCard(ws, state, card)
                    }
                }
            }
        }
    }
}

@Composable
private fun AttentionCard(ws: Workspace, state: Dashboard, compact: Boolean) {
    val snap = state.snapshot
    val data = snap?.data
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                if (!compact)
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

    val alerts =
        data
            ?.items
            .orEmpty()
            .filterNot { it.urgent() }
            .sortedBy {
                when (it.key) {
                    "media_workflows" -> 0
                    "vibe_waiting" -> 1
                    else -> 2
                }
            }
    alerts.take(if (compact) 1 else alerts.size).forEach { alert ->
        Line(
            alert.title,
            if (compact) "" else alert.detail,
            Icons.Rounded.Flag,
            "${alert.count} 项",
            ws.openAlert(alert),
        )
    }
}

@Composable
private fun Shortcuts(ws: Workspace, compact: Boolean) {
    com.eggleader.home.insights.AskShortcut(ws.insights) { ws.go(Page.Hub) }
    val quick = listOf(Page.Runs, Page.Downloads, Page.Torrents, Page.Sites).filter(ws.repo::maySee)
    if (quick.isNotEmpty())
        Column {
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
                            if (compact) page.label else null,
                            tint = palette.secondary,
                            modifier = Modifier.size(25.dp),
                        )
                        if (!compact)
                            Text(
                                page.label,
                                style = MaterialTheme.typography.labelMedium,
                                textAlign = TextAlign.Center,
                            )
                    }
                }
            }
        }
}

@Composable
private fun SectionCard(ws: Workspace, state: Dashboard, card: HomeCard) {
    val values = state.cards[card.id]
    val target =
        when (card.id) {
            "ai-hub" -> Page.Hub
            "downloads" -> Page.Torrents
            "sites-ops" -> if (ws.repo.maySee(Page.Sites)) Page.Sites else Page.Runs
            else -> null
        }
    if (values == null)
        Panel {
            Caption("正在读取" + sectionName(card.id))
            Box(
                Modifier.fillMaxWidth(.66f)
                    .height(14.dp)
                    .background(palette.surfaceVariant, MaterialTheme.shapes.small)
            )
        }
    else
        Panel(onTap = target?.let { { ws.go(it) } }) {
            Metrics(if (card.compact) values.take(1).map { it.copy(note = "") } else values)
            if (card.id == "downloads" && !card.compact)
                state.downloads.forEach {
                    HorizontalDivider()
                    Text(it.title, maxLines = 2)
                    Caption(friendlyState(it.status) + " · " + it.detail)
                }
        }
}
