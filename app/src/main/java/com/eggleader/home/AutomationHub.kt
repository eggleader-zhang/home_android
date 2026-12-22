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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.json
import com.eggleader.home.model.*
import java.util.Locale
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/* ============================== 定时任务与作业数据模型 ============================== */

/** 定时任务配置模型。 */
internal data class AutomationTask(
    val id: Long,
    val taskKey: String,
    val name: String,
    val description: String,
    val cronExpression: String,
    val isEnabled: Boolean,
    val timezone: String,
    val category: String,
    val notificationEnabled: Boolean,
)

/** 作业运行状态模型，用于合并展示任务是否正在执行。 */
internal data class JobStatusInfo(
    val key: String,
    val jobType: String,
    val status: String,
    val running: Boolean,
    val startedAt: Long,
    val message: String,
)

/** 执行历史模型。 */
internal data class JobHistoryItem(
    val id: Long,
    val jobType: String,
    val status: String,
    val startedAt: Long,
    val finishedAt: Long,
    val durationMs: Long,
    val itemsScanned: Int?,
    val itemsAdded: Int?,
    val itemsUpdated: Int?,
    val errorMessage: String,
)

/** 实时日志模型。 */
internal data class JobLogItem(
    val id: Long,
    val jobType: String,
    val level: String,
    val message: String,
    val createdAt: Long,
)

/* ============================== 解析与纯函数 ============================== */

/** 解析 GET tasks/ 列表，兼容数组包装与缺失字段。 */
internal fun parseAutomationTasks(data: JSONObject): List<AutomationTask> {
    val rows = jsonRows(data, "items", "tasks", "results")
    return rows.mapNotNull { row ->
        val id = row.anyLong("id", "task_id") ?: return@mapNotNull null
        AutomationTask(
            id = id,
            taskKey = row.anyString("task_key", "key", "job_type").ifBlank { "task_$id" },
            name = row.anyString("name", "title").ifBlank { "任务 #$id" },
            description = row.anyString("description", "detail", "note"),
            cronExpression = row.anyString("cron_expression", "cron", "schedule"),
            isEnabled = row.anyBool(default = false, "is_enabled", "enabled", "active"),
            timezone = row.anyString("timezone", "tz"),
            category = row.anyString("category", "group", "type"),
            notificationEnabled =
                row.anyBool(default = false, "notification_enabled", "notify_enabled", "notify"),
        )
    }
}

/** 解析 GET jobs/statuses 响应，兼容数组包装、对象映射与多种状态字段。 */
internal fun parseJobStatuses(data: JSONObject): List<JobStatusInfo> {
    val list = ArrayList<JobStatusInfo>()
    fun parseArray(array: JSONArray?) {
        if (array == null) return
        for (i in 0 until array.length()) {
            val row = array.optJSONObject(i) ?: continue
            val jobType = row.anyString("job_type", "task_key", "type", "key", "name")
            val status = row.anyString("status", "state", "current_status")
            val runningFlag =
                row.anyBool(false, "running", "is_running", "active", "in_progress")
            val normalizedStatus = status.trim().lowercase(Locale.ROOT)
            val running =
                runningFlag ||
                    normalizedStatus in
                        setOf("running", "queued", "processing", "active", "in_progress")
            list.add(
                JobStatusInfo(
                    key =
                        row.anyString("task_key", "key", "job_type", "task_id", "id")
                            .ifBlank { jobType },
                    jobType = jobType,
                    status = status,
                    running = running,
                    startedAt = row.anyTime("started_at", "started", "last_run_at"),
                    message = row.anyString("message", "error_message", "detail"),
                )
            )
        }
    }
    var foundArray = false
    for (name in listOf("items", "statuses", "running", "jobs", "results")) {
        val array = data.optJSONArray(name)
        if (array != null) {
            foundArray = true
            parseArray(array)
        }
    }
    if (!foundArray) {
        // 兼容 { "task_key": { "status": "running", ... } } 形式的状态映射。
        data.keys().forEach { key ->
            val value = data.opt(key)
            if (value is JSONObject) {
                val status = value.anyString("status", "state", "current_status")
                val runningFlag =
                    value.anyBool(false, "running", "is_running", "active", "in_progress")
                val normalizedStatus = status.trim().lowercase(Locale.ROOT)
                val running =
                    runningFlag ||
                        normalizedStatus in
                            setOf("running", "queued", "processing", "active", "in_progress")
                list.add(
                    JobStatusInfo(
                        key = key,
                        jobType = value.anyString("job_type", "task_key").ifBlank { key },
                        status = status,
                        running = running,
                        startedAt = value.anyTime("started_at", "started", "last_run_at"),
                        message = value.anyString("message", "error_message", "detail"),
                    )
                )
            }
        }
    }
    return list
}

