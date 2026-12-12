package com.eggleader.home.music

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@Composable
internal fun Playlists(st: Studio, compact: Boolean = false, adding: List<Song>? = null) {
    var page by remember { mutableIntStateOf(0) }
    val count = if (compact) 3 else 30
    Group {
        Headline(
            if (adding == null) "我的歌单" else "选择歌单",
            extra = {
                if (compact) TextButton({ st.tab = "歌单" }) { Text("全部") }
                TextButton({ st.naming = json() }) { Text("新建歌单") }
            },
        )
        Remote(st.api, "mobile/music/playlists?offset=${page*count}&limit=$count", st.refresh) {
            result ->
            if (result.rows().isEmpty()) Detail("建一个歌单，收藏想一起听的曲目")
            for (m in result.rows()) {
                ActionLine(
                    m.text("name"),
                    "${m.optInt("count")} 首",
                    if (adding == null) "打开" else "加入",
                ) {
                    if (adding == null)
                        st.open(Shelf("歌单详情", id = m.getString("id"), title = m.text("name")))
                    else {
                        st.addTo = null
                        st.update(
                            m,
                            json("append" to adding.map { it.ref() }),
                            "加入 ${adding.size} 首",
                        ) {
                            st.notice("已加入歌单")
                        }
                    }
                }
            }
            if (!compact) Step(page, result.optBoolean("more")) { page = it }
        }
    }
}

