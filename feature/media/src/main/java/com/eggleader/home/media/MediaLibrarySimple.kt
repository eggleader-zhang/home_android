package com.eggleader.home.media

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.Artwork
import com.eggleader.home.designsystem.Chips
import com.eggleader.home.designsystem.Detail
import com.eggleader.home.designsystem.FailureLine
import com.eggleader.home.designsystem.HomeBadge
import com.eggleader.home.designsystem.HomeCard
import com.eggleader.home.designsystem.HomeMonoFont
import com.eggleader.home.designsystem.HomeTokens
import com.eggleader.home.designsystem.LocalHomeTokens
import com.eggleader.home.designsystem.Section
import com.eggleader.home.designsystem.HomeSectionTabs
import com.eggleader.home.designsystem.Remote
import com.eggleader.home.domain.bytes
import com.eggleader.home.domain.json
import com.eggleader.home.model.Fault
import com.eggleader.home.model.friendly
import com.eggleader.home.model.parseTime
import com.eggleader.home.model.stamp
import java.time.OffsetDateTime
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import org.json.JSONArray
import org.json.JSONObject

/** 媒体库严格四态：主状态映射与展示文案固定，不暴露内部对账术语。 */
internal enum class MediaLibraryState(val code: String, val label: String, val emoji: String) {
    IN_LIBRARY("in_library", "已入库", "🟢"),
    UNORGANIZED("downloaded_unorganized", "未入库", "🟡"),
    SUBSCRIBED("subscribed", "已订阅", "🔵"),
    NOT_SUBSCRIBED("not_subscribed", "未订阅", "⚪"),
}

/** 将后端多种状态别名归一为严格四态，未知值兜底为未订阅。 */
internal fun parseMediaLibraryState(raw: String): MediaLibraryState =
    when (raw.trim().lowercase(Locale.ROOT)) {
        "in_library",
        "in-library" -> MediaLibraryState.IN_LIBRARY
        "downloaded_unorganized",
        "unorganized",
        "pending_organize",
        "pending-organize" -> MediaLibraryState.UNORGANIZED
        "subscribed" -> MediaLibraryState.SUBSCRIBED
        else -> MediaLibraryState.NOT_SUBSCRIBED
    }

/** 媒体库筛选项：key 用于前端过滤，queryValue 用于拼装后端查询参数。 */
internal data class MediaLibraryFilter(
    val key: String,
    val label: String,
    val queryValue: String = key,
)

internal val mediaLibraryFilters =
    listOf(
        MediaLibraryFilter("all", "全部", "all"),
        MediaLibraryFilter("in_library", "已入库", "in_library"),
        MediaLibraryFilter("downloaded_unorganized", "未入库", "downloaded_unorganized"),
        MediaLibraryFilter("subscribed", "已订阅", "subscribed"),
        MediaLibraryFilter("metadata_missing", "缺元数据", "metadata_missing"),
        MediaLibraryFilter("episodes_missing", "缺集", "episodes_missing"),
    )

private val simpleStatusValues =
    setOf("all", "in_library", "downloaded_unorganized", "subscribed", "unsubscribed")

/**
 * 按后端真实契约拼装极简媒体库列表请求路径：
 * 缺元数据/缺集走 issue 参数并固定 status=all，其余筛选只传合法 status。
 */
internal fun buildSimpleMediaLibraryPath(filter: MediaLibraryFilter): String {
    val value = filter.queryValue.trim()
    return when (value) {
        "metadata_missing", "episodes_missing" ->
            "media-library/simple?status=all&issue=$value"
        else ->
            "media-library/simple?status=${if (value in simpleStatusValues) value else "all"}"
    }
}

internal const val LIBRARY_PAGE_SIZE = 20

internal fun libraryPagePath(filter: MediaLibraryFilter, page: Int): String {
    require(page >= 1)
    return buildSimpleMediaLibraryPath(filter) + "&page=$page&limit=$LIBRARY_PAGE_SIZE"
}

/** 按前端筛选 key 查找筛选定义，未知 key 回退全部。 */
internal fun mediaLibraryFilterByKey(key: String): MediaLibraryFilter =
    mediaLibraryFilters.firstOrNull { it.key == key } ?: mediaLibraryFilters.first()

/** 媒体库列表项：由宽容解析得到，保留前端兼容筛选所需的全部标记。 */
internal data class MediaLibraryItem(
    val id: String,
    val tmdbId: Long,
    val mediaType: String,
    val title: String,
    val year: String,
    val poster: String,
    val servers: List<String>,
    val state: MediaLibraryState,
    val subBadge: String?,
    val origin: String,
    val platformManaged: Boolean,
    val missingEpisodes: Int,
    val organizeFailed: Boolean,
    val metadataMissing: Boolean,
)

/** 媒体库列表顶层快照：包含列表、上次同步时间与可选筛选计数。 */
internal data class MediaLibrarySnapshot(
    val items: List<MediaLibraryItem>,
    val lastSyncedAt: Long,
    val counts: Map<String, Int>,
    val total: Int? = null,
) {
    fun hasMore(page: Int) = total?.let { page.toLong() * LIBRARY_PAGE_SIZE < it }
        ?: (items.size == LIBRARY_PAGE_SIZE)
}

/** 入库卡点信息：兼容字符串或对象形式的 blocker。 */
internal data class MediaBlocker(
    val message: String,
    val suggestion: String,
    val canRetry: Boolean,
    val canCopyFallback: Boolean,
    val retryEndpoint: String,
)

/** 单个文件位置信息：硬链前下载文件或硬链后媒体库文件。 */
internal data class MediaFileInfo(
    val exists: Boolean,
    val sizeText: String,
    val path: String,
    val linkLabel: String?,
    val sizeBytes: Long = 0L,
    val fileCount: Int = 0,
) {
    /** 兼容外部按 linkType 读取链接类型标签。 */
    val linkType: String?
        get() = linkLabel
}

/** 元数据完整度：整体是否完整、缺失项中文标签列表与缺失数量。 */
internal data class MediaMetadataStatus(
    val complete: Boolean,
    val missingItems: List<String>,
    val missingCount: Int,
)

/** 剧集对比单集状态：四色语义固定。 */
internal enum class EpisodeStatus(val code: String, val label: String, val emoji: String) {
    IN_LIBRARY("in_library", "已入库", "🟢"),
    MISSING_NFO("missing_nfo", "缺 NFO", "🟡"),
    DOWNLOADING("downloading", "下载中", "🔵"),
    MISSING("missing", "缺失", "🔴"),
}

/** 单集对比条目。 */
internal data class TvEpisode(
    val season: Int,
    val episode: Int,
    val key: String,
    val title: String,
    val status: EpisodeStatus,
)

/** TMDB 已播剧集对比结果。 */
internal data class TvComparison(
    val episodes: List<TvEpisode>,
    val airedCount: Int,
    val inLibraryCount: Int,
    val missingKeys: List<String>,
    val missingCount: Int,
    val allInLibrary: Boolean,
    val deferred: Boolean = false,
    val seasons: List<Int> = emptyList(),
    val unavailable: Boolean = false,
)

/** 媒体库单屏详情数据：聚合 Hero、卡点、文件、元数据与剧集对比。 */
internal data class MediaLibraryDetailData(
    val id: String,
    val tmdbId: Long,
    val mediaType: String,
    val title: String,
    val year: String,
    val poster: String,
    val servers: List<String>,
    val state: MediaLibraryState,
    val origin: String,
    val originLabel: String,
    val platformManaged: Boolean,
    val blocker: MediaBlocker?,
    val retryEndpoint: String,
    val scrapeEndpoint: String,
    val downloadFile: MediaFileInfo?,
    val libraryFile: MediaFileInfo?,
    val metadata: MediaMetadataStatus,
    val tv: TvComparison?,
    val subscriptionId: Long,
    val missingEpisodes: Int,
    val metadataMissing: Boolean,
)

/** 读取首个存在的非空字符串字段。 */
private fun JSONObject.anyString(vararg keys: String): String {
    for (key in keys) {
        if (!has(key) || isNull(key)) continue
        val value = opt(key)
        val text =
            when (value) {
                is String -> value
                is Number,
                is Boolean -> value.toString()
                else -> ""
            }
        if (text.isNotBlank()) return text.trim()
    }
    return ""
}

/** 读取首个存在的数值字段，兼容数字与数字字符串。 */
private fun JSONObject.anyLong(vararg keys: String): Long {
    for (key in keys) {
        if (!has(key) || isNull(key)) continue
        when (val value = opt(key)) {
            is Number -> return value.toLong()
            is String -> value.trim().toLongOrNull()?.let { return it }
        }
    }
    return 0L
}

/** 读取首个存在的布尔字段，兼容 true/false 字符串与数字。 */
private fun JSONObject.anyBool(vararg keys: String): Boolean? {
    for (key in keys) {
        if (!has(key) || isNull(key)) continue
        when (val value = opt(key)) {
            is Boolean -> return value
            is Number -> return value.toInt() != 0
            is String ->
                when (value.trim().lowercase(Locale.ROOT)) {
                    "true",
                    "1",
                    "yes",
                    "是" -> return true
                    "false",
                    "0",
                    "no",
                    "否" -> return false
                }
        }
    }
    return null
}

/** 读取首个存在的 JSON 数组字段。 */
private fun JSONObject.anyArray(vararg keys: String): JSONArray? {
    for (key in keys) {
        if (!has(key) || isNull(key)) continue
        optJSONArray(key)?.let { return it }
    }
    return null
}

/** 读取首个存在且非空白的原始字段值。 */
private fun firstPresent(raw: JSONObject, vararg keys: String): Any? {
    for (key in keys) {
        if (!raw.has(key) || raw.isNull(key)) continue
        val value = raw.opt(key)
        if (value is String && value.isBlank()) continue
        return value
    }
    return null
}

/** 读取后端直接给出的副标签候选值，供过滤内部术语与降级使用。 */
private fun directBadge(raw: JSONObject): String =
    raw.anyString("sub_badge", "secondary_label", "tag", "badge", "sub_label", "secondaryLabel")

/** 判断副标签是否属于禁止展示的内部核验类术语。 */
internal fun isInternalVerificationTerm(text: String): Boolean {
    val value = text.trim().lowercase(Locale.ROOT)
    if (value.isEmpty()) return true
    return listOf(
            "待核验",
            "灰色核验",
            "核验",
            "待核对",
            "reconcile",
            "review",
            "unverified",
            "manual_check",
        )
        .any { value.contains(it) }
}

/**
 * 副标签选择优先级：整理失败 > 缺集 > 缺元数据 > 来源 > 后端直出标签；
 * 最多返回 1 个直白标签，并过滤任何核验/对账类内部术语。
 */