/** 将运行状态合并到指定任务：按 task_key、job_type 或数字 ID 匹配。 */
internal fun jobStatusForTask(
    statuses: List<JobStatusInfo>,
    task: AutomationTask,
): JobStatusInfo? {
    val idText = task.id.toString()
    return statuses.firstOrNull { info ->
        info.key == task.taskKey ||
            info.jobType == task.taskKey ||
            info.key == idText ||
            info.jobType == idText
    }
}

/** 解析 GET jobs/history 列表，兼容数组包装与缺失耗时。 */
internal fun parseJobHistory(data: JSONObject): List<JobHistoryItem> {
    val rows = jsonRows(data, "items", "history", "jobs", "results", "records")
    return rows.mapIndexed { index, row ->
        val startedAt = row.anyTime("started_at", "started", "created_at", "at")
        val finishedAt = row.anyTime("finished_at", "finished", "ended_at")
        val duration =
            row.anyLong("duration_ms", "duration")?.coerceAtLeast(0L)
                ?: if (startedAt > 0L && finishedAt > startedAt) finishedAt - startedAt else 0L
        JobHistoryItem(
            id = row.anyLong("id", "job_id", "run_id") ?: index.toLong(),
            jobType = row.anyString("job_type", "task_key", "type", "name"),
            status = row.anyString("status", "state"),
            startedAt = startedAt,
            finishedAt = finishedAt,
            durationMs = duration,
            itemsScanned =
                row.anyLong("items_scanned", "scanned", "items_scanned_count")?.toInt(),
            itemsAdded = row.anyLong("items_added", "added", "items_added_count")?.toInt(),
            itemsUpdated = row.anyLong("items_updated", "updated", "items_updated_count")?.toInt(),
            errorMessage = row.anyString("error_message", "error", "message"),
        )
    }
}

/** 解析 GET jobs/logs 列表，兼容数组包装与不同日志字段名。 */
internal fun parseJobLogs(data: JSONObject): List<JobLogItem> {
    val rows = jsonRows(data, "items", "logs", "results", "records")
    return rows.mapIndexed { index, row ->
        JobLogItem(
            id = row.anyLong("id", "log_id") ?: index.toLong(),
            jobType = row.anyString("job_type", "task_key", "type", "source"),
            level = row.anyString("level", "severity", "log_level").ifBlank { "INFO" },
            message = row.anyString("message", "msg", "content", "log", "text"),
            createdAt = row.anyTime("created_at", "timestamp", "time", "at"),
        )
    }
}

/** 任务类型中文文案：覆盖常见后台作业并保留原始类型兜底。 */
internal fun automationJobLabel(jobType: String): String =
    when (jobType.trim().lowercase(Locale.ROOT)) {
        "site_checkin",
        "site-checkin",
        "checkin" -> "站点签到"
        "site_refresh",
        "site-refresh",
        "site_crawl" -> "站点刷新"
        "brush_scan",
        "brush-scan",
        "brush" -> "刷流扫描"
        "media_scan",
        "media-scan",
        "library_scan" -> "媒体库扫描"
        "media_organize",
        "media-organize",
        "organize" -> "媒体整理"
        "subscription_check",
        "subscription-check",
        "subscriptions" -> "订阅检查"
        "daily_push",
        "daily-push" -> "定时推送"
        "backup",
        "backup_database" -> "数据备份"
        "cleanup",
        "cleanup_logs" -> "日志清理"
        else -> jobType.ifBlank { "未知任务" }
    }

