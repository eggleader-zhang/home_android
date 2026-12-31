package com.eggleader.home

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.json
import com.eggleader.home.model.*
import com.eggleader.home.notifications.NotificationsScreen
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/* ============================== 通知中心数据模型 ============================== */

/** 通知历史记录模型。 */
internal data class NotificationHistoryItem(
    val id: Long,
    val eventType: String,
    val title: String,
    val summary: String,
    val status: String,
    val errorMessage: String,
    val createdAt: Long,
    val sentAt: Long,
    val channelName: String,
)

/** 通知渠道（接收机器人）模型。 */
internal data class NotificationChannelInfo(
    val id: String,
    val name: String,
    val channelType: String,
    val isEnabled: Boolean,
    val configJson: String,
    val proxyUrl: String,
)

/** 通知中心可选渠道模型。 */
internal data class NotificationCenterChannel(
    val id: String,
    val name: String,
    val isEnabled: Boolean,
)

/** 通知路由摘要模型。 */
internal data class NotificationRouting(
    val configured: Boolean,
    val needsSelection: Boolean,
    val defaultChannelIds: List<String>,
    val sectionOverrides: Map<String, List<String>>,
    val effectiveChannels: List<String>,
)

/** 影视订阅通知模式模型。 */
internal data class MediaSubscriptionConfig(
    val mode: String,
    val enabledCount: Int,
    val totalCount: Int,
    val exceptionCount: Int,
)

/** 媒体库与公网播放事件规则。 */
internal data class LibraryPlaybackRule(
    val eventType: String,
    val label: String,
    val enabled: Boolean,
    val ruleIds: List<String>,
)

/** 定时推送事件规则。 */
internal data class DailyPushRule(
    val eventType: String,
    val label: String,
    val ruleId: String,
    val enabled: Boolean,
    val cronExpression: String,
    val configured: Boolean,
)

/** 站点与刷流任务通知规则。 */
internal data class SiteBrushRule(
    val taskId: String,
    val taskKey: String,
    val name: String,
    val cronExpression: String,
    val taskEnabled: Boolean,
    val notificationEnabled: Boolean,
    val notificationChannelIds: List<String>,
)

/** 设备与 AI 告警事件规则。 */
internal data class DeviceAiRule(
    val eventType: String,
    val label: String,
    val enabled: Boolean,
    val configSummary: String,
)

/** 通知中心完整配置模型。 */
internal data class NotificationCenter(
    val revision: Long,
    val channels: List<NotificationCenterChannel>,
    val routing: NotificationRouting,
    val mediaSubscription: MediaSubscriptionConfig,
    val libraryPlayback: List<LibraryPlaybackRule>,
    val dailyPush: List<DailyPushRule>,
    val siteBrush: List<SiteBrushRule>,
    val deviceAi: List<DeviceAiRule>,
)

/** 渠道测试发送反馈。 */
internal data class ChannelTestFeedback(val ok: Boolean, val message: String)

/* ============================== 解析与纯函数 ============================== */

/** 解析 GET notifications/history 列表，兼容数组与 { items, total } 包装。 */
internal fun parseNotificationHistory(data: JSONObject): List<NotificationHistoryItem> {
    val rows = jsonRows(data, "items", "history", "results", "records")
    return rows.mapIndexed { index, row ->
        val rawStatus = row.anyString("status", "state", "send_status")
        val successFlag =
            if (row.has("success")) row.anyBool(true, "success") else null
        val status =
            rawStatus.ifBlank {
                when (successFlag) {
                    true -> "sent"
                    false -> "failed"
                    null -> "unknown"
                }
            }
        val eventType = row.anyString("event_type", "event", "type", "category", "rule_key")
        NotificationHistoryItem(
            id = row.anyLong("id", "history_id", "log_id") ?: index.toLong(),
            eventType = eventType,
            title = row.anyString("title", "subject", "event_name", "label"),
            summary =
                row.anyString(
                    "summary",
                    "content",
                    "message",
                    "body",
                    "text",
                    "content_preview",
                ),
            status = status,
            errorMessage =
                row.anyString("error_message", "error", "failure_reason", "error_detail"),
            createdAt = row.anyTime("created_at", "created", "time", "at"),
            sentAt = row.anyTime("sent_at", "sent", "delivered_at"),
            channelName = row.anyString("channel_name", "channel", "channel_type", "target"),
        )
    }
}

/** 通知历史状态是否成功（兼容 sent / success）。 */
internal fun notificationHistorySucceeded(status: String): Boolean =
    status.trim().lowercase(Locale.ROOT) in
        setOf("sent", "success", "succeeded", "delivered", "ok", "completed")

/** 通知历史状态是否失败。 */
internal fun notificationHistoryFailed(status: String): Boolean =
    status.trim().lowercase(Locale.ROOT) in setOf("failed", "error", "fail", "failure")

/** 通知历史状态中文文案。 */
internal fun notificationHistoryStatusLabel(status: String): String =
    when (status.trim().lowercase(Locale.ROOT)) {
        "sent",
        "success",
        "succeeded",
        "delivered",
        "ok",
        "completed" -> "成功"
        "failed",
        "error",
        "fail",
        "failure" -> "失败"
        "pending",
        "queued" -> "待发送"
        "retrying" -> "重试中"
        "skipped" -> "已跳过"
        else -> friendlyState(status)
    }

/** 事件类型中文名映射，未知类型保留原始值。 */
internal fun notificationEventLabel(eventType: String): String =
    when (eventType.trim().lowercase(Locale.ROOT)) {
        "media_subscription",
        "subscription",
        "subscription_update" -> "影视订阅与入库"
        "library_playback",
        "playback",
        "public_playback" -> "媒体库与公网播放"
        "daily_push",
        "daily_push_report",
        "daily_report" -> "定时推送"
        "site_brush",
        "site_checkin",
        "site_refresh",
        "brush" -> "站点与刷流"
        "device_ai",
        "device",
        "device_alert",
        "ai_alert" -> "设备与 AI 告警"
        "task_notification",
        "task",
        "job" -> "定时任务通知"
        "" -> "通知"
        else -> eventType
    }

