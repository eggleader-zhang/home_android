package com.eggleader.home.designsystem

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

@Composable
fun Section(text: String, note: String = "") {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
        Detail(note)
    }
}

@Composable
fun Detail(text: String, error: Boolean = false) {
    if (text.isNotBlank())
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color =
                if (error) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
        )
}

@Composable
fun SurfaceCard(
    modifier: Modifier = Modifier,
    click: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(
            Modifier.then(if (click == null) Modifier else Modifier.clickable(onClick = click))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
fun <T> Chips(choices: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        choices.forEach { (key, text) ->
            FilterChip(selected == key, { onSelect(key) }, label = { Text(text) })
        }
    }
}

@Composable
fun Toggle(label: String, checked: Boolean, enabled: Boolean = true, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, set, enabled = enabled)
    }
}

@Composable
fun ActionLine(
    label: String,
    detail: String = "",
    badge: String = "",
    click: (() -> Unit)? = null,
) {
    SurfaceCard(click = click) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    label,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Detail(detail)
            }
            if (badge.isNotBlank())
                Text(
                    badge,
                    Modifier.widthIn(max = 108.dp),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge,
                )
        }
    }
}

@Composable
fun FailureLine(text: String, retry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
        TextButton(retry) { Text("重试") }
    }
}

@Composable
fun Confirm(
    title: String,
    detail: String,
    approve: String,
    dismiss: () -> Unit,
    execute: () -> Unit,
    decline: String = "取消",
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(detail, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { Button(execute) { Text(approve) } },
        dismissButton = { TextButton(dismiss) { Text(decline) } },
    )
}

@Composable
fun Remote(
    family: Family,
    path: String,
    refresh: Any = 0,
    period: Long = 0,
    emptyIfUnavailable: Boolean = false,
    fetch: (suspend () -> JSONObject)? = null,
    clearOnError: Boolean = false,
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
                    val result = if (fetch != null) fetch() else family.read(path)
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

@Composable
fun Headline(
    title: String,
    back: (() -> Unit)? = null,
    refresh: (() -> Unit)? = null,
    extra: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back != null) IconButton(back) { Icon(Icons.Rounded.KeyboardArrowLeft, "返回上一页") }
        Text(
            title,
            Modifier.weight(1f),
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        extra()
        if (refresh != null) IconButton(refresh) { Icon(Icons.Rounded.Refresh, "更新内容") }
    }
}