internal fun pickMediaSubBadge(
    organizeFailed: Boolean,
    missingEpisodes: Int,
    metadataMissing: Boolean,
    originLabel: String?,
    direct: String?,
): String? {
    if (organizeFailed) return "整理失败"
    if (missingEpisodes > 0) return "缺 $missingEpisodes 集"
    if (metadataMissing) return "缺元数据"
    if (!originLabel.isNullOrBlank()) return originLabel
    val badge = direct?.trim().orEmpty()
    if (badge.isEmpty() || isInternalVerificationTerm(badge)) return null
    return badge
}

/** 归一化年份字段：支持数字年份或完整日期字符串。 */
private fun normalizeYear(raw: String): String {
    val match = Regex("(19|20)\\d{2}").find(raw.trim()) ?: return raw.trim().take(4)
    return match.value
}

/** 归一化海报地址：TMDB 相对文件名自动补前导斜杠。 */
private fun normalizePoster(raw: String): String {
    val value = raw.trim()
    if (value.isEmpty()) return ""
    if (
        value.startsWith("/") ||
            value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true)
    )
        return value
    return if (Regex("[A-Za-z0-9_-]+\\.(jpg|jpeg|png|webp)", RegexOption.IGNORE_CASE).matches(value))
        "/$value"
    else value
}

/** 友好化媒体服务器名称，兼容后端返回小写代码。 */
private fun friendlyServerName(raw: String): String =
    when (raw.trim().lowercase(Locale.ROOT)) {
        "emby" -> "Emby"
        "plex" -> "Plex"
        "jellyfin" -> "Jellyfin"
        else -> raw.trim()
    }

/** 解析服务器/来源列表，兼容字符串数组、对象数组与分隔字符串。 */
private fun parseServers(raw: JSONObject): List<String> {
    val result = mutableListOf<String>()
    fun add(text: String) {
        val value = text.trim()
        if (value.isEmpty()) return
        result.add(friendlyServerName(value))
    }
    fun consume(value: Any?) {
        when (value) {
            is JSONArray -> {
                for (index in 0 until value.length()) {
                    when (val entry = value.opt(index)) {
                        is String -> add(entry)
                        is JSONObject ->
                            add(
                                entry.anyString(
                                    "name",
                                    "server",
                                    "server_name",
                                    "provider",
                                    "source",
                                    "title",
                                )
                            )
                    }
                }
            }
            is String ->
                value.split(',', '，', '、', '/', '|').forEach { add(it) }
            is JSONObject -> add(value.anyString("name", "server", "provider", "source"))
        }
    }
    for (key in listOf("servers", "sources", "media_servers", "mediaServers", "libraries")) {
        if (raw.has(key) && !raw.isNull(key)) consume(raw.opt(key))
    }
    if (result.isEmpty()) {
        for (key in listOf("server", "server_name", "provider", "source")) {
            val text = raw.anyString(key)
            if (text.isNotBlank()) add(text)
        }
    }
    return result.distinctBy { it.lowercase(Locale.ROOT) }
}

/** 识别来源字段代码。 */
private fun originCode(raw: JSONObject): String =
    raw.anyString("origin", "source_type", "sourceType", "origin_type", "library_origin")
        .lowercase(Locale.ROOT)

/** 判断是否平台入库，兼容显式布尔与来源代码推断。 */
private fun platformManaged(raw: JSONObject, origin: String): Boolean {
    raw.anyBool("is_platform_managed", "platform_managed", "managed_by_platform", "platform_downloaded")
        ?.let { return it }
    return origin in setOf("platform", "platform_download", "downloaded", "download", "managed")
}

/** 根据后端 source_label 推断来源代码，兼容「平台下载入库」「媒体库已有」。 */
private fun originFromSourceLabel(label: String): String =
    when {
        label.contains("平台") ||
            label.contains("下载入库") ||
            label.contains("platform", ignoreCase = true) -> "platform"
        label.contains("已有") ||
            label.contains("原有") ||
            label.contains("媒体库") ||
            label.contains("existing", ignoreCase = true) ||
            label.contains("legacy", ignoreCase = true) -> "existing"
        else -> ""
    }

/** 将 source_label 映射为列表卡片的直白来源标签。 */
private fun listOriginLabel(sourceLabel: String): String? =
    when {
        sourceLabel.isBlank() -> null
        sourceLabel.contains("平台") -> "平台入库"
        sourceLabel.contains("已有") ||
            sourceLabel.contains("原有") ||
            sourceLabel.contains("媒体库") -> "原有媒体"
        else -> sourceLabel
    }

/** 列表卡片副标签的来源文案。 */
internal fun mediaOriginListLabel(origin: String): String? =
    when (origin.trim().lowercase(Locale.ROOT)) {
        "platform",
        "platform_download",
        "downloaded",
        "download",
        "managed" -> "平台入库"
        "existing",
        "legacy",
        "library" -> "原有媒体"
        else -> null
    }

/** 详情页来源标签文案：平台下载入库 / 媒体库已有。 */
internal fun mediaOriginDetailLabel(origin: String, platformManaged: Boolean): String =
    when {
        origin.trim().lowercase(Locale.ROOT) in setOf("existing", "legacy", "library") ->
            "媒体库已有"
        platformManaged -> "平台下载入库"
        origin.trim().lowercase(Locale.ROOT) in
            setOf("platform", "platform_download", "downloaded", "download", "managed") ->
            "平台下载入库"
        else -> "媒体库已有"
    }

/** 解析缺集数量，兼容数字字段、数组长度与副标签中的「缺 N 集」。 */
private fun parseMissingEpisodeCount(raw: JSONObject): Int {
    for (key in
        listOf(
            "missing_episodes_count",
            "episodes_missing",
            "missing_episode_count",
            "missingEpisodes",
            "missing_episodes",
        )) {
        if (!raw.has(key) || raw.isNull(key)) continue
        when (val value = raw.opt(key)) {
            is JSONArray -> return value.length()
            is Number -> return value.toInt().coerceAtLeast(0)
            is String -> value.trim().toIntOrNull()?.let { return it.coerceAtLeast(0) }
        }
    }
    val badge = directBadge(raw)
    val match = Regex("缺\\s*(\\d+)\\s*集").find(badge)
    return match?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
}

/** 判断是否存在整理失败或卡点标记。 */
private fun hasOrganizeFailure(raw: JSONObject): Boolean {
    if (raw.anyBool("organize_failed", "organizeFailed", "has_blocker", "hasBlocker") == true)
        return true
    val blocker = firstPresent(raw, "blocker")
    if (blocker is String && blocker.isNotBlank()) return true
    if (blocker is JSONObject && blocker.length() > 0) return true
    val badge = directBadge(raw).lowercase(Locale.ROOT)
    return badge.contains("整理失败") || badge.contains("blocker")
}

/** 判断是否存在元数据缺失标记，兼容数组列表与布尔字段。 */
private fun hasMetadataMissing(raw: JSONObject): Boolean {
    val nested = raw.optJSONObject("metadata") ?: raw.optJSONObject("metadata_status")
    val sources = listOfNotNull(raw, nested)
    for (source in sources) {
        if (
            source.anyBool(
                "metadata_missing",
                "missing_metadata",
                "metadata_incomplete",
                "metadataMissing",
                "missingMetadata",
            ) == true
        )
            return true
        val array =
            source.anyArray(
                "missing_metadata_items",
                "metadata_missing_items",
                "missing_items",
                "missing_assets",
                "missing_metadata_list",
                "missing",
            )
        if (array != null && array.length() > 0) return true
        if (source.anyLong("metadata_missing_count", "missing_metadata_count", "missing_count") > 0)
            return true
        if (source.anyBool("metadata_complete", "metadata_ok", "complete") == false) return true
    }
    val badge = directBadge(raw).lowercase(Locale.ROOT)
    return badge.contains("缺元数据") || badge.contains("missing metadata") || badge.contains("metadata_missing")
}

/** 解析单条媒体库列表项，字段缺失时提供安全默认值。 */
internal fun parseMediaLibraryItem(raw: JSONObject): MediaLibraryItem {
    val typeRaw = raw.anyString("media_type", "mediaType", "type").lowercase(Locale.ROOT)
    val mediaType =
        if (typeRaw in setOf("tv", "show", "series")) "tv" else "movie"
    val tmdbId = raw.anyLong("tmdb_id", "tmdbId", "tmdb")
    val id =
        raw.anyString("id", "item_id", "uuid").ifBlank {
            if (tmdbId > 0) "$mediaType/$tmdbId" else ""
        }
    val title =
        raw.anyString("title", "name", "media_title", "display_title").ifBlank { "未命名" }
    val year =
        normalizeYear(
            raw.anyString("year", "release_year", "releaseYear", "date", "release_date", "first_air_date")
        )
    val poster =
        normalizePoster(
            raw.anyString("poster_url", "poster_path", "posterUrl", "posterPath", "poster", "image")
        )
    val servers = parseServers(raw)
    val sourceLabel = raw.anyString("source_label", "sourceLabel")
    val origin = originCode(raw).ifBlank { originFromSourceLabel(sourceLabel) }
    val managed = platformManaged(raw, origin)
    val stateRaw =
        raw.anyString(
            "primary_status",
            "status",
            "state",
            "primaryStatus",
            "library_status",
            "lifecycle_status",
            "lifecycleStatus",
        )
    val state =
        if (stateRaw.isNotBlank()) parseMediaLibraryState(stateRaw)
        else if (raw.anyBool("in_library", "inLibrary") == true) MediaLibraryState.IN_LIBRARY
        else if (raw.anyBool("subscribed", "is_subscribed") == true) MediaLibraryState.SUBSCRIBED
        else MediaLibraryState.NOT_SUBSCRIBED
    val missingEpisodes = parseMissingEpisodeCount(raw)
    val organizeFailed = hasOrganizeFailure(raw)
    val metadataMissing = hasMetadataMissing(raw)
    val originLabel =
        mediaOriginListLabel(origin) ?: listOriginLabel(sourceLabel) ?: if (managed) "平台入库" else null
    val subBadge =
        pickMediaSubBadge(
            organizeFailed = organizeFailed,
            missingEpisodes = missingEpisodes,
            metadataMissing = metadataMissing,
            originLabel = originLabel,
            direct = directBadge(raw),
        )
    return MediaLibraryItem(
        id = id,
        tmdbId = tmdbId,
        mediaType = mediaType,
        title = title,
        year = year,
        poster = poster,
        servers = servers,
        state = state,
        subBadge = subBadge,
        origin = origin,
        platformManaged = managed,
        missingEpisodes = missingEpisodes,
        organizeFailed = organizeFailed,
        metadataMissing = metadataMissing,
    )
}