/** 作业日志级别归一化为 INFO / WARNING / ERROR。 */
internal fun normalizeJobLogLevel(level: String): String {
    val value = level.trim().lowercase(Locale.ROOT)
    return when {
        value.startsWith("err") || value in setOf("fatal", "critical", "severe") -> "ERROR"
        value.startsWith("warn") || value == "notice" -> "WARNING"
        value.isBlank() || value == "info" || value == "debug" || value == "trace" -> "INFO"
        else -> value.uppercase(Locale.ROOT)
    }
}

/** 日志关键词筛选：同时匹配任务类型、级别与消息，忽略大小写。 */
internal fun filterJobLogs(logs: List<JobLogItem>, keyword: String): List<JobLogItem> {
    val key = keyword.trim()
    if (key.isEmpty()) return logs
    return logs.filter { log ->
        log.message.contains(key, ignoreCase = true) ||
            log.jobType.contains(key, ignoreCase = true) ||
            log.level.contains(key, ignoreCase = true)
    }
}

/* ============================== 定时任务页面 ============================== */

private val AutomationTabs = listOf("定时任务", "执行历史", "实时日志")

/** 定时任务页：任务启停与触发、执行历史与实时日志。 */
@Composable
fun AutomationHub(ws: Workspace, enabled: Boolean) {
    val tokens = LocalHomeTokens.current
    val repo = ws.repo
    val account = repo.account
    val canRead = account.can("JOB_READ") || account.can("JOB_CONFIG")
    val canConfig = account.can("JOB_CONFIG")
    var tab by remember { mutableStateOf("定时任务") }
    var tick by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HomePageHeader(
            eyebrow = "AUTOMATION / JOBS",
            title = "定时任务",
            modifier = Modifier.fillMaxWidth(),
            rightContent = {
                IconButton({ tick++ }) {
                    Icon(Icons.Rounded.Refresh, "刷新定时任务", tint = tokens.accent)
                }
            },
        )
        if (!canRead) {
            HomeCard(accentBarColor = tokens.warning) {
                Text(
                    "当前账号暂无定时任务查看权限",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.textPrimary,
                )
                Detail("需要 JOB_READ 或 JOB_CONFIG 权限后才能查看任务、执行历史与实时日志。")
            }
        } else {
            HomeSectionTabs(
                items = AutomationTabs,
                selected = tab,
                label = { it },
                onSelect = { tab = it },
                modifier = Modifier.fillMaxWidth(),
            )
            when (tab) {
                "定时任务" ->
                    AutomationTasksTab(
                        ws = ws,
                        enabled = enabled,
                        canConfig = canConfig,
                        version = tick,
                        onRefresh = { tick++ },
                    )
                "执行历史" ->
                    JobHistoryTab(
                        ws = ws,
                        version = tick,
                        onRefresh = { tick++ },
                    )
                else ->
                    JobLogsTab(
                        ws = ws,
                        version = tick,
                        onRefresh = { tick++ },
                    )
            }
        }
    }
}

