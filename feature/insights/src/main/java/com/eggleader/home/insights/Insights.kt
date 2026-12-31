package com.eggleader.home.insights

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.*
import org.json.JSONObject

class Insights(
    val family: Family,
    val feedback: (String) -> Unit,
    val workflow: (Long) -> Unit,
    val subscription: (Long) -> Unit,
) {
    /** 顶部一级视角，兼容旧调用方写入的“概况/用量趋势/开发机/日报/问一问”。 */
    var tab by mutableStateOf("总览")

    /** 「趋势日报」页内二级视角。 */
    var trendTab by mutableStateOf("用量趋势")
    var tick by mutableIntStateOf(0)
    var device by mutableStateOf("")
    var days by mutableIntStateOf(1)
    var timezone by mutableStateOf("Asia/Shanghai")
    val zone
        get() = query(timezone)

    fun refresh() {
        tick++
    }

    fun inspect(id: String) {
        device = id
        tab = "红绿灯"
    }

    fun time(seconds: Long): String =
        if (seconds <= 0) "暂无时间"
        else
            DateTimeFormatter.ofPattern("MM-dd HH:mm")
                .withZone(ZoneId.of(timezone))
                .format(Instant.ofEpochSecond(seconds))
}

internal val TopTabs = listOf("总览", "余量", "红绿灯", "趋势日报", "账号")
internal val TrendTabs = listOf("用量趋势", "个人日报", "问一问")
internal val QuotaFilters = listOf("全部", "正常", "预警", "需重授")

/** 将旧版 HomeModel / AskShortcut 写入的页签映射到新的一级视角。 */
internal fun insightsTop(raw: String): String =
    when (raw) {
        "概况" -> "总览"
        "开发机" -> "红绿灯"
        "用量趋势",
        "日报",
        "问一问" -> "趋势日报"
        in TopTabs -> raw
        else -> "总览"
    }

/** 推导「趋势日报」内的二级视角，确保原有 Ask / Reports / Trends 入口兼容。 */
internal fun insightsTrend(raw: String, selected: String): String =
    when (raw) {
        "用量趋势" -> "用量趋势"
        "日报" -> "个人日报"
        "问一问" -> "问一问"
        else -> selected.takeIf { it in TrendTabs } ?: "用量趋势"
    }

internal fun duration(s: Long): String =
    when {
        s < 0 -> "未知"
        s < 60 -> "${s} 秒"
        s < 3600 -> "${s / 60} 分钟"
        s % 3600 < 60 -> "${s/3600} 小时"
        else -> "${s/3600} 小时 ${s%3600/60} 分钟"
    }

internal fun JSONObject.amount(field: String = "amount", meta: JSONObject = this): String {
    if (isNull(field)) return "暂无读数"
    val value = optDouble(field, Double.NaN)
    if (!value.isFinite()) return "暂无读数"
    val unit = meta.text("unit")
    val v = if (unit in setOf("cents", "basis_points")) value / 100 else value
    val suffix =
        when (unit) {
            "basis_points" -> if (field in setOf("remaining", "limit")) "%" else " 个百分点"
            "cents" -> " " + meta.text("currency").ifBlank { "货币单位（币种未知）" }
            "requests",
            "count",
            "calls" -> " 次"
            "tokens" -> " 令牌"
            "credits" -> " 点"
            else -> " $unit"
        }
    return java.math.BigDecimal.valueOf(v)
        .setScale(4, java.math.RoundingMode.HALF_UP)
        .stripTrailingZeros()
        .toPlainString() + suffix
}

internal fun JSONObject.cover() =
    "覆盖 " +
        String.format(Locale.ROOT, "%.1f%%", optDouble("coverage", 0.0).coerceIn(0.0, 1.0) * 100)

internal fun JSONObject.rateText(): String {
    val estimate = optJSONObject("estimate") ?: return ""
    return if (estimate.optBoolean("enough")) "预计重置前够用"
    else "预计还可用 " + duration(estimate.optLong("seconds"))
}

/** 轻量读取状态容器，用于需要同时展示 KPI 与分块数据的移动端视角。 */
internal sealed interface RemoteValue<out T> {
    data object Loading : RemoteValue<Nothing>

    data class Ok<T>(val value: T) : RemoteValue<T>

    data class Error(val message: String) : RemoteValue<Nothing>
}

