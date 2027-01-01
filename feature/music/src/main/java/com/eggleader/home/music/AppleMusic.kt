package com.eggleader.home.music

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

private const val root = MusicLibraryRoutes.apple
private const val pageSize = 12
private val opaque = Regex("[a-f0-9]{32}")
private val buckets = linkedMapOf("local" to "仅本地", "apple" to "仅云端", "review" to "待核对", "both" to "都有", "ignored" to "已忽略")

/** Browser gets only a one-use correlation code. A separate web login is always required. */
internal fun appleHandoffUrl(origin: String, reply: JSONObject): String? {
    val uri = runCatching { URI(origin) }.getOrNull() ?: return null
    val ticket = reply.text("ticket")
    if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
        !uri.rawPath.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null ||
        uri.port !in -1..65535 || uri.port == 0 || reply.text("origin") != origin ||
        !ticket.matches(Regex("[A-Za-z0-9_-]{43}")) || reply.optInt("expires_in") !in 1..300
    ) return null
    return "$origin/music/apple#am=$ticket"
}

internal class AppleFilters {
    var bucket by mutableStateOf("local")
    var album by mutableStateOf(false)
    var page by mutableIntStateOf(0)
    var snapshot by mutableStateOf("")
        private set
    var selected by mutableStateOf<Set<String>>(emptySet())
        private set

    fun refresh(id: String) {
        if (id != snapshot) {
            snapshot = id
            choose(bucket)
        }
    }
    fun choose(next: String) {
        require(next in buckets)
        bucket = next
        page = 0
        selected = emptySet()
    }
    fun toggle(id: String) {
        if (!opaque.matches(id)) return
        selected = when {
            id in selected -> selected - id
            selected.size < 20 -> selected + id
            else -> selected
        }
    }
    fun query(): String {
        require(opaque.matches(snapshot) && bucket in buckets)
        return "$root/differences?snapshot=$snapshot&bucket=$bucket&group=${if (album) "album" else "song"}&offset=${page * pageSize}&limit=$pageSize"
    }
    fun selection(): JSONObject {
        require(bucket == "local" || bucket == "apple")
        require(opaque.matches(snapshot) && selected.isNotEmpty())
        return json(
            "snapshot" to snapshot, "direction" to if (bucket == "local") "apple" else "local",
            "rows" to selected.toList(),
        )
    }
}