/** 定时任务列表页签：任务配置、运行状态合并、启停开关与二次确认触发。 */
@Composable
private fun AutomationTasksTab(
    ws: Workspace,
    enabled: Boolean,
    canConfig: Boolean,
    version: Any?,
    onRefresh: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val repo = ws.repo
    val scope = rememberCoroutineScope()
    val tasksLoad =
        rememberHubRemote("automation-tasks", version) {
            parseAutomationTasks(repo.read("tasks/"))
        }
    val statusesLoad =
        rememberHubRemote("automation-statuses", version) {
            parseJobStatuses(repo.read("jobs/statuses"))
        }
    val statuses = (statusesLoad as? HubRemote.Ok)?.value.orEmpty()
    // 本地开关覆盖，避免写入后刷新期间开关回跳。
    var overrides by remember { mutableStateOf<Map<Long, Boolean>>(emptyMap()) }
    var busyId by remember { mutableStateOf<Long?>(null) }
    var pendingTrigger by remember { mutableStateOf<AutomationTask?>(null) }

    fun switchTask(task: AutomationTask, value: Boolean) {
        if (!enabled || !canConfig || busyId != null) return
        busyId = task.id
        overrides = overrides + (task.id to value)
        scope.launch {
            try {
                ws.repo.write("tasks/${task.id}", json("is_enabled" to value), "PUT")
                ws.feedback.value =
                    (if (value) "已启用定时任务 · " else "已停用定时任务 · ") + task.name
                onRefresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 写入失败时回滚本地覆盖状态。
                overrides = overrides - task.id
                ws.feedback.value = phaseWriteError(e, "修改定时任务")
            } finally {
                busyId = null
            }
        }
    }

    fun triggerTask(task: AutomationTask) {
        if (!enabled || !canConfig || busyId != null) return
        busyId = task.id
        scope.launch {
            try {
                ws.repo.write("tasks/${task.id}/trigger", JSONObject(), "POST")
                ws.feedback.value = "已触发任务 · ${task.name}"
                onRefresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ws.feedback.value = phaseWriteError(e, "触发定时任务")
            } finally {
                busyId = null
            }
        }
    }

    when (tasksLoad) {
        HubRemote.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取定时任务")
        }
        is HubRemote.Error -> {
            val message =
                when (tasksLoad.status) {
                    403 -> "当前账号无权查看定时任务"
                    404 -> "当前后端不支持定时任务接口"
                    else -> "定时任务读取失败 · ${tasksLoad.message}"
                }
            FailureLine(message, onRefresh)
        }
        is HubRemote.Ok -> {
            val tasks = tasksLoad.value
            if (statusesLoad is HubRemote.Error && statusesLoad.status !in setOf(403, 404))
                Detail("运行状态读取失败 · ${statusesLoad.message}")
            if (tasks.isEmpty()) {
                HomeCard(accentBarColor = tokens.border) {
                    Text(
                        "暂无定时任务",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.textPrimary,
                    )
                    Detail("当前家庭服务未配置任何定时任务。")
                }
            } else {
                val runningCount = statuses.count { it.running }
                HubMetricGrid(
                    listOf(
                        HubMetric(
                            "任务总数",
                            tasks.size.toString(),
                            "已启用 ${tasks.count { it.isEnabled }}",
                            tokens.accent,
                        ),
                        HubMetric(
                            "运行中",
                            runningCount.toString(),
                            if (runningCount > 0) "作业正在执行" else "当前空闲",
                            if (runningCount > 0) tokens.purple else tokens.success,
                        ),
                        HubMetric(
                            "定时通知",
                            tasks.count { it.notificationEnabled }.toString(),
                            "已开启任务通知",
                            tokens.warning,
                        ),
                        HubMetric(
                            "配置权限",
                            if (canConfig) "可操作" else "只读",
                            if (canConfig) "支持启停与触发" else "需要 JOB_CONFIG",
                            if (canConfig) tokens.success else tokens.textTertiary,
                        ),
                    )
                )
                if (!canConfig)
                    Detail("只读模式 · 需要 JOB_CONFIG 权限才能启停或立即触发任务。")
                tasks.forEach { task ->
                    key("task-${task.id}") {
                        val checked = overrides[task.id] ?: task.isEnabled
                        val status = jobStatusForTask(statuses, task)
                        AutomationTaskCard(
                            task = task,
                            checked = checked,
                            running = status?.running == true,
                            runStatus = status,
                            canConfig = canConfig,
                            enabled = enabled,
                            busy = busyId == task.id || busyId != null,
                            onToggle = { switchTask(task, it) },
                            onTrigger = { pendingTrigger = task },
                        )
                    }
                }
            }
        }
    }

    pendingTrigger?.let { task ->
        AlertDialog(
            onDismissRequest = { if (busyId == null) pendingTrigger = null },
            containerColor = tokens.bgDialog,
            shape = RoundedCornerShape(tokens.cardRadius),
            title = { Text("立即触发任务") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        task.name,
                        fontWeight = FontWeight.Bold,
                        color = tokens.textPrimary,
                    )
                    if (task.cronExpression.isNotBlank())
                        Text(
                            "周期 ${task.cronExpression}" +
                                if (task.timezone.isNotBlank()) " · ${task.timezone}" else "",
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = HomeMonoFont
                                ),
                            color = tokens.textSecondary,
                        )
                    Detail("将立即在服务端执行一次该任务，可能影响外部站点或媒体库。")
                }
            },
            confirmButton = {
                Button(
                    {
                        pendingTrigger = null
                        triggerTask(task)
                    },
                    enabled = enabled && canConfig && busyId == null,
                    shape = RoundedCornerShape(tokens.controlRadius),
                ) {
                    Text("确认触发")
                }
            },
            dismissButton = {
                TextButton({ pendingTrigger = null }) { Text("取消") }
            },
        )
    }
}

