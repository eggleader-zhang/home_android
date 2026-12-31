package com.eggleader.home.media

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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

@Composable
internal fun SiteSearch(c: Cinema, p: MoviePage, refresh: Long) {
    if (!c.site || !c.discovery) return
    val tokens = LocalHomeTokens.current
    var selected by remember { mutableStateOf(emptySet<Long>()) }
    var run by remember { mutableIntStateOf(0) }
    Section(p.title, "点搜索后才会将片名发往所选站点。每次最多选两个。")
    Remote(c.app, "media-discovery/sources", refresh) { data ->
        val sources = data.rows().filter { it.optBoolean("enabled") && it.optBoolean("is_active") }
        Stack {
            HomeCard {
                if (sources.isEmpty()) Detail("暂无可用站点")
                else
                    sources.forEach { s ->
                        val id = s.getLong("id")
                        Toggle(
                            s.text("name"),
                            id in selected,
                            selected.size < 2 || id in selected,
                        ) {
                            selected = if (it) selected + id else selected - id
                            run = 0
                        }
                    }
                Button(
                    { run++ },
                    enabled = sources.any { it.optLong("id") in selected },
                    shape = RoundedCornerShape(tokens.controlRadius),
                ) {
                    Text("搜索所选站点")
                }
            }
            if (run > 0)
                key(run) {
                    if (p.id == 0L) Detail("当前按关键词检索。请从具体作品进入站点搜索再核对下载。")
                    for (site in sources.filter { it.optLong("id") in selected }) key(
                        site.getLong("id")
                    ) {
                        var page by remember { mutableIntStateOf(1) }
                        val url =
                            "media-discovery/resources?site_id=${site.getLong("id")}&keyword=${query(p.title)}&media_type=${p.type}&page=$page"
                        Section(site.text("name"))
                        Remote(c.app, url, run) { result ->
                            val rows = result.rows()
                            if (rows.isEmpty()) Detail("本站没有匹配资源")
                            rows.forEach { r ->
                                val resource = r.optLong("resource_id")
                                val valid = c.download && p.id > 0 && resource > 0
                                val seeders = candidateSeeders(r)
                                val size = candidateSize(r)
                                val meta =
                                    listOf(
                                            r.text("resolution"),
                                            size?.let { bytes(it) }.orEmpty(),
                                            seeders?.let { "做种 $it" }.orEmpty(),
                                        )
                                        .filter { it.isNotBlank() }
                                        .joinToString(" · ")
                                HomeCard(
                                    accentBarColor = if (valid) tokens.accent else tokens.border,
                                    onClick =
                                        if (valid) {
                                            {
                                                c.open(
                                                    p.copy(
                                                        kind = "核对下载",
                                                        resource = resource,
                                                        title = r.text("title"),
                                                    )
                                                )
                                            }
                                        } else null,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Column(
                                            Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                r.text("title", "未命名资源"),
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = tokens.textPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (meta.isNotBlank())
                                                Text(
                                                    meta,
                                                    style =
                                                        MaterialTheme.typography.labelSmall.copy(
                                                            fontFamily = HomeMonoFont
                                                        ),
                                                    color = tokens.textSecondary,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                        }
                                        HomeBadge(
                                            text =
                                                r.text("resolution").ifBlank {
                                                    if (valid) "预检" else "不可用"
                                                },
                                            color = if (valid) tokens.accent else tokens.textTertiary,
                                            mono = true,
                                        )
                                    }
                                }
                            }
                            Pager(
                                page,
                                page < 100 && result.optBoolean("has_more", rows.isNotEmpty()),
                            ) {
                                page = it
                            }
                        }
                    }
                }
        }
    }
}

