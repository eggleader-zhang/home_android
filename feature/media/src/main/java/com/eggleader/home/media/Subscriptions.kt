package com.eggleader.home.media

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

internal fun episodesOf(r: JSONObject): Map<Int, Set<Int>> {
    val values = r.optJSONObject("episode_scope") ?: return emptyMap()
    return values.keys().asSequence().associate { s ->
        s.toInt() to values.strings(s).map { it.toInt() }.toSet()
    }
}

internal fun scopeLabel(r: JSONObject): String {
    if (r.text("media_type") == "movie") return "电影"
    val selected = episodesOf(r)
    return if (selected.isNotEmpty())
        selected
            .toSortedMap()
            .flatMap { (s, episodes) -> episodes.sorted().map { keyOf(s, it) } }
            .joinToString("、")
    else r.strings("seasons").joinToString("、") { "第 $it 季" }.ifBlank { "全部正片季" }
}

internal fun keyOf(s: Int, e: Int) = "S%02dE%03d".format(java.util.Locale.ROOT, s, e)

internal fun stateName(v: String) =
    when (v) {
        "unknown",
        "review" -> "待核实"
        "pending" -> "正在处理"
        "upcoming",
        "future" -> "尚未播出"
        "in_library" -> "在库"
        "missing" -> "缺集"
        "playable" -> "已可播放"
        "indexed_pending",
        "imported" -> "已入库，等待索引"
        "aired" -> "已播出"
        "awaiting_import" -> "等待整理"
        "import_failed" -> "入库失败"
        "import_paused" -> "整理暂停"
        "unrouted" -> "等待入库方案"
        else -> friendlyState(v)
    }

