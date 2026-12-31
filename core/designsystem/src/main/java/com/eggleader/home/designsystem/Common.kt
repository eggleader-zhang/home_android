package com.eggleader.home.designsystem

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import kotlinx.coroutines.*
import org.json.JSONObject

/** 小节标题与说明，兼容旧签名。 */
@Composable
fun Section(text: String, note: String = "") {
    val tokens = LocalHomeTokens.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!tokens.isLiquid) {
                Box(Modifier.width(3.dp).height(16.dp).background(tokens.accent))
            }
            Text(
                text,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium,
                color = tokens.textPrimary,
            )
        }
        Detail(note)
    }
}

/** 辅助说明与错误文本。 */
@Composable
fun Detail(text: String, error: Boolean = false) {
    val tokens = LocalHomeTokens.current
    if (text.isNotBlank())
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (error) tokens.danger else tokens.textSecondary,
        )
}

/** 通用卡片：保持旧签名的同时切换到双主题卡片容器。 */
@Composable
fun SurfaceCard(
    modifier: Modifier = Modifier,
    click: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    HomeCard(modifier = modifier, onClick = click, content = content)
}

/** 可横向滚动的筛选选项，统一切换到主题圆角与配色。 */
@Composable
fun <T> Chips(choices: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.controlRadius)
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        choices.forEach { (key, text) ->
            val active = selected == key
            val itemModifier =
                Modifier
                    .clip(shape)
                    .background(if (active) tokens.bgActive else tokens.bgInner)
                    .border(1.dp, if (active) tokens.accent else tokens.border, shape)
                    .clickable { onSelect(key) }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            Text(
                text,
                itemModifier,
                color = if (active) tokens.accent else tokens.textSecondary,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1,
            )
        }
    }
}

/** 开关行。 */
@Composable
fun Toggle(label: String, checked: Boolean, enabled: Boolean = true, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, set, enabled = enabled)
    }
}

/** 操作行：保留原有参数，徽标使用主题强调色与等宽字体。 */
@Composable
fun ActionLine(
    label: String,
    detail: String = "",
    badge: String = "",
    click: (() -> Unit)? = null,
) {
    val tokens = LocalHomeTokens.current
    SurfaceCard(click = click) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    label,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.textPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Detail(detail)
            }
            if (badge.isNotBlank())
                Text(
                    badge,
                    Modifier.widthIn(max = 108.dp),
                    color = tokens.accent,
                    style =
                        MaterialTheme.typography.labelLarge.copy(
                            fontFamily = HomeMonoFont,
                        ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
        }
    }
}

/** 行内失败提示与重试按钮。 */
@Composable
fun FailureLine(text: String, retry: () -> Unit) {
    val tokens = LocalHomeTokens.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), color = tokens.danger)
        TextButton(retry) { Text("重试") }
    }
}

/** 确认弹窗：使用主题对话框底色与圆角。 */
@Composable
fun Confirm(
    title: String,
    detail: String,
    approve: String,
    dismiss: () -> Unit,
    execute: () -> Unit,
    decline: String = "取消",
) {
    val tokens = LocalHomeTokens.current
    AlertDialog(
        onDismissRequest = dismiss,
        containerColor = tokens.bgDialog,
        shape = RoundedCornerShape(tokens.cardRadius),
        title = { Text(title) },
        text = { Text(detail, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { Button(execute) { Text(approve) } },
        dismissButton = { TextButton(dismiss) { Text(decline) } },
    )
}

/** 远程数据读取与周期刷新容器，保持原有行为不变。 */
@Composable
fun Remote(
    family: Family,
    path: String,
    refresh: Any = 0,
    period: Long = 0,
    emptyIfUnavailable: Boolean = false,
    fetch: (suspend () -> JSONObject)? = null,
    clearOnError: Boolean = false,
    initialRead: (suspend ((JSONObject) -> Unit) -> JSONObject)? = null,
    content: @Composable (JSONObject) -> Unit,
) {
    val owner = LocalLifecycleOwner.current
    var attempt by remember(path) { mutableIntStateOf(0) }
    var value by remember(family, path) { mutableStateOf<JSONObject?>(null) }
    var error by remember(family, path) { mutableStateOf("") }
    var busy by remember(path) { mutableStateOf(true) }
    LaunchedEffect(family, path, attempt, refresh, owner, period) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            do {
                busy = value == null
                try {
                    val result = when {
                        initialRead != null && value == null -> initialRead { first ->
                            ensureActive()
                            value = first
                            busy = false
                        }
                        fetch != null -> fetch()
                        else -> family.read(path)
                    }
                    ensureActive()
                    value = result
                    error = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (clearOnError || (e is Fault && e.status in setOf(401, 403, 404, 410)))
                        value = null
                    error = e.friendly()
                } finally {
                    busy = false
                }
                if (period > 0) delay(period)
            } while (period > 0 && isActive)
        }
    }
    if (busy && !emptyIfUnavailable) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (error.isNotEmpty() && !emptyIfUnavailable)
        FailureLine(error + if (value != null) " · 上次记录" else "") { attempt++ }
    value?.let { content(it) }
}

/** 页面或弹窗标题栏，保留返回、附加操作与刷新能力。 */
@Composable
fun Headline(
    title: String,
    back: (() -> Unit)? = null,
    refresh: (() -> Unit)? = null,
    extra: @Composable RowScope.() -> Unit = {},
) {
    val tokens = LocalHomeTokens.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back != null)
            IconButton(back) {
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                    "返回上一页",
                    tint = tokens.textSecondary,
                )
            }
        Text(
            title,
            Modifier.weight(1f),
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleLarge,
            color = tokens.textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        extra()
        if (refresh != null)
            IconButton(refresh) {
                Icon(Icons.Rounded.Refresh, "更新内容", tint = tokens.textSecondary)
            }
    }
}
