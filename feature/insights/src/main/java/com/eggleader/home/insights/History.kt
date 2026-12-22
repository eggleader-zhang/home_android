package com.eggleader.home.insights

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun Trends(i: Insights, version: Any, live: Boolean) {
    val tokens = LocalHomeTokens.current
    Section("已观测用量", "点选时段可查原始样本。空白代表未测得变化，共享窗口在排名时去重。")
    Results(
        i,
        "mobile/ai/usage?days=${i.days}&timezone=${i.zone}",
        refresh = version,
        period = 60000,
    ) { data ->
        if (data.rows().isEmpty())
            ActionLine("还没有可展示的样本", "从启用采集后的首次有效查询开始记录。打开此页不会请求服务商。")
        data.rows().forEach { v ->
            key(v.text("account"), v.text("window"), i.days) {
                HomeCard(accentBarColor = tokens.accent) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                v.text("name") + " · " + v.text("window"),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = tokens.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val state = v.text("status")
                            Text(
                                listOf(
                                        v.text("provider"),
                                        friendlyState(state),
                                        i.time(v.optLong("at")),
                                    )
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · "),
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.textTertiary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        HomeBadge(
                            text = friendlyState(v.text("status")),
                            color = if (v.text("status") == "ok") tokens.success else tokens.warning,
                            dot = true,
                        )
                    }
                    val rolling = !v.optBoolean("comparable")
                    val observed = if (rolling) "净变化" else "已观测消耗"
                    Text(
                        "$observed  " + v.amount(),
                        style =
                            MaterialTheme.typography.titleLarge.copy(
                                fontFamily = HomeMonoFont,
                                fontWeight = FontWeight.Bold,
                            ),
                        color = tokens.textPrimary,
                    )
                    Text(
                        v.cover() + " · " + duration(v.optLong("seconds")),
                        style =
                            MaterialTheme.typography.bodySmall.copy(
                                fontFamily = HomeMonoFont
                            ),
                        color = tokens.textSecondary,
                    )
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
                                style =
                                    MaterialTheme.typography.labelMedium.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = if (v.optBoolean("warning")) tokens.danger else tokens.accent,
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
    val tokens = LocalHomeTokens.current
    var focused by remember { mutableIntStateOf(-1) }
    val peak = points.maxOf { abs(it.optDouble("amount", 0.0)) }.coerceAtLeast(1.0)
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        points.forEachIndexed { index, b ->
            val amount = b.optDouble("amount", 0.0)
            val hasValue = !b.isNull("amount")
            val bar = (abs(amount) / peak).toFloat()
            val selected = index == focused
            val hue =
                when {
                    !hasValue -> tokens.bgTrack
                    amount < 0 -> tokens.warning
                    selected -> tokens.accent
                    else -> tokens.accent.copy(alpha = 0.72f)
                }
            val shape = RoundedCornerShape(tokens.controlRadius)
            Column(
                Modifier.width(56.dp)
                    .clip(shape)
                    .background(if (selected) tokens.bgActive else tokens.bgInner)
                    .then(
                        if (selected) Modifier.border(1.dp, tokens.accent, shape) else Modifier
                    )
                    .clickable { focused = if (selected) -1 else index }
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.height(70.dp), contentAlignment = Alignment.BottomCenter) {
                    Box(
                        Modifier.width(18.dp)
                            .height(if (!hasValue) 1.dp else (3f + 67f * bar).dp)
                            .background(hue, RoundedCornerShape(tokens.controlRadius))
                    )
                }
                Text(
                    b.text("label"),
                    style =
                        MaterialTheme.typography.labelMedium.copy(fontFamily = HomeMonoFont),
                    color = if (selected) tokens.accent else tokens.textSecondary,
                    maxLines = 1,
                )
            }
        }
    }
    points.getOrNull(focused)?.let { b ->
        Text(
            b.text("label") + " · " + b.amount(meta = meta) + " · " + b.cover(),
            style =
                MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = HomeMonoFont,
                    fontWeight = FontWeight.SemiBold,
                ),
            color = tokens.textPrimary,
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

internal fun serverNow(data: JSONObject?): Long =
    data?.optLong("generated", 0)?.takeIf { it > 0 } ?: (System.currentTimeMillis() / 1000)

internal fun normalizeDeviceState(raw: String): String =
    when (raw.lowercase(Locale.ROOT)) {
        "waiting_input",
        "waiting" -> "waiting_input"
        "running",
        "busy",
        "working" -> "running"
        "idle",
        "available",
        "ok",
        "" -> "idle"
        "offline" -> "offline"
        else -> raw.lowercase(Locale.ROOT)
    }

internal fun deviceOnline(device: JSONObject): Boolean =
    if (device.has("online")) device.optBoolean("online", true) && device.text("state") != "offline"
    else device.text("state") != "offline"

internal fun deviceStateKey(device: JSONObject): String =
    if (!deviceOnline(device)) "offline" else normalizeDeviceState(device.text("state"))

internal fun deviceStateLabel(state: String): String =
    when (state) {
        "waiting_input" -> "等待输入"
        "running" -> "忙碌"
        "idle" -> "空闲"
        "offline" -> "离线"
        else -> friendlyState(state)
    }

internal fun deviceStateColor(state: String, tokens: HomeTokens): Color =
    when (state) {
        "waiting_input" -> tokens.warning
        "offline" -> tokens.textTertiary
        else -> tokens.success
    }

internal fun formatHarness(harness: String): String =
    when {
        harness.isBlank() -> "未知来源"
        harness.equals("antigravity", ignoreCase = true) -> "AGY"
        else -> harness.uppercase(Locale.ROOT)
    }

/** 顶部横向开发机选择卡：状态灯 + 设备名 + 忙碌/等待/离线 + 心跳秒数。 */
@Composable
internal fun DeviceMiniCard(
    device: JSONObject,
    nowSeconds: Long,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val state = deviceStateKey(device)
    val color = deviceStateColor(state, tokens)
    val heartbeat = (nowSeconds - device.optLong("at")).coerceAtLeast(0)
    HomeCard(
        modifier = Modifier.width(156.dp),
        accentBarColor = color,
        focus = selected,
        onClick = onClick,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            HomeStatusLamp(color = color, size = 7.dp)
            Text(
                device.text("name").ifBlank { device.text("id", "开发机") },
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                deviceStateLabel(state),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                color = color,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            Text(
                "心跳 ${heartbeat} 秒",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                color = tokens.textTertiary,
                maxLines = 1,
            )
        }
    }
}

internal data class AgentSession(
    val deviceId: String,
    val deviceName: String,
    val harness: String,
    val project: String,
    val title: String,
    val detail: String,
    val state: String,
    val since: Long,
    val updatedAt: Long,
)

private fun agentSessions(device: JSONObject, now: Long): List<AgentSession> {
    val deviceName = device.text("name").ifBlank { device.text("id", "开发机") }
    val agents = device.rows("agents")
    if (agents.isNotEmpty())
        return agents.map { a ->
            val updated = a.optLong("updatedAt", now).takeIf { it > 0 } ?: now
            val since = a.optLong("stateSince", updated).takeIf { it > 0 } ?: updated
            AgentSession(
                deviceId = device.text("id"),
                deviceName = deviceName,
                harness = a.text("harness"),
                project = a.text("project"),
                title = a.text("title"),
                detail = a.text("detail"),
                state = normalizeDeviceState(a.text("state", "idle")),
                since = since,
                updatedAt = updated,
            )
        }
    // 兼容仅返回 tasks 的移动接口：把每个任务作为一条活跃会话展示。
    val tasks = device.rows("tasks")
    return tasks.mapIndexed { index, t ->
        val elapsed = t.optLong("duration", 0)
        val since = t.optLong("since", now - elapsed).takeIf { it > 0 } ?: now
        AgentSession(
            deviceId = device.text("id"),
            deviceName = deviceName,
            harness = "vibe",
            project = deviceName,
            title = "任务 ${index + 1}",
            detail = "",
            state = normalizeDeviceState(t.text("state", "idle")),
            since = since,
            updatedAt = since + elapsed,
        )
    }
}

@Composable
private fun AgentSessionCard(session: AgentSession, showDevice: Boolean, now: Long) {
    val tokens = LocalHomeTokens.current
    val color = deviceStateColor(session.state, tokens)
    HomeCard(accentBarColor = color) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HomeBadge(
                text = formatHarness(session.harness),
                color = tokens.purple,
                mono = true,
            )
            Text(
                session.project.ifBlank { "未命名项目" },
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            HomeBadge(
                text = deviceStateLabel(session.state),
                color = color,
                dot = true,
            )
        }
        if (session.title.isNotBlank())
            Text(
                session.title,
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        if (session.detail.isNotBlank())
            Text(
                session.detail,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (showDevice)
                Text(
                    session.deviceName,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            else Spacer(Modifier.weight(1f))
            Text(
                "持续 " + duration((now - session.since).coerceAtLeast(0)),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                color = tokens.textTertiary,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun Devices(i: Insights, version: Any) {
    val load = rememberRemote(i.family, "mobile/ai/devices", version, period = 30000) { it }
    when (load) {
        RemoteValue.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取开发机状态")
        }
        is RemoteValue.Error ->
            FailureLine("开发机状态读取失败 · ${load.message}") { i.refresh() }
        is RemoteValue.Ok -> DevicesContent(i, version, load.value)
    }
}

@Composable
private fun DevicesContent(i: Insights, version: Any, data: JSONObject) {
    val tokens = LocalHomeTokens.current
    val devices = data.rows()
    if (devices.isEmpty()) {
        HomeCard(accentBarColor = tokens.border) {
            Text(
                "暂无开发机上报",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = tokens.textPrimary,
            )
            Text(
                "开发机接入后会在心跳周期内显示状态。",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textSecondary,
            )
        }
        return
    }
    val now = serverNow(data)
    val selected = devices.firstOrNull { it.text("id") == i.device } ?: devices.first()
    val online = devices.count { deviceOnline(it) }
    val waiting = devices.count { deviceStateKey(it) == "waiting_input" }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "开发机",
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = tokens.textPrimary,
        )
        HomeBadge(text = "在线 $online", color = tokens.success, dot = true, mono = true)
        if (waiting > 0)
            HomeBadge(text = "等待 $waiting", color = tokens.warning, dot = true, mono = true)
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        devices.forEach { d ->
            val id = d.text("id")
            key(id) {
                DeviceMiniCard(d, now, selected = id == selected.text("id")) { i.device = id }
            }
        }
    }
    var aggregated by remember(i) { mutableStateOf(false) }
    HomeSectionTabs(
        items = listOf(true, false),
        selected = aggregated,
        label = { if (it) "聚合全部在线" else "仅看当前设备" },
        onSelect = { aggregated = it },
        modifier = Modifier.fillMaxWidth(),
    )
    val source =
        if (aggregated) devices.filter { deviceOnline(it) }
        else listOf(selected).filter { deviceOnline(it) }
    val sessions =
        source.flatMap { d -> agentSessions(d, now) }.sortedByDescending { it.updatedAt }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "活跃 Agent 会话",
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = tokens.textPrimary,
        )
        HomeBadge(text = "${sessions.size} 个会话", color = tokens.accent, dot = true, mono = true)
    }
    if (sessions.isEmpty()) {
        HomeCard(accentBarColor = tokens.border) {
            Text(
                "暂无活跃会话",
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textSecondary,
            )
        }
    } else {
        sessions.forEach { session ->
            key(session.deviceId, session.harness, session.since, session.state) {
                AgentSessionCard(session, aggregated, now)
            }
        }
    }
    val tasks = selected.rows("tasks")
    if (tasks.isNotEmpty()) {
        HomeCard(accentBarColor = tokens.accent) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "当前任务",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                Text(
                    selected.text("name").ifBlank { selected.text("id") },
                    style =
                        MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            tasks.forEachIndexed { index, t ->
                if (index > 0) HorizontalDivider(color = tokens.borderLight)
                val state = normalizeDeviceState(t.text("state"))
                val color = deviceStateColor(state, tokens)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HomeStatusLamp(color = color, size = 6.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "任务 ${index+1} · " + friendlyState(t.text("state")),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.textPrimary,
                        )
                        Text(
                            "自 ${i.time(t.optLong("since"))} · ${duration(t.optLong("duration"))}",
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = HomeMonoFont
                                ),
                            color = tokens.textTertiary,
                        )
                    }
                    HomeBadge(text = duration(t.optLong("duration")), color = color, mono = true)
                }
            }
        }
    }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Chips(listOf(1 to "今天", 7 to "近 7 天"), i.days) { i.days = it }
        Text(
            "按 ${i.timezone} 统计",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
            color = tokens.textTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    val path =
        "mobile/ai/timeline?device_id=" +
            query(selected.text("id")) +
            "&days=${i.days}&timezone=${i.zone}"
    Results(i, path, 10, version to data.optLong("generated")) { r ->
        HomeCard(accentBarColor = tokens.accent) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "开发机时间线",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                Text(
                    "并发只计一次",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textTertiary,
                )
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // 保持原有整句文本，便于旧版自动化与读屏识别。
                Text(
                    "忙碌 " + duration(r.optLong("busy")),
                    style =
                        MaterialTheme.typography.titleSmall.copy(
                            fontFamily = HomeMonoFont,
                            fontWeight = FontWeight.Bold,
                        ),
                    color = tokens.success,
                )
                Text(
                    "状态未知 " + duration(r.optLong("unknown")),
                    style =
                        MaterialTheme.typography.titleSmall.copy(
                            fontFamily = HomeMonoFont,
                            fontWeight = FontWeight.Bold,
                        ),
                    color = tokens.textTertiary,
                )
            }
            if (r.rows().isEmpty()) Detail("这段时间尚未记录状态")
            val rows = r.rows()
            rows.forEachIndexed { index, e ->
                val from = e.optLong("start")
                val to = e.optLong("end")
                val state = normalizeDeviceState(e.text("state"))
                val color =
                    when (state) {
                        "running" -> tokens.success
                        "waiting_input" -> tokens.warning
                        "idle" -> tokens.accent
                        else -> tokens.textTertiary
                    }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier.padding(top = 5.dp)
                                .size(9.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(color)
                        )
                        if (index < rows.lastIndex)
                            Box(
                                Modifier.width(1.dp).height(34.dp).background(tokens.borderLight)
                            )
                    }
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                friendlyState(e.text("state")),
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = tokens.textPrimary,
                            )
                            Text(
                                duration(to - from),
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = color,
                            )
                        }
                        Text(
                            i.time(from) + " – " + i.time(to),
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = HomeMonoFont
                                ),
                            color = tokens.textTertiary,
                        )
                        if (e.text("agent") != "device")
                            Text(
                                "任务 " + e.text("agent"),
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.textSecondary,
                            )
                    }
                }
            }
        }
    }
}
