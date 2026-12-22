package com.eggleader.home

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
    val tokens = LocalHomeTokens.current
    val routes by ws.app.sessions.preferences.routes.collectAsStateWithLifecycle(false)
    val motion by ws.app.sessions.preferences.motion.collectAsStateWithLifecycle(true)
    val request =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            ws.setting("routes", if (granted) "on" else "off")
            if (!granted) ws.feedback.value = "局域网权限未开启，请使用可达的公网入口"
        }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("首页重排动效", Modifier.weight(1f), color = tokens.textPrimary)
            Switch(motion, { ws.setting("motion", if (it) "on" else "off") })
        }
        if (ws.repo.mobile && ws.repo.supports("routes")) {
            val connection by ws.repo.paths.connection.collectAsStateWithLifecycle()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("可信备用入口", Modifier.weight(1f), color = tokens.textPrimary)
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
    val names = ws.overview.names
    val cards =
        layout.cards.filter {
            !it.hidden && it.id in names && (it.id != "music" || now.title.isNotBlank())
        }
    val attention = cards.firstOrNull { it.id == "attention" }
    if (attention != null) {
        item(key = "attention") { AttentionBar(ws, state, attention.compact) }
    }
    // 核心 KPI 条固定在待办条下方，先汇总已拉取的分区摘要。
    item(key = "core-kpis") { CoreKpiStrip(state, wide) }
    if (layout.local && ws.repo.supports("layout"))
        item {
            OutlinedButton({ ws.overview.save(layout) }, Modifier.fillMaxWidth()) {
                Text("将本机布局同步到其他设备", color = LocalHomeTokens.current.accent)
            }
        }
    if (cards.isEmpty())
        item {
            Button({ ws.overview.editing.value = true }, Modifier.fillMaxWidth()) { Text("添加卡片") }
        }
    val rest = cards.filter { it.id != "attention" }
    items(rest.chunked(if (wide) 2 else 1), key = { it.first().id }) { group ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            group.forEach { card ->
                Column(
                    Modifier.weight(1f).pointerInput(card.id) {
                        detectTapGestures(onLongPress = { ws.overview.editing.value = true })
                    },
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when (card.id) {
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

/** 待办摘要条：全清显示紧凑绿色状态条；有待办时按紧急与常规分层展示告警卡片。 */
@Composable
private fun AttentionBar(ws: Workspace, state: Dashboard, compact: Boolean) {
    val tokens = LocalHomeTokens.current
    val snap = state.snapshot
    val data = snap?.data
    val allClear = data != null && data.clear(true) && data.items.isEmpty()
    if (allClear) {
        HomeCard(accentBarColor = tokens.success) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HomeStatusLamp(color = tokens.success, size = 10.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "全系统运行正常",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    val note =
                        (if (snap.stale) "旧摘要"
                        else if (data.partial) "部分来源未更新" else "最近检查") +
                            " · " +
                            stamp(data.updated.takeIf { it > 0 } ?: snap.fetched)
                    Text(
                        note,
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textSecondary,
                    )
                }
            }
        }
        return
    }
    val status =
        when {
            data == null && state.loading -> "正在检查"
            data == null -> "无法确认待办"
            snap.stale -> "上次有 ${data.count} 项待办"
            data.clear(true) -> "暂时没有待办"
            data.count > 0 -> "${data.count} 项待处理"
            else -> "部分状态未知"
        }
    val alerts = data?.items.orEmpty()
    val urgent = alerts.filter { it.urgent() }
    val normal =
        alerts
            .filterNot { it.urgent() }
            .sortedBy {
                when (it.key) {
                    "media_workflows" -> 0
                    "vibe_waiting" -> 1
                    else -> 2
                }
            }
    val statusColor =
        when {
            urgent.isNotEmpty() -> tokens.danger
            normal.isNotEmpty() -> tokens.warning
            snap?.stale == true -> tokens.warning
            data?.partial == true -> tokens.warning
            else -> tokens.accent
        }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HomeCard(accentBarColor = statusColor) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HomeStatusLamp(color = statusColor, size = 8.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        status,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    val detail =
                        buildList {
                                if (snap != null && data != null) {
                                    add(
                                        (if (snap.stale) "旧摘要"
                                        else if (data.partial) "部分来源未更新" else "最近更新") +
                                            " · " +
                                            stamp(
                                                data.updated.takeIf { it > 0 } ?: snap.fetched
                                            )
                                    )
                                }
                                if (!compact && urgent.isNotEmpty()) add("${urgent.size} 项紧急")
                            }
                            .joinToString(" · ")
                    if (detail.isNotBlank())
                        Text(
                            detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.textSecondary,
                        )
                }
                if (data != null && data.items.isNotEmpty())
                    HomeBadge(text = "${data.count} 项", color = statusColor, mono = true)
            }
        }
        urgent.forEach { alert -> key(alert.key) { CompactAlertCard(ws, alert, compact) } }
        normal.take(if (compact) 1 else normal.size).forEach { alert ->
            key(alert.key) { CompactAlertCard(ws, alert, compact) }
        }
    }
}

