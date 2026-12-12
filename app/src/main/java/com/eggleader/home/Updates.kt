package com.eggleader.home

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eggleader.home.data.Repository
import com.eggleader.home.designsystem.*
import com.eggleader.home.model.Fault
import com.eggleader.home.model.stamp
import com.eggleader.home.network.*
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

private const val DAY = 86_400_000L
private const val RELEASES = "https://gitea.eggleader.site/eggleader/home_android/releases"

object Diagnostics {
    @Synchronized
    fun record(context: Context, area: String, error: Throwable) {
        // Store neither exception messages, arguments, URLs nor user-supplied identifiers.
        runCatching {
            val now = System.currentTimeMillis()
            val log = File(context.noBackupFilesDir, "app-errors.txt")
            val frames =
                error.stackTrace
                    .filter { it.className.startsWith("com.eggleader.home.") }
                    .take(4)
                    .joinToString(" ") {
                        "${it.className.substringAfterLast('.') }.${it.methodName}:${it.lineNumber}"
                    }
            val entry =
                "$now ${BuildConfig.VERSION_NAME} $area ${error.javaClass.simpleName} $frames"
            val items = if (log.isFile) log.readLines() else emptyList()
            log.writeText(
                (items.takeLast(199).filter { recent(it, now) } + entry).joinToString("\n")
            )
        }
    }

    private fun recent(line: String, now: Long) =
        (line.substringBefore(' ').toLongOrNull() ?: 0) in (now - DAY * 7)..now

    @Synchronized
    fun preview(context: Context): String {
        val log = File(context.noBackupFilesDir, "app-errors.txt")
        if (!log.isFile) return ""
        val now = System.currentTimeMillis()
        val items = log.readLines().filter { recent(it, now) }
        log.writeText(items.joinToString("\n"))
        return items.asReversed().joinToString("\n\n")
    }

    fun install(app: HomeApp) {
        val previous = Thread.getDefaultUncaughtExceptionHandler() ?: return
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            record(app, "crash", error)
            previous.uncaughtException(thread, error)
        }
        app.io.launch { runCatching { preview(app) } }
    }
}

data class UpdateState(
    val last: Long,
    val info: AndroidRelease? = null,
    val message: String = "",
    val checking: Boolean = false,
    val progress: Int? = null,
    val prompt: Boolean = false,
    val ready: Boolean = false,
)