/** 解析 GET notifications/ 通知渠道列表。 */
internal fun parseNotificationChannels(data: JSONObject): List<NotificationChannelInfo> {
    val rows = jsonRows(data, "items", "channels", "results")
    return rows.mapNotNull { row ->
        val id = row.anyString("id", "channel_id")
        if (id.isBlank()) return@mapNotNull null
        val rawConfig = row.opt("config_json") ?: row.opt("config")
        val configJson =
            when (rawConfig) {
                null,
                JSONObject.NULL -> ""
                is JSONObject,
                is JSONArray -> rawConfig.toString()
                is String -> rawConfig
                else -> rawConfig.toString()
            }
        NotificationChannelInfo(
            id = id,
            name = row.anyString("name", "title").ifBlank { "渠道 #$id" },
            channelType = row.anyString("channel_type", "type").ifBlank { "unknown" },
            isEnabled = row.anyBool(default = true, "is_enabled", "enabled", "active"),
            configJson = configJson,
            proxyUrl = row.anyString("proxy_url", "proxy"),
        )
    }
}

/** 通知渠道类型中文展示名。 */
internal fun notificationChannelTypeLabel(channelType: String): String =
    when (channelType.trim().lowercase(Locale.ROOT)) {
        "telegram" -> "Telegram"
        "discord" -> "Discord"
        "webhook" -> "Webhook"
        "email",
        "smtp" -> "邮件"
        "bark" -> "Bark"
        "pushplus" -> "PushPlus"
        "serverchan",
        "server_chan" -> "Server 酱"
        "dingtalk" -> "钉钉"
        "feishu",
        "lark" -> "飞书"
        "wecom",
        "wechat",
        "wechat_work" -> "企业微信"
        "gotify" -> "Gotify"
        "ntfy" -> "ntfy"
        else -> channelType.ifBlank { "未知类型" }
    }

/** 对配置值做脱敏：只保留长度提示，不泄露任何明文字符。 */
internal fun maskSecretValue(value: String): String {
    val text = value.trim()
    if (text.isEmpty()) return "—"
    return "••••（${text.length} 位）"
}

/** 生成通知渠道配置的脱敏摘要：只展示字段名与脱敏值，不暴露密钥。 */
internal fun maskConfigSummary(configJson: String): String {
    val text = configJson.trim()
    if (text.isEmpty()) return "暂无配置摘要"
    val obj = runCatching { JSONObject(text) }.getOrNull()
    if (obj == null) return "已配置（内容已脱敏）"
    val keys = obj.keys().asSequence().filter { !obj.isNull(it) }.toList()
    if (keys.isEmpty()) return "暂无配置字段"
    return keys.take(6).joinToString(" · ") { key ->
        val raw = obj.opt(key)
        val display =
            when (raw) {
                null,
                JSONObject.NULL -> "—"
                is Boolean -> if (raw) "是" else "否"
                is Number -> "••••"
                is JSONObject,
                is JSONArray -> "已配置"
                is String -> maskSecretValue(raw)
                else -> "••••"
            }
        "$key=$display"
    }
}

/** 将数组或对象字段解析为 ID 列表映射，供 section_overrides 使用。 */
private fun parseIdMap(value: Any?): Map<String, List<String>> {
    val obj = value as? JSONObject ?: return emptyMap()
    val map = LinkedHashMap<String, List<String>>()
    obj.keys().forEach { key ->
        val item = obj.opt(key)
        val ids = phaseJsonIdList(item)
        map[key] = ids
    }
    return map
}

