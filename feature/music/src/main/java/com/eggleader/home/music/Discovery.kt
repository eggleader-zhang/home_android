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

private const val catalog = MusicLibraryRoutes.catalog

internal fun JSONObject.identity(): MusicIdentity? = runCatching {
    require(text("provider", "musicbrainz") == "musicbrainz")
    MusicIdentity(getString("entity_kind"), getString("external_id"))
}.getOrNull()

internal fun MusicIdentity.payload() =
    json("provider" to "musicbrainz", "entity_kind" to kind, "external_id" to mbid)

private fun JSONObject.openWork(st: Studio) {
    val target = identity() ?: return st.notice("目录身份无效，请刷新后重新选择")
    st.open(Shelf("作品详情", id = target.mbid, title = text("title"), kind = target.kind))
}

private fun JSONObject.workInfo() = description(
    text("artist"), text("date"), text("country"), text("disambiguation"),
    text("release_type"), strings("secondary_types").joinToString("、")
)

@Composable
internal fun MusicDiscovery(st: Studio) {
    Panel {
        Section("MusicBrainz", "在公开目录中查找音乐，再核对家庭曲库缺口。")
        HomeSectionTabs(
            items = musicKinds.keys.toList(),
            selected = st.searchMode,
            label = { musicKinds.getValue(it) },
            onSelect = { st.searchMode = it; st.searchPage = 0 },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            st.searchText,
            { st.searchText = it.take(200) },
            Modifier.fillMaxWidth(),
            label = { Text("搜索音乐人、专辑或单曲") },
            singleLine = true,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button({
                st.searchPage = 0
                st.lastSearch = st.searchText.trim()
                st.reload()
            }, enabled = st.searchText.isNotBlank()) { Text("搜索") }
            if (st.lastSearch.isNotEmpty()) TextButton({
                st.lastSearch = ""
                st.searchText = ""
                st.searchPage = 0
            }) { Text("清除") }
        }
    }
    if (st.lastSearch.isBlank()) {
        Detail("订阅音乐人默认只追新作。可指定一张发行版或一首单曲。")
        return
    }
    val route = "$catalog/search?entity_kind=${st.searchMode}&query=${query(st.lastSearch)}&page=${st.searchPage + 1}"
    LibraryResult(st, route) { data ->
        if (data.rows().isEmpty()) Detail("没有匹配的作品，试试其他名字或分类。")
        for (row in data.rows()) {
            Line(
                title = row.text("display_title").ifEmpty { row.text("title") },
                note = row.workInfo(),
                status = musicKinds[row.text("entity_kind")].orEmpty(),
                tap = { row.openWork(st) },
            )
        }
        MusicPager(st.searchPage, data) { st.searchPage = it }
    }
}

