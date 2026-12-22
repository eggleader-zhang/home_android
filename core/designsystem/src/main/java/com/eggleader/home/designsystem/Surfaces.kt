package com.eggleader.home.designsystem

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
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
        Page.Devices -> Icons.Rounded.Dns
        Page.Automation -> Icons.Rounded.Schedule
    }

/** 辅助说明文字：统一使用当前主题的次级文字色。 */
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

/** 小节标题：标题与说明按主题令牌排版。 */
@Composable
fun Title(text: String, sub: String = "") {
    val tokens = LocalHomeTokens.current
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = tokens.textPrimary,
        )
        Caption(sub)
    }
}

/** 语义标签：Cyberpunk 直角、Liquid 圆角，保留旧签名。 */
@Composable
fun Tag(text: String, color: Color = palette.primary) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.controlRadius)
    Text(
        text,
        Modifier.clip(shape)
            .background(color.copy(alpha = .12f))
            .border(1.dp, color.copy(alpha = .36f), shape)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        color = color,
        style =
            MaterialTheme.typography.labelMedium.copy(
                fontFamily = HomeMonoFont,
                fontWeight = FontWeight.SemiBold,
            ),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 通用面板：使用令牌的卡片底色、圆角和描边。 */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    onTap: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    HomeCard(modifier = modifier, onClick = onTap, content = content)
}

/** 列表行：保留图标、标题、说明、状态与点击行为。 */
@Composable
fun Line(
    title: String,
    note: String = "",
    icon: ImageVector? = null,
    status: String = "",
    tap: (() -> Unit)? = null,
) {
    val tokens = LocalHomeTokens.current
    Panel(onTap = tap) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (icon != null) Icon(icon, null, tint = tokens.accent)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    title.ifBlank { "未命名" },
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.textPrimary,
                )
                Caption(note)
            }
            if (status.isNotBlank()) Box(Modifier.widthIn(max = 106.dp)) { Tag(status) }
            if (tap != null)
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    null,
                    Modifier.size(18.dp),
                    tint = tokens.textSecondary,
                )
        }
    }
}

/** 空状态占位。 */
@Composable
fun Blank(text: String = "暂无记录") {
    Box(Modifier.fillMaxWidth().padding(vertical = 30.dp), contentAlignment = Alignment.Center) {
        Caption(text)
    }
}

/** 失败提示面板。 */
@Composable
fun Failure(text: String, retry: () -> Unit) {
    val tokens = LocalHomeTokens.current
    Panel {
        Caption(text, accent = tokens.danger)
        OutlinedButton(retry) { Text("重新加载") }
    }
}

/** 兼容旧代码的 Material 配色快捷入口，已随主题令牌同步。 */
val palette: ColorScheme
    @Composable get() = MaterialTheme.colorScheme
