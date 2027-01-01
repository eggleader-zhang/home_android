package com.eggleader.home.music

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import org.json.JSONObject
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

internal val librarySections = listOf("我的音乐", "发现音乐", "我的订阅", "Apple Music", "目录与整理")
internal val libraryScreens = librarySections.drop(1) + listOf(
    "未授权音乐库", "作品详情", "订阅范围", "订阅详情", "处理详情", "音乐文件", "整理预演",
)
internal val musicKinds = linkedMapOf(
    "artist" to "音乐人", "release_group" to "专辑作品", "release" to "发行版", "recording" to "单曲",
)
internal val musicStages = mapOf(
    "watching" to "追新中", "queued" to "排队中", "searching" to "站点检索", "matching" to "资源匹配",
    "needs_review" to "待我确认", "deferred" to "等待额度", "waiting" to "等待资源", "blocked" to "需要处理",
    "failed" to "操作失败", "paused" to "已暂停", "preview" to "仅预演", "reconciling" to "核对回执",
    "downloading" to "下载中", "organizing" to "整理入库", "verifying" to "待核验", "confirmed" to "已入库",
)
internal fun JSONObject.stageTitle() = musicStages[text("stage")] ?: "待更新"
internal fun JSONObject.hasAction(key: String) = key in strings("allowed_actions")
internal fun JSONObject.hasMusicActivity(): Boolean =
    text("stage") in setOf("queued", "searching", "matching", "reconciling", "downloading", "organizing", "verifying", "needs_review") ||
        text("status") in setOf("queued", "applying", "running") ||
        (optJSONObject("reviews")?.optInt("total") ?: 0) > 0 || rows("runs").any { it.hasMusicActivity() } || rows().any { it.hasMusicActivity() }
internal fun description(vararg labels: String) = labels.filter { it.isNotBlank() }.joinToString(" · ")

@Composable
internal fun RefreshLibraryAccess(st: Studio) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(st, owner, st.refresh, st.section) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                val info = st.api.read("music/access")
                ensureActive()
                st.libraryAccess = info
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                st.libraryAccess = json("unavailable" to true)
            }
        }
    }
}

@Composable
internal fun MusicLibraryPage(st: Studio, p: Shelf) {
    val discovery = st.api.can("MEDIA_DISCOVERY_READ")
    val organize = st.api.can("MEDIA_ORGANIZER_READ")
    Group {
        if (p.name !in librarySections) Headline(p.title.ifEmpty { p.name }, back = st::back, refresh = st::reload)
        when {
            p.name == "未授权音乐库" -> {
                if (st.libraryAccess == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (st.libraryAccess?.optBoolean("unavailable") == true)
                    FailureLine("无法获取当前音乐库授权", st::reload)
                else Panel { Detail("尚未授权播放，请管理员为你开放指定 Plex 音乐库。发现和订阅使用独立授权。") }
            }
            p.name == "Apple Music" && st.api.supports(MusicLibraryRoutes.appleFeature) &&
                st.libraryAccess?.optBoolean("apple") == true -> AppleMusicPage(st)
            p.name == "Apple Music" -> Panel {
                Section("Apple Music 尚未接入", "当前站点未启用 Apple Music 或你尚未获得曲库权限。本地音乐仍可独立使用。")
            }
            p.name in setOf("目录与整理", "音乐文件", "整理预演") -> when {
                !organize -> Panel { Detail("没有目录管理权限") }
                p.name == "目录与整理" -> MusicDirectories(st)
                p.name == "音乐文件" -> DirectoryFiles(st, p)
                else -> MusicWritePlan(st, p)
            }
            !discovery -> Panel { Detail("当前账号没有音乐发现与订阅读取权限") }
            p.name == "发现音乐" -> MusicDiscovery(st)
            p.name == "作品详情" -> MusicWork(st, p)
            p.name == "订阅范围" -> SubscribeMusic(st, p)
            p.name == "我的订阅" -> SubscriptionList(st)
            p.name == "订阅详情" -> SubscriptionDetail(st, p)
            p.name == "处理详情" -> ProcessingDetail(st, p)
        }
    }
}

/** Only a visible activity with unfinished work polls. Stale candidates are cleared on errors. */
@Composable
internal fun LibraryResult(
    st: Studio,
    path: String,
    read: (suspend () -> JSONObject)? = null,
    content: @Composable (JSONObject) -> Unit,
) {
    val owner = LocalLifecycleOwner.current
    var result by remember(st, path) { mutableStateOf<JSONObject?>(null) }
    var error by remember(st, path) { mutableStateOf("") }
    val fetch by rememberUpdatedState(read)
    LaunchedEffect(st, path, owner, st.refresh) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            do {
                try {
                    val updated = fetch?.invoke() ?: st.api.read(path)
                    ensureActive()
                    result = updated
                    error = ""
                    if (updated.optBoolean("offline") || !updated.hasMusicActivity()) break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    result = null
                    error = e.friendly()
                    break
                }
                delay(7000)
            } while (isActive)
        }
    }
    when {
        error.isNotEmpty() -> FailureLine(error, st::reload)
        result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> content(requireNotNull(result))
    }
}

internal fun Studio.musicCommand(
    id: Long,
    path: String,
    body: JSONObject,
    method: String = "POST",
    complete: (JSONObject) -> Unit = {},
) {
    val action = requireNotNull(MusicLibraryRoutes.action(path, method))
    run {
        try {
            when (val result = api.command(action, id, path, body, method)) {
                is Change.Applied -> {
                    notice("服务器已接收，请查看最新进度")
                    complete(result.value)
                }
                is Change.Rejected -> notice(result.reason)
                is Change.Uncertain -> notice("操作结果待核对，请勿重复提交")
            }
        } finally {
            reload()
            syncPending()
        }
    }
}

@Composable
internal fun MusicPager(page: Int, data: JSONObject, select: (Int) -> Unit) {
    val pages = data.optInt("total_pages")
    LaunchedEffect(page, pages) { if (page > 0 && page >= pages) select(0) }
    Step(page, page + 1 < pages, select)
}

@Composable
internal fun ToggleField(label: String, state: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = LocalHomeTokens.current.textPrimary)
        Switch(state, onCheckedChange = change)
    }
}