@Composable
internal fun MusicWork(st: Studio, p: Shelf) {
    val identity = remember(p) { MusicIdentity(p.kind, p.id) }
    val path = "$catalog/entities/${p.kind}/${p.id}"
    val permitted = !st.libraryAccess?.rows("profiles").isNullOrEmpty()
    var page by rememberSaveable(p.id) { mutableIntStateOf(0) }
    LibraryResult(st, path) { info ->
        if (info.identity() != identity) {
            FailureLine("作品身份与请求不符", st::reload)
            return@LibraryResult
        }
        Panel {
            Section(info.text("display_title", info.text("title")), info.workInfo())
            if (permitted) {
                Button({ st.open(p.copy(name = "订阅范围")) }) {
                    Text(if (p.kind == "artist") "订阅音乐人" else "订阅并补入家庭曲库")
                }
            } else if (st.libraryAccess == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (st.libraryAccess?.optBoolean("unavailable") == true)
                FailureLine("执行方案读取失败", st::reload)
            else Detail("现在可以浏览。请管理员在 Web 的「目录与整理」配置并授权执行方案。")
        }
        if (p.kind == "release") {
            Section("发行曲目", "共 ${info.rows("tracks").size} 首")
            for (track in info.rows("tracks")) {
                val recording = json(
                    "entity_kind" to "recording", "external_id" to track.text("recording_mbid"),
                    "title" to track.text("title"),
                )
                Line(
                    "${track.optInt("disc_number")}.${track.optInt("position")}  ${track.text("title")}",
                    description(track.text("artist"), stampTime(track.optLong("duration_ms"))),
                    status = if (recording.identity() == null) "" else "单曲",
                    tap = if (recording.identity() == null) null else ({ recording.openWork(st) }),
                )
            }
        } else {
            val relation = if (p.kind == "artist") "release_group" else "release"
            Section(if (relation == "release_group") "相关作品" else "可选发行")
            LibraryResult(st, "$path/related?relation=$relation&page=${page + 1}") { editions ->
                if (editions.rows().isEmpty()) Detail("暂无关联记录")
                for (row in editions.rows()) {
                    Panel(onTap = { row.openWork(st) }) {
                        Section(row.text("title"), row.workInfo())
                        if (permitted && relation == "release" && row.identity()?.kind == "release") {
                            TextButton({
                                st.open(p.copy(name = "订阅范围", editionId = row.text("external_id"),
                                    editionName = description(row.text("title"), row.text("date"), row.text("country"))))
                            }) { Text("限定此发行订阅") }
                        }
                    }
                }
                MusicPager(page, editions) { page = it }
            }
        }
    }
}

internal fun subscriptionRequest(
    p: Shelf,
    profile: JSONObject,
    history: Boolean,
    singles: Boolean,
    extras: Boolean,
): JSONObject {
    val identity = MusicIdentity(p.kind, p.id)
    val edition = p.editionId.takeIf(String::isNotBlank)?.let {
        require(p.kind in setOf("release_group", "recording"))
        MusicIdentity("release", it).mbid
    }
    return json(
        "identity" to identity.payload(), "profile_id" to profile.getLong("id"),
        "profile_revision" to profile.getLong("revision"), "release_id" to edition,
        "history" to (p.kind == "artist" && history), "singles" to (p.kind != "artist" || singles),
        "extras" to (p.kind == "artist" && extras),
    )
}

@Composable
internal fun SubscribeMusic(st: Studio, p: Shelf) {
    val profiles = st.libraryAccess?.rows("profiles").orEmpty()
    if (profiles.isEmpty()) {
        FailureLine("暂无可用执行方案，请先检查授权", st::reload)
        return
    }
    var selection by rememberSaveable(p.id) { mutableLongStateOf(profiles.first().getLong("id")) }
    val profile = profiles.firstOrNull { it.optLong("id") == selection } ?: profiles.first()
    val policy = profile.optJSONObject("policy") ?: json()
    var history by rememberSaveable(p.id) { mutableStateOf(false) }
    var singles by rememberSaveable(p.id) { mutableStateOf(true) }
    var extras by rememberSaveable(p.id) { mutableStateOf(false) }
    val body = subscriptionRequest(p, profile, history, singles, extras)
    var preview by remember(body.toString(), st.refresh) { mutableStateOf<JSONObject?>(null) }
    Panel {
        Section(p.title, if (p.editionId.isEmpty()) musicKinds[p.kind].orEmpty() else "限定发行 · ${p.editionName}")
        if (p.kind == "artist") {
            ToggleField("同时补齐历史作品", history) { history = it }
            ToggleField("包含独立单曲", singles) { singles = it }
            ToggleField("包含现场、混音和精选", extras) { extras = it }
        }
        Detail("执行方案")
        HomeSectionTabs(
            items = profiles, selected = profile, label = { it.text("name") },
            onSelect = { selection = it.getLong("id") }, modifier = Modifier.fillMaxWidth(),
        )
        Detail(if (profile.optBoolean("automatic") && profile.optBoolean("dispatch"))
            "服务器自动检索，匹配确定后下载并整理。存疑分轨单独等待确认。"
        else "仅预演匹配，不提交下载。")
        Detail(description(if (policy.optBoolean("allow_album")) "允许整包" else "仅单曲资源",
            "上限 ${policy.optInt("max_mb")} MB", "每日 ${policy.optInt("daily_limit")} 包",
            if (policy.text("quality") == "hires") "Hi-Res 优先" else "标准无损优先"))
    }
    val result = preview
    if (result == null) {
        Button({
            st.run {
                preview = st.api.write("music/subscriptions/preview", body)
            }
        }, enabled = !st.busy) { Text("预览缺口") }
    } else {
        Panel {
            Section("家庭曲库缺口", "已有 ${result.optInt("existing")} · 在途 ${result.optInt("in_progress")} · 新缺 ${result.optInt("missing")} · 待核对 ${result.optInt("blocked")}")
            if (result.text("message").isNotBlank()) Detail(result.text("message"))
            for (track in result.rows()) {
                val status = when (track.text("state")) {
                    "confirmed" -> "已有"
                    "missing" -> "新缺"
                    "in_progress" -> "在途"
                    "verifying" -> "待核验"
                    else -> "待核对"
                }
                Detail("${track.text("title")} · $status")
            }
            Button({
                st.musicCommand(profile.getLong("id"), MusicLibraryRoutes.subscriptions, body) {
                    st.home()
                    st.section = "我的订阅"
                    st.subscriptionsPage = 0
                    st.reviewsPage = 0
                }
            }, enabled = !st.busy) { Text("确认订阅") }
        }
    }
}