/** 紧凑告警卡片：左侧 3dp 语义色条 + 标题/说明 + 数量徽标，支持一键直达。 */
@Composable
private fun CompactAlertCard(ws: Workspace, alert: Alert, compact: Boolean) {
    val tokens = LocalHomeTokens.current
    val urgent = alert.urgent()
    val color =
        when {
            urgent -> tokens.danger
            alert.key in setOf("media_workflows", "vibe_waiting") -> tokens.warning
            else -> tokens.accent
        }
    val target = ws.openAlert(alert)
    AccentCard(color = color, accentBarColor = null, onClick = target) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                if (urgent) Icons.Rounded.Warning else Icons.Rounded.Flag,
                null,
                Modifier.size(18.dp),
                tint = color,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    alert.title.ifBlank { "待处理提醒" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!compact && alert.detail.isNotBlank())
                    Text(
                        alert.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
            }
            HomeBadge(text = "${alert.count} 项", color = color, mono = true)
            if (target != null)
                Icon(
                    Icons.Rounded.ChevronRight,
                    "直达",
                    Modifier.size(18.dp),
                    tint = tokens.textSecondary,
                )
        }
    }
}

/** 4 项核心 KPI 网格条：Cyberpunk 使用焦点框，Liquid Glass 使用 2×2 玻璃卡片。 */
@Composable
private fun CoreKpiStrip(state: Dashboard, wide: Boolean) {
    val tokens = LocalHomeTokens.current
    val kpis = state.cards.toOverviewKpis()
    val items =
        listOf(
            Triple("媒体资源总量", kpis.media, tokens.warning to Icons.Rounded.Movie),
            Triple("下载速率", kpis.download, tokens.accent to Icons.Rounded.CloudDownload),
            Triple("开发机在线", kpis.devices, tokens.success to Icons.Rounded.Computer),
            Triple("Docker 与今日任务", kpis.dockerTasks, tokens.purple to Icons.Rounded.Dns),
        )
    val columns = if (tokens.isLiquid) 2 else if (wide) 4 else 2
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { (label, summary, meta) ->
                    val (color, icon) = meta
                    HomeCard(modifier = Modifier.weight(1f), focus = true) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (!tokens.isLiquid)
                                Box(Modifier.width(3.dp).height(12.dp).background(color))
                            Text(
                                label,
                                Modifier.weight(1f),
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                summary.value,
                                style =
                                    MaterialTheme.typography.headlineSmall.copy(
                                        fontFamily = HomeMonoFont,
                                        fontWeight = FontWeight.Bold,
                                        fontSize =
                                            if (summary.value.length > 8) 18.sp else 28.sp,
                                    ),
                                color = tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.weight(1f))
                            Icon(
                                icon,
                                null,
                                Modifier.size(18.dp),
                                tint = color.copy(alpha = 0.9f),
                            )
                        }
                        Text(
                            summary.note,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.textTertiary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** 快捷操作条：保留问一问入口与 4 列快捷卡片，全部显式使用主题语义色。 */
@Composable
private fun Shortcuts(ws: Workspace, compact: Boolean) {
    val tokens = LocalHomeTokens.current
    com.eggleader.home.insights.AskShortcut(ws.insights) { ws.go(Page.Hub) }
    val quick = listOf(Page.Runs, Page.Downloads, Page.Torrents, Page.Sites).filter(ws.repo::maySee)
    if (quick.isNotEmpty()) {
        HomeCard(accentBarColor = tokens.accent) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                quick.forEach { page ->
                    val shape = RoundedCornerShape(tokens.controlRadius)
                    Column(
                        Modifier.weight(1f)
                            .clip(shape)
                            .clickable { ws.go(page) }
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Icon(
                            page.icon(),
                            if (compact) page.label else null,
                            tint = tokens.accent,
                            modifier = Modifier.size(24.dp),
                        )
                        if (!compact)
                            Text(
                                page.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.textPrimary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                    }
                }
            }
        }
    }
}

/** 分区卡片标题色：与设计稿约定的语义色一致。 */
private fun sectionColor(id: String, tokens: HomeTokens): Color =
    when (id) {
        "ai-hub" -> tokens.accent
        "docker" -> tokens.purple
        "sites-ops" -> tokens.success
        "downloads" -> tokens.accent
        "media" -> tokens.warning
        "tasks" -> tokens.purple
        else -> tokens.accent
    }

@Composable
private fun SectionCard(ws: Workspace, state: Dashboard, card: HomeCard) {
    val tokens = LocalHomeTokens.current
    val values = state.cards[card.id]
    val color = sectionColor(card.id, tokens)
    val title = sectionName(card.id)
    val target =
        when (card.id) {
            "ai-hub" -> Page.Hub
            "downloads" -> Page.Torrents
            "sites-ops" -> if (ws.repo.maySee(Page.Sites)) Page.Sites else Page.Runs
            // Phase 5：容器与定时任务分区分别跳转到设备巡检与自动化页。
            "docker" -> Page.Devices
            "tasks" -> Page.Automation
            else -> null
        }
    if (values == null) {
        AccentCard(color = tokens.border, accentBarColor = tokens.border) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    title,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                HomeBadge(text = "读取中", color = tokens.textTertiary, mono = true)
            }
            Text(
                "正在读取$title",
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textSecondary,
            )
            Box(
                Modifier.fillMaxWidth(.66f)
                    .height(14.dp)
                    .background(tokens.bgTrack, RoundedCornerShape(tokens.controlRadius))
            )
        }
    } else {
        AccentCard(color = color, accentBarColor = color, onClick = target?.let { { ws.go(it) } }) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    title,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                val first = values.firstOrNull()
                val badgeText = first?.value?.ifBlank { "—" } ?: "—"
                val badgeColor =
                    when {
                        first == null -> tokens.textTertiary
                        badgeText in setOf("暂不可用", "未连接", "—") ||
                            values.any { it.note.contains("部分来源") } -> tokens.warning
                        else -> color
                    }
                HomeBadge(text = badgeText.take(18), color = badgeColor, mono = true)
            }
            val shown = if (card.compact) values.take(1).map { it.copy(note = "") } else values
            shown.forEachIndexed { index, metric ->
                if (index > 0) HorizontalDivider(color = tokens.borderLight)
                MetricRow(metric, color)
            }
            if (card.id == "downloads" && !card.compact)
                state.downloads.forEach { row ->
                    HorizontalDivider(color = tokens.borderLight)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            row.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                friendlyState(row.status),
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.accent,
                            )
                            Text(
                                row.detail,
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        row.progress?.let {
                            HomeProgressBar(it.coerceIn(0f, 1f), color, Modifier.fillMaxWidth())
                        }
                    }
                }
        }
    }
}

