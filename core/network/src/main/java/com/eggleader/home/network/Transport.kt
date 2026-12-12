package com.eggleader.home.network

import com.eggleader.home.model.*
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import retrofit2.Retrofit
import retrofit2.http.*

fun origin(input: String): String {
    val addr = input.trim()
    val url = runCatching { addr.toHttpUrl() }.getOrNull()
    if (
        !addr.matches(Regex("https://[^/]+/?", RegexOption.IGNORE_CASE)) ||
            url == null ||
            !url.isHttps ||
            url.username.isNotEmpty() ||
            url.password.isNotEmpty() ||
            url.encodedPath != "/" ||
            url.query != null ||
            url.fragment != null ||
            '@' in addr ||
            '\\' in addr ||
            addr.any(Char::isWhitespace)
    )
        throw Fault(0, "请填写 HTTPS 服务根地址，不带路径、参数或凭证")
    return url.toString().trimEnd('/')
}

internal fun JSONObject.str(key: String, fallback: String = "") =
    if (isNull(key)) fallback else optString(key, fallback)

internal fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

internal fun JSONObject.rows(key: String = "items") = getJSONArray(key).objects()

internal fun JSONObject.optional(key: String) = optJSONArray(key)?.objects().orEmpty()

internal fun JSONObject.millis(key: String = "updated_at") =
    when (val v = opt(key)) {
        is Number -> v.toLong() * 1000
        is String -> parseTime(v)
        else -> 0L
    }

internal interface Routes {
    @GET
    suspend fun read(
        @Url path: String,
        @Header("Authorization") auth: String?,
    ): retrofit2.Response<ResponseBody>

    @POST
    suspend fun send(
        @Url path: String,
        @Header("Authorization") auth: String?,
        @Body body: RequestBody,
        @HeaderMap headers: Map<String, String>,
    ): retrofit2.Response<ResponseBody>

    @PUT
    suspend fun put(
        @Url path: String,
        @Header("Authorization") auth: String?,
        @Body body: RequestBody,
        @HeaderMap headers: Map<String, String>,
    ): retrofit2.Response<ResponseBody>

    @PATCH
    suspend fun patch(
        @Url path: String,
        @Header("Authorization") auth: String?,
        @Body body: RequestBody,
        @HeaderMap headers: Map<String, String>,
    ): retrofit2.Response<ResponseBody>

    @DELETE
    suspend fun delete(
        @Url path: String,
        @Header("Authorization") auth: String?,
        @HeaderMap headers: Map<String, String>,
    ): retrofit2.Response<ResponseBody>
}

class SessionKey(
    val access: String,
    val refresh: String = "",
    val sid: String = "",
    val expiresAt: Long = 0,
) {
    val mobile
        get() = sid.isNotEmpty()

    fun encode() =
        JSONObject()
            .put("access_token", access)
            .put("refresh_token", refresh)
            .put("session_id", sid)
            .put("expires_at", expiresAt)

    companion object {
        fun from(data: JSONObject): SessionKey {
            val token = data.getString("access_token")
            if (token.isBlank() || token == "null") throw Fault(0, "登录未返回有效凭据")
            return SessionKey(
                token,
                data.str("refresh_token"),
                data.str("session_id"),
                data.optLong("expires_at", 0L),
            )
        }
    }
}

class Transport(input: String, base: OkHttpClient = OkHttpClient()) {
    val origin = origin(input)
    var denied: ((String, Int) -> Unit)? = null
    var renew: (suspend (String) -> String)? = null
    private val root = "$origin/api/v1/"
    private val cookies =
        object : CookieJar {
            @Volatile var music: Cookie? = null

            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                if (url.encodedPath == "/api/v1/music/session")
                    music = cookies.lastOrNull {
                        it.name == "home_music_session" &&
                            it.hostOnly &&
                            it.path == "/api/v1/music" &&
                            it.expiresAt > System.currentTimeMillis()
                    }
            }