/** 解析秒/毫秒时间戳或 ISO 字符串，统一返回毫秒；无值返回 0。 */
internal fun parseMediaTimestamp(value: Any?): Long =
    when (value) {
        is Number -> normalizeEpoch(value.toLong())
        is String -> {
            val text = value.trim()
            when {
                text.isEmpty() -> 0L
                else -> text.toLongOrNull()?.let(::normalizeEpoch) ?: parseTimeText(text)
            }
        }
        else -> 0L
    }

private fun normalizeEpoch(value: Long): Long =
    when {
        value <= 0L -> 0L
        value < 10_000_000_000L -> value * 1000L
        else -> value
    }

private fun parseTimeText(value: String): Long {
    val normalized = value.trim().replace(' ', 'T')
    val direct = parseTime(normalized)
    if (direct > 0) return direct
    return runCatching {
            OffsetDateTime.parse(normalized).toInstant().toEpochMilli()
        }
        .getOrDefault(0L)
}

/** 解析顶层筛选计数字段，兼容 counts / summary 两种命名。 */
private fun parseCounts(value: Any?): Map<String, Int> {
    if (value !is JSONObject) return emptyMap()
    val result = linkedMapOf<String, Int>()
    val keys = value.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        when (val raw = value.opt(key)) {
            is Number -> result[key.lowercase(Locale.ROOT)] = raw.toInt()
            is String -> raw.trim().toIntOrNull()?.let { result[key.lowercase(Locale.ROOT)] = it }
            is JSONObject -> {
                val count =
                    raw.anyLong("count", "total", "value").toInt().takeIf { it >= 0 } ?: 0
                result[key.lowercase(Locale.ROOT)] = count
            }
        }
    }
    return result
}

/** 定位列表快照的真实数据对象，兼容顶层直接返回与包裹在 data 中两种形式。 */
private fun snapshotSource(raw: JSONObject): JSONObject {
    val hasTop =
        raw.has("items") ||
            raw.has("results") ||
            raw.has("records") ||
            raw.has("entries") ||
            raw.has("last_synced_at") ||
            raw.has("synced_at") ||
            raw.has("updated_at") ||
            raw.has("counts") ||
            raw.has("summary")
    if (hasTop) return raw
    return raw.optJSONObject("data") ?: raw
}

/** 从响应中提取作品对象列表，兼容顶层数组与嵌套 data。 */
private fun extractMediaItems(raw: JSONObject): List<JSONObject> {
    for (key in listOf("items", "results", "records", "entries")) {
        raw.optJSONArray(key)?.let { array ->
            return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        }
    }
    raw.optJSONArray("data")?.let { array ->
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }
    raw.optJSONObject("data")?.let { nested ->
        val list = extractMediaItems(nested)
        if (list.isNotEmpty()) return list
    }
    return if (raw.has("tmdb_id") || raw.has("title") || raw.has("name")) listOf(raw) else emptyList()
}

/** 解析媒体库列表响应，兼容 items/last_synced_at/counts 等字段变体。 */
internal fun parseMediaLibrarySnapshot(raw: JSONObject): MediaLibrarySnapshot {
    val source = snapshotSource(raw)
    val items = extractMediaItems(source).map(::parseMediaLibraryItem)
    val lastSynced =
        parseMediaTimestamp(
            firstPresent(
                source,
                "last_synced_at",
                "synced_at",
                "updated_at",
                "lastSyncedAt",
                "syncedAt",
                "updatedAt",
            )
        )
    val counts = parseCounts(source.opt("counts") ?: source.opt("summary"))
    return MediaLibrarySnapshot(items, lastSynced, counts, source.optInt("total", -1).takeIf { it >= 0 })
}

/** 解析服务端确认的同步时间，未知时返回 0。 */
internal fun parseMediaSyncTime(raw: JSONObject): Long {
    val direct =
        parseMediaTimestamp(
            firstPresent(
                raw,
                "last_synced_at",
                "synced_at",
                "updated_at",
                "lastSyncedAt",
                "syncedAt",
                "updatedAt",
            )
        )
    if (direct > 0) return direct
    val data = raw.optJSONObject("data") ?: return 0L
    return parseMediaTimestamp(
        firstPresent(
            data,
            "last_synced_at",
            "synced_at",
            "updated_at",
            "lastSyncedAt",
            "syncedAt",
            "updatedAt",
        )
    )
}

/** 前端平滑兼容过滤：即使后端忽略筛选参数也能在本地正确筛选展示。 */
internal fun filterMediaLibraryItems(
    items: List<MediaLibraryItem>,
    filter: String,
): List<MediaLibraryItem> =
    when (filter) {
        "all", "" -> items
        "in_library" -> items.filter { it.state == MediaLibraryState.IN_LIBRARY }
        "downloaded_unorganized" -> items.filter { it.state == MediaLibraryState.UNORGANIZED }
        "subscribed" -> items.filter { it.state == MediaLibraryState.SUBSCRIBED }
        "not_subscribed" -> items.filter { it.state == MediaLibraryState.NOT_SUBSCRIBED }
        "metadata_missing" -> items.filter { it.metadataMissing }
        "episodes_missing" -> items.filter { it.missingEpisodes > 0 }
        else -> items
    }

/** 构造重试入库请求体：后端字段名为 transfer_mode（hardlink / copy）。 */
internal fun buildRetryOrganizeBody(transferMode: String): JSONObject {
    val mode =
        if (transferMode.trim().lowercase(Locale.ROOT) == "copy") "copy" else "hardlink"
    return json("transfer_mode" to mode)
}

/** 归一化后端返回的操作接口地址，仅允许同源媒体库接口，否则回退默认路径。 */
internal fun normalizeLibraryEndpoint(raw: String, fallback: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return fallback
    val pathAndQuery =
        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            runCatching {
                    val uri = java.net.URI(trimmed)
                    val path = uri.rawPath.orEmpty()
                    if (uri.rawQuery.isNullOrEmpty()) path else "$path?${uri.rawQuery}"
                }
                .getOrDefault("")
        } else {
            trimmed
        }
    val base = pathAndQuery.substringBefore('?').removePrefix("/").let {
        if (it.startsWith("api/v1/")) it.removePrefix("api/v1/") else it
    }
    val allowed =
        base == "media-library/sync" || base.startsWith("media-library/simple/")
    if (!allowed || ".." in base || '\\' in base) return fallback
    val query = pathAndQuery.substringAfter('?', "")
    return if (query.isEmpty()) base else "$base?$query"
}

