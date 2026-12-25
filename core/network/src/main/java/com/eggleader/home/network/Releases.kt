package com.eggleader.home.network

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** 固定更新仓库：在线检查更新与发布页跳转都指向该 GitHub 仓库。 */
const val RELEASE_REPOSITORY = "eggleader-zhang/home_android"

/** GitHub Releases 发布页地址，供设置页「发布页」入口跳转。 */
const val RELEASES = "https://github.com/eggleader-zhang/home_android/releases"

/** GitHub 最新 Release 查询接口。 */
const val GITHUB_LATEST_RELEASE =
    "https://api.github.com/repos/eggleader-zhang/home_android/releases/latest"

private const val GITHUB_ACCEPT = "application/vnd.github+json"
private const val GITHUB_USER_AGENT = "egg-home-android"
private const val MAX_JSON_BYTES = 2L * 1024 * 1024
private const val MAX_CHECKSUM_BYTES = 1024L * 1024

/** GitHub Release 中的单个发布资产。 */
data class ReleaseAsset(
    val name: String,
    val url: String,
    val size: Long,
)

/** 应用更新信息：由 GitHub Release 与可选校验文件解析得到。 */
data class AndroidRelease(
    val version: String,
    val tag: String,
    val notes: String,
    val asset: ReleaseAsset,
    val sha256: String?,
    val size: Long,
)

/**
 * 独立 GitHub 请求客户端：开启重定向以支持 GitHub Releases 跳转到 CDN，
 * 禁用 Cookie 且不添加任何认证拦截器，绝不附带内网后端 Token 或 Cookie。
 */
val GITHUB_HTTP: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .cookieJar(CookieJar.NO_COOKIES)
        .retryOnConnectionFailure(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
}

/** 提取版本号中的主、次、修订数字段，忽略前缀 v 与预发布/构建后缀。 */
fun parseVersion(value: String): List<Int> {
    val match =
        Regex("^[vV]?\\s*(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?")
            .find(value.trim()) ?: return emptyList()
    return (1..3).mapNotNull { index ->
        match.groupValues[index].takeIf { it.isNotEmpty() }?.toIntOrNull()
    }
}

/**
 * 逐段按整数比较两个版本号：
 * 返回值大于 0 表示 candidate 更新，等于 0 表示相同，小于 0 表示更旧。
 * 无法解析的候选版本视为不高于当前版本，无法解析的当前版本则允许候选更新。
 */
fun compareVersions(candidate: String, current: String): Int {
    val left = parseVersion(candidate)
    val right = parseVersion(current)
    if (left.isEmpty() && right.isEmpty()) return 0
    if (left.isEmpty()) return -1
    if (right.isEmpty()) return 1
    val size = maxOf(left.size, right.size)
    for (index in 0 until size) {
        val a = left.getOrElse(index) { 0 }
        val b = right.getOrElse(index) { 0 }
        if (a != b) return a.compareTo(b)
    }
    return 0
}

/** 判断候选版本是否严格大于当前版本。 */
fun isNewerVersion(candidate: String, current: String): Boolean =
    compareVersions(candidate, current) > 0

/** 解析 GitHub Release 的 assets 数组，忽略缺少名称或下载地址的无效资产。 */
internal fun parseReleaseAssets(array: JSONArray?): List<ReleaseAsset> {
    if (array == null) return emptyList()
    val result = mutableListOf<ReleaseAsset>()
    for (index in 0 until array.length()) {
        val item = array.optJSONObject(index) ?: continue
        val name = item.optString("name", "").trim()
        val url = item.optString("browser_download_url", "").trim()
        if (name.isEmpty() || url.isEmpty()) continue
        result.add(ReleaseAsset(name, url, item.optLong("size", 0L).coerceAtLeast(0L)))
    }
    return result
}

/**
 * 挑选 APK 安装包：
 * 优先文件名含 release 且不含 debug/androidTest 的 APK，
 * 其次不含 debug/androidTest 的 APK，最后兜底第一个 APK。
 */
