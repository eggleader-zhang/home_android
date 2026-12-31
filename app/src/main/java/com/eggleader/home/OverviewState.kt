package com.eggleader.home

import android.content.pm.PackageManager
import android.net.*
import android.os.Build
import com.eggleader.home.data.*
import com.eggleader.home.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*

data class Dashboard(
    val snapshot: Snapshot<Attention>? = null,
    val loading: Boolean = true,
    val error: String = "",
    val cards: Map<String, List<Metric>> = emptyMap(),
    val downloads: List<Row> = emptyList(),
)

/** 首页核心指标卡：value 为大号等宽数字，note 给出单位与未配置/加载说明。 */
data class KpiSummary(val value: String = "--", val note: String = "尚未配置")

/** 首页顶部 4 项核心 KPI 的聚合结果。 */
data class OverviewKpis(
    val media: KpiSummary = KpiSummary(note = "未配置媒体库或正在读取"),
    val download: KpiSummary = KpiSummary(note = "未配置下载器或正在读取"),
    val devices: KpiSummary = KpiSummary(note = "未配置 AI 中枢或正在读取"),
    val dockerTasks: KpiSummary = KpiSummary(note = "未配置容器与定时任务或正在读取"),
)

private val NUMBER = Regex("[0-9]+")

/** 从各分区摘要中提取 4 项核心 KPI；缺失或暂不可用时统一回退为 `--` 与说明。 */
internal fun Map<String, List<Metric>>.toOverviewKpis(): OverviewKpis {
    val mediaMetric = this["media"]?.firstOrNull()
    val downloadMetric = this["downloads"]?.firstOrNull()
    val hubMetric = this["ai-hub"]?.firstOrNull()
    val dockerMetric = this["docker"]?.firstOrNull()
    val tasksMetric = this["tasks"]?.firstOrNull()

    val media =
        if (mediaMetric == null) KpiSummary(note = "未配置媒体库或正在读取")
        else {
            val movies = Regex("([0-9]+)\\s*部电影").find(mediaMetric.value)?.groupValues?.get(1)
            val series = Regex("([0-9]+)\\s*部剧集").find(mediaMetric.note)?.groupValues?.get(1)
            when {
                movies != null && series != null ->
                    KpiSummary(
                        value = (movies.toInt() + series.toInt()).toString(),
                        note = "部资源 · $movies 部电影 / $series 部剧集",
                    )
                movies != null -> KpiSummary(value = movies, note = "部电影 · " + mediaMetric.note)
                else -> KpiSummary(note = mediaMetric.value.ifBlank { "媒体库暂不可用" })
            }
        }

    val download =
        if (downloadMetric == null) KpiSummary(note = "未配置下载器或正在读取")
        else if (
            downloadMetric.value == "暂不可用" ||
                downloadMetric.value == "未连接" ||
                downloadMetric.value == "—" ||
                downloadMetric.value.isBlank()
        )
            KpiSummary(note = downloadMetric.note.ifBlank { downloadMetric.value.ifBlank { "下载器暂不可用" } })
        else KpiSummary(value = downloadMetric.value, note = downloadMetric.note.ifBlank { "当前下载速率" })

    val devices =
        if (hubMetric == null) KpiSummary(note = "未配置 AI 中枢或正在读取")
        else {
            val online = Regex("([0-9]+)\\s*台在线").find(hubMetric.value)?.groupValues?.get(1)
            val waiting = Regex("([0-9]+)\\s*台等待输入").find(hubMetric.note)?.groupValues?.get(1)
            if (online != null)
                KpiSummary(
                    value = online,
                    note =
                        "台开发机在线" +
                            if (waiting != null) " · $waiting 台等待输入" else "",
                )
            else KpiSummary(note = hubMetric.value.ifBlank { "开发机状态暂不可用" })
        }

    val dockerTasks =
        if (dockerMetric == null && tasksMetric == null)
            KpiSummary(note = "未配置容器与定时任务或正在读取")
        else {
            val running =
                dockerMetric?.let {
                    Regex("([0-9]+)\\s*运行中").find(it.value)?.groupValues?.get(1)
                }
            val tasks =
                tasksMetric?.let {
                    NUMBER.find(it.value)?.value
                }
            val parts = buildList {
                if (dockerMetric == null) add("容器未配置")
                else if (running == null) add(dockerMetric.value.ifBlank { "容器暂不可用" })
                else add("容器运行中")
                add(if (tasks != null) "今日任务 $tasks" else "今日任务暂不可用")
            }
            KpiSummary(value = running ?: "--", note = parts.joinToString(" · "))
        }

    return OverviewKpis(
        media = media,
        download = download,
        devices = devices,
        dockerTasks = dockerTasks,
    )
}

