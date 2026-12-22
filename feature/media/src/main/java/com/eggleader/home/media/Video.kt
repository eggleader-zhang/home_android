@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.eggleader.home.media

import android.annotation.SuppressLint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

private fun clip(s: Screening): MediaItem {
    val ticket = s.ticket
    val root = s.cinema.app.origin
    val subtitles =
        if (!s.subs) emptyList()
        else
            ticket.rows("tracks").mapNotNull { track ->
                val index = track.text("id")
                if (!index.matches(Regex("[0-9]{1,2}"))) return@mapNotNull null
                MediaItem.SubtitleConfiguration.Builder(
                        android.net.Uri.parse(
                            "$root/api/v1/mobile/playback/${ticket.getString("id")}/subtitles/$index"
                        )
                    )
                    .setMimeType(track.text("mime"))
                    .setLabel(track.text("language"))
                    .setLanguage(track.text("language"))
                    .build()
            }
    return MediaItem.Builder()
        .setUri(root + ticket.getString("stream_path"))
        .setMimeType(s.row.getString("mime"))
        .setSubtitleConfigurations(subtitles)
        .build()
}

@SuppressLint("ClickableViewAccessibility")
@Composable
internal fun VideoScreen(c: Cinema, s: Screening) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val tokens = LocalHomeTokens.current
    val session = s.ticket
    Dialog(
        { if (!s.locked) c.back() },
        DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        key(session, s.subs, s.software) {
            val player = remember {
                val source = OkHttpDataSource.Factory(c.app.video)
                val factory = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
                if (s.software)
                    factory.setMediaCodecSelector { mime, secure, tunneling ->
                        MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).filter {
                            it.softwareOnly && !it.name.contains("goldfish")
                        }
                    }
                ExoPlayer.Builder(context, factory)
                    .setMediaSourceFactory(DefaultMediaSourceFactory(source))
                    .setSeekBackIncrementMs(10000)
                    .setSeekForwardIncrementMs(10000)
                    .build()
                    .apply {
                        setAudioAttributes(AudioAttributes.DEFAULT, true)
                        setHandleAudioBecomingNoisy(true)
                        setPlaybackSpeed(s.speed)
                        setMediaItem(clip(s), s.position)
                    }
            }
            fun capture() {
                s.position = player.currentPosition.coerceAtLeast(0)
                if (player.duration > 0) s.duration = player.duration
            }
            var controls by remember { mutableStateOf(true) }
            var buffering by remember { mutableStateOf(true) }
            val widget = remember {
                PlayerView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(-1, -1)
                    this.player = player
                    setShowSubtitleButton(true)
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    setControllerVisibilityListener(
                        PlayerView.ControllerVisibilityListener {
                            controls = it == android.view.View.VISIBLE
                        }
                    )
                    val gestures =
                        GestureDetector(
                            context,
                            object : GestureDetector.SimpleOnGestureListener() {
                                override fun onDown(e: MotionEvent) = true

                                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                                    if (controls) hideController() else showController()
                                    return true
                                }

                                override fun onDoubleTap(e: MotionEvent): Boolean {
                                    if (e.x < width / 2) player.seekBack() else player.seekForward()
                                    return true
                                }
                            },
                        )
                    setOnTouchListener { _, event -> s.locked || gestures.onTouchEvent(event) }
                }
            }
            DisposableEffect(player, owner) {
                val listener =
                    object : Player.Listener {
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            buffering = playbackState == Player.STATE_BUFFERING
                            if (playbackState == Player.STATE_ENDED) {
                                capture()
                                s.finished = true
                                s.flush(true)
                            }
                        }

                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            if (isPlaying) s.finished = false
                            widget.keepScreenOn = isPlaying
                        }

                        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                            s.playing = playWhenReady
                            if (!playWhenReady) {
                                capture()
                                s.flush(s.finished)
                            }
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            capture()
                            val http =
                                generateSequence<Throwable>(error) { it.cause }
                                    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                                    .firstOrNull()
                            when {
                                http?.responseCode in listOf(401, 403, 404) -> {
                                    s.warning = "无权播放或版本已移除"
                                    s.ended = true
                                }
                                s.subs &&
                                    http?.dataSpec?.uri?.path.orEmpty().contains("/subtitles/") -> {
                                    s.subs = false
                                    s.warning = "外部字幕不可用，已关闭字幕"
                                }
                                error.errorCode in 4001..4006 && !s.software -> {
                                    s.software = true
                                    s.playing = true
                                }
                                error.errorCode >= 4000 -> {
                                    s.ended = true
                                    s.warning = "无法解码这一版本，请选择其他片源"
                                }
                                else -> s.reconnect()
                            }
                        }
                    }
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_STOP) {
                        player.pause()
                        capture()
                        s.flush(s.finished)
                    }
                }
                owner.lifecycle.addObserver(observer)
                player.addListener(listener)
                player.prepare()
                if (
                    owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                        s.playing &&
                        !s.finished &&
                        s.conflict == null &&
                        !s.ended
                )
                    player.play()
                onDispose {
                    owner.lifecycle.removeObserver(observer)
                    player.removeListener(listener)
                    capture()
                    if (session === s.ticket) s.flush(s.finished)
                    widget.player = null
                    player.release()
                }
            }
            LaunchedEffect(player) {
                while (isActive) {
                    delay(30000)
                    if (player.isPlaying) {
                        capture()
                        s.flush()
                    }
                }
            }
            LaunchedEffect(s.ended, s.conflict) {
                if (s.ended || s.conflict != null) player.pause()
            }
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                AndroidView(
                    { widget },
                    update = { it.useController = !s.locked },
                    modifier = Modifier.fillMaxSize(),
                )
                if (buffering && !s.ended)
                    CircularProgressIndicator(
                        Modifier.align(Alignment.Center),
                        color = tokens.accent,
                    )
                if (controls || s.locked || s.finished || s.ended)
                    Row(
                        Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!s.locked || s.ended) {
                            FilledTonalIconButton(
                                { c.back() },
                                colors =
                                    IconButtonDefaults.filledTonalIconButtonColors(
                                        containerColor = tokens.bgDialog.copy(alpha = 0.88f),
                                        contentColor = tokens.textPrimary,
                                    ),
                            ) {
                                Icon(Icons.Rounded.Close, "关闭播放")
                            }
                            Text(
                                s.page.title + " " + episodeOf(s.row),
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(tokens.controlRadius))
                                    .background(tokens.bgDialog.copy(alpha = 0.82f))
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                color = tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            var speedMenu by remember { mutableStateOf(false) }
                            Box {
                                FilledTonalButton(
                                    { speedMenu = true },
                                    shape = RoundedCornerShape(tokens.controlRadius),
                                    colors =
                                        ButtonDefaults.filledTonalButtonColors(
                                            containerColor = tokens.bgDialog.copy(alpha = 0.88f),
                                            contentColor = tokens.textPrimary,
                                        ),
                                ) {
                                    Text("${s.speed}×")
                                }
                                DropdownMenu(speedMenu, { speedMenu = false }) {
                                    listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f).forEach { rate ->
                                        DropdownMenuItem(
                                            { Text("$rate×") },
                                            {
                                                s.speed = rate
                                                player.setPlaybackSpeed(rate)
                                                speedMenu = false
                                            },
                                        )
                                    }
                                }
                            }
                        } else Spacer(Modifier.weight(1f))
                        FilledTonalIconButton(
                            {
                                s.locked = !s.locked
                                if (!s.locked) widget.showController()
                            },
                            colors =
                                IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = tokens.bgDialog.copy(alpha = 0.88f),
                                    contentColor = tokens.textPrimary,
                                ),
                        ) {
                            if (s.locked) Icon(Icons.Rounded.LockOpen, "解除锁定")
                            else Icon(Icons.Rounded.Lock, "锁定控制")
                        }
                    }
                if (s.warning.isNotEmpty() || s.finished)
                    Surface(
                        Modifier.align(Alignment.Center),
                        shape = RoundedCornerShape(tokens.cardRadius),
                        color = tokens.bgDialog,
                        contentColor = tokens.textPrimary,
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            if (s.warning.isNotEmpty()) Text(s.warning, color = tokens.textPrimary)
                            if (s.ended) TextButton({ c.back() }) { Text("重选版本") }
                            if (s.finished && s.page.type == "tv")
                                Button({
                                    c.back()
                                    c.open(s.page.copy(episode = s.page.episode + 1, version = ""))
                                }) {
                                    Text("查看下一集")
                                }
                            if (s.finished)
                                TextButton({
                                    player.seekTo(0)
                                    player.play()
                                    s.finished = false
                                }) {
                                    Text("重新观看")
                                }
                        }
                    }
                s.conflict?.let { other ->
                    fun select(local: Boolean) {
                        s.resolve(local)
                        player.seekTo(s.position)
                        if (!s.finished) player.play()
                    }
                    Confirm(
                        "其他设备更新了观看进度",
                        "本机 ${timeText(s.position)}\n其他设备 ${timeText(other.optLong("position"))}",
                        "用本机位置",
                        { select(false) },
                        { select(true) },
                        "用其他设备位置",
                    )
                }
            }
        }
    }
}