/** 结构化指标行：名称 + 等宽数值 + 说明，按需展示进度条。 */
@Composable
private fun MetricRow(metric: Metric, color: Color) {
    val tokens = LocalHomeTokens.current
    val fraction = metric.fraction
    val warn =
        metric.value in
            setOf("需授权", "失败", "暂不可用", "余量偏低", "离线", "已达上限", "未连接") ||
            (fraction != null && fraction <= 0.2f)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                metric.name,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = tokens.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                metric.value,
                style =
                    MaterialTheme.typography.titleMedium.copy(
                        fontFamily = HomeMonoFont,
                        fontWeight = FontWeight.Bold,
                    ),
                color = if (warn) tokens.warning else tokens.textPrimary,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        fraction?.let {
            HomeProgressBar(it.coerceIn(0f, 1f), color, Modifier.fillMaxWidth())
        }
        if (metric.note.isNotBlank())
            Text(
                metric.note,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textTertiary,
            )
    }
}

/** 统一的左侧 3dp 语义色条卡片：保留 HomeCard 的圆角、底色与焦点表现。 */
@Composable
private fun AccentCard(
    color: Color,
    accentBarColor: Color? = color,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.cardRadius)
    Box(Modifier.fillMaxWidth().clip(shape)) {
        HomeCard(
            modifier = Modifier.fillMaxWidth(),
            accentBarColor = accentBarColor,
            onClick = onClick,
            content = content,
        )
        Canvas(Modifier.matchParentSize()) {
            drawRect(color = color, size = Size(3.dp.toPx(), size.height))
        }
    }
}