/** 解析 GET notifications/center 完整结构。 */
internal fun parseNotificationCenter(data: JSONObject): NotificationCenter {
    val revision = data.anyLong("revision", "rev", "config_revision") ?: 0L
    val channels =
        phaseJsonObjects(data.optJSONArray("channels")).mapNotNull { row ->
            val id = row.anyString("id", "channel_id")
            if (id.isBlank()) return@mapNotNull null
            NotificationCenterChannel(
                id = id,
                name = row.anyString("name", "title").ifBlank { "渠道 #$id" },
                isEnabled = row.anyBool(default = true, "is_enabled", "enabled"),
            )
        }
    val routingObj = data.optJSONObject("routing") ?: JSONObject()
    val defaultIds =
        phaseJsonIdList(
            routingObj.opt("default_channel_ids") ?: routingObj.opt("default_channels")
        )
    val effectiveIds =
        phaseJsonIdList(
            routingObj.opt("effective_channels")
                ?: routingObj.opt("effective_channel_ids")
                ?: routingObj.opt("channels")
        )
    val routing =
        NotificationRouting(
            configured = routingObj.anyBool(false, "configured", "is_configured"),
            needsSelection =
                routingObj.anyBool(false, "needs_selection", "needs_channel_selection"),
            defaultChannelIds = defaultIds,
            sectionOverrides = parseIdMap(routingObj.opt("section_overrides")),
            effectiveChannels = effectiveIds.ifEmpty { defaultIds },
        )
    val mediaObj = data.optJSONObject("media_subscription") ?: JSONObject()
    val mediaSubscription =
        MediaSubscriptionConfig(
            mode = mediaObj.anyString("mode", "subscription_mode").ifBlank { "off" },
            enabledCount =
                (mediaObj.anyLong("enabled_count", "enabled") ?: 0L)
                    .coerceAtLeast(0L)
                    .toInt(),
            totalCount =
                (mediaObj.anyLong("total_count", "total") ?: 0L)
                    .coerceAtLeast(0L)
                    .toInt(),
            exceptionCount =
                (mediaObj.anyLong("exception_count", "exceptions") ?: 0L)
                    .coerceAtLeast(0L)
                    .toInt(),
        )
    val libraryRows =
        phaseJsonObjects(
            data.optJSONObject("library_playback")?.optJSONArray("items")
                ?: data.optJSONArray("library_playback")
        )
    val libraryPlayback =
        libraryRows.mapNotNull { row ->
            val eventType = row.anyString("event_type", "type", "key", "id")
            if (eventType.isBlank()) return@mapNotNull null
            LibraryPlaybackRule(
                eventType = eventType,
                label = row.anyString("label", "name", "title").ifBlank {
                    notificationEventLabel(eventType)
                },
                enabled = row.anyBool(false, "enabled", "is_enabled"),
                ruleIds =
                    phaseJsonIdList(row.opt("rule_ids"))
                        .ifEmpty { phaseJsonIdList(row.opt("rule_id")) },
            )
        }
    val dailyRows =
        phaseJsonObjects(
            data.optJSONObject("daily_push")?.optJSONArray("items")
                ?: data.optJSONArray("daily_push")
        )
    val dailyPush =
        dailyRows.mapNotNull { row ->
            val eventType = row.anyString("event_type", "type", "key", "id")
            if (eventType.isBlank()) return@mapNotNull null
            val ruleId = row.anyString("rule_id", "id")
            DailyPushRule(
                eventType = eventType,
                label = row.anyString("label", "name", "title").ifBlank {
                    notificationEventLabel(eventType)
                },
                ruleId = ruleId,
                enabled = row.anyBool(false, "enabled", "is_enabled"),
                cronExpression = row.anyString("cron_expression", "cron", "schedule"),
                configured =
                    if (row.has("configured")) row.anyBool(false, "configured")
                    else ruleId.isNotBlank(),
            )
        }
    val siteRows =
        phaseJsonObjects(
            data.optJSONObject("site_brush")?.optJSONArray("items")
                ?: data.optJSONArray("site_brush")
        )
    val siteBrush =
        siteRows.mapNotNull { row ->
            val taskId = row.anyString("task_id", "id")
            val taskKey = row.anyString("task_key", "key").ifBlank { taskId }
            if (taskKey.isBlank()) return@mapNotNull null
            SiteBrushRule(
                taskId = taskId,
                taskKey = taskKey,
                name = row.anyString("name", "title").ifBlank { "任务 #$taskKey" },
                cronExpression = row.anyString("cron_expression", "cron", "schedule"),
                taskEnabled = row.anyBool(default = true, "task_enabled", "enabled"),
                notificationEnabled =
                    row.anyBool(false, "notification_enabled", "notify_enabled", "enabled"),
                notificationChannelIds =
                    phaseJsonIdList(
                        row.opt("notification_channel_ids") ?: row.opt("channel_ids")
                    ),
            )
        }
    val deviceRows =
        phaseJsonObjects(
            data.optJSONObject("device_ai")?.optJSONArray("items")
                ?: data.optJSONArray("device_ai")
        )
    val deviceAi =
        deviceRows.mapNotNull { row ->
            val eventType = row.anyString("event_type", "type", "key", "id")
            if (eventType.isBlank()) return@mapNotNull null
            val config = row.opt("config")
            val summary =
                when (config) {
                    null,
                    JSONObject.NULL -> ""
                    is JSONObject ->
                        if (config.length() > 0) "自定义配置 ${config.length()} 项" else ""
                    is JSONArray ->
                        if (config.length() > 0) "自定义配置 ${config.length()} 项" else ""
                    is String -> config.trim()
                    else -> config.toString()
                }
            DeviceAiRule(
                eventType = eventType,
                label = row.anyString("label", "name", "title").ifBlank {
                    notificationEventLabel(eventType)
                },
                enabled = row.anyBool(false, "enabled", "is_enabled"),
                configSummary = summary,
            )
        }
    return NotificationCenter(
        revision = revision,
        channels = channels,
        routing = routing,
        mediaSubscription = mediaSubscription,
        libraryPlayback = libraryPlayback,
        dailyPush = dailyPush,
        siteBrush = siteBrush,
        deviceAi = deviceAi,
    )
}

/** 将默认接收渠道 ID 映射为机器人名称，已停用渠道附带标记。 */
internal fun notificationDefaultChannelNames(center: NotificationCenter): List<String> {
    val byId = center.channels.associateBy { it.id }
    return center.routing.defaultChannelIds
        .map { id ->
            val channel = byId[id]
            when {
                channel == null -> "渠道 #$id"
                channel.isEnabled -> channel.name
                else -> "${channel.name}（已停用）"
            }
        }
        .distinct()
}

/** 校验规则键是否满足路径白名单字符集要求。 */
internal fun isValidNotificationRuleKey(key: String): Boolean =
    key.isNotBlank() && key.matches(Regex("[a-zA-Z0-9_-]+"))

/** 渠道 ID 是否为数字，用于 notifications/{id}/test 路径校验。 */
internal fun isNumericChannelId(id: String): Boolean =
    id.isNotBlank() && id.matches(Regex("[0-9]+"))

/** 将渠道 ID 列表还原为 JSON 数组：纯数字 ID 使用数值类型，其余保留字符串。 */
internal fun notificationChannelIdArray(ids: List<String>): JSONArray =
    JSONArray().apply {
        ids.forEach { id ->
            if (isNumericChannelId(id)) put(id.toLong()) else put(id)
        }
    }

/* ============================== 通知中心页面 ============================== */

private val NotificationTabs = listOf("个人收件箱", "通知历史", "通知规则", "通知渠道")
private val NotificationHistoryFilters = listOf("全部", "成功", "失败")
private val NotificationRuleSections =
    listOf("media", "library", "daily", "site", "device")

