package com.eggleader.home.music

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@Composable
internal fun PlayerSheet(st: Studio, state: NowPlaying) {
    val song = state.song ?: return
    Dialog({ st.full = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        var color by remember(song) { mutableStateOf(Color(0xff205553)) }
        var lyrics by remember { mutableStateOf(false) }
        val wide = LocalConfiguration.current.screenWidthDp > 620
        val theme = darkColorScheme(primary = Color(0xff97ecde), surface = Color(0xff112329))
        MaterialTheme(colorScheme = theme) {
            CompositionLocalProvider(LocalContentColor provides Color.White) {
                Column(
                    Modifier.fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(color.copy(alpha = 1f), Color(0xff081217))
                            )
                        )
                        .background(Color.Black.copy(alpha = .55f))
                        .systemBarsPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 22.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Headline(
                        if (song.offline) "本机播放" else "正在播放",
                        { st.full = false },
                        extra = {
                            IconButton({
                                st.full = false
                                st.open(Shelf("播放队列"))
                            }) {
                                Icon(Icons.Rounded.QueueMusic, "播放队列")
                            }
                        },
                    )
                    val size =
                        if (wide) 230.dp
                        else minOf(360.dp, LocalConfiguration.current.screenWidthDp.dp - 52.dp)
                    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
                        if (!lyrics && song.offline) {
                            val art by
                                produceState<android.graphics.Bitmap?>(null, song) {
                                    val bytes = st.audio.art(song) ?: return@produceState
                                    val o =
                                        android.graphics.BitmapFactory.Options().apply {
                                            inJustDecodeBounds = true
                                        }
                                    android.graphics.BitmapFactory.decodeByteArray(
                                        bytes,
                                        0,
                                        bytes.size,
                                        o,
                                    )
                                    if (o.outWidth !in 1..8192 || o.outHeight !in 1..8192)
                                        return@produceState
                                    o.inJustDecodeBounds = false
                                    while (maxOf(o.outWidth, o.outHeight) / o.inSampleSize > 768) o
                                        .inSampleSize *= 2
                                    value =
                                        android.graphics.BitmapFactory.decodeByteArray(
                                            bytes,
                                            0,
                                            bytes.size,
                                            o,
                                        )
                                }
                            val image = art
                            if (image == null)
                                Icon(Icons.Rounded.MusicNote, "本机音乐", Modifier.size(100.dp))
                            else Image(image.asImageBitmap(), "离线封面", Modifier.fillMaxSize())
                        } else if (!lyrics)
                            Artwork(
                                st.api,
                                song.artwork,
                                Modifier.fillMaxSize().clickable { lyrics = true },
                                song.version,
                            ) {
                                color = Color(it)
                            }
                        else if (song.offline) Text("离线模式 · " + song.subtitle())
                        else
                            Remote(
                                st.api,
                                "mobile/music/servers/${song.server}/tracks/${song.id}/lyrics",
                            ) { data ->
                                val lines = data.rows("lines")
                                if (lines.isEmpty())
                                    Text(
                                        data.text("text").ifBlank {
                                            song.title + "\n" + song.subtitle()
                                        },
                                        Modifier.verticalScroll(rememberScrollState()),
                                    )
                                else {
                                    val scroll = rememberLazyListState()
                                    val active = atLine(lines, state.position)
                                    LaunchedEffect(active) {
                                        if (active >= 0)
                                            scroll.animateScrollToItem(
                                                (active - 2).coerceAtLeast(0)
                                            )
                                    }
                                    LazyColumn(Modifier.fillMaxSize(), state = scroll) {
                                        itemsIndexed(lines) { i, line ->
                                            Text(
                                                line.text("text"),
                                                Modifier.fillMaxWidth()
                                                    .clickable { st.audio.seek(line.getLong("ms")) }
                                                    .padding(vertical = 12.dp),
                                                color =
                                                    if (i == active) theme.primary
                                                    else Color.White.copy(alpha = .8f),
                                                fontWeight =
                                                    if (i == active) FontWeight.Bold
                                                    else FontWeight.Normal,
                                            )
                                        }
                                    }
                                }
                            }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                song.title,
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                song.subtitle(),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                            )
                        }
                        TextButton({ lyrics = !lyrics }) { Text(if (lyrics) "封面" else "歌词") }
                        IconButton({
                            st.full = false
                            st.menu = song
                        }) {
                            Icon(Icons.Rounded.MoreHoriz, "曲目操作")
                        }
                    }
                    var drag by remember(song) { mutableStateOf<Float?>(null) }
                    Column {
                        val max = state.duration.coerceAtLeast(1).toFloat()
                        Slider(
                            (drag ?: state.position.toFloat()).coerceIn(0f, max),
                            { drag = it },
                            valueRange = 0f..max,
                            onValueChangeFinished = {
                                drag?.let { st.audio.seek(it.toLong()) }
                                drag = null
                            },
                            enabled = state.duration > 0,
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(stampTime(drag?.toLong() ?: state.position))
                            Text(stampTime(state.duration))
                        }
                    }
                    TransportButtons(st.audio, state)
                    Chips(listOf(0 to "顺序", 1 to "随机", 2 to "列表循环", 3 to "单曲循环"), state.mode) {
                        st.audio.mode(it)
                    }
                    Section("睡眠计时", state.sleep.ifEmpty { "已关闭" })
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        listOf(15, 30, 60, -1, 0).forEach { minutes ->
                            TextButton({ st.audio.timer(minutes) }) {
                                Text(
                                    when (minutes) {
                                        -1 -> "本曲结束"
                                        0 -> "取消"
                                        else -> "$minutes 分"
                                    }
                                )
                            }
                        }
                    }
                    if (state.error.isNotEmpty()) FailureLine(state.error) { st.audio.toggle() }
                }
            }
        }
    }
}

@Composable
fun TransportButtons(sound: Sound, state: NowPlaying) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        IconButton({ sound.skip(false) }, enabled = state.previous) {
            Icon(Icons.Rounded.SkipPrevious, "上一首")
        }
        FilledIconButton(sound::toggle, Modifier.size(60.dp)) {
            Icon(if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "播放或暂停")
        }
        IconButton({ sound.skip(true) }, enabled = state.next) {
            Icon(Icons.Rounded.SkipNext, "下一首")
        }
    }
}
