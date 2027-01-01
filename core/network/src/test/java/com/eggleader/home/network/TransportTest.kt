package com.eggleader.home.network

import com.eggleader.home.model.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.*
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class TransportTest {
    private val server = MockWebServer()
    private lateinit var client: Transport
    private val api by lazy { HomeApi(client) { "privateBearer" } }
    private val fingerprint = "a".repeat(64)
    private val item =
        """{"enabled":true,"id":37,"title":"示例","archived":false,"seasons":[1,3],"expected_state":"$fingerprint"}"""

    @Before
    fun start() {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverKeys = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val keys = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server.useHttps(serverKeys.sslSocketFactory(), false)
        server.start()
        client =
            Transport(
                server.url("/").toString(),
                OkHttpClient.Builder()
                    .sslSocketFactory(keys.sslSocketFactory(), keys.trustManager)
                    .build(),
            )
    }

    @After
    fun end() {
        client.clear()
        server.shutdown()
    }

    private fun json(body: String) =
        MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun ok(data: String) = server.enqueue(json("""{"code":0,"message":"","data":$data}"""))

    private fun request() = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))

    private suspend fun status(block: suspend () -> Any?) =
        try {
            block()
            -1
        } catch (e: Fault) {
            e.status
        }

    @Test
    fun exactMusicRoutesAndReceiptIdentity() = runBlocking {
        val features = api.features
        val key = java.util.UUID.randomUUID().toString()
        val scene = "music/reviews/4/resolve"
        for (path in listOf(
            "music/servers-extra", "music/servers/1/tracks/8/playback/extra",
            "music/servers/2/items/0/children", "music/servers/1/tracks/5/stream",
            scene, "music/reviews/0", "music/subscriptions/04", "music/profiles",
            "media-discovery/music/search/extra", "media-file-management/music/files/../runs",
        )) {
            assertTrue(runCatching { features.read(path) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(runCatching {
            features.command(key, "music/subscriptions/1", JSONObject(), "POST")
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            features.write("music/subscriptions/preview", JSONObject(), "PUT")
        }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, server.requestCount)
        ok("""{"items":[]}""")
        features.read("music/servers/1/tracks/8/playback")
        assertEquals("/api/v1/music/servers/1/tracks/8/playback", request().path)
        ok("""{"items":[]}""")
        features.read("music/subscriptions?page=1&limit=30")
        assertEquals("/api/v1/music/subscriptions?page=1&limit=30", request().path)
        val decision = JSONObject("""{"action":"reject","expected_revision":2}""")
        ok("""{"key":"$key","action":"music_decide","resource_id":4,"state":"applied"}""")
        features.command(key, scene, decision, "POST")
        val posted = request()
        assertEquals(key, posted.getHeader("Idempotency-Key"))
        assertEquals("/api/v1/$scene", posted.path)
        assertEquals(2, JSONObject(posted.body.readUtf8()).getInt("expected_revision"))
        ok("""{"key":"$key","action":"music_decide","resource_id":5,"state":"applied"}""")
        assertTrue(runCatching { features.command(key, scene, decision, "POST") }.exceptionOrNull() is java.io.IOException)
        request()
        val pending = Pending("music_decide", 4, goal = true, requestKey = key)
        ok("""{"key":"$key","action":"music_decide","resource_id":4,"state":"applied"}""")
        assertEquals("applied", api.sync.musicReceipt(pending))
        val check = request()
        assertEquals("GET", check.method)
        assertEquals("/api/v1/mobile/operations/$key", check.path)
    }

    @Test
    fun workflowPagesAndExactTorrentLookupAreBackwardsCompatible() = runBlocking {
        val rows = (1..30).joinToString(",") { """{"id":$it,"title":"item"}""" }
        ok("""{"items":[$rows],"more":false}""")
        assertFalse(api.runs(30, true).more)
        assertEquals("/api/v1/media-workflows/runs?skip=30&limit=30&paged=true&bucket=attention", request().path)
        ok("[$rows]")
        assertTrue(api.runs(0, false).more)
        request()
        val hash = "a".repeat(40)
        ok("""[{"hash":"other"},{"hash":"$hash","purpose":"media","state":"stoppedDL","read_only":true}]""")
        val actual = requireNotNull(api.torrent(5, hash))
        assertTrue(actual.protected && actual.paused)
        assertEquals("/api/v1/qbittorrent/5/torrents?hash=$hash", request().path)
    }

    @Test
    fun restrictsOriginAndRejectsRedirects() = runBlocking {
        listOf(
                "http://localhost",
                "https://user:pw@example.org",
                "https://example.org/path/..",
                "https://example.org?a=b",
                "https://example.org#x",
                "https://example.org/sub/",
            )
            .forEach {
                assertTrue(runCatching { origin(it) }.isFailure)
            }
        assertEquals("https://example.org", origin(" https://EXAMPLE.org:443/ "))
        server.enqueue(
            MockResponse().setResponseCode(302).setHeader("Location", server.url("/leak"))
        )
        assertEquals(302, status { api.account() })
        assertEquals(1, server.requestCount)
        assertTrue(runCatching { client.read("https://example.org/private", "secret") }.isFailure)
    }

    @Test
    fun challengeResubmitsOnlyOnExplicitLogin() = runBlocking {
        ok("""{"requires_two_factor":true}""")
        assertNull(client.login(true, "id", "phone", "nickname", "p+ss", ""))
        val first = request()
        assertNull(first.getHeader("Authorization"))
        assertTrue(first.body.readUtf8().contains("password=p%2Bss"))
        ok("""{"access_token":"a","session_id":"sid","expires_at":100,"refresh_token":"b"}""")
        assertTrue(client.login(true, "id", "phone", "nickname", "p+ss", "000000")!!.mobile)
        assertTrue(request().body.readUtf8().contains("second_factor=000000"))
        ok(
            """{"id":9,"name":"test","groups":[{"permissions":["MEDIA_DISCOVERY_READ"]},{"permissions":["SITE_READ"],"is_active":false}]}"""
        )
        assertEquals(setOf("MEDIA_DISCOVERY_READ"), api.account().permissions)
        assertEquals("Bearer privateBearer", request().getHeader("Authorization"))
    }

    @Test
    fun legacyFallbackOnlyOn404() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))
        assertEquals(503, status { client.capabilities() })
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(client.capabilities())
        server.enqueue(json("""{"access_token":"raw"}"""))
        assertEquals("raw", client.login(false, "", "", "name", "secret", "")!!.access)
        request()
        request()
        assertEquals("/api/v1/login/access-token", request().path)
    }

    @Test
    fun staleTrackingUsesExactStateAndNoExtraFields() = runBlocking {
        ok(item)
        val current = api.tracking(37)
        assertEquals(listOf(1, 3), current.seasons)
        assertEquals("GET", request().method)
        server.enqueue(MockResponse().setResponseCode(400))
        assertEquals(400, status { api.updateTracking(current, false) })
        val call = request()
        assertEquals("PUT", call.method)
        assertEquals("/api/v1/media-discovery/subscriptions/37/tracking", call.path)
        val body = JSONObject(call.body.readUtf8())
        assertEquals(2, body.length())
        assertEquals(false, body.get("enabled"))
        assertEquals(fingerprint, body.getString("expected_state"))
    }

    @Test
    fun retryAfterZeroCannotReplayAMutation() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
        ok(item)
        val before = Tracking(37, "test", true, false, listOf(1), fingerprint)
        assertTrue(runCatching { api.updateTracking(before, false) }.isFailure)
        assertEquals(1, server.requestCount)
        assertEquals("PUT", request().method)
        assertTrue(api.tracking(37).enabled)
        assertEquals("GET", request().method)
    }

    @Test
    fun musicCookieAndBearerAreIsolated() = runBlocking {
        server.enqueue(
            json("""{"code":0,"data":{"ready":true}}""")
                .setHeader(
                    "Set-Cookie",
                    "home_music_session=opaque; Path=/api/v1/music; HttpOnly; Secure",
                )
        )
        api.openMusic()
        assertEquals("Bearer privateBearer", request().getHeader("Authorization"))
        server.enqueue(MockResponse().setBody("audio"))
        client.audio
            .newCall(
                Request.Builder()
                    .url(server.url("/api/v1/music/servers/1/tracks/8/stream"))
                    .header("Authorization", "unexpected")
                    .build()
            )
            .execute()
            .close()
        val audio = request()
        assertNull(audio.getHeader("Authorization"))
        assertEquals("home_music_session=opaque", audio.getHeader("Cookie"))
        ok("""{"items":[],"all_clear":false,"partial":true}""")
        assertFalse(api.attention().clear(true))
        assertNull(request().getHeader("Cookie"))
    }

    @Test
    fun eventFramingAndAuthenticatedStream() = runBlocking {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    ": heartbeat\n\nevent: snapshot\ndata: {\"devices\":[{\"deviceId\":\"test\",\"state\":\"idle\"}]}\n\n"
                )
        )
        val event = withTimeout(3000) { api.events("devices").first() } as Live.Devices
        assertEquals("test", event.items.single().name)
        assertEquals("Bearer privateBearer", request().getHeader("Authorization"))
    }

    private suspend fun rejected(block: suspend () -> Any?) {
        val before = server.requestCount
        val failure = runCatching { block() }.exceptionOrNull()
        assertTrue("应被 require 拒绝", failure is IllegalArgumentException)
        assertEquals(before, server.requestCount)
    }

    @Test
    fun allowlistsNewReadRoots() = runBlocking {
        ok("""{"items":[{"id":"family"}]}""")
        val accounts = api.features.read("home-hub/accounts?include=usage")
        assertEquals(1, accounts.getJSONArray("items").length())
        val accountsCall = request()
        assertEquals("GET", accountsCall.method)
        assertEquals("/api/v1/home-hub/accounts?include=usage", accountsCall.path)
        assertEquals("Bearer privateBearer", accountsCall.getHeader("Authorization"))

        ok("""{"items":[{"email":"a@example.org"}]}""")
        api.features.read("home-hub/antigravity/discovered")
        val discoveredCall = request()
        assertEquals("GET", discoveredCall.method)
        assertEquals("/api/v1/home-hub/antigravity/discovered", discoveredCall.path)

        server.enqueue(json("""{"code":0,"message":"","data":[{"id":7}]}"""))
        val items = api.features.read("media-workbench/items?kind=video&limit=20")
        assertEquals(1, items.getJSONArray("items").length())
        val itemsCall = request()
        assertEquals("GET", itemsCall.method)
        assertEquals("/api/v1/media-workbench/items?kind=video&limit=20", itemsCall.path)
    }

    @Test
    fun allowlistsNewWritePaths() = runBlocking {
        ok("""{"requestId":"req-1"}""")
        val refreshed =
            api.features.write(
                "home-hub/usage/refresh",
                JSONObject().put("accountId", "acc_1"),
                "POST",
            )
        assertEquals("req-1", refreshed.getString("requestId"))
        val refreshCall = request()
        assertEquals("POST", refreshCall.method)
        assertEquals("/api/v1/home-hub/usage/refresh", refreshCall.path)
        assertEquals("acc_1", JSONObject(refreshCall.body.readUtf8()).getString("accountId"))

        ok("""{"id":"42","enabled":false}""")
        val patched =
            api.features.write(
                "home-hub/accounts/42",
                JSONObject().put("enabled", false),
                "PATCH",
            )
        assertFalse(patched.getBoolean("enabled"))
        val patchCall = request()
        assertEquals("PATCH", patchCall.method)
        assertEquals("/api/v1/home-hub/accounts/42", patchCall.path)
        assertNull(patchCall.getHeader("If-Match"))
        val patchBody = JSONObject(patchCall.body.readUtf8())
        assertEquals(false, patchBody.getBoolean("enabled"))
        assertEquals(1, patchBody.length())

        ok("""{"id":"acct_7-A","enabled":true}""")
        api.features.write(
            "home-hub/accounts/acct_7-A",
            JSONObject().put("enabled", true),
            "PATCH",
        )
        assertEquals("/api/v1/home-hub/accounts/acct_7-A", request().path)

        ok("""{"accepted":true}""")
        api.features.write(
            "media-workbench/scan",
            JSONObject().put("libraryId", 3),
            "POST",
        )
        val scanCall = request()
        assertEquals("POST", scanCall.method)
        assertEquals("/api/v1/media-workbench/scan", scanCall.path)
        assertEquals(3, JSONObject(scanCall.body.readUtf8()).getInt("libraryId"))

        server.enqueue(MockResponse().setResponseCode(204))
        val executed =
            api.features.write(
                "media-workbench/execute",
                JSONObject().put("planId", "p-1"),
                "POST",
            )
        assertEquals(0, executed.length())
        val executeCall = request()
        assertEquals("POST", executeCall.method)
        assertEquals("/api/v1/media-workbench/execute", executeCall.path)
        assertEquals("p-1", JSONObject(executeCall.body.readUtf8()).getString("planId"))
    }

    @Test
    fun patchStillAllowsPlaylistWithRevision() = runBlocking {
        val id = "a".repeat(32)
        ok("""{"id":"$id"}""")
        api.features.write(
            "mobile/music/playlists/$id",
            JSONObject().put("name", "新列表").put("revision", 4),
            "PATCH",
        )
        val call = request()
        assertEquals("PATCH", call.method)
        assertEquals("/api/v1/mobile/music/playlists/$id", call.path)
        assertEquals("\"4\"", call.getHeader("If-Match"))
        val body = JSONObject(call.body.readUtf8())
        assertFalse(body.has("revision"))
        assertEquals("新列表", body.getString("name"))
    }

    @Test
    fun rejectsWrongMethodsWithoutNetwork() = runBlocking {
        val body = JSONObject()
        listOf("GET", "PUT", "DELETE", "PATCH").forEach { verb ->
            rejected { api.features.write("home-hub/usage/refresh", body, verb) }
        }
        listOf("GET", "POST", "PUT", "DELETE").forEach { verb ->
            rejected { api.features.write("home-hub/accounts/42", body, verb) }
        }
        listOf("GET", "PUT", "DELETE", "PATCH").forEach { verb ->
            rejected { api.features.write("media-workbench/scan", body, verb) }
            rejected { api.features.write("media-workbench/execute", body, verb) }
        }
        // report-settings 仍只允许 PUT
        listOf("POST", "DELETE", "PATCH").forEach { verb ->
            rejected { api.features.write("mobile/report-settings", body, verb) }
        }
        // PATCH 仍仅限 playlist 与 accounts
        listOf(
                "mobile/music/history",
                "mobile/music/playlists/${"b".repeat(31)}",
                "mobile/playback/sessions",
                "mobile/media/download-preflight",
                "home-hub/usage/overview",
            )
            .forEach { path -> rejected { api.features.write(path, body, "PATCH") } }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun rejectsInvalidWritePathsWithoutNetwork() = runBlocking {
        val body = JSONObject()
        val invalidWrites =
            listOf(
                "home-hub/accounts/../x",
                "home-hub/accounts/a/b",
                "home-hub/accounts/%2e%2e/42",
                "home-hub/accounts/42%2f..%2f1",
                "home-hub/accounts\\42",
                "home-hub/accounts/42#x",
                "home-hub/accounts/",
                "home-hub/accounts",
                "home-hub/accounts/42/",
                "home-hub/accounts/a.b",
                "home-hub/accounts/a b",
                "home-hub/usage/refresh?force=1",
                "home-hub/usage/refresh/extra",
                "home-hub/usage/refreshed",
                "media-workbench/items",
                "media-workbench/items/1",
                "media-workbench/preview/execute",
                "media-workbench/scan/extra",
                "media-workbench/scan?force=1",
                "media-workbench/scanner",
            )
        invalidWrites.forEach { path ->
            rejected { api.features.write(path, body, "POST") }
            rejected { api.features.write(path, body, "PATCH") }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun rejectsInvalidReadsWithoutNetwork() = runBlocking {
        val invalidReads =
            listOf(
                "home-hub/accounts/../x",
                "home-hub/accounts/%2e%2e",
                "home-hub/accounts\\42",
                "home-hub/accounts#x",
                "home-hub/accounts?include=usage#frag",
                "home-hub/accounts/a/b",
                "home-hub/accounts/42",
                "home-hub/accounts2",
                "home-hub/antigravity/discovered/../x",
                "home-hub/antigravity/discovered%2e",
                "home-hub/antigravity/discovered#x",
                "home-hub/antigravity/discovered/extra",
                "home-hub/antigravity/other",
                "media-workbench/items/../x",
                "media-workbench/items%2f..%2fx",
                "media-workbench/items\\x",
                "media-workbench/items#x",
                "media-workbench/items/extra",
                "media-workbench/preview/items",
                "media-workbench/items2",
                "home-hub/usage/refresh",
            )
        invalidReads.forEach { path -> rejected { api.features.read(path) } }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun allowlistsBrushSitesAndDownloaderReads() = runBlocking {
        // 顶层数组响应由 FeatureApi 统一包装为 items，兼容 qbittorrent 列表接口。
        server.enqueue(
            json(
                """{"code":0,"message":"","data":[{"id":12,"name":"下载节点","is_active":true}]}"""
            )
        )
        val instances = api.features.read("qbittorrent")
        assertEquals(1, instances.getJSONArray("items").length())
        val listCall = request()
        assertEquals("GET", listCall.method)
        assertEquals("/api/v1/qbittorrent", listCall.path)
        assertEquals("Bearer privateBearer", listCall.getHeader("Authorization"))

        val paths =
            listOf(
                "brush/overview",
                "brush/tasks?limit=50",
                "brush/candidates",
                "brush/runs",
                "sites",
                "sites/analytics?days=7",
                "sites/runs",
                "sites/12/snapshots",
                "sites/12/runs",
                "sites/12/messages",
                "sites/12/resources",
                "qbittorrent/",
                "qbittorrent/12/torrents",
                "qbittorrent/12/transfer",
                "qbittorrent/12/playback-protection",
                "qbittorrent/12/playback-protection/sources",
            )
        paths.forEach { path ->
            ok("""{"ok":true}""")
            api.features.read(path)
            val call = request()
            assertEquals("GET", call.method)
            assertEquals("/api/v1/$path", call.path)
            assertEquals("Bearer privateBearer", call.getHeader("Authorization"))
        }
    }

    @Test
    fun allowlistsBrushSiteAndDownloaderWrites() = runBlocking {
        val paths =
            listOf(
                "brush/tasks/7/pause",
                "brush/tasks/7/resume",
                "brush/tasks/7/hold",
                "brush/tasks/7/delete",
                "brush/policies/3/scan",
                "brush/policies/3/pause",
                "brush/policies/3/resume",
                "sites/12/test",
                "sites/12/refresh",
                "sites/12/simulate-login",
                "sites/12/check-in",
                "qbittorrent/12/torrents/pause",
                "qbittorrent/12/torrents/resume",
            )
        paths.forEach { path ->
            ok("""{"ok":true}""")
            val result =
                api.features.write(path, JSONObject().put("expected_revision", 1), "POST")
            assertTrue(result.optBoolean("ok"))
            val call = request()
            assertEquals("POST", call.method)
            assertEquals("/api/v1/$path", call.path)
            assertEquals("Bearer privateBearer", call.getHeader("Authorization"))
            assertEquals(1, JSONObject(call.body.readUtf8()).getInt("expected_revision"))
        }

        // 下载器暂停/恢复请求体必须保留 hashes 数组。
        ok("""{"ok":true}""")
        val hash = "a".repeat(40)
        api.features.write(
            "qbittorrent/12/torrents/pause",
            JSONObject().put("hashes", org.json.JSONArray().put(hash)),
            "POST",
        )
        val control = request()
        assertEquals("POST", control.method)
        assertEquals(
            hash,
            JSONObject(control.body.readUtf8()).getJSONArray("hashes").getString(0),
        )
    }

    @Test
    fun rejectsInvalidPhaseFourRoutesWithoutNetwork() = runBlocking {
        val body = JSONObject()
        val writePaths =
            listOf(
                "brush/tasks/7/pause",
                "brush/policies/3/scan",
                "sites/12/check-in",
                "qbittorrent/12/torrents/resume",
            )
        // 写白名单只允许 POST，GET/DELETE/PUT/PATCH 均必须在本地拒绝。
        listOf("GET", "DELETE", "PUT", "PATCH").forEach { verb ->
            writePaths.forEach { path -> rejected { api.features.write(path, body, verb) } }
        }
        val invalidWrites =
            listOf(
                "brush/tasks/abc/pause",
                "brush/tasks/7/pause/extra",
                "brush/tasks/7/../delete",
                "brush/tasks/7/delete#x",
                "brush/tasks/7/delete?force=1",
                "brush/tasks//pause",
                "brush/policies/x/scan",
                "brush/policies/3/run",
                "sites/abc/test",
                "sites/12/test/extra",
                "sites/12/../refresh",
                "sites/12/refresh#frag",
                "sites/12/refresh?force=1",
                "sites/12/delete",
                "qbittorrent/abc/torrents/pause",
                "qbittorrent/12/torrents/pause/extra",
                "qbittorrent/12/torrents/delete",
                "qbittorrent/12/../torrents/pause",
                "qbittorrent/12/torrents/pause#x",
            )
        invalidWrites.forEach { path -> rejected { api.features.write(path, body, "POST") } }

        val invalidReads =
            listOf(
                "brush/overview/extra",
                "brush/overview2",
                "brush/overview#x",
                "brush/tasks/../x",
                "brush/tasks/%2e%2e",
                "brush/policies/3/scan",
                "sites/analytics/extra",
                "sites/analytics#x",
                "sites/abc/snapshots",
                "sites/12/unknown",
                "sites/12/snapshots/extra",
                "sites/12/snapshots#x",
                "sites/12/../runs",
                "sites/12/check-in",
                "sites/runs/extra",
                "qbittorrent/abc/torrents",
                "qbittorrent/12/../torrents",
                "qbittorrent//torrents",
                "qbittorrent/12/playback-protection/extra",
                "qbittorrent/12/playback-protection#x",
                "qbittorrent/12/torrents/pause",
            )
        invalidReads.forEach { path -> rejected { api.features.read(path) } }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun allowlistsPhaseFiveReads() = runBlocking {
        // Phase 5 只读白名单：Docker、受管服务器、通知中心、定时任务与执行日志。
        val paths =
            listOf(
                "docker/endpoints",
                "docker/containers",
                "docker/containers?endpoint_id=3",
                "docker/update-jobs",
                "docker/update-jobs/12",
                "docker/endpoints/3/containers/web.1-logs",
                "docker/endpoints/3/containers/web.1-logs/logs?tail=200",
                "managed-servers",
                "notifications/center",
                "notifications/history",
                "notifications/history?status=failed",
                "notifications/history/42",
                "notifications",
                "notifications/",
                "tasks",
                "tasks/",
                "tasks/7",
                "jobs/history?limit=50",
                "jobs/logs?limit=100",
                "jobs/statuses",
                "jobs/task-options",
            )
        paths.forEach { path ->
            ok("""{"ok":true}""")
            api.features.read(path)
            val call = request()
            assertEquals("GET", call.method)
            assertEquals("/api/v1/$path", call.path)
            assertEquals("Bearer privateBearer", call.getHeader("Authorization"))
        }
    }

    @Test
    fun allowlistsPhaseFiveWritesWithStrictVerbs() = runBlocking {
        // Phase 5 写白名单：严格限定 POST / PUT 方法与精确路径。
        val allowed =
            listOf(
                "POST" to "docker/updates/check",
                "POST" to "docker/update-jobs",
                "POST" to "docker/update-jobs/5/cancel",
                "POST" to "docker/update-jobs/cancel-active",
                "POST" to "docker/endpoints/3/containers/web.1/actions",
                "POST" to "managed-servers/refresh-status",
                "PUT" to "notifications/center/media-subscription",
                "PUT" to "notifications/center/library-playback/playback_started",
                "PUT" to "notifications/center/device-ai/device_online",
                "PUT" to "notifications/center/daily-push/morning_push",
                "PUT" to "notifications/center/task-notifications/brush_daily",
                "POST" to "notifications/7/test",
                "POST" to "notifications/history/9/retry",
                "POST" to "tasks/7/trigger",
                "PUT" to "tasks/7",
            )
        allowed.forEach { (verb, path) ->
            ok("""{"ok":true}""")
            val result = api.features.write(path, JSONObject().put("probe", 1), verb)
            assertTrue(result.optBoolean("ok"))
            val call = request()
            assertEquals(verb, call.method)
            assertEquals("/api/v1/$path", call.path)
            assertEquals("Bearer privateBearer", call.getHeader("Authorization"))
            assertEquals(1, JSONObject(call.body.readUtf8()).getInt("probe"))
        }
    }

    @Test
    fun rejectsPhaseFiveWrongMethodsAndForbiddenRoutesWithoutNetwork() = runBlocking {
        // Phase 5 负面校验：错误方法、终端票据、目录浏览与底层资源增删改必须在本地拦截。
        val body = JSONObject()
        val postPaths =
            listOf(
                "docker/updates/check",
                "docker/update-jobs",
                "docker/update-jobs/5/cancel",
                "docker/update-jobs/cancel-active",
                "docker/endpoints/3/containers/web.1/actions",
                "managed-servers/refresh-status",
                "notifications/7/test",
                "notifications/history/9/retry",
                "tasks/7/trigger",
            )
        listOf("GET", "PUT", "DELETE", "PATCH").forEach { verb ->
            postPaths.forEach { path -> rejected { api.features.write(path, body, verb) } }
        }
        val putPaths =
            listOf(
                "notifications/center/media-subscription",
                "notifications/center/library-playback/playback_started",
                "notifications/center/device-ai/device_online",
                "notifications/center/daily-push/morning_push",
                "notifications/center/task-notifications/brush_daily",
                "tasks/7",
            )
        listOf("GET", "POST", "DELETE", "PATCH").forEach { verb ->
            putPaths.forEach { path -> rejected { api.features.write(path, body, verb) } }
        }
        // 严禁放行的终端票据、目录浏览与底层资源增删改。
        val forbiddenWrites =
            listOf(
                "managed-servers/1/terminal-ticket",
                "managed-servers/1/directories",
                "managed-servers",
                "managed-servers/1",
                "docker/endpoints",
                "docker/endpoints/1",
                "docker/containers",
                "notifications/",
                "notifications",
                "notifications/1",
                "notifications/1/raw",
                "docker/endpoints/1/containers/../actions",
                "docker/endpoints/1/containers/a/actions/extra",
                "notifications/center/media-subscription/extra",
                "notifications/center/library-playback/a.b",
                "notifications/center/device-ai/a.b",
                "notifications/center/daily-push/a.b",
                "notifications/center/task-notifications/a.b",
                "tasks/abc/trigger",
                "tasks/abc",
                "docker/update-jobs/5/cancel/extra",
                "managed-servers/refresh-status?force=1",
            )
        listOf("POST", "PUT", "DELETE", "PATCH").forEach { verb ->
            forbiddenWrites.forEach { path ->
                rejected { api.features.write(path, body, verb) }
            }
        }
        // 严禁放行的只读接口与越界路径。
        val forbiddenReads =
            listOf(
                "managed-servers/1/directories",
                "managed-servers/1",
                "notifications/1/raw",
                "notifications/center/extra",
                "notifications/history/abc",
                "notifications/history/1/extra",
                "docker/endpoints/1",
                "docker/endpoints/1/containers/web.1/actions",
                "docker/endpoints/1/containers/../logs",
                "docker/endpoints/1/containers/%2e%2e",
                "docker/endpoints/1/containers/...",
                "docker/endpoints/1/containers/web.1/logs/extra",
                "docker/update-jobs/abc",
                "docker/update-jobs/1/extra",
                "docker/update-jobs/1/cancel",
                "docker/updates/check",
                "tasks/abc",
                "tasks/1/trigger",
                "jobs/statuses/extra",
                "jobs/history/1",
                "notifications/1/test",
            )
        forbiddenReads.forEach { path -> rejected { api.features.read(path) } }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun allowlistsPhaseSixAccountSecurityReadsAndWrites() = runBlocking {
        // Phase 6 只读白名单：个人资料、外部调用 API 密钥与双重验证状态。
        listOf("users/me", "users/me/api-tokens", "users/me/two-factor").forEach { path ->
            ok("""{"ok":true}""")
            api.features.read(path)
            val call = request()
            assertEquals("GET", call.method)
            assertEquals("/api/v1/$path", call.path)
            assertEquals("Bearer privateBearer", call.getHeader("Authorization"))
        }
        // 只读接口允许携带 query，但不得携带片段。
        ok("""{"items":[]}""")
        api.features.read("users/me/api-tokens?limit=20")
        assertEquals("/api/v1/users/me/api-tokens?limit=20", request().path)

        // Phase 6 写白名单：严格校验 HTTP 方法与完整路径。
        val allowed =
            listOf(
                "PUT" to "users/me",
                "PUT" to "users/me/password",
                "POST" to "users/me/api-tokens",
                "PATCH" to "users/me/api-tokens/12",
                "POST" to "users/me/api-tokens/12/revoke",
                "POST" to "users/me/two-factor/setup",
                "POST" to "users/me/two-factor/enable",
                "POST" to "users/me/two-factor/disable",
                "POST" to "users/me/two-factor/recovery-codes",
                "POST" to "users/me/two-factor/cancel",
            )
        allowed.forEach { (verb, path) ->
            ok("""{"ok":true}""")
            val result = api.features.write(path, JSONObject().put("probe", 1), verb)
            assertTrue(result.optBoolean("ok"))
            val call = request()
            assertEquals(verb, call.method)
            assertEquals("/api/v1/$path", call.path)
            assertEquals("Bearer privateBearer", call.getHeader("Authorization"))
            assertEquals(1, JSONObject(call.body.readUtf8()).getInt("probe"))
        }

        // 吊销接口按契约发送空 JSON 对象。
        ok("""{"status":"revoked"}""")
        val revoked =
            api.features.write("users/me/api-tokens/12/revoke", JSONObject(), "POST")
        assertEquals("revoked", revoked.optString("status"))
        val revokeCall = request()
        assertEquals("POST", revokeCall.method)
        assertEquals("/api/v1/users/me/api-tokens/12/revoke", revokeCall.path)
        assertEquals(0, JSONObject(revokeCall.body.readUtf8()).length())
    }

    @Test
    fun rejectsPhaseSixWrongMethodsAndForbiddenAccountRoutesWithoutNetwork() = runBlocking {
        val body = JSONObject()
        // 每个新增写接口只允许契约指定方法，其余方法必须在本地拦截。
        val writeRoutes =
            listOf(
                Triple("PUT", "users/me", listOf("GET", "POST", "DELETE", "PATCH")),
                Triple("PUT", "users/me/password", listOf("GET", "POST", "DELETE", "PATCH")),
                Triple("POST", "users/me/api-tokens", listOf("GET", "PUT", "DELETE", "PATCH")),
                Triple(
                    "PATCH",
                    "users/me/api-tokens/12",
                    listOf("GET", "POST", "PUT", "DELETE"),
                ),
                Triple(
                    "POST",
                    "users/me/api-tokens/12/revoke",
                    listOf("GET", "PUT", "DELETE", "PATCH"),
                ),
                Triple(
                    "POST",
                    "users/me/two-factor/setup",
                    listOf("GET", "PUT", "DELETE", "PATCH"),
                ),
                Triple(
                    "POST",
                    "users/me/two-factor/enable",
                    listOf("GET", "PUT", "DELETE", "PATCH"),
                ),
                Triple(
                    "POST",
                    "users/me/two-factor/disable",
                    listOf("GET", "PUT", "DELETE", "PATCH"),
                ),
                Triple(
                    "POST",
                    "users/me/two-factor/recovery-codes",
                    listOf("GET", "PUT", "DELETE", "PATCH"),
                ),
                Triple(
                    "POST",
                    "users/me/two-factor/cancel",
                    listOf("GET", "PUT", "DELETE", "PATCH"),
                ),
            )
        writeRoutes.forEach { (_, path, wrongVerbs) ->
            wrongVerbs.forEach { verb -> rejected { api.features.write(path, body, verb) } }
        }
        // 题目要求的典型错误方法组合。
        rejected { api.features.write("users/me", body, "DELETE") }
        rejected { api.features.write("users/me/api-tokens/1", body, "DELETE") }
        rejected { api.features.write("users/me/password", body, "POST") }
        rejected { api.features.write("users/me/api-tokens/1", body, "PUT") }

        // 非法写路径：非数字 ID、额外路径段、管理路由与路径穿越均拒绝。
        val invalidWrites =
            listOf(
                "users/me/api-tokens/abc",
                "users/me/api-tokens/1/delete",
                "users/me/api-tokens/1/revoke/extra",
                "users/me/api-tokens/-1",
                "users/me/api-tokens/1.0",
                "users/me/api-tokens/",
                "users/me/",
                "users/1",
                "users/1/password",
                "users/me/avatar",
                "users/me/two-factor",
                "users/me/two-factor/status",
                "users/me/two-factor/setup/extra",
                "users/me/two-factor/setup?force=1",
                "users/me/api-tokens/1/revoke?force=1",
                "users/me/api-tokens/../12",
                "users/me/api-tokens/%2e%2e/12",
                "users/me/api-tokens/12/../revoke",
                "users/me/password/extra",
                "users/me\\password",
                "system/config",
                "system/ocr",
                "proxy-pools",
                "users/me/api-tokens/12#frag",
            )
        invalidWrites.forEach { path ->
            listOf("PUT", "POST", "PATCH", "DELETE").forEach { verb ->
                rejected { api.features.write(path, body, verb) }
            }
        }
        // 题目要求的典型非法路径。
        listOf("users/me/api-tokens/abc", "users/me/api-tokens/1/delete", "users/1", "system/ocr")
            .forEach { path ->
                rejected { api.features.read(path) }
            }

        // 非法只读路径：子路径、未知入口、管理路由与路径穿越均拒绝。
        val invalidReads =
            listOf(
                "users",
                "users/",
                "users/1",
                "users/me/",
                "users/me/avatar",
                "users/me/password",
                "users/me/api-tokens/",
                "users/me/api-tokens/12",
                "users/me/api-tokens/abc",
                "users/me/api-tokens/12/revoke",
                "users/me/two-factor/setup",
                "users/me/two-factor/extra",
                "users/me?extra=1#frag",
                "users/me#frag",
                "users/me/../system/config",
                "users/me/%2e%2e/system",
                "system/config",
                "system/ocr",
                "proxy-pools",
                "users/../users/me",
            )
        invalidReads.forEach { path -> rejected { api.features.read(path) } }
        assertEquals(0, server.requestCount)
    }
}
