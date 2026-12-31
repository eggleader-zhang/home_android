package com.eggleader.home.model

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

data class Account(val id: Long, val label: String, val permissions: Set<String>) {
    fun can(rule: String): Boolean = "*" in permissions || rule in permissions

    fun maySee(page: Page): Boolean =
        when (page) {
            // 影视页同时兼容发现与媒体库两种只读权限。
            Page.Films -> can("MEDIA_DISCOVERY_READ") || can("MEDIA_LIBRARY_READ")
            // 设备巡检聚合 Docker 与受管服务器两套只读权限。
            Page.Devices -> can("DOCKER_READ") || can("MANAGED_SERVER_READ")
            // 定时任务允许只读查看或配置管理权限进入。
            Page.Automation -> can("JOB_READ") || can("JOB_CONFIG")
            else -> page.permission?.let(::can) ?: true
        }
}

enum class Page(val label: String, val permission: String? = null) {
    Home("总览"),
    Hub("AI 中枢", "HOME_HUB_READ"),
    Films("影视"),
    Library("追踪", "MEDIA_DISCOVERY_READ"),
    Runs("入库任务", "MEDIA_DISCOVERY_READ"),
    Downloads("下载记录", "MEDIA_DISCOVERY_READ"),
    Torrents("下载器", "DOWNLOAD_READ"),
    Sites("站点", "SITE_READ"),
    Music("音乐", "SERVER_READ"),
    Inbox("收件箱"),
    Settings("我的"),
    Members("家庭成员", "USER_UPDATE"),
    // Phase 5：追加在末尾，避免改变既有页面顺序与权限测试。
    Devices("设备巡检"),
    Automation("定时任务"),
}

fun destination(key: String) =
    when (key) {
        "vibe_waiting",
        "ai_quota",
        "ai_auth_required",
        "hub" -> Page.Hub
        "media_workflows",
        "workflow" -> Page.Runs
        "site_failures" -> Page.Sites
        "downloads" -> Page.Downloads
        "playback_protection" -> Page.Torrents
        "subscriptions" -> Page.Library
        "home" -> Page.Home
        // Docker 与容器相关通知统一进入设备巡检。
        "docker",
        "docker_updates",
        "docker_containers",
        "container_unhealthy" -> Page.Devices
        // 定时任务与作业相关通知统一进入定时任务页。
        "tasks",
        "jobs",
        "automation" -> Page.Automation
        else -> null
    }

data class Alert(
    val key: String,
    val title: String,
    val count: Int,
    val detail: String = "",
    val level: String = "info",
)

data class Attention(
    val items: List<Alert>,
    val partial: Boolean,
    val allClear: Boolean,
    val updated: Long,
) {
    val count
        get() = items.sumOf { it.count }

    fun clear(fresh: Boolean) = fresh && !partial && allClear && items.isEmpty()
}

data class Snapshot<T>(val data: T, val fetched: Long, val stale: Boolean = false)

data class Metric(
    val name: String,
    val value: String,
    val note: String = "",
    val fraction: Float? = null,
)

data class Row(
    val id: Long,
    val title: String,
    val status: String,
    val detail: String = "",
    val progress: Float? = null,
)

data class Tracking(
    val id: Long,
    val title: String,
    val enabled: Boolean,
    val archived: Boolean,
    val seasons: List<Int>,
    val fingerprint: String,
    val episodes: List<String> = emptyList(),
)

data class Entry(val id: String, val name: String)

data class Song(
    val server: Long,
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val duration: Long,
    val artwork: String = "",
    val version: String = "",
    val offline: Boolean = false,
)

data class Torrent(
    val server: Long,
    val hash: String,
    val name: String,
    val status: String,
    val progress: Float,
    val speed: String,
    val protected: Boolean,
) {
    val paused
        get() = status.contains("pause", true) || status.startsWith("stopped", true) ||
            status.equals("held", true)
}

data class Notice(
    val id: Long,
    val title: String,
    val category: String,
    val target: Page?,
    val targetId: Long?,
    val at: Long,
    val read: Boolean,
)

data class DeviceSession(
    val id: String,
    val label: String,
    val current: Boolean,
    val issued: Long,
    val expiry: Long,
)

