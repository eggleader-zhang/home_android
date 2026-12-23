package com.eggleader.home

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eggleader.home.data.Repository
import com.eggleader.home.designsystem.*
import com.eggleader.home.model.stamp
import com.eggleader.home.network.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

private const val DAY = 86_400_000L

object Diagnostics {
    @Synchronized
    fun record(context: Context, area: String, error: Throwable) {
        // 仅记录脱敏后的错误帧位置，不保存异常消息、参数、URL 或用户标识。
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

/** 在线更新状态：包含最近检查时间、版本信息、下载进度与安装准备状态。 */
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
    private val checked = "checked-github"
    val state = MutableStateFlow(UpdateState(prefs.getLong(checked, 0)))
    private val folder = File(app.cacheDir, "verified-updates")

    /** 只保留安全的 APK 文件名，避免远端资产名称携带路径分隔符。 */
    private fun safeApkName(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
        val cleaned =
            base.replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trimStart('.')
                .take(120)
                .ifBlank { "home-android-update.apk" }
        return if (cleaned.endsWith(".apk", ignoreCase = true)) cleaned else "$cleaned.apk"
    }

    private fun target(r: AndroidRelease) = File(folder, safeApkName(r.asset.name))

    private val current
        get() = app.sessions.current === repo

    /** 从异常消息中保留中文提示，其余英文底层错误统一转换为清晰文案。 */
    private fun readable(error: Throwable, fallback: String): String {
        val message = error.message?.trim().orEmpty()
        return if (message.any { it.code > 127 }) message else fallback
    }

    /**
     * 检查更新：每次手动点击都会真实请求 GitHub Releases API，
     * 自动/后台检查仍保留 24 小时节流；Debug 构建同样允许检查、下载与安装。
     */
    fun check(manual: Boolean) {
        val old = state.value
        if (old.checking || old.progress != null || !current) return
        if (!manual && System.currentTimeMillis() - old.last in 0 until DAY) return
        state.value = old.copy(checking = true, message = "正在从 GitHub Releases 检查更新")
        scope.launch {
            try {
                val latest = repo.latestRelease()
                if (!current) return@launch
                val now = System.currentTimeMillis()
                prefs.edit().putLong(checked, now).apply()
                val newer = compareVersions(latest.version, BuildConfig.VERSION_NAME) > 0
                val next = latest.takeIf { newer }
                state.value =
                    UpdateState(
                        last = now,
                        info = next,
                        message = if (newer) "" else "已是最新版本（${BuildConfig.VERSION_NAME}）",
                        prompt = next != null,
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diagnostics.record(app, "update-check", e)
                val why =
                    readable(e, "暂时无法连接 GitHub Releases 检查更新，请检查网络后重试")
                state.value = UpdateState(old.last, message = why)
            }
        }
    }

    /** 读取 APK 包信息，兼容 Android 13+ PackageInfoFlags 与旧版整型标志。 */
    @Suppress("DEPRECATION")
    private fun archiveInfo(pm: PackageManager, file: File): PackageInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                file.absolutePath,
                PackageManager.PackageInfoFlags.of(0L),
            )
        } else {
            pm.getPackageArchiveInfo(file.absolutePath, 0)
        }

    /**
     * 校验已下载 APK：
     * 1. 若发布信息提供 size，则文件字节数必须一致；
     * 2. 若发布信息提供 SHA-256，则真实摘要必须一致（忽略大小写）；
     * 3. 必须能解析 APK 且包名与当前应用或正式包名一致；不匹配时给出明确报错。
     */
    private fun verify(file: File, r: AndroidRelease) {
        require(file.isFile && file.length() > 0) { "安装包文件不存在或为空" }
        if (r.size > 0) {
            require(file.length() == r.size) { "安装包大小与 GitHub Release 不一致" }
        }
        val expected = r.sha256?.takeIf { it.isNotBlank() }
        if (expected != null) {
            require(sha256Of(file).equals(expected, ignoreCase = true)) {
                "安装包 SHA-256 校验失败"
            }
        }
        val pm = app.packageManager
        val pkg = archiveInfo(pm, file)
            ?: throw IllegalArgumentException("无法解析安装包，文件可能已损坏")
        val allowed = setOf(app.packageName, "com.eggleader.home")
        require(pkg.packageName in allowed) {
            "安装包包名（${pkg.packageName}）与当前应用不匹配，已拒绝安装"
        }
    }

