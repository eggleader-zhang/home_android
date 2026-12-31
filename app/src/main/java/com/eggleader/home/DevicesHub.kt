package com.eggleader.home

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.json
import com.eggleader.home.model.*
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/* ============================== Docker 巡检数据模型 ============================== */

/** Docker 镜像更新检测状态。status 取值：unknown/up_to_date/update_available/pinned/local_only/auth_required/rate_limited/error。 */
internal data class DockerUpdateState(
    val status: String = "unknown",
    val localDigest: String = "",
    val remoteDigest: String = "",
    val localVersion: String = "",
    val ignored: Boolean = false,
    val checkedAt: Long = 0L,
    val errorMessage: String = "",
)

/** Docker 端点（主机）模型。 */
internal data class DockerEndpoint(
    val id: Long,
    val name: String,
    val connectionType: String,
    val host: String,
    val port: Int,
    val lastStatus: String,
    val lastError: String,
    val lastCheckedAt: Long,
    val engineVersion: String,
    val isActive: Boolean,
) {
    /** 端点是否在线；未知状态按在线处理，避免误报离线。 */
    val online: Boolean
        get() = dockerEndpointOnline(lastStatus, isActive)
}

/** 单容器模型，包含 Compose 归属与镜像更新状态。 */
internal data class DockerContainer(
    val endpointId: Long,
    val endpointName: String,
    val id: String,
    val shortId: String,
    val name: String,
    val image: String,
    val state: String,
    val status: String,
    val health: String,
    val composeProject: String,
    val composeService: String,
    val composeUpdateAvailable: Boolean,
    val composeUpdateReason: String,
    val ports: String,
    val protected: Boolean,
    val statusText: String,
    val restartCount: Int,
    val imageVersion: String,
    val updateState: DockerUpdateState?,
) {
    /** 是否处于运行中。 */
    val running: Boolean
        get() {
            val value = state.trim().lowercase(Locale.ROOT)
            return value == "running" ||
                (value.isBlank() && status.trim().startsWith("Up", ignoreCase = true))
        }

    /** 健康检查是否异常。 */
    val unhealthy: Boolean
        get() = health.trim().lowercase(Locale.ROOT) == "unhealthy"

    /** 是否存在可升级镜像（digest 检测或 Compose 标记）。 */
    val hasUpdate: Boolean
        get() = updateState?.status == "update_available" || composeUpdateAvailable

    /** 归一化后的镜像更新状态字符串。 */
    val updateStatus: String
        get() =
            updateState?.status?.takeIf { it.isNotBlank() }
                ?: if (composeUpdateAvailable) "update_available" else "unknown"
}

/** docker/containers 响应中的单端点摘要。 */
internal data class DockerEndpointSummary(
    val endpointId: Long,
    val endpointName: String,
    val success: Boolean,
    val message: String,
    val composeExecutorConfigured: Boolean,
    val lastUpdateCheckAt: Long,
)

/** docker/containers 完整响应快照。 */
internal data class DockerContainersSnapshot(
    val items: List<DockerContainer>,
    val endpointStatuses: List<DockerEndpointSummary>,
    val partial: Boolean,
    val refreshedAt: Long,
    val lastUpdateCheckAt: Long,
    val loadedHosts: Int = 0,
    val totalHosts: Int = 0,
)

