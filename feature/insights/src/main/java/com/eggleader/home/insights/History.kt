package com.eggleader.home.insights

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

@Composable
internal fun Trends(i: Insights, version: Any, live: Boolean) {
    Section("已观测用量", "点选时段可查原始样本。空白代表未测得变化，共享窗口在排名时去重。")
    Results(
        i,
        "mobile/ai/usage?days=${i.days}&timezone=${i.zone}",
        refresh = version,
        period = 60000,
    ) { data ->
        if (data.rows().isEmpty()) ActionLine("还没有可展示的样本", "从启用采集后的首次有效查询开始记录。打开此页不会请求服务商。")
        data.rows().forEach { v ->
            key(v.text("account"), v.text("window"), i.days) {
                SurfaceCard {
                    Section(
                        v.text("name") + " · " + v.text("window"),
                        v.text("provider") +
                            " · " +
                            friendlyState(v.text("status")) +
                            " · " +
                            i.time(v.optLong("at")),
                    )
                    val rolling = !v.optBoolean("comparable")
                    val observed = if (rolling) "净变化" else "已观测消耗"
                    Text(
                        "$observed  " + v.amount(),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Detail(v.cover() + " · " + duration(v.optLong("seconds")))
                    if (rolling) Detail("滑动或不限量窗口，无法比较实际消耗")
                    else {
                        val prev = v.optJSONObject("previous")
                        if (prev != null && !prev.isNull("amount")) {
                            Detail("上一时段 " + prev.amount(meta = v) + " · " + prev.cover())
                            if (!v.isNull("delta"))
                                Detail(
                                    "同等覆盖时长变化 " +
                                        (if (v.optDouble("delta") > 0) "+" else "") +
                                        v.amount("delta")
                                )
                            else Detail("有效测量时长不同，暂不计算变化")
                        } else Detail("暂无可比基期")
                    }
                    if (v.optLong("reset") > 0) Detail("重置于 " + i.time(v.optLong("reset")))
                    if (!v.isNull("remaining")) Detail("剩余 " + v.amount("remaining"))
                    if (live && data.optBoolean("enabled") && v.text("status") == "ok") {
                        v.optJSONObject("estimate")?.let { e ->
                            Text(
                                v.rateText(),
                                color =
                                    if (v.optBoolean("warning")) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.primary,
                            )
                            Detail(
                                "最近 ${e.optInt("samples")} 次有效测量 · 每小时 " + e.amount("per_hour", v)
                            )
                        }
                    }
                    Bars(i, v)
                }
            }
        }
    }
}

@Composable
private fun Bars(i: Insights, meta: JSONObject) {
    val points = meta.rows("buckets")
    if (points.isEmpty()) return
    var focused by remember { mutableIntStateOf(-1) }
    val peak = points.maxOf { abs(it.optDouble("amount", 0.0)) }.coerceAtLeast(1.0)
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        points.forEachIndexed { index, b ->
            val amount = b.optDouble("amount", 0.0)
            val bar = (abs(amount) / peak).toFloat()
            val selected = index == focused
            val hue =
                when {
                    b.isNull("amount") -> colors.outlineVariant
                    amount < 0 -> colors.tertiary
                    else -> colors.primary
                }
            Column(
                Modifier.width(56.dp)
                    .background(
                        if (selected) colors.secondaryContainer
                        else colors.surfaceVariant.copy(alpha = .4f),
                        RoundedCornerShape(8.dp),
                    )
                    .clickable { focused = if (selected) -1 else index }
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.height(70.dp), contentAlignment = Alignment.BottomCenter) {
                    Box(
                        Modifier.width(18.dp)
                            .height(if (b.isNull("amount")) 1.dp else (3f + 67f * bar).dp)
                            .background(hue, RoundedCornerShape(6.dp))
                    )
                }
                Text(b.text("label"), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    points.getOrNull(focused)?.let { b ->
        Text(
            b.text("label") + " · " + b.amount(meta = meta) + " · " + b.cover(),
            fontWeight = FontWeight.Medium,
        )
        val route =
            "mobile/ai/usage?grain=sample&account=" +
                query(meta.text("account")) +
                "&window=" +
                query(meta.text("window")) +
                "&timezone=${i.zone}&start=${b.optLong("start")}&end=${b.optLong("end")}"
        Results(i, route, 6) { raw ->
            if (raw.rows().isEmpty()) Detail("这个时段没有采样记录")
            raw.rows().forEach { r ->
                val v = r.rows("values").firstOrNull()
                val info =
                    when {
                        v == null -> "缺少此窗口"
                        !v.isNull("used") -> "已用 " + v.amount("used")
                        !v.isNull("remaining") -> "剩余 " + v.amount("remaining")
                        !v.isNull("bp") -> "剩余 ${v.optInt("bp")/100.0}%"
                        else -> "未提供读数"
                    }
                Detail(
                    i.time(r.optLong("at")) +
                        " · " +
                        friendlyState(v?.text("status") ?: r.text("status")) +
                        " · " +
                        info
                )
            }
        }
    }
}

@Composable
internal fun Devices(i: Insights, version: Any) {
    Remote(i.family, "mobile/ai/devices", version, period = 30000) { data ->
        val devices = data.rows()
        if (devices.isEmpty()) Detail("暂无开发机上报")
        devices.forEach { d ->
            val id = d.text("id")
            val selected = i.device == id
            ActionLine(
                d.text("name"),
                friendlyState(d.text("state")) +
                    " · " +
                    i.time(d.optLong("at")) +
                    "\n${d.rows("tasks").size} 项任务",
                if (selected) "收起" else "展开",
            ) {
                i.device = if (selected) "" else id
            }
            if (selected) {
                if (d.rows("tasks").isNotEmpty())
                    SurfaceCard {
                        Section("当前任务", "按最近上报计时")
                        d.rows("tasks").forEachIndexed { index, t ->
                            Detail(
                                "任务 ${index+1} · " +
                                    friendlyState(t.text("state")) +
                                    " · 自 " +
                                    i.time(t.optLong("since")) +
                                    " · " +
                                    duration(t.optLong("duration"))
                            )
                        }
                    }
                val path =
                    "mobile/ai/timeline?device_id=" +
                        query(id) +
                        "&days=${i.days}&timezone=${i.zone}"
                Results(i, path, 10, version to data.optLong("generated")) { r ->
                    SurfaceCard {
                        Section("开发机时间线", "并发任务的运行时段只计算一次")
                        Text(
                            "忙碌 " + duration(r.optLong("busy")),
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Detail("状态未知 " + duration(r.optLong("unknown")))
                        if (r.rows().isEmpty()) Detail("这段时间尚未记录状态")
                        r.rows().forEach { e ->
                            val from = e.optLong("start")
                            val to = e.optLong("end")
                            val state = e.text("state")
                            val color =
                                when (state) {
                                    "running" -> MaterialTheme.colorScheme.primary
                                    "waiting_input" -> MaterialTheme.colorScheme.tertiary
                                    else -> MaterialTheme.colorScheme.outline
                                }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    Modifier.size(10.dp)
                                        .background(
                                            color,
                                            androidx.compose.foundation.shape.CircleShape,
                                        )
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        friendlyState(state) + " · " + duration(to - from),
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Detail(i.time(from) + " – " + i.time(to))
                                    if (e.text("agent") != "device") Detail("任务 " + e.text("agent"))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
