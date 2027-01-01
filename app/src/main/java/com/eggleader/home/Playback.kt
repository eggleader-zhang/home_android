@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.eggleader.home

import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import androidx.media3.common.*
import androidx.media3.datasource.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.*
import com.eggleader.home.data.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import com.eggleader.home.music.*
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

typealias NowPlaying = com.eggleader.home.music.NowPlaying

internal fun Song.item(repo: Repository?): MediaItem {
    require(id > 0 && server > 0)
    val uri =
        if (offline) "eggmusic://local/$version"
        else "${requireNotNull(repo).origin}/api/v1/music/servers/$server/tracks/$id/stream"
    return MediaItem.Builder()
        .setUri(uri)
        .setMediaId(if (offline) "local-$version" else "track-$server-$id")
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .build()
        )
        .build()
}

class Playback(private val app: HomeApp) : Sound {
    override val state = MutableStateFlow(NowPlaying())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controller: MediaController? = null
    private var request: Job? = null
    private val music
        get() = app.localMusic

    override val cache
        get() = music.cache

    private val repo
        get() = app.sessions.current

    private var engine: ExoPlayer? = null
    private var deadline = 0L
    private var lastQueue: List<Song> = emptyList()
    private var notice = ""
    private var persisted = 0L
    private var saveTask: Job? = null
    internal val registry = mutableMapOf<String, Song>()

    internal fun register(s: Song): MediaItem = s.item(repo).also { registry[it.mediaId] = s }

    internal fun sessionPlayer(p: ExoPlayer?) {
        engine = p
    }

    internal fun failed(msg: String) {
        notice = msg
        state.update { it.copy(error = msg, loading = false) }
    }

    internal fun resetError() {
        notice = ""
    }

    private suspend fun connect(): MediaController = suspendCancellableCoroutine { continuation ->
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        continuation.invokeOnCancellation { MediaController.releaseFuture(future) }
        future.addListener(
            {
                if (continuation.isActive) {
                    try {
                        continuation.resume(future.get())
                    } catch (e: Exception) {
                        continuation.resumeWithException(e)
                    }
                }
            },
            androidx.core.content.ContextCompat.getMainExecutor(app),
        )
    }

    fun play(repo: Repository, queue: List<Song>, index: Int) {
        if (app.sessions.current === repo) play(queue, index)
    }

    override fun play(songs: List<Song>, index: Int, position: Long) {
        if (index !in songs.indices) return
        val account = repo
        val first = songs[index]
        if (account == null && songs.any { !it.offline }) return
        val restore = state.value.takeIf { it.restored && it.queue == songs }
        request?.cancel()
        resetError()
        state.update { it.copy(loading = true, error = "") }
        request = scope.launch {
            try {
                if (first.offline) music.authorized(first.version)
                else {
                    val source = requireNotNull(account)
                    source.openMusic()
                    if (
                        source.can("SERVER_READ") && first.version.isNotEmpty() &&
                            source.read("mobile/music/tracks/${first.key()}").text("version") !=
                                first.version
                    )
                        throw Fault(409, "歌曲版本已变化，请重新选择")
                    source.playback(first)
                }
                if (repo !== account) return@launch
                val linked =
                    controller?.takeIf { it.isConnected } ?: connect().also { controller = it }
                if (repo !== account || !linked.isConnected) return@launch
                val player = engine ?: throw Fault(0, "音乐服务未连接")
                player.setMediaItems(songs.map { register(it) }, index, position.coerceAtLeast(0))
                if (restore != null) mode(restore.mode)
                player.prepare()
                player.play()
                update(player, true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e.friendly())
            }
        }
    }

    override fun toggle() {
        val s = state.value
        if (s.restored && s.song != null) {
            play(s.queue, s.index, s.position)
            return
        }
        engine?.run {
            if (playWhenReady && playbackState != Player.STATE_ENDED && playerError == null) pause()
            else {
                resetError()
                if (playbackState == Player.STATE_ENDED) seekToDefaultPosition()
                if (playerError != null || playbackState == Player.STATE_IDLE) prepare()
                play()
            }
        }
    }

    fun pause() {
        engine?.pause()
    }

    override fun seek(position: Long) {
        engine?.seekTo(position.coerceAtLeast(0))
    }

    override fun skip(next: Boolean) {
        engine?.run {
            resetError()
            if (next) seekToNextMediaItem() else seekToPreviousMediaItem()
            if (playbackState == Player.STATE_IDLE) prepare()
        }
    }

    override fun jump(index: Int) {
        if (state.value.restored) play(state.value.queue, index)
        else
            engine?.run {
                if (index in 0 until mediaItemCount) {
                    seekToDefaultPosition(index)
                    prepare()
                    play()
                }
            }
    }

    override fun add(song: Song, next: Boolean) {
        val player = engine
        if (player == null || player.mediaItemCount == 0) {
            play(listOf(song), 0)
            return
        }
        player.addMediaItem(
            if (next) player.currentMediaItemIndex + 1 else player.mediaItemCount,
            register(song),
        )
    }

    override fun remove(index: Int) {
        engine?.run {
            if (index in 0 until mediaItemCount) {
                if (mediaItemCount == 1) clear() else removeMediaItem(index)
            }
        }
    }