/** 通知中心：个人收件箱、通知历史、通知规则与通知渠道四大视角。 */
@Composable
fun NotificationsHub(ws: Workspace, feed: Feed, enabled: Boolean = true) {
    val tokens = LocalHomeTokens.current
    val repo = ws.repo
    val account = repo.account
    val canHistory = account.can("NOTIFY_HISTORY_READ")
    val canRules = account.can("NOTIFY_RULE_READ")
    val canChannels = account.can("NOTIFY_READ")
    val tabs =
        buildList {
            add("个人收件箱")
            if (canHistory) add("通知历史")
            if (canRules) add("通知规则")
            if (canChannels) add("通知渠道")
        }
    var tab by remember { mutableStateOf("个人收件箱") }
    LaunchedEffect(tabs) {
        if (tab !in tabs) tab = tabs.first()
    }
    val activeTab = if (tab in tabs) tab else tabs.first()
    var tick by remember { mutableIntStateOf(0) }
    val version = feed.busy to tick
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HomePageHeader(
            eyebrow = "NOTIFICATIONS / CENTER",
            title = "通知中心",
            modifier = Modifier.fillMaxWidth(),
            rightContent = {
                IconButton({
                    tick++
                    if (activeTab == "个人收件箱") ws.load()
                }) {
                    Icon(Icons.Rounded.Refresh, "刷新通知中心", tint = tokens.accent)
                }
            },
        )
        HomeSectionTabs(
            items = tabs,
            selected = activeTab,
            label = { it },
            onSelect = { tab = it },
            modifier = Modifier.fillMaxWidth(),
        )
        when (activeTab) {
            "个人收件箱" ->
                NotificationInboxTab(
                    ws = ws,
                    feed = feed,
                    enabled = enabled,
                )
            "通知历史" ->
                NotificationHistoryTab(
                    ws = ws,
                    version = version,
                    enabled = enabled,
                    onRefresh = { tick++ },
                )
            "通知规则" ->
                NotificationRulesTab(
                    ws = ws,
                    version = version,
                    enabled = enabled,
                )
            else ->
                NotificationChannelsTab(
                    ws = ws,
                    version = version,
                    enabled = enabled,
                    onRefresh = { tick++ },
                )
        }
    }
}

/** 个人收件箱页签：复用 NotificationsScreen 并接入全部已读与深链跳转。 */
@Composable
private fun NotificationInboxTab(ws: Workspace, feed: Feed, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    var markingAll by remember { mutableStateOf(false) }
    fun markAllRead() {
        if (!enabled || markingAll) return
        val unread = feed.messages.filter { !it.read }
        if (unread.isEmpty()) {
            ws.feedback.value = "没有未读提醒"
            return
        }
        markingAll = true
        scope.launch {
            var done = 0
            var failed = 0
            val marked = mutableSetOf<Long>()
            for (msg in unread) {
                try {
                    ws.repo.markRead(msg.id)
                    marked.add(msg.id)
                    done++
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed++
                }
            }
            if (done > 0) {
                ws.feed.update { current ->
                    current.copy(
                        messages =
                            current.messages.map { msg ->
                                if (!msg.read && msg.id in marked) msg.copy(read = true) else msg
                            }
                    )
                }
            }
            ws.feedback.value =
                when {
                    failed == 0 -> "已全部标记为已读（$done 条）"
                    done == 0 -> "全部已读未确认，请检查权限或网络后重试"
                    else -> "已标记 $done 条，另有 $failed 条未确认"
                }
            markingAll = false
        }
    }
    NotificationsScreen(
        messages = feed.messages,
        busy = feed.busy,
        error = feed.error,
        more = feed.more,
        markingAll = markingAll,
        onOpen = ws::open,
        onMarkAllRead = ::markAllRead,
        onLoadMore = { ws.load(more = true) },
        onRefresh = { ws.load() },
        modifier = Modifier.fillMaxWidth(),
    )
}

