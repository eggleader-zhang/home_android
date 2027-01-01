package com.eggleader.home.music

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import org.json.JSONObject

private const val subs = MusicLibraryRoutes.subscriptions

@Composable
internal fun MusicStatus(row: JSONObject) {
    val tokens = LocalHomeTokens.current
    val stage = row.text("stage")
    val tint = when (stage) {
        "confirmed" -> tokens.success
        "needs_review", "blocked", "failed" -> tokens.warning
        "waiting", "paused", "deferred" -> tokens.textSecondary
        else -> tokens.accent
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(row.text("title").ifEmpty { "音乐处理" }, Modifier.weight(1f),
            fontWeight = FontWeight.Bold, color = tokens.textPrimary)
        HomeBadge(row.stageTitle(), color = tint)
    }
    if (row.has("entity_kind")) Detail(description(
        row.text("artist"), musicKinds[row.text("entity_kind")].orEmpty(),
        if (row.optInt("track_count") > 0) "已入库 ${row.optInt("confirmed")} / ${row.optInt("track_count")} 首" else ""
    ))
    if (row.text("message").isNotEmpty()) Detail(row.text("message"))
    if (stage == "downloading") {
        val percent = row.optInt("progress").coerceIn(0, 100)
        LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
        Detail("下载进度 $percent%")
    }
    if (row.text("next_retry_at").isNotBlank()) {
        Detail("下次检查 ${row.text("next_retry_at").take(16).replace('T', ' ')}")
    }
}

private fun Studio.openRun(row: JSONObject) {
    open(Shelf("处理详情", id = row.getLong("id").toString(), title = row.text("title")))
}

@Composable
private fun RunLink(st: Studio, row: JSONObject) {
    Panel(onTap = { st.openRun(row) }) {
        MusicStatus(row)
        val tracks = row.rows("import_scope").joinToString("、") { it.text("title") }
        if (tracks.isNotBlank()) Detail(tracks)
        TextButton({ st.openRun(row) }) { Text("处理详情") }
    }
}

// Keep the original page for offline snapshots. Separate only the single-run
// subscriptions with a visible management link in the current review page.
internal fun JSONObject.progressRows(): List<JSONObject> {
    val pending = optJSONObject("reviews")?.rows().orEmpty().flatMap { it.rows("subscriptions") }
        .map { it.optLong("id") }.filter { it > 0 }.toSet()
    return rows().filterNot {
        it.text("stage") == "needs_review" && it.optInt("run_count") == 1 && it.optLong("id") in pending
    }
}

internal fun JSONObject.packageScopeLabel(): String {
    val audio = optInt("audio_count")
    if (audio <= 0) return ""
    val targets = optInt("import_count")
    if (text("outcome") !in setOf("selected", "review") || targets <= 0) return "资源包含 $audio 首"
    return "下载 $audio 首 · 仅入库 $targets 首"
}

internal fun JSONObject.fileScopeLabel() = when (opt("selected")) {
    true -> "目标分轨"
    false -> "跳过"
    else -> ""
}

@Composable
internal fun SubscriptionList(st: Studio) {
    val list = "$subs?page=${st.subscriptionsPage + 1}&limit=30"
    val reviews = "music/reviews?page=${st.reviewsPage + 1}&limit=30"
    LibraryResult(st, "$list|$reviews", read = {
        val data = st.api.read(list)
        if (!data.optBoolean("offline")) data.put("reviews", st.api.read(reviews))
        data
    }) { data ->
        val offline = data.optBoolean("offline")
        if (offline) Panel {
            Section("离线 · 上次订阅摘要", "联网后刷新，核对实时进度和待确认项。")
            TextButton(st::reload) { Text("重试") }
        }
        data.optJSONObject("reviews")?.let { decisions ->
            if (decisions.rows().isNotEmpty()) {
                Section("待我确认", "${decisions.optInt("total")} 项")
                for (row in decisions.rows()) {
                    RunLink(st, row)
                    for (sub in row.rows("subscriptions")) {
                        TextButton({
                            st.open(Shelf("订阅详情", id = sub.getLong("id").toString(), title = sub.text("title")))
                        }) { Text("管理订阅 · ${sub.text("title")}") }
                    }
                }
            }
            MusicPager(st.reviewsPage, decisions) { st.reviewsPage = it }
        }
        val progress = data.progressRows()
        val label = if (offline) "我的订阅 · ${data.optInt("total")} 项"
            else if (data.optInt("total_pages") > 1) "订阅进度 · 本页 ${progress.size} 项"
            else "订阅进度 · ${progress.size} 项"
        Headline(label, refresh = st::reload)
        if (data.rows().isEmpty()) Panel {
            Section("还没有订阅", "选择一首歌、一张专辑或一位音乐人，预览曲库缺口。")
            Button({ st.section = "发现音乐" }) { Text("去发现音乐") }
        }
        for (item in progress) {
            val show = {
                st.open(Shelf("订阅详情", id = item.getLong("id").toString(), title = item.text("title")))
            }
            Panel(onTap = if (offline) null else show) {
                MusicStatus(item)
                if (!offline) {
                    for (run in item.rows("runs")) {
                        HorizontalDivider()
                        TextButton({ st.openRun(run) }) {
                            Text("${run.text("title")} · ${run.stageTitle()}")
                        }
                        if (run.text("stage") == "downloading")
                            LinearProgressIndicator(progress = { run.optInt("progress").coerceIn(0,100) / 100f }, modifier = Modifier.fillMaxWidth())
                    }
                    TextButton(show) { Text("订阅详情 · ${item.optInt("run_count")} 项") }
                }
            }
        }
        if (!offline) MusicPager(st.subscriptionsPage, data) { st.subscriptionsPage = it }
    }
}