/** 解析 blocker 字段，兼容纯字符串、对象与 actions 动作数组。 */
internal fun parseMediaBlocker(raw: JSONObject): MediaBlocker? {
    val value = firstPresent(raw, "blocker")
    val topMessage = raw.anyString("blocker_message", "blocker_reason")
    val present =
        (value is String && value.isNotBlank()) ||
            (value is JSONObject && value.length() > 0) ||
            topMessage.isNotBlank()
    if (!present) return null
    val source = value as? JSONObject
    val title = source?.anyString("title").orEmpty()
    val detail = source?.anyString("detail", "description").orEmpty()
    val message =
        when (value) {
                is String -> value.trim()
                is JSONObject ->
                    title.ifBlank {
                        value.anyString("message", "reason", "detail", "description", "code")
                    }
                else -> ""
            }
            .ifBlank { topMessage }
            .ifBlank { "入库过程遇到问题" }
    // 建议文案优先使用后端真实 detail，其次 suggestion/hint 等字段，最后才使用本地兜底。
    val suggestionRaw =
        source?.anyString(
                "detail",
                "description",
                "suggestion",
                "advice",
                "hint",
                "recommendation",
                "solution",
                "recommended_action",
            )
            .orEmpty()
    val suggestion = suggestionRaw.ifBlank { defaultBlockerSuggestion(message) }
    val actionsRaw = source?.opt("actions")
    val hasActions =
        source != null && source.has("actions") && !source.isNull("actions") && actionsRaw != null
    val actions =
        when (actionsRaw) {
            is JSONArray ->
                (0 until actionsRaw.length())
                    .mapNotNull { index ->
                        actionsRaw.optString(index, "").trim().takeIf { it.isNotEmpty() }
                    }
            is String ->
                actionsRaw
                    .split(',', '，', '、', ' ', '\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            else -> emptyList()
        }
    val canRetry: Boolean
    val canCopy: Boolean
    if (hasActions) {
        canRetry = actions.any { it == "retry_organize" }
        canCopy = actions.any { it == "retry_copy" }
    } else {
        canRetry =
            source?.anyBool("can_retry", "canRetry", "retryable")
                ?: raw.anyBool("can_retry", "canRetry")
                ?: true
        canCopy =
            source?.anyBool("can_copy_fallback", "canCopyFallback", "can_copy", "canCopy")
                ?: raw.anyBool("can_copy_fallback", "canCopyFallback", "can_copy", "canCopy")
                ?: true
    }
    val endpoint =
        source?.anyString("retry_endpoint", "retryEndpoint")
            .orEmpty()
            .ifBlank { raw.anyString("retry_endpoint", "retryEndpoint") }
    return MediaBlocker(message, suggestion, canRetry, canCopy, endpoint)
}

/** 根据卡点原因生成直白可执行的建议文案。 */
private fun defaultBlockerSuggestion(message: String): String {
    val text = message.lowercase(Locale.ROOT)
    return when {
        listOf("硬链", "hardlink", "hard link", "跨文件", "cross-device", "exdev", "同一")
            .any { text.contains(it) } ->
            "下载目录与媒体库可能不在同一文件系统，可改用「改用复制模式」重新入库。"
        listOf("权限", "permission", "denied", "eacces").any { text.contains(it) } ->
            "请检查下载目录与媒体库目录权限，确认服务账号可读写后重试。"
        listOf("空间", "space", "enospc").any { text.contains(it) } ->
            "目标磁盘空间不足，请清理空间后重试入库。"
        else -> "可先点击「重试入库」再次尝试；若仍失败，请改用「改用复制模式」。"
    }
}

private val downloadFileRoles =
    setOf(
        "download",
        "downloaded",
        "source",
        "original",
        "before",
        "before_link",
        "pre",
        "input",
        "download_file",
        "downloadfile",
    )

private val libraryFileRoles =
    setOf(
        "library",
        "media",
        "target",
        "organized",
        "after",
        "after_link",
        "output",
        "library_file",
        "libraryfile",
        "hardlink",
        "linked",
        "copy",
    )

/** 解析链接类型标签：硬链接 / 独立文件，兼容后端 common 值。 */
internal fun parseLinkLabel(raw: String): String? {
    val value = raw.trim().lowercase(Locale.ROOT)
    if (value.isEmpty()) return null
    return when {
        value in
            setOf(
                "hardlink",
                "hard_link",
                "hard-link",
                "hard",
                "link",
                "硬链",
                "硬链接",
            ) || value.contains("hard") -> "硬链接"
        value in
            setOf(
                "standalone",
                "standalone_file",
                "copy",
                "copied",
                "independent",
                "independent_file",
                "file",
                "symlink",
                "softlink",
                "separate",
                "独立文件",
                "复制",
                "独立",
            ) || value.contains("copy") || value.contains("standalone") -> "独立文件"
        else -> null
    }
}

/** 解析单个文件对象，兼容字符串路径与完整对象。 */
private fun parseFileInfo(value: Any?, libraryRole: Boolean): MediaFileInfo? {
    if (value == null) return null
    if (value is String) {
        val path = value.trim()
        if (path.isEmpty()) return null
        return MediaFileInfo(
            exists = true,
            sizeText = "",
            path = path,
            linkLabel = if (libraryRole) "独立文件" else null,
        )
    }
    if (value !is JSONObject) return null
    val path =
        value.anyString(
            "path",
            "file_path",
            "filePath",
            "full_path",
            "fullPath",
            "location",
            "name",
            "filename",
        )
    val sizeBytes =
        value.anyLong("size_bytes", "sizeBytes", "bytes", "content_length", "length")
    val sizeDisplay =
        value.anyString("size_display", "sizeDisplay", "size_text", "sizeText")
    val genericSize = value.opt("size")
    val sizeText =
        when {
            sizeDisplay.isNotBlank() -> sizeDisplay
            sizeBytes > 0 -> bytes(sizeBytes)
            genericSize is Number && genericSize.toLong() > 0 -> bytes(genericSize.toLong())
            genericSize is String && genericSize.isNotBlank() -> {
                val raw = genericSize.trim()
                raw.toLongOrNull()?.takeIf { it > 0 }?.let(::bytes) ?: raw
            }
            else -> ""
        }
    val existsFlag = value.anyBool("exists", "present", "available", "is_present")
    val exists = existsFlag ?: (path.isNotBlank() || sizeBytes > 0 || sizeText.isNotBlank())
    val hardlinkFlag = value.anyBool("is_hardlink", "isHardlink", "hardlink")
    val linkLabel =
        when {
            hardlinkFlag == true -> "硬链接"
            hardlinkFlag == false -> if (libraryRole) "独立文件" else null
            else ->
                parseLinkLabel(
                    value.anyString("link_type", "linkType", "type", "kind", "storage_type")
                ) ?: if (libraryRole && exists) "独立文件" else null
        }
    val rawSizeBytes =
        when (val rawSize = value.opt("size_bytes")) {
            is Number -> rawSize.toLong()
            is String -> rawSize.trim().toLongOrNull() ?: 0L
            else -> 0L
        }
    val resolvedSizeBytes = maxOf(sizeBytes, rawSizeBytes).coerceAtLeast(0L)
    val fileCount =
        value.anyLong("file_count", "fileCount", "count", "files_count")
            .toInt()
            .coerceAtLeast(0)
    if (path.isBlank() && !exists && sizeText.isBlank() && value.length() == 0) return null
    return MediaFileInfo(
        exists = exists,
        sizeText = sizeText,
        path = path,
        linkLabel = linkLabel,
        sizeBytes = resolvedSizeBytes,
        fileCount = fileCount,
    )
}

/** 判断 files 对象是否为后端已落地的扁平文件结构。 */
private fun isFlatFilesObject(files: JSONObject): Boolean =
    listOf(
            "has_source_file",
            "source_path",
            "source_size_bytes",
            "source_file_count",
            "has_target_file",
            "target_path",
            "target_remote_path",
            "target_size_bytes",
            "target_file_count",
            "link_type",
        )
        .any { files.has(it) }

/** 解析扁平 files 结构中的下载文件或媒体库文件。 */
private fun parseFlatFileInfo(
    raw: JSONObject,
    files: JSONObject,
    source: Boolean,
): MediaFileInfo? {
    val keys =
        if (source) {
            listOf("has_source_file", "source_path", "source_size_bytes", "source_file_count")
        } else {
            listOf(
                "has_target_file",
                "target_path",
                "target_remote_path",
                "target_size_bytes",
                "target_file_count",
            )
        }
    if (keys.none { files.has(it) }) return null
    val path =
        if (source) {
            files.anyString("source_path", "source_file_path", "sourceFile")
        } else {
            files.anyString("target_path", "target_remote_path", "target_file_path", "library_path")
        }
    val sizeBytes =
        if (source) {
            files.anyLong("source_size_bytes", "source_size")
        } else {
            files.anyLong("target_size_bytes", "target_size")
        }
            .coerceAtLeast(0L)
    val existsKeys =
        if (source) {
            arrayOf("has_source_file", "source_exists")
        } else {
            arrayOf("has_target_file", "target_exists")
        }
    val exists =
        files.anyBool(*existsKeys) ?: (path.isNotBlank() || sizeBytes > 0)
    val sizeDisplay =
        if (source) {
            files.anyString("source_size_display", "source_size_text")
        } else {
            files.anyString("target_size_display", "target_size_text")
        }
    val sizeText =
        when {
            sizeDisplay.isNotBlank() -> sizeDisplay
            sizeBytes > 0 -> bytes(sizeBytes)
            else -> ""
        }
    val fileCount =
        if (source) {
            files.anyLong("source_file_count", "source_count")
        } else {
            files.anyLong("target_file_count", "target_count")
        }
            .toInt()
            .coerceAtLeast(0)
    val linkLabel =
        if (source) {
            null
        } else {
            val hardlinkFlag =
                files.anyBool("is_hardlink", "isHardlink", "hardlink")
                    ?: raw.anyBool("is_hardlink", "isHardlink", "hardlink")
            val linkRaw =
                files
                    .anyString("link_type", "linkType", "storage_type")
                    .ifBlank { raw.anyString("link_type", "linkType", "storage_type") }
            when {
                hardlinkFlag == true -> "硬链接"
                hardlinkFlag == false -> "独立文件"
                linkRaw.isNotBlank() -> parseLinkLabel(linkRaw) ?: if (exists) "独立文件" else null
                else -> if (exists) "独立文件" else null
            }
        }
    return MediaFileInfo(
        exists = exists,
        sizeText = sizeText,
        path = path,
        linkLabel = linkLabel,
        sizeBytes = sizeBytes,
        fileCount = fileCount,
    )
}

/** 解析硬链前（下载）与硬链后（媒体库）文件位置，兼容多种字段结构。 */
internal fun parseMediaFiles(raw: JSONObject): Pair<MediaFileInfo?, MediaFileInfo?> {
    var downloadRaw: Any? =
        firstPresent(
            raw,
            "download_file",
            "downloadFile",
            "download",
            "source_file",
            "sourceFile",
            "before_file",
            "beforeFile",
            "hardlink_before",
            "hardlinkBefore",
            "original_file",
            "originalFile",
            "download_path",
            "downloadPath",
        )
    var libraryRaw: Any? =
        firstPresent(
            raw,
            "library_file",
            "libraryFile",
            "library",
            "target_file",
            "targetFile",
            "after_file",
            "afterFile",
            "hardlink_after",
            "hardlinkAfter",
            "organized_file",
            "organizedFile",
            "media_file",
            "mediaFile",
            "library_path",
            "libraryPath",
        )
    val files =
        firstPresent(
            raw,
            "files",
            "file_locations",
            "fileLocations",
            "locations",
            "paths",
        )
    if (files is JSONObject && isFlatFilesObject(files)) {
        val flatDownload = parseFlatFileInfo(raw, files, source = true)
        val flatLibrary = parseFlatFileInfo(raw, files, source = false)
        if (flatDownload != null || flatLibrary != null) {
            return (flatDownload ?: parseFileInfo(downloadRaw, libraryRole = false)) to
                (flatLibrary ?: parseFileInfo(libraryRaw, libraryRole = true))
        }
    }
    if (files is JSONObject) {
        if (downloadRaw == null) {
            downloadRaw =
                firstPresent(
                    files,
                    "download",
                    "download_file",
                    "downloadFile",
                    "source",
                    "source_file",
                    "sourceFile",
                    "before",
                    "input",
                    "original",
                    "original_file",
                )
        }
        if (libraryRaw == null) {
            libraryRaw =
                firstPresent(
                    files,
                    "library",
                    "library_file",
                    "libraryFile",
                    "target",
                    "target_file",
                    "targetFile",
                    "after",
                    "output",
                    "organized",
                    "organized_file",
                    "media",
                )
        }
        if (downloadRaw == null && libraryRaw == null && files.length() > 0) {
            val role =
                files.anyString("role", "kind", "type", "stage", "location").lowercase(Locale.ROOT)
            when {
                role in libraryFileRoles -> libraryRaw = files
                role in downloadFileRoles -> downloadRaw = files
                files.anyBool("is_hardlink", "isHardlink", "is_library", "isLibrary") == true ->
                    libraryRaw = files
                files.has("path") || files.has("file_path") -> downloadRaw = files
            }
        }
    } else if (files is JSONArray) {
        val entries = (0 until files.length()).mapNotNull { files.optJSONObject(it) }
        val unassigned = mutableListOf<JSONObject>()
        for (entry in entries) {
            val role =
                entry
                    .anyString("role", "kind", "type", "stage", "location", "slot", "label")
                    .lowercase(Locale.ROOT)
            when {
                role in libraryFileRoles ||
                    entry.anyBool("is_library", "isLibrary", "is_target", "isTarget") == true ||
                    entry.has("link_type") ||
                    entry.has("is_hardlink") ->
                    if (libraryRaw == null) libraryRaw = entry else unassigned.add(entry)
                role in downloadFileRoles ||
                    entry.anyBool("is_download", "isDownload", "is_source", "isSource") == true ->
                    if (downloadRaw == null) downloadRaw = entry else unassigned.add(entry)
                else -> unassigned.add(entry)
            }
        }
        for (entry in unassigned) {
            if (downloadRaw == null) downloadRaw = entry
            else if (libraryRaw == null) libraryRaw = entry
        }
    }
    return parseFileInfo(downloadRaw, libraryRole = false) to
        parseFileInfo(libraryRaw, libraryRole = true)
}

/** 归一化缺失元数据项名称，将常见代码转换为直白中文标签。 */
internal fun friendlyMissingAsset(raw: String): String {
    val text = raw.trim()
    if (text.isEmpty()) return ""
    val key = text.lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
    return when {
        key in setOf("nfo", "movie_nfo", "电影_nfo") -> "NFO"
        key in
            setOf(
                "episode_nfo",
                "episodes_nfo",
                "tv_nfo",
                "series_nfo",
            ) || (text.contains("剧") && text.contains("nfo", ignoreCase = true)) -> "剧集 NFO"
        key in setOf("poster", "poster_path", "cover") || text.contains("海报") -> "海报"
        key in setOf("backdrop", "fanart", "background", "backdrop_path") ||
            text.contains("背景") -> "背景图"
        key in setOf("subtitle", "subtitles", "sub", "subs", "ass") ||
            text.contains("字幕") -> "字幕"
        key in setOf("season_nfo", "season_poster", "season_images") -> "季资料"
        key in setOf("logo", "banner", "clearart") -> "图片"
        key in setOf("theme", "theme_music") -> "主题曲"
        else -> text
    }
}

/** 解析元数据缺失列表与整体完整度。 */
internal fun parseMediaMetadata(raw: JSONObject): MediaMetadataStatus {
    val nested =
        firstPresent(raw, "metadata", "metadata_status", "metadataStatus") as? JSONObject
    val sources = listOfNotNull(nested, raw)
    val missing = mutableListOf<String>()
    fun addItems(value: Any?) {
        when (value) {
            is JSONArray -> {
                for (index in 0 until value.length()) {
                    when (val entry = value.opt(index)) {
                        is String -> {
                            val label = friendlyMissingAsset(entry)
                            if (label.isNotBlank()) missing.add(label)
                        }
                        is JSONObject -> {
                            val name =
                                entry.anyString("name", "label", "title", "asset", "key", "type", "code")
                            val label = friendlyMissingAsset(name)
                            if (label.isNotBlank() && entry.anyBool("missing", "is_missing") != false)
                                missing.add(label)
                        }
                    }
                }
            }
            is String -> {
                val label = friendlyMissingAsset(value)
                if (label.isNotBlank()) missing.add(label)
            }
        }
    }
    for (source in sources) {
        for (key in
            listOf(
                "missing_metadata_items",
                "metadata_missing_items",
                "missing_metadata_list",
                "missing_items",
                "missing_assets",
                "missing",
            )) {
            if (source.has(key) && !source.isNull(key)) addItems(source.opt(key))
        }
        for (key in listOf("metadata_missing", "missing_metadata")) {
            if (!source.has(key) || source.isNull(key)) continue
            when (val value = source.opt(key)) {
                is Boolean -> {}
                is JSONArray -> addItems(value)
                is String ->
                    if (
                        value.isNotBlank() &&
                            !value.equals("true", ignoreCase = true) &&
                            !value.equals("false", ignoreCase = true)
                    ) {
                        addItems(value)
                    }
            }
        }
    }
    var explicitComplete: Boolean? = null
    for (source in sources) {
        val value =
            source.anyBool(
                "metadata_complete",
                "metadata_ok",
                "complete",
                "is_complete",
                "metadataComplete",
            )
        if (value != null) {
            explicitComplete = value
            break
        }
    }
    val statusText =
        (
            nested?.anyString("status", "state").orEmpty().ifBlank {
                raw.anyString(
                    "metadata_status",
                    "metadataStatus",
                    "metadata_state",
                    "metadataState",
                )
            }
        ).lowercase(Locale.ROOT)
    val missingCountRaw =
        sources
            .map { it.anyLong("metadata_missing_count", "missing_count", "missing_metadata_count", "missingCount") }
            .firstOrNull { it > 0 }
            ?.toInt() ?: 0
    val flagMissing =
        sources.any {
            it.anyBool(
                "metadata_missing",
                "missing_metadata",
                "metadata_incomplete",
                "metadataMissing",
                "missingMetadata",
            ) == true
        }
    val complete =
        when {
            missing.isNotEmpty() || flagMissing || missingCountRaw > 0 -> false
            explicitComplete != null -> explicitComplete
            statusText in setOf("complete", "ok", "full", "ready") -> true
            statusText in setOf("missing", "incomplete", "partial", "missing_metadata") -> false
            else -> true
        }
    val items = missing.map { it.trim() }.filter { it.isNotBlank() }.distinct()
    val count =
        when {
            items.isNotEmpty() -> items.size
            missingCountRaw > 0 -> missingCountRaw
            !complete -> 1
            else -> 0
        }
    return MediaMetadataStatus(complete, items, count)
}

/** 归一化单集状态代码。 */
internal fun parseEpisodeStatus(raw: String): EpisodeStatus {
    val value = raw.trim().lowercase(Locale.ROOT)
    return when {
        value in setOf("in_library", "in-library", "complete", "completed", "available", "organized", "ok") ||
            value.contains("in_library") -> EpisodeStatus.IN_LIBRARY
        value in
            setOf(
                "missing_nfo",
                "missing_metadata",
                "metadata_missing",
                "missing-meta",
                "nfo_missing",
                "incomplete",
            ) ||
            value.contains("missing_nfo") ||
            value.contains("missing_meta") ||
            value.contains("metadata") -> EpisodeStatus.MISSING_NFO
        value in
            setOf(
                "downloading",
                "downloaded",
                "subscribed",
                "pending",
                "pending_download",
                "queued",
                "transferring",
            ) ||
            value.contains("download") ||
            value.contains("subscrib") -> EpisodeStatus.DOWNLOADING
        else -> EpisodeStatus.MISSING
    }
}

private fun formatEpisodeKey(season: Int, episode: Int): String =
    "S%02dE%02d".format(Locale.ROOT, season, episode)

private fun parseSeasonFromKey(key: String): Int =
    Regex("[Ss](\\d+)[Ee]\\d+").find(key)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0

private fun parseEpisodeFromKey(key: String): Int =
    Regex("[Ss]\\d+[Ee](\\d+)").find(key)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0

/** 提取单集状态，兼容状态对象与布尔标志。 */
private fun episodeStatusOf(raw: JSONObject): EpisodeStatus {
    val value =
        firstPresent(
            raw,
            "status",
            "state",
            "library_status",
            "libraryStatus",
            "episode_status",
            "episodeStatus",
            "status_code",
        )
    val text =
        when (value) {
            is String -> value
            is Number,
            is Boolean -> value.toString()
            is JSONObject ->
                value.anyString("code", "status", "state", "label", "name")
            else -> ""
        }
    val status = when {
        text.isNotBlank() -> parseEpisodeStatus(text)
        raw.anyBool("in_library", "inLibrary", "complete", "exists", "present", "available") == true ->
            EpisodeStatus.IN_LIBRARY
        raw.anyBool("missing_nfo", "missingNfo", "nfo_missing", "missing_metadata", "missingMetadata") ==
            true -> EpisodeStatus.MISSING_NFO
        raw.anyBool("downloading", "downloaded", "subscribed", "pending") == true ->
            EpisodeStatus.DOWNLOADING
        raw.anyBool("has_nfo", "hasNfo") == false -> EpisodeStatus.MISSING_NFO
        else -> EpisodeStatus.MISSING
    }
    return if (status == EpisodeStatus.IN_LIBRARY && raw.anyBool("has_nfo", "hasNfo") == false)
        EpisodeStatus.MISSING_NFO
    else status
}

/** 解析剧集列表，兼容 episodes 数组与按季分组的 seasons[].episodes 结构。 */
private fun parseEpisodeList(source: JSONObject): List<TvEpisode> {
    val containers = mutableListOf<JSONObject>()
    containers.add(source)
    source.optJSONObject("episodes")?.let { containers.add(it) }
    for (key in
        listOf(
            "episode_comparison",
            "episodes_comparison",
            "tv_comparison",
            "comparison",
            "tv",
        )) {
        source.optJSONObject(key)?.let { containers.add(it) }
    }
    val result = mutableListOf<TvEpisode>()
    fun readEpisodes(array: JSONArray, defaultSeason: Int?) {
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val rawKey =
                item.anyString("key", "episode_key", "episodeKey", "code")
            val season =
                item.anyLong("season_number", "season", "seasonNumber")
                    .toInt()
                    .takeIf { it > 0 }
                    ?: defaultSeason
                    ?: parseSeasonFromKey(rawKey)
            val episode =
                item.anyLong("episode_number", "episode", "episodeNumber", "number")
                    .toInt()
                    .takeIf { it > 0 }
                    ?: parseEpisodeFromKey(rawKey)
            if (season <= 0 || episode <= 0) continue
            val key = rawKey.ifBlank { formatEpisodeKey(season, episode) }
            val title = item.anyString("title", "name", "episode_title")
            result.add(TvEpisode(season, episode, key, title, episodeStatusOf(item)))
        }
    }
    for (container in containers) {
        val direct =
            container.optJSONArray("episodes")
                ?: container.optJSONArray("items")
                ?: container.optJSONArray("list")
        if (direct != null && direct.length() > 0) {
            readEpisodes(direct, null)
            if (result.isNotEmpty()) break
        }
        val seasons = container.optJSONArray("seasons")
        if (seasons != null) {
            for (index in 0 until seasons.length()) {
                val seasonObj = seasons.optJSONObject(index) ?: continue
                val seasonNumber =
                    seasonObj
                        .anyLong("season_number", "season", "seasonNumber", "number")
                        .toInt()
                        .takeIf { it > 0 }
                val episodes =
                    seasonObj.optJSONArray("episodes") ?: seasonObj.optJSONArray("items")
                if (episodes != null) readEpisodes(episodes, seasonNumber)
            }
            if (result.isNotEmpty()) break
        }
    }
    return result
        .distinctBy { it.season to it.episode }
        .sortedWith(compareBy<TvEpisode>({ it.season }, { it.episode }))
}

