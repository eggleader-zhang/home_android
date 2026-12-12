package com.eggleader.home.network

import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReleasesTest {
    private val bytes = "ABCDEF".toByteArray()
    private val digest = MessageDigest.getInstance("SHA-256").digest(bytes).hexDigest()
    private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private fun encode(data: ByteArray) = Base64.getEncoder().encodeToString(data)
    private fun catalog(cert: String = RELEASE_SIGNER): JSONObject {
        val text = JSONObject().put("package","com.eggleader.home").put("certificate", cert)
            .put("versionCode",4).put("version","1.1.1").put("channel","stable")
            .put("size",bytes.size).put("sha256",digest).put("minSdk",26)
            .put("notes","版本变更").put("issued",50).put("expires",100)
            .toString().toByteArray()
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(keys.private)
            update(text)
        }.sign()
        return JSONObject().put("signature",encode(sig)).put("payload",encode(text))
    }
    private fun decode(json: JSONObject, now: Long = 80) = parseRelease(json, encode(keys.public.encoded), now)

    @Test fun signedPayloadBindsTimeAndIdentity() {
        assertEquals("1.1.1", decode(catalog()).version)
        assertThrows(IllegalArgumentException::class.java) { decode(catalog(), 100) }
        assertThrows(IllegalArgumentException::class.java) { decode(catalog(), 49) }
        assertThrows(IllegalArgumentException::class.java) { decode(catalog("a".repeat(64))) }
        assertThrows(IllegalArgumentException::class.java) { decode(catalog().put("payload", encode(bytes))) }
        assertThrows(IllegalArgumentException::class.java) { parseRelease(catalog(), now=80) }
    }

    @Test fun verifiedRangeAndCorruptContent() {
        val file = File.createTempFile("apk",".part")
        try {
            MockWebServer().use { server ->
                server.start()
                val root = server.url("/").toString().trimEnd('/')
                val client = OkHttpClient()
                val release = decode(catalog())
                val tag = "\"$digest\""
                file.writeText("ABC")
                server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag",tag)
                    .setHeader("Content-Range","bytes 3-5/6").setBody("DEF"))
                runBlocking { fetchApk(client, root, "test", release, file) {} }
                val request = server.takeRequest()
                assertEquals("bytes=3-",request.getHeader("Range"))
                assertEquals(tag,request.getHeader("If-Range"))
                assertEquals("Bearer test",request.getHeader("Authorization"))
                assertTrue(validApk(file, release))
                server.enqueue(MockResponse().setHeader("ETag",tag).setBody("BCDEFG"))
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { fetchApk(client, root, "test", release, file) {} }
                }
                assertFalse(file.exists())
                file.writeText("ABC")
                server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag",tag)
                    .setHeader("Content-Range","bytes 2-5/6").setBody("CDEF"))
                assertThrows(java.io.IOException::class.java) {
                    runBlocking { fetchApk(client, root, "test", release, file) {} }
                }
                assertEquals("ABC", file.readText())
            }
        } finally { file.delete() }
    }
}