@Composable
internal fun SubscriptionDetail(st: Studio, p: Shelf) {
    val route = "$subs/${p.id}"
    LibraryResult(st, route) { item ->
        if (item.optLong("id") != p.id.toLong()) {
            FailureLine("订阅已变化，请刷新核对", st::reload)
            return@LibraryResult
        }
        fun change(action: String) {
            val payload = json("action" to action, "expected_revision" to item.getLong("revision"))
            st.musicCommand(p.id.toLong(), route, payload, "PATCH") {
                if (action == "cancel" && st.top == p) st.back()
            }
        }
        Panel {
            MusicStatus(item)
            if (item.text("entity_kind") == "artist") {
                val options = item.optJSONObject("options") ?: json()
                Detail(description(
                    if (options.optBoolean("history")) "含历史作品" else "只追新",
                    if (options.optBoolean("singles")) "含单曲" else "",
                    if (options.optBoolean("extras")) "含精选与现场" else "",
                    item.text("baseline").take(10),
                ))
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (item.hasAction("check")) TextButton({ change("check") }, enabled = !st.busy) { Text("立即检查") }
                if (item.hasAction("pause")) TextButton({ change("pause") }, enabled = !st.busy) { Text("暂停") }
                if (item.hasAction("resume")) TextButton({ change("resume") }, enabled = !st.busy) { Text("恢复") }
                if (item.hasAction("cancel")) TextButton({
                    st.ask("取消订阅", "保留已入库文件。已开始的下载和其他订阅仍会继续。") { change("cancel") }
                }, enabled = !st.busy) { Text("取消订阅") }
            }
        }
        Section("处理进度", "共 ${item.optInt("run_count")} 项")
        for (run in item.rows("runs")) RunLink(st, run)
    }
}

@Composable
internal fun ProcessingDetail(st: Studio, p: Shelf) {
    LibraryResult(st, "music/runs/${p.id}") { run ->
        if (run.optLong("id") != p.id.toLong()) {
            FailureLine("当前任务已变化，请刷新核对", st::reload)
            return@LibraryResult
        }
        Panel {
            MusicStatus(run)
            val scope = run.optJSONObject("download_scope")
            if (scope != null && scope.optLong("size") > 0) {
                Detail(description(if (scope.optBoolean("reused")) "复用已有资源" else "整包下载",
                    "${scope.optInt("audio_count")} 首", bytes(scope.optLong("size"))))
            }
            if (run.text("stage") == "verifying") Detail("等待指定媒体库读回，核验期间不会再次下载。")
            if (run.text("stage") == "needs_review") TextButton(st::back) { Text("稍后处理") }
        }
        val tracks = run.rows("import_scope")
        if (tracks.isNotEmpty()) Section("本次入库范围", "${tracks.size} 首")
        for (track in tracks) TrackScope(st, track)
        if (run.rows("sites").isNotEmpty()) Panel {
            Section("站点检索", "${run.optInt("raw_count")} 条 · 去重后 ${run.optInt("unique_count")} 条")
            for (site in run.rows("sites")) {
                HorizontalDivider()
                Section(site.text("site"), "${site.optInt("pages")} 页 · ${site.optInt("count")} 条")
                Detail(site.strings("keywords").joinToString(" / "))
                Detail(site.text("message"), site.text("status") != "ok")
            }
        }
        var choice by remember(run.getLong("revision"), st.refresh) { mutableStateOf("") }
        val resources = run.rows("candidates")
        if (resources.isNotEmpty()) {
            Section("资源匹配", "${resources.size} 条" + if (run.optBoolean("truncated")) " · 只展示部分候选" else "")
            for (row in resources) key(row.text("id")) {
                val fingerprint = row.text("fingerprint")
                ResourceOption(row, run.hasAction("choose") && fingerprint.matches(Regex("[a-f0-9]{64}")), choice == fingerprint) {
                    choice = fingerprint
                }
            }
        }
        val selected = resources.firstOrNull { choice.isNotEmpty() && it.text("fingerprint") == choice }
        RunDecisions(st, run, selected)
    }
}