@Composable
internal fun DownloadPreview(c: Cinema, p: MoviePage, refresh: Long) {
    val tokens = LocalHomeTokens.current
    val candidate = p.subscription > 0
    var target by remember(refresh) { mutableStateOf<JSONObject?>(null) }
    val request = remember(refresh, target) { mutableStateOf<JSONObject?>(null) }
    Stack {
        Section(p.title, "本次只核对资源信息。确认后才会提交下载。")
        // 超规则手动选种提示：仅放宽自动筛选规则，空间与冲突预检仍然执行。
        if (p.allowRuleOverride) {
            HomeCard(accentBarColor = tokens.warning) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "超规则手动选种",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    HomeBadge(
                        text = "已放宽自动筛选",
                        color = tokens.warning,
                        dot = true,
                        mono = true,
                    )
                }
                Detail("已放宽自动筛选规则，仍执行空间与冲突预检，请确认覆盖范围与剩余空间。")
            }
        }
        if (!candidate)
            Remote(c.app, "mobile/download-targets?media_type=${p.type}", refresh) { list ->
                if (list.rows().isEmpty()) Detail("没有可用的下载目标")
                val rows = list.rows()
                val names = rows.associate { it.getLong("id") to it.text("name") }
                HomeSectionTabs(
                    items = rows.map { it.getLong("id") },
                    selected = target?.optLong("id") ?: -1L,
                    label = { names[it] ?: "下载目标" },
                    onSelect = { id ->
                        target = rows.firstOrNull { it.getLong("id") == id }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        else Detail("沿用订阅目标 · 第 ${p.run} 轮")
        Button(
            {
                val intent =
                    json(
                        "resource_id" to p.resource,
                        "tmdb_id" to p.id,
                        "media_type" to p.type,
                        // 显式传入纯布尔值，供后端按 strict 模式校验并生成对应签名。
                        "allow_rule_override" to p.allowRuleOverride,
                    )
                if (candidate) {
                    intent.put("sub_id", p.subscription).put("run_id", p.run)
                } else
                    intent
                        .put("target_id", target!!.getLong("id"))
                        .put("target_version", target!!.getString("version"))
                request.value = null
                c.execute { request.value = c.app.write("mobile/media/download-preflight", intent) }
            },
            enabled = candidate || target != null,
            shape = RoundedCornerShape(tokens.controlRadius),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("检查覆盖与剩余空间")
        }
        request.value?.let { r ->
            val size = r.optLong("size")
            val free = r.optLong("free", -1)
            val eligible = r.optBoolean("eligible")
            val summary =
                listOf(
                        r.text("target"),
                        "实际覆盖 · " + r.strings("coverage").joinToString("、"),
                        "需要 ${bytes(size)} · 剩余 " + if (free >= 0) bytes(free) else "未知",
                    )
                    .joinToString("\n")
            HomeCard(accentBarColor = if (eligible) tokens.success else tokens.danger) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "下载预检",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    HomeBadge(
                        text = if (eligible) "可提交" else "未通过",
                        color = if (eligible) tokens.success else tokens.danger,
                        dot = true,
                        mono = true,
                    )
                }
                Text(
                    summary,
                    style =
                        MaterialTheme.typography.bodySmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textSecondary,
                )
                for ((key, label) in
                    listOf("outside" to "超出所选范围", "conflicts" to "已在库、正在处理或不在需求范围")) {
                    val items = r.strings(key)
                    if (items.isNotEmpty()) Detail("$label · " + items.joinToString("、"), true)
                }
                if (free < size) Detail("空间不足或无法核实，请换目标后重试", true)
                val check = r.optJSONObject("confirmation")
                if (!eligible || check == null) Detail("未通过预检，请换一个资源或目标。", true)
                else
                    Button({
                        c.ask("确认下载", "${p.title}\n$summary", "提交下载") {
                            request.value = null
                            if (check.optLong("expires") <= System.currentTimeMillis() / 1000) {
                                c.notice("预检已过期，请重新核对")
                                return@ask
                            }
                            // 直接透传 download-preflight 返回的完整 confirmation 对象，
                            // 保留其中的 allow_rule_override 与 proof 签名，避免字段丢失或签名失效。
                            c.submit(
                                    if (candidate) "candidate" else "download",
                                    p.resource,
                                    "mobile/media/resources/${p.resource}/download",
                                    check,
                                )
                                ?.let {
                                    c.back()
                                    c.enterDownloads(it)
                                }
                        }
                    }) {
                        Text("核对并下载")
                    }
            }
        }
    }
}

internal fun timeText(ms: Long): String {
    val secs = ms.coerceAtLeast(0) / 1000
    return if (secs >= 3600) "%d:%02d:%02d".format(secs / 3600, secs / 60 % 60, secs % 60)
    else "%02d:%02d".format(secs / 60, secs % 60)
}

internal fun liveLabel(row: JSONObject, now: Long): String {
    val sample = row.optLong("sampled")
    if (sample <= 0) return "流程记录 · 暂无实时速度"
    val elapsed = now - sample
    val clock =
        java.time.Instant.ofEpochSecond(sample)
            .atZone(ZoneId.systemDefault())
            .toLocalTime()
            .withNano(0)
    if (elapsed !in -3L..15L) return "$clock · 上次采样"
    val speed = row.optLong("speed")
    val eta = row.optLong("eta", -1)
    return "$clock · ${bytes(speed)}/s" +
        if (speed > 0 && eta > 0) " · 剩余 ${timeText(eta*1000)}" else ""
}

