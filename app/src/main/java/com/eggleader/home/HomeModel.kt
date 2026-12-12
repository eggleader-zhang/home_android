package com.eggleader.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.eggleader.home.data.*
import com.eggleader.home.model.*
import com.eggleader.home.model.Link
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class HomeModel(application: Application) : AndroidViewModel(application) {
    val app = application as HomeApp
    val auth = app.sessions
    val work = MutableStateFlow<Workspace?>(null)
    val signingIn = MutableStateFlow(false)
    val formError = MutableStateFlow("")
    val second = MutableStateFlow(false)
    private var openInbox = false

    init {
        viewModelScope.launch {
            auth.gate.collect { gate ->
                work.value?.close()
                work.value = null
                if (gate is Gate.Open) {
                    val ws = Workspace(app, gate.repository, viewModelScope)
                    work.value = ws
                    app.schedule(gate.repository)
                    if (openInbox) ws.go(Page.Inbox)
                    openInbox = false
                } else if (gate is Gate.SignedOut) {
                    formError.value = gate.reason
                    second.value = false
                }
            }
        }
        retry()
    }

    fun retry() {
        viewModelScope.launch { auth.restore() }
    }

    fun login(origin: String, user: String, password: String, factor: String) {
        if (signingIn.value) return
        signingIn.value = true
        formError.value = ""
        viewModelScope.launch {
            try {
                second.value = !auth.login(origin, user, password, factor)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                formError.value = e.friendly()
            } finally {
                signingIn.value = false
            }
        }
    }

    fun logout() {
        viewModelScope.launch { auth.logout() }
    }

    fun openNotification() {
        val ws = work.value
        if (ws == null) openInbox = true else ws.go(Page.Inbox)
    }

    fun foreground() {
        val ws = work.value ?: return
        viewModelScope.launch {
            auth.verify(ws.repo)
            if (work.value === ws) {
                if (app.optedIn.value) app.wake()
                ws.load()
            }
        }
    }
}

data class Screen(
    val page: Page = Page.Home,
    val id: Long? = null,
    val library: Long? = null,
    val query: String = "",
    val attention: Boolean = true,
)

data class Feed(
    val busy: Boolean = true,
    val error: String = "",
    val more: Boolean = false,
    val rows: List<Row> = emptyList(),
    val entries: List<Entry> = emptyList(),
    val tracking: Tracking? = null,
    val devices: List<DeviceSession> = emptyList(),
    val people: List<Link> = emptyList(),
    val messages: List<Notice> = emptyList(),
    val songs: List<Song> = emptyList(),
    val torrents: List<Torrent> = emptyList(),
)

data class Dashboard(
    val snapshot: Snapshot<Attention>? = null,
    val loading: Boolean = true,
    val error: String = "",
    val cards: Map<String, List<Metric>> = emptyMap(),
)

data class Prompt(
    val title: String,
    val description: String,
    val confirm: String,
    val execute: () -> Unit,
)