class Updates(
    private val app: HomeApp,
    private val repo: Repository,
    private val scope: CoroutineScope,
) {
    private val prefs = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val checked = "checked-" + repo.origin.hashCode()
    val state = MutableStateFlow(UpdateState(prefs.getLong(checked, 0)))
    private val folder = File(app.cacheDir, "verified-updates")

    private fun target(r: AndroidRelease) = File(folder, r.sha256 + ".apk")

    private val current
        get() = app.sessions.current === repo

    fun check(manual: Boolean) {
        val old = state.value
        if (old.checking || old.progress != null || !current) return
        if (!manual && (BuildConfig.DEBUG || System.currentTimeMillis() - old.last in 0 until DAY))
            return
        state.value = old.copy(checking = true, message = "正在核对版本")
        scope.launch {
            try {
                val latest = repo.latestRelease()
                if (!current) return@launch
                val now = System.currentTimeMillis()
                prefs.edit().putLong(checked, now).apply()
                val message =
                    when {
                        latest.minimum > Build.VERSION.SDK_INT ->
                            "需要 Android API ${latest.minimum} 或更高版本"
                        latest.code <= BuildConfig.VERSION_CODE -> "已是最新版本"
                        BuildConfig.DEBUG -> "调试包不参与正式版覆盖，请从发布页安装"
                        else -> ""
                    }
                val next = latest.takeIf { message.isEmpty() }
                state.value = UpdateState(now, next, message, prompt = next != null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diagnostics.record(app, "update-check", e)
                val why =
                    when {
                        e is Fault && e.status == 404 -> "服务器暂未提供正式版本"
                        e is IllegalArgumentException ||
                            e is java.security.GeneralSecurityException -> "更新清单验证失败"
                        else -> "暂时无法检查更新，请检查服务连接"
                    }
                state.value = UpdateState(old.last, message = why)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun verify(file: File, r: AndroidRelease) {
        require(
            validApk(file, r) &&
                r.code > BuildConfig.VERSION_CODE &&
                r.expires > System.currentTimeMillis() / 1000
        )
        val pm = app.packageManager
        val flag =
            if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        val pkg = requireNotNull(pm.getPackageArchiveInfo(file.absolutePath, flag))
        require(pkg.packageName == app.packageName && pkg.versionName == r.version)
        require(PackageInfoCompat.getLongVersionCode(pkg) == r.code.toLong())
        require(
            pkg.applicationInfo?.minSdkVersion == r.minimum && r.minimum <= Build.VERSION.SDK_INT
        )
        fun signer(info: PackageInfo): String {
            val signatures =
                if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners
                else info.signatures
            val bytes = requireNotNull(signatures?.singleOrNull()).toByteArray()
            return MessageDigest.getInstance("SHA-256").digest(bytes).hexDigest()
        }
        require(
            signer(pkg) == RELEASE_SIGNER &&
                signer(pm.getPackageInfo(app.packageName, flag)) == RELEASE_SIGNER
        )
    }

    fun download() {
        val r = state.value.info ?: return
        if (!current || state.value.progress != null || state.value.checking || BuildConfig.DEBUG)
            return
        state.update { it.copy(progress = 0, message = "下载中", prompt = false) }
        scope.launch {
            val file = target(r)
            try {
                withContext(Dispatchers.IO) {
                    folder.mkdirs()
                    folder.listFiles()?.filter { it != file }?.forEach { it.delete() }
                    if (folder.usableSpace < r.size - file.length() + 1024 * 1024) throw NoSpace()
                    if (!validApk(file, r))
                        repo.downloadRelease(r, file) { n ->
                            state.update { it.copy(progress = n) }
                        }
                    verify(file, r)
                }
                if (current)
                    state.update {
                        it.copy(progress = null, message = "签名和安装包已验证", ready = true, prompt = true)
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diagnostics.record(app, "update-file", e)
                val reason =
                    when (e) {
                        is NoSpace -> "空间不足，至少预留 ${r.size / 1048576 + 2} MB"
                        is java.io.IOException -> "下载中断，可继续下载"
                        else -> {
                            file.delete()
                            "安装包校验失败，已移除"
                        }
                    }
                state.update { it.copy(progress = null, ready = false, message = reason) }
            }
        }
    }

    fun install(context: Context) {
        val r = state.value.info ?: return
        if (!current || !state.value.ready || BuildConfig.DEBUG) return
        scope.launch {
            try {
                val file = target(r)
                withContext(Dispatchers.IO) {
                    require(repo.latestRelease() == r)
                    verify(file, r)
                }
                if (!current) return@launch
                if (!app.packageManager.canRequestPackageInstalls()) {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${app.packageName}"),
                        )
                    )
                    return@launch
                }
                val uri = FileProvider.getUriForFile(app, app.packageName + ".updates", file)
                context.startActivity(
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                )
                state.update { it.copy(prompt = false, message = "等待系统安装确认") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diagnostics.record(app, "installer", e)
                state.update { it.copy(prompt = false, message = "版本不可用或系统限制安装，请重新检查") }
            }
        }
    }

    private class NoSpace : Exception()
}

@Composable
fun UpdatePrompt(updates: Updates) {
    val state by updates.state.collectAsStateWithLifecycle()
    val release = state.info ?: return
    if (!state.prompt) return
    val context = LocalContext.current
    val metered = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
    fun later() = updates.state.update { it.copy(prompt = false) }
    AlertDialog(
        onDismissRequest = ::later,
        title = { Text("发现新版本 ${release.version}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(release.notes)
                Caption("稳定版 · ${release.size / 1048576 + 1} MB")
                if (!state.ready && metered) Text("当前为计费网络，继续将使用移动数据。")
                if (state.ready) Text("已验证来源与签名。按系统提示授权后，返回此处继续安装。")
            }
        },
        confirmButton = {
            Button({ if (state.ready) updates.install(context) else updates.download() }) {
                Text(if (state.ready) "交给系统安装" else if (metered) "使用流量下载" else "下载更新")
            }
        },
        dismissButton = { TextButton(::later) { Text("稍后提醒") } },
    )
}

@Composable
fun UpdatesPanel(updates: Updates) {
    val state by updates.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var report by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Panel {
        Text("版本与更新", fontWeight = FontWeight.Bold)
        Caption(
            "${BuildConfig.VERSION_NAME} · " +
                (if (BuildConfig.DEBUG) "调试版" else "稳定版") +
                (if (state.last > 0) " · 上次检查 ${stamp(state.last)}" else "")
        )
        if (state.message.isNotBlank()) Caption(state.message)
        state.progress?.let { LinearProgressIndicator({ it / 100f }, Modifier.fillMaxWidth()) }
        Row {
            TextButton(
                { updates.check(true) },
                enabled = !state.checking && state.progress == null,
            ) {
                Text("检查更新")
            }
            if (state.info != null && state.progress == null)
                TextButton({ updates.state.update { it.copy(prompt = true) } }) { Text("查看版本") }
            else
                TextButton({
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES)))
                    }
                }) {
                    Text("发布页")
                }
            TextButton({
                scope.launch {
                    report = withContext(Dispatchers.IO) { Diagnostics.preview(context) }
                }
            }) {
                Text("诊断")
            }
        }
    }
    report?.let { text ->
        AlertDialog(
            onDismissRequest = { report = null },
            title = { Text("本机诊断 · 最近 7 天") },
            text = {
                Text(text.ifBlank { "暂无错误记录" }, Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = { TextButton({ report = null }) { Text("关闭") } },
            dismissButton = {
                if (text.isNotEmpty())
                    TextButton({
                        val intent =
                            Intent(Intent.ACTION_SEND)
                                .setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, text)
                        context.startActivity(Intent.createChooser(intent, "导出脱敏记录"))
                    }) {
                        Text("导出")
                    }
            },
        )
    }
}