@Composable
internal fun AppleMusicPage(st: Studio) {
    val filters = st.appleView
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var state by remember(st) { mutableStateOf<JSONObject?>(null) }
    var problem by remember(st) { mutableStateOf("") }
    var outgoing by remember(st) { mutableStateOf<String?>(null) }
    var pendingAtLaunch by remember(st) { mutableStateOf("") }
    LaunchedEffect(st, owner, st.refresh) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            state = null
            problem = ""
            try {
                val current = st.api.read("$root/state")
                ensureActive()
                val snapshot = current.optJSONObject("snapshot")?.takeIf {
                    current.text("status") == "linked" && it.optBoolean("complete")
                }
                val id = snapshot?.text("id").orEmpty()
                if (snapshot != null && !opaque.matches(id)) {
                    filters.refresh("")
                    problem = "对比结果无效，请刷新后重新对比。"
                    return@repeatOnLifecycle
                }
                filters.refresh(id)
                if (pendingAtLaunch != current.appleReceiptKey()) outgoing = null
                state = current
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                filters.refresh("")
                problem = e.friendly()
            }
        }
    }
    if (problem.isNotBlank()) {
        FailureLine(problem, st::reload)
        return
    }
    val current = state
    if (current == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    if (!current.optBoolean("enabled")) {
        Panel { Detail("Apple Music 尚未启用。") }
        return
    }
    val linked = current.text("status") == "linked"
    val revision = current.text("revision").ifEmpty { null }
    val snapshot = current.optJSONObject("snapshot")?.takeIf { linked && it.optBoolean("complete") }
    fun handoff(purpose: String, selection: JSONObject? = null, action: String? = null) {
        val request = json("revision" to revision, "purpose" to purpose, "selection" to selection, "action" to action)
        st.run {
            val result = st.api.write("$root/handoff", request)
            val url = appleHandoffUrl(st.api.origin, result)
            if (url == null) {
                st.notice("授权网址与当前站点不一致，未打开。请使用站点的 HTTPS 地址登录。")
                return@run
            }
            if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || st.section != "Apple Music" || st.top != null) return@run
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
                pendingAtLaunch = current.appleReceiptKey()
                outgoing = result.text("ticket")
            } catch (_: Exception) {
                st.notice("未能打开系统浏览器，请检查默认浏览器。")
            }
        }
    }
    Panel {
        Section(when (current.text("status")) {
            "linked" -> "已关联 Apple Music"
            "reauth" -> "需要重新授权"
            else -> "连接我的 Apple Music"
        }, if (linked) "地区 ${current.text("storefront").uppercase()} · 当前成员可见" else "仅通过本站授权页连接")
        Detail("在系统浏览器登录同一家庭成员，再授权 Apple Music。返回应用时自动刷新。")
        Button({ handoff(if (linked) "compare" else "connect") }, enabled = !st.busy) {
            Text(if (linked) "选择资料库或歌单对比" else "在浏览器中授权")
        }
        Row {
            TextButton(st::reload) { Text("刷新结果") }
            if (revision != null && current.text("status") != "unlinked") TextButton({
                st.ask("解除 Apple Music 关联？", "将清除站内对比和待核验记录。原歌单和本地订阅保留，浏览器内的 Apple 授权请另行管理。") {
                    st.run {
                        st.api.write("$root/disconnect", json("revision" to revision))
                        state = null
                        outgoing = null
                        filters.refresh("")
                        st.reload()
                    }
                }
            }, enabled = !st.busy) { Text("解除关联") }
        }
        outgoing?.let { ticket ->
            Detail("若未完成，请回到浏览器继续。交接链接 5 分钟内仅可使用一次。")
            TextButton({
                st.run {
                    try {
                        st.api.write("$root/cancel", json("ticket" to ticket))
                    } finally {
                        outgoing = null
                        st.reload()
                    }
                }
            }, enabled = !st.busy) { Text("取消未使用的交接") }
        }
    }
    if (!linked) return
    for (action in current.rows("actions").filter { it.text("state") == "pending" || it == current.rows("actions").firstOrNull() }) {
        AppleReceipt(st, action) { handoff("verify", action = action.text("id")) }
    }
    if (snapshot == null || snapshot.text("id") != filters.snapshot || !opaque.matches(filters.snapshot)) {
        Panel { Detail("尚无有效对比结果，请在授权页选择范围并读完清单。") }
        return
    }
    AppleDifferences(st, current, snapshot) { handoff("preview", filters.selection()) }
}

private fun JSONObject.appleReceiptKey() = listOf(text("revision"), optJSONObject("snapshot")?.text("id"),
    rows("actions").joinToString { it.text("id") + it.text("state") }).joinToString("|")

@Composable
private fun AppleReceipt(st: Studio, action: JSONObject, verify: () -> Unit) {
    val pending = action.text("state") == "pending"
    Panel {
        Section(if (action.text("direction") == "local") "补本地订阅" else "加入 Apple Music", action.optJSONObject("scope")?.text("name").orEmpty())
        for (row in action.rows()) {
            Detail(description(row.text("title"), row.text("message")))
            if (row.optLong("subscription_id") > 0 && st.api.can("MEDIA_DISCOVERY_READ")) {
                TextButton({ st.open(Shelf("订阅详情", id = row.getLong("subscription_id").toString(), title = row.text("title"))) }) {
                    Text("查看订阅进度")
                }
            }
        }
        if (pending) {
            Detail("结果未确定，只回原目标核对，不会再次追加。")
            OutlinedButton(verify, enabled = !st.busy) { Text("在浏览器中核对") }
        }
    }
}