/** 定时任务卡片：名称、描述、分类、Cron、状态灯/徽标、开关与触发按钮。 */
@Composable
private fun AutomationTaskCard(
    task: AutomationTask,
    checked: Boolean,
    running: Boolean,
    runStatus: JobStatusInfo?,
    canConfig: Boolean,
    enabled: Boolean,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onTrigger: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val tone =
        when {
            running -> tokens.accent
            checked -> tokens.success
            else -> tokens.textTertiary
        }
    HomeCard(accentBarColor = tone) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HomeStatusLamp(color = tone, size = 9.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    task.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (task.description.isNotBlank()) Detail(task.description)
            }
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                HomeBadge(
                    text = if (running) "运行中" else if (checked) "已启用" else "已停用",
                    color = tone,
                    dot = true,
                    mono = true,
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (task.category.isNotBlank())
                HomeBadge(task.category, tokens.purple, mono = true)
            if (task.notificationEnabled)
                HomeBadge("通知已开", tokens.warning, mono = true)
            HomeBadge(automationJobLabel(task.taskKey), tokens.textSecondary, mono = true)
        }
        val schedule =
            buildList {
                    if (task.cronExpression.isNotBlank())
                        add("Cron ${task.cronExpression}")
                    if (task.timezone.isNotBlank()) add(task.timezone)
                }
                .joinToString(" · ")
        if (schedule.isNotBlank())
            Text(
                schedule,
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        fontFamily = HomeMonoFont,
                        fontWeight = FontWeight.Bold,
                    ),
                color = tokens.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        runStatus?.let { info ->
            val statusText =
                buildList {
                        if (info.status.isNotBlank())
                            add("运行状态 ${hubStateLabel(info.status)}")
                        if (info.startedAt > 0L) add("开始 ${stamp(info.startedAt)}")
                        if (info.message.isNotBlank()) add(info.message)
                    }
                    .joinToString(" · ")
            if (statusText.isNotBlank())
                Text(
                    statusText,
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = HomeMonoFont
                        ),
                    color = if (info.running) tokens.accent else tokens.textTertiary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                if (checked) "定时任务已启用" else "定时任务已停用",
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall,
                color = tokens.textSecondary,
            )
            Switch(
                checked = checked,
                onCheckedChange = onToggle,
                enabled = canConfig && enabled && !busy,
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "任务 #${task.id}",
                Modifier.weight(1f),
                style =
                    MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                color = tokens.textTertiary,
            )
            OutlinedButton(
                onClick = onTrigger,
                enabled = canConfig && enabled && !busy,
                shape = RoundedCornerShape(tokens.controlRadius),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    if (busy) "处理中…" else "立即触发",
                    style = MaterialTheme.typography.labelSmall,
                    color =
                        if (canConfig && enabled && !busy) tokens.accent else tokens.textTertiary,
                )
            }
        }
    }
}

