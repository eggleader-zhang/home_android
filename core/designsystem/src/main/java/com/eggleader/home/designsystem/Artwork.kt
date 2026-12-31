package com.eggleader.home.designsystem

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.util.LruCache
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.eggleader.home.domain.Family
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*
import okhttp3.*

/** 解析后的海报来源：只允许 TMDB 相对路径、音乐封面与家庭服务同源代理图片。 */
internal sealed interface ArtworkSource {
    val path: String

    /** TMDB 相对海报路径，例如 `/abc.jpg`。 */
    data class Tmdb(override val path: String) : ArtworkSource

    /** 音乐服务同源封面，例如 `/api/v1/music/servers/1/covers/2`。 */
    data class MusicCover(override val path: String) : ArtworkSource

    /** 家庭服务同源代理图片，认证与来源限制由家庭客户端负责。 */
    data class FamilyProxy(override val path: String) : ArtworkSource
}

private val TMDB_PATH = Regex("/[a-zA-Z0-9_-]{1,160}\\.(?:jpg|png|webp)")
private val TMDB_ABSOLUTE =
    Regex(
        "^https://image\\.tmdb\\.org/t/p/[A-Za-z0-9_]+(/[a-zA-Z0-9_-]{1,160}\\.(?:jpg|png|webp))$"
    )
private val MUSIC_COVER = Regex("/api/v1/music/servers/[0-9]+/covers/[0-9]+")

// 只放行明确列出的同源图片前缀，且路径中不允许查询串之外的特殊字符。
private val FAMILY_PROXY =
    Regex(
        "^/api/v1/(?:media-library|media-discovery|emby|plex|images)/" +
            "[A-Za-z0-9._~/-]+(?:\\?[A-Za-z0-9._~=&/+;-]*)?$"
    )

/**
 * 把服务端返回的图片字段归一为安全的加载来源。
 *
 * 安全约束：
 * - 支持 `https://image.tmdb.org/t/p/` 绝对地址并提取相对路径；
 * - 家庭代理图片必须位于允许前缀下，禁止 `..`、反斜杠、编码字符、片段与重复斜杠；
 * - 其他外站绝对地址一律拒绝，避免把客户端变成任意 URL 的图片代理。
 */
internal fun resolveArtworkSource(raw: String): ArtworkSource? {
    val input = raw.trim()
    if (input.isEmpty() || input.length > 2048) return null
    if (input.any { it.isWhitespace() || it.isISOControl() }) return null
    // 百分号编码可能绕过明文路径检查，因此统一拒绝编码字符。
    if ('\\' in input || '%' in input || '#' in input || ".." in input) return null
    val path =
        when {
            input.startsWith("https://image.tmdb.org/") -> {
                val match = TMDB_ABSOLUTE.matchEntire(input) ?: return null
                match.groupValues[1]
            }
            input.startsWith("http://", ignoreCase = true) ||
                input.startsWith("https://", ignoreCase = true) ||
                input.startsWith("//") -> return null
            else -> input
        }
    if (".." in path || '\\' in path || '%' in path || '#' in path) return null
    return when {
        TMDB_PATH.matches(path) -> ArtworkSource.Tmdb(path)
        MUSIC_COVER.matches(path) -> ArtworkSource.MusicCover(path)
        FAMILY_PROXY.matches(path) && safeProxyPath(path) -> ArtworkSource.FamilyProxy(path)
        else -> null
    }
}

/** 逐段检查同源代理路径，拒绝空段、`.`、`..` 与重复斜杠。 */
private fun safeProxyPath(path: String): Boolean {
    val bare = path.substringBefore('?')
    if ("//" in bare) return false
    val rest = bare.removePrefix("/api/v1/")
    val segments = rest.split('/')
    return segments.isNotEmpty() && segments.all { it.isNotEmpty() && it != "." && it != ".." }
}

/** 按 2 的幂采样，让长边不超过 768 像素。部分系统的 inSampleSize 初始值为 0。 */
internal fun artworkSampleSize(width: Int, height: Int): Int? {
    if (width !in 1..8192 || height !in 1..8192) return null
    val longest = maxOf(width, height)
    var sample = 1
    while (longest > 768 * sample) sample *= 2
    return sample
}

/** 在线图片和离线封面共用解码逻辑，调用方在后台线程执行。 */
fun decodeArtworkThumbnail(data: ByteArray): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    options.inSampleSize = artworkSampleSize(options.outWidth, options.outHeight) ?: return null
    options.inJustDecodeBounds = false
    return BitmapFactory.decodeByteArray(data, 0, data.size, options)
}

