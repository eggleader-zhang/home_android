package com.eggleader.home.media

import android.media.MediaCodecList
import android.net.ConnectivityManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal fun supportedCodecs(types: Set<String>) = buildList {
    if ("video/avc" in types) addAll(listOf("h264", "avc", "avc1"))
    if ("video/hevc" in types) addAll(listOf("hevc", "h265", "hev1"))
    if ("video/av01" in types) add("av1")
    if ("video/x-vnd.on2.vp9" in types) add("vp9")
    if ("audio/mp4a-latm" in types) addAll(listOf("aac", "mp4a"))
    if ("audio/ac3" in types) add("ac3")
    if ("audio/eac3" in types) addAll(listOf("eac3", "e-ac-3"))
    if ("audio/opus" in types) add("opus")
    if ("audio/mpeg" in types) add("mp3")
    if ("audio/flac" in types) add("flac")
}

internal fun codecs() =
    supportedCodecs(
        runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS)
                    .codecInfos
                    .filterNot { it.isEncoder }
                    .flatMap { it.supportedTypes.toList() }
                    .map { it.lowercase() }
                    .toSet()
            }
            .getOrDefault(emptySet())
    )

internal suspend fun begin(c: Cinema, row: JSONObject): JSONObject {
    val body =
        json(
            "entry_id" to row.getLong("entry_id"),
            "version" to row.getString("version"),
            "season" to row.optInt("season"),
            "episode" to row.optInt("episode"),
            "codecs" to codecs(),
        )
    val s = c.app.write("mobile/playback/sessions", body)
    val token = s.getString("id")
    require(
        token.matches(Regex("[0-9a-f]{48}")) &&
            s.text("stream_path") == "/api/v1/mobile/playback/$token/stream"
    )
    return s
}

@Composable
internal fun Versions(c: Cinema, p: MoviePage, refresh: Long) {
    if (!c.video) return
    val tokens = LocalHomeTokens.current
    val net = LocalContext.current.getSystemService(ConnectivityManager::class.java)
    val formats = remember { codecs() }
    val url =
        "mobile/playback/options?tmdb_id=${p.id}&media_type=${p.type}&season=${p.season}&episode=${p.episode}"
    Stack {
        Section(p.title, if (p.season > 0) keyOf(p.season, p.episode) else "选择直接播放的版本")
        Remote(c.app, url, refresh) { list ->
            val rows =
                list.rows().sortedByDescending {
                    it.text("version") == p.version && p.version.isNotBlank()
                }
            if (list.optBoolean("partial")) Detail("部分媒体服务暂时不可用，请稍后刷新。")
            if (p.version.isNotBlank() && rows.none { it.text("version") == p.version })
                Detail("原版本已不可用，请重新选择。", true)
            if (rows.isEmpty())
                HomeCard(
                    accentBarColor = tokens.border,
                    onClick = { c.reload() },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                "暂时没有可播放的版本",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = tokens.textPrimary,
                            )
                            Detail("入库后可能还在等待索引")
                        }
                        HomeBadge(text = "重新检查", color = tokens.accent, mono = true)
                    }
                }
            for (row in rows) {
                val video = row.text("video").lowercase()
                val audio = row.text("audio").lowercase()
                val tracks = row.rows("tracks")
                val compatible =
                    video in formats &&
                        (audio.isEmpty() ||
                            audio in formats ||
                            tracks.any {
                                it.text("kind") == "audio" && it.text("codec") in formats
                            })
                val height = row.optInt("height")
                val rate = row.optLong("bitrate")
                val duration = row.optLong("duration")
                val estimate =
                    row.optLong("size").takeIf { it > 0 } ?: rate * duration / 8000
                val size = if (estimate > 0) bytes(estimate) else "未知"
                val info =
                    listOf(
                            row.text("container").uppercase(),
                            if (height > 0) "${height}p" else "",
                            video,
                            audio,
                            if (rate > 0) "%.1f Mbps".format(rate / 1e6) else "",
                        )
                        .filter(String::isNotBlank)
                        .joinToString(" · ")
                val selectedVersion = p.version.isNotBlank() && row.text("version") == p.version
                val resume = !row.optBoolean("completed") && row.optLong("position") > 0
                val position = row.optLong("position")
                val progress =
                    if (duration > 0 && position > 0)
                        (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                    else 0f
                HomeCard(
                    accentBarColor =
                        when {
                            selectedVersion -> tokens.accent
                            compatible -> tokens.success
                            else -> tokens.warning
                        },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                row.text("server", "媒体服务") + " · " + row.text("provider"),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = tokens.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (info.isNotBlank())
                                Text(
                                    info,
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = HomeMonoFont
                                        ),
                                    color = tokens.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                        }
                        Column(
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            HomeBadge(
                                text = if (compatible) "兼容" else "不兼容",
                                color = if (compatible) tokens.success else tokens.danger,
                                dot = true,
                                mono = true,
                            )
                            if (selectedVersion)
                                HomeBadge(text = "原版本", color = tokens.accent, mono = true)
                        }
                    }
                    Text(
                        "总量 $size · ${timeText(duration)}",
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont
                            ),
                        color = tokens.textSecondary,
                    )
                    if (resume)
                        HomeProgressBar(
                            progress = progress,
                            color = tokens.accent,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    for (kind in listOf("audio", "subtitle")) {
                        val names =
                            tracks
                                .filter { it.text("kind") == kind }
                                .map { it.text("language") + " " + it.text("codec") }
                                .distinct()
                        if (names.isNotEmpty())
                            Detail(
                                (if (kind == "audio") "音轨" else "字幕") +
                                    " · " +
                                    names.joinToString("、")
                            )
                    }
                    if (!compatible) Detail("设备未报告支持此音视频编码，请选择其他版本。", true)
                    else {
                        fun play(again: Boolean) {
                            val metered = net?.isActiveNetworkMetered != false
                            val open: suspend () -> Unit = {
                                val s = begin(c, row)
                                if (metered) c.meteredAllowed = true
                                if (c.current == p) {
                                    c.pauseMusic()
                                    c.playback = Screening(c, p, row, s, again)
                                }
                            }
                            if (metered && !c.meteredAllowed)
                                c.ask(
                                    "使用计费网络播放",
                                    "整部视频预估流量 $size，本次使用期间允许移动数据。",
                                    "继续播放",
                                    open,
                                )
                            else c.execute(open)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                { play(false) },
                                shape = RoundedCornerShape(tokens.controlRadius),
                                colors =
                                    ButtonDefaults.buttonColors(
                                        containerColor = tokens.accent,
                                        contentColor = tokens.textOnAccent,
                                    ),
                            ) {
                                Text(
                                    if (resume) "续播 · ${timeText(position)}" else "播放",
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            if (resume)
                                TextButton({ play(true) }) { Text("从头观看") }
                        }
                    }
                }
            }
        }
    }
}