    /** 下载 GitHub Release APK 并完成完整性与包名校验。 */
    fun download() {
        val r = state.value.info ?: return
        if (!current || state.value.progress != null || state.value.checking) return
        state.update { it.copy(progress = 0, message = "正在从 GitHub Releases 下载", prompt = false) }
        scope.launch {
            val file = target(r)
            try {
                withContext(Dispatchers.IO) {
                    folder.mkdirs()
                    folder.listFiles()?.filter { it != file }?.forEach { it.delete() }
                    if (r.size > 0 && folder.usableSpace < r.size + 1024 * 1024) throw NoSpace()
                    if (!validApk(file, r)) {
                        file.delete()
                        repo.downloadRelease(r, file) { value ->
                            state.update { it.copy(progress = value) }
                        }
                    }
                    verify(file, r)
                }
                if (current) {
                    state.update {
                        it.copy(
                            progress = null,
                            message = "安装包完整性与包名已验证，可以安装",
                            ready = true,
                            prompt = true,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diagnostics.record(app, "update-file", e)
                val reason =
                    when (e) {
                        is NoSpace -> "空间不足，至少预留 ${r.size / 1048576 + 2} MB"
                        is IllegalArgumentException -> {
                            file.delete()
                            readable(e, "安装包校验失败，已移除")
                        }
                        is java.io.IOException -> readable(e, "下载中断，请检查网络后重试")
                        else -> {
                            file.delete()
                            "安装包校验失败，已移除"
                        }
                    }
                state.update {
                    it.copy(progress = null, ready = false, prompt = false, message = reason)
                }
            }
        }
    }

    /**
     * 调起系统安装器：
     * Android O+ 先检查并引导开启「安装未知应用」权限，
     * 已授权时通过 AndroidManifest 中真实配置的 `<applicationId>.updates` FileProvider 授权读取。
     */
    fun install(context: Context) {
        val r = state.value.info ?: return
        if (!current || !state.value.ready) return
        scope.launch {
            try {
                val file = target(r)
                withContext(Dispatchers.IO) { verify(file, r) }
                if (!current) return@launch
                if (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        !app.packageManager.canRequestPackageInstalls()
                ) {
                    // 与 AndroidManifest.xml 中 provider 的 authorities 保持一致（${applicationId}.updates）。
                    val intent =
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${app.packageName}"),
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    state.update {
                        it.copy(
                            message = "请开启「安装未知应用」权限后返回，再次点击安装",
                        )
                    }
                    return@launch
                }
                // FileProvider authorities 与清单中声明的 ${applicationId}.updates 严格匹配。
                val uri =
                    FileProvider.getUriForFile(app, app.packageName + ".updates", file)
                val intent =
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                Intent.FLAG_ACTIVITY_NEW_TASK
                        )
                context.startActivity(intent)
                state.update { it.copy(prompt = false, message = "等待系统安装确认") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diagnostics.record(app, "installer", e)
                val why = readable(e, "版本不可用或系统限制安装，请重新检查更新")
                state.update { it.copy(prompt = false, message = why) }
            }
        }
    }

    private class NoSpace : Exception()
}

/** 更新提示弹窗：展示 GitHub Release 更新说明并引导下载、校验与安装。 */
@Composable
fun UpdatePrompt(updates: Updates) {
    val state by updates.state.collectAsStateWithLifecycle()
    val release = state.info ?: return
    if (!state.prompt) return
    val context = LocalContext.current
    val tokens = LocalHomeTokens.current
    val metered = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
    val shape = RoundedCornerShape(tokens.controlRadius)
    fun later() = updates.state.update { it.copy(prompt = false) }
    AlertDialog(
        onDismissRequest = ::later,
        containerColor = tokens.bgDialog,
        shape = RoundedCornerShape(tokens.cardRadius),
        title = { Text("发现新版本 ${release.version}", color = tokens.textPrimary) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(release.notes, color = tokens.textPrimary)
                Caption(
                    "GitHub Releases · " +
                        if (release.size > 0) "${release.size / 1048576 + 1} MB"
                        else "大小未知"
                )
                if (!state.ready && metered)
                    Text("当前为计费网络，继续将使用移动数据。", color = tokens.warning)
                if (state.message.isNotBlank() && state.progress == null) {
                    Text(
                        state.message,
                        color = tokens.textSecondary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (state.ready)
                    Text(
                        "已完成安装包完整性与包名校验。按系统提示授权后，返回此处继续安装。",
                        color = tokens.textSecondary,
                    )
            }
        },
        confirmButton = {
            Button(
                {
                    if (state.ready) updates.install(context) else updates.download()
                },
                shape = shape,
            ) {
                Text(if (state.ready) "交给系统安装" else if (metered) "使用流量下载" else "下载更新")
            }
        },
        dismissButton = { TextButton(::later, shape = shape) { Text("稍后提醒") } },
    )
}

/** 设置页更新面板：从 GitHub Releases 在线检查更新、下载并安装。 */
@Composable
fun UpdatesPanel(updates: Updates) {
    val state by updates.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val tokens = LocalHomeTokens.current
    var report by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val controlShape = RoundedCornerShape(tokens.controlRadius)
    HomeCard(accentBarColor = tokens.accent) {
        Text(
            "APP / UPDATES",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = HomeMonoFont),
            color = if (tokens.isLiquid) tokens.textTertiary else tokens.accent,
        )
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "版本与更新",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                Text(
                    buildString {
                        append(BuildConfig.VERSION_NAME)
                        append(" · ")
                        append(if (BuildConfig.DEBUG) "调试版" else "稳定版")
                        if (state.last > 0) append(" · 上次检查 ${stamp(state.last)}")
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textTertiary,
                )
            }
            HomeBadge(
                text = if (BuildConfig.DEBUG) "调试版" else "稳定版",
                color = if (BuildConfig.DEBUG) tokens.warning else tokens.success,
                dot = true,
                mono = true,
            )
        }
        Caption("从 GitHub Releases 在线检查更新、下载并安装；诊断日志仅记录脱敏错误位置，不包含参数、URL 或用户标识。")
        if (state.message.isNotBlank()) {
            Text(
                state.message,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textSecondary,
            )
        }
        state.progress?.let { value ->
            LinearProgressIndicator(
                progress = { value / 100f },
                modifier = Modifier.fillMaxWidth(),
                color = tokens.accent,
                trackColor = tokens.bgTrack,
            )
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = { updates.check(true) },
                enabled = !state.checking && state.progress == null,
                shape = controlShape,
                border = BorderStroke(1.dp, tokens.accent.copy(alpha = 0.55f)),
                colors =
                    ButtonDefaults.outlinedButtonColors(
                        contentColor = tokens.accent,
                        disabledContentColor = tokens.textTertiary,
                    ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    if (state.checking) "检查中…" else "检查更新",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            if (state.info != null && state.progress == null) {
                TextButton(
                    onClick = { updates.state.update { it.copy(prompt = true) } },
                    shape = controlShape,
                    colors = ButtonDefaults.textButtonColors(contentColor = tokens.textPrimary),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text("查看版本", style = MaterialTheme.typography.labelMedium)
                }
            } else {
                TextButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES)))
                        }
                    },
                    shape = controlShape,
                    colors = ButtonDefaults.textButtonColors(contentColor = tokens.textPrimary),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text("发布页", style = MaterialTheme.typography.labelMedium)
                }
            }
            TextButton(
                onClick = {
                    scope.launch {
                        report = withContext(Dispatchers.IO) { Diagnostics.preview(context) }
                    }
                },
                shape = controlShape,
                colors = ButtonDefaults.textButtonColors(contentColor = tokens.textSecondary),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text("诊断", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    report?.let { text ->
        AlertDialog(
            onDismissRequest = { report = null },
            containerColor = tokens.bgDialog,
            shape = RoundedCornerShape(tokens.cardRadius),
            title = { Text("本机诊断 · 最近 7 天", color = tokens.textPrimary) },
            text = {
                Text(
                    text.ifBlank { "暂无错误记录" },
                    Modifier.verticalScroll(rememberScrollState()),
                    color = tokens.textPrimary,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                )
            },
            confirmButton = {
                Button(onClick = { report = null }, shape = controlShape) {
                    Text("关闭")
                }
            },
            dismissButton = {
                if (text.isNotEmpty())
                    TextButton(
                        onClick = {
                            val intent =
                                Intent(Intent.ACTION_SEND)
                                    .setType("text/plain")
                                    .putExtra(Intent.EXTRA_TEXT, text)
                            context.startActivity(Intent.createChooser(intent, "导出脱敏记录"))
                        },
                        shape = controlShape,
                    ) {
                        Text("导出")
                    }
            },
        )
    }
}
