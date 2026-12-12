package com.eggleader.home.insights

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

class Insights(
    val family: Family,
    val feedback: (String) -> Unit,
    val workflow: (Long) -> Unit,
    val subscription: (Long) -> Unit,
) {
    var tab by mutableStateOf("概况")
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
        tab = "开发机"
    }

    fun time(seconds: Long): String =
        if (seconds <= 0) "暂无时间"
        else
            DateTimeFormatter.ofPattern("MM-dd HH:mm")
                .withZone(ZoneId.of(timezone))
                .format(Instant.ofEpochSecond(seconds))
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

@Composable
internal fun Results(
    i: Insights,
    route: String,
    step: Int = 5,
    refresh: Any = i.tick,
    period: Long = 0,
    section: @Composable (JSONObject) -> Unit,
) {
    var page by remember(route) { mutableIntStateOf(0) }
    val connector = if ('?' in route) "&" else "?"
    Remote(
        i.family,
        route + connector + "limit=$step&cursor=${page*step}",
        refresh,
        period = period,
        clearOnError = true,
    ) { data ->
        section(data)
        if (page > 0 || data.optBoolean("more"))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton({ page-- }, enabled = page > 0) { Text("上一页") }
                Detail("第 ${page+1} 页")
                TextButton({ page++ }, enabled = data.optBoolean("more")) { Text("下一页") }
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
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            listOf("概况", "用量趋势", "开发机", "问一问", "日报").forEach { tab ->
                val selected = i.tab == tab
                val colors = MaterialTheme.colorScheme
                Column(
                    Modifier.widthIn(min = 48.dp)
                        .heightIn(min = 48.dp)
                        .selectable(selected = selected, role = Role.Tab, onClick = { i.tab = tab })
                        .padding(horizontal = 5.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        tab,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) colors.primary else colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Box(
                        Modifier.width(24.dp)
                            .height(3.dp)
                            .background(
                                if (selected) colors.primary
                                else androidx.compose.ui.graphics.Color.Transparent,
                                androidx.compose.foundation.shape.CircleShape,
                            )
                    )
                }
            }
        }
        if (i.tab != "问一问" && i.tab != "日报") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Detail(notice, !live) }
                if (i.family.can("HOME_HUB_CONTROL") && i.tab != "开发机")
                    OutlinedButton(refresh, enabled = !updating) { Text("请求更新") }
            }
            Detail(phase)
        }
        val usageVersion = usageKey to i.tick
        val devicesVersion = devicesKey to i.tick
        if (i.tab in setOf("开发机", "用量趋势")) {
            Chips(listOf(1 to "今天", 7 to "近 7 天"), i.days) { i.days = it }
            Detail("按 ${i.timezone} 统计")
        }
        when (i.tab) {
            "概况" -> Overview(i, usageVersion, devicesVersion, live)
            "用量趋势" -> Trends(i, usageVersion, live)
            "开发机" -> Devices(i, devicesVersion)
            "问一问" -> Ask(i)
            "日报" -> Reports(i)
        }
    }
}

@Composable
private fun Overview(i: Insights, usageVersion: Any, devicesVersion: Any, live: Boolean) {
    Remote(i.family, "home-hub/usage/overview", usageVersion) { r ->
        val accounts = r.optJSONObject("snapshot")?.rows("subscriptions").orEmpty()
        val auth = accounts.filter { it.text("status") == "auth_required" }
        if (auth.isNotEmpty())
            SurfaceCard {
                Section("需要重新授权")
                auth.forEach {
                    Detail(it.text("name") + " · " + i.time(it.optLong("lastUpdatedAt")), true)
                }
            }
        Remote(i.family, "mobile/ai/devices", devicesVersion) { devices ->
            val list = devices.rows()
            val pending = list.filter {
                it.rows("tasks").any { t -> t.text("state") == "waiting_input" }
            }
            if (pending.isEmpty())
                ActionLine("开发机待办", "${list.size} 台开发机 · 暂无等待输入", "时间线") { i.tab = "开发机" }
            pending.forEach { d ->
                val tasks = d.rows("tasks").filter { it.text("state") == "waiting_input" }
                ActionLine(
                    d.text("name"),
                    "${tasks.size} 项等待输入 · 最长 " +
                        duration(tasks.maxOf { it.optLong("duration") }) +
                        "\n上报于 " +
                        i.time(d.optLong("at")),
                    "时间线",
                ) {
                    i.inspect(d.text("id"))
                }
            }
        }
        if (live)
            Remote(
                i.family,
                "mobile/ai/usage?days=1&limit=4&timezone=${i.zone}",
                usageVersion,
                period = 60000,
                clearOnError = true,
            ) { hist ->
                hist
                    .rows()
                    .filter { it.optBoolean("warning") && it.text("status") == "ok" }
                    .forEach { v ->
                        ActionLine(
                            v.text("name") + " · " + v.text("window"),
                            v.rateText() + " · " + i.time(v.optLong("at")),
                            "看趋势",
                        ) {
                            i.tab = "用量趋势"
                        }
                    }
            }
        Section("订阅额度", "服务商和账号 · ${i.timezone}")
        if (accounts.isEmpty()) Detail("暂无 AI 订阅")
        accounts
            .groupBy { it.text("providerId") }
            .forEach { (provider, items) ->
                items.forEach { account ->
                    SurfaceCard {
                        Section(
                            account.text("name", provider),
                            listOf(
                                    provider,
                                    friendlyState(account.text("status")),
                                    i.time(account.optLong("lastUpdatedAt")),
                                )
                                .joinToString(" · "),
                        )
                        if (account.rows("limits").isEmpty())
                            Detail(account.text("message", "暂未取得额度"))
                        account.rows("limits").forEach { w ->
                            HorizontalDivider()
                            val ratio = w.optInt("percentRemainingBp", -1)
                            val label =
                                when {
                                    w.optBoolean("isUnlimited") -> "不限量"
                                    ratio >= 0 -> "剩余 ${ratio/100.0}%"
                                    !w.optJSONObject("display")
                                        ?.text("valueText")
                                        .isNullOrBlank() ->
                                        w.getJSONObject("display").text("valueText")
                                    !w.isNull("remaining") -> "剩余 " + w.amount("remaining")
                                    else -> "暂未提供"
                                }
                            Text(w.text("label", w.text("windowId")) + " · " + label)
                            if (ratio >= 0)
                                LinearProgressIndicator(
                                    { (ratio / 10000f).coerceIn(0f, 1f) },
                                    Modifier.fillMaxWidth(),
                                )
                            val reset = w.optLong("resetAt")
                            Detail(
                                friendlyState(w.text("status")) +
                                    if (reset > 0) " · " + i.time(reset) + " 重置" else ""
                            )
                        }
                    }
                }
            }
    }
}