class Screening(
    val cinema: Cinema,
    val page: MoviePage,
    val row: JSONObject,
    session: JSONObject,
    again: Boolean,
) {
    var ticket by mutableStateOf(session)
    var position = if (again || session.optBoolean("completed")) 0 else session.optLong("position")
    var duration = row.optLong("duration")
    var playing = true
    var warning by mutableStateOf("")
    var conflict by mutableStateOf<JSONObject?>(null)
    var finished by mutableStateOf(false)
    var ended by mutableStateOf(false)
    var speed by mutableFloatStateOf(1f)
    var locked by mutableStateOf(false)
    var software by mutableStateOf(false)
    var subs by mutableStateOf(true)
    private val mutex = Mutex()
    private var revision = session.getLong("revision")
    private var sequence = 0L
    private var attempted = false
    private var serial = 0L
    private val route
        get() = "mobile/playback/progress/" + ticket.getString("id")

    fun flush(done: Boolean = false) {
        if (duration <= 0 || ended || conflict != null) return
        val point = position.coerceIn(0, duration)
        val span = duration
        val version = ++serial
        cinema.background {
            mutex.withLock {
                if (version != serial || ended || conflict != null) return@withLock
                try {
                    val update =
                        cinema.app.write(
                            route,
                            json(
                                "sequence" to ++sequence,
                                "position" to point,
                                "duration" to span,
                                "completed" to done,
                                "revision" to revision,
                            ),
                            "PUT",
                        )
                    revision = update.getLong("revision")
                    warning = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    when ((e as? Fault)?.status) {
                        409 -> {
                            try {
                                conflict = cinema.app.read(route)
                                if (cinema.playback !== this@Screening)
                                    cinema.notice("其他设备已更新，已保留服务器位置")
                            } catch (x: CancellationException) {
                                throw x
                            } catch (_: Exception) {
                                warning = "进度冲突，请重新检查版本"
                                ended = true
                            }
                        }
                        410 -> renew()
                        401,
                        403,
                        404 -> {
                            ended = true
                            warning = "播放权限或记录已失效"
                        }
                        else -> warning = "断点未同步，联网后将再次尝试"
                    }
                }
            }
        }
    }

    fun resolve(local: Boolean) {
        val other = conflict ?: return
        revision = other.getLong("revision")
        if (!local) {
            position = other.getLong("position")
            finished = other.optBoolean("completed")
        }
        conflict = null
        if (local) flush(finished)
    }

    fun reconnect() {
        if (ended || conflict != null) return
        val old = ticket
        cinema.background { mutex.withLock { if (ticket === old && !ended) renew() } }
    }

    private suspend fun renew() {
        if (attempted) {
            ended = true
            warning = "无法继续播放，请检查网络或选择其他版本"
            return
        }
        attempted = true
        warning = "正在重新验证版本…"
        try {
            val next = begin(cinema, row)
            if (next.getLong("revision") != revision) {
                if (next.getLong("revision") == 0L) {
                    ended = true
                    warning = "记录已移除"
                    return
                }
                conflict = next
            }
            sequence = 0
            ticket = next
            warning = ""
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ended = true
            warning = "此版本无法继续播放，请重新选择"
        }
    }
}
