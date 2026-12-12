package com.eggleader.home.dashboard

import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
            title = { Text("放弃首页调整？") },
            text = { Text("未保存的排列和显示设置会丢失。") },
            confirmButton = { TextButton(close) { Text("放弃更改") } },
            dismissButton = { TextButton({ confirm = false }) { Text("继续编辑") } },
        )
    Dialog(exit, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 620.dp).fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(exit, enabled = !saving) { Icon(Icons.Rounded.Close, "关闭编辑") }
                    Text(
                        "编辑首页",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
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
                        Text("恢复默认")
                    }
                }
                Text("拖动左侧手柄调整顺序，也可使用上下箭头。", style = MaterialTheme.typography.bodyMedium)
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
                        Surface(
                            Modifier.fillMaxWidth()
                                .then(
                                    if (motion) Modifier.animateItem(placementSpec = tween(180))
                                    else Modifier
                                ),
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Column(Modifier.padding(8.dp)) {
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
                                    )
                                    Text(
                                        title,
                                        Modifier.weight(1f),
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    IconButton({ shift(-1) }, enabled = index > 0) {
                                        Icon(Icons.Rounded.ArrowUpward, "上移$title")
                                    }
                                    IconButton({ shift(1) }, enabled = index < visible.lastIndex) {
                                        Icon(Icons.Rounded.ArrowDownward, "下移$title")
                                    }
                                }
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    TextButton({
                                        draft = draft.edit(card.copy(compact = !card.compact))
                                    }) {
                                        Text(if (card.compact) "设为展开" else "设为紧凑")
                                    }
                                    TextButton(
                                        { draft = draft.edit(card.copy(hidden = true)) },
                                        Modifier.semantics { contentDescription = "隐藏$title" },
                                    ) {
                                        Text("隐藏")
                                    }
                                }
                            }
                        }
                    }
                    if (all.any { it.hidden })
                        item { Text("添加卡片", style = MaterialTheme.typography.titleMedium) }
                    items(all.filter { it.hidden }, key = { "hidden" + it.id }) { card ->
                        OutlinedButton(
                            { draft = draft.edit(card.copy(hidden = false)) },
                            Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.Add, null)
                            Text(names.getValue(card.id))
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
                            Text("仅存本机")
                        }
                    Button({ save(draft, false) }, Modifier.weight(1f), enabled = !saving) {
                        Text(if (cloud) "保存并同步" else "保存")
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
    fun preview(layout: CardLayout) =
        layout.cards
            .filter { !it.hidden && it.id in names }
            .joinToString("、") { names.getValue(it.id) + if (it.compact) "（紧凑）" else "" }
            .ifBlank { "全部隐藏" }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text("其他设备已调整首页") },
        text = {
            LazyColumn {
                item {
                    Text("云端布局 · 第 " + other.revision + " 版", fontWeight = FontWeight.Bold)
                    Text(preview(other))
                    Spacer(Modifier.height(12.dp))
                    Text("本机预览", fontWeight = FontWeight.Bold)
                    Text(preview(mine))
                }
            }
        },
        confirmButton = { Button(overwrite) { Text("用本机覆盖云端") } },
        dismissButton = { TextButton(adopt) { Text("用云端布局") } },
    )
}
