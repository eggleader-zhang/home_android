package com.eggleader.home.network

import com.eggleader.home.model.*
import java.security.*
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SyncTest {
    private val pair =
        KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
    private val id =
        MessageDigest.getInstance("SHA-256").digest(pair.public.encoded).joinToString("") {
            "%02x".format(it)
        }
    private val key = Base64.getEncoder().encodeToString(pair.public.encoded)

    private fun sign(info: JSONObject): JSONObject {
        val raw = info.put("instance", id).toString().toByteArray()
        val sig =
            Signature.getInstance("SHA256withECDSA").run {
                initSign(pair.private)
                update(raw)
                sign()
            }
        return JSONObject()
            .put("payload", Base64.getEncoder().encodeToString(raw))
            .put("signature", Base64.getEncoder().encodeToString(sig))
    }

    @Test
    fun boundToHostInstanceAndChallenge() {
        val host = "https://family.test"
        val info =
            JSONObject()
                .put("origin", host)
                .put("nonce", "123")
                .put("kind", "probe")
                .put("expires", 115)
        val signed = sign(info)
        fun valid(
            origin: String = host,
            nonce: String = "123",
            instance: String = id,
            time: Long = 90,
        ) = runCatching {
            verifiedProof(signed, key, instance, origin, "probe", time, nonce)
        }
            .isSuccess
        assertTrue(valid())
        assertFalse(valid(time = 116))
        assertFalse(valid(origin = "https://foreign.test"))
        assertFalse(valid(instance = "0".repeat(64)))
        assertFalse(valid(nonce = "other"))
        signed.put(
            "payload",
            Base64.getEncoder().encodeToString(info.put("expires", 120).toString().toByteArray()),
        )
        assertFalse(valid())
    }

    @Test
    fun onlyAnonymousProbesThenTicketReachTheSecondary() =
        runBlocking<Unit> {
            val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
            val ssl = HandshakeCertificates.Builder().heldCertificate(cert).build()
            val trust =
                HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
            val servers =
                List(2) {
                    MockWebServer().apply {
                        useHttps(ssl.sslSocketFactory(), false)
                        start()
                    }
                }
            try {
                val (primary, backup) = servers
                val host = primary.url("/").toString().trimEnd('/')
                val other = backup.url("/").toString().trimEnd('/')
                val now = System.currentTimeMillis() / 1000
                fun ok(data: JSONObject) =
                    MockResponse()
                        .setHeader("Content-Type", "application/json")
                        .setBody(JSONObject().put("code", 0).put("data", data).toString())
                primary.enqueue(
                    ok(
                        JSONObject()
                            .put("version", 1)
                            .put("unified_push", false)
                            .put("features", JSONObject().put("routes", 1))
                            .put("instance_id", id)
                            .put("route_key", key)
                    )
                )
                primary.enqueue(
                    ok(
                        sign(
                            JSONObject()
                                .put("origin", host)
                                .put("kind", "routes")
                                .put("version", 1)
                                .put("origins", org.json.JSONArray(listOf(other, host)))
                                .put("expires", now + 600)
                        )
                    )
                )
                primary.enqueue(MockResponse().setResponseCode(503))
                primary.enqueue(
                    ok(
                        JSONObject()
                            .put("origin", other)
                            .put("expires", now + 230)
                            .put("ticket", "boundTicket")
                    )
                )
                backup.dispatcher =
                    object : Dispatcher() {
                        override fun dispatch(request: RecordedRequest): MockResponse {
                            val nonce = request.requestUrl?.queryParameter("nonce")
                            return if (nonce != null)
                                ok(
                                    sign(
                                        JSONObject()
                                            .put("origin", other)
                                            .put("kind", "probe")
                                            .put("nonce", nonce)
                                            .put("expires", now + 30)
                                    )
                                )
                            else
                                ok(
                                    JSONObject()
                                        .put("items", org.json.JSONArray())
                                        .put("partial", false)
                                        .put("all_clear", true)
                                )
                        }
                    }
                val client =
                    Transport(
                        host,
                        OkHttpClient.Builder()
                            .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
                            .build(),
                    )
                val api = HomeApi(client) { "primaryBearer" }
                client.capabilities()
                api.paths.check(true)
                assertTrue(api.paths.connection.value.secondary)
                assertTrue(api.attention().allClear)
                assertEquals(3, backup.requestCount)
                repeat(2) {
                    val req = backup.takeRequest()
                    assertNull(req.getHeader("Authorization"))
                    assertNull(req.getHeader("Cookie"))
                }
                val request = backup.takeRequest()
                assertEquals("Bearer boundTicket", request.getHeader("Authorization"))
                assertEquals("/api/v1/mobile/read/attention", request.path)
                assertNull(request.getHeader("Cookie"))
                api.paths.clear()
            } finally {
                servers.forEach { it.shutdown() }
            }
        }

    @Test
    fun keepsUnknownCardsAndRejectsDuplicates() {
        val old =
            CardLayout(8, listOf(HomeCard("future"), HomeCard("music"), HomeCard("music", true)))
                .normalize()
        val next = old.move("music", -1).edit(HomeCard("attention", hidden = true))
        assertEquals("music", next.cards.first().id)
        assertEquals(next, next.toJson().toLayout())
        assertEquals(1, next.cards.count { it.id == "future" })
        assertEquals(1, next.cards.count { it.id == "music" })
    }
}
