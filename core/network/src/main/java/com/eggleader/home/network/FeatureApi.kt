package com.eggleader.home.network

import com.eggleader.home.model.*
import java.io.IOException
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

class FeatureApi
internal constructor(
    private val transport: Transport,
    private val authorize: suspend () -> String,
) {
    private val readRoots =
        listOf(
            "media-discovery/",
            "media-library/items",
            "media-workflows/runs",
            "mobile/media/",
            "mobile/download-targets",
            "mobile/downloads/",
            "mobile/calendar",
            "mobile/playback/",
            "mobile/music/",
            "music/servers",
            "mobile/ai/",
            "mobile/reports",
            "mobile/report-settings",
            "home-hub/usage/overview",
        )
    private val mutations =
        Regex(
            "mobile/(playback/(sessions|history(/[a-f0-9]{64})?|progress/[a-f0-9]{48})|media/(download-preflight|subscriptions/[0-9]+/reminders)|music/[A-Za-z0-9_/-]+|report-settings)"
        )
    private val commands =
        Regex(
            "mobile/(media/(subscriptions(/[0-9]+(/scan)?)?|resources/[0-9]+/download)|downloads/[0-9]+/actions)"
        )

    suspend fun read(path: String): JSONObject {
        require(
            readRoots.any { path.startsWith(it) } &&
                path.substringBefore('?').matches(Regex("[a-zA-Z0-9_/-]+")) &&
                '#' !in path
        )
        return when (val v = transport.read(path, authorize())) {
            is JSONArray -> JSONObject().put("items", v)
            is JSONObject -> v
            else -> throw Fault(0, "无法解析返回的数据")
        }
    }

    suspend fun write(path: String, body: JSONObject, verb: String): JSONObject {
        require(mutations.matches(path) && verb in setOf("PUT", "POST", "DELETE", "PATCH"))
        if (path == "mobile/report-settings") require(verb == "PUT")
        val playlist = path.matches(Regex("mobile/music/playlists/[a-f0-9]{32}"))
        require(verb != "PATCH" || playlist)
        val revision = if (playlist) body.getLong("revision") else null
        val headers = if (revision != null) mapOf("If-Match" to "\"$revision\"") else emptyMap()
        val data = if (playlist) JSONObject(body.toString()).apply { remove("revision") } else body
        return transport.mutate(path, authorize(), verb, data, headers) as? JSONObject
            ?: JSONObject()
    }

    suspend fun command(key: String, path: String, body: JSONObject, verb: String): JSONObject {
        require(commands.matches(path) && verb in setOf("POST", "PUT"))
        return SyncApi(transport, authorize).submit(key, path, verb, body)
    }

    val video: OkHttpClient by lazy {
        transport.anonymous
            .newBuilder()
            .callTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
            .addInterceptor { chain ->
                val req = chain.request()
                if (
                    req.method !in setOf("GET", "HEAD") ||
                        !req.url.toString().startsWith(transport.origin + "/api/v1/") ||
                        req.url.query != null ||
                        !req.url.encodedPath.matches(
                            Regex(
                                "/api/v1/mobile/playback/[a-f0-9]{48}/(stream|subtitles/[0-9]{1,2})"
                            )
                        )
                )
                    throw IOException("无效的播放地址")
                val bearer =
                    try {
                        runBlocking { authorize() }
                    } catch (_: Exception) {
                        throw IOException("需要重新登录")
                    }
                chain.proceed(req.newBuilder().header("Authorization", "Bearer $bearer").build())
            }
            .build()
    }
}
