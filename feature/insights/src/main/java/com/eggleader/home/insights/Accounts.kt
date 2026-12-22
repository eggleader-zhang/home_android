package com.eggleader.home.insights

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import kotlinx.coroutines.*
import org.json.JSONObject

/** 已配置 AI 账号的移动端展示模型。 */
internal data class HubAccountRow(
    val id: String,
    val providerId: String,
    val displayName: String,
    val authMode: String,
    val identity: String,
    val enabled: Boolean,
    val isLocalCli: Boolean,
    val proxyText: String,
    val reporter: String,
    val source: String,
    val status: String,
    val statusGroup: String,
    val statusLabel: String,
    val message: String,
    val lastSuccess: Long,
)

/** Antigravity 本机 agy CLI 上报邮箱发现记录。 */
internal data class DiscoveredIdentity(
    val email: String,
    val deviceName: String,
    val deviceId: String,
    val cliVersion: String,
    val lastSeenAt: Long,
    val matchedAccountId: String,
    val matchedAccountName: String,
)

private fun authModeLabel(mode: String): String =
    when (mode) {
        "oauth",
        "oauth_device_flow",
        "device_code" -> "OAuth 授权"
        "token" -> "访问令牌"
        "api_key" -> "API Key"
        "local_cli" -> "本机 CLI 上报"
        else -> mode
    }

private fun accountIsLocalCli(providerId: String, authMode: String, source: String): Boolean =
    authMode == "local_cli" ||
        providerId.contains("antigravity", ignoreCase = true) ||
        source.contains("cli", ignoreCase = true) ||
        source.contains("local", ignoreCase = true)

/** 解析账号列表；字段缺失时逐项降级，不因单个账号异常丢弃整页。 */
internal fun parseAccounts(data: JSONObject): List<HubAccountRow> {
    val array = data.optJSONArray("accounts") ?: data.optJSONArray("items") ?: return emptyList()
    return (0 until array.length())
        .mapNotNull { array.optJSONObject(it) }
        .map { account ->
            val state = account.optJSONObject("state")
            val meta = state?.optJSONObject("meta")
            val providerId = account.text("providerId")
            val authMode = account.text("authMode")
            val source = meta?.text("source").orEmpty()
            val local = accountIsLocalCli(providerId, authMode, source)
            val status = state?.text("status").orEmpty().ifBlank { "stale" }
            val (group, label) = quotaState(status, emptyList(), local)
            val message =
                state?.text("lastError").orEmpty().ifBlank {
                    state?.text("message").orEmpty()
                }
            HubAccountRow(
                id = account.text("id"),
                providerId = providerId,
                displayName =
                    account.text("displayName").ifBlank { providerDisplayName(providerId) },
                authMode = authMode,
                identity = account.text("accountIdentity"),
                enabled = account.optBoolean("enabled", true),
                isLocalCli = local,
                proxyText = if (local) "" else proxyText(account),
                reporter = formatReporter(meta).ifBlank { if (local) "Vibe Light" else "" },
                source = source,
                status = status,
                statusGroup = group,
                statusLabel = label,
                message = message,
                lastSuccess =
                    state?.optLong("lastSuccessAt", 0)?.takeIf { it > 0 }
                        ?: parseTime(state?.text("lastSuccessAt").orEmpty()),
            )
        }
}

/** 解析 Antigravity 发现接口，兼容 identities/items/discovered/accounts 多种字段。 */
internal fun parseDiscovered(data: JSONObject): List<DiscoveredIdentity> {
    val array =
        data.optJSONArray("identities")
            ?: data.optJSONArray("items")
            ?: data.optJSONArray("discovered")
            ?: data.optJSONArray("accounts")
            ?: return emptyList()
    return (0 until array.length())
        .mapNotNull { array.optJSONObject(it) }
        .mapNotNull { item ->
            val email =
                item.text("email").ifBlank { item.text("accountIdentity") }.trim()
            if (email.isBlank()) null
            else
                DiscoveredIdentity(
                    email = email,
                    deviceName =
                        item.text("deviceName").ifBlank { item.text("reporterDeviceName") },
                    deviceId = item.text("deviceId").ifBlank { item.text("reporterDeviceId") },
                    cliVersion = item.text("cliVersion"),
                    lastSeenAt = item.optLong("lastSeenAt", item.optLong("at", 0)),
                    matchedAccountId =
                        item.text("matchedAccountId").ifBlank { item.text("boundAccountId") },
                    matchedAccountName = item.text("matchedAccountName"),
                )
        }
        .distinctBy { it.email.lowercase() }
}