class Workspace(val app: HomeApp, val repo: Repository, parent: CoroutineScope) {
    private val scope =
        CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext.job))
    val updater = Updates(app, repo, scope)
    private val stack = mutableListOf<Screen>()
    val screen = MutableStateFlow(Screen())
    val feed = MutableStateFlow(Feed())
    val home = MutableStateFlow(Dashboard())
    val dialog = MutableStateFlow<Prompt?>(null)
    val writing = MutableStateFlow(false)
    val pending = MutableStateFlow<Pending?>(null)
    val feedback = MutableStateFlow("")
    private var job: Job? = null
    private var revision = 0L
    private val current
        get() = app.sessions.current === repo

    init {
        load()
        updater.check(manual = false)
        scope.launch {
            pending.value = repo.pending()
            if (pending.value != null) reconcile()
        }
    }

    fun close() {
        scope.cancel()
    }

    fun setting(key: String, value: String) {
        scope.launch { app.sessions.preferences.set(key, value) }
    }

    fun go(page: Page) {
        navigate(Screen(page), root = true)
    }

    fun navigate(to: Screen, root: Boolean = false) {
        if (!repo.maySee(to.page) || !current) return
        if (root) {
            stack.clear()
            if (to.page != Page.Home) stack.add(Screen())
        } else if (screen.value != to) stack.add(screen.value)
        screen.value = to
        feed.value = Feed()
        dialog.value = null
        load()
    }

    fun back() {
        screen.value = stack.removeLastOrNull() ?: Screen()
        feed.value = Feed()
        dialog.value = null
        load()
    }

    fun load(more: Boolean = false) {
        val target = screen.value
        if (more && (!feed.value.more || feed.value.busy)) return
        val ticket = ++revision
        job?.cancel()
        if (!repo.maySee(target.page) || !current) return
        if (target.page == Page.Home) {
            job = scope.launch { dashboard(ticket) }
            return
        }
        val old = if (more) feed.value else Feed()
        feed.value = old.copy(busy = true, error = "")
        job = scope.launch {
            try {
                val results =
                    when (target.page) {
                        Page.Library ->
                            if (target.id != null) Feed(tracking = repo.tracking(target.id))
                            else old.append(repo.subscriptions(old.rows.size, target.query))
                        Page.Runs ->
                            if (target.id != null) Feed(rows = listOf(repo.run(target.id)))
                            else old.append(repo.runs(old.rows.size, target.attention))
                        Page.Sites -> old.append(repo.sites(old.rows.size))
                        Page.Downloads -> old.append(repo.downloads(old.rows.size))
                        Page.Torrents ->
                            if (target.id == null) Feed(entries = repo.downloaders())
                            else Feed(torrents = repo.torrents(target.id))
                        Page.Settings ->
                            if (repo.mobile) Feed(devices = repo.sessions()) else Feed()
                        Page.Members -> Feed(people = repo.members())
                        Page.Inbox -> {
                            val batch = repo.recent(old.messages.lastOrNull()?.id)
                            app.clearAlert()
                            Feed(
                                messages = (old.messages + batch.items).distinctBy { it.id },
                                more = batch.more,
                            )
                        }
                        Page.Music ->
                            when {
                                target.id == null -> Feed(entries = repo.servers())
                                target.library == null -> Feed(entries = repo.libraries(target.id))
                                else ->
                                    repo
                                        .songs(
                                            target.id,
                                            target.library,
                                            target.query,
                                            old.songs.size,
                                        )
                                        .let {
                                            Feed(songs = old.songs + it.items, more = it.more)
                                        }
                            }
                        else -> Feed()
                    }
                if (ticket == revision && current) feed.value = results.copy(busy = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val previous = if (e is Fault && e.status in setOf(401, 403)) Feed() else old
                if (ticket == revision && current)
                    feed.value = previous.copy(busy = false, error = e.friendly())
            }
        }
    }

    private fun Feed.append(batch: Batch<Row>) = copy(rows = rows + batch.items, more = batch.more)

    private suspend fun dashboard(ticket: Long) = supervisorScope {
        home.value = Dashboard(home.value.snapshot?.copy(stale = true))
        if (home.value.snapshot == null) home.value = Dashboard(repo.summary())
        try {
            val snap = repo.attention()
            if (ticket != revision || !current) return@supervisorScope
            home.value = Dashboard(snap, false)
            HomeWidget.draw(app, snap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (ticket != revision || !current) return@supervisorScope
            if (e is Fault && e.status in setOf(401, 403)) {
                home.value = Dashboard(null, false, e.friendly())
                HomeWidget.draw(app, null)
                return@supervisorScope
            }
            home.value = Dashboard(home.value.snapshot?.copy(stale = true), false, e.friendly())
        }
        repo.sections.forEach { section ->
            launch {
                val values =
                    try {
                        repo.metrics(section)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        listOf(Metric(sectionName(section), "暂不可用", e.friendly()))
                    }
                if (ticket == revision && current)
                    home.update { it.copy(cards = it.cards + (section to values)) }
            }
        }
    }

    fun open(message: Notice) {
        if (!message.read)
            scope.launch {
                try {
                    repo.markRead(message.id)
                    feed.update { f ->
                        f.copy(
                            messages =
                                f.messages.map {
                                    if (it.id == message.id) it.copy(read = true) else it
                                }
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    feedback.value = "已读状态未确认，请刷新核对"
                }
            }
        val page = message.target ?: return
        if (repo.maySee(page))
            navigate(
                Screen(page, message.targetId.takeIf { page in setOf(Page.Runs, Page.Library) })
            )
    }

    fun refreshHub() {
        if (writing.value || !repo.account.can("HOME_HUB_CONTROL")) return
        writing.value = true
        scope.launch {
            try {
                repo.requestRefresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                feedback.value = e.friendly() + "，请查看最新额度"
            } finally {
                writing.value = false
            }
        }
    }

    fun reconcile() {
        if (writing.value) return
        writing.value = true
        scope.launch {
            try {
                feedback.value = repo.reconcile()
                pending.value = repo.pending()
                load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                feedback.value = e.friendly() + "，结果仍待核对"
            } finally {
                writing.value = false
            }
        }
    }

    fun ask(title: String, why: String, action: String, write: suspend () -> Change<*>) {
        if (writing.value) return
        dialog.value =
            Prompt(title, why, action) {
                if (current && !writing.value) {
                    writing.value = true
                    scope.launch {
                        try {
                            when (val result = write()) {
                                is Change.Applied -> {
                                    val item = result.value as? Tracking
                                    feedback.value =
                                        if (item == null) "请求已提交，正在核对最新状态"
                                        else if (item.enabled) "已恢复追踪" else "已暂停追踪"
                                }
                                is Change.Rejected -> feedback.value = result.reason
                                is Change.Uncertain -> feedback.value = "操作结果未确认，请核对服务器现状"
                            }
                            pending.value = repo.pending()
                            load()
                            if (
                                pending.value == null &&
                                    screen.value.page != Page.Home &&
                                    HomeWidget.exists(app)
                            ) {
                                runCatching { repo.attention() }
                                    .onSuccess { if (current) HomeWidget.draw(app, it) }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            feedback.value = e.friendly()
                            pending.value = repo.pending()
                        } finally {
                            writing.value = false
                        }
                    }
                }
            }
    }
}

fun sectionName(section: String) =
    when (section) {
        "ai-hub" -> "AI 中枢"
        "sites-ops" -> "站点与入库"
        "downloads" -> "下载器"
        "docker" -> "容器"
        "media" -> "影视库"
        else -> "定时任务"
    }
