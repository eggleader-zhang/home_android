package com.eggleader.home.network

import java.io.File
import java.io.IOException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

private const val CATALOG_KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEGBlGRJz0Cj8W25YJWnoAapq27DiJKAcS1MntTV2j7807UvXdaxhJ3/6lVBfYmC1C0kuxJw2bua3VeWJ5M794Mg=="
const val RELEASE_SIGNER = "ccb6c6c4537abec1147f45c64eda1da693c210d313ae35542618b98ce3c66c8f"

data class AndroidRelease(
    val code: Int,
    val version: String,
    val notes: String,
    val sha256: String,
    val size: Long,
    val expires: Long,
    val minimum: Int,
)

internal fun parseRelease(
    envelope: JSONObject,
    key: String = CATALOG_KEY,
    now: Long = System.currentTimeMillis() / 1000,
): AndroidRelease {
    val decoder = Base64.getDecoder()
    val payload = decoder.decode(envelope.getString("payload"))
    require(payload.size in 1..24576)
    val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decoder.decode(key)))
    val check = Signature.getInstance("SHA256withECDSA").apply {
        initVerify(pub)
        update(payload)
    }
    require(check.verify(decoder.decode(envelope.getString("signature"))))
    val json = JSONObject(payload.toString(Charsets.UTF_8))
    require(json.getString("package") == "com.eggleader.home")
    require(json.getString("certificate") == RELEASE_SIGNER && json.getString("channel") == "stable")
    val issued = json.getLong("issued")
    val expires = json.getLong("expires")
    require(issued in 1..now && expires > now && expires - issued <= 366L * 86400)
    return AndroidRelease(
        json.getInt("versionCode"), json.getString("version"), json.getString("notes"),
        json.getString("sha256"), json.getLong("size"), expires, json.getInt("minSdk")
    ).also {
        require(it.code > 0 && it.size in 1..536870912L && it.minimum >= 26)
        require(it.sha256.matches(Regex("[0-9a-f]{64}")))
        require(it.version.matches(Regex("[0-9]+[.][0-9]+[.][0-9]+")) && it.notes.length <= 4000)
    }
}

fun ByteArray.hexDigest(): String = joinToString("") { "%02x".format(it) }

fun validApk(file: File, info: AndroidRelease): Boolean {
    if (!file.isFile || file.length() != info.size) return false
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val bytes = ByteArray(65536)
        while (true) {
            val n = input.read(bytes)
            if (n < 0) break
            digest.update(bytes, 0, n)
        }
    }
    return digest.digest().hexDigest() == info.sha256
}

internal suspend fun fetchApk(
    http: OkHttpClient, origin: String, token: String, info: AndroidRelease, file: File,
    progress: (Int) -> Unit,
) = withContext(Dispatchers.IO) {
    val start = file.length().takeIf { it in 1 until info.size } ?: 0L
    val tag = "\"${info.sha256}\""
    val request = Request.Builder().url("$origin/api/v1/mobile/releases/${info.sha256}/apk")
        .header("Authorization", "Bearer $token").header("Accept-Encoding", "identity")
        .apply {
            if (start > 0) header("Range", "bytes=$start-").header("If-Range", tag)
        }.build()
    http.newCall(request).execute().use { res ->
        val append = res.code == 206 && start > 0 &&
            res.header("Content-Range") == "bytes $start-${info.size - 1}/${info.size}"
        if (res.code != 200 && !append) throw IOException("更新目录已变化或不可用")
        require(res.header("ETag") == tag)
        var done = if (append) start else 0L
        require(res.body?.contentLength() == info.size - done)
        res.body!!.byteStream().use { input ->
            java.io.FileOutputStream(file, append).use { out ->
                val block = ByteArray(65536)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(block)
                    if (n < 0) break
                    require(done + n <= info.size)
                    out.write(block, 0, n)
                    done += n
                    progress((done * 100 / info.size).toInt())
                }
                if (done != info.size) throw IOException("文件未完成")
                out.fd.sync()
            }
        }
    }
    if (!validApk(file, info)) {
        file.delete()
        throw IllegalArgumentException("安装包校验失败")
    }
}
