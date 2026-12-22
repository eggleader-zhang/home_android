package com.eggleader.home.dashboard

import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.eggleader.home.designsystem.*
import com.eggleader.home.model.*

@Composable
fun LayoutEditor(
    initial: CardLayout,
    names: Map<String, String>,
    motion: Boolean,
    cloud: Boolean,
    saving: Boolean,
    close: () -> Unit,
    save: (CardLayout, Boolean) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    var draft by remember { mutableStateOf(initial) }
    var confirm by remember { mutableStateOf(false) }
    val exit = {
        if (!saving) {
            if (draft == initial) close() else confirm = true
        }
    }
    if (confirm)
        AlertDialog(
            onDismissRequest = { confirm = false },
            containerColor = tokens.bgDialog,
            shape = RoundedCornerShape(tokens.cardRadius),
            title = { Text("放弃首页调整？", color = tokens.textPrimary) },
            text = { Text("未保存的排列和显示设置会丢失。", color = tokens.textSecondary) },
            confirmButton = {
                TextButton(close) { Text("放弃更改", color = tokens.danger) }
            },
            dismissButton = {
                TextButton({ confirm = false }) { Text("继续编辑", color = tokens.accent) }
            },
        )
    Dialog(exit, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.widthIn(max = 620.dp).fillMaxSize(),
            color = tokens.bgApp,
            contentColor = tokens.textPrimary,
        ) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(exit, enabled = !saving) {
                        Icon(Icons.Rounded.Close, "关闭编辑", tint = tokens.textPrimary)
                    }
                    Text(
                        "编辑首页",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    TextButton({
                        draft =
                            CardLayout(
                                initial.revision,
                                CardLayout.defaults +
                                    initial.cards.filter { c ->
                                        CardLayout.defaults.none { it.id == c.id }
                                    },
                            )
                    }) {
                        Text("恢复默认", color = tokens.accent)
                    }
                }
                Text(
                    "拖动左侧手柄调整顺序，也可使用上下箭头。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary,
                )
                val all = draft.cards.filter { it.id in names }
                val visible = all.filterNot { it.hidden }
                LazyColumn(
                    Modifier.weight(1f).padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(visible, key = { _, it -> it.id }) { index, card ->
                        val title = names.getValue(card.id)
                        val latest by rememberUpdatedState(visible)
                        fun shift(by: Int) {
                            val next =
                                latest.getOrNull(latest.indexOfFirst { it.id == card.id } + by)
                                    ?: return
                            val source = draft.cards.indexOfFirst { it.id == card.id }
                            draft = draft.move(card.id, draft.cards.indexOf(next) - source)
                        }
                        HomeCard(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .then(
                                        if (motion) Modifier.animateItem(placementSpec = tween(180))
                                        else Modifier
                                    ),
                            accentBarColor = tokens.accent,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Rounded.DragHandle,
                                    "拖动$title",
                                    Modifier.size(48.dp)
                                        .pointerInput(card.id) {
                                            var drag = 0f
                                            detectDragGestures(onDragStart = { drag = 0f }) {
                                                change,
                                                delta ->
                                                change.consume()
                                                drag += delta.y
                                                if (kotlin.math.abs(drag) > 84.dp.toPx()) {
                                                    shift(if (drag < 0) -1 else 1)
                                                    drag = 0f
                                                }
                                            }
                                        }
                                        .padding(12.dp),
                                    tint = tokens.textSecondary,
                                )
                                Column(
                                    Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        title,
                                        fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = tokens.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    HomeBadge(
                                        text = if (card.compact) "紧凑" else "展开",
                                        color = if (card.compact) tokens.warning else tokens.accent,
                                        mono = true,
                                    )
                                }
                                IconButton({ shift(-1) }, enabled = index > 0) {
                                    Icon(
                                        Icons.Rounded.ArrowUpward,
                                        "上移$title",
                                        tint =
                                            if (index > 0) tokens.textPrimary
                                            else tokens.textTertiary,
                                    )
                                }
                                IconButton({ shift(1) }, enabled = index < visible.lastIndex) {
                                    Icon(
                                        Icons.Rounded.ArrowDownward,
                                        "下移$title",
                                        tint =
                                            if (index < visible.lastIndex) tokens.textPrimary
                                            else tokens.textTertiary,
                                    )
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton({
                                    draft = draft.edit(card.copy(compact = !card.compact))
                                }) {
                                    Text(
                                        if (card.compact) "设为展开" else "设为紧凑",
                                        color = tokens.accent,
                                    )
                                }
                                TextButton(
                                    { draft = draft.edit(card.copy(hidden = true)) },
                                    Modifier.semantics { contentDescription = "隐藏$title" },
                                ) {
                                    Text("隐藏", color = tokens.warning)
                                }
                            }
                        }
                    }
                    if (all.any { it.hidden })
                        item {
                            Text(
                                "添加卡片",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = tokens.textPrimary,
                            )
                        }
                    items(all.filter { it.hidden }, key = { "hidden" + it.id }) { card ->
                        OutlinedButton(
                            { draft = draft.edit(card.copy(hidden = false)) },
                            Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.Add, null, tint = tokens.accent)
                            Spacer(Modifier.width(6.dp))
                            Text(names.getValue(card.id), color = tokens.textPrimary)
                        }
                    }
                }
                if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(
                    Modifier.padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (cloud)
                        OutlinedButton(
                            { save(draft, true) },
                            Modifier.weight(1f),
                            enabled = !saving,
                        ) {
                            Text("仅存本机", color = tokens.textPrimary)
                        }
                    Button({ save(draft, false) }, Modifier.weight(1f), enabled = !saving) {
                        Text(if (cloud) "保存并同步" else "保存", color = tokens.textOnAccent)
                    }
                }
            }
        }
    }
}

@Composable
fun LayoutConflict(
    mine: CardLayout,
    other: CardLayout,
    names: Map<String, String>,
    adopt: () -> Unit,
    overwrite: () -> Unit,
    cancel: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    fun preview(layout: CardLayout) =
        layout.cards
            .filter { !it.hidden && it.id in names }
            .joinToString("、") { names.getValue(it.id) + if (it.compact) "（紧凑）" else "" }
            .ifBlank { "全部隐藏" }
    AlertDialog(
        onDismissRequest = cancel,
        containerColor = tokens.bgDialog,
        shape = RoundedCornerShape(tokens.cardRadius),
        title = { Text("其他设备已调整首页", color = tokens.textPrimary) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    HomeCard(accentBarColor = tokens.accent) {
                        Text(
                            "云端布局 · 第 " + other.revision + " 版",
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleSmall,
                            color = tokens.textPrimary,
                        )
                        Text(
                            preview(other),
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.textSecondary,
                        )
                    }
                }
                item {
                    HomeCard(accentBarColor = tokens.purple) {
                        Text(
                            "本机预览",
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleSmall,
                            color = tokens.textPrimary,
                        )
                        Text(
                            preview(mine),
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.textSecondary,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(overwrite) { Text("用本机覆盖云端", color = tokens.textOnAccent) }
        },
        dismissButton = {
            TextButton(adopt) { Text("用云端布局", color = tokens.accent) }
        },
    )
}