internal fun parseMissingEpisodeKeys(source: JSONObject): List<String> {
    for (key in
        listOf(
            "missing_codes",
            "missing_episode_keys",
            "missing_episodes",
            "missing_episode_list",
        )) {
        val array = source.optJSONArray(key) ?: continue
        val keys = mutableListOf<String>()
        for (index in 0 until array.length()) {
            when (val value = array.opt(index)) {
                is String -> if (value.isNotBlank()) keys.add(value.trim())
                is JSONObject -> {
                    val rawKey = value.anyString("key", "episode_key", "episodeKey", "code")
                    val season = value.anyLong("season_number", "season").toInt()
                    val episode = value.anyLong("episode_number", "episode").toInt()
                    when {
                        rawKey.isNotBlank() -> keys.add(rawKey)
                        season > 0 && episode > 0 -> keys.add(formatEpisodeKey(season, episode))
                    }
                }
                is Number -> keys.add(value.toString())
            }
        }
        if (keys.isNotEmpty()) return keys
    }
    for (nestedKey in
        listOf(
            "episodes",
            "episode_comparison",
            "episodes_comparison",
            "tv_comparison",
            "comparison",
        )) {
        source.optJSONObject(nestedKey)?.let { nested ->
            val keys = parseMissingEpisodeKeys(nested)
            if (keys.isNotEmpty()) return keys
        }
    }
    return emptyList()
}