internal suspend fun loadDockerHosts(
    hosts: List<DockerEndpoint>,
    read: suspend (String) -> JSONObject,
    show: (DockerContainersSnapshot) -> Unit,
) = coroutineScope {
    val parts = sortedMapOf<Int, DockerContainersSnapshot>()
    val capacity = Semaphore(3)
    val publish = Mutex()
    hosts.forEachIndexed { index, host ->
        launch {
            val part = try {
                capacity.withPermit {
                    parseDockerContainers(read("docker/containers?compact=true&endpoint_id=${host.id}"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is Fault && e.status in setOf(401, 403)) throw e
                val error = DockerEndpointSummary(host.id, host.name, false, e.friendly(), false, 0)
                DockerContainersSnapshot(emptyList(), listOf(error), true, 0, 0)
            }
            publish.withLock {
                ensureActive()
                parts[index] = part
                show(DockerContainersSnapshot(
                    items = parts.values.flatMap { it.items },
                    endpointStatuses = parts.values.flatMap { it.endpointStatuses },
                    partial = parts.values.any { it.partial },
                    refreshedAt = parts.values.maxOf { it.refreshedAt },
                    lastUpdateCheckAt = parts.values.maxOf { it.lastUpdateCheckAt },
                    loadedHosts = parts.size, totalHosts = hosts.size,
                ))
            }
        }
    }
}

/** Docker 异步升级任务模型。 */
internal data class DockerUpdateJob(
    val id: Long,
    val batchId: String,
    val endpointId: Long,
    val containerId: String,
    val containerName: String,
    val composeProject: String,
    val composeService: String,
    val imageRef: String,
    val mode: String,
    val status: String,
    val stage: String,
    val logTail: String,
    val errorMessage: String,
    val endpointName: String,
    val startedAt: Long,
    val finishedAt: Long,
    val createdAt: Long,
) {
    /** 归一化状态：手动中止的 failed 统一映射为 cancelled。 */
    val normalizedStatus: String
        get() = normalizeUpdateJobStatus(status, errorMessage)

    /** 是否存在进行中的升级任务。 */
    val active: Boolean
        get() {
            val value = status.trim().lowercase(Locale.ROOT)
            return value == "queued" || value == "running"
        }
}

/** 受管服务器只读状态模型。 */
internal data class ManagedServer(
    val id: Long,
    val name: String,
    val host: String,
    val port: Int,
    val username: String,
    val connectionType: String,
    val description: String,
    val isActive: Boolean,
    val lastStatus: String,
    val lastError: String,
    val lastCheckedAt: Long,
) {
    /** 服务器是否在线。 */
    val online: Boolean
        get() = managedServerOnline(lastStatus, isActive)
}

/** 立即刷新服务器状态接口的计数摘要。 */
internal data class ManagedServerRefreshResult(
    val checked: Int?,
    val online: Int?,
    val offline: Int?,
)

/* ============================== 纯函数解析与归一化 ============================== */

/** 将任意数组字段转为 JSONObject 列表，跳过非对象元素。 */
internal fun phaseJsonObjects(array: JSONArray?): List<JSONObject> {
    if (array == null) return emptyList()
    val list = ArrayList<JSONObject>(array.length())
    for (i in 0 until array.length()) array.optJSONObject(i)?.let(list::add)
    return list
}

/** 将任意数组字段转为字符串列表，兼容数字与字符串 ID。 */
internal fun phaseJsonIdList(value: Any?): List<String> =
    when (value) {
        is JSONArray ->
            (0 until value.length()).mapNotNull { index ->
                when (val item = value.opt(index)) {
                    null,
                    JSONObject.NULL -> null
                    is Number -> item.toLong().toString()
                    is String -> item.trim().takeIf { it.isNotBlank() }
                    else -> null
                }
            }
        is String -> value.split(',').map { it.trim() }.filter { it.isNotBlank() }
        is Number -> listOf(value.toLong().toString())
        else -> emptyList()
    }

/** 判断 Docker 端点是否在线。 */
internal fun dockerEndpointOnline(lastStatus: String, isActive: Boolean): Boolean {
    if (!isActive) return false
    val value = lastStatus.trim().lowercase(Locale.ROOT)
    if (value.isBlank()) return true
    if (
        value in
            setOf(
                "ok",
                "online",
                "connected",
                "success",
                "healthy",
                "available",
                "active",
                "running",
                "ready",
            )
    )
        return true
    if (
        value in
            setOf(
                "offline",
                "error",
                "failed",
                "unreachable",
                "disconnected",
                "timeout",
                "auth_required",
                "unauthorized",
                "inactive",
                "stopped",
                "down",
                "disabled",
            )
    )
        return false
    return !(
        value.contains("error") ||
            value.contains("fail") ||
            value.contains("offline") ||
            value.contains("down") ||
            value.contains("unauth")
        )
}

/** 判断受管服务器是否在线。 */
internal fun managedServerOnline(lastStatus: String, isActive: Boolean): Boolean {
    if (!isActive) return false
    val value = lastStatus.trim().lowercase(Locale.ROOT)
    if (value.isBlank()) return true
    return dockerEndpointOnline(value, true)
}

/** 统一升级任务状态：后端失败且错误文案为手动中止时展示为 cancelled（已中止）。 */
internal fun normalizeUpdateJobStatus(status: String, errorMessage: String): String {
    val value = status.trim().lowercase(Locale.ROOT)
    if (value == "failed" && errorMessage.trim() == "已手动中止该升级任务") return "cancelled"
    return value.ifBlank { "unknown" }
}

/** 升级阶段映射进度：queued=0.1 / validating=0.25 / pulling=0.5 / recreating=0.75 / verifying=0.9 / done=1。 */
internal fun dockerStageProgress(stage: String): Float =
    when (stage.trim().lowercase(Locale.ROOT)) {
        "queued" -> 0.1f
        "validating" -> 0.25f
        "pulling" -> 0.5f
        "recreating" -> 0.75f
        "verifying" -> 0.9f
        "done" -> 1f
        else -> 0.1f
    }

/** 升级阶段中文文案。 */
internal fun dockerStageLabel(stage: String): String =
    when (stage.trim().lowercase(Locale.ROOT)) {
        "queued" -> "排队中"
        "validating" -> "校验配置"
        "pulling" -> "拉取镜像"
        "recreating" -> "重建容器"
        "verifying" -> "校验状态"
        "done" -> "已完成"
        else -> stage.ifBlank { "等待中" }
    }

/** 升级任务状态中文文案。 */
internal fun dockerJobStatusLabel(status: String): String =
    when (status.trim().lowercase(Locale.ROOT)) {
        "queued" -> "排队中"
        "running" -> "升级中"
        "succeeded" -> "升级成功"
        "no_change" -> "无需变更"
        "failed" -> "升级失败"
        "cancelled" -> "已中止"
        else -> friendlyState(status)
    }

/** 升级任务状态色调分类。 */
internal fun dockerJobStatusKind(status: String): String =
    when (status.trim().lowercase(Locale.ROOT)) {
        "queued" -> "warning"
        "running" -> "running"
        "succeeded",
        "no_change" -> "ok"
        "failed" -> "danger"
        "cancelled" -> "muted"
        else -> "muted"
    }

/** 容器整体健康色调分类：ok/danger/warning/muted。 */
internal fun dockerContainerStateKind(container: DockerContainer): String {
    val state = container.state.trim().lowercase(Locale.ROOT)
    if (state in setOf("dead", "exited", "stopped", "removed", "created")) {
        return if (container.unhealthy) "danger" else "warning"
    }
    if (container.unhealthy) return "danger"
    if (state in setOf("restarting", "paused", "paused_dl", "oomkilled")) return "warning"
    return if (container.running) "ok" else "muted"
}

/** 根据状态字符串映射主题颜色。 */
internal fun phaseStateColor(kind: String, tokens: HomeTokens): Color =
    when (kind) {
        "ok" -> tokens.success
        "running" -> tokens.accent
        "warning" -> tokens.warning
        "danger" -> tokens.danger
        else -> tokens.textTertiary
    }

/** 容器镜像更新徽标：返回文案与色调分类。 */
internal fun dockerUpdateBadge(updateStatus: String, composeUpdate: Boolean): Pair<String, String> =
    when (updateStatus.trim().lowercase(Locale.ROOT)) {
        "up_to_date" -> "最新" to "ok"
        "update_available" -> "可升级" to "warning"
        "pinned" -> "固定版本" to "muted"
        "local_only" -> "本地镜像" to "muted"
        "auth_required" -> "需授权" to "warning"
        "rate_limited" -> "限流" to "warning"
        "error" -> "检测异常" to "danger"
        "unknown" ->
            if (composeUpdate) "可升级" to "warning" else "未检查" to "muted"
        else -> if (composeUpdate) "可升级" to "warning" else "未检查" to "muted"
    }

/** 解析端口字段：兼容字符串、数字与对象数组，统一压缩为可读文本。 */
private fun parseDockerPorts(value: Any?): String =
    when (value) {
        null,
        JSONObject.NULL -> ""
        is String -> value.trim()
        is Number -> value.toString()
        is JSONArray -> {
            val items = ArrayList<String>()
            for (i in 0 until value.length()) {
                when (val item = value.opt(i)) {
                    is String -> item.trim().takeIf { it.isNotBlank() }?.let(items::add)
                    is Number -> items.add(item.toString())
                    is JSONObject -> {
                        val text =
                            item.anyString(
                                "text",
                                "mapping",
                                "public",
                                "host_port",
                                "container_port",
                                "port",
                            )
                        if (text.isNotBlank()) items.add(text)
                        else {
                            val privatePort = item.anyString("private_port", "container")
                            val publicPort = item.anyString("public_port", "public")
                            val ip = item.anyString("ip", "host_ip")
                            val type = item.anyString("type", "protocol")
                            val joined =
                                buildList {
                                        if (publicPort.isNotBlank()) add(publicPort)
                                        if (privatePort.isNotBlank()) add(privatePort)
                                    }
                                    .joinToString("->")
                                    .let { if (ip.isNotBlank()) "$ip:$it" else it }
                                    .let { if (type.isNotBlank()) "$it/$type" else it }
                            if (joined.isNotBlank()) items.add(joined)
                        }
                    }
                }
            }
            items.joinToString(", ")
        }
        is JSONObject -> {
            val ports = value.optJSONArray("ports")
            if (ports != null) parseDockerPorts(ports) else value.keys().asSequence().joinToString(", ")
        }
        else -> ""
    }

/** 解析 update_state 对象。 */
internal fun parseDockerUpdateState(obj: JSONObject?): DockerUpdateState {
    if (obj == null) return DockerUpdateState()
    return DockerUpdateState(
        status = obj.anyString("status", "state").ifBlank { "unknown" },
        localDigest = obj.anyString("local_digest"),
        remoteDigest = obj.anyString("remote_digest"),
        localVersion = obj.anyString("local_version", "version"),
        ignored = obj.anyBool(false, "ignored"),
        checkedAt = obj.anyTime("checked_at", "checked", "updated_at"),
        errorMessage = obj.anyString("error_message", "error"),
    )
}

/** 解析 GET docker/endpoints 列表。 */
internal fun parseDockerEndpoints(data: JSONObject): List<DockerEndpoint> {
    val rows = jsonRows(data, "items", "endpoints", "results")
    return rows.mapNotNull { row ->
        val id = row.anyLong("id", "endpoint_id") ?: return@mapNotNull null
        DockerEndpoint(
            id = id,
            name = row.anyString("name", "endpoint_name", "title").ifBlank { "Docker 主机 #$id" },
            connectionType = row.anyString("connection_type", "type", "protocol"),
            host = row.anyString("host", "address", "hostname"),
            port = (row.anyLong("port") ?: 0L).coerceIn(0L, 65535L).toInt(),
            lastStatus = row.anyString("last_status", "status", "state"),
            lastError = row.anyString("last_error", "error", "error_message"),
            lastCheckedAt = row.anyTime("last_checked_at", "checked_at", "updated_at"),
            engineVersion = row.anyString("engine_version", "version"),
            isActive = row.anyBool(default = true, "is_active", "active", "enabled"),
        )
    }
}

/** 解析单个容器对象，允许由端点摘要兜底 endpoint 信息。 */
internal fun parseDockerContainer(
    row: JSONObject,
    fallbackEndpointId: Long? = null,
    fallbackEndpointName: String = "",
): DockerContainer? {
    val id = row.anyString("id", "container_id", "short_id")
    val name = row.anyString("name", "container_name")
    if (id.isBlank() && name.isBlank()) return null
    val rawState = row.anyString("state")
    val status = row.anyString("status")
    val state =
        rawState.ifBlank {
            val lower = status.trim().lowercase(Locale.ROOT)
            when {
                lower.startsWith("up") -> "running"
                lower.startsWith("exited") -> "exited"
                lower.startsWith("created") -> "created"
                lower.startsWith("restarting") -> "restarting"
                lower.startsWith("paused") -> "paused"
                lower.startsWith("dead") -> "dead"
                else -> ""
            }
        }
    return DockerContainer(
        endpointId = row.anyLong("endpoint_id", "server_id") ?: fallbackEndpointId ?: 0L,
        endpointName =
            row.anyString("endpoint_name").ifBlank { fallbackEndpointName },
        id = id.ifBlank { name },
        shortId = row.anyString("short_id").ifBlank { id.take(12) },
        name = name.ifBlank { id.ifBlank { "未命名容器" } },
        image = row.anyString("image", "image_ref", "image_name"),
        state = state,
        status = status,
        health = row.anyString("health"),
        composeProject = row.anyString("compose_project", "project"),
        composeService = row.anyString("compose_service", "service"),
        composeUpdateAvailable = row.anyBool(false, "compose_update_available"),
        composeUpdateReason = row.anyString("compose_update_reason", "update_reason"),
        ports = parseDockerPorts(row.opt("ports")),
        protected = row.anyBool(false, "protected", "is_protected", "read_only"),
        statusText = row.anyString("status_text"),
        restartCount =
            (row.anyLong("restart_count", "restarts") ?: 0L).coerceAtLeast(0L).toInt(),
        imageVersion = row.anyString("image_version", "version"),
        updateState = row.optJSONObject("update_state")?.let(::parseDockerUpdateState),
    )
}

/** 解析 GET docker/containers 响应，兼容顶层 items 或嵌套在 endpoints[].items 中的容器。 */
internal fun parseDockerContainers(data: JSONObject): DockerContainersSnapshot {
    val endpointRows = phaseJsonObjects(data.optJSONArray("endpoints"))
    val topRows = jsonRows(data, "items", "containers", "results")
    val topContainers =
        topRows.mapNotNull { row ->
            if (row.optJSONArray("items") != null && row.opt("endpoint_id") == null) null
            else parseDockerContainer(row)
        }
    val endpointStatuses =
        endpointRows.mapNotNull { row ->
            val id = row.anyLong("endpoint_id", "id") ?: return@mapNotNull null
            DockerEndpointSummary(
                endpointId = id,
                endpointName = row.anyString("endpoint_name", "name"),
                success = row.anyBool(default = true, "success", "ok"),
                message = row.anyString("message", "error", "error_message"),
                composeExecutorConfigured =
                    row.anyBool(false, "compose_executor_configured", "compose_configured"),
                lastUpdateCheckAt = row.anyTime("last_update_check_at", "checked_at"),
            )
        }
    val nestedContainers =
        endpointRows.flatMap { row ->
            val endpointId = row.anyLong("endpoint_id", "id")
            val endpointName = row.anyString("endpoint_name", "name")
            phaseJsonObjects(row.optJSONArray("items")).mapNotNull { item ->
                parseDockerContainer(item, endpointId, endpointName)
            }
        }
    val containers = if (topContainers.isNotEmpty()) topContainers else nestedContainers
    return DockerContainersSnapshot(
        items = containers,
        endpointStatuses = endpointStatuses,
        partial = data.anyBool(false, "partial"),
        refreshedAt = data.anyTime("refreshed_at", "updated_at"),
        lastUpdateCheckAt = data.anyTime("last_update_check_at", "checked_at"),
    )
}

/** 解析 GET docker/update-jobs 列表，兼容顶层数组与 { items: [...] } 包装。 */
internal fun parseDockerUpdateJobs(data: JSONObject): List<DockerUpdateJob> {
    val rows = jsonRows(data, "items", "jobs", "results")
    return rows.mapNotNull { row ->
        val id = row.anyLong("id", "job_id") ?: return@mapNotNull null
        DockerUpdateJob(
            id = id,
            batchId = row.anyString("batch_id"),
            endpointId = row.anyLong("endpoint_id", "server_id") ?: 0L,
            containerId = row.anyString("container_id"),
            containerName = row.anyString("container_name", "name"),
            composeProject = row.anyString("compose_project", "project"),
            composeService = row.anyString("compose_service", "service"),
            imageRef = row.anyString("image_ref", "image"),
            mode = row.anyString("mode"),
            status = row.anyString("status", "state").ifBlank { "queued" },
            stage = row.anyString("stage", "phase").ifBlank { "queued" },
            logTail = row.anyString("log_tail", "log", "logs"),
            errorMessage = row.anyString("error_message", "error"),
            endpointName = row.anyString("endpoint_name", "endpoint"),
            startedAt = row.anyTime("started_at", "started"),
            finishedAt = row.anyTime("finished_at", "finished"),
            createdAt = row.anyTime("created_at", "created"),
        )
    }
}

internal data class DockerJobPage(
    val history: List<DockerUpdateJob>,
    val active: List<DockerUpdateJob>,
    val next: Long?,
    val moreActive: Boolean,
)

internal fun dockerJobPage(data: JSONObject): DockerJobPage {
    val recent = parseDockerUpdateJobs(data)
    val pinned = data.optJSONArray("active")?.let {
        parseDockerUpdateJobs(JSONObject().put("items", it))
    }.orEmpty()
    val active = (pinned + recent).filter { it.active }.distinctBy { it.id }
    val ids = active.mapTo(mutableSetOf()) { it.id }
    return DockerJobPage(
        recent.filterNot { it.id in ids }, active,
        data.anyLong("next_before_id")?.takeIf { it > 0 && data.optBoolean("more") },
        data.optBoolean("active_more"),
    )
}

/** Docker 容器分组：按 compose_project 归类，无项目归入“独立容器 / Standalone”，有更新的分组优先。 */
internal const val DockerStandaloneKey = "__standalone__"

internal data class DockerGroup(
    val key: String,
    val label: String,
    val containers: List<DockerContainer>,
)

internal fun groupDockerContainers(containers: List<DockerContainer>): List<DockerGroup> {
    val grouped =
        containers.groupBy { container ->
            container.composeProject.trim().ifBlank { DockerStandaloneKey }
        }
    return grouped
        .map { (key, items) ->
            val standalone = key == DockerStandaloneKey
            DockerGroup(
                key = key,
                label = if (standalone) "独立容器 / Standalone" else key,
                containers = items.sortedBy { it.name.lowercase(Locale.ROOT) },
            )
        }
        .sortedWith(
            compareByDescending<DockerGroup> { group -> group.containers.any { it.hasUpdate } }
                .thenBy { it.key == DockerStandaloneKey }
                .thenBy { it.label.lowercase(Locale.ROOT) }
        )
}

/** 默认展开的分组：存在可升级容器的分组以及前两组。 */
internal fun defaultExpandedDockerGroups(groups: List<DockerGroup>): Set<String> =
    groups
        .filterIndexed { index, group -> index < 2 || group.containers.any { it.hasUpdate } }
        .map { it.key }
        .toSet()

/** 解析 GET managed-servers 列表。 */
internal fun parseManagedServers(data: JSONObject): List<ManagedServer> {
    val rows = jsonRows(data, "items", "servers", "results")
    return rows.mapNotNull { row ->
        val id = row.anyLong("id", "server_id") ?: return@mapNotNull null
        ManagedServer(
            id = id,
            name = row.anyString("name", "title").ifBlank { "服务器 #$id" },
            host = row.anyString("host", "address", "hostname"),
            port = (row.anyLong("port") ?: 22L).coerceIn(0L, 65535L).toInt(),
            username = row.anyString("username", "user"),
            connectionType = row.anyString("connection_type", "protocol", "type"),
            description = row.anyString("description", "note"),
            isActive = row.anyBool(default = true, "is_active", "active", "enabled"),
            lastStatus = row.anyString("last_status", "status", "state"),
            lastError = row.anyString("last_error", "error", "error_message"),
            lastCheckedAt = row.anyTime("last_checked_at", "checked_at"),
        )
    }
}

/** 解析服务器状态刷新结果，兼容数字或字符串计数。 */
internal fun parseServerRefreshResult(data: JSONObject): ManagedServerRefreshResult =
    ManagedServerRefreshResult(
        checked = data.anyLong("checked_count", "checked")?.toInt(),
        online = data.anyLong("online_count", "online")?.toInt(),
        offline = data.anyLong("offline_count", "offline")?.toInt(),
    )

/** 日志关键词过滤：忽略大小写，空关键词返回原始日志。 */
internal fun filterLogLines(logs: String, keyword: String): String {
    val key = keyword.trim()
    if (key.isEmpty()) return logs
    if (logs.isBlank()) return ""
    return logs
        .lineSequence()
        .filter { it.contains(key, ignoreCase = true) }
        .joinToString("\n")
}

/* ============================== 设备巡检页面 ============================== */

private val DevicesTabs = listOf("Docker 工作台", "服务器状态")

/** 设备巡检页：Docker 应用栈升级工作台 + 受管服务器只读状态。 */
@Composable
fun DevicesHub(ws: Workspace, enabled: Boolean) {
    val tokens = LocalHomeTokens.current
    val repo = ws.repo
    val account = repo.account
    val canDocker = account.can("DOCKER_READ")
    val canServers = account.can("MANAGED_SERVER_READ")
    val visibleTabs =
        buildList {
            if (canDocker) add("Docker 工作台")
            if (canServers) add("服务器状态")
        }
    var tab by remember { mutableStateOf(visibleTabs.firstOrNull().orEmpty()) }
    LaunchedEffect(visibleTabs) {
        if (tab !in visibleTabs) tab = visibleTabs.firstOrNull().orEmpty()
    }
    val activeTab = if (tab in visibleTabs) tab else visibleTabs.firstOrNull().orEmpty()
    var tick by remember { mutableIntStateOf(0) }
    var selectedEndpointId by remember { mutableLongStateOf(-1L) }
    var checkBusy by remember { mutableStateOf(false) }
    var serverVersion by remember { mutableIntStateOf(0) }
    var serverBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun checkUpdates() {
        if (!canDocker || checkBusy) return
        checkBusy = true
        val endpoint = selectedEndpointId.takeIf { it > 0L }
        scope.launch {
            try {
                // 指定主机时只检查该主机，否则提交空对象检查全部主机。
                val body =
                    if (endpoint != null) json("endpoint_id" to endpoint)
                    else JSONObject()
                ws.repo.write("docker/updates/check", body, "POST")
                ws.feedback.value =
                    if (endpoint != null) "已提交主机镜像更新检查" else "已提交全部主机镜像更新检查"
                tick++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ws.feedback.value = phaseWriteError(e, "镜像更新检查")
            } finally {
                checkBusy = false
            }
        }
    }

    fun refreshServers() {
        if (!canServers || serverBusy) return
        serverBusy = true
        scope.launch {
            try {
                val result =
                    ws.repo.write("managed-servers/refresh-status", JSONObject(), "POST")
                val counts = parseServerRefreshResult(result)
                ws.feedback.value =
                    if (counts.checked != null)
                        "已刷新 ${counts.checked} 台服务器 · 在线 ${counts.online ?: 0} · 离线 ${counts.offline ?: 0}"
                    else "服务器状态刷新已提交"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val status = (e as? Fault)?.status
                ws.feedback.value =
                    when (status) {
                        403 -> "当前账号无权刷新服务器状态，已重新读取最新结果"
                        404 -> "当前后端不支持服务器状态刷新"
                        else -> phaseWriteError(e, "服务器状态刷新")
                    }
            } finally {
                serverBusy = false
                // 无论成功或权限降级都重新 GET 一次，保证展示最新状态。
                serverVersion++
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HomePageHeader(
            eyebrow = "DEVICES / DOCKER & SERVERS",
            title = "设备巡检",
            modifier = Modifier.fillMaxWidth(),
            rightContent = {
                when (activeTab) {
                    "Docker 工作台" -> {
                        OutlinedButton(
                            onClick = ::checkUpdates,
                            enabled = !checkBusy,
                            shape = RoundedCornerShape(tokens.controlRadius),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                if (checkBusy) "检查中…" else "检查镜像更新",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (checkBusy) tokens.textTertiary else tokens.accent,
                                maxLines = 1,
                            )
                        }
                        IconButton({ tick++ }) {
                            Icon(Icons.Rounded.Refresh, "刷新设备巡检", tint = tokens.accent)
                        }
                    }
                    "服务器状态" ->
                        OutlinedButton(
                            onClick = ::refreshServers,
                            enabled = !serverBusy,
                            shape = RoundedCornerShape(tokens.controlRadius),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                if (serverBusy) "刷新中…" else "立即刷新",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (serverBusy) tokens.textTertiary else tokens.accent,
                                maxLines = 1,
                            )
                        }
                }
            },
        )
        if (visibleTabs.isEmpty()) {
            HomeCard(accentBarColor = tokens.warning) {
                Text(
                    "当前账号暂无设备巡检权限",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.textPrimary,
                )
                Detail("需要 DOCKER_READ 或 MANAGED_SERVER_READ 权限后才能查看 Docker 工作台或服务器状态。")
            }
        } else {
            HomeSectionTabs(
                items = visibleTabs,
                selected = activeTab,
                label = { it },
                onSelect = { tab = it },
                modifier = Modifier.fillMaxWidth(),
            )
            when (activeTab) {
                "Docker 工作台" ->
                    DockerWorkbenchTab(
                        ws = ws,
                        enabled = enabled,
                        version = tick,
                        selectedEndpointId = selectedEndpointId,
                        onSelectEndpoint = { selectedEndpointId = it },
                        onRefresh = { tick++ },
                    )
                else ->
                    ManagedServersTab(
                        ws = ws,
                        version = serverVersion,
                        pageTick = tick,
                    )
            }
        }
    }
}

/** 将写操作异常转换为友好提示，区分 403/404/409。 */
internal fun phaseWriteError(error: Exception, action: String): String =
    when ((error as? Fault)?.status) {
        403 -> "当前账号没有${action}权限"
        404 -> "当前后端不支持${action}"
        409 -> "状态已变化，请刷新后重试"
        else -> "${action}未确认 · ${error.friendly()}"
    }

/** Docker 工作台：多主机切换、镜像更新检查、异步升级追踪、Compose 分组与容器操作。 */
@Composable
private fun DockerWorkbenchTab(
    ws: Workspace,
    enabled: Boolean,
    version: Any?,
    selectedEndpointId: Long,
    onSelectEndpoint: (Long) -> Unit,
    onRefresh: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val repo = ws.repo
    val scope = rememberCoroutineScope()
    // DOCKER_MANAGE 为容器写操作主权限，同时兼容后端可能提供的写权限别名。
    val canManage =
        repo.account.can("DOCKER_MANAGE") ||
            repo.account.can("DOCKER_WRITE") ||
            repo.account.can("DOCKER_CONTROL")
    val endpointsLoad =
        rememberHubRemote("docker-endpoints", version) {
            parseDockerEndpoints(repo.read("docker/endpoints"))
        }
    val endpoints = (endpointsLoad as? HubRemote.Ok)?.value.orEmpty()
    val endpointIds =
        if (endpoints.size > 1) listOf(-1L) + endpoints.map { it.id }
        else endpoints.map { it.id }
    val effectiveEndpointId =
        if (selectedEndpointId in endpointIds) selectedEndpointId
        else endpointIds.firstOrNull() ?: -1L
    val endpointTabs = endpointIds.ifEmpty { listOf(-1L) }
    val endpointsById = endpoints.associateBy { it.id }

    // 本地上刷计数器：活跃任务全部结束后自动刷新一次容器列表与任务列表。
    var containersTick by remember { mutableIntStateOf(0) }
    var jobPage by remember { mutableStateOf<DockerJobPage?>(null) }
    var cursors by remember { mutableStateOf(emptyList<Long>()) }
    var showHistory by remember { mutableStateOf(false) }
    var jobsError by remember { mutableStateOf("") }
    var jobsLoaded by remember { mutableStateOf(false) }
    var reloadJobs by remember { mutableIntStateOf(0) }
    val containerVersion = Triple(version, containersTick, effectiveEndpointId)

    if (endpointTabs.size > 1 || endpoints.isNotEmpty()) {
        HomeSectionTabs(
            items = endpointTabs,
            selected = effectiveEndpointId,
            label = { id ->
                if (id == -1L) "全部主机"
                else {
                    val ep = endpointsById[id]
                    val suffix = if (ep?.online == true) "在线" else "离线"
                    "${ep?.name ?: "主机 #$id"} · $suffix"
                }
            },
            onSelect = onSelectEndpoint,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    val containersLoad: HubRemote<DockerContainersSnapshot> = when {
        endpointsLoad == HubRemote.Loading -> HubRemote.Loading
        endpointsLoad is HubRemote.Error && endpointsLoad.status in setOf(401, 403) -> endpointsLoad
        else -> key(containerVersion, endpoints) {
            produceState<HubRemote<DockerContainersSnapshot>>(HubRemote.Loading) {
                try {
                    val targets = endpoints.filter { it.isActive }
                    if (effectiveEndpointId <= 0 && targets.size > 1) {
                        loadDockerHosts(targets, { repo.read(it) }) { value = HubRemote.Ok(it) }
                    } else {
                        val filter = if (effectiveEndpointId > 0) "&endpoint_id=$effectiveEndpointId" else ""
                        val snapshot = parseDockerContainers(repo.read("docker/containers?compact=true$filter"))
                        currentCoroutineContext().ensureActive()
                        value = HubRemote.Ok(snapshot)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    value = HubRemote.Error(e.friendly(), (e as? Fault)?.status ?: 0)
                }
            }.value
        }
    }
    val snapshot = (containersLoad as? HubRemote.Ok)?.value
    val containers = snapshot?.items.orEmpty()

    // 历史记录按游标读取。活跃任务独立于历史页，后台停轮询，恢复时复核。
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, version, reloadJobs, cursors) {
        jobsLoaded = false
        val cursor = cursors.lastOrNull()?.let { "&before_id=$it" }.orEmpty()
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                try {
                    val data = repo.read("docker/update-jobs?paged=true&limit=20$cursor")
                    ensureActive()
                    val current = dockerJobPage(data)
                    if (jobPage?.active?.isNotEmpty() == true && current.active.isEmpty()) containersTick++
                    jobPage = current
                    jobsError = ""
                    jobsLoaded = true
                    if (current.active.isEmpty()) break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    jobsLoaded = true
                    val status = (e as? Fault)?.status
                    jobsError = when (status) {
                        403 -> "当前账号无权查看升级任务"
                        404 -> "当前后端不支持升级任务接口"
                        else -> "升级任务读取失败 · ${e.friendly()}"
                    }
                    if (status in setOf(401, 403, 404)) {
                        jobPage = null
                        break
                    }
                    if (jobPage?.active.isNullOrEmpty()) break
                }
                delay(3000L)
            }
        }
    }
    val activeJobs = jobPage?.active.orEmpty()
    val jobs = jobPage?.history.orEmpty()

    var busyKey by remember { mutableStateOf("") }
    var pendingAction by remember { mutableStateOf<Pair<DockerContainer, String>?>(null) }
    var pendingUpgrade by remember { mutableStateOf<DockerContainer?>(null) }
    var logTarget by remember { mutableStateOf<DockerContainer?>(null) }

    fun submitContainerAction(container: DockerContainer, action: String) {
        if (!enabled || !canManage || busyKey.isNotBlank()) return
        busyKey = "${container.endpointId}:${container.id}:$action"
        scope.launch {
            try {
                ws.repo.write(
                    "docker/endpoints/${container.endpointId}/containers/${container.id}/actions",
                    json("action" to action, "stop_timeout_seconds" to 10),
                    "POST",
                )
                ws.feedback.value =
                    when (action) {
                        "restart" -> "已提交重启 · ${container.name}"
                        "start" -> "已提交启动 · ${container.name}"
                        "stop" -> "已提交停止 · ${container.name}"
                        else -> "已提交容器操作 · ${container.name}"
                    }
                onRefresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ws.feedback.value =
                    phaseWriteError(
                        e,
                        when (action) {
                            "restart" -> "重启容器"
                            "start" -> "启动容器"
                            else -> "停止容器"
                        },
                    )
            } finally {
                busyKey = ""
            }
        }
    }

    fun submitUpgrade(container: DockerContainer) {
        if (!enabled || !canManage || busyKey.isNotBlank()) return
        busyKey = "${container.endpointId}:${container.id}:upgrade"
        scope.launch {
            try {
                // 创建异步升级任务，随后立即重载任务列表并触发 3 秒进度轮询。
                ws.repo.write(
                    "docker/update-jobs",
                    json(
                        "targets" to
                            listOf(
                                json(
                                    "endpoint_id" to container.endpointId,
                                    "container_id" to container.id,
                                )
                            ),
                        "mode" to "upgrade",
                    ),
                    "POST",
                )
                ws.feedback.value = "已提交升级任务 · ${container.name}"
                reloadJobs++
                onRefresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ws.feedback.value = phaseWriteError(e, "升级镜像")
            } finally {
                busyKey = ""
            }
        }
    }

    fun cancelJob(job: DockerUpdateJob) {
        if (busyKey.isNotBlank()) return
        busyKey = "job:${job.id}"
        scope.launch {
            try {
                ws.repo.write("docker/update-jobs/${job.id}/cancel", JSONObject(), "POST")
                ws.feedback.value = "已提交中止升级任务 #${job.id}"
                reloadJobs++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ws.feedback.value = phaseWriteError(e, "中止升级任务")
            } finally {
                busyKey = ""
            }
        }
    }

    fun cancelActiveJobs() {
        if (busyKey.isNotBlank()) return
        busyKey = "job:cancel-active"
        scope.launch {
            try {
                ws.repo.write("docker/update-jobs/cancel-active", JSONObject(), "POST")
                ws.feedback.value = "已提交清理进行中升级任务"
                reloadJobs++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ws.feedback.value = phaseWriteError(e, "清理进行中任务")
            } finally {
                busyKey = ""
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // 活跃任务进度追踪卡片。
        if (activeJobs.isNotEmpty()) {
            ActiveUpgradeCard(
                jobs = activeJobs,
                busy = busyKey,
                onCancel = ::cancelJob,
                onCancelActive = ::cancelActiveJobs,
            )
        } else if (!showHistory && jobsLoaded && jobs.isNotEmpty() && jobsError.isBlank()) {
            RecentUpgradeCard(job = jobs.first())
        }
        if (jobPage?.moreActive == true) Detail("活跃区显示最近 200 项，其余任务可在历史页查阅")
        if (jobsError.isNotBlank()) FailureLine(jobsError) { reloadJobs++ }
        if (jobPage != null) {
            TextButton({
                showHistory = !showHistory
                if (!showHistory) cursors = emptyList()
            }) { Text(if (showHistory) "收起升级历史" else "查看升级历史") }
            if (showHistory) {
                if (!jobsLoaded) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (jobsError.isBlank()) {
                    jobs.forEach { job -> key(job.id) { RecentUpgradeCard(job, history = true) } }
                    if (jobs.isEmpty()) Detail("本页暂无已结束的任务")
                }
                val next = jobPage?.next
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton({ cursors = cursors.dropLast(1) }, enabled = jobsLoaded && cursors.isNotEmpty()) {
                        Text("上一页")
                    }
                    Detail("第 ${cursors.size + 1} 页")
                    TextButton({ if (next != null && next !in cursors) cursors = cursors + next },
                        enabled = jobsLoaded && jobsError.isBlank() && next != null) { Text("下一页") }
                }
            }
        }

        when (containersLoad) {
            HubRemote.Loading -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Detail("正在读取 Docker 主机与容器")
            }
            is HubRemote.Error -> {
                val message =
                    when (containersLoad.status) {
                        403 -> "当前账号无权读取 Docker 容器"
                        404 -> "当前后端不支持 Docker 巡检接口"
                        else -> "Docker 容器读取失败 · ${containersLoad.message}"
                    }
                FailureLine(message, onRefresh)
            }
            is HubRemote.Ok -> {
                val loaded = containersLoad.value
                if (loaded.totalHosts > 1) {
                    Detail("已读取 ${loaded.loadedHosts} / ${loaded.totalHosts} 台主机")
                    if (loaded.loadedHosts < loaded.totalHosts) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                val endpoint = endpointsById[effectiveEndpointId]
                val summary =
                    loaded.endpointStatuses.firstOrNull { it.endpointId == effectiveEndpointId }
                val partialEndpoints =
                    endpoints.filter { !it.online }.map { it.name }.ifEmpty {
                        loaded.endpointStatuses
                            .filter { !it.success }
                            .map { it.endpointName.ifBlank { "主机 #${it.endpointId}" } }
                    }
                // 离线或连接失败时给出降级提示卡片。
                if (endpoint != null && !endpoint.online) {
                    HomeCard(accentBarColor = tokens.danger) {
                        Text(
                            "主机离线 · ${endpoint.name}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = tokens.textPrimary,
                        )
                        Detail(
                            endpoint.lastError.ifBlank { "请检查 Docker 主机连通性与连接配置。" },
                            error = true,
                        )
                        if (endpoint.lastCheckedAt > 0L)
                            Detail("最近检测 ${stamp(endpoint.lastCheckedAt)}")
                    }
                } else if (summary != null && !summary.success) {
                    HomeCard(accentBarColor = tokens.danger) {
                        Text(
                            "主机读取异常 · ${summary.endpointName.ifBlank { endpoint?.name ?: "Docker 主机" }}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = tokens.textPrimary,
                        )
                        Detail(
                            summary.message.ifBlank { endpoint?.lastError ?: "主机未返回容器数据。" },
                            error = true,
                        )
                    }
                } else if (effectiveEndpointId <= 0L && partialEndpoints.isNotEmpty()) {
                    HomeCard(accentBarColor = tokens.warning) {
                        Text(
                            "部分主机离线",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = tokens.textPrimary,
                        )
                        Detail("离线主机：${partialEndpoints.joinToString("、")}")
                    }
                }
                if (loaded.partial)
                    Detail("部分主机数据未更新，当前列表可能不完整。")
                if (endpointsLoad is HubRemote.Error && endpointsLoad.status !in setOf(403, 404))
                    Detail("Docker 主机列表读取失败 · ${endpointsLoad.message}")
                if (containers.isEmpty()) {
                    HomeCard(accentBarColor = tokens.border) {
                        Text(
                            "暂无容器数据",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.textPrimary,
                        )
                        Detail("所选主机当前没有返回任何容器，或主机处于离线状态。")
                    }
                } else {
                    val updateCount = containers.count { it.hasUpdate }
                    val stoppedCount = containers.count { !it.running }
                    HubMetricGrid(
                        listOf(
                            HubMetric(
                                "容器总数",
                                containers.size.toString(),
                                if (loaded.loadedHosts < loaded.totalHosts) "正在读取"
                                else if (loaded.partial) "部分数据" else "已同步",
                                tokens.accent,
                            ),
                            HubMetric(
                                "可升级镜像",
                                updateCount.toString(),
                                if (updateCount > 0) "可提交异步升级" else "全部为最新",
                                if (updateCount > 0) tokens.warning else tokens.success,
                            ),
                            HubMetric(
                                "运行中",
                                (containers.size - stoppedCount).toString(),
                                "已停止 $stoppedCount",
                                tokens.success,
                            ),
                            HubMetric(
                                "活跃升级任务",
                                activeJobs.size.toString(),
                                if (activeJobs.isEmpty()) "当前空闲" else "自动轮询中",
                                tokens.purple,
                            ),
                        )
                    )
                    val groups = remember(containers) { groupDockerContainers(containers) }
                    var expanded by remember { mutableStateOf<Set<String>?>(null) }
                    val expandedGroups = expanded ?: defaultExpandedDockerGroups(groups)
                    groups.forEach { group ->
                        val isExpanded = group.key in expandedGroups
                        val groupUpdates = group.containers.count { it.hasUpdate }
                        HomeCard(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        val current = expanded ?: defaultExpandedDockerGroups(groups)
                                        expanded =
                                            if (group.key in current) current - group.key
                                            else current + group.key
                                    },
                            accentBarColor =
                                if (groupUpdates > 0) tokens.warning else tokens.border,
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    if (isExpanded) Icons.Rounded.ExpandLess
                                    else Icons.Rounded.ExpandMore,
                                    if (isExpanded) "收起分组" else "展开分组",
                                    tint = tokens.accent,
                                )
                                Column(
                                    Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        group.label,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = tokens.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${group.containers.size} 个容器" +
                                            if (groupUpdates > 0) " · $groupUpdates 项可升级" else "",
                                        style =
                                            MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = HomeMonoFont
                                            ),
                                        color =
                                            if (groupUpdates > 0) tokens.warning
                                            else tokens.textTertiary,
                                    )
                                }
                                if (groupUpdates > 0)
                                    HomeBadge(
                                        text = "$groupUpdates 项可升级",
                                        color = tokens.warning,
                                        mono = true,
                                    )
                            }
                        }
                        if (isExpanded) {
                            var visible by remember(group.key, effectiveEndpointId) { mutableIntStateOf(30) }
                            group.containers.take(visible).forEach { container ->
                                key("docker-${container.endpointId}-${container.id}") {
                                    DockerContainerCard(
                                        container = container,
                                        canManage = canManage,
                                        enabled = enabled,
                                        busy = busyKey.isNotBlank(),
                                        onLogs = { logTarget = container },
                                        onAction = { action ->
                                            pendingAction = container to action
                                        },
                                        onUpgrade = { pendingUpgrade = container },
                                    )
                                }
                            }
                            if (group.containers.size > visible)
                                TextButton({ visible += 30 }) { Text("加载更多容器") }
                        }
                    }
                }
            }
        }
    }

    pendingAction?.let { (container, action) ->
        val actionLabel =
            when (action) {
                "restart" -> "重启"
                "start" -> "启动"
                else -> "停止"
            }
        AlertDialog(
            onDismissRequest = { if (busyKey.isBlank()) pendingAction = null },
            containerColor = tokens.bgDialog,
            shape = RoundedCornerShape(tokens.cardRadius),
            title = { Text("$actionLabel 容器") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        container.name,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    Text(
                        "将通过 Docker 端点 #${container.endpointId} 执行「$actionLabel」操作。",
                        color = tokens.textSecondary,
                    )
                    if (action == "stop" && container.protected)
                        Detail("该容器受保护，不允许停止操作。", error = true)
                }
            },
            confirmButton = {
                Button(
                    {
                        pendingAction = null
                        submitContainerAction(container, action)
                    },
                    enabled =
                        enabled &&
                            canManage &&
                            busyKey.isBlank() &&
                            !(action == "stop" && container.protected),
                    shape = RoundedCornerShape(tokens.controlRadius),
                ) {
                    Text("确认$actionLabel")
                }
            },
            dismissButton = {
                TextButton({ pendingAction = null }) { Text("取消") }
            },
        )
    }
    pendingUpgrade?.let { container ->
        AlertDialog(
            onDismissRequest = { if (busyKey.isBlank()) pendingUpgrade = null },
            containerColor = tokens.bgDialog,
            shape = RoundedCornerShape(tokens.cardRadius),
            title = { Text("升级镜像") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        container.name,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    Text(
                        container.image.ifBlank { container.imageVersion }.ifBlank { "当前镜像" },
                        color = tokens.textSecondary,
                    )
                    Detail("将创建异步升级任务并重建容器，过程可在进度卡片中查看或中止。")
                }
            },
            confirmButton = {
                Button(
                    {
                        pendingUpgrade = null
                        submitUpgrade(container)
                    },
                    enabled = enabled && canManage && busyKey.isBlank(),
                    shape = RoundedCornerShape(tokens.controlRadius),
                ) {
                    Text("确认升级")
                }
            },
            dismissButton = {
                TextButton({ pendingUpgrade = null }) { Text("取消") }
            },
        )
    }
    logTarget?.let { container ->
        ContainerLogsDialog(ws = ws, container = container, onDismiss = { logTarget = null })
    }
}