@Composable
internal fun MovieDetail(c: Cinema, p: MoviePage, refresh: Long) {
    val type = p.type
    val id = p.id
    Stack {
        if (!c.discovery) {
            Section(p.title)
            if (c.video && type == "movie")
                Button({ c.open(p.copy(kind = "播放版本")) }) { Text("选择播放版本") }
            if (type == "tv" && c.video) {
                var s by remember { mutableStateOf("1") }
                var e by remember { mutableStateOf("1") }
                OutlinedTextField(
                    s,
                    { s = it.filter(Char::isDigit).take(2) },
                    label = { Text("季号") },
                )
                OutlinedTextField(
                    e,
                    { e = it.filter(Char::isDigit).take(3) },
                    label = { Text("集号") },
                )
                Button(
                    { c.open(p.copy(kind = "播放版本", season = s.toInt(), episode = e.toInt())) },
                    enabled = (s.toIntOrNull() ?: 0) > 0 && (e.toIntOrNull() ?: 0) > 0,
                ) {
                    Text("查找可播版本")
                }
            }
            return@Stack
        }
        Remote(c.app, "media-discovery/media/$type/$id", refresh) { data ->
            SurfaceCard {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Artwork(
                        c.app,
                        data.text("poster_path"),
                        Modifier.width(112.dp).aspectRatio(.67f),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Section(data.text("title", p.title), data.text("original_title"))
                        Text(
                            rating(data),
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Detail(data.text("date"))
                        if (c.library)
                            Detail(
                                if (data.optBoolean("in_library"))
                                    if (type == "tv") "有在库记录 · 按集核对" else "已在库"
                                else "暂无在库记录"
                            )
                    }
                }
                Detail(data.text("overview", "暂无简介"))
                if (type == "movie" && c.video)
                    Button({ c.open(p.copy(kind = "播放版本")) }, Modifier.fillMaxWidth()) {
                        Text("播放版本")
                    }
            }
            Remote(c.app, "mobile/media/subscriptions?media_type=$type&tmdb_id=$id", refresh) { mine
                ->
                val row = mine.rows().firstOrNull()
                if (row != null)
                    ActionLine("我的订阅", scopeLabel(row), friendlyState(row.text("status"))) {
                        c.openSubscription(row.getLong("id"))
                    }
                else if (c.subscribe)
                    Button({ c.open(p.copy(kind = "订阅设置")) }, Modifier.fillMaxWidth()) {
                        Text("设置订阅")
                    }
            }
            if (c.site)
                OutlinedButton({ c.open(p.copy(kind = "搜索站点")) }, Modifier.fillMaxWidth()) {
                    Text("选择站点搜资源")
                }
            val seasons = data.rows("seasons").filter { it.optInt("season_number") > 0 }
            if (type == "tv" && seasons.isNotEmpty()) {
                var season by remember {
                    mutableIntStateOf(
                        p.season.takeIf { it > 0 } ?: seasons.first().getInt("season_number")
                    )
                }
                Section("季集", "选择一集查看版本。库不可用时保留待核实状态。")
                Chips(
                    seasons.map {
                        val n = it.getInt("season_number")
                        n to "第 $n 季"
                    },
                    season,
                ) {
                    season = it
                }
                Remote(c.app, "mobile/media/tv/$id/seasons/$season", refresh) { list ->
                    list.rows("episodes").forEach { r ->
                        val n = r.getInt("episode_number")
                        ActionLine(
                            r.text("key") + "   " + r.text("title"),
                            r.text("air_date", "播出日期待定"),
                            stateName(r.text("status")),
                            if (c.video) {
                                { c.open(p.copy(kind = "播放版本", season = season, episode = n)) }
                            } else null,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun Subscription(c: Cinema, p: MoviePage, refresh: Long) {
    val id = p.subscription
    Remote(c.app, "mobile/media/subscriptions/$id", refresh) { row ->
        val type = row.text("media_type")
        val title = row.text("title")
        val detail = MoviePage("作品详情", row.getLong("tmdb_id"), type, title = title)
        Stack {
            SurfaceCard {
                Section(title, scopeLabel(row))
                Text(
                    if (row.optBoolean("enabled")) "追踪中" else "已暂停",
                    color = MaterialTheme.colorScheme.primary,
                )
                Detail(
                    (if (row.optBoolean("automatic")) "自动下载" else "手动确认下载") +
                        " · " +
                        stateName(row.text("status"))
                )
                Detail(
                    row.text("next_run_at").take(16).replace('T', ' ').let {
                        if (it.isEmpty()) "" else "下次检查 · $it"
                    }
                )
                OutlinedButton({ c.tracking(id) }, Modifier.fillMaxWidth()) { Text("查看与调整追踪状态") }
                if (c.subscribe) {
                    Button(
                        { c.open(detail.copy(kind = "订阅设置", subscription = id)) },
                        Modifier.fillMaxWidth(),
                    ) {
                        Text("修改订阅范围与规则")
                    }
                    TextButton({
                        c.ask("重新检索", "按当前站点和规则预览，不会下发下载。", "开始检索") {
                            if (
                                c.submit("candidate", id, "mobile/media/subscriptions/$id/scan") !=
                                    null
                            ) {
                                c.notice("已加入检索，请稍后刷新")
                                c.reload()
                            }
                        }
                    }) {
                        Text("检查候选资源")
                    }
                }
                if (type == "tv" && c.app.supports("calendar"))
                    Toggle("到达与缺集提醒", row.optBoolean("reminders")) { value ->
                        c.execute {
                            c.app.write(
                                "mobile/media/subscriptions/$id/reminders",
                                json("enabled" to value, "timezone" to ZoneId.systemDefault().id),
                                "PUT",
                            )
                            c.reload()
                        }
                    }
                TextButton({ c.open(detail) }) { Text("查看作品与播放版本") }
            }
            if (c.subscribe) {
                Section("本轮候选", "确认前会读取种子文件并核对实际覆盖。")
                if (row.rows("candidates").isEmpty()) Detail("暂无可确认的资源")
                row.rows("candidates").forEach { r ->
                    ActionLine(
                        r.text("title"),
                        r.strings("outside").joinToString("、").let {
                            if (it.isBlank()) "检查实际覆盖" else "包含范围外剧集 · $it"
                        },
                        "预检",
                    ) {
                        c.open(
                            detail.copy(
                                kind = "核对下载",
                                subscription = id,
                                resource = r.getLong("resource_id"),
                                run = r.getLong("run_id"),
                                title = r.text("title"),
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SubscriptionForm(c: Cinema, p: MoviePage, refresh: Long) {
    if (!c.subscribe) return
    val id = p.id
    val type = p.type
    Remote(
        c.app,
        "subscription-form-$id-${p.subscription}",
        refresh,
        fetch = {
            coroutineScope {
                val d = async { c.app.read("media-discovery/media/$type/$id") }
                val targets = async { c.app.read("mobile/download-targets?media_type=$type") }
                val sites = async { c.app.read("media-discovery/sources") }
                val existing =
                    if (p.subscription > 0)
                        c.app.read("mobile/media/subscriptions/${p.subscription}")
                    else null
                json(
                    "media" to d.await(),
                    "targets" to targets.await(),
                    "sites" to sites.await(),
                    "existing" to existing,
                )
            }
        },
    ) { bundle ->
        key(bundle) { Editor(c, p, bundle) }
    }
}

internal fun validatedScope(
    seasons: Set<Int>,
    episodes: Map<Int, Set<Int>>,
    individual: Boolean,
): JSONObject? {
    if (!individual) return null
    require(seasons.isNotEmpty() && seasons.all { !episodes[it].isNullOrEmpty() })
    require(seasons.sumOf { episodes.getValue(it).size } <= 500)
    return JSONObject().apply {
        for (s in seasons.sorted()) {
            require(s in 1..99 && episodes.getValue(s).all { it in 1..999 })
            put(s.toString(), org.json.JSONArray(episodes.getValue(s).sorted()))
        }
    }
}

@Composable
private fun Editor(c: Cinema, p: MoviePage, bundle: JSONObject) {
    val media = bundle.getJSONObject("media")
    val old = bundle.optJSONObject("existing")
    val base = old?.optJSONObject("rules") ?: c.preference ?: JSONObject()
    val sources =
        bundle.getJSONObject("sites").rows().filter {
            it.optBoolean("is_active") && it.optBoolean("enabled")
        }
    val plans = bundle.getJSONObject("targets")
    val series = p.type == "tv"
    val seasons = media.rows("seasons").map { it.optInt("season_number") }.filter { it in 1..99 }
    var selected by remember {
        mutableStateOf(old?.strings("seasons").orEmpty().mapNotNull { it.toIntOrNull() }.toSet())
    }
    var individual by remember { mutableStateOf(old?.optJSONObject("episode_scope") != null) }
    var episodes by remember { mutableStateOf(episodesOf(old ?: JSONObject())) }
    var sites by remember {
        mutableStateOf(
            base
                .strings("site_ids")
                .mapNotNull { it.toLongOrNull() }
                .toSet()
                .intersect(sources.map { it.getLong("id") }.toSet())
        )
    }
    var tracking by remember { mutableStateOf(old?.optBoolean("enabled") ?: false) }
    var auto by remember { mutableStateOf(old?.optBoolean("automatic") == true) }
    var target by remember { mutableLongStateOf(old?.optLong("target_id", -1) ?: -1L) }
    val plan = plans.rows().find { it.getLong("id") == target }
    val quality = base.optJSONObject("selection_overrides") ?: JSONObject()
    val limits = base.optJSONObject("limit_overrides") ?: JSONObject()
    var preferred by remember {
        mutableStateOf(quality.strings("resolutions").firstOrNull() ?: "1080p")
    }
    var strict by remember { mutableStateOf(quality.strings("resolutions").size == 1) }
    var free by remember { mutableStateOf(quality.optBoolean("free_only", true)) }
    var hdr by remember { mutableStateOf(quality.text("hdr", "any")) }
    var size by remember { mutableStateOf(quality.optInt("max_size_gb", 80).toString()) }
    var daily by remember { mutableStateOf(limits.optInt("max_downloads_per_day", 3).toString()) }
    var reserve by remember { mutableStateOf(limits.optInt("min_free_space_gb", 20).toString()) }
    var goal by remember { mutableStateOf(base.optJSONObject("goal")?.text("target") ?: "") }
    val scope = runCatching { validatedScope(selected, episodes, individual) }.getOrNull()
    val summary =
        if (!series) "电影"
        else if (individual && scope == null) "每季至少选一集，共不超过 500 集"
        else scopeLabel(json("seasons" to selected.sorted(), "episode_scope" to scope))
    val resolution = if (strict) "仅 $preferred" else "优先 $preferred"
    val canAuto = tracking && plan != null && plans.optBoolean("automatic")
    Stack {
        Section(p.title, if (old != null) "保存前请核对新旧范围和质量限制" else "默认手动确认下载")
        if (series)
            SurfaceCard {
                Section("追踪范围", summary)
                Chips(listOf(false to "按季", true to "逐集选择"), individual) { individual = it }
                if (!individual) Detail("不选季时将追踪全部正片季")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    seasons.forEach { n ->
                        FilterChip(
                            n in selected,
                            { selected = if (n in selected) selected - n else selected + n },
                            label = { Text("第 $n 季") },
                        )
                    }
                }
                if (individual) {
                    for (n in selected.sorted()) {
                        Text("第 $n 季 · 已选 ${episodes[n].orEmpty().size} 集")
                        Remote(c.app, "mobile/media/tv/${p.id}/seasons/$n") { data ->
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                data.rows("episodes").forEach { item ->
                                    val k = item.getInt("episode_number")
                                    val group = episodes[n].orEmpty()
                                    FilterChip(
                                        k in group,
                                        {
                                            episodes =
                                                episodes +
                                                    (n to if (k in group) group - k else group + k)
                                        },
                                        label = {
                                            Text("第 $k 集 · " + stateName(item.text("status")))
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        SurfaceCard {
            Section("站点与目标")
            if (sources.isEmpty()) Detail("没有可搜索的站点，请先在家庭服务中配置")
            sources.forEach { row ->
                val id = row.getLong("id")
                Toggle(row.text("name"), id in sites) { sites = if (it) sites + id else sites - id }
            }
            Toggle("开启追踪", tracking) {
                tracking = it
                if (!it) auto = false
            }
            Chips(
                listOf(-1L to "暂无目标") + plans.rows().map { it.getLong("id") to it.text("name") },
                target,
            ) {
                target = it
                if (it < 0) auto = false
            }
            Section("完成条件")
            Chips(
                buildList {
                    add("" to "不设质量目标")
                    if (c.library) add("library" to "媒体库")
                    if (c.app.can("MEDIA_ORGANIZER_READ")) add("local" to "本地文件")
                },
                goal,
            ) {
                goal = it
            }
        }
        SurfaceCard {
            Section("质量与限制", resolution)
            Chips(listOf("1080p", "2160p", "720p").map { it to it }, preferred) { preferred = it }
            Toggle("必须满足所选分辨率", strict) { strict = it }
            Chips(listOf("any" to "不限 HDR", "require" to "必须 HDR", "exclude" to "排除 HDR"), hdr) {
                hdr = it
            }
            Numeric("单个资源上限 GB", size) { size = it }
            Toggle("仅免费资源", free) { free = it }
            Numeric("每日下载上限", daily) { daily = it }
            Numeric("剩余空间下限 GB", reserve) { reserve = it }
            Toggle("自动下载", auto, enabled = canAuto || auto) { auto = it }
            if (!canAuto) Detail("需要开启全局自动下载、追踪并选择入库方案")
        }
        val ready =
            (!tracking || sites.isNotEmpty()) &&
                (!individual || scope != null) &&
                (!auto || canAuto) &&
                (daily.toIntOrNull() ?: 0) in 1..30 &&
                (reserve.toIntOrNull() ?: -1) in 0..100000 &&
                (size.toIntOrNull() ?: 0) in 1..2048 &&
                (target == -1L || plan != null)
        val description =
            listOfNotNull(
                    old?.let { "原范围 · " + scopeLabel(it) },
                    "新范围 · $summary",
                    resolution +
                        " · HDR " +
                        mapOf("any" to "不限", "require" to "必须", "exclude" to "排除")[hdr],
                    "站点 · " +
                        sources
                            .filter { it.getLong("id") in sites }
                            .joinToString { it.text("name") }
                            .ifEmpty { "未选" },
                    "入库 · " + (plan?.text("name") ?: "暂无目标"),
                    "追踪" + if (tracking) "开启" else "关闭",
                    if (auto) "允许自动下载" else "手动确认下载",
                    (if (free) "仅免费" else "允许非免费") +
                        " · 单项 $size GB · 每日 $daily 项 · 保留 $reserve GB",
                )
                .joinToString("\n")
        Section("确认订阅", description)
        if (!ready) Detail("请核对选集、站点、目标与数值限制", true)
        Button(
            {
                c.ask("保存订阅", description, if (auto) "确认并开启自动下载" else "确认保存") {
                    val order =
                        if (strict) listOf(preferred)
                        else (listOf(preferred, "1080p", "2160p", "720p")).distinct()
                    val selection =
                        JSONObject(quality.toString())
                            .put("resolutions", org.json.JSONArray(order))
                            .put("free_only", free)
                            .put("hdr", hdr)
                            .put("max_size_gb", size.toInt())
                    val caps =
                        JSONObject(limits.toString())
                            .put("max_downloads_per_day", daily.toInt())
                            .put("min_free_space_gb", reserve.toInt())
                    val rules =
                        json(
                            "selection_overrides" to selection,
                            "site_ids" to sites.sorted(),
                            "seasons" to selected.sorted(),
                            "episode_scope" to scope,
                            "limit_overrides" to caps,
                            "automatic_download" to auto,
                            "tv_search_mode" to
                                (if (individual) "episodes"
                                else base.text("tv_search_mode", "episodes")),
                            "goal" to
                                if (goal.isEmpty()) null
                                else
                                    JSONObject(
                                            (base.optJSONObject("goal") ?: JSONObject()).toString()
                                        )
                                        .put("target", goal)
                                        .put("hdr", hdr)
                                        .put(
                                            "resolutions",
                                            org.json.JSONArray(
                                                if (strict) listOf(preferred)
                                                else emptyList<String>()
                                            ),
                                        ),
                        )
                    val body =
                        json(
                            "tmdb_id" to p.id,
                            "media_type" to p.type,
                            "rules" to rules,
                            "target_id" to plan?.getLong("id"),
                            "target_version" to plan?.text("version"),
                            "enabled" to tracking,
                            "expected_state" to old?.text("expected_state"),
                            "confirmed_episode_scope" to old?.optJSONObject("episode_scope"),
                        )
                    val id =
                        c.submit(
                            "subscription",
                            p.id,
                            "mobile/media/subscriptions" +
                                if (old != null) "/${p.subscription}" else "",
                            body,
                            if (old != null) "PUT" else "POST",
                        )
                    if (id != null) {
                        c.preference =
                            json(
                                "selection_overrides" to selection,
                                "limit_overrides" to caps,
                                "site_ids" to sites.toList(),
                            )
                        c.back()
                        c.openSubscription(id)
                        c.reload()
                    }
                }
            },
            enabled = ready,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("核对并保存")
        }
    }
}

@Composable
internal fun Numeric(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(
        value,
        { change(it.filter(Char::isDigit).take(6)) },
        singleLine = true,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions =
            androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
            ),
    )
}