private sealed interface AccountsState {
    data object Loading : AccountsState

    data class Ready(val accounts: List<HubAccountRow>, val note: String = "") : AccountsState

    data class Failed(val message: String) : AccountsState
}

private sealed interface DiscoveredState {
    data object Loading : DiscoveredState

    data class Ready(val items: List<DiscoveredIdentity>) : DiscoveredState

    data class Degraded(val message: String) : DiscoveredState
}

private fun readErrorMessage(error: Throwable?): String =
    when {
        error is Fault && error.status == 403 -> "当前账号没有读取 AI 账号的权限"
        error is Fault && error.status == 404 -> "当前服务未提供 AI 账号管理接口"
        error is IllegalArgumentException -> "当前客户端未开放 AI 账号管理接口"
        else -> error?.friendly() ?: "无法读取 AI 账号"
    }

/** 优先读取账号接口；客户端或服务暂不可用时回退到总览中的账号列表。 */
private suspend fun readAccounts(i: Insights): AccountsState {
    val direct =
        try {
            Result.success(i.family.read("home-hub/accounts"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    if (direct.isSuccess)
        return AccountsState.Ready(parseAccounts(requireNotNull(direct.getOrNull())))
    val firstError = direct.exceptionOrNull()
    val fallback =
        try {
            Result.success(i.family.read("home-hub/usage/overview"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    if (fallback.isSuccess) {
        val data = requireNotNull(fallback.getOrNull())
        if (data.has("accounts"))
            return AccountsState.Ready(
                parseAccounts(data),
                note = "账号专用接口暂不可用，已使用总览中的账号数据",
            )
        return AccountsState.Failed("当前服务未返回 AI 账号列表")
    }
    return AccountsState.Failed(readErrorMessage(firstError ?: fallback.exceptionOrNull()))
}

/** 读取 Antigravity 本机上报发现；403/404 与字段缺失均降级为可解释提示。 */
private suspend fun readDiscovered(i: Insights): DiscoveredState =
    try {
        DiscoveredState.Ready(parseDiscovered(i.family.read("home-hub/antigravity/discovered")))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val message =
            when {
                e is Fault && e.status == 403 -> "当前账号没有读取本机上报邮箱的权限"
                e is Fault && e.status == 404 -> "当前服务未提供本机上报发现接口"
                e is IllegalArgumentException -> "当前客户端未开放本机上报发现接口"
                else -> e.friendly()
            }
        DiscoveredState.Degraded(message)
    }

/** 账号视角：已配置账号轻量启停 + Antigravity 本机上报邮箱状态。 */
@Composable
internal fun Accounts(i: Insights) {
    val tokens = LocalHomeTokens.current
    val scope = rememberCoroutineScope()
    var reload by remember(i) { mutableIntStateOf(0) }
    var accountsState by remember(i) { mutableStateOf<AccountsState>(AccountsState.Loading) }
    var discoveredState by remember(i) {
        mutableStateOf<DiscoveredState>(DiscoveredState.Loading)
    }
    var busyId by remember(i) { mutableStateOf("") }
    var actionError by remember(i) { mutableStateOf("") }
    val canControl = i.family.can("HOME_HUB_CONTROL")
    LaunchedEffect(i, i.tick, reload) {
        accountsState = AccountsState.Loading
        discoveredState = DiscoveredState.Loading
        coroutineScope {
            val accountsRead = async { readAccounts(i) }
            val discoveredRead = async { readDiscovered(i) }
            accountsState = accountsRead.await()
            discoveredState = discoveredRead.await()
        }
    }
    fun toggle(row: HubAccountRow, enabled: Boolean) {
        if (!canControl || busyId.isNotEmpty()) return
        if (!row.id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) {
            actionError = "账号标识无效，无法更新状态"
            return
        }
        busyId = row.id
        actionError = ""
        scope.launch {
            try {
                // 仅提交启停字段，权限由 HOME_HUB_CONTROL 与服务端双重校验。
                i.family.write(
                    "home-hub/accounts/${row.id}",
                    json("enabled" to enabled),
                    "PATCH",
                )
                i.feedback(if (enabled) "已启用 ${row.displayName}" else "已停用 ${row.displayName}")
                accountsState =
                    (accountsState as? AccountsState.Ready)?.let { ready ->
                        ready.copy(
                            accounts =
                                ready.accounts.map {
                                    if (it.id == row.id) it.copy(enabled = enabled) else it
                                }
                        )
                    } ?: accountsState
                i.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason =
                    when (e) {
                        is IllegalArgumentException -> "当前客户端未开放账号启停接口"
                        is Fault -> e.message
                        else -> e.friendly()
                    }
                actionError = "未能更新账号状态 · $reason"
                i.feedback(actionError)
            } finally {
                busyId = ""
            }
        }
    }
    HomeCard(accentBarColor = tokens.accent) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    "账号管理",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                Text(
                    "移动端轻量管理：启停已配置 AI 账号，并查看 Antigravity 本机 agy CLI 上报邮箱。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                )
            }
            IconButton({ reload++ }) {
                Icon(Icons.Rounded.Refresh, "刷新账号", tint = tokens.accent)
            }
        }
        if (!canControl)
            Text(
                "当前账号需要 HOME_HUB_CONTROL 权限才能启停账号。",
                style = MaterialTheme.typography.labelSmall,
                color = tokens.textTertiary,
            )
        if (actionError.isNotBlank())
            Text(
                actionError,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.danger,
            )
    }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "已配置 AI 账号",
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = tokens.textPrimary,
        )
        (accountsState as? AccountsState.Ready)?.let {
            HomeBadge(text = "${it.accounts.size} 个", color = tokens.accent, mono = true)
        }
    }
    when (val state = accountsState) {
        AccountsState.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Detail("正在读取 AI 账号")
        }
        is AccountsState.Failed ->
            HomeCard(accentBarColor = tokens.warning) {
                Text(
                    state.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary,
                )
                TextButton({ reload++ }) { Text("重试", color = tokens.accent) }
            }
        is AccountsState.Ready -> {
            if (state.note.isNotBlank())
                Text(
                    state.note,
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.warning,
                )
            if (state.accounts.isEmpty()) {
                HomeCard(accentBarColor = tokens.border) {
                    Text(
                        "暂无已配置 AI 账号",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.textPrimary,
                    )
                    Text(
                        "请先在网页端 AI 中枢添加账号；移动端仅提供启停等轻量操作。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                }
            } else {
                state.accounts.forEach { row ->
                    key(row.id) {
                        AccountRowCard(
                            i,
                            row,
                            canControl = canControl,
                            busy = busyId == row.id,
                            onToggle = { enabled -> toggle(row, enabled) },
                        )
                    }
                }
            }
        }
    }
    val fallbackIdentities =
        (accountsState as? AccountsState.Ready)
            ?.accounts
            .orEmpty()
            .filter { it.isLocalCli && it.identity.isNotBlank() }
    HomeCard(accentBarColor = tokens.purple) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    "Antigravity 本机上报邮箱",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                Text(
                    "发现记录来自本机 agy CLI 的最近上报，并按已配置账号显示绑定状态。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                )
            }
            HomeBadge(text = "agy CLI", color = tokens.purple, dot = true, mono = true)
        }
        when (val state = discoveredState) {
            DiscoveredState.Loading -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Detail("正在读取本机上报邮箱")
            }
            is DiscoveredState.Degraded -> {
                Text(
                    state.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.warning,
                )
                if (fallbackIdentities.isEmpty())
                    Text(
                        "发现接口不可用时，可在上方账号列表查看已绑定邮箱。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                else {
                    Text(
                        "已配置的 Antigravity 邮箱",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textSecondary,
                    )
                    fallbackIdentities.forEach { row ->
                        key("fallback-${row.id}") {
                            DiscoveredRow(
                                i,
                                email = row.identity,
                                deviceName = "",
                                deviceId = "",
                                cliVersion = "",
                                lastSeenAt = row.lastSuccess,
                                matchedAccountId = row.id,
                                matchedAccountName = row.displayName,
                            )
                        }
                    }
                }
            }
            is DiscoveredState.Ready -> {
                if (state.items.isEmpty()) {
                    Text(
                        "暂未发现本机 agy CLI 上报邮箱",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textSecondary,
                    )
                    if (fallbackIdentities.isNotEmpty()) {
                        Text(
                            "已配置的 Antigravity 邮箱",
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.textSecondary,
                        )
                        fallbackIdentities.forEach { row ->
                            key("configured-${row.id}") {
                                DiscoveredRow(
                                    i,
                                    email = row.identity,
                                    deviceName = "",
                                    deviceId = "",
                                    cliVersion = "",
                                    lastSeenAt = row.lastSuccess,
                                    matchedAccountId = row.id,
                                    matchedAccountName = row.displayName,
                                )
                            }
                        }
                    }
                } else
                    state.items.forEach { item ->
                        key(item.email) {
                            DiscoveredRow(
                                i,
                                email = item.email,
                                deviceName = item.deviceName,
                                deviceId = item.deviceId,
                                cliVersion = item.cliVersion,
                                lastSeenAt = item.lastSeenAt,
                                matchedAccountId = item.matchedAccountId,
                                matchedAccountName = item.matchedAccountName,
                            )
                        }
                    }
            }
        }
    }
}

