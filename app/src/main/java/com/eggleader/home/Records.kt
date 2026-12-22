package com.eggleader.home

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.eggleader.home.data.*
import com.eggleader.home.designsystem.*
import com.eggleader.home.model.*
import com.eggleader.home.notifications.inbox

@Composable
private fun Search(ws: Workspace, route: Screen, placeholder: String) {
    var value by remember(route.page, route.id, route.library) { mutableStateOf(route.query) }
    LaunchedEffect(value) {
        if (value.trim() != route.query) {
            kotlinx.coroutines.delay(300)
            ws.query(value)
        }
    }
    val focus = LocalFocusManager.current
    fun submit() {
        focus.clearFocus()
        ws.query(value)
    }
    OutlinedTextField(
        value,
        { value = it.take(128) },
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        singleLine = true,
        placeholder = { Text(placeholder) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submit() }),
        trailingIcon = {
            IconButton(::submit) { Icon(Icons.Rounded.Search, "搜索") }
        },
    )
}

fun LazyListScope.records(ws: Workspace, route: Screen, feed: Feed, enabled: Boolean) {
    val repo = ws.repo
    when (route.page) {
        Page.Library ->
            if (route.id == null) item { Search(ws, route, "搜索我的订阅") }
            else feed.tracking?.let { item { TrackingPanel(ws, it, enabled) } }
        Page.Runs ->
            if (route.id == null)
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOf(true to "待处理", false to "全部任务").forEach { (attention, label) ->
                            FilterChip(
                                route.attention == attention,
                                { ws.navigate(route.copy(attention = attention)) },
                                { Text(label) },
                            )
                        }
                    }
                }
        // 下载器任务与限速保护已由 DownloadsHub 接管；此处不再重复渲染旧版下载器列表。
        Page.Members -> {
            item(key = "members-header") {
                val tokens = LocalHomeTokens.current
                HomePageHeader(
                    eyebrow = "FAMILY / MEMBERS",
                    title = "家庭成员",
                    rightContent = {
                        if (feed.people.isNotEmpty())
                            HomeBadge(
                                text = "${feed.people.size} 位成员",
                                color = tokens.accent,
                                mono = true,
                            )
                    },
                )
            }
            item(key = "members-note") {
                Caption(
                    "成员可以查看自己的订阅、入库记录和媒体摘要。管理员可以管理家庭服务；调整角色会使其旧登录失效。"
                )
            }
            if (feed.people.isEmpty() && !feed.busy) {
                item(key = "members-empty") { Blank("暂无家庭成员") }
            }
            items(feed.people, key = { "member-${it.id}" }) { person ->
                val tokens = LocalHomeTokens.current
                val self = person.id == repo.account.id
                val label = if (person.role == "管理员") "设为家庭成员" else "设为管理员"
                val roleColor =
                    when {
                        person.superuser -> tokens.danger
                        person.role == "管理员" -> tokens.accent
                        else -> tokens.success
                    }
                val avatarShape = RoundedCornerShape(tokens.controlRadius)
                HomeCard(accentBarColor = roleColor) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            Modifier.size(42.dp)
                                .clip(avatarShape)
                                .background(tokens.bgActive)
                                .border(1.dp, tokens.border, avatarShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                person.label.trim().take(1).ifBlank { "家" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = roleColor,
                            )
                        }
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    person.label.ifBlank { "家庭成员" },
                                    modifier = Modifier.weight(1f, fill = false),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = tokens.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (self) {
                                    HomeBadge(
                                        text = "我",
                                        color = tokens.accent,
                                        mono = true,
                                    )
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                HomeBadge(
                                    text =
                                        if (person.superuser) "紧急恢复账号" else person.role,
                                    color = roleColor,
                                    dot = true,
                                    mono = true,
                                )
                                Text(
                                    "UID #${person.id}",
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = HomeMonoFont
                                        ),
                                    color = tokens.textTertiary,
                                )
                            }
                        }
                    }
                    if (!person.superuser && !self) {
                        OutlinedButton(
                            onClick = {
                                ws.ask(
                                    label,
                                    "即将把「${person.label}」的现有用户组替换为${label.removePrefix("设为")}。这会使其所有旧登录失效。",
                                    label,
                                ) {
                                    repo.role(person)
                                }
                            },
                            enabled = enabled,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(tokens.controlRadius),
                            border =
                                BorderStroke(1.dp, tokens.accent.copy(alpha = 0.55f)),
                            colors =
                                ButtonDefaults.outlinedButtonColors(
                                    contentColor = tokens.accent
                                ),
                        ) {
                            Text(label, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
        Page.Inbox -> inbox(feed.messages, ws::open)
        // 下载记录主入口由 DownloadsHub 提供，保留该标题作为旧调用方的降级衔接。
        Page.Downloads -> item { Title("我的下载记录", "显示此账号发起的影视下载及处理进度。") }
        // 我的站点已由 SitesHub 接管（数据总览/站点管理/执行记录）。
        else -> Unit
    }
    items(feed.rows) { row ->
        val detail = route.page == Page.Runs && route.id != null
        if (detail) {
            Panel {
                Tag("任务 #${row.id}")
                Text(
                    row.title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(friendlyState(row.status), color = palette.primary)
                Caption(row.detail)
            }
        } else {
            val clickable = route.page in setOf(Page.Runs, Page.Library)
            Line(
                row.title,
                row.detail,
                status = friendlyState(row.status),
                tap =
                    if (clickable) {
                        { ws.navigate(route.copy(id = row.id)) }
                    } else null,
            )
        }
    }
    if (feed == Feed(busy = false)) item { Blank() }
}

@Composable
private fun TrackingPanel(ws: Workspace, row: Tracking, enabled: Boolean) {
    val account = ws.repo.account
    val label = if (row.enabled) "暂停追踪" else "恢复追踪"
    val reason =
        when {
            row.archived -> "订阅已经归档"
            !account.can("MEDIA_SUBSCRIPTION_CONTROL") -> "当前账号只能查看追踪状态"
            !row.enabled && !account.can("SITE_READ") -> "恢复追踪需要站点读取权限"
            else -> ""
        }
    Panel {
        Tag(if (row.enabled) "追踪中" else "已暂停")
        Text(
            row.title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Caption("订阅 #${row.id}" + row.scopeText())
        if (reason.isNotEmpty()) Caption(reason)
        else {
            val why =
                if (row.enabled) "尚未开始的检查可能被取消。已启动的下载和入库会继续。" else "将重新检查站点。如已启用自动下载，恢复后可能自动提交下载。"
            Caption(why)
            Button(
                {
                    ws.ask(label, row.title + row.scopeText() + "\n\n" + why, label) {
                        ws.repo.switch(row)
                    }
                },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(label)
            }
        }
    }
}

fun LazyListScope.music(ws: Workspace, route: Screen, feed: Feed, now: NowPlaying) {
    val player = ws.app.player
    if (now.error.isNotBlank()) item { Caption(now.error, accent = palette.error) }
    if (now.title.isNotBlank())
        item {
            Panel {
                Tag(if (now.loading) "缓冲中" else if (now.playing) "正在播放" else "已暂停")
                Text(
                    now.title,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleLarge,
                )
                Caption(now.artist)
                var drag by remember(now.title) { mutableStateOf<Float?>(null) }
                Slider(
                    value = drag ?: now.position.toFloat().coerceIn(0f, now.duration.toFloat()),
                    onValueChange = { drag = it },
                    onValueChangeFinished = {
                        drag?.let { player.seek(it.toLong()) }
                        drag = null
                    },
                    valueRange = 0f..now.duration.coerceAtLeast(1L).toFloat(),
                    enabled = now.duration > 0,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Caption(clock(drag?.toLong() ?: now.position))
                    IconButton({ player.skip(false) }, enabled = now.previous) {
                        Icon(Icons.Rounded.SkipPrevious, "上一首")
                    }
                    FilledIconButton(player::toggle) {
                        Icon(
                            if (now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            "播放或暂停",
                        )
                    }
                    IconButton({ player.skip(true) }, enabled = now.next) {
                        Icon(Icons.Rounded.SkipNext, "下一首")
                    }
                    Caption(clock(now.duration))
                }
                TextButton(player::clear) { Text("停止并清空队列") }
            }
        }
    else if (now.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
    if (route.library == null) {
        item { Title(if (route.id == null) "选择音乐服务器" else "选择音乐库") }
        items(feed.entries) { entry ->
            Line(
                entry.name,
                icon = if (route.id == null) Icons.Rounded.Storage else Icons.Rounded.LibraryMusic,
                tap = {
                    val id = entry.id.toLongOrNull()
                    if (id != null)
                        ws.navigate(
                            if (route.id == null) route.copy(id = id) else route.copy(library = id)
                        )
                    else ws.feedback.value = "此音乐库编号不受支持"
                },
            )
        }
    } else {
        item { Search(ws, route, "搜索歌曲") }
        itemsIndexed(feed.songs) { index, song ->
            Line(
                song.title,
                listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · "),
                Icons.Rounded.PlayArrow,
                clock(song.duration),
            ) {
                player.play(ws.repo, feed.songs, index)
            }
        }
    }
    if (feed == Feed(busy = false)) item { Blank("暂无音乐内容") }
}

private fun clock(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)