            override fun loadForRequest(url: HttpUrl) =
                listOfNotNull(
                    music?.takeIf { it.matches(url) && it.expiresAt > System.currentTimeMillis() }
                )
        }
    internal val anonymous =
        base
            .newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .connectTimeout(3, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .cookieJar(CookieJar.NO_COOKIES)
            .build()
    private val client =
        base
            .newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                if (chain.request().url.encodedPath == "/api/v1/mobile/music/offline-grants")
                    chain.withReadTimeout(95, TimeUnit.SECONDS).proceed(chain.request())
                else chain.proceed(chain.request())
            }
            .writeTimeout(20, TimeUnit.SECONDS)
            .cookieJar(cookies)
            .addInterceptor { chain ->
                val request = chain.request()
                if (!request.url.toString().startsWith(root)) throw IOException("拒绝跨源请求")
                val sent = AtomicBoolean(false)
                chain.proceed(request.newBuilder().tag(AtomicBoolean::class.java, sent).build())
            }
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                // Also covers 503 + Retry-After: 0 follow-ups, including a bodyless DELETE.
                if (
                    request.method !in setOf("GET", "HEAD") &&
                        request.tag(AtomicBoolean::class.java)?.getAndSet(true) != false
                )
                    throw IOException("禁止重复写入")
                chain.proceed(request)
            }
            .build()

    internal suspend fun downloadRelease(
        token: String,
        info: AndroidRelease,
        file: java.io.File,
        progress: (Int) -> Unit,
    ) = fetchApk(client, origin, token, info, file, progress)

    val audio: OkHttpClient =
        client
            .newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                if (
                    !req.url.encodedPath.matches(
                        Regex("/api/v1/music/servers/[0-9]+/(tracks/[0-9]+/stream|covers/[0-9]+)")
                    )
                )
                    throw IOException("无效音乐路径")
                chain.proceed(req.newBuilder().removeHeader("Authorization").build())
            }
            .build()
    private val routes =
        Retrofit.Builder().baseUrl(root).client(client).build().create(Routes::class.java)
    private val streamClient = client.newBuilder().readTimeout(150, TimeUnit.SECONDS).build()

    fun clear() {
        cookies.music = null
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }

    private fun error(status: Int) =
        Fault(
            status,
            when (status) {
                401 -> "登录凭据无效或已过期"
                403 -> "当前账号没有此项权限"
                404 -> "未找到记录或服务接口"
                400,
                409 -> "当前状态已变化或操作条件不满足，请刷新核对"
                422 -> "请求参数未通过验证"
                429 -> "请求过于频繁，请稍后重试"
                in 500..599 -> "家庭服务暂时不可用"
                else -> "无法访问家庭服务（$status）"
            },
        )

    private suspend fun request(
        path: String,
        token: String? = null,
        method: String = "GET",
        body: RequestBody? = null,
        raw: Boolean = false,
        retried: Boolean = false,
        headers: Map<String, String> = emptyMap(),
    ): Any {
        val auth = token?.let { "Bearer $it" }
        val res =
            when (method) {
                "GET" -> routes.read(path, auth)
                "POST" -> routes.send(path, auth, body ?: byteArrayOf().toRequestBody(), headers)
                "PUT" -> routes.put(path, auth, body ?: byteArrayOf().toRequestBody(), headers)
                "PATCH" -> routes.patch(path, auth, requireNotNull(body), headers)
                "DELETE" -> routes.delete(path, auth, headers)
                else -> error("不支持的方法")
            }
        if (!res.isSuccessful) {
            res.errorBody()?.close()
            if (token != null && res.code() == 401 && method == "GET" && !retried) {
                val fresh = renew?.invoke(token)
                if (fresh != null) return request(path, fresh, raw = raw, retried = true)
            }
            if (token != null && res.code() in setOf(401, 403)) denied?.invoke(token, res.code())
            val retry = res.headers()["Retry-After"]?.toLongOrNull()
            throw error(res.code()).apply { retrySeconds = retry }
        }
        if (res.code() == 204) return JSONObject.NULL
        val content =
            res.body()?.use {
                if (it.contentType()?.subtype?.contains("json") != true)
                    throw Fault(0, "服务未返回 JSON，请确认地址")
                JSONTokener(it.string()).nextValue() as? JSONObject
            } ?: throw Fault(0, "响应格式不正确")
        if (raw) return content
        if (content.getInt("code") != 0) throw Fault(400, "服务拒绝了操作")
        return content.get("data")
    }

    private fun JSONObject.body() = toString().toRequestBody("application/json".toMediaType())

    internal suspend fun read(path: String, token: String): Any {
        var attempt = 0
        while (true) {
            try {
                return request(path, token)
            } catch (e: Exception) {
                val wait =
                    when {
                        e is Fault && e.status == 429 ->
                            (e.retrySeconds?.takeIf { it in 1..10 } ?: throw e) * 1000L
                        e is Fault && e.status in setOf(502, 503, 504) -> 400L shl attempt
                        e is IOException &&
                            e !is javax.net.ssl.SSLException &&
                            e !is java.net.ProtocolException -> 400L shl attempt
                        else -> throw e
                    }
                if (++attempt > 2) throw e
                kotlinx.coroutines.delay(wait)
            }
        }
    }

    internal suspend fun mutate(
        path: String,
        token: String,
        method: String,
        json: JSONObject? = null,
        headers: Map<String, String> = emptyMap(),
    ) = request(path, token, method, json?.body(), headers = headers)

    @Volatile private var options = JSONObject()

    fun has(feature: String) = (options.optJSONObject("features")?.optInt(feature, 0) ?: 0) > 0

    val instance
        get() = options.str("instance_id").takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: origin

    val routeKey
        get() = options.str("route_key")

    suspend fun capabilities(): Boolean? =
        try {
            val data = request("mobile/capabilities") as JSONObject
            if (data.getInt("version") != 1) throw Fault(0, "移动接口版本不兼容，请更新应用")
            options = data
            data.getBoolean("unified_push")
        } catch (e: Fault) {
            if (e.status == 404) null else throw e
        }

    suspend fun login(
        mobile: Boolean,
        installation: String,
        label: String,
        user: String,
        password: String,
        factor: String,
    ): SessionKey? {
        val data =
            FormBody.Builder()
                .add("username", user.trim())
                .add("password", password)
                .apply {
                    if (factor.isNotBlank()) add("second_factor", factor.trim())
                    if (mobile) {
                        add("installation_id", installation)
                        add("label", label.take(80))
                    }
                }
                .build()
        val result =
            try {
                request(
                    if (mobile) "mobile/sessions" else "login/access-token",
                    method = "POST",
                    body = data,
                    raw = !mobile,
                )
                    as JSONObject
            } catch (e: Fault) {
                if (e.status in setOf(400, 401))
                    throw Fault(
                        e.status,
                        if (factor.isBlank()) "账号、密码不正确或账号已停用" else "密码或验证码无效、已使用或已过期",
                    )
                throw e
            }
        return if (result.optBoolean("requires_two_factor")) null else SessionKey.from(result)
    }

    suspend fun refresh(secret: String) =
        SessionKey.from(
            request(
                "mobile/sessions/refresh",
                method = "POST",
                body = JSONObject().put("refresh_token", secret).body(),
            )
                as JSONObject
        )

    fun events(kind: String, token: String): Flow<Live> = callbackFlow {
        require(kind == "usage" || kind == "devices")
        val req =
            Request.Builder()
                .url(root + "home-hub/stream/" + kind)
                .header("Authorization", "Bearer $token")
                .header("Accept", "text/event-stream")
                .build()
        val source =
            EventSources.createFactory(streamClient)
                .newEventSource(
                    req,
                    object : EventSourceListener() {
                        override fun onEvent(
                            eventSource: EventSource,
                            id: String?,
                            type: String?,
                            data: String,
                        ) {
                            try {
                                decodeEvent(type, JSONObject(data))?.let {
                                    if (trySend(it).isFailure) close(IOException("快照积压"))
                                }
                            } catch (_: Exception) {
                                close(IOException("无法解析实时流"))
                            }
                        }

                        override fun onFailure(
                            eventSource: EventSource,
                            t: Throwable?,
                            response: Response?,
                        ) {
                            if (response?.code in setOf(401, 403))
                                denied?.invoke(token, requireNotNull(response).code)
                            close(response?.let { error(it.code) } ?: IOException("连接中断"))
                        }

                        override fun onClosed(eventSource: EventSource) {
                            close(IOException("连接结束"))
                        }
                    },
                )
        awaitClose { source.cancel() }
    }
}