@Composable
private fun TrackScope(st: Studio, track: JSONObject) {
    Panel {
        Section("${track.optInt("disc_number")}.${track.optInt("position")}  ${track.text("title")}",
            description(track.text("artist"), track.text("album"),
                if (track.optLong("duration_ms") > 0) stampTime(track.optLong("duration_ms")) else ""))
        if (track.text("local_title").isNotEmpty()) {
            Detail(description("本地", track.text("local_title"), track.text("local_album"),
                stampTime(track.optLong("local_duration_ms"))))
        }
        for (lib in track.rows("libraries")) {
            val native = lib.text("native_id")
            val server = lib.optLong("server_id")
            if (lib.text("server_type").equals("plex", true) && server > 0 && native.matches(Regex("[1-9][0-9]{0,15}"))) {
                TextButton({
                    st.run {
                        val result = st.api.read("music/servers/$server/tracks/$native/playback").getJSONObject("track")
                        val albumId = result.text("parent_id")
                        if (result.text("id") != native || result.optLong("server_id") != server ||
                            (result.text("library_id").isNotBlank() && result.text("library_id") != lib.text("library_id")) ||
                            !albumId.matches(Regex("[1-9][0-9]{0,15}")))
                            st.notice("未找到关联专辑，可在我的音乐中按曲名查找")
                        else st.open(Shelf("专辑", server = server, id = albumId, title = result.text("album")))
                    }
                }, enabled = !st.busy) { Text("查看入库专辑") }
            } else Detail("${lib.text("server_type")} · 媒体库 ${lib.text("library_id")} · 条目 $native")
        }
    }
}

@Composable
private fun ResourceOption(row: JSONObject, selectable: Boolean, selected: Boolean, select: () -> Unit) {
    val badge = when (row.text("outcome")) {
        "selected" -> "已选用"
        "excluded" -> "已排除"
        "review" -> "待核对"
        "duplicate" -> "重复资源"
        "rejected" -> "已拒绝"
        "skipped" -> "已跳过"
        "blocked" -> "暂时受阻"
        "eligible" -> "可用"
        else -> "已检查"
    }
    Panel {
        val quality = when (row.text("quality")) { "lossless" -> "无损"; "hires" -> "Hi-Res"; else -> "" }
        Section(row.text("title"), description(row.text("site"), badge, quality,
            bytes(row.optLong("size")), "${row.optInt("seeders")} 人做种"))
        Detail(row.text("reason"))
        val packageScope = row.packageScopeLabel()
        if (packageScope.isNotBlank()) Detail(packageScope)
        val files = row.rows("files")
        var expanded by rememberSaveable { mutableStateOf(false) }
        if (files.isNotEmpty()) {
            TextButton({ expanded = !expanded }) {
                Text(if (expanded) "收起文件清单" else "文件清单 · ${files.size}")
            }
            if (expanded) {
                for (file in files) {
                    Detail(description(file.text("name"), bytes(file.optLong("size")), file.fileScopeLabel()))
                }
                if (row.optInt("file_count") > files.size) {
                    Detail("共 ${row.optInt("file_count")} 个文件，仅显示前 ${files.size} 个")
                }
            }
        }
        if (selectable) OutlinedButton(select) { Text(if (selected) "已选此版本" else "选择此版本") }
    }
}

internal fun decisionBody(run: JSONObject, action: String, selected: JSONObject? = null): JSONObject {
    require(run.hasAction(action))
    val body = json("expected_revision" to run.getLong("revision"))
    if (action != "retry") body.put("action", action)
    if (action == "choose") {
        requireNotNull(selected)
        val digest = selected.text("fingerprint")
        require(digest.matches(Regex("[a-f0-9]{64}")) && run.rows("candidates").any {
            it.getLong("id") == selected.getLong("id") && it.text("fingerprint") == digest && it.text("outcome") == "review"
        })
        body.put("candidate_id", selected.getLong("id")).put("fingerprint", digest)
    }
    return body
}

@Composable
private fun RunDecisions(st: Studio, run: JSONObject, selected: JSONObject?) {
    val options = mapOf(
        "choose" to ("确认选择" to ("选择 ${selected?.text("title")}。下载 ${selected?.optInt("audio_count")} 首共 " +
            "${bytes(selected?.optLong("size") ?: 0L)}，只整理匹配的 ${selected?.optInt("import_count")} 首。提交前服务器会再次核验。")),
        "reject" to ("全部拒绝" to "记住本轮候选，后续检索跳过相同版本。"),
        "same" to ("本地是同一录音" to "将现有文件标记为同一录音，仍需媒体库读回核验。"),
        "different" to ("保留本地并另收版本" to "保留本地文件，继续查找另一个版本。"),
        "recheck" to ("重新核对文件" to "仅核对已经下载的文件，已有文件会保留。"),
        "retry" to ((if (run.text("stage") == "waiting") "立即重搜" else "重新处理") to "从当前阶段继续，已提交的下载只核对状态。"),
    )
    for ((action, labels) in options) {
        if (run.hasAction(action)) {
            val id = run.getLong("id")
            val path = if (action == "retry") "music/runs/$id/retry" else "music/reviews/$id/resolve"
            Button({
                val body = decisionBody(run, action, selected)
                st.ask(labels.first, labels.second) { st.musicCommand(id, path, body) }
            }, enabled = !st.busy && (action != "choose" || selected != null)) { Text(labels.first) }
        }
    }
}