/** 下载任务列表：统一卡片、状态徽标、主题进度条与等宽数字。 */
@Composable
internal fun Downloads(c: Cinema, p: MoviePage, refresh: Long) {
    val tokens = LocalHomeTokens.current
    var page by remember { mutableIntStateOf(1) }
    val single = p.id > 0
    val url =
        "mobile/downloads/progress?" + if (single) "ids=${p.id}" else "skip=${(page-1)*30}&limit=30"
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(3000)
            now = System.currentTimeMillis() / 1000
        }
    }
    Remote(c.app, url, refresh, if (single) 3000L else 10000L,
        initialRead = if (single) null else { publish ->
            val basic = c.app.read("$url&live=false")
            val ids = basic.optJSONArray("sample_ids")
            if (ids == null || ids.length() == 0) basic
            else {
                val requested = (0 until ids.length()).map { ids.getLong(it) }
                require(requested.size <= 30 && requested.all { it > 0 })
                publish(basic)
                val samples = c.app.read("mobile/downloads/progress?limit=30&ids=" + requested.joinToString(","))
                    .rows().associateBy { it.getLong("id") }
                val merged = basic.rows().map { row -> samples[row.getLong("id")] ?: row }
                JSONObject(basic.toString()).put("items", org.json.JSONArray(merged))
            }
        },
    ) { list ->
        Stack {
            val rows = list.rows()
            if (rows.isEmpty()) {
                HomeCard(accentBarColor = tokens.border) {
                    Text(
                        "这里还没有可查看的下载",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textSecondary,
                    )
                    Text(
                        "提交下载后会在这里显示实时进度、整理阶段与入库操作。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textTertiary,
                    )
                }
            }
            for (r in rows) {
                val id = r.getLong("id")
                val progress = r.optInt("progress").coerceIn(0, 100)
                val state = r.text("status")
                val stage = r.text("stage")
                val label =
                    if (
                        progress == 100 &&
                            state in setOf("downloading", "completed", "pending", "downloaded")
                    )
                        "等待整理"
                    else stateName(state)
                val tone =
                    when {
                        state.contains("failed") || state in setOf("missing", "stalled") -> tokens.danger
                        label == "等待整理" || stage.isNotBlank() && stage != state -> tokens.warning
                        progress >= 100 -> tokens.success
                        else -> tokens.accent
                    }
                HomeCard(
                    accentBarColor = tone,
                    onClick =
                        if (!single) {
                            { c.enterDownloads(id) }
                        } else null,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                r.text("title", "未命名下载"),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = tokens.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val coverage = r.strings("coverage").joinToString("、")
                            if (coverage.isNotBlank())
                                Text(
                                    coverage,
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = HomeMonoFont
                                        ),
                                    color = tokens.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                        }
                        HomeBadge(text = label, color = tone, dot = true, mono = true)
                    }
                    HomeProgressBar(
                        progress = progress / 100f,
                        color = tone,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "$progress%   $label" +
                            if (stage.isNotEmpty() && stage != state) " · ${stateName(stage)}"
                            else "",
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont,
                                fontWeight = FontWeight.Bold,
                            ),
                        color = tone,
                    )
                    Detail(liveLabel(r, now))
                    if (single) {
                        val flow = r.optLong("workflow_id")
                        if (flow > 0 && c.app.can("MEDIA_DISCOVERY_READ"))
                            OutlinedButton(
                                { c.workflow(flow) },
                                shape = RoundedCornerShape(tokens.controlRadius),
                            ) {
                                Text("查看整理与入库流程")
                            }
                        if (state.contains("failed"))
                            Detail(
                                if (flow > 0) "请检查流程失败原因，避免重复下载。"
                                else "请检查来源和磁盘空间后重试。",
                                true,
                            )
                        val action = r.text("action")
                        val verb = mapOf("pause" to "暂停", "resume" to "恢复", "retry" to "重试")[action]
                        if (verb != null && c.download && !(action == "retry" && flow > 0))
                            Button(
                                {
                                    c.ask(
                                        "${verb}下载",
                                        r.text("title") + "\n将重新核对任务归属和状态。",
                                        verb,
                                    ) {
                                        if (
                                            c.submit(
                                                "owned_download",
                                                id,
                                                "mobile/downloads/$id/actions",
                                                json("action" to action),
                                            ) != null
                                        )
                                            c.reload()
                                    }
                                },
                                shape = RoundedCornerShape(tokens.controlRadius),
                            ) {
                                Text(verb)
                            }
                        if (r.optLong("tmdb_id") > 0)
                            TextButton({ c.detail(r) }) { Text("查看作品与在库版本") }
                    }
                }
            }
            if (!single) Pager(page, list.optBoolean("more")) { page = it }
        }
    }
}