/** 执行历史页签：按任务类型筛选、耗时/计数展示与错误详情展开。 */
@Composable
private fun JobHistoryTab(ws: Workspace, version: Any?, onRefresh: () -> Unit) {
    val tokens = LocalHomeTokens.current
    val repo = ws.repo
    val load =
        rememberHubRemote("job-history", version) {
            parseJobHistory(repo.read("jobs/history?limit=50"))
        }
    var filter by remember { mutableStateOf("全部") }
    var expanded by remember { mutableStateOf<Set<Long>>(emptySet()) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (load) {
            HubRemote.Loading -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Detail("正在读取执行历史")
            }
            is HubRemote.Error -> {
                val message =
                    when (load.status) {
                        403 -> "当前账号无权查看执行历史"
                        404 -> "当前后端不支持执行历史接口"
                        else -> "执行历史读取失败 · ${load.message}"
                    }
                FailureLine(message, onRefresh)
            }
            is HubRemote.Ok -> {
                val items = load.value
                if (items.isEmpty()) {
                    HomeCard(accentBarColor = tokens.border) {
                        Text(
                            "暂无执行记录",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.textPrimary,
                        )
                        Detail("后台任务执行后会在此显示历史记录。")
                    }
                } else {
                    val types =
                        listOf("全部") +
                            items
                                .map { it.jobType }
                                .filter { it.isNotBlank() }
                                .distinct()
                                .sorted()
                    val effectiveFilter = if (filter in types) filter else "全部"
                    if (types.size > 1)
                        HomeSectionTabs(
                            items = types,
                            selected = effectiveFilter,
                            label = { if (it == "全部") it else automationJobLabel(it) },
                            onSelect = { filter = it },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    val filtered =
                        if (effectiveFilter == "全部") items
                        else items.filter { it.jobType == effectiveFilter }
                    Text(
                        "共 ${filtered.size} 条 · 成功 ${filtered.count { isJobSuccess(it.status) }} · 失败 ${filtered.count { isJobFailure(it.status) }}",
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont
                            ),
                        color = tokens.textTertiary,
                    )
                    if (filtered.isEmpty()) {
                        Blank("该任务类型暂无执行记录")
                    } else {
                        filtered.forEach { item ->
                            key("job-history-${item.id}-${item.startedAt}") {
                                val open = item.id in expanded
                                JobHistoryCard(
                                    item = item,
                                    expanded = open,
                                    onToggle = {
                                        expanded =
                                            if (open) expanded - item.id
                                            else expanded + item.id
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 判断执行状态是否成功。 */
internal fun isJobSuccess(status: String): Boolean =
    status.trim().lowercase(Locale.ROOT) in
        setOf("success", "succeeded", "completed", "ok", "done", "applied")

/** 判断执行状态是否失败。 */
internal fun isJobFailure(status: String): Boolean =
    status.trim().lowercase(Locale.ROOT) in setOf("failed", "error", "fail", "cancelled", "timeout")

/** 执行历史卡片：类型、状态徽标、耗时、时间、计数与可展开错误详情。 */
@Composable
private fun JobHistoryCard(item: JobHistoryItem, expanded: Boolean, onToggle: () -> Unit) {
    val tokens = LocalHomeTokens.current
    val kind = hubStateKind(item.status)
    val tone = phaseStateColor(kind, tokens)
    val hasError = item.errorMessage.isNotBlank()
    HomeCard(
        accentBarColor = tone,
        onClick = if (hasError) onToggle else null,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    automationJobLabel(item.jobType),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "开始 ${if (item.startedAt > 0L) stamp(item.startedAt) else "暂无时间"}",
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = HomeMonoFont
                        ),
                    color = tokens.textTertiary,
                    maxLines = 1,
                )
            }
            HomeBadge(
                text = hubStateLabel(item.status),
                color = tone,
                dot = true,
                mono = true,
            )
        }
        val metrics =
            buildList {
                    add("耗时 ${formatDurationMs(item.durationMs)}")
                    item.itemsScanned?.let { add("扫描 $it") }
                    item.itemsAdded?.let { add("新增 $it") }
                    item.itemsUpdated?.let { add("更新 $it") }
                }
                .joinToString(" · ")
        Text(
            metrics,
            style =
                MaterialTheme.typography.labelSmall.copy(
                    fontFamily = HomeMonoFont,
                    fontWeight = FontWeight.Bold,
                ),
            color = tokens.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (hasError) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    if (expanded) "收起错误详情" else "查看错误详情",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.danger,
                )
                Icon(
                    if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    null,
                    Modifier.size(16.dp),
                    tint = tokens.danger,
                )
            }
            if (expanded) {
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
                        item.errorMessage,
                        style =
                            MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace
                            ),
                        color = tokens.danger,
                    )
                }
            }
        }
    }
}

