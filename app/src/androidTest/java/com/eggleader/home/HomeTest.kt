package com.eggleader.home

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import com.eggleader.home.data.Gate
import com.eggleader.home.data.Sessions
import com.eggleader.home.model.Attention
import com.eggleader.home.model.Snapshot
import com.eggleader.home.music.song
import com.eggleader.home.network.Transport
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.*
import org.junit.Assert.*

class HomeRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader, name: String, context: Context): Application =
        super.newApplication(TestApp::class.java.classLoader, TestApp::class.java.name, context)
}

class TestApp : HomeApp() {
    override fun screenProtected() = true

    // The fixture streams over loopback. The CI emulator deliberately has no external network.
    override val musicNetworkType
        get() = androidx.work.NetworkType.NOT_REQUIRED

    lateinit var client: OkHttpClient

    override fun transport(url: String) = Transport(url, client)
}

private fun silence(): Buffer {
    val length = 8000 * 2 * 25
    return Buffer()
        .write(
            ByteBuffer.allocate(44 + length)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply {
                    put("RIFF".toByteArray())
                    putInt(36 + length)
                    put("WAVEfmt ".toByteArray())
                    putInt(16)
                    putShort(1)
                    putShort(1)
                    putInt(8000)
                    putInt(16000)
                    putShort(2)
                    putShort(16)
                    put("data".toByteArray())
                    putInt(length)
                }
                .array()
        )
}

class HomeTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val server = MockWebServer()
    private val app
        get() = ui.activity.application as TestApp

    private val writes = AtomicInteger()
    private val streams = AtomicInteger()
    private val refreshes = AtomicInteger()
    private val tracks = AtomicInteger()
    @Volatile private var enabled = true
    @Volatile private var nickname = "小麦"
    @Volatile private var insights = false
    private val questions = AtomicInteger()
    @Volatile
    private var options =
        """{"timezone":"Asia/Shanghai","daily":false,"quota":true,"forecast":false,"hour":8,"minute":30,"auth":true,"waiting":true,"quiet_start":22,"quiet_end":7}"""
    @Volatile private var layouts = false
    @Volatile private var films = false
    @Volatile private var sound = false
    @Volatile private var library = false
    @Volatile private var apple = false
    @Volatile private var appleMode = "music/apple/state"
    private val sampleApple by lazy {
        val fixture = InstrumentationRegistry.getInstrumentation().context.assets
            .open("music-apple-v1.json").bufferedReader().use { it.readText() }
        org.json.JSONObject(fixture)
    }
    @Volatile private var listenOnly = false
    @Volatile private var loseMusicReply = false
    @Volatile private var denyMusicChoices = false
    @Volatile private var receiptKey = ""
    @Volatile private var lastMusicRequest = ""
    private val musicCommands = AtomicInteger()
    private val musicChecks = AtomicInteger()
    private val sampleLibrary by lazy {
        val fixture = InstrumentationRegistry.getInstrumentation().context.assets
            .open("music-subscriptions-v1.json").bufferedReader().use { it.readText() }
        org.json.JSONObject(fixture)
    }
    @Volatile private var allowedOffline = true
    @Volatile private var patchCount = 0
    private val signer by lazy {
        java.security.KeyPairGenerator.getInstance("EC")
            .apply { initialize(java.security.spec.ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
    }
    private val testSong =
        """{"id":"5","server_id":1,"title":"测试音轨","artist":"合成音频","duration":25,"size":400044,"version":"${"c".repeat(64)}","offline":true}"""
    private val songs = """{"items":[$testSong]}"""
    private val videoReads = AtomicInteger()
    private val siteSearches = AtomicInteger()
    @Volatile private var sentScope = ""
    @Volatile private var reported = ""
    private val saves = AtomicInteger()
    @Volatile private var savedLayout: String? = null
    @Volatile private var member = false
    @Volatile private var failDashboard = false
    @Volatile private var issuedMusic = false
    @Volatile private var denied = false
    @Volatile private var paused = false
    @Volatile private var disabledProfile = false
    private val sid = "a".repeat(32)

    private fun ok(data: String) =
        MockResponse()
            .setHeader("Content-Type", "application/json")
            .setBody("""{"code":0,"message":"","data":$data}""")

    private fun token(expire: Boolean) =
        ok(
            """{"access_token":"fixture","session_id":"$sid","refresh_token":"fixture-refresh","expires_at":${if(expire)1L else 4102444800L}}"""
        )

    private fun event(type: String, data: String) =
        MockResponse()
            .setHeader("Content-Type", "text/event-stream")
            .setBody("event: $type\ndata: $data\n\n:" + " ".repeat(64000))
            .throttleBody(512, 250, TimeUnit.MILLISECONDS)

    @Before
    fun setup() {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val chain = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val keys = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        app.client =
            OkHttpClient.Builder()
                .sslSocketFactory(keys.sslSocketFactory(), keys.trustManager)
                .build()
        server.useHttps(chain.sslSocketFactory(), false)
        server.dispatcher =
            object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath.removePrefix("/api/v1/")
                    if (path == "mobile/capabilities")
                        return ok(
                            """{"version":1,"unified_push":false,"instance_id":"${digest(signer.public.encoded)}","route_key":"${encoded(signer.public.encoded)}","features":{"reports":${if(insights)1 else 0},"insights":${if(insights)1 else 0},"music":${if(sound)1 else 0},"music_subscriptions":${if(library)1 else 0},"music_apple":${if(apple)1 else 0},"offline_music":${if(sound)1 else 0},"media":${if(films)1 else 0},"video":${if(films)1 else 0},"calendar":${if(films)1 else 0},"layout":${if(layouts)1 else 0}}}"""
                        )
                    if (path == "mobile/sessions" && request.method == "POST") {
                        return if ("second_factor=123456" in request.body.readUtf8()) token(true)
                        else ok("""{"requires_two_factor":true}""")
                    }
                    if (path == "mobile/sessions/refresh") {
                        refreshes.incrementAndGet()
                        return token(false)
                    }
                    if (
                        path.endsWith("/stream") &&
                            issuedMusic &&
                            request.getHeader("Cookie") == "home_music_session=music" &&
                            request.getHeader("Authorization") == null
                    ) {
                        tracks.incrementAndGet()
                        return MockResponse()
                            .setHeader("Content-Type", "audio/wav")
                            .setBody(silence())
                    }
                    if (denied || request.getHeader("Authorization") != "Bearer fixture")
                        return MockResponse().setResponseCode(401)
                    if (library) {
                        if (apple && path == "music/access") return ok(
                            org.json.JSONObject(sampleLibrary.getJSONObject(path).toString()).put("apple", true).toString()
                        )
                        if (apple && path.startsWith("music/apple/")) {
                            if (request.getHeader("Music-User-Token") != null) return MockResponse().setResponseCode(403)
                            val key = when (path) {
                                "music/apple/state" -> appleMode
                                "music/apple/differences" -> request.requestUrl?.queryParameter("bucket").orEmpty()
                                "music/apple/disconnect" -> {
                                    lastMusicRequest = request.body.readUtf8()
                                    val expected = sampleApple.getJSONObject(appleMode).getString("revision")
                                    if (org.json.JSONObject(lastMusicRequest).optString("revision") != expected)
                                        return MockResponse().setResponseCode(409)
                                    appleMode = "unlinked"
                                    "unlinked"
                                }
                                "music/apple/handoff" -> {
                                    lastMusicRequest = request.body.readUtf8()
                                    "handoff" // deliberately different origin, the browser must not open
                                }
                                else -> return MockResponse().setResponseCode(403)
                            }
                            return ok(sampleApple.getJSONObject(key).toString())
                        }
                        if (path == "music/access" && (listenOnly || member)) {
                            val key = if (listenOnly) "listen_only" else "no_access"
                            return ok(sampleLibrary.getJSONObject(key).toString())
                        }
                        if (path.startsWith("mobile/operations/") && path.endsWith(receiptKey) && receiptKey.isNotEmpty()) {
                            musicChecks.incrementAndGet()
                            return ok("""{"key":"$receiptKey","action":"music_decide","state":"applied","resource_id":2}""")
                        }
                        val action = com.eggleader.home.model.MusicLibraryRoutes.action(path, request.method.orEmpty())
                        if (action != null) {
                            musicCommands.incrementAndGet()
                            lastMusicRequest = request.body.readUtf8()
                            val key = request.getHeader("Idempotency-Key") ?: return MockResponse().setResponseCode(400)
                            receiptKey = java.util.UUID.fromString(key).toString()
                            if (loseMusicReply) return MockResponse().setResponseCode(504)
                            if (denyMusicChoices) return MockResponse().setResponseCode(409)
                            val id = path.split('/').firstNotNullOfOrNull { it.toLongOrNull() } ?: 1L
                            return ok("""{"key":"$key","action":"$action","state":"applied","resource_id":$id}""")
                        }
                        if (path == "media-file-management/music/write-previews" && request.method == "POST")
                            return ok(sampleLibrary.getJSONObject("$path/15").toString())
                        if (path == "media-discovery/music/search") {
                            val kind = request.requestUrl?.queryParameter("entity_kind")
                            if (kind != "recording") return ok(sampleLibrary.getJSONObject("search_$kind").toString())
                        }
                        if (sampleLibrary.has(path)) return ok(sampleLibrary.getJSONObject(path).toString())
                    }
                    return when (path) {
                        "media-discovery/browse" ->
                            if (request.requestUrl?.queryParameter("media_type") == "tv")
                                ok(
                                    """{"items":[{"media_type":"tv","tmdb_id":100,"title":"深海观测"}]}"""
                                )
                            else
                                ok(
                                    """{"items":[{"media_type":"movie","tmdb_id":200,"title":"测试短片"}]}"""
                                )
                        "media-discovery/media/tv/100" ->
                            ok("""{"title":"深海观测","seasons":[{"season_number":1}]}""")
                        "media-discovery/media/movie/200" ->
                            ok("""{"title":"测试短片","in_library":true}""")
                        "media-discovery/sources" ->
                            ok("""[{"id":1,"name":"示例来源","enabled":true,"is_active":true}]""")
                        "media-discovery/resources" -> {
                            siteSearches.incrementAndGet()
                            ok("""{"items":[]}""")
                        }
                        "mobile/download-targets" -> ok("""{"items":[],"automatic":false}""")
                        "mobile/media/tv/100/seasons/1" ->
                            ok(
                                """{"episodes":[{"episode_number":3,"key":"S01E003","status":"missing"},{"episode_number":5,"key":"S01E005","status":"missing"}]}"""
                            )
                        "mobile/media/subscriptions" ->
                            if (request.method == "POST") {
                                sentScope =
                                    org.json
                                        .JSONObject(request.body.readUtf8())
                                        .getJSONObject("rules")
                                        .getJSONObject("episode_scope")
                                        .toString()
                                if (request.getHeader("Idempotency-Key").isNullOrBlank())
                                    MockResponse().setResponseCode(422)
                                else ok("""{"state":"applied","resource_id":7}""")
                            } else ok("""{"items":[]}""")
                        "mobile/media/subscriptions/7" ->
                            ok(
                                """{"id":7,"title":"深海观测","media_type":"tv","tmdb_id":100,"episode_scope":{"1":[3,5]}}"""
                            )
                        "mobile/playback/history",
                        "media-library/items" -> ok("""{"items":[]}""")
                        "mobile/playback/options" ->
                            ok(
                                """{"items":[{"title":"测试短片","entry_id":91,"video":"h264","audio":"aac","provider":"Plex","server":"测试库","version":"${"b".repeat(64)}","mime":"video/mp4","size":3912,"duration":2000}]}"""
                            )
                        "mobile/playback/sessions" ->
                            ok(
                                """{"id":"${"d".repeat(48)}","stream_path":"/api/v1/mobile/playback/${"d".repeat(48)}/stream","position":0,"revision":0}"""
                            )
                        "mobile/playback/${"d".repeat(48)}/stream" -> {
                            videoReads.incrementAndGet()
                            val bytes =
                                InstrumentationRegistry.getInstrumentation()
                                    .context
                                    .assets
                                    .open("fixture.mp4")
                                    .use { it.readBytes() }
                            MockResponse()
                                .setHeader("Content-Type", "video/mp4")
                                .setBody(Buffer().write(bytes))
                        }
                        "mobile/playback/progress/${"d".repeat(48)}" -> {
                            reported = request.body.readUtf8()
                            ok("""{"revision":1,"position":2000,"completed":true}""")
                        }
                        "mobile/layout" -> {
                            if (request.method == "GET") {
                                val rev = if (saves.get() > 0) 2 else 1
                                ok(
                                    savedLayout
                                        ?: """{"revision":$rev,"cards":[{"id":"attention","size":"expanded"}]}"""
                                )
                            } else {
                                val count = saves.incrementAndGet()
                                if (request.getHeader("If-Match") != "\"$count\"")
                                    MockResponse().setResponseCode(400)
                                else if (count == 1) MockResponse().setResponseCode(412)
                                else
                                    ok(
                                        org.json
                                            .JSONObject(request.body.readUtf8())
                                            .put("revision", 3)
                                            .toString()
                                            .also { savedLayout = it }
                                    )
                            }
                        }
                        "users/me" ->
                            if (disabledProfile) MockResponse().setResponseCode(503)
                            else if (listenOnly)
                                ok("""{"id":43,"nickname":"阿夏","groups":[{"permissions":["MEDIA_LIBRARY_READ"]}]}""")
                            else if (member)
                                ok(
                                    """{"id":2,"nickname":"小雨","groups":[{"permissions":["MEDIA_DISCOVERY_READ"]}]}"""
                                )
                            else
                                ok(
                                    """{"id":1,"nickname":"$nickname","is_superuser":true,"groups":[]}"""
                                )
                        "dashboard/attention" ->
                            if (failDashboard) MockResponse().setResponseCode(503)
                            else
                                ok(
                                    """{"items":[{"key":"media_workflows","count":2,"title":"需要检查的入库任务"}],"partial":false,"all_clear":false}"""
                                )
                        "dashboard/media" -> ok("""{"movie_count":40,"series_count":17}""")
                        "dashboard/ai-hub" ->
                            ok(
                                """{"online_device_count":1,"waiting_device_count":0,"enabled_account_count":2,"warning_count":0}"""
                            )
                        "dashboard/sites-ops" -> ok("""{"workflows":{"pending_count":2}}""")
                        "dashboard/downloads" ->
                            ok(
                                """{"reachable_server_count":1,"downloading_count":2,"download_speed":1048576}"""
                            )
                        "dashboard/docker" ->
                            ok(
                                """{"running_count":3,"abnormal_count":0,"update_available_count":0}"""
                            )
                        "dashboard/tasks" -> ok("""{"running_count":3}""")
                        "media-workflows/runs" ->
                            ok("""[{"id":1,"title":"测试任务","status":"failed"}]""")
                        "media-workflows/runs/1" ->
                            ok(
                                """{"id":1,"title":"入库样本","status":"failed","remediation":{"summary":"请核对目录"}}"""
                            )
                        "home-hub/usage/overview" ->
                            ok(
                                """{"snapshot":{"subscriptions":[{"accountId":"a","providerId":"示例服务","lastUpdatedAt":1797057000,"name":"家庭用量","status":"ok","limits":[{"label":"日窗口","percentRemainingBp":4000,"resetAt":1797101000,"status":"ok"}]}]}}"""
                            )
                        "mobile/ai/usage" ->
                            if (request.requestUrl!!.queryParameter("grain") == "sample")
                                ok(
                                    """{"items":[{"at":1797057000,"status":"ok","values":[{"window":"日窗口","used":120,"unit":"requests","status":"ok"}]}]}"""
                                )
                            else
                                ok(
                                    """{"enabled":true,"items":[{"account":"a","name":"家庭用量","provider":"示例服务","window":"日窗口","status":"ok","at":1797057000,"used":120,"limit":200,"unit":"requests","remaining":80,"coverage":0.75,"seconds":10800,"amount":120,"comparable":true,"estimate":{"seconds":7200,"samples":4,"per_hour":40,"enough":false},"buckets":[{"label":"08:00","start":1797042600,"end":1797046200,"amount":0,"coverage":0},{"label":"09:00","start":1797046200,"end":1797049800,"amount":30,"coverage":1},{"label":"10:00","start":1797049800,"end":1797053400,"amount":40,"coverage":1},{"label":"11:00","start":1797053400,"end":1797057000,"amount":50,"coverage":1}]}]}"""
                                )
                        "mobile/ai/devices" ->
                            ok(
                                """{"generated":1797057000,"items":[{"id":"d","name":"书房开发机","state":"waiting_input","at":1797057000,"tasks":[{"state":"waiting_input","since":1797056280,"duration":720}]}]}"""
                            )
                        "mobile/ai/timeline" ->
                            ok(
                                """{"busy":300,"unknown":120,"items":[{"agent":"abc123","state":"waiting_input","start":1797056280,"end":1797057000},{"agent":"abc123","state":"running","start":1797055980,"end":1797056280}]}"""
                            )
                        "mobile/ai/assistant" -> {
                            questions.incrementAndGet()
                            if (
                                request.method == "GET" &&
                                    request.requestUrl!!.queryParameter("intent") == "waiting" &&
                                    request.requestUrl!!.queryParameter("q") == null
                            )
                                ok(
                                    """{"source":"开发机最新上报","at":1797057000,"items":[{"device":"书房开发机","device_id":"d","duration":720}]}"""
                                )
                            else MockResponse().setResponseCode(400)
                        }
                        "mobile/report-settings" -> {
                            if (request.method == "PUT") options = request.body.readUtf8()
                            ok(options)
                        }
                        "mobile/reports" -> ok("""{"items":[]}""")
                        "home-hub/stream/devices" -> {
                            streams.incrementAndGet()
                            event(
                                "snapshot",
                                """{"devices":[{"deviceName":"书房开发机","state":"idle"}]}""",
                            )
                        }
                        "home-hub/stream/usage" -> {
                            streams.incrementAndGet()
                            event(
                                "usage_snapshot",
                                """{"subscriptions":[{"name":"示例额度","status":"ok"}]}""",
                            )
                        }
                        "media-discovery/subscriptions" ->
                            ok(
                                """{"items":[{"id":7,"title":"测试订阅","enabled":$enabled}],"total":1}"""
                            )
                        "media-discovery/subscriptions/7/tracking" -> {
                            if (request.method == "PUT") {
                                writes.incrementAndGet()
                                enabled = false
                                return MockResponse().setResponseCode(503)
                            }
                            ok(
                                """{"id":7,"title":"样本剧集","archived":false,"seasons":[1],"enabled":$enabled,"expected_state":"${"b".repeat(64)}"}"""
                            )
                        }
                        "sites" ->
                            ok(
                                """{"items":[{"site":{"id":1,"name":"示例站点","is_active":true},"latest_snapshot":{"ratio":1.6,"seeding_count":8}}],"total":1}"""
                            )
                        "sites/analytics" ->
                            ok(
                                """{"summary":{"total_upload_bytes":1073741824,"total_download_bytes":536870912,"total_seeding_size_bytes":2147483648,"total_seeding_count":8,"total_bonus":1234.5,"period_upload_delta_bytes":1048576,"period_download_delta_bytes":-524288,"period_bonus_delta":12.5},"daily_totals":[{"day":"2026-12-01","upload_delta_bytes":1048576,"download_delta_bytes":524288,"bonus_delta":5}],"sites":[{"site_id":1,"name":"示例站点","upload_bytes":1073741824,"download_bytes":536870912,"ratio":1.6,"bonus":1234.5,"seeding_count":8,"seeding_size_bytes":2147483648,"health":"ok","series":[{"day":"2026-12-01","upload_bytes":1048576,"bonus":5}]}]}"""
                            )
                        "qbittorrent",
                        "qbittorrent/" ->
                            ok("""{"items":[{"id":12,"name":"下载节点","is_active":true}]}""")
                        "qbittorrent/12/transfer" ->
                            ok(
                                """{"upload_speed":2048,"download_speed":4096,"active_torrents":1,"uploaded_bytes":1048576,"downloaded_bytes":2097152,"connection_status":"connected"}"""
                            )
                        "qbittorrent/12/torrents" ->
                            ok(
                                """[{"hash":"${"d".repeat(40)}","name":"下载样本","purpose":"media","progress":0.6,"state":"${if(paused)"pausedDL" else "downloading"}"},{"hash":"${"e".repeat(40)}","name":"保护样本","purpose":"brush","progress":0.2,"state":"downloading"}]"""
                            )
                        "qbittorrent/12/torrents/pause" -> {
                            paused = true
                            ok("""{"ok":true}""")
                        }
                        "mobile/sessions" ->
                            ok("""{"items":[{"id":"$sid","label":"测试手机","current":true}]}""")
                        "mobile/sessions/$sid" -> ok("""{"revoked":true}""")
                        "mobile/inbox" ->
                            ok(
                                """{"items":[{"id":1,"category":"media_workflow_failed","title":"入库提醒","target":"workflow","target_id":1,"read":false}],"has_more":false}"""
                            )
                        "mobile/inbox/1/read" -> ok("""{"read":true}""")
                        "mobile/music/history",
                        "mobile/music/favorites" -> ok(songs)
                        "mobile/music/tracks/1/5" -> ok(testSong)
                        "mobile/music/playlists" ->
                            ok(
                                """{"items":[{"id":"${"a".repeat(32)}","name":"周末歌单","count":1,"revision":1}]}"""
                            )
                        "mobile/music/playlists/${"a".repeat(32)}" -> {
                            if (request.method == "PATCH") {
                                if (request.getHeader("If-Match") != "\"1\"")
                                    return MockResponse().setResponseCode(400)
                                patchCount++
                                MockResponse().setResponseCode(412)
                            } else
                                ok(
                                    """{"id":"${"a".repeat(32)}","name":"周末歌单","revision":${1+patchCount},"count":1,"items":[{"entry":"${"b".repeat(32)}","server_id":1,"id":"5","title":"测试音轨","duration":25}]}"""
                                )
                        }
                        "mobile/music/servers/1/tracks/5/lyrics" ->
                            ok("""{"lines":[{"ms":0,"text":"合成测试行"}]}""")
                        "mobile/music/offline-check" ->
                            ok(
                                if (allowedOffline) """{"valid":["${"c".repeat(64)}"]}"""
                                else """{"valid":[]}"""
                            )
                        "mobile/music/offline-grants" -> {
                            val grant = org.json.JSONObject(request.body.readUtf8())
                            val bytes = silence().readByteArray()
                            val now = System.currentTimeMillis() / 1000
                            val body =
                                org.json
                                    .JSONObject()
                                    .put("instance", digest(signer.public.encoded))
                                    .put("kind", "music")
                                    .put("user", 1)
                                    .put("server", 1)
                                    .put("track", "5")
                                    .put("nonce", grant.getString("nonce"))
                                    .put("version", grant.getString("version"))
                                    .put("device", grant.getString("public_key"))
                                    .put("size", bytes.size)
                                    .put("sha256", digest(bytes))
                                    .put("issued", now)
                                    .put("expires", now + 72 * 3600)
                                    .toString()
                                    .toByteArray()
                            val signature =
                                java.security.Signature.getInstance("SHA256withECDSA").run {
                                    initSign(signer.private)
                                    update(body)
                                    sign()
                                }
                            ok(
                                """{"payload":"${encoded(body)}","signature":"${encoded(signature)}"}"""
                            )
                        }
                        "music/servers" -> ok("""{"items":[{"id":1,"name":"家庭乐库"}]}""")
                        "music/servers/1/libraries" ->
                            ok("""{"items":[{"id":"2","name":"我的专辑"}]}""")
                        "music/servers/1/libraries/2/items" ->
                            ok(
                                """{"items":[{"id":"5","server_id":1,"title":"测试音轨","artist":"合成音频","duration":25}],"has_more":false}"""
                            )
                        "music/servers/1/items/5/children" ->
                            ok(
                                """{"items":[$testSong],"has_more":false}"""
                            )
                        "music/session" -> {
                            issuedMusic = true
                            ok("""{"ready":true}""")
                                .setHeader(
                                    "Set-Cookie",
                                    "home_music_session=music; Path=/api/v1/music; HttpOnly; Secure",
                                )
                        }
                        "music/servers/1/tracks/5/playback" ->
                            ok("""{"stream_url":"/api/v1/music/servers/1/tracks/5/stream"}""")
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
        server.start()
    }

    private fun waitFor(value: String) {
        ui.waitUntil(12000) {
            ui.onAllNodesWithText(value, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun tap(value: String) {
        waitFor(value)
        ui.onAllNodesWithText(value).onFirst().performClick()
    }

    /** 点击方案 A 底栏入口，按图标无障碍描述定位，避免与页面正文同名标题冲突。 */
    private fun tapTab(value: String) {
        ui.waitUntil(12000) {
            ui.onAllNodesWithContentDescription(value).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodesWithContentDescription(value).onFirst().performClick()
    }

    /** 在「更多」页将目标入口滚入可视区后点击，兼容不同屏幕高度与分辨率。 */
    private fun tapInMore(label: String) {
        tapTab("更多")
        waitFor("更多功能与个人中心")
        ui.waitUntil(12000) {
            ui.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty()
        }
        // 「更多」页的 LazyColumn 是首个滚动容器，优先用它定位目标行。
        ui.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(label))
        waitFor(label)
        ui.onAllNodesWithText(label).onFirst().performClick()
    }

    private fun signIn() {
        waitFor("连接家庭服务")
        val fields = ui.onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement(server.url("/").toString())
        fields[1].performTextInput("demo")
        fields[2].performTextInput("demo-password")
        // On small screens the software keyboard can cover the submit button.
        scrollTap("登录")
        waitFor("确认是你本人")
        fields[0].performTextInput("123456")
        scrollTap("验证并登录")
        waitFor("2 项待处理")
        assertEquals(1, refreshes.get())
    }

    @After
    fun cleanup() {
        val home = app
        runBlocking { home.sessions.logout() }
        home.client.dispatcher.cancelAll()
        server.shutdown()
    }

    private fun scrollTap(value: String) {
        ui.waitUntil(12000) { ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithText(value).onFirst().performScrollTo().performClick()
    }

    @Test
    fun hubTrendsSamplesAndTimeline() {
        insights = true
        signIn()
        tapTab("AI 中枢")
        waitFor("剩余 40.0%")
        scrollTap("用量趋势")
        waitFor("已观测消耗")
        waitFor("预计还可用 2 小时")
        scrollTap("11:00")
        waitFor("已用 120 次")
        scrollTap("近 7 天")
        scrollTap("红绿灯")
        scrollTap("书房开发机")
        waitFor("忙碌 5 分钟")
        waitFor("状态未知 2 分钟")
    }

    @Test
    fun readOnlyQuestionsAndReportChoices() {
        insights = true
        signIn()
        tapTab("AI 中枢")
        scrollTap("问一问")
        ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("删除全部任务")
        scrollTap("查询")
        waitFor("仅支持下方的只读查询")
        assertEquals(0, questions.get())
        scrollTap("哪台开发机在等我")
        waitFor("已等候 12 分钟")
        assertEquals(1, questions.get())
        scrollTap("个人日报")
        waitFor("家庭日报未订阅")
        scrollTap("日报与提醒设置")
        ui.onAllNodes(isToggleable()).onFirst().performScrollTo().performClick()
        scrollTap("保存设置")
        waitFor("家庭日报已订阅")
        assertTrue(org.json.JSONObject(options).getBoolean("daily"))
        assertFalse(org.json.JSONObject(options).getBoolean("forecast"))
    }

    @Test
    fun episodeConfirmationUsesOnlyChosenEpisodes() {
        films = true
        signIn()
        tapTab("媒体")
        tap("剧集")
        scrollTap("深海观测")
        scrollTap("设置订阅")
        // 先等待订阅表单渲染完成（避免误点中底层作品详情页里的“第 1 季”），再选季并展开高级自定义区。
        waitFor("4. 高级自定义（覆盖全局规则/站点/方案）")
        scrollTap("第 1 季")
        scrollTap("4. 高级自定义（覆盖全局规则/站点/方案）")
        scrollTap("逐集选择")
        scrollTap("第 3 集 · 缺集")
        scrollTap("第 5 集 · 缺集")
        assertEquals("", sentScope)
        // 无全局自动方案时默认进入手动选种模式，点击底部主按钮直接提交保存。
        scrollTap("订阅并挑选种子")
        waitFor("查看与调整追踪状态")
        assertEquals("""{"1":[3,5]}""", sentScope)
        assertEquals(0, siteSearches.get())
    }

    @Test
    fun playOriginalAndReportEnd() {
        films = true
        signIn()
        tapTab("媒体")
        scrollTap("测试短片")
        scrollTap("Media3 原画直放")
        scrollTap("播放")
        ui.waitUntil(12000) {
            videoReads.get() > 0 || ui.onAllNodesWithText("继续播放").fetchSemanticsNodes().isNotEmpty()
        }
        if (videoReads.get() == 0) tap("继续播放")
        waitFor("重新观看")
        ui.waitUntil(10000) { reported.contains("\"completed\":true") }
        assertTrue(videoReads.get() > 0)
        ui.onNodeWithContentDescription("关闭播放").performClick()
    }

    @Test
    fun editConflictIsPreviewedBeforeOverwrite() {
        layouts = true
        signIn()
        ui.waitUntil(5000) { app.sessions.current?.cards?.layout?.value?.revision == 1 }
        ui.onNodeWithContentDescription("编辑首页").performClick()
        waitFor("待办摘要")
        ui.onNodeWithContentDescription("下移待办摘要").performClick()
        tap("保存并同步")
        waitFor("其他设备已调整首页")
        assertEquals(1, saves.get())
        tap("用本机覆盖云端")
        ui.waitUntil(5000) { app.sessions.current?.cards?.layout?.value?.revision == 3 }
        assertEquals("shortcuts", app.sessions.current!!.cards.layout.value.cards.first().id)
        assertEquals(2, saves.get())
    }

    @Test
    fun roomMigrationPreservesPendingAndAppliesAtomicDelta() {
        val name = "upgrade-${java.util.UUID.randomUUID()}.db"
        val home = app
        home.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL(
                "CREATE TABLE Summary (owner TEXT NOT NULL PRIMARY KEY, counts TEXT NOT NULL,fetched INTEGER NOT NULL)"
            )
            db.execSQL(
                "CREATE TABLE PendingAction (owner TEXT NOT NULL PRIMARY KEY,type TEXT NOT NULL,id INTEGER NOT NULL,hash TEXT NOT NULL,goal INTEGER NOT NULL,since INTEGER NOT NULL)"
            )
            db.execSQL("INSERT INTO PendingAction VALUES ('a','tracking',23,'',1,15)")
            db.version = 1
        }
        val store = com.eggleader.home.data.LocalStore.open(home, name)
        try {
            runBlocking {
                val row = store.records().pending("a").single().value()
                assertEquals(23L, row.id)
                assertEquals("", row.requestKey)
                val dao = store.layers()
                val value = com.eggleader.home.data.CachedValue("a", "downloads", "1", "{}", 100)
                dao.apply("a", "downloads", listOf(value), emptyList(), "cursor", 300)
                dao.prune(200)
                assertEquals(1, dao.items("a", "downloads").size)
                assertTrue(dao.items("b", "downloads").isEmpty())
                dao.apply("a", "downloads", emptyList(), listOf("1"), "next", 400)
                assertTrue(dao.items("a", "downloads").isEmpty())
                assertEquals("next", dao.get("a", "downloads", "@cursor")?.json)
            }
        } finally {
            store.close()
            home.deleteDatabase(name)
        }
    }

    @Test
    fun challengeDashboardRealtimeAndInterruptedChange() {
        signIn()
        tap("需要检查的入库任务")
        tap("测试任务")
        waitFor("请核对目录")
        tapTab("AI 中枢")
        waitFor("书房开发机")
        waitFor("示例额度")
        assertEquals(2, streams.get())
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ui.waitUntil(4000) { app.client.dispatcher.runningCallsCount() == 0 }
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui.waitUntil(8000) { streams.get() == 4 }
        tapInMore("追踪")
        tap("测试订阅")
        tap("暂停追踪")
        ui.onAllNodesWithText("暂停追踪").onLast().performClick()
        waitFor("操作结果待核对")
        ui.activityRule.scenario.recreate()
        tap("核对状态")
        waitFor("恢复追踪")
        assertEquals(1, writes.get())
        failDashboard = true
        tapTab("看板")
        waitFor("上次有 2 项待办")
        waitFor("家庭服务暂时不可用")
        ui.onNodeWithContentDescription("收件箱").performClick()
        tap("入库提醒")
        waitFor("请核对目录")
    }

    @Test
    fun memberHasNoAdminNavigationOrTrackingWrite() {
        member = true
        signIn()
        ui.onNodeWithText("AI 中枢").assertDoesNotExist()
        ui.onNodeWithText("音乐").assertDoesNotExist()
        tapInMore("追踪")
        tap("测试订阅")
        waitFor("当前账号只能查看")
        ui.onNodeWithText("暂停追踪").assertDoesNotExist()
        assertEquals(0, writes.get())
    }

    @Test
    fun aRenameKeepsTheRepositoryAndNotificationPreference() {
        signIn()
        val home = app
        val repo = home.sessions.current!!
        home.enable(repo, true)
        nickname = "新名字"
        runBlocking { home.sessions.verify(repo) }
        assertTrue(home.sessions.current === repo)
        assertTrue(home.optedIn.value)
        assertEquals(nickname, repo.account.label)
        member = true
        runBlocking { home.sessions.verify(repo) }
        assertFalse(home.sessions.current === repo)
        assertFalse(home.optedIn.value)
    }

    @Test
    fun coldStartChecksIdentityBeforeSharingRoomOrCredentials() {
        signIn()
        val home = app
        val original = home.sessions.current!!
        val file = java.io.File(home.noBackupFilesDir, "current.session")
        assertFalse(String(file.readBytes()).contains("fixture"))
        val restored = Sessions(home, { Transport(it, home.client) })
        runBlocking {
            disabledProfile = true
            assertNull(restored.restore())
            assertTrue(restored.gate.value is Gate.Locked)
            disabledProfile = false
            val repo = restored.restore()!!
            assertEquals(original.generation, repo.generation)
            assertEquals(2, repo.summary()!!.data.count)
            assertTrue(repo.summary()!!.stale)
            denied = true
            restored.verify(repo)
            assertNull(restored.current)
            assertFalse(file.exists())
        }
    }

    @Test
    fun siteSnapshotsAndDownloaderControlsAreScoped() {
        signIn()
        tapInMore("站点")
        waitFor("数据总览")
        waitFor("全站总上传")
        tap("站点管理")
        waitFor("示例站点")
        waitFor("分享率")
        waitFor("1.60")
        tapInMore("下载器")
        tap("下载节点")
        waitFor("受保护任务")
        waitFor("暂停")
        ui.onAllNodesWithText("暂停").assertCountEquals(1)
        tap("暂停")
        waitFor("暂停任务")
        tap("确认")
        waitFor("恢复")
        assertTrue(paused)
    }

    @Test
    fun notificationAndWidgetHaveNoPersonalText() {
        signIn()
        val home = app
        if (android.os.Build.VERSION.SDK_INT >= 33)
            InstrumentationRegistry.getInstrumentation()
                .uiAutomation
                .grantRuntimePermission(
                    home.packageName,
                    android.Manifest.permission.POST_NOTIFICATIONS,
                )
        home.enable(home.sessions.current!!, true)
        val manager = home.getSystemService(android.app.NotificationManager::class.java)
        ui.waitUntil(10000) { manager.activeNotifications.any { it.id == 6 } }
        val message = manager.activeNotifications.first { it.id == 6 }.notification
        assertEquals(android.app.Notification.VISIBILITY_SECRET, message.visibility)
        assertFalse(
            message.extras
                .getCharSequence(android.app.Notification.EXTRA_TEXT)
                .toString()
                .contains("入库")
        )
        val snap = runBlocking { home.sessions.current!!.summary()!! }
        ui.runOnIdle {
            val view = HomeWidget.views(home, snap).apply(home, android.widget.FrameLayout(home))
            assertEquals(
                "2 项待处理",
                view.findViewById<android.widget.TextView>(R.id.summary).text.toString(),
            )
            val stale = Snapshot(Attention(emptyList(), false, true, 0), 1, true)
            val other = HomeWidget.views(home, stale).apply(home, android.widget.FrameLayout(home))
            assertEquals(
                "待办信息不完整",
                other.findViewById<android.widget.TextView>(R.id.summary).text.toString(),
            )
        }
        home.enable(home.sessions.current!!, false)
        ui.waitUntil(3000) { manager.activeNotifications.none { it.id == 6 } }
    }

    private fun startMusicLibrary() {
        sound = true
        library = true
        signIn()
        tapTab("音乐")
        waitFor("发现音乐")
    }

    @Test
    fun musicRestrictedListenerCanBrowseButCannotManage() {
        listenOnly = true
        startMusicLibrary()
        waitFor("家庭乐库")
        ui.onNodeWithText("歌单").assertDoesNotExist()
        ui.onNodeWithText("离线").assertDoesNotExist()
        tap("我的订阅")
        waitFor("没有音乐发现与订阅读取权限")
        tap("目录与整理")
        waitFor("没有目录管理权限")
        tap("我的音乐")
        tap("家庭乐库")
        waitFor("我的专辑")
        assertEquals(0, musicCommands.get())
    }

    @Test
    fun musicDiscoveryGrantDoesNotGrantPlayback() {
        member = true
        startMusicLibrary()
        waitFor("尚未授权播放")
        tap("发现音乐")
        waitFor("专辑作品")
        tap("Apple Music")
        waitFor("Apple Music 尚未接入")
        assertEquals(0, musicCommands.get())
    }

    @Test
    fun musicAppleSelectionAndForegroundRefresh() {
        apple = true
        startMusicLibrary()
        tap("Apple Music")
        waitFor("已关联 Apple Music")
        waitFor("海风来信")
        ui.onAllNodes(isToggleable()).onFirst().performScrollTo().performClick()
        scrollTap("预览加入 Apple Music · 1")
        ui.waitUntil(12000) { lastMusicRequest.contains("preview") }
        val payload = org.json.JSONObject(lastMusicRequest)
        assertEquals("apple", payload.getJSONObject("selection").getString("direction"))
        assertEquals(1, payload.getJSONObject("selection").getJSONArray("rows").length())
        assertFalse(lastMusicRequest.contains("海风来信"))
        scrollTap("仅歌单")
        waitFor("春末来信")
        scrollTap("待核对")
        waitFor("同名、时长或发行版本需要核对")
        appleMode = "partial"
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        waitFor("在浏览器中核对")
        appleMode = "reauth"
        scrollTap("刷新结果")
        waitFor("需要重新授权")
        ui.onNodeWithText("周末慢跑").assertDoesNotExist()
        assertEquals(0, musicCommands.get())
    }

    @Test
    fun musicAppleUnlinkedReadOnlyAndDisconnect() {
        apple = true
        appleMode = "unlinked"
        startMusicLibrary()
        tap("Apple Music")
        waitFor("连接我的 Apple Music")
        ui.onNodeWithText("解除关联").assertDoesNotExist()
        appleMode = "readonly"
        scrollTap("刷新结果")
        waitFor("歌单只读")
        waitFor("海风来信")
        ui.onNodeWithText("预览加入 Apple Music · 0").assertDoesNotExist()
        scrollTap("按专辑分组")
        waitFor("按歌曲查看")
        appleMode = "partial"
        scrollTap("刷新结果")
        waitFor("在浏览器中核对")
        waitFor("等待核验")
        scrollTap("解除关联")
        waitFor("解除 Apple Music 关联？")
        tap("确认")
        waitFor("连接我的 Apple Music")
        ui.onNodeWithText("在浏览器中核对").assertDoesNotExist()
        ui.onNodeWithText("海风来信").assertDoesNotExist()
        assertEquals("unlinked", appleMode)
        assertEquals(setOf("revision"), org.json.JSONObject(lastMusicRequest).keys().asSequence().toSet())
        assertEquals(0, musicCommands.get())
    }

    @Test
    fun discoverMusicPreviewAndSubscribe() {
        startMusicLibrary()
        tap("发现音乐")
        tap("单曲")
        ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("coast")
        tap("搜索")
        scrollTap("海风来信")
        scrollTap("订阅并补入家庭曲库")
        scrollTap("预览缺口")
        waitFor("新缺 1")
        assertEquals(0, musicCommands.get())
        scrollTap("确认订阅")
        waitFor("待我确认")
        assertEquals(1, musicCommands.get())
        val request = org.json.JSONObject(lastMusicRequest)
        assertEquals("recording", request.getJSONObject("identity").getString("entity_kind"))
        assertEquals(7L, request.getLong("profile_id"))
        assertEquals(3, request.getInt("profile_revision"))
        assertFalse(request.has("site_id"))
    }

    @Test
    fun musicReviewSurvivesRecreationAndLostResponse() {
        loseMusicReply = true
        startMusicLibrary()
        tap("我的订阅")
        waitFor("待我确认")
        scrollTap("处理详情")
        waitFor("本次入库范围")
        waitFor("站点检索")
        scrollTap("文件清单 · 3")
        waitFor("01 - 散场以后.flac")
        waitFor("目标分轨")
        waitFor("跳过")
        scrollTap("选择此版本")
        scrollTap("确认选择")
        tap("确认")
        waitFor("核对状态")
        assertEquals(1, musicCommands.get())
        val decision = org.json.JSONObject(lastMusicRequest)
        assertEquals(20L, decision.getLong("candidate_id"))
        assertEquals(64, decision.getString("fingerprint").length)
        assertEquals(2L, decision.getLong("expected_revision"))
        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
        if (musicChecks.get() == 0) tap("核对状态")
        ui.waitUntil(10000) { musicChecks.get() > 0 }
        ui.waitForIdle()
        assertEquals(1, musicCommands.get())
    }

    @Test
    fun musicReviewConflictClearsSelectionAndDoesNotResend() {
        denyMusicChoices = true
        startMusicLibrary()
        tap("我的订阅")
        scrollTap("处理详情")
        scrollTap("选择此版本")
        scrollTap("确认选择")
        tap("确认")
        ui.waitUntil(10000) { musicCommands.get() == 1 }
        ui.waitUntil(10000) { ui.onAllNodesWithText("已选此版本").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("确认选择").assertIsNotEnabled()
        assertEquals(1, musicCommands.get())
    }

    @Test
    fun musicDirectoryNeedsExplicitPreviewConfirmation() {
        startMusicLibrary()
        scrollTap("目录与整理")
        scrollTap("浏览文件")
        scrollTap("选择")
        scrollTap("预演补资料 · 1 首")
        waitFor("确认写入 1 个文件")
        assertEquals(0, musicCommands.get())
        scrollTap("确认写入 1 个文件")
        tap("确认")
        ui.waitUntil(10000) { musicCommands.get() == 1 }
        assertEquals("b".repeat(64), org.json.JSONObject(lastMusicRequest).getString("preview_digest"))
    }

    @Test
    fun musicConflictShowsRemoteVersionAndDoesNotRetry() {
        sound = true
        signIn()
        tapTab("音乐")
        tap("歌单")
        scrollTap("周末歌单")
        scrollTap("改名")
        ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("新名字")
        tap("保存")
        waitFor("歌单已被其他设备修改")
        assertEquals(1, patchCount)
        tap("查看线上歌单")
        waitFor("版本 2")
        assertEquals(1, patchCount)
    }

    @Test
    fun browserAndPhoneShareSessionAndQueue() {
        sound = true
        signIn()
        val home = app
        tapTab("音乐")
        waitFor("继续收听")
        ui.waitUntil(10000) {
            ui.onAllNodesWithContentDescription("播放测试音轨").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodesWithContentDescription("播放测试音轨").onFirst().performClick()
        ui.waitUntil(10000) { home.player.state.value.playing && tracks.get() > 0 }
        val access = ui.runOnIdle {
            val token =
                androidx.media3.session.SessionToken(
                    home,
                    android.content.ComponentName(home, PlaybackService::class.java),
                )
            androidx.media3.session.MediaBrowser.Builder(home, token).buildAsync()
        }
        val browser = access.get(10, TimeUnit.SECONDS)
        try {
            val root =
                ui.runOnIdle { browser.getLibraryRoot(null) }.get(10, TimeUnit.SECONDS).value!!
            val items =
                ui.runOnIdle { browser.getChildren(root.mediaId, 0, 10, null) }
                    .get(10, TimeUnit.SECONDS)
                    .value!!
            assertEquals(listOf("recent", "favorites", "mix"), items.map { it.mediaId })
            val hits =
                ui.runOnIdle { browser.getChildren("favorites", 0, 10, null) }
                    .get(10, TimeUnit.SECONDS)
                    .value!!
            assertEquals("track-1-5", hits.single().mediaId)
            assertNull(hits.single().localConfiguration)
            ui.runOnIdle { browser.pause() }
            ui.waitUntil(5000) { !home.player.state.value.playing }
            ui.runOnIdle { browser.play() }
            ui.waitUntil(5000) { home.player.state.value.playing }
            ui.runOnIdle { home.player.add(home.player.state.value.song!!, true) }
            ui.waitUntil(5000) { home.player.state.value.queue.size == 2 }
            ui.runOnIdle {
                home.player.move(0, 1)
                home.player.mode(2)
                home.player.timer(15)
            }
            ui.waitUntil(5000) {
                home.player.state.value.mode == 2 && home.player.state.value.sleep.isNotEmpty()
            }
        } finally {
            ui.runOnIdle { browser.release() }
        }
    }

    @Test
    fun musicVaultReadsLargeCollections() {
        val vault = com.eggleader.home.data.Vault(app, "qa-index")
        val label = "演示清单".repeat(18000)
        try {
            vault.save(org.json.JSONObject().put("label", label))
            assertTrue(vault.load()?.optString("label") == label)
        } finally {
            vault.clear()
        }
    }

    @Test
    fun encryptedMusicChecksGrantAndRevocation() {
        sound = true
        signIn()
        val home = app
        val music = home.localMusic
        ui.waitUntil(10000) { music.cache.value.secure }
        music.wifi(false)
        ui.waitUntil(5000) { !music.cache.value.wifi }
        val item = org.json.JSONObject(testSong)
        val song = item.song()
        val repo = home.sessions.current!!
        val plan = runBlocking { music.preview(repo, listOf(song), "单曲") }
        assertTrue(plan.fits)
        music.save(repo, plan)
        ui.waitUntil(25000) { !music.cache.value.busy }
        val ready = music.cache.value.songs.single()
        assertTrue(music.cache.value.message, ready.ready)
        music.reader(ready).use { blocks ->
            val data = ByteArray(ready.size.toInt())
            var offset = 0
            while (offset < data.size) {
                val n = blocks.read(offset.toLong(), data, offset, data.size - offset)
                assertTrue("Unreadable cache block at $offset", n > 0)
                offset += n
            }
            assertArrayEquals(silence().readByteArray(), data)
        }
        val count = tracks.get()
        assertEquals(1, count)
        ui.runOnIdle { home.player.play(listOf(ready.song), 0) }
        ui.waitUntil(12000) {
            home.player.state.value.playing && home.player.state.value.position > 0
        }
        assertEquals(count, tracks.get())
        allowedOffline = false
        music.verify()
        ui.waitUntil(10000) {
            music.cache.value.songs.isEmpty() && !home.player.state.value.playing
        }
    }

    @Test
    fun audioUsesCookieAndKeepsPlayingInBackground() {
        signIn()
        val home = app
        tapTab("音乐")
        tap("家庭乐库")
        tap("我的专辑")
        tap("测试音轨")
        ui.waitUntil(12000) {
            tracks.get() > 0 &&
                home.player.state.value.playing &&
                home.player.state.value.position > 0
        }
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        val old = home.player.state.value.position
        ui.waitUntil(6000) { home.player.state.value.position > old + 500 }
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertEquals(1, tracks.get())
    }
}