/** 活跃升级任务进度卡片：应用 cyberFocusFrame 与阶段进度条。 */
@Composable
private fun ActiveUpgradeCard(
    jobs: List<DockerUpdateJob>,
    busy: String,
    onCancel: (DockerUpdateJob) -> Unit,
    onCancelActive: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    // HomeCard 的 focus 参数内部应用 cyberFocusFrame，突出正在进行的升级任务。
    HomeCard(focus = true, accentBarColor = tokens.accent) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HomeStatusLamp(color = tokens.accent, size = 8.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "升级任务进行中",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                Text(
                    "活跃 ${jobs.size} 项 · 每 3 秒自动刷新进度",
                    style =
                        MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textTertiary,
                )
            }
            OutlinedButton(
                onClick = onCancelActive,
                enabled = busy.isBlank(),
                shape = RoundedCornerShape(tokens.controlRadius),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    if (busy == "job:cancel-active") "清理中…" else "清理进行中任务",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (busy.isBlank()) tokens.accent else tokens.textTertiary,
                    maxLines = 1,
                )
            }
        }
        jobs.forEach { job ->
            key("upgrade-job-${job.id}") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HorizontalDivider(color = tokens.borderLight)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                job.containerName.ifBlank { "容器 #${job.containerId}" },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = tokens.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta =
                                buildList {
                                        if (job.endpointName.isNotBlank()) add(job.endpointName)
                                        if (job.composeProject.isNotBlank())
                                            add(job.composeProject)
                                        if (job.imageRef.isNotBlank()) add(job.imageRef)
                                    }
                                    .joinToString(" · ")
                            if (meta.isNotBlank())
                                Text(
                                    meta,
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = HomeMonoFont
                                        ),
                                    color = tokens.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                        }
                        val kind = dockerJobStatusKind(job.normalizedStatus)
                        HomeBadge(
                            text = dockerJobStatusLabel(job.normalizedStatus),
                            color = phaseStateColor(kind, tokens),
                            dot = true,
                            mono = true,
                        )
                    }
                    val progress = dockerStageProgress(job.stage)
                    HomeProgressBar(
                        progress = progress,
                        color = tokens.accent,
                        modifier = Modifier.fillMaxWidth(),
                        height = 6.dp,
                    )
                    Text(
                        "阶段 ${dockerStageLabel(job.stage)} · 进度 ${(progress * 100).toInt()}%" +
                            if (job.batchId.isNotBlank()) " · 批次 ${job.batchId}" else "",
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont,
                                fontWeight = FontWeight.Bold,
                            ),
                        color = tokens.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (job.errorMessage.isNotBlank())
                        Detail(job.errorMessage, error = true)
                    if (job.logTail.isNotBlank()) {
                        val tail =
                            job.logTail
                                .trim()
                                .lineSequence()
                                .toList()
                                .takeLast(4)
                                .joinToString("\n")
                        Box(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(tokens.controlRadius))
                                .background(tokens.bgInput)
                                .border(
                                    1.dp,
                                    tokens.borderLight,
                                    RoundedCornerShape(tokens.controlRadius),
                                )
                                .padding(8.dp)
                        ) {
                            Text(
                                tail,
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace
                                    ),
                                color = tokens.textSecondary,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val started =
                            job.startedAt.takeIf { it > 0L }
                                ?: job.createdAt.takeIf { it > 0L }
                        if (started != null)
                            Text(
                                "开始 ${stamp(started)}",
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.textTertiary,
                            )
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(
                            onClick = { onCancel(job) },
                            enabled = busy.isBlank(),
                            shape = RoundedCornerShape(tokens.controlRadius),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                if (busy == "job:${job.id}") "中止中…" else "中止当前任务",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (busy.isBlank()) tokens.danger else tokens.textTertiary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 最近一次升级任务结果卡片：用于展示完成、失败或已中止状态。 */
@Composable
private fun RecentUpgradeCard(job: DockerUpdateJob, history: Boolean = false) {
    val tokens = LocalHomeTokens.current
    val status = job.normalizedStatus
    val kind = dockerJobStatusKind(status)
    val tone = phaseStateColor(kind, tokens)
    HomeCard(accentBarColor = tone) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    (if (history) "升级任务" else "最近升级任务") +
                        " · ${job.containerName.ifBlank { "容器 #${job.containerId}" }}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val time = job.finishedAt.takeIf { it > 0L } ?: job.createdAt
                Text(
                    (if (job.endpointName.isNotBlank()) job.endpointName + " · " else "") +
                        if (time > 0L) stamp(time) else "暂无时间",
                    style =
                        MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            HomeBadge(text = dockerJobStatusLabel(status), color = tone, dot = true, mono = true)
        }
        if (job.errorMessage.isNotBlank()) Detail(job.errorMessage, error = status == "failed")
    }
}

/** 单容器卡片：状态灯、镜像信息、更新徽标与受控操作按钮。 */
@Composable
private fun DockerContainerCard(
    container: DockerContainer,
    canManage: Boolean,
    enabled: Boolean,
    busy: Boolean,
    onLogs: () -> Unit,
    onAction: (String) -> Unit,
    onUpgrade: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val stateKind = dockerContainerStateKind(container)
    val tone = phaseStateColor(stateKind, tokens)
    val updateBadge = dockerUpdateBadge(container.updateStatus, container.composeUpdateAvailable)
    val updateTone = phaseStateColor(updateBadge.second, tokens)
    val stopped = !container.running
    HomeCard(accentBarColor = tone) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HomeStatusLamp(color = tone, size = 9.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    container.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val imageLine =
                    buildList {
                            if (container.image.isNotBlank()) add(container.image)
                            if (container.imageVersion.isNotBlank())
                                add("版本 ${container.imageVersion}")
                        }
                        .joinToString(" · ")
                if (imageLine.isNotBlank())
                    Text(
                        imageLine,
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont
                            ),
                        color = tokens.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                val stateLine =
                    buildList {
                            val rawState =
                                when {
                                    container.running -> "运行中"
                                    stopped -> "已停止"
                                    else -> friendlyState(container.state)
                                }
                            add(rawState)
                            if (container.health.isNotBlank())
                                add(
                                    "健康 " +
                                        when (container.health.lowercase(Locale.ROOT)) {
                                            "healthy" -> "正常"
                                            "unhealthy" -> "异常"
                                            "starting" -> "检查中"
                                            else -> container.health
                                        }
                                )
                            if (container.status.isNotBlank()) add(container.status)
                            if (container.statusText.isNotBlank()) add(container.statusText)
                        }
                        .joinToString(" · ")
                Text(
                    stateLine,
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = HomeMonoFont
                        ),
                    color = if (container.unhealthy) tokens.danger else tokens.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            HomeBadge(text = updateBadge.first, color = updateTone, mono = true)
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (stopped) HomeBadge("已停止", tokens.textTertiary, mono = true)
            if (container.protected) HomeBadge("受保护", tokens.warning, mono = true)
            if (container.composeService.isNotBlank())
                HomeBadge(container.composeService, tokens.purple, mono = true)
            if (container.composeUpdateAvailable && container.updateStatus != "update_available")
                HomeBadge("可升级", tokens.warning, mono = true)
        }
        val meta =
            buildList {
                    if (container.composeProject.isNotBlank())
                        add("项目 ${container.composeProject}")
                    if (container.ports.isNotBlank()) add("端口 ${container.ports}")
                    if (container.restartCount > 0) add("重启 ${container.restartCount} 次")
                    if (container.endpointName.isNotBlank()) add("主机 ${container.endpointName}")
                }
                .joinToString(" · ")
        if (meta.isNotBlank()) Detail(meta)
        val updateState = container.updateState
        if (updateState != null && updateState.errorMessage.isNotBlank())
            Detail("镜像检测异常 · ${updateState.errorMessage}", error = true)
        else if (container.composeUpdateReason.isNotBlank())
            Detail("Compose 更新提示 · ${container.composeUpdateReason}")
        if (container.protected)
            Detail("受保护容器禁止停止操作，仅允许重启、启动与查看日志。")
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = onLogs,
                shape = RoundedCornerShape(tokens.controlRadius),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    "查看日志",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.accent,
                )
            }
            if (canManage) {
                val canStop = enabled && !busy && !(container.protected && !stopped)
                OutlinedButton(
                    onClick = { onAction("restart") },
                    enabled = enabled && !busy,
                    shape = RoundedCornerShape(tokens.controlRadius),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        "重启",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (enabled && !busy) tokens.accent else tokens.textTertiary,
                    )
                }
                val toggleAction = if (stopped) "start" else "stop"
                val toggleLabel = if (stopped) "启动" else "停止"
                OutlinedButton(
                    onClick = { onAction(toggleAction) },
                    enabled =
                        if (stopped) enabled && !busy
                        else canStop,
                    shape = RoundedCornerShape(tokens.controlRadius),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        toggleLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color =
                            if (
                                (stopped && enabled && !busy) ||
                                    (!stopped && canStop)
                            )
                                tokens.accent
                            else tokens.textTertiary,
                    )
                }
                if (container.hasUpdate) {
                    Button(
                        onClick = onUpgrade,
                        enabled = enabled && !busy,
                        shape = RoundedCornerShape(tokens.controlRadius),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            "升级镜像",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (enabled && !busy) tokens.textOnAccent else tokens.textTertiary,
                        )
                    }
                }
            }
        }
        if (!canManage) Detail("只读模式 · 需要 DOCKER_MANAGE 权限才能重启、启停或升级容器。")
    }
}