/** 读取 JSON 并在版本键变化时重试；可选周期轮询，默认与旧 Remote 一样只读当前账号接口。 */
@Composable
internal fun <T> rememberRemote(
    family: Family,
    route: String,
    version: Any?,
    period: Long = 0,
    transform: (JSONObject) -> T,
): RemoteValue<T> {
    val state =
        produceState<RemoteValue<T>>(
            initialValue = RemoteValue.Loading,
            family,
            route,
            version,
            period,
        ) {
            var first = true
            while (isActive) {
                if (first) value = RemoteValue.Loading
                try {
                    value = RemoteValue.Ok(transform(family.read(route)))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    value = RemoteValue.Error(e.friendly())
                }
                first = false
                if (period <= 0) break
                delay(period)
            }
        }
    return state.value
}

@Composable
internal fun Results(
    i: Insights,
    route: String,
    step: Int = 5,
    refresh: Any = i.tick,
    period: Long = 0,
    section: @Composable (JSONObject) -> Unit,
) {
    var page by remember(i.family, route) { mutableIntStateOf(0) }
    var anchor by remember(i.family, route) { mutableStateOf<JSONObject?>(null) }
    val first = anchor.takeIf { page > 0 }
    val bounds = if (first != null && first.has("start") && first.has("end")) {
        "&start=${first.getLong("start")}&end=${first.getLong("end")}" +
            if (first.has("busy") && route.startsWith("mobile/ai/timeline?")) "&summary=false" else ""
    } else ""
    val connector = if ('?' in route) "&" else "?"
    Remote(
        i.family,
        route + connector + "limit=$step&cursor=${page*step}" + bounds,
        refresh,
        period = period,
        clearOnError = true,
    ) { data ->
        if (first != null && first.has("busy") && !data.has("busy")) {
            val enriched = JSONObject(data.toString())
            enriched.put("busy", first.optLong("busy"))
            enriched.put("unknown", first.optLong("unknown"))
            section(enriched)
        } else section(data)
        if (page > 0 || data.optBoolean("more"))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton({ page-- }, enabled = page > 0) { Text("上一页") }
                Detail("第 ${page+1} 页")
                TextButton({
                    if (page == 0 && route.startsWith("mobile/ai/")) anchor = data
                    page++
                }, enabled = data.optBoolean("more")) { Text("下一页") }
            }
    }
}

@Composable
fun InsightsScreen(
    i: Insights,
    usageKey: Any,
    devicesKey: Any,
    live: Boolean,
    notice: String,
    phase: String,
    updating: Boolean,
    refresh: () -> Unit,
) {
    LaunchedEffect(i, i.tick) {
        try {
            val zone = i.family.read("mobile/report-settings").text("timezone", "Asia/Shanghai")
            ZoneId.of(zone)
            i.timezone = zone
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            /* Keep the last known zone for this account. */
        }
    }
    val tokens = LocalHomeTokens.current
    val top = insightsTop(i.tab)
    val trend = insightsTrend(i.tab, i.trendTab)
    val usageVersion = usageKey to i.tick
    val devicesVersion = devicesKey to i.tick
    val canRefresh = i.family.can("HOME_HUB_CONTROL")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HomePageHeader(
            eyebrow = "AI HUB / QUOTA & TELEMETRY",
            title = "AI 中枢",
            modifier = Modifier.fillMaxWidth(),
            rightContent = {
                HomeBadge(
                    text = if (live) "SSE 实时" else "SSE 重连中",
                    color = if (live) tokens.success else tokens.warning,
                    dot = true,
                    mono = true,
                )
                OutlinedButton(
                    onClick = refresh,
                    enabled = !updating && canRefresh,
                    shape = RoundedCornerShape(tokens.controlRadius),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 34.dp),
                ) {
                    Text(
                        if (updating) "更新中" else "请求更新",
                        style = MaterialTheme.typography.labelSmall,
                        color =
                            if (!updating && canRefresh) tokens.accent else tokens.textTertiary,
                        maxLines = 1,
                    )
                }
            },
        )
        val noticeLine = listOf(notice, phase).filter { it.isNotBlank() }.joinToString(" · ")
        if (noticeLine.isNotBlank())
            Text(
                noticeLine,
                style = MaterialTheme.typography.bodySmall,
                color = if (live) tokens.textSecondary else tokens.warning,
            )
        HomeSectionTabs(
            items = TopTabs,
            selected = top,
            label = { it },
            onSelect = { i.tab = it },
            modifier = Modifier.fillMaxWidth(),
        )
        when (top) {
            "余量" -> HubUsage(i, usageVersion, devicesVersion)
            "红绿灯" -> Devices(i, devicesVersion)
            "趋势日报" -> TrendReport(i, trend, usageVersion, live)
            "账号" -> Accounts(i)
            else ->
                HubOverview(
                    i,
                    usageVersion,
                    devicesVersion,
                    onOpenUsage = { i.tab = "余量" },
                    onOpenVibe = { i.tab = "红绿灯" },
                    onOpenAccounts = { i.tab = "账号" },
                    onOpenTrend = { sub ->
                        i.trendTab = sub
                        i.tab = "趋势日报"
                    },
                )
        }
    }
}