/** 通知历史页签：状态筛选、失败详情展开与受权限控制的重试。 */
@Composable
private fun NotificationHistoryTab(
    ws: Workspace,
    version: Any?,
    enabled: Boolean,
    onRefresh: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val repo = ws.repo
    val scope = rememberCoroutineScope()
    var filter by remember { mutableStateOf("全部") }
    val pager = rememberHubPager(filter, 40)
    val path = pager.path("notifications/history") + when (filter) {
        "成功" -> "&outcome=success"
        "失败" -> "&outcome=failure"
        else -> ""
    }
    val load = rememberHubRemote(path, version) {
        pager.parse(repo.read(path), ::parseNotificationHistory)
    }
    HomeSectionTabs(
        items = NotificationHistoryFilters,
        selected = filter,
        label = { it },
        onSelect = { filter = it },
        modifier = Modifier.fillMaxWidth(),
    )
    var expanded by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var retryingId by remember { mutableStateOf<Long?>(null) }
    val account = repo.account
    // 重试属于写操作，具备规则写权限或通配权限时展示按钮，实际仍以后端 403 为准。
    val canRetry =
        account.can("NOTIFY_RULE_UPDATE") ||
            account.can("NOTIFY_WRITE") ||
            account.can("NOTIFY_RULE_WRITE") ||
            account.can("NOTIFY_UPDATE") ||
            account.can("NOTIFY_HISTORY_WRITE")
    fun retry(item: NotificationHistoryItem) {
        if (!enabled || retryingId != null) return
        retryingId = item.id
        scope.launch {
            try {
                ws.repo.write("notifications/history/${item.id}/retry", JSONObject(), "POST")
                ws.feedback.value = "已提交通知重试 #${item.id}"
                onRefresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ws.feedback.value =
                    when ((e as? Fault)?.status) {
                        403 -> "当前账号没有通知重试权限"
                        404 -> "该通知历史记录不存在或后端不支持重试"
                        else -> phaseWriteError(e, "重试通知")
                    }
            } finally {
                retryingId = null
            }
        }
    }
    when (load) {
        HubRemote.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取通知历史")
        }
        is HubRemote.Error -> {
            val message =
                when (load.status) {
                    403 -> "当前账号无权查看通知历史"
                    404 -> "当前后端不支持通知历史接口"
                    else -> "通知历史读取失败 · ${load.message}"
                }
            FailureLine(message, onRefresh)
        }
        is HubRemote.Ok -> {
            val items = load.value
            if (items.isEmpty()) {
                HomeCard(accentBarColor = tokens.border) {
                    Text(
                        "暂无通知历史",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.textPrimary,
                    )
                    Detail("系统发送通知后会在此保留历史记录。")
                }
            } else {
                val filtered =
                    when (filter) {
                        "成功" -> items.filter { notificationHistorySucceeded(it.status) }
                        "失败" -> items.filter { notificationHistoryFailed(it.status) }
                        else -> items
                    }
                val successCount = items.count { notificationHistorySucceeded(it.status) }
                val failureCount = items.count { notificationHistoryFailed(it.status) }
                Text(
                    "本页 ${items.size} 条 · 成功 $successCount · 失败 $failureCount",
                    style =
                        MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textTertiary,
                )
                if (filtered.isEmpty()) {
                    Blank("该状态暂无通知历史")
                } else {
                    filtered.forEach { item ->
                        key("notification-history-${item.id}-${item.createdAt}") {
                            val open = item.id in expanded
                            val hasError = item.errorMessage.isNotBlank()
                            val statusColor =
                                when {
                                    notificationHistorySucceeded(item.status) -> tokens.success
                                    notificationHistoryFailed(item.status) -> tokens.danger
                                    else -> tokens.warning
                                }
                            HomeCard(
                                accentBarColor = statusColor,
                                onClick =
                                    if (hasError) {
                                        {
                                            expanded =
                                                if (open) expanded - item.id
                                                else expanded + item.id
                                        }
                                    } else null,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(
                                        Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Text(
                                            item.title.ifBlank {
                                                notificationEventLabel(item.eventType)
                                            },
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = tokens.textPrimary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val meta =
                                            buildList {
                                                    add(notificationEventLabel(item.eventType))
                                                    if (item.channelName.isNotBlank())
                                                        add(item.channelName)
                                                    val time =
                                                        item.sentAt.takeIf { it > 0L }
                                                            ?: item.createdAt
                                                    add(if (time > 0L) stamp(time) else "暂无时间")
                                                }
                                                .joinToString(" · ")
                                        Text(
                                            meta,
                                            style =
                                                MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = HomeMonoFont
                                                ),
                                            color = tokens.textTertiary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    HomeBadge(
                                        text =
                                            notificationHistoryStatusLabel(item.status),
                                        color = statusColor,
                                        dot = true,
                                        mono = true,
                                    )
                                }
                                if (item.summary.isNotBlank())
                                    Detail(item.summary)
                                if (hasError) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            if (open) "收起错误详情" else "查看错误详情",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = tokens.danger,
                                        )
                                        Icon(
                                            if (open) Icons.Rounded.ExpandLess
                                            else Icons.Rounded.ExpandMore,
                                            null,
                                            Modifier.size(16.dp),
                                            tint = tokens.danger,
                                        )
                                    }
                                    if (open) {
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
                                if (notificationHistoryFailed(item.status) && canRetry) {
                                    OutlinedButton(
                                        onClick = { retry(item) },
                                        enabled = enabled && retryingId == null,
                                        shape = RoundedCornerShape(tokens.controlRadius),
                                        contentPadding =
                                            PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Text(
                                            if (retryingId == item.id) "重试中…" else "重试",
                                            style = MaterialTheme.typography.labelSmall,
                                            color =
                                                if (enabled && retryingId == null) tokens.accent
                                                else tokens.textTertiary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    pager.Controls(load)
}

/** 通知规则页签：默认接收机器人摘要 + 五大可折叠规则板块 + 轻量写回与 409 刷新。 */
@Composable
private fun NotificationRulesTab(
    ws: Workspace,
    version: Any?,
    enabled: Boolean,
) {
    val tokens = LocalHomeTokens.current
    val repo = ws.repo
    val scope = rememberCoroutineScope()
    var center by remember { mutableStateOf<NotificationCenter?>(null) }
    var loadState by remember { mutableStateOf<HubRemote<NotificationCenter>>(HubRemote.Loading) }
    var reloadTick by remember { mutableIntStateOf(0) }
    var expandedSections by remember { mutableStateOf(NotificationRuleSections.toSet()) }
    var busyKey by remember { mutableStateOf("") }
    LaunchedEffect(version, reloadTick) {
        if (center == null) loadState = HubRemote.Loading
        try {
            val parsed = parseNotificationCenter(repo.read("notifications/center"))
            center = parsed
            loadState = HubRemote.Ok(parsed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (center == null) {
                loadState = HubRemote.Error(e.friendly(), (e as? Fault)?.status ?: 0)
            } else {
                ws.feedback.value = "通知规则刷新失败 · ${e.friendly()}"
            }
        }
    }
    fun submit(
        key: String,
        path: String,
        verb: String,
        body: JSONObject,
        optimistic: (NotificationCenter) -> NotificationCenter,
    ) {
        if (!enabled || busyKey.isNotBlank()) return
        val current = center ?: return
        busyKey = key
        scope.launch {
            try {
                val result = repo.write(path, body, verb)
                // 若后端直接返回完整中心配置则直接替换；否则基于当前数据做乐观更新并同步 revision。
                val full =
                    if (
                        result.has("revision") &&
                            (result.has("channels") ||
                                result.has("routing") ||
                                result.has("media_subscription"))
                    )
                        parseNotificationCenter(result)
                    else null
                val updated =
                    if (full != null) full
                    else {
                        val revision =
                            result.anyLong("revision", "rev") ?: (current.revision + 1L)
                        optimistic(current).copy(revision = revision)
                    }
                center = updated
                loadState = HubRemote.Ok(updated)
                ws.feedback.value = "通知规则已更新"
                // 背景重新拉取权威配置，保证 revision 与各板块计数一致。
                reloadTick++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val status = (e as? Fault)?.status
                ws.feedback.value =
                    when (status) {
                        409 -> "通知配置已被其他设备修改，已自动刷新，请重试"
                        403 -> "当前账号没有修改通知规则的权限"
                        404 -> "通知规则接口需较新后端支持"
                        else -> "通知规则更新未确认 · ${e.friendly()}"
                    }
                if (status == 409 || status == 404) reloadTick++
            } finally {
                busyKey = ""
            }
        }
    }
    fun submitKeyed(
        key: String,
        ruleKey: String,
        buildPath: (String) -> String,
        verb: String,
        body: JSONObject,
        optimistic: (NotificationCenter) -> NotificationCenter,
    ) {
        if (!isValidNotificationRuleKey(ruleKey)) {
            ws.feedback.value = "规则标识不受支持：$ruleKey"
            return
        }
        submit(key, buildPath(ruleKey), verb, body, optimistic)
    }
    when (val state = loadState) {
        HubRemote.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取通知规则")
        }
        is HubRemote.Error -> {
            val message =
                when (state.status) {
                    403 -> "当前账号无权查看通知规则"
                    404 -> "当前后端不支持通知中心规则接口"
                    else -> "通知规则读取失败 · ${state.message}"
                }
            FailureLine(message) { reloadTick++ }
        }
        is HubRemote.Ok -> {
            val data = center ?: state.value
            val defaultNames = notificationDefaultChannelNames(data)
            val enabledChannels = data.channels.filter { it.isEnabled }
            // 默认接收机器人摘要卡片。
            HomeCard(accentBarColor = tokens.accent) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.NotificationsActive, null, tint = tokens.accent)
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            "默认接收机器人",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = tokens.textPrimary,
                        )
                        Text(
                            "已启用渠道 ${enabledChannels.size} / ${data.channels.size} · 配置版本 ${data.revision}",
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = HomeMonoFont
                                ),
                            color = tokens.textTertiary,
                        )
                    }
                }
                if (defaultNames.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        defaultNames.forEach { name ->
                            HomeBadge(name, tokens.accent, mono = true)
                        }
                    }
                } else if (!data.routing.configured || data.routing.needsSelection) {
                    Detail("尚未配置默认接收机器人，请在网页端通知中心完成渠道路由配置。")
                } else {
                    Detail("未设置默认接收机器人，事件将使用分节覆盖或默认策略。")
                }
                if (
                    data.routing.defaultChannelIds.isNotEmpty() &&
                        data.channels.none {
                            it.id in data.routing.defaultChannelIds && it.isEnabled
                        }
                )
                    Detail("默认接收机器人当前均已停用，请在网页端启用或调整路由配置。")
                if (data.routing.sectionOverrides.isNotEmpty())
                    Detail("分节覆盖 ${data.routing.sectionOverrides.size} 项")
            }

            // 1) 影视订阅与入库
            val media = data.mediaSubscription
            RuleSectionCard(
                title = "影视订阅与入库",
                subtitle = "模式 ${mediaModeLabel(media.mode)} · 已启用 ${media.enabledCount}/${media.totalCount} · 例外 ${media.exceptionCount}",
                enabledCount = media.enabledCount,
                totalCount = media.totalCount,
                isExpanded = "media" in expandedSections,
                onToggle = {
                    expandedSections =
                        if ("media" in expandedSections) expandedSections - "media"
                        else expandedSections + "media"
                },
            ) {
                HomeSectionTabs(
                    items = listOf("off", "errors_only", "all"),
                    selected = mediaModeValue(media.mode),
                    label = { mediaModeLabel(it) },
                    onSelect = { mode ->
                        if (mediaModeValue(media.mode) == mode) return@HomeSectionTabs
                        submit(
                            key = "media",
                            path = "notifications/center/media-subscription",
                            verb = "PUT",
                            body =
                                JSONObject()
                                    .put("expected_revision", data.revision)
                                    .put("mode", mode),
                            optimistic = { current ->
                                current.copy(
                                    mediaSubscription =
                                        current.mediaSubscription.copy(mode = mode)
                                )
                            },
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Detail("仅异常：订阅失败、入库异常时通知；全部通知：订阅新增与入库成功等全部事件也通知。")
            }

            // 2) 媒体库与公网播放
            RuleSectionCard(
                title = "媒体库与公网播放",
                subtitle = "事件启停 ${data.libraryPlayback.count { it.enabled }}/${data.libraryPlayback.size}",
                enabledCount = data.libraryPlayback.count { it.enabled },
                totalCount = data.libraryPlayback.size,
                isExpanded = "library" in expandedSections,
                onToggle = {
                    expandedSections =
                        if ("library" in expandedSections) expandedSections - "library"
                        else expandedSections + "library"
                },
            ) {
                if (data.libraryPlayback.isEmpty()) {
                    Detail("暂无媒体库与公网播放通知规则。")
                } else {
                    data.libraryPlayback.forEach { rule ->
                        RuleSwitchRow(
                            label = rule.label,
                            detail =
                                buildList {
                                        add(rule.eventType)
                                        if (rule.ruleIds.isNotEmpty())
                                            add("规则 ${rule.ruleIds.joinToString(",")}")
                                    }
                                    .joinToString(" · "),
                            checked = rule.enabled,
                            enabled = enabled && busyKey.isBlank(),
                            busy = busyKey == "library:${rule.eventType}",
                            onCheckedChange = { value ->
                                submitKeyed(
                                    key = "library:${rule.eventType}",
                                    ruleKey = rule.eventType,
                                    buildPath = {
                                        "notifications/center/library-playback/$it"
                                    },
                                    verb = "PUT",
                                    body =
                                        JSONObject()
                                            .put("expected_revision", data.revision)
                                            .put("is_enabled", value),
                                    optimistic = { current ->
                                        current.copy(
                                            libraryPlayback =
                                                current.libraryPlayback.map {
                                                    if (it.eventType == rule.eventType)
                                                        it.copy(enabled = value)
                                                    else it
                                                }
                                        )
                                    },
                                )
                            },
                        )
                    }
                }
            }

            // 3) 定时推送
            RuleSectionCard(
                title = "定时推送",
                subtitle = "已启用 ${data.dailyPush.count { it.enabled }}/${data.dailyPush.size} · 已配置 ${data.dailyPush.count { it.configured }}/${data.dailyPush.size}",
                enabledCount = data.dailyPush.count { it.enabled },
                totalCount = data.dailyPush.size,
                isExpanded = "daily" in expandedSections,
                onToggle = {
                    expandedSections =
                        if ("daily" in expandedSections) expandedSections - "daily"
                        else expandedSections + "daily"
                },
            ) {
                if (data.dailyPush.isEmpty()) {
                    Detail("暂无定时推送规则。")
                } else {
                    data.dailyPush.forEach { rule ->
                        val detail =
                            buildList {
                                    if (rule.cronExpression.isNotBlank())
                                        add("Cron ${rule.cronExpression}")
                                    add(if (rule.configured) "已配置" else "未配置")
                                    if (rule.ruleId.isNotBlank()) add("规则 #${rule.ruleId}")
                                }
                                .joinToString(" · ")
                        RuleSwitchRow(
                            label = rule.label,
                            detail = detail,
                            checked = rule.enabled,
                            enabled = enabled && busyKey.isBlank(),
                            busy = busyKey == "daily:${rule.eventType}",
                            onCheckedChange = { value ->
                                submitKeyed(
                                    key = "daily:${rule.eventType}",
                                    ruleKey = rule.eventType,
                                    buildPath = { "notifications/center/daily-push/$it" },
                                    verb = "PUT",
                                    body =
                                        JSONObject()
                                            .put("expected_revision", data.revision)
                                            .put("is_enabled", value),
                                    optimistic = { current ->
                                        current.copy(
                                            dailyPush =
                                                current.dailyPush.map {
                                                    if (it.eventType == rule.eventType)
                                                        it.copy(enabled = value)
                                                    else it
                                                }
                                        )
                                    },
                                )
                            },
                        )
                    }
                }
            }

            // 4) 站点与刷流
            RuleSectionCard(
                title = "站点与刷流",
                subtitle = "通知开启 ${data.siteBrush.count { it.notificationEnabled }}/${data.siteBrush.size}",
                enabledCount = data.siteBrush.count { it.notificationEnabled },
                totalCount = data.siteBrush.size,
                isExpanded = "site" in expandedSections,
                onToggle = {
                    expandedSections =
                        if ("site" in expandedSections) expandedSections - "site"
                        else expandedSections + "site"
                },
            ) {
                if (data.siteBrush.isEmpty()) {
                    Detail("暂无站点与刷流任务通知规则。")
                } else {
                    data.siteBrush.forEach { rule ->
                        val detail =
                            buildList {
                                    if (rule.cronExpression.isNotBlank())
                                        add("Cron ${rule.cronExpression}")
                                    add(if (rule.taskEnabled) "任务已启用" else "任务已停用")
                                    val ids =
                                        rule.notificationChannelIds.ifEmpty {
                                            data.routing.defaultChannelIds
                                        }
                                    if (ids.isNotEmpty())
                                        add("接收渠道 ${ids.joinToString(",")}")
                                }
                                .joinToString(" · ")
                        RuleSwitchRow(
                            label = rule.name,
                            detail = detail,
                            checked = rule.notificationEnabled,
                            enabled = enabled && busyKey.isBlank(),
                            busy = busyKey == "site:${rule.taskKey}",
                            onCheckedChange = { value ->
                                submitKeyed(
                                    key = "site:${rule.taskKey}",
                                    ruleKey = rule.taskKey,
                                    buildPath = {
                                        "notifications/center/task-notifications/$it"
                                    },
                                    verb = "PUT",
                                    body =
                                        JSONObject()
                                            .put("notification_enabled", value)
                                            .put(
                                                "notification_channel_ids",
                                                notificationChannelIdArray(
                                                    rule.notificationChannelIds.ifEmpty {
                                                        data.routing.defaultChannelIds
                                                    }
                                                ),
                                            ),
                                    optimistic = { current ->
                                        current.copy(
                                            siteBrush =
                                                current.siteBrush.map {
                                                    if (it.taskKey == rule.taskKey)
                                                        it.copy(
                                                            notificationEnabled = value,
                                                            notificationChannelIds =
                                                                rule.notificationChannelIds
                                                                    .ifEmpty {
                                                                        current.routing
                                                                            .defaultChannelIds
                                                                    },
                                                        )
                                                    else it
                                                }
                                        )
                                    },
                                )
                            },
                        )
                    }
                }
            }

            // 5) 设备与 AI 告警
            RuleSectionCard(
                title = "设备与 AI 告警",
                subtitle = "事件启停 ${data.deviceAi.count { it.enabled }}/${data.deviceAi.size}",
                enabledCount = data.deviceAi.count { it.enabled },
                totalCount = data.deviceAi.size,
                isExpanded = "device" in expandedSections,
                onToggle = {
                    expandedSections =
                        if ("device" in expandedSections) expandedSections - "device"
                        else expandedSections + "device"
                },
            ) {
                if (data.deviceAi.isEmpty()) {
                    Detail("暂无设备与 AI 告警规则。")
                } else {
                    data.deviceAi.forEach { rule ->
                        RuleSwitchRow(
                            label = rule.label,
                            detail =
                                buildList {
                                        add(rule.eventType)
                                        if (rule.configSummary.isNotBlank())
                                            add(rule.configSummary)
                                    }
                                    .joinToString(" · "),
                            checked = rule.enabled,
                            enabled = enabled && busyKey.isBlank(),
                            busy = busyKey == "device:${rule.eventType}",
                            onCheckedChange = { value ->
                                submitKeyed(
                                    key = "device:${rule.eventType}",
                                    ruleKey = rule.eventType,
                                    buildPath = { "notifications/center/device-ai/$it" },
                                    verb = "PUT",
                                    body =
                                        JSONObject()
                                            .put("expected_revision", data.revision)
                                            .put("is_enabled", value),
                                    optimistic = { current ->
                                        current.copy(
                                            deviceAi =
                                                current.deviceAi.map {
                                                    if (it.eventType == rule.eventType)
                                                        it.copy(enabled = value)
                                                    else it
                                                }
                                        )
                                    },
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

/** 影视订阅通知模式归一化：只保留 off / errors_only / all。 */
internal fun mediaModeValue(mode: String): String =
    when (mode.trim().lowercase(Locale.ROOT)) {
        "all",
        "errors_only",
        "off" -> mode.trim().lowercase(Locale.ROOT)
        "errors" -> "errors_only"
        else -> "off"
    }

/** 影视订阅通知模式中文文案。 */
internal fun mediaModeLabel(mode: String): String =
    when (mediaModeValue(mode)) {
        "all" -> "全部通知"
        "errors_only" -> "仅异常"
        else -> "关闭"
    }

/** 可折叠规则板块卡片：标题、说明、启用计数徽标与显隐内容。 */
@Composable
private fun RuleSectionCard(
    title: String,
    subtitle: String,
    enabledCount: Int,
    totalCount: Int,
    isExpanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val tone =
        when {
            totalCount <= 0 -> tokens.textTertiary
            enabledCount > 0 -> tokens.accent
            else -> tokens.textTertiary
        }
    HomeCard(accentBarColor = tone) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onToggle),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                if (isExpanded) "收起板块" else "展开板块",
                tint = tokens.accent,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textTertiary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            HomeBadge(
                text = "$enabledCount/$totalCount",
                color = tone,
                mono = true,
            )
        }
        if (isExpanded) content()
    }
}

/** 规则开关行：展示名称、说明、处理中状态与轻量 Switch。 */
@Composable
private fun RuleSwitchRow(
    label: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean,
    busy: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = tokens.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail.isNotBlank())
                Text(
                    if (busy) "正在更新… · $detail" else detail,
                    style =
                        MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = if (busy) tokens.accent else tokens.textTertiary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled && !busy,
        )
    }
}

/** 通知渠道页签：只读展示接收机器人列表与受控测试发送。 */
@Composable
private fun NotificationChannelsTab(
    ws: Workspace,
    version: Any?,
    enabled: Boolean,
    onRefresh: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val repo = ws.repo
    val scope = rememberCoroutineScope()
    val load =
        rememberHubRemote("notification-channels", version) {
            parseNotificationChannels(repo.read("notifications/"))
        }
    var testingId by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<Map<String, ChannelTestFeedback>>(emptyMap()) }
    fun testChannel(channel: NotificationChannelInfo) {
        if (!enabled || testingId != null) return
        if (!isNumericChannelId(channel.id)) {
            results =
                results +
                    (channel.id to
                        ChannelTestFeedback(false, "渠道编号不受支持，无法测试发送"))
            return
        }
        testingId = channel.id
        results = results - channel.id
        scope.launch {
            try {
                ws.repo.write("notifications/${channel.id}/test", JSONObject(), "POST")
                val message = "测试发送成功"
                results = results + (channel.id to ChannelTestFeedback(true, message))
                ws.feedback.value = "${channel.name} · $message"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message =
                    when ((e as? Fault)?.status) {
                        403 -> "当前账号没有测试发送权限"
                        404 -> "通知渠道不存在或测试接口不可用"
                        else -> "测试发送失败 · ${e.friendly()}"
                    }
                results = results + (channel.id to ChannelTestFeedback(false, message))
                ws.feedback.value = "${channel.name} · $message"
            } finally {
                testingId = null
            }
        }
    }
    when (load) {
        HubRemote.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取通知渠道")
        }
        is HubRemote.Error -> {
            val message =
                when (load.status) {
                    403 -> "当前账号无权查看通知渠道"
                    404 -> "当前后端不支持通知渠道接口"
                    else -> "通知渠道读取失败 · ${load.message}"
                }
            FailureLine(message, onRefresh)
        }
        is HubRemote.Ok -> {
            val channels = load.value
            if (channels.isEmpty()) {
                HomeCard(accentBarColor = tokens.border) {
                    Text(
                        "暂无通知渠道",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.textPrimary,
                    )
                    Detail("请先在网页端配置通知接收机器人。本页仅提供只读查看与测试发送。")
                }
            } else {
                Text(
                    "共 ${channels.size} 个渠道 · 已启用 ${channels.count { it.isEnabled }} 个",
                    style =
                        MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textTertiary,
                )
                channels.forEach { channel ->
                    key("notification-channel-${channel.id}") {
                        val tone = if (channel.isEnabled) tokens.success else tokens.textTertiary
                        val feedback = results[channel.id]
                        HomeCard(accentBarColor = tone) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                HomeStatusLamp(color = tone, size = 9.dp)
                                Column(
                                    Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        channel.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = tokens.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${notificationChannelTypeLabel(channel.channelType)} · 渠道 #${channel.id}",
                                        style =
                                            MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = HomeMonoFont
                                            ),
                                        color = tokens.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                HomeBadge(
                                    text = if (channel.isEnabled) "已启用" else "已停用",
                                    color = tone,
                                    dot = true,
                                    mono = true,
                                )
                            }
                            Text(
                                "配置摘要 · ${maskConfigSummary(channel.configJson)}",
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = HomeMonoFont
                                    ),
                                color = tokens.textTertiary,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (channel.proxyUrl.isNotBlank())
                                Text(
                                    "代理 · ${maskSecretValue(channel.proxyUrl)}",
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = HomeMonoFont
                                        ),
                                    color = tokens.textTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                feedback?.let { result ->
                                    Text(
                                        result.message,
                                        Modifier.weight(1f),
                                        style = MaterialTheme.typography.labelSmall,
                                        color =
                                            if (result.ok) tokens.success else tokens.danger,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                } ?: Spacer(Modifier.weight(1f))
                                OutlinedButton(
                                    onClick = { testChannel(channel) },
                                    enabled = enabled && testingId == null,
                                    shape = RoundedCornerShape(tokens.controlRadius),
                                    contentPadding =
                                        PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        if (testingId == channel.id) "发送中…" else "测试发送",
                                        style = MaterialTheme.typography.labelSmall,
                                        color =
                                            if (enabled && testingId == null) tokens.accent
                                            else tokens.textTertiary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
