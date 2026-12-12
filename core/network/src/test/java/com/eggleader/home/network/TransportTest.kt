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
}