/** 解析 TMDB 剧集对比：集数列表、已播/已入库汇总与缺失集列表。 */
internal fun parseTvComparison(source: JSONObject): TvComparison {
    val block = source.optJSONObject("episodes")
    val deferred = block?.optBoolean("deferred") == true
    val unavailable = block != null && !block.isNull("tmdb_error") &&
        block.optString("tmdb_error") !in setOf("", "false")
    val episodes = parseEpisodeList(source)
    val countSources =
        listOfNotNull(
            source.optJSONObject("episodes"),
            source.optJSONObject("episode_comparison"),
            source.optJSONObject("episodes_comparison"),
            source.optJSONObject("tv_comparison"),
            source.optJSONObject("comparison"),
            source,
        )
    // 详情中的 0 是有效计数，不能回退到列表的估算值。
    fun firstInt(vararg keys: String): Int? =
        countSources.firstNotNullOfOrNull { obj ->
            keys.firstNotNullOfOrNull { key -> obj.optInt(key, -1).takeIf { it >= 0 } }
        }
    val airedExplicit =
        firstInt(
            "aired_episodes",
            "tmdb_aired_episodes",
            "aired_count",
            "aired_total",
            "total_aired",
            "tmdb_episode_count",
            "tmdb_episodes_count",
            "airedEpisodes",
        )
    val inLibraryExplicit =
        firstInt(
            "in_library_episodes",
            "in_library_count",
            "library_episodes",
            "library_count",
            "inLibraryEpisodes",
        )
    val airedCount = airedExplicit ?: episodes.size
    val computedInLibrary =
        episodes.count {
            it.status == EpisodeStatus.IN_LIBRARY || it.status == EpisodeStatus.MISSING_NFO
        }
    val inLibraryCount = inLibraryExplicit ?: computedInLibrary
    val missingFromList =
        episodes.filter { it.status == EpisodeStatus.MISSING }.map { it.key }
    val explicitMissingKeys = parseMissingEpisodeKeys(source)
    val missingKeys =
        if (explicitMissingKeys.isNotEmpty()) explicitMissingKeys else missingFromList
    val missingCountExplicit =
        firstInt("missing_episodes_count", "missing_episode_count", "missing_count")
    val missingCount = maxOf(missingKeys.size, missingCountExplicit ?: 0)
    val allInLibrary =
        airedCount > 0 && inLibraryCount >= airedCount && missingCount == 0
    return TvComparison(
        episodes = episodes,
        airedCount = airedCount,
        inLibraryCount = inLibraryCount,
        missingKeys = missingKeys,
        missingCount = if (deferred || unavailable) 0 else missingCount,
        allInLibrary = !deferred && !unavailable && allInLibrary,
        deferred = deferred,
        unavailable = unavailable,
        seasons = block?.optJSONArray("seasons")?.let { values ->
            (0 until values.length()).mapNotNull {
                values.optJSONObject(it)?.optInt("season_number")?.takeIf { n -> n in 1..9999 }
            }.distinct().sorted()
        }.orEmpty(),
    )
}

/** 单集格标签：兼容后端 code（如 S01E01）并统一展示为紧凑 E01 形式。 */
internal fun episodeCellLabel(episode: TvEpisode): String {
    val code = episode.key.trim()
    val matched = Regex("(?i)^S\\d+E(\\d+)$").matchEntire(code)
    if (matched != null) {
        val number = matched.groupValues[1].toIntOrNull() ?: episode.episode
        return "E%02d".format(Locale.ROOT, number)
    }
    if (code.isNotBlank() && code.length <= 8 && !code.contains(' ')) return code
    return "E%02d".format(Locale.ROOT, episode.episode)
}

/** 生成剧集对比缺集说明文案。 */
internal fun tvMissingSummary(tv: TvComparison): String =
    when {
        tv.unavailable -> "剧集资料暂不可用，暂不判断缺集"
        tv.deferred -> "选择季后核对已播和缺失剧集"
        tv.missingCount > 0 && tv.missingKeys.isNotEmpty() -> {
            val shown = tv.missingKeys.take(12).joinToString("、")
            val suffix =
                if (tv.missingKeys.size > 12) " 等 ${tv.missingKeys.size} 集" else ""
            "缺 ${tv.missingCount} 集：$shown$suffix"
        }
        tv.missingCount > 0 -> "缺 ${tv.missingCount} 集"
        tv.airedCount == 0 -> "暂无已播剧集"
        tv.inLibraryCount >= tv.airedCount -> "已播剧集全部入库"
        else -> "已入库 ${tv.inLibraryCount} / 已播 ${tv.airedCount} 集"
    }

/** 合并详情响应与嵌套 item/detail/data，兼容多种包裹结构。 */
private fun detailSource(raw: JSONObject): JSONObject {
    val nested =
        listOf("item", "detail", "data", "media")
            .mapNotNull { raw.optJSONObject(it) }
            .firstOrNull()
            ?: return raw
    val merged = JSONObject(nested.toString())
    val keys = raw.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        if (key in setOf("item", "detail", "data", "media")) continue
        if (merged.has(key)) continue
        val value = raw.opt(key)
        if (value != null && value != JSONObject.NULL) merged.put(key, value)
    }
    return merged
}

/** 解析单屏媒体库详情，兼容文件、卡点、元数据与剧集对比的多种字段命名。 */
internal fun parseMediaLibraryDetail(raw: JSONObject): MediaLibraryDetailData {
    val source = detailSource(raw)
    val item = parseMediaLibraryItem(source)
    val sourceLabel = source.anyString("source_label", "sourceLabel")
    val origin = originCode(source).ifBlank { originFromSourceLabel(sourceLabel) }
    val managed = platformManaged(source, origin)
    val originLabel = sourceLabel.ifBlank { mediaOriginDetailLabel(origin, managed) }
    val blocker = parseMediaBlocker(source)
    val actions = source.optJSONObject("actions")
    val metadataObject =
        source.optJSONObject("metadata") ?: source.optJSONObject("metadata_status")
    val base = "media-library/simple/by-tmdb/${item.mediaType}/${item.tmdbId}"
    val retryRaw =
        source
            .anyString("retry_endpoint", "retryEndpoint")
            .ifBlank {
                actions
                    ?.anyString("retry_organize", "retry", "retry_endpoint", "retryEndpoint")
                    .orEmpty()
            }
            .ifBlank { blocker?.retryEndpoint.orEmpty() }
    val scrapeRaw =
        source
            .anyString(
                "scrape_endpoint",
                "scrape_missing_endpoint",
                "scrapeEndpoint",
                "scrapeMissingEndpoint",
            )
            .ifBlank {
                actions
                    ?.anyString("scrape_missing", "scrape", "scrape_endpoint", "scrapeEndpoint")
                    .orEmpty()
            }
            .ifBlank {
                metadataObject
                    ?.anyString("scrape_endpoint", "action_endpoint", "endpoint")
                    .orEmpty()
            }
    val files = parseMediaFiles(source)
    val metadata = parseMediaMetadata(source)
    val tv = if (item.mediaType == "tv") parseTvComparison(source) else null
    val subscriptionObject = source.optJSONObject("subscription")
    val subscriptionId =
        source
            .anyLong("subscription_id", "subscriptionId")
            .takeIf { it > 0 }
            ?: subscriptionObject?.anyLong("id", "subscription_id")?.takeIf { it > 0 }
            ?: 0L
    return MediaLibraryDetailData(
        id = item.id,
        tmdbId = item.tmdbId,
        mediaType = item.mediaType,
        title = item.title,
        year = item.year,
        poster = item.poster,
        servers = item.servers,
        state = item.state,
        origin = origin,
        originLabel = originLabel,
        platformManaged = managed,
        blocker = blocker,
        retryEndpoint = normalizeLibraryEndpoint(retryRaw, "$base/retry-organize"),
        scrapeEndpoint = normalizeLibraryEndpoint(scrapeRaw, "$base/scrape-missing"),
        downloadFile = files.first,
        libraryFile = files.second,
        metadata = metadata,
        tv = tv,
        subscriptionId = subscriptionId,
        missingEpisodes = item.missingEpisodes,
        metadataMissing = item.metadataMissing,
    )
}

/** 兼容外部按 parseMediaDetail 命名调用详情解析。 */
internal fun parseMediaDetail(raw: JSONObject): MediaLibraryDetailData =
    parseMediaLibraryDetail(raw)

/** 兼容外部按 parseMediaSummary 命名调用列表解析。 */
internal fun parseMediaSummary(raw: JSONObject): MediaLibrarySnapshot =
    parseMediaLibrarySnapshot(raw)

/** 四态主徽章颜色。 */
private fun mediaStateColor(tokens: HomeTokens, state: MediaLibraryState): Color =
    when (state) {
        MediaLibraryState.IN_LIBRARY -> tokens.success
        MediaLibraryState.UNORGANIZED -> tokens.warning
        MediaLibraryState.SUBSCRIBED -> tokens.accent
        MediaLibraryState.NOT_SUBSCRIBED -> tokens.textTertiary
    }

/** 副标签颜色：异常类用警示色，来源类用次级文字色。 */
private fun mediaSubBadgeColor(tokens: HomeTokens, badge: String): Color =
    when {
        badge == "整理失败" -> tokens.danger
        badge.startsWith("缺") -> tokens.warning
        else -> tokens.textSecondary
    }

/** 单集状态颜色：绿/黄/蓝/红四色语义。 */
private fun episodeStatusColor(tokens: HomeTokens, status: EpisodeStatus): Color =
    when (status) {
        EpisodeStatus.IN_LIBRARY -> tokens.success
        EpisodeStatus.MISSING_NFO -> tokens.warning
        EpisodeStatus.DOWNLOADING -> tokens.accent
        EpisodeStatus.MISSING -> tokens.danger
    }