object ArtCache {
    private const val MAX = 256L * 1024 * 1024
    private val pool =
        object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
        }
    private val requests = Array(16) { Mutex() }
    private val gate = Any()
    private var epoch = 0L
    private val posters =
        OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false)
            .callTimeout(9, TimeUnit.SECONDS)
            .build()

    private fun folder(context: Context) = File(context.cacheDir, "thumbnails")

    fun clear(context: Context) =
        synchronized(gate) {
            epoch++
            pool.evictAll()
            folder(context).deleteRecursively()
        }

    suspend fun image(context: Context, family: Family, path: String, version: String): Bitmap? =
        withContext(Dispatchers.IO) {
            val source = resolveArtworkSource(path) ?: return@withContext null
            // 使用归一后的路径作为缓存键，让 TMDB 绝对地址与相对路径共享缓存。
            val key =
                MessageDigest.getInstance("SHA-256")
                    .digest((family.partition + source.path + "|" + version).toByteArray())
                    .joinToString("") { "%02x".format(it) }
            val generation = synchronized(gate) { epoch }
            requests[key.first().digitToInt(16)].withLock {
                pool.get(key)?.let {
                    return@withLock it
                }
                val dir = folder(context)
                val dst = File(dir, key)
                val now = System.currentTimeMillis()
                val data =
                    if (
                        dst.isFile &&
                            dst.length() in 1..4194304 &&
                            now - dst.lastModified() < 6 * 3600000L
                    ) {
                        dst.readBytes().also { dst.setLastModified(now) }
                    } else {
                        val url =
                            when (source) {
                                is ArtworkSource.Tmdb ->
                                    "https://image.tmdb.org/t/p/w342" + source.path
                                else -> family.origin + source.path
                            }
                        // TMDB 走匿名客户端；音乐封面与家庭同源代理图片走家庭客户端，
                        // 由该客户端统一限制目标路径与携带会话状态。
                        val client =
                            when (source) {
                                is ArtworkSource.Tmdb -> posters
                                else -> family.audio
                            }
                        client.newCall(Request.Builder().url(url).build()).execute().use { reply ->
                            val body = reply.body ?: return@withLock null
                            if (
                                !reply.isSuccessful ||
                                    body.contentType()?.type != "image" ||
                                    body.contentLength() > 4194304 ||
                                    body.source().request(4194305)
                            )
                                return@withLock null
                            body.bytes()
                        }
                    }
                val bitmap = decodeArtworkThumbnail(data) ?: return@withLock null
                ensureActive()
                synchronized(gate) {
                    if (generation == epoch) {
                        pool.put(key, bitmap)
                        dir.mkdirs()
                        if (!dst.exists() || now - dst.lastModified() >= 6 * 3600000L) {
                            val tmp = File.createTempFile("art-", ".tmp", dir)
                            try {
                                tmp.writeBytes(data)
                                tmp.renameTo(dst)
                            } finally {
                                tmp.delete()
                            }
                            val all = dir.listFiles().orEmpty().sortedBy { it.lastModified() }
                            var total = all.sumOf { it.length() }
                            for (file in all) {
                                if (total <= MAX) break
                                val n = file.length()
                                if (file.delete()) total -= n
                            }
                        }
                    }
                }
                bitmap
            }
        }
}

@Composable
fun Artwork(
    family: Family,
    path: String,
    modifier: Modifier = Modifier,
    version: String = "",
    color: ((Int) -> Unit)? = null,
) {
    val app = LocalContext.current.applicationContext
    val tokens = LocalHomeTokens.current
    val image by
        produceState<Bitmap?>(null, family, path, version) {
            value = null
            try {
                value = ArtCache.image(app, family, path, version)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
    LaunchedEffect(image) {
        image?.let { b -> color?.invoke(b.getPixel(b.width / 2, b.height / 2)) }
    }
    val shape = RoundedCornerShape(tokens.controlRadius)
    Box(
        modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(tokens.bgInner, tokens.bgCard, tokens.bgActive)
                )
            )
            .border(1.dp, tokens.borderLight, shape),
        contentAlignment = Alignment.Center,
    ) {
        val b = image
        if (b != null) {
            Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            // 无图占位：斜向细线 + 柔光圆 + 精致图标，暗色主题下不再单调。
            Canvas(Modifier.matchParentSize()) {
                val line = tokens.accent.copy(alpha = if (tokens.isDark) 0.09f else 0.12f)
                val step = 12.dp.toPx()
                var x = -size.height
                while (x < size.width) {
                    drawLine(
                        line,
                        Offset(x, size.height),
                        Offset(x + size.height, 0f),
                        strokeWidth = 1.dp.toPx(),
                    )
                    x += step
                }
                drawCircle(
                    tokens.accent.copy(alpha = if (tokens.isDark) 0.12f else 0.16f),
                    radius = size.minDimension * 0.30f,
                    center = center,
                )
            }
            Icon(
                if (path.contains("covers")) Icons.Rounded.MusicNote else Icons.Rounded.Theaters,
                null,
                Modifier.size(26.dp),
                tint = tokens.accent.copy(alpha = 0.88f),
            )
        }
    }
}

@Composable
fun PreloadArtwork(family: Family, paths: List<String>) {
    val app = LocalContext.current.applicationContext
    LaunchedEffect(family, paths) {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        if (
            cm.isActiveNetworkMetered ||
                cm.restrictBackgroundStatus !=
                    ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED
        )
            return@LaunchedEffect
        paths.distinct().take(4).forEach {
            try {
                ArtCache.image(app, family, it, "")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
    }
}