/** 趋势日报容器：保留用量趋势、个人日报与问一问全部原有能力。 */
@Composable
private fun TrendReport(i: Insights, trend: String, usageVersion: Any, live: Boolean) {
    val tokens = LocalHomeTokens.current
    HomeSectionTabs(
        items = TrendTabs,
        selected = trend,
        label = { it },
        onSelect = {
            i.trendTab = it
            i.tab = "趋势日报"
        },
        modifier = Modifier.fillMaxWidth(),
    )
    when (trend) {
        "用量趋势" -> {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Chips(listOf(1 to "今天", 7 to "近 7 天"), i.days) { i.days = it }
                Text(
                    "按 ${i.timezone} 统计",
                    style =
                        MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Trends(i, usageVersion, live)
        }
        "个人日报" -> Reports(i)
        else -> Ask(i)
    }
}

/** 总览：4 项 KPI + 快捷视角 + 订阅余量卡片概览 + 开发机状态摘要。 */
@Composable
private fun HubOverview(
    i: Insights,
    usageVersion: Any,
    devicesVersion: Any,
    onOpenUsage: () -> Unit,
    onOpenVibe: () -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenTrend: (String) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val overviewLoad =
        rememberRemote(i.family, "home-hub/usage/overview", usageVersion) { it }
    val devicesLoad = rememberRemote(i.family, "mobile/ai/devices", devicesVersion) { it }
    val overview = (overviewLoad as? RemoteValue.Ok)?.value
    val cards = overview?.let(::buildQuotaCards).orEmpty()
    val devices = (devicesLoad as? RemoteValue.Ok)?.value?.rows().orEmpty()
    val now = serverNow((devicesLoad as? RemoteValue.Ok)?.value)
    val online = devices.count { deviceOnline(it) }
    HubKpiGrid(
        items =
            listOf(
                HubKpi(
                    "accounts",
                    "启用订阅",
                    if (overview != null) cards.size.toString() else "--",
                    tokens.accent,
                ),
                HubKpi(
                    "warning",
                    "预警中",
                    if (overview != null) cards.count { it.group == "warning" }.toString()
                    else "--",
                    tokens.warning,
                ),
                HubKpi(
                    "auth",
                    "需重授",
                    if (overview != null) cards.count { it.group == "auth_required" }.toString()
                    else "--",
                    tokens.danger,
                ),
                HubKpi(
                    "devices",
                    "开发机在线",
                    if (devicesLoad is RemoteValue.Ok) online.toString() else "--",
                    tokens.success,
                ),
            ),
        onClick = { key ->
            when (key) {
                "devices" -> onOpenVibe()
                "auth" -> onOpenAccounts()
                else -> onOpenUsage()
            }
        },
    )
    HomeCard(accentBarColor = tokens.accent) {
        Text(
            "快捷视角",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = HomeMonoFont),
            color = tokens.textSecondary,
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                    "问一问" to { onOpenTrend("问一问") },
                    "用量趋势" to { onOpenTrend("用量趋势") },
                    "个人日报" to { onOpenTrend("个人日报") },
                    "开发机" to onOpenVibe,
                    "账号" to onOpenAccounts,
                )
                .forEach { (label, action) ->
                    OutlinedButton(
                        onClick = action,
                        shape = RoundedCornerShape(tokens.controlRadius),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textPrimary,
                            maxLines = 1,
                        )
                    }
                }
        }
    }
    when (overviewLoad) {
        RemoteValue.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取订阅余量")
        }
        is RemoteValue.Error ->
            FailureLine("订阅额度读取失败 · ${overviewLoad.message}") { i.refresh() }
        is RemoteValue.Ok -> {
            Row(
                Modifier.fillMaxWidth().padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "订阅余量",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                TextButton(onOpenUsage) { Text("查看全部", color = tokens.accent) }
            }
            if (cards.isEmpty()) {
                HomeCard(accentBarColor = tokens.warning) {
                    Text(
                        "暂无启用的订阅账号",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.textPrimary,
                    )
                    Text(
                        "可在「账号」视角查看已配置账号与启停状态。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                    TextButton(onOpenAccounts) { Text("前往账号", color = tokens.accent) }
                }
            } else {
                cards.forEach { card -> key(card.id) { QuotaCard(i, card, compact = true, onClick = onOpenUsage) } }
            }
        }
    }
    if (devicesLoad is RemoteValue.Ok) {
        val compactDevices = devices.filter { deviceOnline(it) }.take(4)
        if (compactDevices.isNotEmpty()) {
            HomeCard(accentBarColor = tokens.success) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Vibe 开发机",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    TextButton(onOpenVibe) { Text("查看全部", color = tokens.accent) }
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    compactDevices.forEach { d ->
                        key(d.text("id")) {
                            DeviceMiniCard(
                                d,
                                now,
                                selected = d.text("id") == i.device,
                                onClick = {
                                    i.device = d.text("id")
                                    onOpenVibe()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 余量视角：状态筛选 + 三态余量卡片 + 单账号刷新。 */
@Composable
private fun HubUsage(i: Insights, usageVersion: Any, devicesVersion: Any) {
    val tokens = LocalHomeTokens.current
    val overviewLoad =
        rememberRemote(i.family, "home-hub/usage/overview", usageVersion) { it }
    val devicesLoad = rememberRemote(i.family, "mobile/ai/devices", devicesVersion) { it }
    val overview = (overviewLoad as? RemoteValue.Ok)?.value
    val cards = overview?.let(::buildQuotaCards).orEmpty()
    val devices = (devicesLoad as? RemoteValue.Ok)?.value?.rows().orEmpty()
    val online = devices.count { deviceOnline(it) }
    var filter by remember(i) { mutableStateOf("全部") }
    var busyId by remember(i) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val canControl = i.family.can("HOME_HUB_CONTROL")
    fun refreshAccount(id: String) {
        if (!canControl || busyId.isNotEmpty()) return
        if (!id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) {
            i.feedback("账号标识无效，无法请求刷新")
            return
        }
        busyId = id
        scope.launch {
            try {
                // 单账号刷新只传递账号编号，由服务端按权限与账号类型决定实际采集方式。
                i.family.write("home-hub/usage/refresh", json("accountId" to id), "POST")
                i.feedback("已提交刷新请求")
                i.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                i.feedback("刷新请求未确认 · " + e.friendly())
            } finally {
                busyId = ""
            }
        }
    }
    HubKpiGrid(
        items =
            listOf(
                HubKpi(
                    "accounts",
                    "启用订阅",
                    if (overview != null) cards.size.toString() else "--",
                    tokens.accent,
                ),
                HubKpi(
                    "warning",
                    "预警中",
                    if (overview != null) cards.count { it.group == "warning" }.toString()
                    else "--",
                    tokens.warning,
                ),
                HubKpi(
                    "auth",
                    "需重授",
                    if (overview != null) cards.count { it.group == "auth_required" }.toString()
                    else "--",
                    tokens.danger,
                ),
                HubKpi(
                    "devices",
                    "开发机在线",
                    if (devicesLoad is RemoteValue.Ok) online.toString() else "--",
                    tokens.success,
                ),
            )
    )
    HomeSectionTabs(
        items = QuotaFilters,
        selected = filter,
        label = { it },
        onSelect = { filter = it },
        modifier = Modifier.fillMaxWidth(),
    )
    when (overviewLoad) {
        RemoteValue.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取订阅额度")
        }
        is RemoteValue.Error ->
            FailureLine("订阅详情读取失败 · ${overviewLoad.message}") { i.refresh() }
        is RemoteValue.Ok -> {
            val filtered = cards.filter { filter == "全部" || filterLabel(it.group) == filter }
            Text(
                "共 ${cards.size} 个启用账号 · 正常 ${cards.count { it.group == "ok" }} · 预警 ${cards.count { it.group == "warning" }} · 需重授 ${cards.count { it.group == "auth_required" }}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                color = tokens.textTertiary,
            )
            if (filtered.isEmpty()) {
                HomeCard(accentBarColor = tokens.warning) {
                    Text(
                        if (cards.isEmpty()) "暂无启用的订阅账号" else "没有符合条件的订阅账号",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.textPrimary,
                    )
                    Text(
                        if (cards.isEmpty()) "请在「账号」视角查看已配置账号与启停状态。"
                        else "可切换上方状态筛选查看其他账号。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                }
            } else {
                filtered.forEach { card ->
                    key(card.id) {
                        QuotaCard(
                            i,
                            card,
                            compact = false,
                            canControl = canControl,
                            refreshing = busyId == card.id,
                            onRefresh = { refreshAccount(card.id) },
                        )
                    }
                }
            }
        }
    }
}

internal data class HubKpi(
    val key: String,
    val label: String,
    val value: String,
    val color: Color,
)

/** 4 项 KPI 小卡片，2×2 网格；加载或未配置时由调用方传入 `--`。 */
@Composable
internal fun HubKpiGrid(
    items: List<HubKpi>,
    modifier: Modifier = Modifier,
    selected: String? = null,
    onClick: ((String) -> Unit)? = null,
) {
    val tokens = LocalHomeTokens.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { item ->
                    HomeCard(
                        modifier = Modifier.weight(1f),
                        accentBarColor = item.color,
                        focus = selected == item.key,
                        onClick = onClick?.let { { it(item.key) } },
                    ) {
                        Text(
                            item.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            item.value,
                            style =
                                MaterialTheme.typography.titleLarge.copy(
                                    fontFamily = HomeMonoFont,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 24.sp,
                                ),
                            color = tokens.textPrimary,
                            maxLines = 1,
                        )
                    }
                }
                if (row.size < 2) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** 带状态色左侧 3dp 条与同色描边的主题卡片。 */
@Composable
internal fun StatusAccentCard(
    color: Color,
    accentBarColor: Color? = color,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.cardRadius)
    Box(Modifier.fillMaxWidth().clip(shape)) {
        HomeCard(
            modifier = Modifier.fillMaxWidth(),
            accentBarColor = accentBarColor,
            onClick = onClick,
            content = content,
        )
        Canvas(Modifier.matchParentSize()) {
            drawRect(color = color, size = Size(3.dp.toPx(), size.height))
            drawRoundRect(
                color = color.copy(alpha = 0.55f),
                style = Stroke(width = 1.dp.toPx()),
                cornerRadius = CornerRadius(tokens.cardRadius.toPx(), tokens.cardRadius.toPx()),
            )
        }
    }
}

/** 余量窗口数据，已做好缺失字段与无限量的降级。 */
internal data class QuotaWindowData(
    val windowId: String,
    val label: String,
    val remainingPercent: Float?,
    val amountText: String,
    val resetAt: Long,
    val status: String,
    val isBlocking: Boolean,
)

/** 余量卡片数据，统一来自已配置账号或快照降级。 */
internal data class QuotaCardData(
    val id: String,
    val providerId: String,
    val name: String,
    val identity: String,
    val isLocalCli: Boolean,
    /** 仅 Antigravity 或明确 agy/antigravity CLI 来源才展示「agy CLI 上报」徽标。 */
    val isAgyCli: Boolean,
    val source: String,
    val proxyText: String,
    val reporterText: String,
    val status: String,
    val group: String,
    val statusLabel: String,
    val message: String,
    val lastSuccess: Long,
    val windows: List<QuotaWindowData>,
)

/**
 * 判断账号是否应展示「agy CLI 上报」徽标：仅当 provider 包含 antigravity（忽略大小写），
 * 或 source 明确等于 agy_cli / antigravity_cli（忽略大小写）时返回 true，避免 Codex 等账号误显示。
 */
fun isAgyCliReporter(providerId: String, source: String): Boolean {
    val provider = providerId.trim()
    val normalized = source.trim()
    return provider.contains("antigravity", ignoreCase = true) ||
        normalized.equals("agy_cli", ignoreCase = true) ||
        normalized.equals("antigravity_cli", ignoreCase = true)
}

internal fun providerDisplayName(providerId: String): String =
    when {
        providerId.contains("antigravity", ignoreCase = true) -> "Google Antigravity"
        providerId.contains("codex", ignoreCase = true) -> "OpenAI Codex"
        providerId.contains("claude", ignoreCase = true) -> "Claude"
        providerId.contains("gemini", ignoreCase = true) -> "Gemini"
        providerId.contains("kimi", ignoreCase = true) -> "Kimi"
        providerId.contains("deepseek", ignoreCase = true) -> "DeepSeek"
        providerId.contains("grok", ignoreCase = true) -> "Grok"
        providerId.contains("opencode", ignoreCase = true) -> "OpenCode"
        providerId.isBlank() -> "AI 服务"
        else -> providerId
    }

private fun formatPercent(value: Float): String =
    String.format(Locale.ROOT, "%.1f", value.coerceIn(0f, 100f))

internal fun quotaPercent(window: JSONObject): Float? {
    if (window.optBoolean("isUnlimited")) return null
    val bp = window.optInt("percentRemainingBp", -1)
    if (bp >= 0) return (bp / 100f).coerceIn(0f, 100f)
    val limit = window.optDouble("limit", Double.NaN)
    if (limit.isFinite() && limit > 0) {
        val remaining = window.optDouble("remaining", Double.NaN)
        if (remaining.isFinite())
            return ((remaining / limit) * 100.0).toFloat().coerceIn(0f, 100f)
        val used = window.optDouble("used", Double.NaN)
        if (used.isFinite())
            return ((1.0 - used / limit) * 100.0).toFloat().coerceIn(0f, 100f)
    }
    return null
}

internal fun quotaAmount(window: JSONObject): String {
    if (window.optBoolean("isUnlimited")) return "不限额"
    val display = window.optJSONObject("display")
    val displayText = display?.text("valueText").orEmpty()
    if (displayText.isNotBlank() && displayText != "See web") return displayText
    val amount = display?.text("amount").orEmpty()
    val currency = display?.text("currency").orEmpty()
    if (amount.isNotBlank())
        return listOf(amount, currency).filter { it.isNotBlank() }.joinToString(" ")
    val percent = quotaPercent(window)
    if (percent != null) return "剩余 ${formatPercent(percent)}%"
    if (!window.isNull("remaining")) return "剩余 " + window.amount("remaining")
    if (!window.isNull("used")) return "已用 " + window.amount("used")
    return displayText.ifBlank { "暂无数据" }
}

private fun parseQuotaWindow(window: JSONObject): QuotaWindowData {
    val unlimited = window.optBoolean("isUnlimited")
    val label = window.text("label").ifBlank { window.text("windowId", "额度") }
    return QuotaWindowData(
        windowId = window.text("windowId", label),
        label = label,
        remainingPercent = quotaPercent(window),
        amountText = quotaAmount(window),
        resetAt = window.optLong("resetAt", 0),
        status = window.text("status", "ok"),
        isBlocking = window.optBoolean("isBlocking", false),
    )
}

/** 按前端三态规则归类：正常 / 预警 / 需重授。 */
internal fun quotaState(
    status: String,
    windows: List<QuotaWindowData>,
    isLocalCli: Boolean,
): Pair<String, String> {
    val s = status.ifBlank { "stale" }
    if (s == "auth_required") {
        return "auth_required" to if (isLocalCli) "登录失效" else "需重授"
    }
    if (s == "ok") {
        val low =
            windows.any { w ->
                (w.isBlocking && (w.remainingPercent ?: 100f) <= 40f) ||
                    w.status in setOf("warning", "rate_limited", "exceeded", "exhausted", "error")
            }
        return if (low) "warning" to "余量偏低" else "ok" to "正常"
    }
    if (isLocalCli && s == "stale" && windows.isEmpty()) return "warning" to "等待上报"
    return when (s) {
        "stale" -> "warning" to "缓存"
        "warning" -> "warning" to "余量偏低"
        "rate_limited" -> "warning" to "额度受限"
        "exceeded",
        "exhausted" -> "warning" to "已达上限"
        "error",
        "failed" -> "warning" to "采集失败"
        else -> "warning" to friendlyState(s)
    }
}

internal fun quotaStatusColor(group: String, tokens: HomeTokens): Color =
    when (group) {
        "ok" -> tokens.success
        "auth_required" -> tokens.danger
        else -> tokens.warning
    }

internal fun filterLabel(group: String): String =
    when (group) {
        "ok" -> "正常"
        "warning" -> "预警"
        "auth_required" -> "需重授"
        else -> "全部"
    }

internal fun formatReporter(meta: JSONObject?): String {
    val device =
        meta?.text("reporterDeviceName").orEmpty().ifBlank {
            meta?.text("reporterDeviceId").orEmpty()
        }
    val version =
        meta?.text("cliVersion")
            .orEmpty()
            .trim()
            .replace(Regex("^agy\\s+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^v(?=[0-9])", RegexOption.IGNORE_CASE), "")
    return listOf(device, if (version.isNotBlank()) "agy $version" else "")
        .filter { it.isNotBlank() }
        .joinToString(" · ")
}

internal fun proxyText(account: JSONObject): String =
    when (account.text("proxyMode")) {
        "direct" -> "强制直连"
        "custom" -> "自定义代理"
        "named" -> account.text("proxyName").ifBlank { "命名代理" }
        else ->
            account.text("proxyName")
                .takeIf { it.isNotBlank() }
                ?.let { "继承 · $it" }
                ?: "继承 AI 中枢默认"
    }

/** 由 usage/overview 组装余量卡片；accounts 缺失时降级为快照订阅。 */
internal fun buildQuotaCards(overview: JSONObject): List<QuotaCardData> {
    val accountsArray = overview.optJSONArray("accounts")
    val subscriptions = overview.optJSONObject("snapshot")?.rows("subscriptions").orEmpty()
    if (accountsArray != null) {
        val accounts =
            (0 until accountsArray.length()).mapNotNull { accountsArray.optJSONObject(it) }
        val byId = subscriptions.associateBy { it.text("accountId") }
        return accounts.filter { it.optBoolean("enabled", true) }.map { account ->
            val state = account.optJSONObject("state")
            val meta = state?.optJSONObject("meta")
            val wire = byId[account.text("id")]
            val providerId = account.text("providerId")
            val source = meta?.text("source").orEmpty().ifBlank { wire?.text("source").orEmpty() }
            val authMode = account.text("authMode")
            val isLocalCli =
                authMode == "local_cli" ||
                    providerId.contains("antigravity", ignoreCase = true) ||
                    source.contains("cli", ignoreCase = true) ||
                    source.contains("local", ignoreCase = true)
            val isAgyCli = isAgyCliReporter(providerId, source)
            val savedWindows = state?.optJSONArray("windows")
            val windowObjects =
                if (savedWindows != null) {
                    (0 until savedWindows.length()).mapNotNull { savedWindows.optJSONObject(it) }
                } else wire?.rows("limits").orEmpty()
            val windows = windowObjects.map(::parseQuotaWindow)
            val status =
                state?.text("status").orEmpty().ifBlank { wire?.text("status").orEmpty() }
            val (group, label) = quotaState(status, windows, isLocalCli)
            val reporter = formatReporter(meta).ifBlank {
                if (isLocalCli) "Vibe Light" else ""
            }
            val lastSuccess =
                (state?.optLong("lastSuccessAt", 0) ?: 0).takeIf { it > 0 }
                    ?: (wire?.optLong("lastUpdatedAt", 0) ?: 0)
            val message =
                state?.text("lastError").orEmpty().ifBlank {
                    state?.text("message").orEmpty().ifBlank {
                        wire?.text("message").orEmpty()
                    }
                }
            QuotaCardData(
                id = account.text("id"),
                providerId = providerId,
                name = account.text("displayName").ifBlank { providerDisplayName(providerId) },
                identity = account.text("accountIdentity"),
                isLocalCli = isLocalCli,
                isAgyCli = isAgyCli,
                source = source,
                proxyText = if (isLocalCli) "" else proxyText(account),
                reporterText = reporter,
                status = status,
                group = group,
                statusLabel = label,
                message = message,
                lastSuccess = lastSuccess,
                windows = windows,
            )
        }
    }
    // 兼容旧版移动端返回：没有 accounts 字段时直接展示快照订阅。
    return subscriptions.map { sub ->
        val providerId = sub.text("providerId")
        val source = sub.text("source")
        val isLocalCli =
            providerId.contains("antigravity", ignoreCase = true) ||
                source.contains("cli", ignoreCase = true) ||
                source.contains("local", ignoreCase = true)
        val isAgyCli = isAgyCliReporter(providerId, source)
        val windows = sub.rows("limits").map(::parseQuotaWindow)
        val status = sub.text("status", "stale")
        val (group, label) = quotaState(status, windows, isLocalCli)
        QuotaCardData(
            id = sub.text("accountId"),
            providerId = providerId,
            name = sub.text("name").ifBlank { providerDisplayName(providerId) },
            identity = "",
            isLocalCli = isLocalCli,
            isAgyCli = isAgyCli,
            source = source,
            proxyText = "",
            reporterText = if (isLocalCli) "Vibe Light" else "",
            status = status,
            group = group,
            statusLabel = label,
            message = sub.text("message"),
            lastSuccess = sub.optLong("lastUpdatedAt", 0),
            windows = windows,
        )
    }
}

private fun windowStatusLabel(status: String): String =
    when (status) {
        "ok" -> "正常"
        "warning" -> "余量偏低"
        "stale" -> "缓存"
        "rate_limited" -> "额度受限"
        "exceeded",
        "exhausted" -> "已达上限"
        "error",
        "failed" -> "采集失败"
        else -> status.ifBlank { "" }
    }

/** 三态余量卡片：自动着色边框/左侧条、代理与 agy CLI 标识、多窗口进度与单账号刷新。 */
@Composable
internal fun QuotaCard(
    i: Insights,
    card: QuotaCardData,
    compact: Boolean,
    canControl: Boolean = false,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val tokens = LocalHomeTokens.current
    val statusColor = quotaStatusColor(card.group, tokens)
    StatusAccentCard(color = statusColor, onClick = onClick) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    HomeBadge(
                        text = providerDisplayName(card.providerId),
                        color = tokens.accent,
                        mono = true,
                    )
                    if (card.isAgyCli)
                        HomeBadge(
                            text = "agy CLI 上报",
                            color = tokens.purple,
                            dot = true,
                            mono = true,
                        )
                }
                Text(
                    card.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (card.isLocalCli && card.identity.isNotBlank())
                    Text(
                        card.identity,
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont
                            ),
                        color = tokens.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
            }
            HomeBadge(text = card.statusLabel, color = statusColor, dot = true)
        }
        val metaParts =
            buildList {
                    if (card.isLocalCli) {
                        add("来源 " + card.reporterText.ifBlank { "Vibe Light" })
                    } else if (card.proxyText.isNotBlank()) {
                        add("出站代理 " + card.proxyText)
                    }
                    if (card.source.isNotBlank() && card.isLocalCli) add("采样 ${card.source}")
                    if (card.lastSuccess > 0) add("最近成功 " + i.time(card.lastSuccess))
                    else if (!card.isLocalCli) add("暂无成功记录")
                }
                .joinToString(" · ")
        if (metaParts.isNotBlank() && !compact)
            Text(
                metaParts,
                style =
                    MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                color = tokens.textTertiary,
            )
        if (card.group == "auth_required") {
            Text(
                card.message.ifBlank {
                    if (card.isLocalCli) "上报设备的 agy 登录已失效。"
                    else "授权已失效或尚未配置，请更新账号凭据。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = tokens.danger,
            )
            if (card.isLocalCli)
                Text(
                    "在对应设备终端执行：agy login",
                    style =
                        MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textPrimary,
                )
        } else if (card.message.isNotBlank() && !compact) {
            Text(
                card.message,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textSecondary,
            )
        }
        val shown = if (compact) card.windows.take(2) else card.windows
        if (shown.isEmpty()) {
            Text(
                if (card.isLocalCli) "等待本地 CLI 上报" else "暂无用量数据",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textSecondary,
            )
        } else {
            shown.forEach { w ->
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(tokens.controlRadius))
                        .background(tokens.bgInner)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            w.label.ifBlank { "额度" },
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            w.amountText,
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontFamily = HomeMonoFont,
                                    fontWeight = FontWeight.Bold,
                                ),
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    w.remainingPercent?.let { pct ->
                        val windowColor =
                            when {
                                pct <= 15f ||
                                    w.status in
                                        setOf(
                                            "rate_limited",
                                            "exceeded",
                                            "exhausted",
                                            "error",
                                        ) -> tokens.danger
                                pct <= 40f || w.status in setOf("warning", "stale") ->
                                    tokens.warning
                                else -> tokens.success
                            }
                        HomeProgressBar(
                            progress = pct / 100f,
                            color = windowColor,
                            modifier = Modifier.fillMaxWidth(),
                            height = 5.dp,
                        )
                    }
                    val windowMeta =
                        listOf(
                                if (w.resetAt > 0) i.time(w.resetAt) + " 重置" else "",
                                windowStatusLabel(w.status),
                            )
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                    if (windowMeta.isNotBlank())
                        Text(
                            windowMeta,
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = HomeMonoFont
                                ),
                            color = tokens.textTertiary,
                        )
                }
            }
            if (compact && card.windows.size > 2)
                Text(
                    "另有 ${card.windows.size - 2} 个时间窗口，进入余量查看",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textTertiary,
                )
        }
        if (!compact && onRefresh != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onRefresh,
                    enabled = canControl && !refreshing,
                    shape = RoundedCornerShape(tokens.controlRadius),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Icon(
                        Icons.Rounded.Refresh,
                        null,
                        Modifier.size(15.dp),
                        tint = if (canControl && !refreshing) tokens.accent else tokens.textTertiary,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (refreshing) "刷新中" else "刷新账号",
                        style = MaterialTheme.typography.labelSmall,
                        color =
                            if (canControl && !refreshing) tokens.accent else tokens.textTertiary,
                    )
                }
                if (!canControl)
                    Text(
                        "需要 HOME_HUB_CONTROL 权限",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textTertiary,
                    )
            }
        }
    }
}