data class Batch<T>(val items: List<T>, val more: Boolean)

data class Link(val id: Long, val label: String, val role: String, val superuser: Boolean)

data class Hub(
    val devices: List<Metric> = emptyList(),
    val quotas: List<Metric> = emptyList(),
    val phase: String = "",
    val requestId: String = "",
    val partial: Boolean = false,
)

sealed interface Live {
    data class Usage(val items: List<Metric>) : Live

    data class Devices(val items: List<Metric>) : Live

    data class Phase(val id: String, val state: String) : Live
}

data class Pending(
    val type: String,
    val id: Long,
    val hash: String = "",
    val goal: Boolean,
    val since: Long = System.currentTimeMillis(),
    val requestKey: String = java.util.UUID.randomUUID().toString(),
)

sealed interface Change<out T> {
    data class Applied<T>(val value: T) : Change<T>

    data class Rejected(val reason: String) : Change<Nothing>

    data class Uncertain(val intent: Pending) : Change<Nothing>
}

class Fault(val status: Int, override val message: String) : Exception(message) {
    var retrySeconds: Long? = null
}

fun Throwable.friendly() =
    when (this) {
        is Fault -> message
        is java.net.UnknownHostException -> "无法找到家庭服务，请检查网络和地址"
        is javax.net.ssl.SSLException -> "无法验证服务器证书，请检查 HTTPS 地址"
        is java.io.IOException -> "连接中断，请检查网络"
        else -> "无法读取服务数据，请稍后刷新"
    }

fun parseTime(value: String): Long = runCatching {
    Instant.parse(value).toEpochMilli()
}
    .getOrElse {
        runCatching {
                LocalDateTime.parse(value)
                    .atZone(ZoneId.of("Asia/Shanghai"))
                    .toInstant()
                    .toEpochMilli()
            }
            .getOrDefault(0)
    }

fun stamp(ms: Long): String =
    if (ms <= 0L) "暂无时间"
    else
        DateTimeFormatter.ofPattern("MM-dd HH:mm")
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(ms))

fun rate(bytes: Long): String =
    when {
        bytes < 0 -> "未知"
        bytes < 1024 -> "$bytes B/s"
        bytes < 1048576 -> "${bytes/1024} KiB/s"
        else -> "${(bytes/104857.6).roundToInt()/10.0} MiB/s"
    }

fun friendlyState(state: String) =
    when (state) {
        "ok",
        "available" -> "正常"
        "import_failed" -> "入库失败"
        "import_paused" -> "入库暂停"
        "awaiting_import" -> "等待入库"
        "identity_review" -> "待核对身份"
        "stalled",
        "stalledDL" -> "等待资源"
        "missing" -> "找不到资源"
        "reconcile_required" -> "待核对"
        "abandoned" -> "已放弃"
        "abandoning" -> "正在放弃"
        "download" -> "下载"
        "organize" -> "整理文件"
        "scrape" -> "刮削"
        "refresh" -> "刷新媒体库"
        "sync" -> "同步"
        "confirm" -> "确认入库"
        "offline" -> "离线"
        "idle" -> "空闲"
        "working",
        "running",
        "busy" -> "运行中"
        "querying" -> "查询中"
        "transferring" -> "正在同步"
        "done" -> "已完成"
        "partial" -> "部分完成"
        "waiting_input" -> "等待输入"
        "stale" -> "数据已过期"
        "error",
        "failed" -> "失败"
        "auth_required" -> "需授权"
        "warning" -> "余量偏低"
        "exhausted",
        "rate_limited" -> "已达上限"
        "paused",
        "pausedDL",
        "pausedUP",
        "stoppedDL",
        "stoppedUP" -> "已暂停"
        "recovery_required",
        "attention" -> "需要处理"
        "active",
        "downloading",
        "forcedDL" -> "下载中"
        "completed" -> "已完成"
        "queued",
        "waiting" -> "等待中"
        "watching" -> "追踪中"
        "checking" -> "检查中"
        "matched" -> "已匹配"
        "imported",
        "imported_current" -> "已入库"
        "importing" -> "入库中"
        "uploading",
        "stalledUP" -> "做种中"
        else -> state.ifBlank { "未知" }
    }