    override fun move(from: Int, to: Int) {
        engine?.run {
            if (from in 0 until mediaItemCount && to in 0 until mediaItemCount)
                moveMediaItem(from, to)
        }
    }

    override fun mode(value: Int) {
        engine?.run {
            shuffleModeEnabled = value == 1
            repeatMode =
                when (value) {
                    2 -> Player.REPEAT_MODE_ALL
                    3 -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
        }
    }

    override fun timer(minutes: Int) {
        deadline =
            if (minutes > 0) SystemClock.elapsedRealtime() + minutes * 60000L else minutes.toLong()
        engine?.volume = 1f
    }

    internal fun tick(player: Player) {
        val remaining = deadline - SystemClock.elapsedRealtime()
        val end = deadline < 0 && player.duration > 0
        val left = if (end) player.duration - player.currentPosition else remaining
        if (deadline != 0L && (end || deadline > 0)) {
            if (left <= 0 || end && left < 100) {
                player.pause()
                timer(0)
            } else if (left < 5000) player.volume = (left / 5000f).coerceAtLeast(.01f)
        }
        update(player)
    }

    internal fun endTimer(player: Player) {
        if (deadline < 0) {
            player.pause()
            timer(0)
        }
    }

    internal fun update(p: Player, force: Boolean = false) {
        if (engine !== p || p.mediaItemCount == 0) return
        val songs =
            (0 until p.mediaItemCount).map { registry[p.getMediaItemAt(it).mediaId] ?: return }
        val index = p.currentMediaItemIndex
        val current = songs.getOrNull(index) ?: return
        val mode =
            when {
                p.shuffleModeEnabled -> 1
                p.repeatMode == Player.REPEAT_MODE_ALL -> 2
                p.repeatMode == Player.REPEAT_MODE_ONE -> 3
                else -> 0
            }
        val timer =
            when {
                deadline == 0L -> ""
                deadline < 0 -> "本曲结束"
                else -> stampTime(deadline - SystemClock.elapsedRealtime())
            }
        val value =
            NowPlaying(
                current.title,
                current.artist,
                p.playWhenReady && p.playbackState != Player.STATE_ENDED && p.playerError == null,
                p.currentPosition.coerceAtLeast(0),
                p.duration.takeIf { it > 0 } ?: current.duration,
                notice,
                p.playbackState == Player.STATE_BUFFERING,
                p.hasNextMediaItem(),
                p.hasPreviousMediaItem(),
                songs,
                index,
                mode,
                timer,
            )
        val before = state.value
        state.value = value
        if (
            force ||
                lastQueue != songs ||
                before.index != index ||
                before.mode != mode ||
                before.playing != value.playing ||
                value.playing && SystemClock.elapsedRealtime() - persisted > 10000
        ) {
            persisted = SystemClock.elapsedRealtime()
            lastQueue = songs
            val owner = repo?.partition ?: music.unlockedPartition() ?: return
            saveTask =
                scope.launch(Dispatchers.IO) {
                    music.persist(
                        owner,
                        json(
                            "songs" to songs.map { it.encode() },
                            "index" to index,
                            "position" to value.position,
                            "mode" to mode,
                        ),
                    )
                }
        }
    }

    fun restore(source: Repository?) {
        if (source != null && !source.maySee(Page.Music)) return
        val id = source?.partition ?: music.unlockedPartition() ?: return
        scope.launch {
            val saved =
                withContext(Dispatchers.IO) {
                    runCatching { Vault(app, "queue.$id").load() }.getOrNull()
                } ?: return@launch
            if (repo !== source || state.value.title.isNotEmpty() || state.value.loading)
                return@launch
            val rows = saved.rows("songs").map { it.song() }
            val idx = saved.optInt("index")
            val s = rows.getOrNull(idx) ?: return@launch
            if (
                source == null &&
                    rows.any {
                        !it.offline || runCatching { music.authorized(it.version) }.isFailure
                    }
            )
                return@launch
            state.value =
                NowPlaying(
                    title = s.title,
                    artist = s.artist,
                    position = saved.optLong("position"),
                    duration = s.duration,
                    queue = rows,
                    index = idx,
                    mode = saved.optInt("mode"),
                    restored = true,
                )
        }
    }

    fun clear() {
        saveTask?.cancel()
        request?.cancel()
        deadline = 0
        resetError()
        engine?.run {
            stop()
            clearMediaItems()
        }
        controller?.release()
        controller = null
        state.value = NowPlaying()
        lastQueue = emptyList()
        registry.clear()
        val id = repo?.partition ?: music.unlockedPartition()
        if (id != null) scope.launch(Dispatchers.IO) { music.persist(id, null) }
        app.stopService(Intent(app, PlaybackService::class.java))
    }

    override fun wifi(enabled: Boolean) = music.wifi(enabled)

    override suspend fun preview(songs: List<Song>, group: String) =
        music.preview(requireNotNull(repo), songs, group)

    override fun save(plan: SavePlan) {
        repo?.let { music.save(it, plan) }
    }

    override fun cancel() = music.cancel()

    override fun clear(group: String?, version: String?) = music.clear(group, version)

    override suspend fun art(song: Song) = music.art(song)

    override fun verify() = music.verify()
}