/** 容器日志弹窗：关键词实时过滤、等宽字体展示与一键复制。 */
@Suppress("DEPRECATION")
@Composable
private fun ContainerLogsDialog(ws: Workspace, container: DockerContainer, onDismiss: () -> Unit) {
    val tokens = LocalHomeTokens.current
    var tick by remember(container.endpointId, container.id) { mutableIntStateOf(0) }
    val load =
        rememberHubRemote(
            "container-logs-${container.endpointId}-${container.id}",
            tick,
        ) {
            val data =
                ws.repo.read(
                    "docker/endpoints/${container.endpointId}/containers/${container.id}/logs?tail=200"
                )
            data.anyString("logs", "log", "output")
        }
    var keyword by remember(container.endpointId, container.id) { mutableStateOf("") }
    // 任务明确要求使用 LocalClipboardManager 提供一键复制。
    val clipboard = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = tokens.bgDialog,
        shape = RoundedCornerShape(tokens.cardRadius),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "容器日志 · ${container.name}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                Text(
                    "端点 #${container.endpointId} · ${container.id}",
                    style =
                        MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        text = {
            Column(
                Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    keyword,
                    { keyword = it.take(128) },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("关键词过滤") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    shape = RoundedCornerShape(tokens.controlRadius),
                )
                when (load) {
                    HubRemote.Loading -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Detail("正在读取容器日志")
                    }
                    is HubRemote.Error -> {
                        val message =
                            when (load.status) {
                                403 -> "当前账号无权查看该容器日志"
                                404 -> "容器不存在或日志接口不可用"
                                else -> "容器日志读取失败 · ${load.message}"
                            }
                        FailureLine(message) { tick++ }
                    }
                    is HubRemote.Ok -> {
                        val logs = load.value
                        val filtered = filterLogLines(logs, keyword)
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                if (keyword.isBlank()) "${logs.lines().size} 行"
                                else "匹配 ${filtered.lines().size} 行",
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.textTertiary,
                                maxLines = 1,
                            )
                            Spacer(Modifier.weight(1f))
                            TextButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(filtered))
                                    ws.feedback.value =
                                        if (keyword.isBlank()) "已复制容器日志"
                                        else "已复制过滤后的容器日志"
                                },
                                enabled = filtered.isNotBlank(),
                            ) {
                                Text("一键复制", color = tokens.accent)
                            }
                        }
                        Box(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(tokens.controlRadius))
                                .background(tokens.bgInput)
                                .border(
                                    1.dp,
                                    tokens.border,
                                    RoundedCornerShape(tokens.controlRadius),
                                )
                                .padding(10.dp)
                        ) {
                            Text(
                                filtered.ifBlank {
                                    if (logs.isBlank()) "暂无日志" else "没有匹配关键词的日志"
                                },
                                style =
                                    MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace
                                    ),
                                color = tokens.textPrimary,
                                lineHeight = MaterialTheme.typography.bodySmall.lineHeight,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        dismissButton = {
            TextButton(onClick = { tick++ }) { Text("重新读取") }
        },
    )
}