@Composable
private fun AccountRowCard(
    i: Insights,
    row: HubAccountRow,
    canControl: Boolean,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val color = quotaStatusColor(row.statusGroup, tokens)
    StatusAccentCard(color = color) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    HomeBadge(
                        text = providerDisplayName(row.providerId),
                        color = tokens.accent,
                        mono = true,
                    )
                    if (row.isLocalCli)
                        HomeBadge(
                            text = "agy CLI 上报",
                            color = tokens.purple,
                            dot = true,
                            mono = true,
                        )
                }
                Text(
                    row.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (row.identity.isNotBlank())
                    Text(
                        row.identity,
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont
                            ),
                        color = tokens.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                val meta =
                    buildList {
                            if (row.isLocalCli) {
                                add("来源 " + row.reporter.ifBlank { "Vibe Light" })
                            } else if (row.proxyText.isNotBlank()) {
                                add("出站代理 " + row.proxyText)
                            }
                            if (row.authMode.isNotBlank()) add(authModeLabel(row.authMode))
                            if (row.lastSuccess > 0) add("最近成功 " + i.time(row.lastSuccess))
                        }
                        .joinToString(" · ")
                if (meta.isNotBlank())
                    Text(
                        meta,
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont
                            ),
                        color = tokens.textTertiary,
                    )
            }
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                HomeBadge(text = row.statusLabel, color = color, dot = true)
                Switch(
                    checked = row.enabled,
                    onCheckedChange = onToggle,
                    enabled = canControl && !busy,
                    colors =
                        SwitchDefaults.colors(
                            checkedThumbColor = tokens.textOnAccent,
                            checkedTrackColor = tokens.accent,
                            uncheckedThumbColor = tokens.textSecondary,
                            uncheckedTrackColor = tokens.bgTrack,
                            disabledCheckedThumbColor = tokens.textOnAccent.copy(alpha = 0.6f),
                            disabledCheckedTrackColor = tokens.accent.copy(alpha = 0.35f),
                            disabledUncheckedThumbColor = tokens.textTertiary,
                            disabledUncheckedTrackColor = tokens.bgInner,
                        ),
                )
            }
        }
        if (row.message.isNotBlank())
            Text(
                row.message,
                style = MaterialTheme.typography.bodySmall,
                color =
                    if (row.statusGroup == "auth_required") tokens.danger
                    else tokens.textSecondary,
            )
        Text(
            if (row.enabled) "已启用 · 参与总览与余量刷新" else "已停用 · 总览自动隐藏",
            style =
                MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
            color = if (row.enabled) tokens.success else tokens.textTertiary,
        )
    }
}

