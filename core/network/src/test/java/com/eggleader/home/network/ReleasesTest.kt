package com.eggleader.home.network

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReleasesTest {
    private fun asset(name: String, url: String = "https://example.com/$name", size: Long = 100) =
        ReleaseAsset(name, url, size)

    private fun releaseJson(
        tag: String = "v2.2.0",
        body: String? = "  修复若干问题  ",
        assets: List<JSONObject> = listOf(
            JSONObject()
                .put("name", "home-android-2.2.0.apk")
                .put("browser_download_url", "https://example.com/home-android-2.2.0.apk")
                .put("size", 1234),
            JSONObject()
                .put("name", "SHA256SUMS")
                .put("browser_download_url", "https://example.com/SHA256SUMS")
                .put("size", 80),
        ),
    ): JSONObject =
        JSONObject().apply {
            put("tag_name", tag)
            if (body == null) put("body", JSONObject.NULL) else put("body", body)
            put("assets", JSONArray(assets))
        }

    @Test
    fun parsesGitHubReleaseAndFallsBackToTagName() {
        val hash = "a".repeat(64)
        val parsed = parseGitHubRelease(releaseJson(), "$hash  home-android-2.2.0.apk\n")
        assertEquals("2.2.0", parsed.version)
        assertEquals("v2.2.0", parsed.tag)
        assertEquals("修复若干问题", parsed.notes)
        assertEquals("home-android-2.2.0.apk", parsed.asset.name)
        assertEquals(1234L, parsed.size)
        assertEquals(hash, parsed.sha256)

        // 无 body 或空白 body 时，更新说明降级为 tag_name。
        val noBody = parseGitHubRelease(releaseJson(body = null))
        assertEquals("v2.2.0", noBody.notes)
        val blankBody = parseGitHubRelease(releaseJson(body = "   "))
        assertEquals("v2.2.0", blankBody.notes)

        // 无校验文件时跳过 SHA-256 强制校验。
        val noChecksum = parseGitHubRelease(releaseJson(), null)
        assertNull(noChecksum.sha256)

        // 校验文件存在但未匹配目标 APK 时同样视为无期望摘要。
        val mismatch = parseGitHubRelease(releaseJson(), "$hash  other.apk\n")
        assertNull(mismatch.sha256)
    }

    @Test
    fun rejectsReleaseWithoutApkAsset() {
        val json =
            releaseJson(
                assets = listOf(
                    JSONObject()
                        .put("name", "SHA256SUMS")
                        .put("browser_download_url", "https://example.com/SHA256SUMS")
                )
            )
        assertThrows(IllegalArgumentException::class.java) { parseGitHubRelease(json) }
    }

    @Test
    fun comparesSemanticVersionsSegmentBySegment() {
        assertTrue(compareVersions("2.1.0", "2.2.0") < 0)
        assertTrue(compareVersions("2.2.0", "2.1.0") > 0)
        assertTrue(compareVersions("2.10.0", "2.2.0") > 0)
        assertEquals(0, compareVersions("v2.2.0", "2.2.0"))
        assertEquals(0, compareVersions("2.2", "2.2.0"))
        assertTrue(compareVersions("v2.10.1-beta", "2.2.0") > 0)
        assertTrue(compareVersions("2.2.0-rc1", "2.2.0") == 0)
        assertTrue(compareVersions("3.0.0", "2.99.99") > 0)
        assertEquals(listOf(2, 10, 1), parseVersion("v2.10.1-beta"))
        assertEquals(listOf(2, 2, 0), parseVersion("V2.2.0+build"))
        assertTrue(parseVersion("not-a-version").isEmpty())
    }

    @Test
    fun selectsApkAssetWithPriorityAndFallback() {
        // 优先选择文件名含 release 且不含 debug/androidTest 的 APK。
        val preferred =
            selectApkAsset(
                listOf(
                    asset("home-android-2.2.0-debug.apk"),
                    asset("home-android-2.2.0-androidTest.apk"),
                    asset("home-android-2.2.0-universal.apk"),
                    asset("home-android-2.2.0-release.apk"),
                    asset("SHA256SUMS"),
                )
            )
        assertEquals("home-android-2.2.0-release.apk", preferred?.name)

        // 其次选择不含 debug/androidTest 的普通 APK。
        val clean =
            selectApkAsset(
                listOf(
                    asset("app-debug.apk"),
                    asset("home-android-2.2.0.apk"),
                )
            )
        assertEquals("home-android-2.2.0.apk", clean?.name)

        // 全部包含 debug/androidTest 时兜底取第一个 APK。
        val fallback =
            selectApkAsset(
                listOf(
                    asset("home-android-debug.apk"),
                    asset("home-android-androidTest.apk"),
                )
            )
        assertEquals("home-android-debug.apk", fallback?.name)

        // 非 APK 资产与空列表返回 null。
        assertNull(selectApkAsset(listOf(asset("SHA256SUMS"), asset("notes.txt"))))
        assertNull(selectApkAsset(emptyList()))
    }

    @Test
    fun parsesSha256SumsFormatsAndRejectsInvalidContent() {
        val hash = "0123456789abcdef".repeat(4)
        val upper = hash.uppercase()
        // 标准两空格格式。
        assertEquals(
            hash,
            parseSha256Sums("$hash  home-android-2.2.0.apk\n", "home-android-2.2.0.apk"),
        )
        // 带星号格式。
        assertEquals(
            hash,
            parseSha256Sums("${upper} *home-android-2.2.0.apk\n", "home-android-2.2.0.apk"),
        )
        // 多行多文件匹配目标文件名。
        val multiple =
            "${"1".repeat(64)}  other.apk\n$hash  home-android-2.2.0.apk\n"
        assertEquals(hash, parseSha256Sums(multiple, "home-android-2.2.0.apk"))
        // 单行纯哈希。
        assertEquals(hash, parseSha256Sums("$upper\n", "home-android-2.2.0.apk"))
        // 无效内容与不匹配文件名返回 null。
        assertNull(parseSha256Sums("not-a-hash  home-android-2.2.0.apk", "home-android-2.2.0.apk"))
        assertNull(parseSha256Sums("$hash  other.apk", "home-android-2.2.0.apk"))
        assertNull(parseSha256Sums("", "home-android-2.2.0.apk"))
        assertNull(parseSha256Sums("${"z".repeat(64)}  home-android-2.2.0.apk", "home-android-2.2.0.apk"))
    }

    @Test
    fun fetchesLatestReleaseWithGitHubHeadersAndChecksum() {
        val bytes = "APK-CONTENT".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).hexDigest()
        MockWebServer().use { server ->
            server.start()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        return when (request.requestUrl?.encodedPath) {
                            "/latest" ->
                                MockResponse()
                                    .setHeader("Content-Type", "application/json")
                                    .setBody(
                                        releaseJson(
                                            assets = listOf(
                                                JSONObject()
                                                    .put("name", "home-android-2.2.0.apk")
                                                    .put(
                                                        "browser_download_url",
                                                        server.url("/download/home-android-2.2.0.apk").toString(),
                                                    )
                                                    .put("size", bytes.size),
                                                JSONObject()
                                                    .put("name", "SHA256SUMS")
                                                    .put(
                                                        "browser_download_url",
                                                        server.url("/SHA256SUMS").toString(),
                                                    ),
                                            )
                                        ).toString()
                                    )
                            "/SHA256SUMS" ->
                                MockResponse().setBody("$hash  home-android-2.2.0.apk\n")
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }
            val info =
                runBlocking {
                    fetchLatestRelease(
                        OkHttpClient(),
                        server.url("/latest").toString(),
                    )
                }
            assertEquals("2.2.0", info.version)
            assertEquals(hash, info.sha256)
            assertEquals(bytes.size.toLong(), info.size)
            val first = server.takeRequest()
            assertEquals("application/vnd.github+json", first.getHeader("Accept"))
            assertEquals("egg-home-android", first.getHeader("User-Agent"))
        }
    }

    @Test
    fun rejectsUnknownLengthReleaseWithoutReadingBeyondLimit() {
        val client = oversizedResponse(2 * 1024 * 1024)
        val error = assertThrows(IOException::class.java) {
            runBlocking { fetchLatestRelease(client) }
        }
        assertEquals("更新信息过大", error.message)
    }

    @Test
    fun stopsOversizedApkBeforeWritingTheRemainder() {
        val info = parseGitHubRelease(releaseJson())
        val directory = createTempDirectory("release-test-").toFile()
        val target = File(directory, info.asset.name)
        try {
            target.writeText("previous")
            val error = assertThrows(IOException::class.java) {
                runBlocking { downloadApk(oversizedResponse(info.size.toInt()), info, target) {} }
            }
            assertEquals("安装包大小与发布信息不一致", error.message)
            assertEquals("previous", target.readText())
            assertFalse(File(directory, target.name + ".part").exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    // 无 Content-Length 的响应。超过上限后再读一次，就能区分主动中止与读完整个流。
    private fun oversizedResponse(limit: Int): OkHttpClient {
        val bytes = Buffer().write(ByteArray(limit + 1))
        val source = object : ForwardingSource(bytes) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (bytes.exhausted()) throw IOException("不应继续读取响应")
                return super.read(sink, byteCount)
            }
        }
        return OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(source.buffer().asResponseBody())
                .build()
        }.build()
    }

    @Test
    fun streamsDownloadAtomicallyAndVerifiesChecksum() {
        val bytes = "APK-BYTES".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).hexDigest()
        val directory = createTempDirectory("release-test-").toFile()
        val target = File(directory, "home-android-2.2.0.apk")
        try {
            MockWebServer().use { server ->
                server.start()
                val asset =
                    ReleaseAsset(
                        "home-android-2.2.0.apk",
                        server.url("/download/home-android-2.2.0.apk").toString(),
                        bytes.size.toLong(),
                    )
                val good = AndroidRelease("2.2.0", "v2.2.0", "说明", asset, hash, bytes.size.toLong())
                server.enqueue(MockResponse().setBody(okio.Buffer().write(bytes)))
                val progress = mutableListOf<Int>()
                runBlocking {
                    downloadApk(OkHttpClient(), good, target) { progress.add(it) }
                }
                assertTrue(target.isFile)
                assertArrayEquals(bytes, target.readBytes())
                assertFalse(File(directory, target.name + ".part").exists())
                assertEquals(100, progress.last())
                assertTrue(validApk(target, good))

                // SHA-256 不一致时删除临时文件并抛出清晰错误。
                target.delete()
                server.enqueue(MockResponse().setBody("WRONG"))
                val bad = good.copy(sha256 = hash, size = "WRONG".length.toLong())
                val error =
                    assertThrows(IOException::class.java) {
                        runBlocking {
                            downloadApk(OkHttpClient(), bad, target) {}
                        }
                    }
                assertTrue(error.message.orEmpty().contains("SHA-256"))
                assertFalse(target.exists())
                assertFalse(File(directory, target.name + ".part").exists())
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}
