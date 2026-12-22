package com.eggleader.home.music

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** 全屏沉浸式播放器的单个底部功能按钮。 */
@Composable
private fun PlayerAction(
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.controlRadius)
    Column(
        modifier
            .clip(shape)
            .background(
                if (tokens.isLiquid) tokens.bgCard.copy(alpha = 0.56f) else tokens.bgCard
            )
            .border(1.dp, tokens.border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = tokens.accent)
        Text(
            label,
            style =
                MaterialTheme.typography.labelSmall.copy(
                    fontFamily = HomeMonoFont,
                    fontWeight = FontWeight.Bold,
                ),
            color = tokens.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun PlayerSheet(st: Studio, state: NowPlaying) {
    val song = state.song ?: return
    val tokens = LocalHomeTokens.current
    Dialog({ st.full = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        // 封面取色：Liquid Glass 用取色柔和渐变，Cyberpunk 用低透明度取色柔光叠加网格。
        var color by remember(song) { mutableStateOf<Color?>(null) }
        var lyrics by remember { mutableStateOf(false) }
        var showSleep by remember { mutableStateOf(false) }
        val wide = LocalConfiguration.current.screenWidthDp > 620
        Box(Modifier.fillMaxSize().background(tokens.bgApp)) {
            if (tokens.isLiquid) {
                val top = color ?: tokens.bgCard
                Box(
                    Modifier.matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    top.copy(alpha = 0.82f),
                                    top.copy(alpha = 0.40f),
                                    tokens.bgApp,
                                )
                            )
                        )
                )
            } else {
                // Cyberpunk：深色技术网格 + 封面取色柔光。
                Canvas(Modifier.matchParentSize()) {
                    val step = 40.dp.toPx()
                    val stroke = 1.dp.toPx()
                    var x = 0f
                    while (x <= size.width) {
                        drawLine(
                            tokens.gridColor,
                            Offset(x, 0f),
                            Offset(x, size.height),
                            strokeWidth = stroke,
                        )
                        x += step
                    }
                    var y = 0f
                    while (y <= size.height) {
                        drawLine(
                            tokens.gridColor,
                            Offset(0f, y),
                            Offset(size.width, y),
                            strokeWidth = stroke,
                        )
                        y += step
                    }
                    color?.let { tint ->
                        drawRect(
                            Brush.verticalGradient(
                                listOf(tint.copy(alpha = 0.20f), Color.Transparent)
                            )
                        )
                    }
                }
            }
            Column(
                Modifier.fillMaxSize()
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
                        HomeBadge(
                            text = if (state.playing) "播放中" else "暂停",
                            color = if (state.playing) tokens.accent else tokens.textTertiary,
                            dot = state.playing,
                            mono = true,
                        )
                    },
                )
                val size =
                    if (wide) 230.dp
                    else minOf(360.dp, LocalConfiguration.current.screenWidthDp.dp - 52.dp)
                Box(Modifier.size(size), contentAlignment = Alignment.Center) {
                    if (!lyrics) {
                        // 封面：Cyberpunk 直角 + 玫粉角标焦点框；Liquid Glass 28dp 圆角玻璃封面。
                        val coverShape = RoundedCornerShape(if (tokens.isLiquid) 28.dp else 0.dp)
                        Box(
                            Modifier.fillMaxSize()
                                .clip(coverShape)
                                .background(tokens.bgInner)
                                .border(
                                    1.dp,
                                    if (tokens.isLiquid) tokens.borderLight else tokens.border,
                                    coverShape,
                                )
                                .then(
                                    if (!tokens.isLiquid)
                                        Modifier.cyberFocusFrame(tokens.accent, tokens.danger)
                                    else Modifier
                                )
                                .clickable { lyrics = true }
                        ) {
                            if (song.offline) {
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
                                        while (maxOf(o.outWidth, o.outHeight) / o.inSampleSize > 768)
                                            o.inSampleSize *= 2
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
                                    Icon(
                                        Icons.Rounded.MusicNote,
                                        "本机音乐",
                                        Modifier.size(100.dp),
                                        tint = tokens.accent,
                                    )
                                else
                                    Image(
                                        image.asImageBitmap(),
                                        "离线封面",
                                        Modifier.fillMaxSize(),
                                    )
                            } else {
                                Artwork(
                                    st.api,
                                    song.artwork,
                                    Modifier.fillMaxSize(),
                                    song.version,
                                ) {
                                    color = Color(it)
                                }
                            }
                        }
                    } else {
                        // 歌词区：Liquid Glass 磨砂歌词卡 / Cyberpunk 深色内嵌面板。
                        val lyricShape =
                            RoundedCornerShape(if (tokens.isLiquid) 24.dp else tokens.cardRadius)
                        Box(
                            Modifier.fillMaxSize()
                                .clip(lyricShape)
                                .background(
                                    if (tokens.isLiquid) tokens.bgCard.copy(alpha = 0.62f)
                                    else tokens.bgInner
                                )
                                .border(
                                    1.dp,
                                    if (tokens.isLiquid) tokens.borderLight else tokens.border,
                                    lyricShape,
                                )
                                .padding(12.dp)
                        ) {
                            if (song.offline)
                                Text(
                                    "离线模式 · " + song.subtitle(),
                                    color = tokens.textPrimary,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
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
                                            color = tokens.textPrimary,
                                            style = MaterialTheme.typography.bodyMedium,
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
                                        LazyColumn(
                                            Modifier.fillMaxSize(),
                                            state = scroll,
                                        ) {
                                            itemsIndexed(lines) { i, line ->
                                                val current = i == active
                                                Text(
                                                    line.text("text"),
                                                    Modifier.fillMaxWidth()
                                                        .clickable {
                                                            st.audio.seek(line.getLong("ms"))
                                                        }
                                                        .padding(vertical = 12.dp),
                                                    color =
                                                        if (current) tokens.accent
                                                        else
                                                            tokens.textPrimary.copy(
                                                                alpha =
                                                                    if (tokens.isDark) 0.72f
                                                                    else 0.78f
                                                            ),
                                                    fontWeight =
                                                        if (current) FontWeight.Bold
                                                        else FontWeight.Normal,
                                                    style =
                                                        MaterialTheme.typography.bodyLarge.copy(
                                                            fontSize =
                                                                if (current) 18.sp else 15.sp,
                                                            lineHeight =
                                                                if (current) 25.sp else 22.sp,
                                                        ),
                                                )
                                            }
                                        }
                                    }
                                }
                        }
                    }
                }
                // 当前曲目信息。
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            song.title,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = tokens.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            song.subtitle(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (song.offline)
                        HomeBadge(text = "本机", color = tokens.purple, dot = true, mono = true)
                }
                var drag by remember(song) { mutableStateOf<Float?>(null) }
                Column {
                    val max = state.duration.coerceAtLeast(1).toFloat()
                    Slider(
                        (drag ?: state.position.toFloat()).coerceIn(0f, max),
                        { drag = it },
                        valueRange = 0f..max,
                        enabled = state.duration > 0,
                        colors =
                            SliderDefaults.colors(
                                thumbColor = tokens.accent,
                                activeTrackColor = tokens.accent,
                                inactiveTrackColor = tokens.bgTrack,
                            ),
                        onValueChangeFinished = {
                            drag?.let { st.audio.seek(it.toLong()) }
                            drag = null
                        },
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            stampTime(drag?.toLong() ?: state.position),
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = HomeMonoFont
                                ),
                            color = tokens.textSecondary,
                        )
                        Text(
                            stampTime(state.duration),
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = HomeMonoFont
                                ),
                            color = tokens.textSecondary,
                        )
                    }
                }
                TransportButtons(st.audio, state)
                HomeSectionTabs(
                    items = listOf(0, 1, 2, 3),
                    selected = state.mode,
                    label = {
                        when (it) {
                            0 -> "顺序"
                            1 -> "随机"
                            2 -> "列表循环"
                            else -> "单曲循环"
                        }
                    },
                    onSelect = { st.audio.mode(it) },
                    modifier = Modifier.fillMaxWidth(),
                )
                // 底部操作区：4 个清晰对齐的功能按钮。
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PlayerAction(
                        "播放队列",
                        Icons.AutoMirrored.Rounded.QueueMusic,
                        Modifier.weight(1f),
                    ) {
                        st.full = false
                        st.open(Shelf("播放队列"))
                    }
                    PlayerAction(
                        "睡眠定时",
                        Icons.Rounded.Timer,
                        Modifier.weight(1f),
                    ) {
                        showSleep = !showSleep
                    }
                    PlayerAction(
                        "歌词/封面",
                        if (lyrics) Icons.Rounded.Image else Icons.Rounded.Subtitles,
                        Modifier.weight(1f),
                    ) {
                        lyrics = !lyrics
                    }
                    PlayerAction(
                        "离线/更多",
                        Icons.Rounded.MoreHoriz,
                        Modifier.weight(1f),
                    ) {
                        st.full = false
                        st.menu = song
                    }
                }
                if (showSleep)
                    HomeCard(accentBarColor = tokens.accent) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    "睡眠定时",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = tokens.textPrimary,
                                )
                                Detail(state.sleep.ifEmpty { "已关闭" })
                            }
                            HomeBadge(
                                text = if (state.sleep.isBlank()) "关闭" else "已设置",
                                color =
                                    if (state.sleep.isBlank()) tokens.textTertiary
                                    else tokens.warning,
                                dot = true,
                                mono = true,
                            )
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            listOf(15, 30, 60, -1, 0).forEach { minutes ->
                                TextButton({ st.audio.timer(minutes) }) {
                                    Text(
                                        when (minutes) {
                                            -1 -> "本曲结束"
                                            0 -> "取消"
                                            else -> "$minutes 分"
                                        },
                                        color = tokens.accent,
                                    )
                                }
                            }
                        }
                    }
                if (state.error.isNotEmpty()) FailureLine(state.error) { st.audio.toggle() }
            }
        }
    }
}

@Composable
fun TransportButtons(sound: Sound, state: NowPlaying) {
    val tokens = LocalHomeTokens.current
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        IconButton({ sound.skip(false) }, enabled = state.previous) {
            Icon(
                Icons.Rounded.SkipPrevious,
                "上一首",
                tint = if (state.previous) tokens.textPrimary else tokens.textTertiary,
            )
        }
        // 主播控按钮：使用主题强调色圆形按钮。
        FilledIconButton(
            sound::toggle,
            Modifier.size(64.dp),
            colors =
                IconButtonDefaults.filledIconButtonColors(
                    containerColor = tokens.accent,
                    contentColor = tokens.textOnAccent,
                ),
        ) {
            Icon(
                if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                "播放或暂停",
                Modifier.size(30.dp),
                tint = tokens.textOnAccent,
            )
        }
        IconButton({ sound.skip(true) }, enabled = state.next) {
            Icon(
                Icons.Rounded.SkipNext,
                "下一首",
                tint = if (state.next) tokens.textPrimary else tokens.textTertiary,
            )
        }
    }
}