/** 详情页大号四态主徽章：沿用主题令牌与胶囊/直角圆角规则。 */
@Composable
private fun MediaHeroStateBadge(state: MediaLibraryState) {
    val tokens = LocalHomeTokens.current
    val color = mediaStateColor(tokens, state)
    val shape = RoundedCornerShape(if (tokens.isLiquid) 999.dp else tokens.controlRadius)
    Row(
        Modifier.clip(shape)
            .background(color.copy(alpha = 0.16f))
            .border(1.dp, color.copy(alpha = 0.5f), shape)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            "${state.emoji} ${state.label}",
            color = color,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

/** 顶部筛选胶囊与卡片网格：极简四态媒体库主页面。 */
@Composable
internal fun MediaLibrarySimple(c: Cinema, refresh: Long) {
    val tokens = LocalHomeTokens.current
    val scope = rememberCoroutineScope()
    var filter by remember { mutableStateOf("all") }
    var page by remember(filter) { mutableIntStateOf(1) }
    var snapshot by remember(filter, page) { mutableStateOf<MediaLibrarySnapshot?>(null) }
    var lastSynced by remember { mutableStateOf(0L) }
    var preserveTime by remember { mutableStateOf(false) }
    var checkOnly by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var syncing by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }

    LaunchedEffect(filter, page, refresh, reload) {
        loading = true
        error = ""
        try {
            val activeFilter = mediaLibraryFilterByKey(filter)
            val response = c.app.read(libraryPagePath(activeFilter, page))
            ensureActive()
            val result = parseMediaLibrarySnapshot(response)
            if (page > 1 && result.items.isEmpty()) {
                page = ((result.total ?: 0) + LIBRARY_PAGE_SIZE - 1).div(LIBRARY_PAGE_SIZE).coerceIn(1, page - 1)
                return@LaunchedEffect
            }
            snapshot = result
            if (!syncing && !preserveTime && result.lastSyncedAt > 0) lastSynced = result.lastSyncedAt
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isActive) error = e.friendly()
        } finally {
            if (isActive) loading = false
        }
    }

    fun syncLibrary() {
        if (syncing) return
        syncing = true
        message = ""
        scope.launch {
            try {
                val outcome = synchronizeLibrary(
                    read = { c.app.read("media-library/sync/status") },
                    submit = { c.app.write("media-library/sync", JSONObject(), "POST") },
                    report = { message = it },
                    checkOnly = checkOnly,
                )
                ensureActive()
                checkOnly = outcome.uncertain
                preserveTime = !outcome.complete
                message = outcome.text
                c.notice(message)
                reload++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.friendly()
                c.notice(message)
            } finally {
                syncing = false
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // 顶部栏：标题 + 上次同步时间 + 同步按钮，同步中禁用避免重复触发。
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "媒体库",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                val last = lastSynced
                Text(
                    if (last > 0) "上次同步 ${stamp(last)}" else "尚未同步",
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = HomeMonoFont
                        ),
                    color = tokens.textTertiary,
                )
            }
            val shape = RoundedCornerShape(tokens.controlRadius)
            Button(
                onClick = { syncLibrary() },
                enabled = !syncing,
                shape = shape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = tokens.accent,
                        contentColor = tokens.textOnAccent,
                        disabledContainerColor = tokens.bgTrack,
                        disabledContentColor = tokens.textTertiary,
                    ),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = 12.dp,
                    vertical = 8.dp,
                ),
            ) {
                if (syncing) {
                    CircularProgressIndicator(
                        Modifier.size(16.dp),
                        color = tokens.textOnAccent,
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp))
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    if (syncing) "同步中…" else if (checkOnly) "核对状态" else "同步",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        // 横向筛选胶囊：切换时重新请求后端，并在本地做兼容过滤。
        Chips(
            choices = mediaLibraryFilters.map { it.key to it.label },
            selected = filter,
            onSelect = {
                if (filter != it) {
                    filter = it
                    message = ""
                }
            },
        )
        if (message.isNotBlank()) {
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textSecondary,
            )
        }
        when {
            error.isNotBlank() -> {
                HomeCard(accentBarColor = tokens.danger) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.ErrorOutline, null, tint = tokens.danger)
                        Text(
                            "媒体库读取失败",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = tokens.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Detail(error, true)
                    Button(
                        onClick = { reload++ },
                        shape = RoundedCornerShape(tokens.controlRadius),
                    ) {
                        Text("重试")
                    }
                }
            }
            snapshot == null -> {
                HomeCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            Modifier.size(20.dp),
                            color = tokens.accent,
                            strokeWidth = 2.dp,
                        )
                        Text(
                            "正在读取媒体库…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.textSecondary,
                        )
                    }
                }
            }
            else -> {
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                val listing = snapshot ?: return@Column
                val items = if (listing.total != null) listing.items else filterMediaLibraryItems(listing.items, filter)
                if (items.isEmpty()) {
                    HomeCard(accentBarColor = tokens.border) {
                        Text(
                            if (filter == "all") "媒体库暂无内容" else "当前筛选暂无内容",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.textPrimary,
                        )
                        Detail(
                            if (filter == "all") "可点击右上角「同步」刷新媒体库状态。"
                            else "切换其他筛选，或点击「同步」刷新媒体库状态。"
                        )
                    }
                } else {
                    // 2 列清爽海报卡片网格：按行分块保证两侧卡片等高对齐。
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items.chunked(2).forEach { line ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                line.forEach { item ->
                                    MediaLibraryCard(
                                        c = c,
                                        item = item,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            if (item.tmdbId > 0) {
                                                c.open(
                                                    MoviePage(
                                                        "媒体库详情",
                                                        item.tmdbId,
                                                        item.mediaType,
                                                        title = item.title,
                                                    )
                                                )
                                            } else {
                                                // 缺少 tmdb_id 时平滑降级到原有作品详情页。
                                                c.open(
                                                    MoviePage(
                                                        "作品详情",
                                                        0L,
                                                        item.mediaType,
                                                        title = item.title,
                                                    )
                                                )
                                            }
                                        },
                                    )
                                }
                                if (line.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
                Pager(page, listing.hasMore(page)) { next ->
                    if (!loading) page = next
                }
            }
        }
    }
}

