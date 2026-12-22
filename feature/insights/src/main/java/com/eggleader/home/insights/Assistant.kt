package com.eggleader.home.insights

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@Composable
internal fun Ask(i: Insights) {
    val tokens = LocalHomeTokens.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var text by remember(i) { mutableStateOf("") }
    var question by remember(i) { mutableStateOf<Question?>(null) }
    var reason by remember(i) { mutableStateOf("") }
    var counter by remember(i) { mutableIntStateOf(0) }
    fun accessible(topic: Topic) =
        i.family.can(topic.permission) &&
            (topic.permission != "MEDIA_DISCOVERY_READ" || i.family.supports("media"))
    fun submit(value: String) {
        focus.clearFocus(force = true)
        keyboard?.hide()
        val q = classify(value)
        question = null
        reason =
            when {
                q == null -> "仅支持下方的只读查询。没有发送问题，也没有执行操作。"
                !accessible(q.topic) -> "当前账号没有这项查询权限"
                else -> {
                    question = q
                    counter++
                    ""
                }
            }
    }
    HomeCard(accentBarColor = tokens.accent) {
        Section("问一问", "在本机识别提问，只发送查询类型、时段和所选作品。不会保存对话。")
        OutlinedTextField(
            text,
            {
                text = it.take(150)
                question = null
                reason = ""
            },
            Modifier.fillMaxWidth(),
            label = { Text("输入问题") },
            placeholder = { Text("《剧名》还缺哪几集") },
            singleLine = true,
            keyboardOptions =
                androidx.compose.foundation.text.KeyboardOptions(
                    imeAction = androidx.compose.ui.text.input.ImeAction.Search
                ),
            keyboardActions =
                androidx.compose.foundation.text.KeyboardActions(onSearch = { submit(text) }),
        )
        Button({ submit(text) }, enabled = text.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text("查询", color = tokens.textOnAccent)
        }
        Detail(reason, true)
        if (question != null)
            TextButton({
                text = ""
                question = null
            }) {
                Text("换个问题", color = tokens.accent)
            }
        else
            Topic.entries
                .filter { accessible(it) }
                .forEach { topic ->
                    OutlinedButton(
                        {
                            text = topic.sample
                            submit(text)
                        },
                        Modifier.fillMaxWidth(),
                    ) {
                        Text(topic.sample)
                    }
                }
    }
    val q = question ?: return
    Remote(i.family, q.route(i.timezone), counter to i.tick) { data ->
        val source = data.text("source")
        val rows = data.rows()
        val range =
            if (q.topic == Topic.LIBRARY || q.topic == Topic.USAGE)
                i.time(data.optLong("start")) + " – "
            else ""
        Section(
            data.text("title", q.topic.sample.replace("今天", if (q.days == 7) "近 7 天" else "今天")),
            source + "\n" + range + i.time(data.optLong("at")) + " · " + i.timezone,
        )
        if (data.optBoolean("partial")) Detail("结果不完整，部分记录缺测或不可比较。")
        if (data.has("choices")) {
            if (data.rows("choices").isEmpty()) Detail("没有匹配的订阅，请核对剧名") else Detail("请选一部已订阅的剧集")
            data.rows("choices").forEach { choice ->
                ActionLine(choice.text("title"), "TMDB " + choice.text("tmdb_id"), "查询") {
                    question = q.copy(title = "", subscription = choice.optLong("id"))
                }
            }
        } else if (rows.isEmpty()) {
            Detail(
                when (q.topic) {
                    Topic.LIBRARY -> "时段内没有已完成的入库记录"
                    Topic.WAITING -> "当前没有在线开发机等待输入"
                    Topic.MISSING -> "未查到缺集记录，请以最近一次完整扫描为准"
                    Topic.USAGE -> "暂无可比较的有效样本。滑动窗口不参与排名。"
                }
            )
        } else
            when (q.topic) {
                Topic.LIBRARY ->
                    rows.take(50).forEach { r ->
                        ActionLine(r.text("title"), r.text("episode"), "入库记录") {
                            i.workflow(r.optLong("run"))
                        }
                    }
                Topic.MISSING ->
                    rows.take(50).forEach { r ->
                        val state =
                            when (r.text("status")) {
                                "missing" -> "已确认缺失"
                                "upcoming" -> "未播"
                                "pending" -> "下载中"
                                "awaiting_import" -> "等待入库"
                                "indexed_pending" -> "等待媒体库确认"
                                "failed" -> "流程失败"
                                "aired" -> "已播待核实"
                                else -> "待核实"
                            }
                        ActionLine(r.text("key") + " · " + state, r.text("date", "日期未知"), "追踪详情") {
                            i.subscription(r.optLong("id"))
                        }
                    }
                Topic.WAITING ->
                    rows.forEach { r ->
                        ActionLine(
                            r.text("device"),
                            "已等候 " + duration(r.optLong("duration")),
                            "时间线",
                        ) {
                            i.inspect(r.text("device_id"))
                        }
                    }
                Topic.USAGE ->
                    rows.forEach { group ->
                        SurfaceCard {
                            Section(group.text("group"), "只在同组内按已观测消耗排序")
                            group.rows("leaders").forEachIndexed { n, e ->
                    Text(
                        "${n+1}   " + e.text("name") + " · " + e.amount(),
                        fontWeight = FontWeight.Medium,
                        style =
                            MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = HomeMonoFont
                            ),
                        color = tokens.textPrimary,
                    )
                                Detail(
                                    e.text("provider") +
                                        " · " +
                                        e.text("window") +
                                        " · " +
                                        e.cover() +
                                        " · " +
                                        i.time(e.optLong("at"))
                                )
                            }
                            TextButton({
                            i.days = q.days
                                i.trendTab = "用量趋势"
                                i.tab = "趋势日报"
                        }) {
                                Text("查看用量趋势", color = tokens.accent)
                            }
                        }
                    }
            }
        if (rows.size > 50 && q.topic in setOf(Topic.LIBRARY, Topic.MISSING))
            Detail("仅展示前 50 条，完整记录可在影视页查看")
    }
}

@Composable
fun AskShortcut(i: Insights, open: () -> Unit) {
    if (!i.family.supports("insights")) return
    val tokens = LocalHomeTokens.current
    val hub = i.family.can("HOME_HUB_READ")
    if (!hub && (!i.family.can("MEDIA_DISCOVERY_READ") || !i.family.supports("media"))) return
    var show by remember { mutableStateOf(false) }
    HomeCard(
        accentBarColor = tokens.accent,
        onClick = {
            if (hub) {
                i.tab = "问一问"
                open()
            } else show = true
        },
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.QuestionAnswer, null, tint = tokens.accent)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "问一问",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                Text(
                    "本机识别只读查询，不保存对话",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textSecondary,
                )
            }
            Icon(
                Icons.Rounded.ChevronRight,
                null,
                tint = tokens.textSecondary,
            )
        }
    }
    if (show)
        AlertDialog(
            onDismissRequest = { show = false },
            containerColor = tokens.bgDialog,
            shape =
                androidx.compose.foundation.shape.RoundedCornerShape(tokens.cardRadius),
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Ask(i)
                }
            },
            confirmButton = {
                TextButton({ show = false }) { Text("关闭", color = tokens.accent) }
            },
        )
}
