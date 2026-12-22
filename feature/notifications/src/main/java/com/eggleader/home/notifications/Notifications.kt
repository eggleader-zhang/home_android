package com.eggleader.home.notifications

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.eggleader.home.designsystem.*
import com.eggleader.home.model.*

fun LazyListScope.inbox(messages: List<Notice>, open: (Notice) -> Unit) {
    item { Title("我的提醒", "仅显示与当前账号和权限相关的消息。点按消息标为已读。") }
    items(messages, key = { "notice-" + it.id }) { msg ->
        Line(msg.title, stamp(msg.at), msg.target?.icon(), if (msg.read) "已读" else "未读") {
            open(msg)
        }
    }
}

/**
 * 嵌入式个人收件箱：不重复绘制页面顶栏，供通知中心 Hub 直接嵌入。
 * 保留增量加载、全部已读、点击已读与深链跳转能力；所有状态与回调由外层提供。
 */
@Composable
fun NotificationsScreen(
    messages: List<Notice>,
    busy: Boolean,
    error: String,
    more: Boolean,
    markingAll: Boolean,
    onOpen: (Notice) -> Unit,
    onMarkAllRead: () -> Unit,
    onLoadMore: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalHomeTokens.current
    val unread = messages.count { !it.read }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Title("我的提醒", "仅显示与当前账号和权限相关的消息。点按消息标为已读并跳转到对应页面。")
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "未读 $unread · 共 ${messages.size} 条",
                Modifier.weight(1f),
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        fontFamily = HomeMonoFont,
                    ),
                color = if (unread > 0) tokens.accent else tokens.textTertiary,
            )
            TextButton(onClick = onRefresh, enabled = !busy) {
                Text("刷新", style = MaterialTheme.typography.labelSmall)
            }
            OutlinedButton(
                onClick = onMarkAllRead,
                enabled = unread > 0 && !markingAll && !busy,
                shape = RoundedCornerShape(tokens.controlRadius),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    if (markingAll) "处理中…" else "全部已读",
                    style = MaterialTheme.typography.labelSmall,
                    color =
                        if (unread > 0 && !markingAll && !busy) tokens.accent
                        else tokens.textTertiary,
                )
            }
        }
        if (error.isNotBlank()) FailureLine(error, onRefresh)
        if (busy && messages.isEmpty()) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取个人提醒")
        }
        if (!busy && error.isBlank() && messages.isEmpty()) Blank("暂无个人提醒")
        messages.forEach { msg ->
            key("notice-${msg.id}") {
                HomeCard(
                    onClick = { onOpen(msg) },
                    accentBarColor = if (msg.read) tokens.border else tokens.accent,
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        HomeStatusLamp(
                            color = if (msg.read) tokens.textTertiary else tokens.accent,
                            size = 8.dp,
                        )
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                msg.title.ifBlank { "提醒 #${msg.id}" },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = tokens.textPrimary,
                                maxLines = 3,
                            )
                            val meta =
                                buildList {
                                        if (msg.category.isNotBlank()) add(msg.category)
                                        add(stamp(msg.at))
                                    }
                                    .joinToString(" · ")
                            Text(
                                meta,
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont,
                                    ),
                                color = tokens.textTertiary,
                                maxLines = 1,
                            )
                        }
                        Column(
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            HomeBadge(
                                text = if (msg.read) "已读" else "未读",
                                color = if (msg.read) tokens.textTertiary else tokens.accent,
                                dot = !msg.read,
                                mono = true,
                            )
                            msg.target?.let { target ->
                                Icon(
                                    target.icon(),
                                    target.label,
                                    Modifier.size(18.dp),
                                    tint = tokens.textSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (more) {
            OutlinedButton(
                onClick = onLoadMore,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(tokens.controlRadius),
            ) {
                Text("加载更多", color = if (busy) tokens.textTertiary else tokens.accent)
            }
        }
        if (busy && messages.isNotEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
fun Notifications(
    opted: Boolean,
    status: String,
    push: Boolean,
    distributors: List<String>,
    canNotify: () -> Boolean,
    enable: (Boolean, String?) -> Unit,
    feedback: (String) -> Unit,
) {
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) enable(true, null) else feedback("通知未获允许，仍可在收件箱中查看")
        }

    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("家庭提醒", Modifier.weight(1f), fontWeight = FontWeight.Bold)
            Switch(
                opted,
                { on ->
                    if (!on || canNotify()) enable(on, null)
                    else if (Build.VERSION.SDK_INT >= 33)
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else feedback("请在系统设置中允许通知")
                },
            )
        }
        Caption("定期检查个人收件箱。锁屏上隐藏消息内容，实际送达时间取决于系统调度。")
        if (opted) {
            if (!canNotify()) Caption("请在系统设置中允许通知", accent = palette.tertiary)
            when {
                !push -> Caption("服务端尚未开启实时推送")
                distributors.isEmpty() -> Caption("安装 UnifiedPush 分发器后可启用实时提醒")
                else -> {
                    Caption(status.ifBlank { "选择受信任的分发器开启即时提醒。推送仅用于唤醒同步。" })
                    distributors.forEach { provider ->
                        OutlinedButton({ enable(true, provider) }) { Text(provider) }
                    }
                }
            }
        }
    }
}
