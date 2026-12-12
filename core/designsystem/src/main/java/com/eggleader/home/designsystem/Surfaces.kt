package com.eggleader.home.designsystem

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

val palette: ColorScheme
    @Composable get() = MaterialTheme.colorScheme
