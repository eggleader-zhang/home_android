package com.eggleader.home.music

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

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
    val queue: List<Song> = emptyList(),
    val index: Int = 0,
    val mode: Int = 0,
    val sleep: String = "",
    val restored: Boolean = false,
) {
    val song
        get() = queue.getOrNull(index)
}

data class LocalTrack(
    val song: Song,
    val size: Long,
    val expiry: Long,
    val groups: Set<String>,
    val ready: Boolean,
)

data class CacheInfo(
    val songs: List<LocalTrack> = emptyList(),
    val message: String = "",
    val busy: Boolean = false,
    val wifi: Boolean = true,
    val secure: Boolean = false,
    val used: Long = 0,
)

data class SavePlan(
    val songs: List<JSONObject>,
    val group: String,
    val total: Long,
    val existing: Int,
    val available: Long,
    val fits: Boolean,
)

interface Sound {
    val state: StateFlow<NowPlaying>
    val cache: StateFlow<CacheInfo>

    fun play(songs: List<Song>, index: Int, position: Long = 0L)

    fun toggle()

    fun seek(position: Long)

    fun skip(next: Boolean)

    fun add(song: Song, next: Boolean)

    fun remove(index: Int)

    fun move(from: Int, to: Int)

    fun jump(index: Int)

    fun mode(value: Int)

    fun timer(minutes: Int)

    fun wifi(enabled: Boolean)

    suspend fun preview(songs: List<Song>, group: String): SavePlan

    fun save(plan: SavePlan)

    fun cancel()

    fun clear(group: String?, version: String?)

    suspend fun art(song: Song): ByteArray?

    fun verify()
}

fun ident() = UUID.randomUUID().toString().replace("-", "")

fun Song.ref() =
    json("id" to id.toString(), "server_id" to server, "version" to version.ifEmpty { null })

fun Song.encode() =
    ref()
        .put("title", title)
        .put("artist", artist)
        .put("album", album)
        .put("duration", duration / 1000.0)
        .put("cover_url", artwork)
        .put("local", offline)

fun JSONObject.song() =
    Song(
        getLong("server_id"),
        getLong("id"),
        text("title"),
        text("artist"),
        text("album"),
        (optDouble("duration", 0.0) * 1000).toLong(),
        text("cover_url"),
        text("version"),
        optBoolean("local"),
    )

fun Song.key() = "$server/$id"

fun Song.subtitle() = listOf(artist, album).filter(String::isNotEmpty).joinToString(" · ")

fun stampTime(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

internal fun atLine(lines: List<JSONObject>, position: Long): Int {
    val at = lines.binarySearchBy(position) { it.getLong("ms") }
    return if (at >= 0) at else -at - 2
}

data class Shelf(
    val name: String,
    val server: Long = 0,
    val library: Long = 0,
    val id: String = "",
    val title: String = "",
    val kind: String = "",
    val editionId: String = "",
    val editionName: String = "",
)

class Studio(
    val api: Family,
    val audio: Sound,
    val scope: CoroutineScope,
    val notice: (String) -> Unit,
) {
    var tab by mutableStateOf("推荐")
    var section by mutableStateOf("我的音乐")
    var searchMode by mutableStateOf("artist")
    var searchText by mutableStateOf("")
    var lastSearch by mutableStateOf("")
    var searchPage by mutableIntStateOf(0)
    // Keep only transient filters/opaque ids, scoped to this account's Studio.
    internal val appleView = AppleFilters()
    var subscriptionsPage by mutableIntStateOf(0)
    var reviewsPage by mutableIntStateOf(0)
    var libraryAccess by mutableStateOf<JSONObject?>(null)
    val enhanced get() = api.supports(MusicLibraryRoutes.capabilities)
    val personal get() = api.can("SERVER_READ")
    var syncPending: suspend () -> Unit = {}
    val pages = mutableStateListOf<Shelf>()
    val top
        get() = pages.lastOrNull()

    var menu by mutableStateOf<Song?>(null)
    var addTo by mutableStateOf<List<Song>?>(null)
    var question by mutableStateOf<Triple<String, String, () -> Unit>?>(null)
    var naming by mutableStateOf<JSONObject?>(null)
    var conflict by mutableStateOf<Pair<String, JSONObject>?>(null)
    var busy by mutableStateOf(false)
    var refresh by mutableLongStateOf(0)
    var preview by mutableStateOf<SavePlan?>(null)
    var full by mutableStateOf(false)
    val lists = mutableMapOf<Shelf, LazyListState>()

    fun back() {
        if (full) full = false else if (top != null) pages.removeAt(pages.lastIndex)
    }

    fun open(p: Shelf) {
        if (top != p) pages.add(p)
    }

    fun home() {
        pages.clear()
        full = false
    }

    fun reload() {
        refresh++
    }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(e.friendly())
            } finally {
                busy = false
            }
        }
    }

    fun ask(title: String, detail: String, action: () -> Unit) {
        question = Triple(title, detail, action)
    }

    fun offline(songs: List<Song>, group: String) {
        if (!audio.cache.value.secure) {
            notice("请先在手机上设置锁屏凭据，再使用离线功能")
            return
        }
        if (songs.isEmpty()) return
        run { preview = audio.preview(songs, group) }
    }

    fun update(
        list: JSONObject,
        change: JSONObject?,
        desc: String,
        complete: (() -> Unit)? = null,
    ) {
        val url = "mobile/music/playlists/" + list.getString("id")
        run {
            try {
                api.write(
                    url,
                    (change ?: json()).put("revision", list.getLong("revision")),
                    if (change == null) "DELETE" else "PATCH",
                )
                complete?.invoke()
                reload()
            } catch (e: Fault) {
                if (e.status != 412) throw e
                val newer = api.read(url)
                val difference = buildString {
                    appendLine("本次操作 · $desc")
                    appendLine(
                        "本机 · " +
                            list.text("name") +
                            " · " +
                            list.optInt("count") +
                            " 首 · 版本 " +
                            list.optLong("revision")
                    )
                    appendLine(
                        "线上 · " +
                            newer.text("name") +
                            " · " +
                            newer.optInt("count") +
                            " 首 · 版本 " +
                            newer.optLong("revision")
                    )
                    if (list.has("items")) {
                        val old = list.rows().map { it.text("entry") }
                        val next = newer.rows().map { it.text("entry") }
                        appendLine(
                            "新增 ${(next-old.toSet()).size} 首 · 移除 ${(old-next.toSet()).size} 首"
                        )
                        if (old.filter { it in next } != next.filter { it in old })
                            appendLine("曲目顺序也已变化")
                    }
                    append("请先查看线上版本，再选择是否重新操作。")
                }
                conflict = difference to newer
            }
        }
    }
}
