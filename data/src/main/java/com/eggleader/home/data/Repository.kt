package com.eggleader.home.data

import com.eggleader.home.domain.Family
import com.eggleader.home.model.*
import com.eggleader.home.network.HomeApi
import com.eggleader.home.network.downloadApk
import com.eggleader.home.network.fetchLatestRelease
import java.security.MessageDigest
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** The offline list is informational. Never persist candidates, actions or nested library references. */
internal fun musicSummary(page: JSONObject): String {
    val fields = arrayOf("id", "title", "artist", "entity_kind", "stage", "state", "message",
        "next_retry_at", "progress", "confirmed", "track_count")
    val rows = page.getJSONArray("items")
    val items = JSONArray()
    for (index in 0 until minOf(30, rows.length())) items.put(JSONObject(rows.getJSONObject(index), fields))
    return JSONObject(page, arrayOf("total", "total_pages", "page")).put("items", items).toString()
}

data class StreamState(
    val items: List<Metric>? = null,
    val live: Boolean = false,
    val note: String = "正在连接",
)

data class Phase(val id: String = "", val state: String = "")

class Repository
internal constructor(
    account: Account,
    internal val api: HomeApi,
    val sid: String,
    val installation: String,
    val push: Boolean,
    val generation: String,
    private val db: Cache,
    private val layers: Layers,
) : Family {
    @Volatile
    override var account = account
        internal set

    val mobile
        get() = sid.isNotEmpty()

    override val origin
        get() = api.transport.origin

    val instance
        get() = api.transport.instance

    val signingKey
        get() = api.transport.routeKey

    override val audio
        get() = api.transport.audio

    internal val verifying = Mutex()
    val offline = MutableStateFlow(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun checkSession() = scope.ensureActive()

    private val operations = Operations(generation, db, ::checkSession)
    private val reads = SharedReads(scope)
    override val partition = digest("${api.transport.instance}/${account.id}/$generation")
    val cards = CardStore(layers, partition, api, ::checkSession)
    val paths = api.paths

    override val video
        get() = api.features.video

    /** 判断是否为媒体库极简接口路由，交由 HomeApi 专用方法访问。 */
    private fun simpleMediaRoute(route: String): Boolean =
        route == "media-library/sync" ||
            route.startsWith("media-library/simple?") ||
            route == "media-library/simple" ||
            route.startsWith("media-library/simple/")

    @Volatile private var scopedListener = false
    val musicPlaybackAllowed: Boolean
        get() = can("SERVER_READ") || supports(MusicLibraryRoutes.capabilities) && scopedListener

    private suspend fun lastMusicSummary(error: Exception): JSONObject {
        checkSession()
        val cached = layers.get(partition, "music_subscriptions", "summary") ?: throw error
        if (System.currentTimeMillis() - cached.fetched !in 0 until 604800000L) {
            layers.delete(partition, "music_subscriptions", listOf("summary"))
            throw error
        }
        checkSession()
        return JSONObject(cached.json).put("offline", true).put("fetched", cached.fetched)
    }

    override suspend fun read(route: String): JSONObject {
        checkSession()
        if (simpleMediaRoute(route) || route == "media-library/sync/status") {
            return api.mediaLibraryRead(route).also { checkSession() }
        }
        // Keep only the last list summary, scoped by server, member and login generation.
        val snapshot = route == "music/subscriptions?page=1&limit=30"
        val raw = try {
            reads.run("read/$route") { api.features.read(route).toString() }
        } catch (e: java.io.IOException) {
            checkSession()
            if (!snapshot) throw e
            return lastMusicSummary(e)
        } catch (e: Fault) {
            if (snapshot && e.status == 0) return lastMusicSummary(e)
            if (route == "music/access" && e.status in setOf(401, 403, 404)) scopedListener = false
            if ((snapshot || route == "music/access") && e.status in setOf(401, 403, 404))
                layers.delete(partition, "music_subscriptions", listOf("summary"))
            throw e
        }
        checkSession()
        val result = JSONObject(raw)
        if (snapshot) {
            layers.save(listOf(CachedValue(partition, "music_subscriptions", "summary", musicSummary(result), System.currentTimeMillis())))
            checkSession()
        }
        if (route == "music/access") {
            scopedListener = result.optBoolean("listen")
            if (!result.optBoolean("enabled") || !result.optBoolean("discover"))
                layers.delete(partition, "music_subscriptions", listOf("summary"))
        }
        return result
    }

    override suspend fun write(route: String, body: JSONObject, verb: String): JSONObject {
        checkSession()
        if (simpleMediaRoute(route)) {
            return api.mediaLibraryWrite(route, body, verb).also { checkSession() }
        }
        return api.features.write(route, body, verb).also { checkSession() }
    }

    override suspend fun command(
        type: String,
        id: Long,
        route: String,
        body: JSONObject,
        verb: String,
    ): Change<JSONObject> {
        if (type in MusicLibraryRoutes.actions) {
            require(supports(MusicLibraryRoutes.capabilities) && type == MusicLibraryRoutes.action(route, verb))
            require(id > 0 && id == when (type) {
                "music_subscribe" -> {
                    val target = body.getJSONObject("identity")
                    MusicIdentity(target.getString("entity_kind"), target.getString("external_id"))
                    body.getLong("profile_id")
                }
                "music_scan" -> body.getLong("directory_id")
                "music_change" -> route.substringAfterLast('/').toLong()
                else -> route.substringBeforeLast('/').substringAfterLast('/').toLong()
            })
        } else {
            require(type in setOf("subscription", "candidate", "download", "owned_download") && route.startsWith("mobile/"))
        }
        // Only non-replayable identity/state hints are retained for expired receipts.
        val hint = when {
            type == "music_subscribe" -> digest(body.getJSONObject("identity").toString() + "/" + body.optString("release_id"))
            type == "subscription" && verb == "POST" ->
                body.optString("media_type") + "/" + body.optLong("tmdb_id")
            type == "candidate" && route.endsWith("/scan") -> "scan"
            type == "owned_download" -> body.optString("action")
            type in setOf("candidate", "download") -> "resource"
            else -> ""
        }
        val p = Pending(type, id, hash = hint, goal = true)
        return operations.perform(p) { api.features.command(p.requestKey, route, body, verb) }
    }

    override fun supports(feature: String) = api.transport.has(feature)

    private val dashboard = Mutex()
    private val phases = RefreshPhases(scope)
    val currentPhase = phases.current

    fun maySee(page: Page) =
        (account.maySee(page) || (page == Page.Music && supports(MusicLibraryRoutes.capabilities) &&
            listOf("MEDIA_LIBRARY_READ", "MEDIA_DISCOVERY_READ", "MEDIA_ORGANIZER_READ").any(account::can))) &&
            when (page) {
                Page.Inbox -> mobile
                Page.Members -> mobile && account.can("USER_READ")
                else -> true
            }

    val sections =
        listOfNotNull(
            "ai-hub".takeIf { account.can("HOME_HUB_READ") },
            "sites-ops".takeIf { account.can("SITE_READ") || account.can("MEDIA_DISCOVERY_READ") },
            "downloads".takeIf { account.can("DOWNLOAD_READ") },
            "media".takeIf { account.can("MEDIA_LIBRARY_READ") },
            "docker".takeIf { account.can("DOCKER_READ") },
            "tasks".takeIf { account.can("JOB_READ") },
        )

    /** 在线检查更新改为直接访问 GitHub Releases 独立客户端，不携带后端凭据。 */
    suspend fun latestRelease() = fetchLatestRelease().also { checkSession() }

    suspend fun downloadRelease(
        info: com.eggleader.home.network.AndroidRelease,
        file: java.io.File,
        progress: (Int) -> Unit,
    ) {
        checkSession()
        downloadApk(info = info, target = file, progress = progress).also { checkSession() }
    }

    suspend fun summary() =
        db.summary(generation)
            ?.takeIf { System.currentTimeMillis() - it.fetched in 0..86400000L }
            ?.restore()

    suspend fun attention(): Snapshot<Attention> =
        reads.run("attention") {
            dashboard.withLock {
                checkSession()
                val data = api.attention()
                checkSession()
                val fetched = System.currentTimeMillis()
                db.save(summary(generation, data, fetched))
                Snapshot(data, fetched)
            }
        }

    suspend fun metrics(section: String) = reads.run("metrics/$section") { api.metrics(section) }

    suspend fun runs(offset: Int, onlyPending: Boolean) = api.runs(offset, onlyPending)

    suspend fun run(id: Long) = api.run(id)

    suspend fun subscriptions(offset: Int, query: String) = api.subscriptions(offset, query)

    suspend fun tracking(id: Long) = api.tracking(id)

    suspend fun downloads(offset: Int) = api.downloads(offset)

    suspend fun sites(offset: Int) = api.sites(offset)

    suspend fun members(offset: Int) = api.members(offset)

    suspend fun sessions() = api.sessions()

    suspend fun servers() = api.servers()

    suspend fun libraries(server: Long) = api.libraries(server)

    suspend fun songs(server: Long, lib: Long, query: String, offset: Int) =
        api.songs(server, lib, query, offset)

    suspend fun openMusic() {
        if (!can("SERVER_READ")) {
            if (!supports(MusicLibraryRoutes.capabilities) || !read("music/access").optBoolean("listen"))
                throw Fault(403, "当前账号未授权播放此音乐库")
        }
        api.openMusic()
        checkSession()
    }

    suspend fun playback(song: Song) = api.playback(song)

    suspend fun install(endpoint: String?) = api.install(installation, endpoint)

    suspend fun inbox(after: Long) = api.inbox(after)

    suspend fun recent(before: Long?) = api.recent(before)

    suspend fun markRead(id: Long) = api.markRead(id)

    private val resume = MutableStateFlow(0L)

    fun reconnect() {
        resume.update { it + 1 }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun stream(kind: String) =
        resume
            .flatMapLatest { snapshots(kind) }
            .stateIn(scope, SharingStarted.WhileSubscribed(0, 0), StreamState())

    private fun snapshots(kind: String) = flow {
        emit(StreamState())
        var previous = StreamState()
        var backoff = 1L
        while (currentCoroutineContext().isActive) {
            var failure: Throwable? = null
            try {
                api.events(kind).collect { event ->
                    val rows =
                        when (event) {
                            is Live.Devices -> event.items
                            is Live.Usage -> event.items
                            is Live.Phase -> {
                                phases.receive(event)
                                return@collect
                            }
                        }
                    previous = StreamState(rows, true, "实时")
                    emit(previous)
                    backoff = 1L
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
            }
            if (failure is Fault && failure.status in setOf(401, 403, 429)) {
                emit(StreamState(note = failure.friendly()))
                break
            }
            emit(previous.copy(live = false, note = "连接中断，数据可能过期"))
            // Read only while disconnected. An earlier REST read can never overwrite a later event.
            try {
                val snapshot = if (kind == "usage") api.usage(phases::receive) else api.devices()
                previous = StreamState(snapshot, false, "快照 · 正在重连")
                emit(previous)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is Fault && e.status in setOf(401, 403, 429)) {
                    emit(StreamState(note = e.friendly()))
                    break
                }
            }
            delay(backoff * 1000 + Random.nextLong(750))
            backoff = (backoff * 2).coerceAtMost(45)
        }
    }

    val usage = stream("usage")
    val devices = stream("devices")

    suspend fun requestRefresh() {
        val id = api.refreshAi()
        phases.follow(id)
    }

    suspend fun pending() = operations.pending()

    suspend fun switch(item: Tracking): Change<Tracking> {
        if (
            !account.can("MEDIA_SUBSCRIPTION_CONTROL") ||
                item.archived ||
                !item.enabled && !account.can("SITE_READ")
        )
            return Change.Rejected("当前不能更改追踪")
        val action = Pending("tracking", item.id, goal = !item.enabled)
        return operations.perform(action) {
            api.updateTracking(item, !item.enabled, action.requestKey)
        }
    }

    suspend fun control(item: Torrent): Change<Unit> {
        val action = Pending("torrent", item.server, item.hash, !item.paused)
        return operations.perform(action) {
            val latest = api.torrent(item.server, item.hash)
            if (latest == null || latest.paused != item.paused || latest.protected)
                throw Fault(409, "下载状态已变化，请刷新")
            api.controlTorrent(latest, !item.paused, action.requestKey)
        }
    }

    suspend fun role(member: Link) =
        operations.perform(Pending("role", member.id, goal = member.role == "管理员")) {
            api.role(member.id, member.role == "管理员")
        }

    private fun digest(value: String) =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") {
            "%02x".format(it)
        }

    suspend fun revoke(device: DeviceSession) =
        operations.perform(Pending("device", 0, digest(device.id), true)) {
            api.revoke(device.id)
        }

    private suspend fun confirmedAfterExpiry(p: Pending): Boolean {
        if (System.currentTimeMillis() - p.since < 7 * 86400000L) return false
        val response =
            when {
                p.type == "subscription" && p.hash.matches(Regex("(movie|tv)/[1-9][0-9]*")) ->
                    read("mobile/media/subscriptions?media_type=${p.hash.substringBefore('/')}&tmdb_id=${p.hash.substringAfter('/')}")
                p.type == "owned_download" && p.hash in setOf("pause", "resume") ->
                    read("mobile/downloads/progress?ids=${p.id}")
                p.type in setOf("candidate", "download") && p.hash == "resource" ->
                    read("mobile/downloads/progress?resource_id=${p.id}")
                else -> return false
            }
        val items = response.optJSONArray("items") ?: return false
        return (0 until items.length()).any { index ->
            val item = items.optJSONObject(index) ?: return@any false
            when (p.type) {
                "subscription" ->
                    item.optLong("id") > 0 && item.optString("status").let { it.isNotBlank() && it != "archived" } &&
                        item.optString("media_type") + "/" + item.optLong("tmdb_id") == p.hash
                "owned_download" -> item.optLong("id") == p.id &&
                    item.optString("action") == if (p.hash == "pause") "resume" else "pause"
                else -> item.optLong("resource_id") == p.id &&
                    item.optLong("confirmed_at") >= p.since / 1000 && item.optLong("id") > 0
            }
        }
    }

    suspend fun reconcile() = operations.resolve { p ->
        if (
            p.type in setOf("tracking", "torrent") &&
                p.requestKey.isNotEmpty() &&
                supports("operations")
        ) {
            val state =
                try {
                    api.sync.receipt(p.requestKey)
                } catch (e: Fault) {
                    if (e.status == 404) null else throw e
                }
            if (state == "processing") throw Fault(0, "服务端仍在处理，请稍后核对")
            if (state == "failed") return@resolve "操作失败，已停止，请刷新核对"
        }
        if (p.type in MusicLibraryRoutes.actions) {
            return@resolve when (api.sync.musicReceipt(p)) {
                "applied" -> "音乐操作已核对，请刷新查看结果"
                "failed" -> "音乐操作未完成，未重新发送"
                else -> throw Fault(0, "原操作仍待核对，请查看本人订阅或目录进度")
            }
        }
        if (p.type in setOf("subscription", "candidate", "download", "owned_download")) {
            val result =
                try {
                    api.sync.receipt(p.requestKey)
                } catch (e: Fault) {
                    if (e.status != 404) throw e
                    if (confirmedAfterExpiry(p)) return@resolve "已从本人记录核实当前状态，未重发操作"
                    "check"
                }
            return@resolve when (result) {
                "applied" -> "服务端已完成操作，请查看原记录"
                "failed" -> "操作未完成，请刷新核实"
                "processing" -> throw Fault(0, "操作正在处理")
                else -> throw Fault(0, "未取得确定回执，请核对本人订阅和下载记录")
            }
        }
        when (p.type) {
            "tracking" ->
                api.tracking(p.id).let {
                    "${it.title} · 当前" + (if (it.enabled) "追踪中" else "已暂停") + it.scopeText()
                }
            "torrent" ->
                api.torrent(p.id, p.hash)
                    ?.let {
                        "${it.name} · 当前${friendlyState(it.status)}"
                    } ?: "此下载任务已不在列表"
            "device" ->
                if (api.sessions().any { digest(it.id) == p.hash }) "该设备仍在线" else "该设备已不在会话列表"
            "role" -> api.member(p.id).let { "${it.label} · 当前身份为${it.role}" }
            else -> throw Fault(0, "无法核对，请重新登录")
        }
    }

    internal suspend fun close() {
        scope.cancel()
        api.transport.clear()
        dashboard.withLock { db.discard(generation) }
        paths.clear()
        cards.clear()
        phases.clear()
    }
}

fun Tracking.scopeText() =
    if (episodes.isNotEmpty()) " · " + episodes.joinToString("、")
    else if (seasons.isEmpty()) " · 全部范围" else " · 第 ${seasons.joinToString("、")} 季"