@Composable
internal fun MixDetail(st: Studio, p: Shelf) {
    Remote(st.api, "mobile/music/playlists/" + p.id, st.refresh) { list ->
        val rows = list.rows()
        val name = list.text("name")
        val songs = rows.map { it.song() }
        val order = rows.map { it.getString("entry") }
        Group {
            Section(name, "${rows.size} 首 · 版本 ${list.optLong("revision")} · 长按手柄排序")
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Button({ st.audio.play(songs, 0) }, enabled = rows.isNotEmpty()) { Text("播放全部") }
                if (st.api.supports("offline_music"))
                    TextButton(
                        { st.offline(songs, "歌单 · $name #" + p.id) },
                        enabled = rows.isNotEmpty(),
                    ) {
                        Text("离线此版本")
                    }
                TextButton({ st.naming = list }) { Text("改名") }
                TextButton({
                    st.ask("删除歌单", "删除「$name」和歌单内的条目，保留源文件。") {
                        st.update(list, null, "删除歌单") { st.back() }
                    }
                }) {
                    Text("删除")
                }
            }
            rows.forEachIndexed { i, row ->
                key(row.getString("entry")) {
                    TrackRow(
                        st,
                        songs[i],
                        { st.audio.play(songs, i) },
                        extra = {
                            Reorder(i, rows.size) { from, to ->
                                val next = order.toMutableList().apply { add(to, removeAt(from)) }
                                st.update(list, json("order" to next), "调整顺序")
                            }
                            IconButton({
                                st.ask("移出歌单", songs[i].title) {
                                    st.update(
                                        list,
                                        json("order" to order.filterIndexed { j, _ -> j != i }),
                                        "移除第 ${i+1} 首",
                                    )
                                }
                            }) {
                                Icon(Icons.Rounded.RemoveCircleOutline, "移出歌单")
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun MusicDialogs(st: Studio) {
    st.menu?.let { s ->
        AlertDialog(
            onDismissRequest = { st.menu = null },
            title = { Text(s.title) },
            text = {
                Group {
                    Detail(s.subtitle())
                    if (!s.offline)
                        Remote(st.api, "mobile/music/tracks/${s.key()}", st.refresh) { r ->
                            val favorite = r.optBoolean("favorite")
                            if (s.version.isNotEmpty() && r.text("version") != s.version)
                                Detail("原版本已下架或变更，请从曲库重新选择", true)
                            else
                                TextButton({
                                    st.menu = null
                                    st.run {
                                        st.api.write(
                                            "mobile/music/favorites/${s.key()}",
                                            json(),
                                            if (favorite) "DELETE" else "PUT",
                                        )
                                        st.reload()
                                    }
                                }) {
                                    Text(if (favorite) "取消收藏" else "收藏歌曲")
                                }
                        }
                    TextButton({
                        st.menu = null
                        st.audio.add(s, true)
                    }) {
                        Text("下一首播放")
                    }
                    TextButton({
                        st.menu = null
                        st.audio.add(s, false)
                    }) {
                        Text("追加到队列")
                    }
                    if (!s.offline) {
                        TextButton({
                            st.menu = null
                            st.addTo = listOf(s)
                        }) {
                            Text("加入歌单")
                        }
                        if (st.api.supports("offline_music"))
                            TextButton({
                                st.menu = null
                                st.offline(listOf(s), "单曲")
                            }) {
                                Text("保存到本机")
                            }
                    }
                }
            },
            confirmButton = {
                Button({
                    st.menu = null
                    st.audio.play(listOf(s), 0)
                }) {
                    Text("播放")
                }
            },
            dismissButton = { TextButton({ st.menu = null }) { Text("关闭") } },
        )
    }
    st.addTo?.let { songs ->
        AlertDialog(
            onDismissRequest = { st.addTo = null },
            title = { Text("加入 ${songs.size} 首") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (songs.size > 50) Detail("一次最多加入 50 首，请分批选择", true)
                    else Playlists(st, adding = songs)
                }
            },
            confirmButton = { TextButton({ st.addTo = null }) { Text("取消") } },
        )
    }
    st.naming?.let { target ->
        val has = target.has("id")
        var name by remember(target) { mutableStateOf(target.text("name")) }
        val request = remember(target) { ident() }
        AlertDialog(
            onDismissRequest = { st.naming = null },
            title = { Text(if (has) "修改名称" else "新建歌单") },
            text = {
                OutlinedTextField(
                    name,
                    { name = it.take(100) },
                    label = { Text("歌单名称") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    {
                        st.naming = null
                        if (has) st.update(target, json("name" to name.trim()), "修改名称")
                        else
                            st.run {
                                val item =
                                    st.api.write(
                                        "mobile/music/playlists",
                                        json("name" to name.trim(), "request_id" to request),
                                    )
                                st.reload()
                                if (st.addTo == null)
                                    st.open(
                                        Shelf(
                                            "歌单详情",
                                            id = item.getString("id"),
                                            title = item.text("name"),
                                        )
                                    )
                            }
                    },
                    enabled = name.isNotBlank() && !st.busy,
                ) {
                    Text("保存")
                }
            },
            dismissButton = { TextButton({ st.naming = null }) { Text("取消") } },
        )
    }
    st.question?.let { (title, description, action) ->
        Confirm(
            title,
            description,
            "确认",
            { st.question = null },
            {
                st.question = null
                action()
            },
        )
    }
    st.conflict?.let { (description, m) ->
        Confirm(
            "歌单已被其他设备修改",
            description,
            "查看线上歌单",
            {
                st.conflict = null
                st.reload()
            },
            {
                st.conflict = null
                if (st.top?.id != m.text("id")) st.open(Shelf("歌单详情", id = m.getString("id")))
                st.reload()
            },
        )
    }
    st.preview?.let { p ->
        val local by st.audio.cache.collectAsStateWithLifecycle()
        val wifi = local.wifi
        val detail =
            "共 ${p.songs.size} 首 · 已有 ${p.existing} 首\n预计新增 ${bytes(p.total)} · 可用 ${bytes(p.available)}\n" +
                (if (wifi) "只在 Wi-Fi 下下载" else "允许使用移动数据") +
                "。仅保存本次选定的版本。授权最多 72 小时，断网后撤权可能延迟至到期。"
        if (p.fits)
            Confirm(
                "确认保存到本机",
                detail,
                "开始下载",
                { st.preview = null },
                {
                    st.preview = null
                    st.audio.save(p)
                    st.home()
                    st.tab = "离线"
                },
            )
        else
            Confirm(
                "空间不足",
                detail,
                "管理离线音乐",
                { st.preview = null },
                {
                    st.preview = null
                    st.home()
                    st.tab = "离线"
                },
            )
    }
}

@Composable
internal fun OfflineContent(st: Studio) {
    val state by st.audio.cache.collectAsStateWithLifecycle()
    Group {
        Section("本机音乐", "已用 ${bytes(state.used)} / 2 GB · 离线收听仅在本机保存位置")
        if (!state.secure) Detail("请为设备设置锁屏凭据，再重新进入应用。未设锁屏时无法使用离线音乐。", true)
        Toggle("仅 Wi-Fi 下载", state.wifi, !state.busy) { value ->
            if (value) st.audio.wifi(true)
            else st.ask("允许移动数据", "下载音乐文件可能产生较多流量。") { st.audio.wifi(false) }
        }
        Detail(state.message)
        if (state.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(st.audio::cancel) { Text("取消本次下载") }
        }
        if (state.songs.isNotEmpty()) {
            Row {
                TextButton(st.audio::verify) { Text("联网核验") }
                TextButton({
                    st.ask("清空离线音乐", "仅清理本机的文件和未完成片段，服务器歌单会保留。") {
                        st.audio.cancel()
                        st.audio.clear(null, null)
                    }
                }) {
                    Text("全部移除")
                }
            }
            val groups = state.songs.flatMap { it.groups }.distinct()
            var selected by remember { mutableStateOf("") }
            if (selected !in groups && selected.isNotEmpty())
                LaunchedEffect(groups) { selected = "" }
            Chips(listOf("" to "全部离线") + groups.map { it to it.substringBefore(" #") }, selected) {
                selected = it
            }
            if (selected.isNotEmpty())
                TextButton({
                    st.ask("移除此组离线文件", "仍被其他歌单使用的曲目会保留。") { st.audio.clear(selected, null) }
                }) {
                    Text("移除此组")
                }
            val rows = state.songs.filter { selected.isEmpty() || selected in it.groups }
            val tracks = rows.filter { it.ready }.map { it.song }
            for (t in rows) {
                val until =
                    DateTimeFormatter.ofPattern("MM-dd HH:mm")
                        .withZone(ZoneId.systemDefault())
                        .format(Instant.ofEpochSecond(t.expiry))
                ActionLine(
                    t.song.title,
                    (if (t.ready) "授权至 $until" else "已锁定，请联网核验") + " · " + bytes(t.size),
                    if (t.ready) "播放" else "锁定",
                ) {
                    if (t.ready) st.audio.play(tracks, tracks.indexOf(t.song))
                    else st.audio.verify()
                }
                TextButton({
                    st.ask("移除本机副本", t.song.title + "\n从所有离线列表移除，源文件会保留。") {
                        st.audio.clear(null, t.song.version)
                    }
                }) {
                    Text("移除此曲")
                }
            }
        } else if (!state.busy) Detail("还没有离线音乐。在单曲、专辑或歌单中主动选择保存。")
    }
}
