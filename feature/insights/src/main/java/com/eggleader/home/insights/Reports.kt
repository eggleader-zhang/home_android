package com.eggleader.home.insights

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

private fun pair(h: Int, m: Int) = String.format(Locale.ROOT, "%02d:%02d", h, m)

internal fun parseClock(s: String): Pair<Int, Int>? {
    if (!s.matches(Regex("[0-9]{1,2}:[0-9]{2}"))) return null
    val hour = s.substringBefore(':').toInt()
    val minute = s.substringAfter(':').toInt()
    return if (hour in 0..23 && minute in 0..59) hour to minute else null
}

@Composable
private fun Options(i: Insights, source: JSONObject) {
    val tokens = LocalHomeTokens.current
    val available = i.family.supports("reports")
    var daily by remember { mutableStateOf(source.optBoolean("daily")) }
    var forecast by remember { mutableStateOf(source.optBoolean("forecast")) }
    var quota by remember { mutableStateOf(source.optBoolean("quota", true)) }
    var auth by remember { mutableStateOf(source.optBoolean("auth", true)) }
    var waiting by remember { mutableStateOf(source.optBoolean("waiting", true)) }
    var issue by remember {
        mutableStateOf(pair(source.optInt("hour", 8), source.optInt("minute", 30)))
    }
    var start by remember { mutableStateOf(source.optInt("quiet_start", 22).toString()) }
    var end by remember { mutableStateOf(source.optInt("quiet_end", 7).toString()) }
    var zone by remember { mutableStateOf(source.text("timezone", "Asia/Shanghai")) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val time = parseClock(issue)
    val from = start.toIntOrNull()
    val to = end.toIntOrNull()
    val valid =
        time != null &&
            from != null &&
            to != null &&
            from in 0..23 &&
            to in 0..23 &&
            runCatching { ZoneId.of(zone) }.isSuccess
    HomeCard(accentBarColor = tokens.accent) {
        Section("日报与提醒", "每日汇总昨天的额度、本人入库和缺集，以及生成时仍在等待的任务。")
        if (!available) Detail("家庭服务暂时停止生成日报和预警。历史记录仍可查阅。")
        Toggle("订阅家庭日报", daily, !busy && (available || daily)) { daily = it }
        if (daily)
            OutlinedTextField(
                issue,
                { issue = it.take(5) },
                Modifier.fillMaxWidth(),
                label = { Text("生成时间（时:分）") },
                singleLine = true,
                enabled = !busy,
                isError = time == null,
            )
        Toggle("预计两小时内用尽额度", forecast, !busy && (available || forecast)) { forecast = it }
        if (forecast) Detail("仅当连续两次预计早于重置且不超过两小时才提醒。同一周期只提醒一次。")
        Toggle("额度提醒", quota, !busy) { quota = it }
        Toggle("重新授权提醒", auth, !busy) { auth = it }
        Toggle("开发机等待超时", waiting, !busy) { waiting = it }
        HorizontalDivider()
        Detail("提醒免打扰时段，使用 0 到 23 的整点。起止相同即关闭免打扰。")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                start,
                { start = it.take(2) },
                Modifier.weight(1f),
                singleLine = true,
                label = { Text("开始") },
                enabled = !busy,
            )
            OutlinedTextField(
                end,
                { end = it.take(2) },
                Modifier.weight(1f),
                singleLine = true,
                label = { Text("结束") },
                enabled = !busy,
            )
        }
        OutlinedTextField(
            zone,
            { zone = it.take(80) },
            Modifier.fillMaxWidth(),
            label = { Text("统计和提醒时区") },
            enabled = !busy,
            singleLine = true,
        )
        Chips(
            listOf("Asia/Shanghai" to "上海", ZoneId.systemDefault().id to "随本机", "UTC" to "UTC")
                .distinctBy { it.first },
            zone,
        ) {
            if (!busy) zone = it
        }
        if (!valid) Detail("请检查时间、整点和时区", true)
        Button(
            {
                busy = true
                scope.launch {
                    try {
                        val fields =
                            json(
                                "daily" to daily,
                                "forecast" to forecast,
                                "quota" to quota,
                                "auth" to auth,
                                "waiting" to waiting,
                                "hour" to time?.first,
                                "minute" to time?.second,
                                "quiet_start" to from,
                                "quiet_end" to to,
                                "timezone" to zone,
                            )
                        val saved = i.family.write("mobile/report-settings", fields, "PUT")
                        i.timezone = saved.text("timezone", zone)
                        i.refresh()
                        i.feedback("已保存日报与提醒设置")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        i.feedback("未确认保存结果，请刷新核对 · " + e.friendly())
                    } finally {
                        busy = false
                    }
                }
            },
            enabled = valid && !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (busy) "保存中" else "保存设置", color = tokens.textOnAccent)
        }
    }
}

@Composable
internal fun Reports(i: Insights) {
    val tokens = LocalHomeTokens.current
    var open by remember { mutableStateOf(false) }
    Remote(i.family, "mobile/report-settings", i.tick) { settings ->
        ActionLine(
            "日报与提醒设置",
            if (settings.optBoolean("daily"))
                "家庭日报已订阅 · " + pair(settings.optInt("hour"), settings.optInt("minute"))
            else "家庭日报未订阅",
            if (open) "收起" else "修改",
        ) {
            open = !open
        }
        if (open) key(settings.toString()) { Options(i, settings) }
    }
    Section("家庭日报", "仅保留最近 30 天。统计仅含你仍可查看的项目。")
    Results(i, "mobile/reports") { data ->
        if (data.rows().isEmpty()) Detail("还没有日报。可以在上方开启订阅。")
        data.rows().forEach { report ->
            HomeCard(accentBarColor = tokens.purple) {
                Section(
                    report.text("day"),
                    "生成于 " + i.time(report.optLong("at")) + " · 统计时区 " + report.text("zone"),
                )
                Text(
                    "等待输入 ${report.optInt("waiting")} 项",
                    style =
                        MaterialTheme.typography.labelMedium.copy(
                            fontFamily = HomeMonoFont
                        ),
                    color = tokens.textPrimary,
                )
                val media = report.optJSONObject("media")
                if (media != null) {
                    Text(
                        "已入库 ${media.optInt("imports")} 项" +
                            (if (media.isNull("missing")) ""
                            else " · 缺 ${media.optInt("missing")} 集")
                        ,
                        style =
                            MaterialTheme.typography.labelMedium.copy(
                                fontFamily = HomeMonoFont
                            ),
                        color = tokens.textPrimary,
                    )
                    if (media.optBoolean("partial")) Detail("部分剧集或入库记录待核实")
                }
                if (report.rows("usage").isEmpty()) Detail("当天无可比较的额度记录")
                else {
                    Detail("各组已观测消耗最多的窗口")
                    report.rows("usage").forEach { w ->
                        Text(
                            w.text("provider") + " · " + w.text("window") + " · " + w.amount(),
                            style =
                                MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = HomeMonoFont
                                ),
                            color = tokens.textPrimary,
                        )
                        Detail(w.cover())
                    }
                }
                if (report.optBoolean("partial")) Detail("部分数据缺失")
            }
        }
    }
}
