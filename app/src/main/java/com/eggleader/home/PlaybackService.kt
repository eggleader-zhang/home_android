@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.eggleader.home

import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import androidx.media3.common.*
import androidx.media3.datasource.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.*
import androidx.media3.session.MediaSession.ControllerInfo
import com.eggleader.home.data.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import com.eggleader.home.music.*
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal fun controllerRights(self: Boolean, platform: Boolean, carSignature: Boolean) =
    when {
        self -> 2
        carSignature -> 2
        platform -> 1
        else -> 0
    }

class PlaybackService : MediaLibraryService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app
        get() = application as HomeApp

    private val controls
        get() = app.player

    private var library: MediaLibrarySession? = null
    private var repo: Repository? = null
    private var cold: String? = null

    private fun active(): Boolean {
        val r = repo
        return if (r != null) app.sessions.current === r && r.musicPlaybackAllowed
        else
            cold != null &&
                app.localMusic.unlockedPartition() == cold &&
                app.sessions.gate.value is Gate.Locked
    }

    private fun rights(controller: ControllerInfo): Int {
        if (!active()) return 0
        val uid = controller.uid
        val name = controller.packageName
        val self = uid == Process.myUid() && packageName == name
        val auto =
            name == "com.google.android.projection.gearhead" &&
                runCatching {
                        packageManager.getPackagesForUid(uid)?.contains(name) == true &&
                            packageManager.checkSignatures(name, "com.google.android.gms") ==
                                PackageManager.SIGNATURE_MATCH
                    }
                    .getOrDefault(false)
        return controllerRights(self, controller.isTrusted, auto)
    }

    private fun canBrowse(controller: ControllerInfo) = rights(controller) == 2 && repo?.can("SERVER_READ") != false

    private var monitor: Job? = null

    private fun closePlayback() {
        monitor?.cancel()
        monitor = null
        val old = library ?: return
        library = null
        removeSession(old)
        old.release()
        old.player.release()
        controls.sessionPlayer(null)
        repo = null
        cold = null
    }

    override fun onGetSession(controllerInfo: ControllerInfo): MediaLibrarySession? {
        if (!active()) closePlayback()
        if (
            library == null &&
                (controllerInfo.uid == Process.myUid() ||
                    controllerInfo.isTrusted ||
                    controllerInfo.packageName == "com.google.android.projection.gearhead")
        )
            openPlayback()
        return library?.takeIf { rights(controllerInfo) > 0 }
    }

    private fun openPlayback() {
        repo = app.sessions.current
        cold = app.localMusic.unlockedPartition()
        if (!active()) {
            stopSelf()
            return
        }
        val data = DataSource.Factory {
            object : DataSource {
                private var delegate: DataSource? = null
                private val listeners = mutableListOf<TransferListener>()

                override fun addTransferListener(transferListener: TransferListener) {
                    listeners.add(transferListener)
                    delegate?.addTransferListener(transferListener)
                }

                override fun open(dataSpec: DataSpec): Long {
                    if (!active()) throw java.io.IOException("设备身份变化")
                    val source =
                        if (dataSpec.uri.scheme == "eggmusic") LocalAudio(app.localMusic)
                        else {
                            val r = repo ?: throw java.io.IOException("请先登录")
                            if (
                                !dataSpec.uri
                                    .toString()
                                    .startsWith(r.origin + "/api/v1/music/servers/")
                            )
                                throw java.io.IOException("无效的媒体地址")
                            OkHttpDataSource.Factory(r.audio).createDataSource()
                        }
                    delegate = source
                    listeners.forEach(source::addTransferListener)
                    return source.open(dataSpec)
                }

                override fun getUri() = delegate?.uri

                override fun getResponseHeaders() = delegate?.responseHeaders.orEmpty()

                override fun read(buffer: ByteArray, offset: Int, length: Int) =
                    requireNotNull(delegate).read(buffer, offset, length)

                override fun close() {
                    delegate?.close()
                    delegate = null
                }
            }
        }
        val player =
            ExoPlayer.Builder(this)
                .setMediaSourceFactory(DefaultMediaSourceFactory(data))
                .setAudioAttributes(AudioAttributes.DEFAULT, true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .build()
        controls.sessionPlayer(player)
        val observer = Monitor(player)
        player.addListener(observer)
        library = MediaLibrarySession.Builder(this, player, Browser()).build()
        monitor = scope.launch {
            while (isActive && active()) {
                observer.sample()
                controls.tick(player)
                delay(if (player.isPlaying) 500 else 1000)
            }
            if (isActive && library?.player === player) {
                closePlayback()
                stopSelf()
            }
        }
    }

    private inner class Monitor(val player: ExoPlayer) : Player.Listener {
        var resumed = false
        var failures = 0
        var current: Song? = null
        var listen = ident()
        var played = 0L
        var sent = -1L
        var timestamp = SystemClock.elapsedRealtime()
        var pos = 0L
        var timer = ""

        fun sample() {
            val time = SystemClock.elapsedRealtime()
            if (player.isPlaying) {
                played += (time - timestamp).coerceIn(0, 1500)
                if (played > 8000) failures = 0
            }
            timestamp = time
            pos = player.currentPosition
            if (played >= 30000 && (sent < 0 || played - sent >= 30000)) report(false)
            val left = controls.state.value.sleep
            val note =
                if (left.contains(":")) " · 定时 " + left.substringBefore(":") + " 分"
                else if (left.isEmpty()) "" else " · 本曲结束"
            if (note != timer) {
                timer = note
                val item = player.currentMediaItem ?: return
                val artist = current?.artist.orEmpty()
                player.replaceMediaItem(
                    player.currentMediaItemIndex,
                    item
                        .buildUpon()
                        .setMediaMetadata(
                            item.mediaMetadata.buildUpon().setArtist(artist + note).build()
                        )
                        .build(),
                )
            }
        }

        fun report(done: Boolean) {
            val r = repo ?: return
            val song = current ?: return
            if (!r.can("SERVER_READ") || !r.supports("music") || song.offline || !done && played < 30000) return
            val body =
                song
                    .ref()
                    .put("played", played.coerceAtMost(86400000))
                    .put("done", done)
                    .put("position", pos.coerceIn(0, 86400000))
                    .put("session", listen)
            sent = played
            scope.launch { runCatching { r.write("mobile/music/history", body) } }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val automatic =
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            report(automatic)
            if (automatic) controls.endTimer(player)
            current = mediaItem?.let { controls.registry[it.mediaId] }
            listen = ident()
            sent = -1
            played = 0
            pos = 0
            timestamp = SystemClock.elapsedRealtime()
            resumed = false
            timer = ""
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                pos = player.currentPosition
                report(true)
                controls.endTimer(player)
            }
            if (playbackState == Player.STATE_READY) controls.resetError()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) {
                pos = player.currentPosition
                report(false)
            }
            timestamp = SystemClock.elapsedRealtime()
            controls.update(player, true)
        }

        override fun onPlayerError(error: PlaybackException) {
            val response =
                generateSequence<Throwable>(error) { it.cause }
                    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                    .firstOrNull()
            val item = player.currentMediaItem
            val position = player.currentPosition.coerceAtLeast(0)
            val r = repo
            if (response?.responseCode == 401 && r != null && !resumed) {
                resumed = true
                scope.launch {
                    app.sessions.verify(r)
                    if (
                        active() &&
                            runCatching { r.openMusic() }.isSuccess &&
                            player.currentMediaItem == item
                    ) {
                        player.seekTo(position)
                        player.prepare()
                    } else controls.failed("音乐登录已失效，请检查连接")
                }
            } else {
                failures++
                if (failures >= 3) {
                    player.pause()
                    controls.failed("连续三次播放失败，已暂停。请检查连接后重试")
                } else controls.failed("无法播放，请重试或跳过当前曲目")
            }
        }
    }

    private fun folder(id: String, title: String) =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .build()
            )
            .build()

    private fun published(song: Song): MediaItem {
        val item = controls.register(song)
        return MediaItem.Builder()
            .setMediaId(item.mediaId)
            .setMediaMetadata(item.mediaMetadata)
            .build()
    }

    private suspend fun contents(id: String, offset: Int, size: Int): List<MediaItem> {
        require(active() && offset >= 0 && size >= 1)
        val r = repo
        if (id == "home")
            return buildList {
                    if (r != null && r.can("SERVER_READ") && r.supports("music")) {
                        add(folder("recent", "最近收听"))
                        add(folder("favorites", "收藏"))
                        add(folder("mix", "歌单"))
                    }
                    if (app.localMusic.cache.value.songs.any { it.ready })
                        add(folder("offline", "离线音乐"))
                }
                .drop(offset)
                .take(size)
        if (id == "offline")
            return app.localMusic.cache.value.songs
                .filter { it.ready }
                .drop(offset)
                .take(size)
                .map { published(it.song) }
        if (r == null || !r.can("SERVER_READ") || !r.supports("music")) return emptyList()
        val suffix = "?offset=$offset&limit=${minOf(size,100)}"
        if (id == "mix")
            return r.read("mobile/music/playlists$suffix").rows().map {
                folder("mix-" + it.getString("id"), it.text("name"))
            }
        val rows =
            when {
                id == "recent" -> r.read("mobile/music/history$suffix").rows()
                id == "favorites" -> r.read("mobile/music/favorites$suffix").rows()
                id.matches(Regex("mix-[a-f0-9]{32}")) ->
                    r.read("mobile/music/playlists/" + id.drop(4)).rows().drop(offset).take(size)
                else -> emptyList()
            }
        return rows.map { published(it.song()) }
    }

    private suspend fun search(text: String): List<MediaItem> {
        val q = text.trim().take(160)
        if (q.isBlank()) return emptyList()
        val local =
            app.localMusic.cache.value.songs
                .filter { it.ready && (it.song.title + " " + it.song.artist).contains(q, true) }
                .map { published(it.song) }
        val r = repo ?: return local
        val hits = local.toMutableList()
        for (server in r.read("music/servers").rows().take(3)) {
            val id = server.getLong("id")
            for (lib in r.read("music/servers/$id/libraries").rows().take(5)) {
                val url =
                    "music/servers/$id/libraries/${lib.getLong("id")}/items?kind=track&limit=24&query=${query(q)}"
                hits += r.read(url).rows().map { published(it.song()) }
            }
        }
        return hits.take(100)
    }

    private fun <T> load(controller: ControllerInfo, task: suspend () -> T): ListenableFuture<T> {
        val result = SettableFuture.create<T>()
        val job = scope.launch {
            try {
                require(canBrowse(controller))
                val value = task()
                require(canBrowse(controller))
                result.set(value)
            } catch (e: Exception) {
                result.setException(IllegalStateException("媒体内容暂时不可用"))
            }
        }
        job.invokeOnCompletion { if (!result.isDone) result.cancel(false) }
        return result
    }

    private inner class Browser : MediaLibrarySession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: ControllerInfo,
        ): MediaSession.ConnectionResult {
            val level = rights(controller)
            if (level == 0) return MediaSession.ConnectionResult.reject()
            if (controller.uid == Process.myUid())
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session).build()
            val commands =
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                    .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                    .remove(Player.COMMAND_SET_VOLUME)
            if (level != 2)
                commands.remove(Player.COMMAND_SET_MEDIA_ITEM).remove(Player.COMMAND_GET_TIMELINE)
            return MediaSession.ConnectionResult.accept(
                if (level == 2) MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                else MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS,
                commands.build(),
            )
        }

        override fun onPlayerCommandRequest(
            session: MediaSession,
            controller: ControllerInfo,
            playerCommand: Int,
        ) =
            if (rights(controller) > 0) SessionResult.RESULT_SUCCESS
            else SessionError.ERROR_PERMISSION_DENIED

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: ControllerInfo,
            params: LibraryParams?,
        ) =
            Futures.immediateFuture(
                if (canBrowse(browser)) LibraryResult.ofItem(folder("home", "家庭音乐"), params)
                else LibraryResult.ofError<MediaItem>(SessionError.ERROR_PERMISSION_DENIED)
            )

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ) =
            load(browser) {
                val offset = Math.multiplyExact(page, pageSize)
                LibraryResult.ofItemList(contents(parentId, offset, minOf(100, pageSize)), params)
            }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: ControllerInfo,
            mediaId: String,
        ) =
            load(browser) {
                LibraryResult.ofItem(published(requireNotNull(controls.registry[mediaId])), null)
            }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: ControllerInfo,
            query: String,
            params: LibraryParams?,
        ) =
            load(browser) {
                session.notifySearchResultChanged(browser, query, search(query).size, params)
                LibraryResult.ofVoid()
            }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ) =
            load(browser) {
                LibraryResult.ofItemList(
                    search(query).drop(Math.multiplyExact(page, pageSize)).take(pageSize),
                    params,
                )
            }

        override fun onAddMediaItems(
            session: MediaSession,
            controller: ControllerInfo,
            mediaItems: List<MediaItem>,
        ) =
            load(controller) {
                val songs =
                    mediaItems.take(100).flatMap { item ->
                        val query = item.requestMetadata.searchQuery
                        val request = if (query != null) search(query) else listOf(item)
                        request.map { requireNotNull(controls.registry[it.mediaId]) }
                    }
                if (songs.any { !it.offline }) requireNotNull(repo).openMusic()
                songs.map { song ->
                    if (song.offline) app.localMusic.authorized(song.version)
                    else if (repo?.can("SERVER_READ") == true && song.version.isNotEmpty())
                        require(
                            requireNotNull(repo)
                                .read("mobile/music/tracks/${song.key()}")
                                .text("version") == song.version
                        )
                    song.item(repo)
                }
            }
    }

    override fun onDestroy() {
        scope.cancel()
        closePlayback()
        super.onDestroy()
    }
}