/** 实时日志页签：任务类型与关键词筛选、手动刷新与深色等宽日志容器。 */
@Composable
private fun JobLogsTab(ws: Workspace, version: Any?, onRefresh: () -> Unit) {
    val tokens = LocalHomeTokens.current
    val repo = ws.repo
    val load =
        rememberHubRemote("job-logs", version) {
            parseJobLogs(repo.read("jobs/logs?limit=100"))
        }
    var keyword by remember { mutableStateOf("") }
    var typeFilter by remember { mutableStateOf("全部") }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                keyword,
                { keyword = it.take(128) },
                Modifier.weight(1f),
                singleLine = true,
                label = { Text("关键词筛选") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                shape = RoundedCornerShape(tokens.controlRadius),
            )
            OutlinedButton(
                onClick = onRefresh,
                shape = RoundedCornerShape(tokens.controlRadius),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    "刷新",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.accent,
                )
            }
        }
        when (load) {
            HubRemote.Loading -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Detail("正在读取实时日志")
            }
            is HubRemote.Error -> {
                val message =
                    when (load.status) {
                        403 -> "当前账号无权查看实时日志"
                        404 -> "当前后端不支持实时日志接口"
                        else -> "实时日志读取失败 · ${load.message}"
                    }
                FailureLine(message, onRefresh)
            }
            is HubRemote.Ok -> {
                val logs = load.value
                val types =
                    listOf("全部") +
                        logs.map { it.jobType }.filter { it.isNotBlank() }.distinct().sorted()
                val effectiveType = if (typeFilter in types) typeFilter else "全部"
                if (types.size > 1)
                    HomeSectionTabs(
                        items = types,
                        selected = effectiveType,
                        label = { if (it == "全部") it else automationJobLabel(it) },
                        onSelect = { typeFilter = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                val filtered =
                    filterJobLogs(
                        if (effectiveType == "全部") logs
                        else logs.filter { it.jobType == effectiveType },
                        keyword,
                    )
                // 日志容器固定使用深色终端配色，保证等宽日志在双主题下可读。
                val logBg = HomeTokens.CyberDark.bgInput
                val logBorder = HomeTokens.CyberDark.border
                val logMuted = HomeTokens.CyberDark.textTertiary
                val infoColor = HomeTokens.CyberDark.accent
                val warnColor = HomeTokens.CyberDark.warning
                val errorColor = HomeTokens.CyberDark.danger
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        if (keyword.isBlank()) "共 ${filtered.size} 条日志"
                        else "匹配 ${filtered.size} / ${logs.size} 条日志",
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont
                            ),
                        color = tokens.textTertiary,
                    )
                }
                if (filtered.isEmpty()) {
                    HomeCard(accentBarColor = tokens.border) {
                        Text(
                            if (logs.isEmpty()) "暂无实时日志" else "没有匹配筛选条件的日志",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.textPrimary,
                        )
                        Detail("点击刷新可重新读取最近 100 条任务日志。")
                    }
                } else {
                    Box(
                        Modifier.fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .clip(RoundedCornerShape(tokens.cardRadius))
                            .background(logBg)
                            .border(
                                1.dp,
                                logBorder,
                                RoundedCornerShape(tokens.cardRadius),
                            )
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            filtered.forEach { log ->
                                val level = normalizeJobLogLevel(log.level)
                                val color =
                                    when (level) {
                                        "ERROR" -> errorColor
                                        "WARNING" -> warnColor
                                        else -> infoColor
                                    }
                                val stampText =
                                    if (log.createdAt > 0L) stamp(log.createdAt) else "--:--"
                                Text(
                                    "$stampText [$level] ${log.message}",
                                    style =
                                        MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace
                                        ),
                                    color = color,
                                    lineHeight = MaterialTheme.typography.bodySmall.lineHeight,
                                )
                                if (log.jobType.isNotBlank())
                                    Text(
                                        "  ${automationJobLabel(log.jobType)}",
                                        style =
                                            MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = FontFamily.Monospace
                                            ),
                                        color = logMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                            }
                        }
                    }
                }
            }
        }
    }
}