fun selectApkAsset(assets: List<ReleaseAsset>): ReleaseAsset? {
    val apks =
        assets.filter {
            it.url.isNotBlank() &&
                it.name.endsWith(".apk", ignoreCase = true)
        }
    if (apks.isEmpty()) return null
    val clean =
        apks.filter {
            !it.name.contains("debug", ignoreCase = true) &&
                !it.name.contains("androidTest", ignoreCase = true)
        }
    return clean.firstOrNull { it.name.contains("release", ignoreCase = true) }
        ?: clean.firstOrNull()
        ?: apks.first()
}

/** 选取 Release 中的 SHA-256 校验文件：名为 SHA256SUMS 或以 .sha256 结尾。 */
fun selectChecksumAsset(assets: List<ReleaseAsset>): ReleaseAsset? =
    assets.firstOrNull {
        it.url.isNotBlank() &&
            (it.name.equals("SHA256SUMS", ignoreCase = true) ||
                it.name.endsWith(".sha256", ignoreCase = true))
    }

/**
 * 解析 SHA256SUMS 文本中目标 APK 对应的 SHA-256：
 * 兼容 `<hash>  <filename>`、`<hash> *<filename>` 与单行纯 `<hash>`；
 * 文件名不匹配或内容无效时返回 null。
 */
fun parseSha256Sums(text: String, apkName: String): String? {
    val raw = text.trim()
    if (raw.isEmpty()) return null
    if (Regex("^[0-9a-fA-F]{64}$").matches(raw)) return raw.lowercase(Locale.ROOT)
    val target = apkName.trim().substringAfterLast('/').substringAfterLast('\\')
    if (target.isEmpty()) return null
    val linePattern = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+?)\\s*$")
    for (line in raw.lines()) {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) continue
        val match = linePattern.matchEntire(trimmed) ?: continue
        val hash = match.groupValues[1]
        val file =
            match.groupValues[2].trim().substringAfterLast('/').substringAfterLast('\\')
        if (file == target) return hash.lowercase(Locale.ROOT)
    }
    return null
}

/**
 * 解析 GitHub Release JSON：tag_name 作为版本来源，body 作为更新说明，
 * 空 body 降级为 tag_name；校验文件缺失或未匹配时 sha256 为 null。
 */
fun parseGitHubRelease(json: JSONObject, checksumText: String? = null): AndroidRelease {
    val tag =
        if (json.isNull("tag_name")) "" else json.optString("tag_name", "").trim()
    require(tag.isNotEmpty()) { "发布信息缺少版本标签" }
    val version = tag.removePrefix("v").removePrefix("V")
    val body = if (json.isNull("body")) "" else json.optString("body", "").trim()
    val notes = body.ifEmpty { tag }
    val assets = parseReleaseAssets(json.optJSONArray("assets"))
    val apk = selectApkAsset(assets) ?: throw IllegalArgumentException("发布中未找到 APK 安装包")
    val checksum =
        checksumText?.let { parseSha256Sums(it, apk.name) }
    val size = apk.size.takeIf { it > 0 } ?: 0L
    return AndroidRelease(version, tag, notes, apk, checksum, size)
}

/** 构造携带 GitHub API 必需请求头的请求。 */
private fun githubRequest(url: String): Request =
    Request.Builder()
        .url(url)
        .header("Accept", GITHUB_ACCEPT)
        .header("User-Agent", GITHUB_USER_AGENT)
        .build()

/** 读取受限长度的响应文本，超过上限时直接报错避免占用过多内存。 */
private fun okhttp3.Response.limitedText(limit: Long, what: String): String {
    val payload = body ?: throw IOException("${what}为空")
    if (payload.contentLength() > limit) throw IOException("${what}过大")
    val source = payload.source()
    // 分块传输和自动解压后可能没有 Content-Length，在解码前检查实际字节数。
    if (source.request(limit + 1)) throw IOException("${what}过大")
    return source.readUtf8()
}

/**
 * 从 GitHub Releases 查询最新版本：
 * 先读取 latest release，再在存在 SHA256SUMS / .sha256 资产时拉取并解析校验和。
 */
