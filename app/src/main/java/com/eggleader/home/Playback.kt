package com.eggleader.home

import android.content.ComponentName
import android.content.Intent
import androidx.media3.common.*
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.*
import com.eggleader.home.data.Repository
import com.eggleader.home.model.Song
import com.eggleader.home.model.friendly
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

data class NowPlaying(
    val title: String = "",
    val artist: String = "",
    val playing: Boolean = false,
    val position: Long = 0,
    val duration: Long = 0,
    val error: String = "",
    val loading: Boolean = false,
    val next: Boolean = false,
    val previous: Boolean = false,
)

class Playback(private val app: HomeApp) {
    val state = MutableStateFlow(NowPlaying())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controller: MediaController? = null
    private var request: Job? = null
    private var ticker: Job? = null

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
        if (app.sessions.current !== repo || index !in queue.indices) return
        request?.cancel()
        state.value = NowPlaying(loading = true)
        request = scope.launch {
            try {
                repo.openMusic()
                val url = repo.playback(queue[index])
                if (app.sessions.current !== repo) return@launch
                val player =
                    controller?.takeIf { it.isConnected } ?: connect().also { controller = it }
                if (app.sessions.current !== repo) return@launch
                val items = queue.mapIndexed { position, s ->
                    val path =
                        if (position == index) url
                        else "${repo.origin}/api/v1/music/servers/${s.server}/tracks/${s.id}/stream"
                    MediaItem.Builder()
                        .setUri(path)
                        .setMediaId("${s.server}/${s.id}")
                        .setMediaMetadata(
                            MediaMetadata.Builder()
                                .setTitle(s.title)
                                .setArtist(s.artist)
                                .setAlbumTitle(s.album)
                                .build()
                        )
                        .build()
                }
                player.setMediaItems(items, index, 0L)
                player.prepare()
                player.play()
                ticker?.cancel()
                ticker = scope.launch {
                    while (isActive && player.isConnected && app.sessions.current === repo) {
                        val meta = player.mediaMetadata
                        state.value =
                            NowPlaying(
                                meta.title?.toString().orEmpty(),
                                meta.artist?.toString().orEmpty(),
                                player.playWhenReady && player.playbackState != Player.STATE_ENDED,
                                player.currentPosition.coerceAtLeast(0),
                                player.duration.coerceAtLeast(0),
                                if (player.playerError != null) "无法播放，请重新选择歌曲" else "",
                                player.playbackState == Player.STATE_BUFFERING,
                                player.hasNextMediaItem(),
                                player.hasPreviousMediaItem(),
                            )
                        delay(if (player.isPlaying) 500 else 800)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.value = NowPlaying(error = e.friendly())
            }
        }
    }

    fun toggle() {
        controller?.run {
            if (playWhenReady && playbackState != Player.STATE_ENDED) pause()
            else {
                if (playbackState == Player.STATE_ENDED) seekToDefaultPosition()
                play()
            }
        }
    }

    fun seek(position: Long) {
        controller?.seekTo(position)
    }

    fun skip(next: Boolean) {
        controller?.run { if (next) seekToNextMediaItem() else seekToPreviousMediaItem() }
    }

    fun clear() {
        request?.cancel()
        ticker?.cancel()
        controller?.apply {
            stop()
            clearMediaItems()
            release()
        }
        controller = null
        state.value = NowPlaying()
        app.stopService(Intent(app, PlaybackService::class.java))
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var repo: Repository

    override fun onCreate() {
        super.onCreate()
        val app = application as HomeApp
        repo =
            app.sessions.current?.takeIf { it.maySee(com.eggleader.home.model.Page.Music) }
                ?: run {
                    stopSelf()
                    return
                }
        val source = DefaultMediaSourceFactory(OkHttpDataSource.Factory(repo.audio))
        val player =
            ExoPlayer.Builder(this)
                .setMediaSourceFactory(source)
                .setAudioAttributes(AudioAttributes.DEFAULT, true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .build()
        player.addListener(
            object : Player.Listener {
                private var resumed = false

                override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                    resumed = false
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (
                        resumed ||
                            generateSequence<Throwable>(error) { it.cause }
                                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                                .none { it.responseCode == 401 }
                    )
                        return
                    resumed = true
                    val item = player.currentMediaItem
                    val position = player.currentPosition.coerceAtLeast(0)
                    scope.launch {
                        app.sessions.verify(repo)
                        if (app.sessions.current !== repo || repo.offline.value) return@launch
                        runCatching { repo.openMusic() }
                            .onSuccess {
                                if (
                                    player.currentMediaItem == item && app.sessions.current === repo
                                ) {
                                    player.seekTo(position)
                                    player.prepare()
                                }
                            }
                    }
                }
            }
        )
        session = MediaSession.Builder(this, player).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        if ((application as HomeApp).sessions.current !== session?.let { repo }) return null
        return session?.takeIf {
            controllerInfo.packageName == packageName || controllerInfo.isTrusted
        }
    }

    override fun onDestroy() {
        scope.cancel()
        session?.apply {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