/** 服务器状态页签：只读巡检、30 秒自动刷新、立即刷新与离线错误提示。 */
@Composable
private fun ManagedServersTab(ws: Workspace, version: Any?, pageTick: Any?) {
    val tokens = LocalHomeTokens.current
    val repo = ws.repo
    var servers by remember { mutableStateOf<List<ManagedServer>>(emptyList()) }
    var load by remember { mutableStateOf<HubRemote<List<ManagedServer>>>(HubRemote.Loading) }
    var refreshError by remember { mutableStateOf("") }
    var localTick by remember { mutableIntStateOf(0) }
    val reloadKey = Triple(version, pageTick, localTick)
    LaunchedEffect(reloadKey) {
        if (servers.isEmpty()) load = HubRemote.Loading
        try {
            val parsed = parseManagedServers(repo.read("managed-servers"))
            servers = parsed
            refreshError = ""
            load = HubRemote.Ok(parsed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (servers.isEmpty()) {
                load =
                    HubRemote.Error(
                        e.friendly(),
                        (e as? Fault)?.status ?: 0,
                    )
            } else {
                refreshError = "自动刷新失败 · ${e.friendly()}"
            }
        }
    }
    // 当前页签可见时每 30 秒自动刷新一次受管服务器状态。
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(30_000L)
            localTick++
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (val state = load) {
            HubRemote.Loading -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Detail("正在读取受管服务器状态")
            }
            is HubRemote.Error -> {
                val message =
                    when (state.status) {
                        403 -> "当前账号无权查看受管服务器"
                        404 -> "当前后端不支持受管服务器接口"
                        else -> "受管服务器读取失败 · ${state.message}"
                    }
                FailureLine(message) { localTick++ }
            }
            is HubRemote.Ok -> {
                val list = state.value
                if (refreshError.isNotBlank()) Detail(refreshError, error = true)
                if (list.isEmpty()) {
                    HomeCard(accentBarColor = tokens.border) {
                        Text(
                            "暂无受管服务器",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.textPrimary,
                        )
                        Detail("请先在网页端添加受管服务器，本页仅提供只读状态巡检。")
                    }
                } else {
                    val onlineCount = list.count { it.online }
                    HubMetricGrid(
                        listOf(
                            HubMetric(
                                "受管服务器",
                                list.size.toString(),
                                "只读巡检",
                                tokens.accent,
                            ),
                            HubMetric(
                                "在线",
                                onlineCount.toString(),
                                "每 30 秒自动刷新",
                                tokens.success,
                            ),
                            HubMetric(
                                "离线",
                                (list.size - onlineCount).toString(),
                                if (list.size - onlineCount > 0) "请检查连接或凭据" else "全部在线",
                                if (list.size - onlineCount > 0) tokens.danger else tokens.success,
                            ),
                            HubMetric(
                                "检测状态",
                                if (list.any { it.lastCheckedAt > 0L }) "已检测" else "待检测",
                                list.maxOfOrNull { it.lastCheckedAt }?.takeIf { it > 0L }?.let(::stamp)
                                    ?: "暂无时间",
                                tokens.purple,
                            ),
                        )
                    )
                    list.forEach { server ->
                        key("managed-server-${server.id}") { ManagedServerCard(server) }
                    }
                }
            }
        }
    }
}

