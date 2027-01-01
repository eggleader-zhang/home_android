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

private const val manage = MusicLibraryRoutes.management
private const val plans = "$manage/write-previews"

private fun JSONObject.operationName() = when (text("operation")) {
    "scan" -> "扫描"
    "identify" -> "识别"
    "metadata" -> "补充资料"
    "organize" -> "整理入库"
    else -> "处理"
}

private fun JSONObject.operationState() = when (text("status")) {
    "completed" -> "已完成"
    "preview" -> "待确认"
    "queued" -> "已排队"
    "applying" -> "整理中"
    "running" -> "进行中"
    "recovery_required" -> "待恢复"
    "failed" -> "失败"
    "cancelled" -> "已取消"
    else -> "等待更新"
}

@Composable
internal fun MusicDirectories(st: Studio) {
    val writable = st.api.can("MEDIA_ORGANIZER_CONTROL")
    Headline("目录与整理", refresh = st::reload)
    LibraryResult(st, "$manage/directories") { folders ->
        if (folders.rows().isEmpty()) Detail("暂无音乐目录。请在 Web 端设置目录及其读写范围。")
        for (folder in folders.rows()) {
            val id = folder.getLong("id")
            val library = folder.text("purpose") == "library"
            Panel {
                Section(folder.text("name"), description(
                    if (library) "曲库" else "下载目录",
                    if (folder.text("management_mode") == "writable") "允许整理" else "只读观察",
                ))
                Row {
                    TextButton({ st.open(Shelf("音乐文件", id = id.toString(), title = folder.text("name"))) }) { Text("浏览文件") }
                    if (writable && library) OutlinedButton({
                        st.musicCommand(id, "$manage/scan", json("directory_id" to id))
                    }, enabled = !st.busy) { Text("扫描目录") }
                }
            }
        }
    }
    LibraryResult(st, plans) { data ->
        if (data.rows().isNotEmpty()) Section("整理预演", "最近 ${data.rows().size} 项")
        for (plan in data.rows()) {
            Line(
                title = "${plan.operationName()} #${plan.optLong("id")}",
                note = "${plan.optInt("file_count")} 个文件", status = plan.operationState(),
                tap = { st.open(Shelf("整理预演", id = plan.getLong("id").toString())) },
            )
        }
    }
    LibraryResult(st, "$manage/runs") { data ->
        if (data.rows().isNotEmpty()) Section("扫描与识别", "最近 ${data.rows().size} 项")
        for (run in data.rows()) {
            val counts = run.optJSONObject("counts") ?: json()
            Panel {
                Section("${run.operationName()} #${run.optLong("id")} · ${run.operationState()}",
                    "扫描 ${counts.optInt("scanned")} · 匹配 ${counts.optInt("matched")} · 异常 ${counts.optInt("errors")}")
                if (run.text("error").isNotBlank()) Detail(run.text("error"), true)
            }
        }
    }
}

@Composable
internal fun DirectoryFiles(st: Studio, p: Shelf) {
    val writable = st.api.can("MEDIA_ORGANIZER_CONTROL")
    var page by rememberSaveable(p.id) { mutableIntStateOf(0) }
    val route = "$manage/files?directory_id=${p.id}&skip=${page * 30}&limit=30"
    LibraryResult(st, route) { data ->
        val files = data.rows()
        var localTags by rememberSaveable { mutableStateOf(false) }
        val selected = remember(data, localTags) { mutableStateListOf<Long>() }
        if (files.isEmpty()) Detail("暂无扫描到的文件")
        if (writable && files.isNotEmpty()) Panel {
            Detail("只可勾选已纳管文件。切换页码会清空选择。")
            ToggleField("允许使用已有本地标签", localTags) { localTags = it }
            Button({
                val targets = files.filter { it.getLong("id") in selected }.map {
                    json("binding_id" to it.getLong("id"), "expected_revision" to it.getLong("revision"))
                }
                val body = json("directory_id" to p.id.toLong(), "files" to targets,
                    "use_local_tags" to localTags, "fetch_cover" to false, "fetch_lyrics" to false)
                st.run {
                    val preview = st.api.write(plans, body)
                    if (st.top == p && preview.optLong("id") > 0)
                        st.open(Shelf("整理预演", id = preview.getLong("id").toString()))
                    else if (preview.optLong("id") <= 0) st.notice("预演记录不完整，请刷新核对")
                }
            }, enabled = !st.busy && selected.isNotEmpty()) { Text("预演补资料 · ${selected.size} 首") }
        }
        for (file in files) {
            val adopted = file.text("management_status") == "adopted"
            val confirmed = file.text("identity_status") == "confirmed"
            val id = file.getLong("id")
            Panel {
                val title = file.optJSONObject("entity")?.text("title").orEmpty().ifBlank {
                    file.optJSONObject("tags")?.strings("title")?.firstOrNull() ?: "未命名曲目"
                }
                Section(title, description(if (adopted) "已纳管" else "未纳管", if (confirmed) "身份已确认" else "待识别"))
                Detail(file.text("path"))
                if (writable && adopted && (confirmed || localTags)) TextButton({
                    if (!selected.remove(id)) selected.add(id)
                }, enabled = !st.busy) { Text(if (id in selected) "已选择" else "选择") }
            }
        }
        Step(page, data.optInt("total") > (page + 1) * 30) { page = it }
    }
}

private fun JSONObject.tagValue(key: String) =
    if (optJSONArray(key) == null) text(key).ifEmpty { "空" } else strings(key).joinToString("、")

@Composable
internal fun MusicWritePlan(st: Studio, p: Shelf) {
    LibraryResult(st, "$plans/${p.id}") { plan ->
        if (plan.optLong("id") != p.id.toLong()) {
            FailureLine("预演记录发生变化，请重新加载", st::reload)
            return@LibraryResult
        }
        Panel {
            Section(plan.operationName(), plan.operationState())
            if (plan.text("message").isNotEmpty()) Detail(plan.text("message"))
            if (plan.text("expires_at").isNotBlank() && plan.text("status") == "preview")
                Detail("有效期至 " + plan.text("expires_at").replace('T', ' ').take(16))
            if (plan.text("status") == "recovery_required")
                Detail("请到 Web 端的目录与整理核对文件回执和恢复选项。", true)
        }
        val files = plan.rows("files")
        for (file in files) Panel {
            Section(file.text("source"))
            if (file.text("target") != file.text("source")) Detail("→ " + file.text("target"))
            val tags = file.optJSONObject("write_tags") ?: json()
            val old = file.optJSONObject("current_tags") ?: json()
            for (key in tags.keys().asSequence().sorted()) Detail("$key · ${old.tagValue(key)} → ${tags.tagValue(key)}")
            for (protected in file.rows("protected"))
                Detail("${protected.text("field")} · 保留 ${protected.tagValue("current")}")
            for (field in listOf("cover", "lyrics")) {
                val action = file.optJSONObject(field)?.text("action").orEmpty()
                if (action.isNotBlank()) Detail((if (field == "cover") "封面" else "歌词") + " · " + action)
            }
        }
        if (plan.text("status") == "preview" && st.api.can("MEDIA_ORGANIZER_CONTROL")) {
            val digest = plan.text("preview_digest")
            Button({
                st.ask("确认写入", "服务器将按预演写入文件，并保留受保护的标签。") {
                    st.musicCommand(p.id.toLong(), "$plans/${p.id}/confirm", json("preview_digest" to digest))
                }
            }, enabled = !st.busy && files.isNotEmpty() && digest.matches(Regex("[a-f0-9]{64}"))) {
                Text("确认写入 ${files.size} 个文件")
            }
        }
    }
}
