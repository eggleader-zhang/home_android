package com.eggleader.home.designsystem

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.util.LruCache
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
            val poster = path.matches(Regex("/[a-zA-Z0-9_-]{1,160}[.](jpg|png|webp)"))
            val cover = path.matches(Regex("/api/v1/music/servers/[0-9]+/covers/[0-9]+"))
            if (!poster && !cover) return@withContext null
            val key =
                MessageDigest.getInstance("SHA-256")
                    .digest((family.partition + path + "|" + version).toByteArray())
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
                            if (poster) "https://image.tmdb.org/t/p/w342$path"
                            else family.origin + path
                        val client = if (poster) posters else family.audio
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
                val meta = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, meta)
                if (meta.outHeight !in 1..8192 || meta.outWidth !in 1..8192) return@withLock null
                val opts =
                    BitmapFactory.Options().apply {
                        while (
                            maxOf(meta.outWidth, meta.outHeight) / inSampleSize > 768
                        ) inSampleSize *= 2
                    }
                val bitmap =
                    BitmapFactory.decodeByteArray(data, 0, data.size, opts) ?: return@withLock null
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
    Box(
        modifier
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val b = image
        if (b != null)
            Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else
            Icon(
                if (path.contains("covers")) Icons.Rounded.MusicNote else Icons.Rounded.Theaters,
                null,
                Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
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
