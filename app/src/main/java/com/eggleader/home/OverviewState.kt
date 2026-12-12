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
            layout.join()
            repo.sections
                .filter { key -> repo.cards.layout.value.cards.any { it.id == key && !it.hidden } }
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