suspend fun fetchLatestRelease(
    client: OkHttpClient = GITHUB_HTTP,
    endpoint: String = GITHUB_LATEST_RELEASE,
): AndroidRelease = withContext(Dispatchers.IO) {
    val jsonText =
        client.newCall(githubRequest(endpoint)).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("检查 GitHub Releases 失败（HTTP ${response.code}）")
            }
            response.limitedText(MAX_JSON_BYTES, "更新信息")
        }
    val json = JSONObject(jsonText)
    val assets = parseReleaseAssets(json.optJSONArray("assets"))
    val checksumText =
        selectChecksumAsset(assets)?.let { checksum ->
            client.newCall(githubRequest(checksum.url)).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("拉取校验文件失败（HTTP ${response.code}）")
                }
                response.limitedText(MAX_CHECKSUM_BYTES, "校验文件")
            }
        }
    parseGitHubRelease(json, checksumText)
}

/** 计算文件 SHA-256，返回小写十六进制字符串。 */
fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(65536)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().hexDigest()
}

/** 校验下载后的 APK：文件大小与可选 SHA-256；无校验文件时仅校验大小。 */
fun validApk(file: File, info: AndroidRelease): Boolean {
    if (!file.isFile) return false
    if (info.size > 0 && file.length() != info.size) return false
    val expected = info.sha256?.takeIf { it.isNotBlank() } ?: return true
    return sha256Of(file).equals(expected, ignoreCase = true)
}

/**
 * 流式下载 GitHub Release APK 到目标路径：
 * 先写入同目录 `.part` 临时文件，校验大小与 SHA-256 后原子替换目标文件，
 * 失败时清理 `.part`，并通过 progress 回调 0..100 的下载进度。
 */
suspend fun downloadApk(
    client: OkHttpClient = GITHUB_HTTP,
    info: AndroidRelease,
    target: File,
    progress: (Int) -> Unit,
) = withContext(Dispatchers.IO) {
    val folder = target.parentFile ?: throw IOException("更新目录不可用")
    if (!folder.exists() && !folder.mkdirs()) throw IOException("无法创建更新目录")
    val part = File(folder, target.name + ".part")
    if (part.exists()) part.delete()
    val request =
        githubRequest(info.asset.url)
            .newBuilder()
            .header("Accept-Encoding", "identity")
            .build()
    try {
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("下载 GitHub Release 安装包失败（HTTP ${response.code}）")
            }
            val body = response.body ?: throw IOException("安装包内容为空")
            val total =
                when {
                    info.size > 0 -> info.size
                    body.contentLength() > 0 -> body.contentLength()
                    else -> -1L
                }
            var done = 0L
            progress(0)
            body.byteStream().use { input ->
                FileOutputStream(part).use { output ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (info.size > 0 && count > info.size - done)
                            throw IOException("安装包大小与发布信息不一致")
                        output.write(buffer, 0, count)
                        done += count
                        if (total > 0) {
                            val value = ((done * 100) / total).coerceIn(0, 100).toInt()
                            progress(value)
                        }
                    }
                    output.fd.sync()
                }
            }
            if (info.size > 0 && done != info.size) {
                throw IOException("安装包大小与发布信息不一致")
            }
            val expected = info.sha256?.takeIf { it.isNotBlank() }
            if (expected != null && !sha256Of(part).equals(expected, ignoreCase = true)) {
                throw IOException("安装包 SHA-256 校验失败")
            }
            progress(100)
            if (target.exists() && !target.delete()) throw IOException("无法替换旧安装包")
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
        }
    } catch (e: Exception) {
        part.delete()
        throw e
    }
}

/** 将字节数组格式化为小写十六进制摘要。 */
fun ByteArray.hexDigest(): String = joinToString("") { "%02x".format(it) }

/**
 * 兼容旧 Transport 的下载入口签名：不再使用内网地址与 Token，
 * 统一下载 GitHub Release 独立资产，避免向后端携带任何凭据。
 */
@Suppress("UNUSED_PARAMETER")
internal suspend fun fetchApk(
    http: OkHttpClient,
    origin: String,
    token: String,
    info: AndroidRelease,
    file: File,
    progress: (Int) -> Unit,
) = downloadApk(GITHUB_HTTP, info, file, progress)