@Composable
private fun AppleDifferences(st: Studio, current: JSONObject, snapshot: JSONObject, preview: () -> Unit) {
    val filters = st.appleView
    if (snapshot.text("id") != filters.snapshot || !opaque.matches(filters.snapshot)) return
    val scope = snapshot.optJSONObject("scope")
    val counts = snapshot.optJSONObject("counts")
    if (scope == null || counts == null) {
        FailureLine("对比结果无效，请刷新后重新对比。", st::reload)
        return
    }
    val playlist = scope.text("playlist_id").isNotEmpty()
    val bucket = filters.bucket
    val towardsApple = bucket == "local"
    val selectable = if (towardsApple) current.optBoolean("write") && scope.optBoolean("editable")
        else bucket == "apple" && current.optBoolean("local") && !st.libraryAccess?.rows("profiles").isNullOrEmpty()
    val query = filters.query()
    var result by remember(query, st.refresh) { mutableStateOf<JSONObject?>(null) }
    var error by remember(query, st.refresh) { mutableStateOf("") }
    LaunchedEffect(st, query, st.refresh) {
        try {
            val page = st.api.read(query)
            ensureActive()
            if (snapshot.text("id") != page.text("snapshot")) error = "对比已更新，请刷新。"
            else result = page
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.friendly()
        }
    }
    Panel {
        Section(scope.text("name"), "已读 ${snapshot.optInt("read")} 首 · ${snapshot.text("compared_at").take(16).replace('T',' ')}")
        if (!scope.optBoolean("editable")) Detail("歌单只读，仅可查看和对比。")
        if (snapshot.optInt("skipped") > 0) Detail("略过非歌曲 ${snapshot.optInt("skipped")} 项")
        HomeSectionTabs(
            items = buckets.keys.toList(), selected = bucket,
            label = { if (it == "apple") (if (playlist) "仅歌单" else "仅资料库") else buckets.getValue(it) },
            onSelect = { filters.choose(it) }, itemHorizontalPadding = 4.dp, modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Detail("共 ${counts.optInt(bucket)} 首")
            TextButton({ filters.album = !filters.album; filters.page = 0 }) { Text(if (filters.album) "按歌曲查看" else "按专辑分组") }
        }
        if (selectable) {
            Detail(if (towardsApple) "所选歌曲将在原目标核实地区和版本。" else "确认公开录音及方案后才会创建订阅。")
            Button(preview, enabled = filters.selected.isNotEmpty() && !st.busy && result != null) {
                Text((if (towardsApple) "预览加入 Apple Music" else "预览补本地订阅") + " · ${filters.selected.size}")
            }
        }
    }
    if (error.isNotEmpty()) {
        FailureLine(error, st::reload)
        return
    }
    val page = result
    if (page == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    fun decide(row: JSONObject, action: String, candidate: String? = null) {
        val body = json("snapshot" to snapshot.text("id"), "row" to row.text("id"), "action" to action, "candidate" to candidate)
        st.run {
            try { st.api.write("$root/decide", body) } finally { st.reload() }
        }
    }
    if (page.rows().isEmpty()) Panel { Detail("此分类没有曲目") }
    var previous: String? = null
    for (row in page.rows()) {
        val id = row.text("id")
        val album = row.text("album").ifEmpty { "未知专辑" }
        if (filters.album && album != previous) Section(album)
        previous = album
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectable) Checkbox(
                    checked = id in filters.selected, onCheckedChange = { filters.toggle(id) },
                    enabled = id in filters.selected || filters.selected.size < 20,
                )
                Column(Modifier.weight(1f)) {
                    Text(row.text("title"), style = MaterialTheme.typography.titleSmall)
                    Detail(row.songLine())
                }
            }
            Detail(row.text("reason"))
            if (bucket == "review") for (candidate in row.rows("matches")) {
                OutlinedButton({
                    st.ask("确认为同一版本？", candidate.songLine(withTitle = true) + "。仅影响本次对比。") {
                        decide(row, "same", candidate.text("id"))
                    }
                }, enabled = !st.busy) { Text("核对 · ${candidate.songLine(withTitle = true)}") }
            }
            TextButton({ decide(row, if (bucket == "ignored") "restore" else "ignore") }, enabled = !st.busy) {
                Text(if (bucket == "ignored") "恢复显示" else "在此范围忽略")
            }
        }
    }
    Step(filters.page, (filters.page+1)*pageSize < page.optInt("total")) { filters.page = it }
}

private fun JSONObject.songLine(withTitle: Boolean = false): String {
    val duration = optInt("duration_ms") / 1000
    val time = if (duration > 0) "${duration / 60}:${(duration % 60).toString().padStart(2, '0')}" else ""
    val title = if (withTitle) text("title") else ""
    val position = if (withTitle && optInt("track") > 0) "第 ${optInt("disc").coerceAtLeast(1)} 碟 · 第 ${optInt("track")} 首" else ""
    return description(title, text("artist"), text("album"), position, time)
}