private fun changes(app: HomeApp) = callbackFlow {
    val manager = app.getSystemService(ConnectivityManager::class.java)
    val listener =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(network)
            }

            override fun onLost(network: Network) {
                trySend(null)
            }
        }
    manager.registerDefaultNetworkCallback(listener)
    trySend(manager.activeNetwork)
    awaitClose { manager.unregisterNetworkCallback(listener) }
}
    .distinctUntilChanged()

fun HomeApp.canUseLan() =
    Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED

class OverviewState(private val ws: Workspace, private val scope: CoroutineScope) {
    private val repo = ws.repo
    private val app = ws.app
    val editing = MutableStateFlow(false)
    val saving = MutableStateFlow(false)
    val state = MutableStateFlow(Dashboard())
    val names
        get() = buildMap {
            put("attention", "待办摘要")
            if (listOf(Page.Runs, Page.Downloads, Page.Torrents, Page.Sites).any(repo::maySee))
                put("shortcuts", "快捷操作")
            repo.sections.forEach { put(it, sectionName(it)) }
            if (repo.supports("media") && repo.maySee(Page.Films)) {
                if (repo.can("MEDIA_LIBRARY_READ")) put("recent", "最近入库")
                if (repo.can("SERVER_READ") && repo.supports("video")) put("continue", "继续观看")
            }
            if (repo.maySee(Page.Music)) put("music", "正在播放")
        }

    private val active
        get() = app.sessions.current === repo

    init {
        scope.launch {
            combine(changes(app), app.sessions.preferences.routes.distinctUntilChanged()) {
                    n,
                    enabled ->
                    n to enabled
                }
                .collectLatest { (network, enabled) ->
                    delay(2000)
                    if (!active) return@collectLatest
                    val before = repo.paths.connection.value.active
                    repo.paths.check(enabled && network != null && repo.mobile && app.canUseLan())
                    if (active && before != repo.paths.connection.value.active) {
                        repo.reconnect()
                        if (ws.screen.value.page == Page.Home) ws.load()
                    }
                    if (enabled && network != null)
                        while (isActive) {
                            delay(240_000)
                            val old = repo.paths.connection.value.active
                            repo.paths.check(repo.mobile && app.canUseLan())
                            if (
                                old != repo.paths.connection.value.active &&
                                    active &&
                                    ws.screen.value.page == Page.Home
                            )
                                ws.load()
                        }
                }
        }
    }

    fun save(layout: CardLayout, deviceOnly: Boolean = false, adopt: Boolean = false) {
        if (!saving.compareAndSet(false, true)) return
        scope.launch {
            try {
                ws.feedback.value =
                    if (adopt) {
                        repo.cards.adopt()
                        "已使用云端布局"
                    } else repo.cards.save(layout, deviceOnly)
                editing.value = false
                ws.load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ws.feedback.value = e.friendly()
                editing.value = false
            } finally {
                saving.value = false
            }
        }
    }

    suspend fun refresh(current: () -> Boolean) = supervisorScope {
        state.update {
            it.copy(loading = true, error = "", snapshot = it.snapshot?.copy(stale = true))
        }
        if (state.value.snapshot == null) state.update { it.copy(snapshot = repo.summary()) }
        val layout = launch {
            try {
                repo.cards.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (current()) ws.feedback.value = "暂时无法同步布局，使用本机排列"
            }
        }
        launch {
            // 各分区摘要同时服务卡片与顶部核心 KPI，因此不受布局隐藏影响。
            repo.sections
                .forEach { section ->
                    launch {
                        val values =
                            try {
                                repo.metrics(section)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                listOf(Metric(sectionName(section), "暂不可用", e.friendly()))
                            }
                        if (current())
                            state.update { it.copy(cards = it.cards + (section to values)) }
                    }
                }
            // Only the optional downloads preview depends on the resolved layout.
            layout.join()
            if (
                repo.supports("changes") &&
                    repo.maySee(Page.Downloads) &&
                    repo.cards.layout.value.cards.any { it.id == "downloads" && !it.hidden }
            ) {
                try {
                    repo.cards.sync("downloads")
                    val rows = repo.cards.rows("downloads").take(2)
                    if (current()) state.update { it.copy(downloads = rows) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (current()) state.update { it.copy(downloads = emptyList()) }
                }
            }
        }
        try {
            val snap = repo.attention()
            if (current()) {
                state.update { it.copy(snapshot = snap, loading = false) }
                HomeWidget.draw(app, snap)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (current()) {
                if (e is Fault && e.status in setOf(401, 403)) {
                    state.value = Dashboard(null, false, e.friendly())
                    HomeWidget.draw(app, null)
                } else
                    state.update {
                        it.copy(
                            snapshot = it.snapshot?.copy(stale = true),
                            loading = false,
                            error = e.friendly(),
                        )
                    }
            }
        }
    }
}