@Composable
private fun DiscoveredRow(
    i: Insights,
    email: String,
    deviceName: String,
    deviceId: String,
    cliVersion: String,
    lastSeenAt: Long,
    matchedAccountId: String,
    matchedAccountName: String,
) {
    val tokens = LocalHomeTokens.current
    val matched = matchedAccountId.isNotBlank() || matchedAccountName.isNotBlank()
    val color = if (matched) tokens.success else tokens.warning
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HomeStatusLamp(color = color, size = 7.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                email,
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = HomeMonoFont),
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val info =
                buildList {
                        val device = deviceName.ifBlank { deviceId }
                        if (device.isNotBlank()) add("设备 $device")
                        val version =
                            cliVersion
                                .trim()
                                .replace(Regex("^agy\\s+", RegexOption.IGNORE_CASE), "")
                                .replace(Regex("^v(?=[0-9])", RegexOption.IGNORE_CASE), "")
                        if (version.isNotBlank()) add("agy $version")
                        if (lastSeenAt > 0) add("最近上报 " + i.time(lastSeenAt))
                    }
                    .joinToString(" · ")
            if (info.isNotBlank())
                Text(
                    info,
                    style =
                        MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textTertiary,
                )
            Text(
                if (matched) "已绑定账号 · " + matchedAccountName.ifBlank { matchedAccountId }
                else "尚未绑定到已配置账号",
                style = MaterialTheme.typography.bodySmall,
                color = if (matched) tokens.success else tokens.warning,
            )
        }
        HomeBadge(text = if (matched) "已绑定" else "待绑定", color = color, dot = true)
    }
}