/** 受管服务器卡片：只读展示主机、协议、状态灯、检测时间与离线错误。 */
@Composable
private fun ManagedServerCard(server: ManagedServer) {
    val tokens = LocalHomeTokens.current
    val kind =
        when {
            !server.isActive -> "muted"
            server.online -> "ok"
            else -> "danger"
        }
    val tone = phaseStateColor(kind, tokens)
    val address =
        if (server.port > 0) "${server.host}:${server.port}" else server.host.ifBlank { "未配置地址" }
    val statusLabel =
        when {
            !server.isActive -> "已停用"
            server.online -> "在线"
            else -> "离线"
        }
    HomeCard(accentBarColor = tone) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HomeStatusLamp(color = tone, size = 9.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    server.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    address,
                    style =
                        MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta =
                    buildList {
                            if (server.connectionType.isNotBlank())
                                add(server.connectionType)
                            if (server.username.isNotBlank()) add("用户 ${server.username}")
                            if (server.lastStatus.isNotBlank())
                                add("状态 ${friendlyState(server.lastStatus)}")
                        }
                        .joinToString(" · ")
                if (meta.isNotBlank())
                    Text(
                        meta,
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont
                            ),
                        color = tokens.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
            }
            HomeBadge(text = statusLabel, color = tone, dot = true, mono = true)
        }
        if (server.description.isNotBlank()) Detail(server.description)
        Text(
            "最近检测 · ${if (server.lastCheckedAt > 0L) stamp(server.lastCheckedAt) else "暂无时间"}",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
            color = tokens.textTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!server.online && server.lastError.isNotBlank())
            Detail("离线原因 · ${server.lastError}", error = true)
    }
}