/** 媒体库 2 列海报卡片：海报、片名、年份类型、主状态与最多 1 个副标签。 */
@Composable
private fun MediaLibraryCard(
    c: Cinema,
    item: MediaLibraryItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val stateColor = mediaStateColor(tokens, item.state)
    HomeCard(modifier = modifier, accentBarColor = stateColor, onClick = onClick) {
        Artwork(
            c.app,
            item.poster,
            Modifier.fillMaxWidth().aspectRatio(2f / 3f),
        )
        Text(
            item.title,
            color = tokens.textPrimary,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val typeLabel = if (item.mediaType == "tv") "剧集" else "电影"
        Text(
            listOf(item.year.ifBlank { "未知年份" }, typeLabel).joinToString(" · "),
            color = tokens.textSecondary,
            style =
                MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            HomeBadge(
                text = "${item.state.emoji} ${item.state.label}",
                color = stateColor,
                mono = true,
            )
            item.subBadge?.let { badge ->
                HomeBadge(
                    text = badge,
                    color = mediaSubBadgeColor(tokens, badge),
                    mono = true,
                )
            }
        }
    }
}

/** 媒体库单屏详情页：Hero、卡点、文件位置、元数据与剧集对比全部在一页展示。 */
@Composable
internal fun MediaLibraryDetail(c: Cinema, p: MoviePage, refresh: Long) {
    val tokens = LocalHomeTokens.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var detail by remember(p.id, p.type) { mutableStateOf<MediaLibraryDetailData?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var busyAction by remember { mutableStateOf("") }
    var actionMessage by remember { mutableStateOf("") }
    var actionFailed by remember { mutableStateOf(false) }
    val fallback = MoviePage("作品详情", p.id, p.type, title = p.title)
    val shape = RoundedCornerShape(tokens.controlRadius)

    fun copyPath(path: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("path", path))
        Toast.makeText(context, "已复制路径", Toast.LENGTH_SHORT).show()
    }

    LaunchedEffect(p.id, p.type, refresh, reload) {
        if (p.id <= 0) {
            c.replace(fallback)
            return@LaunchedEffect
        }
        loading = true
        if (detail == null) error = ""
        try {
            val path = "media-library/simple/by-tmdb/${p.type}/${p.id}"
            val response = c.app.read(if (p.type == "tv") "$path?episode_mode=summary" else path)
            ensureActive()
            detail = parseMediaLibraryDetail(response)
            error = ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is Fault && e.status == 404) {
                // 详情接口 404 时平滑降级到原有作品详情页，不崩溃不卡死。
                c.replace(fallback)
                return@LaunchedEffect
            }
            error = e.friendly()
        } finally {
            loading = false
        }
    }

    fun runAction(
        actionKey: String,
        endpoint: String,
        body: JSONObject,
        successText: String,
    ) {
        if (busyAction.isNotEmpty()) return
        busyAction = actionKey
        actionMessage = ""
        actionFailed = false
        scope.launch {
            try {
                val response = c.app.write(endpoint, body, "POST")
                val errorText =
                    if (response.has("error") && !response.isNull("error"))
                        response.optString("error")
                    else ""
                val ok =
                    response.optBoolean("success", true) &&
                        errorText.isBlank() &&
                        !response.optBoolean("failed", false)
                val feedback =
                    (if (response.has("message")) response.optString("message") else "")
                        .trim()
                        .ifBlank { if (ok) successText else "操作未完成，请稍后重试" }
                actionMessage = feedback
                actionFailed = !ok
                c.notice(feedback)
                if (ok) reload++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                actionFailed = true
                actionMessage = e.friendly()
                c.notice(actionMessage)
            } finally {
                busyAction = ""
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        val data = detail
        if (data == null) {
            when {
                error.isNotBlank() ->
                    HomeCard(accentBarColor = tokens.danger) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.ErrorOutline, null, tint = tokens.danger)
                            Text(
                                "媒体库详情读取失败",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = tokens.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Detail(error, true)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { reload++ },
                                shape = shape,
                            ) {
                                Text("重试")
                            }
                            OutlinedButton(
                                onClick = { c.replace(fallback) },
                                shape = shape,
                            ) {
                                Text("查看作品详情")
                            }
                        }
                    }
                loading ->
                    HomeCard {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(
                                Modifier.size(20.dp),
                                color = tokens.accent,
                                strokeWidth = 2.dp,
                            )
                            Text(
                                "正在读取媒体库详情…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.textSecondary,
                            )
                        }
                    }
            }
            return@Column
        }

        if (error.isNotBlank()) {
            FailureLine(error + " · 上次记录") { reload++ }
        }

        // 顶部 Hero：海报、片名、年份、媒体服务器来源、大号四态徽章与操作按钮。
        MediaHeroHeader(
            app = c.app,
            posterPath = data.poster,
            title = data.title,
            subtitle =
                listOf(data.year, if (data.mediaType == "tv") "剧集" else "电影")
                    .filter { it.isNotBlank() }
                    .joinToString(" · "),
            meta = data.servers.joinToString(" · "),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MediaHeroStateBadge(data.state)
                HomeBadge(
                    text = data.originLabel,
                    color = tokens.accent,
                    mono = true,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        actionMessage = ""
                        actionFailed = false
                        reload++
                    },
                    enabled = !loading && busyAction.isEmpty(),
                    shape = shape,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 12.dp,
                        vertical = 6.dp,
                    ),
                ) {
                    Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("刷新", style = MaterialTheme.typography.labelMedium)
                }
                Button(
                    onClick = {
                        c.open(
                            MoviePage(
                                "订阅设置",
                                p.id,
                                p.type,
                                subscription = data.subscriptionId,
                                title = data.title,
                            )
                        )
                    },
                    enabled = c.subscribe,
                    shape = shape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = tokens.accent,
                            contentColor = tokens.textOnAccent,
                        ),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 12.dp,
                        vertical = 6.dp,
                    ),
                ) {
                    Text(
                        "订阅设置",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        if (actionMessage.isNotBlank()) {
            Text(
                actionMessage,
                style = MaterialTheme.typography.bodySmall,
                color = if (actionFailed) tokens.danger else tokens.success,
            )
        }

        // 卡点报错卡片：仅存在 blocker 时展示，提供重试入库与改用复制模式。
        data.blocker?.let { blocker ->
            HomeCard(accentBarColor = tokens.danger) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.ErrorOutline, null, tint = tokens.danger)
                    Text(
                        "入库卡点",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tokens.danger,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    blocker.message,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.textPrimary,
                )
                if (blocker.suggestion.isNotBlank()) {
                    Text(
                        blocker.suggestion,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val busy = busyAction.isNotEmpty()
                    Button(
                        onClick = {
                            runAction(
                                "retry",
                                data.retryEndpoint,
                                buildRetryOrganizeBody("hardlink"),
                                "已提交重试入库，正在刷新详情",
                            )
                        },
                        enabled = !busy && blocker.canRetry,
                        shape = shape,
                    ) {
                        if (busyAction == "retry") {
                            CircularProgressIndicator(
                                Modifier.size(16.dp),
                                color = tokens.textOnAccent,
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                        Text("重试入库")
                    }
                    OutlinedButton(
                        onClick = {
                            runAction(
                                "copy",
                                data.retryEndpoint,
                                buildRetryOrganizeBody("copy"),
                                "已提交复制模式入库，正在刷新详情",
                            )
                        },
                        enabled = !busy && blocker.canCopyFallback,
                        shape = shape,
                    ) {
                        if (busyAction == "copy") {
                            CircularProgressIndicator(
                                Modifier.size(16.dp),
                                color = tokens.accent,
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                        Text("改用复制模式")
                    }
                }
            }
        }

        // 卡片 1：入库与文件位置。
        HomeCard(accentBarColor = tokens.accent) {
            Section("入库与文件位置")
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "是否平台入库",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary,
                )
                HomeBadge(
                    text = if (data.platformManaged) "是" else "否",
                    color = if (data.platformManaged) tokens.success else tokens.textTertiary,
                    mono = true,
                )
            }
            MediaFileBlock(
                title = "硬链前（下载文件）",
                file = data.downloadFile,
                showLink = false,
                onCopy = ::copyPath,
            )
            MediaFileBlock(
                title = "硬链后（媒体库文件）",
                file = data.libraryFile,
                showLink = true,
                onCopy = ::copyPath,
            )
        }

        // 卡片 2：元数据状态与一键补刮削缺失项。
        HomeCard(
            accentBarColor =
                if (data.metadata.complete) tokens.success else tokens.warning
        ) {
            Section("元数据状态")
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "整体状态",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary,
                )
                HomeBadge(
                    text =
                        if (data.metadata.complete) "完整"
                        else "缺 ${data.metadata.missingCount.coerceAtLeast(1)} 项",
                    color =
                        if (data.metadata.complete) tokens.success else tokens.warning,
                    mono = true,
                )
            }
            if (data.metadata.missingItems.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    data.metadata.missingItems.forEach { item ->
                        HomeBadge(text = item, color = tokens.warning)
                    }
                }
            }
            val canScrape =
                !data.metadata.complete || data.metadata.missingItems.isNotEmpty()
            Button(
                onClick = {
                    runAction(
                        "scrape",
                        data.scrapeEndpoint,
                        JSONObject(),
                        "已提交补刮削缺失项，正在刷新详情",
                    )
                },
                enabled = canScrape && busyAction.isEmpty(),
                modifier = Modifier.fillMaxWidth(),
                shape = shape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = tokens.accent,
                        contentColor = tokens.textOnAccent,
                    ),
            ) {
                if (busyAction == "scrape") {
                    CircularProgressIndicator(
                        Modifier.size(16.dp),
                        color = tokens.textOnAccent,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    if (busyAction == "scrape") "正在提交补刮削…" else "一键补刮削缺失项",
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // 卡片 3：剧集专属 TMDB 剧集对比与缺失剧集补订入口。
        if (data.mediaType == "tv" && data.tv != null) {
            val tv = data.tv
            if (!tv.deferred) {
                LibraryEpisodes(c, p, data, tv)
            } else {
                var selected by remember(p.id, tv.seasons) { mutableIntStateOf(0) }
                HomeCard {
                    Section("TMDB 剧集对比")
                    Detail("已入库 ${tv.inLibraryCount} 集 · " + tvMissingSummary(tv))
                    if (tv.seasons.isNotEmpty()) {
                        HomeSectionTabs(
                            items = listOf(0) + tv.seasons,
                            selected = selected,
                            label = { if (it == 0) "季目录" else "第 $it 季" },
                            onSelect = { selected = it },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                if (selected > 0) {
                    val season = selected
                    val url = "media-library/simple/by-tmdb/tv/${p.id}?season=$season"
                    Remote(c.app, url, refresh to reload, clearOnError = true) { result ->
                        if (result.optLong("tmdb_id") == p.id && result.optInt("season") == season &&
                            result.optString("media_type") == "tv") {
                            LibraryEpisodes(c, p, data, parseTvComparison(result))
                        } else Detail("本季资料无法核实，请刷新后重试", true)
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryEpisodes(c: Cinema, p: MoviePage, data: MediaLibraryDetailData, tv: TvComparison) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.controlRadius)
    HomeCard(
        accentBarColor = if (tv.allInLibrary) tokens.success else tokens.warning
    ) {
        Section("TMDB 剧集对比")
        if (!tv.unavailable) Text(
            "已入库 ${tv.inLibraryCount} / TMDB 已播出 ${tv.airedCount} 集",
            style =
                MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = HomeMonoFont
                ),
            fontWeight = FontWeight.Bold,
            color = tokens.textPrimary,
        )
        Text(
            tvMissingSummary(tv),
            style = MaterialTheme.typography.bodySmall,
            color = if (tv.allInLibrary) tokens.success else tokens.warning,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            EpisodeStatus.entries.forEach { status ->
                HomeBadge(
                    text = "${status.emoji} ${status.label}",
                    color = episodeStatusColor(tokens, status),
                    mono = true,
                )
            }
        }
        if (tv.episodes.isNotEmpty()) {
            tv.episodes
                .groupBy { it.season }
                .toSortedMap()
                .forEach { (season, episodes) ->
                    Text(
                        "第 $season 季",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.textSecondary,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        episodes
                            .sortedBy { it.episode }
                            .chunked(6)
                            .forEach { line ->
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    line.forEach { episode ->
                                        val color =
                                            episodeStatusColor(tokens, episode.status)
                                        val cellShape =
                                            RoundedCornerShape(tokens.controlRadius)
                                        Box(
                                            Modifier.weight(1f)
                                                .heightIn(min = 34.dp)
                                                .clip(cellShape)
                                                .background(color.copy(alpha = 0.16f))
                                                .border(
                                                    1.dp,
                                                    color.copy(alpha = 0.5f),
                                                    cellShape,
                                                )
                                                .padding(vertical = 4.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                episodeCellLabel(episode),
                                                color = color,
                                                style =
                                                    MaterialTheme.typography.labelSmall
                                                        .copy(
                                                            fontFamily = HomeMonoFont,
                                                            fontWeight = FontWeight.Bold,
                                                        ),
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                    repeat(6 - line.size) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                    }
                }
        } else {
            Detail("暂无剧集对比明细")
        }
        if (tv.missingCount > 0) {
            Button(
                onClick = {
                    c.open(
                        MoviePage(
                            "订阅设置",
                            p.id,
                            p.type,
                            subscription = data.subscriptionId,
                            title = data.title,
                        )
                    )
                },
                enabled = c.subscribe,
                modifier = Modifier.fillMaxWidth(),
                shape = shape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = tokens.accent,
                        contentColor = tokens.textOnAccent,
                    ),
            ) {
                Text("一键补订缺失剧集", fontWeight = FontWeight.Bold)
            }
            if (!c.subscribe) {
                Detail("当前账号需要订阅控制权限才能补订缺失剧集。")
            }
        }
    }
}

/** 文件位置展示块：有/无、大小、链接类型与可点击复制的路径文本。 */
@Composable
private fun MediaFileBlock(
    title: String,
    file: MediaFileInfo?,
    showLink: Boolean,
    onCopy: (String) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                title,
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = tokens.textPrimary,
            )
            val exists = file?.exists == true
            HomeBadge(
                text = if (exists) "有" else "无",
                color = if (exists) tokens.success else tokens.textTertiary,
                mono = true,
            )
        }
        if (file != null && file.exists) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (showLink && file.linkLabel != null) {
                    HomeBadge(
                        text = file.linkLabel,
                        color =
                            if (file.linkLabel == "硬链接" || file.linkLabel == "硬链") tokens.accent
                            else tokens.purple,
                        mono = true,
                    )
                }
                val metaText =
                    listOf(
                            file.sizeText.ifBlank { "大小未知" },
                            if (file.fileCount > 0) "${file.fileCount} 个文件" else "",
                        )
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                Text(
                    metaText,
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = HomeMonoFont
                        ),
                    color = tokens.textSecondary,
                )
            }
            if (file.path.isNotBlank()) {
                Text(
                    file.path,
                    Modifier.fillMaxWidth().clickable { onCopy(file.path) },
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = HomeMonoFont
                        ),
                    color = tokens.textSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "点击路径复制",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textTertiary,
                )
            }
        } else if (file != null && file.path.isNotBlank()) {
            // 文件不存在但后端仍返回了配置路径时保留只读展示，便于核对。
            Text(
                file.path,
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        fontFamily = HomeMonoFont
                    ),
                color = tokens.textTertiary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
