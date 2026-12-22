package com.eggleader.home.settings

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eggleader.home.designsystem.Caption
import com.eggleader.home.designsystem.HomeBadge
import com.eggleader.home.designsystem.HomeCard
import com.eggleader.home.designsystem.HomeMonoFont
import com.eggleader.home.designsystem.HomeSectionTabs
import com.eggleader.home.designsystem.LocalHomeTokens
import com.eggleader.home.domain.Family
import com.eggleader.home.domain.rows
import com.eggleader.home.domain.strings
import com.eggleader.home.domain.text
import com.eggleader.home.model.Fault
import com.eggleader.home.model.friendly
import com.eggleader.home.model.parseTime
import com.eggleader.home.model.stamp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

private const val DEFAULT_EXTERNAL_BASE_PATH = "/api/v1/external"

/** 外部调用 API 密钥允许的最高订阅模式。 */
internal val VALID_API_MODES = setOf("watching", "tracking", "automatic")

/** 个人资料展示模型（仅保存在界面内存中）。 */
internal data class ProfileInfo(val displayName: String, val phone: String)

/** 外部调用 API 密钥展示模型，仅包含服务端返回的掩码元数据，不含明文。 */
internal data class ApiTokenItem(
    val id: Int,
    val name: String,
    val tokenPrefix: String,
    val scopes: List<String>,
    val maxMode: String,
    val dailyCreateLimit: Int,
    val isActive: Boolean,
    val status: String,
    val expiresAt: String?,
    val revokedAt: String?,
    val lastUsedAt: String?,
    val createdAt: String?,
)

/** 创建密钥成功后的一次性响应；token 仅在创建弹窗内存中短暂存在。 */
internal data class CreatedApiToken(
    val token: String,
    val item: ApiTokenItem?,
    val basePath: String,
)

/** 双重验证状态。 */
internal data class TwoFactorStatus(
    val enabled: Boolean,
    val recoveryCodesRemaining: Int,
)

/** 双重验证绑定信息；secret 与 uri 均为敏感数据，仅保存在绑定弹窗内存中。 */
internal data class TwoFactorSetup(
    val secret: String,
    val uri: String,
    val expiresAt: Long,
)

/** 双重验证操作结果；access_token 不在客户端保存，仅消费启用状态与一次性恢复码。 */
internal data class TwoFactorOutcome(
    val enabled: Boolean,
    val recoveryCodes: List<String>,
)

/** 新建密钥表单草稿（已通过本地校验）。 */
internal data class ApiTokenDraft(
    val name: String,
    val maxMode: String,
    val dailyLimit: Int,
    val expiresDays: Int?,
)

/** 固定 cURL 示例类型。 */
internal enum class ApiCurlExample(val label: String) {
    Subscription("新建订阅"),
    Search("搜片查重"),
}

/** 昵称本地校验：允许留空清空昵称，禁止纯数字且长度不超过 50。 */
internal fun validateNickname(input: String): String? {
    val value = input.trim()
    if (value.isEmpty()) return null
    if (value.length > 50) return "昵称长度不能超过 50 个字符"
    if (value.all { it.isDigit() }) return "昵称不能为纯数字"
    return null
}

/** 修改密码本地校验：非空、至少 6 字符、UTF-8 不超过 72 字节且两次一致。 */
internal fun validatePasswordChange(old: String, fresh: String, confirm: String): String? {
    if (old.isEmpty()) return "请输入当前密码"
    if (fresh.isEmpty()) return "请输入新密码"
    if (fresh.length < 6) return "新密码至少需要 6 个字符"
    if (fresh.toByteArray(Charsets.UTF_8).size > 72) return "新密码 UTF-8 编码不能超过 72 字节"
    if (fresh != confirm) return "两次输入的新密码不一致"
    return null
}

/** 新建 API 密钥表单校验，返回错误文案或 null 表示通过。 */
internal fun validateApiTokenForm(
    name: String,
    maxMode: String,
    dailyLimitText: String,
    expiresDays: Int?,
): String? {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return "请输入密钥名称"
    if (trimmed.length > 100) return "密钥名称不能超过 100 个字符"
    if (maxMode !in VALID_API_MODES) return "请选择有效的最高订阅模式"
    val limit = dailyLimitText.trim().toIntOrNull()
    if (limit == null || limit !in 0..100) return "每日限额需为 0 到 100 的整数"
    if (expiresDays != null && expiresDays !in setOf(30, 90, 365))
        return "有效期只能选择永不过期或 30/90/365 天"
    return null
}

/** 在表单校验通过后构造请求草稿，避免界面与网络层重复解析。 */
internal fun apiTokenDraft(
    name: String,
    maxMode: String,
    dailyLimitText: String,
    expiresDays: Int?,
): ApiTokenDraft? {
    if (validateApiTokenForm(name, maxMode, dailyLimitText, expiresDays) != null) return null
    val limit = dailyLimitText.trim().toIntOrNull() ?: return null
    return ApiTokenDraft(name.trim(), maxMode, limit, expiresDays)
}

/** 最高订阅模式中文标签。 */
internal fun apiModeLabel(mode: String): String =
    when (mode) {
        "watching" -> "仅记录想看"
        "tracking" -> "追踪并通知"
        "automatic" -> "追踪并自动下载"
        else -> mode.ifBlank { "未知模式" }
    }

/** API 密钥状态中文标签。 */
internal fun apiTokenStatusLabel(status: String): String =
    when (status) {
        "active" -> "启用中"
        "disabled" -> "已停用"
        "expired" -> "已过期"
        "revoked" -> "已吊销"
        else -> status.ifBlank { "未知状态" }
    }

/** 已吊销密钥不再允许启停或再次吊销。 */
internal fun isTokenRevoked(item: ApiTokenItem): Boolean =
    item.status == "revoked" || !item.revokedAt.isNullOrBlank()

private val apiTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())

/** 格式化服务端 ISO 时间为本地可读日期，无法解析时回退原始值。 */
internal fun formatApiTime(value: String?, emptyText: String): String {
    if (value.isNullOrBlank()) return emptyText
    val millis = parseTime(value)
    return if (millis > 0) apiTimeFormatter.format(Instant.ofEpochMilli(millis)) else value
}

/** 构造外部调用 API 的完整前缀：服务根地址 + external_base_path。 */
internal fun externalApiBase(origin: String, basePath: String): String {
    val path = basePath.trim().ifBlank { DEFAULT_EXTERNAL_BASE_PATH }
    return origin.trimEnd('/') + "/" + path.trim('/')
}

/** 生成包含完整明文密钥的固定 cURL 示例（仅在一次性明文弹窗内使用）。 */
internal fun buildApiCurl(
    origin: String,
    basePath: String,
    token: String,
    example: ApiCurlExample,
): String {
    val base = externalApiBase(origin, basePath)
    val auth = "Authorization: Bearer $token"
    return when (example) {
        ApiCurlExample.Subscription ->
            "curl -X POST \"$base/subscriptions\" \\\n" +
                "  -H \"$auth\" \\\n" +
                "  -H \"Content-Type: application/json\" \\\n" +
                "  -d '{\"media_type\":\"movie\",\"tmdb_id\":157336,\"mode\":\"tracking\",\"reason\":\"Muse 推荐\",\"source\":\"muse\",\"idempotency_key\":\"muse-movie-157336\"}'"
        ApiCurlExample.Search ->
            "curl -X GET \"$base/media/search?media_type=movie&query=星际穿越&page=1\" \\\n" +
                "  -H \"$auth\""
    }
}

/** 解析 GET users/me 响应，缺失字段逐项回退。 */
internal fun parseProfileInfo(data: JSONObject, fallbackName: String): ProfileInfo {
    val nickname = data.text("nickname").trim()
    val name = data.text("name").trim()
    val phone = data.text("phone").trim()
    val label =
        nickname.ifBlank { name }.ifBlank {
            phone.ifBlank { fallbackName.trim().ifBlank { "家庭成员" } }
        }
    return ProfileInfo(label, phone)
}

private fun JSONObject.optionalText(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

/** 解析单个 API 密钥条目；id 非法时返回 null 以避免渲染不可操作条目。 */
internal fun parseApiTokenItem(data: JSONObject): ApiTokenItem? {
    val id = data.optInt("id", 0)
    if (id <= 0) return null
    val scopes = data.strings("scopes").filter { it.isNotBlank() }
    val active = data.optBoolean("is_active", false)
    val status = data.text("status").ifBlank { if (active) "active" else "disabled" }
    return ApiTokenItem(
        id = id,
        name = data.text("name").ifBlank { "未命名密钥" },
        tokenPrefix = data.text("token_prefix").trim(),
        scopes = scopes,
        maxMode = data.text("max_mode").ifBlank { "tracking" },
        dailyCreateLimit = data.optInt("daily_create_limit", 5).coerceIn(0, 100),
        isActive = active,
        status = status,
        expiresAt = data.optionalText("expires_at"),
        revokedAt = data.optionalText("revoked_at"),
        lastUsedAt = data.optionalText("last_used_at"),
        createdAt = data.optionalText("created_at"),
    )
}

/** 解析 GET users/me/api-tokens 响应。 */
internal fun parseApiTokenList(data: JSONObject): Pair<List<ApiTokenItem>, String> {
    val items = data.rows("items").mapNotNull(::parseApiTokenItem)
    val basePath = data.text("external_base_path").ifBlank { DEFAULT_EXTERNAL_BASE_PATH }
    return items to basePath
}

/** 解析 POST users/me/api-tokens 响应，缺少明文时返回 null。 */
internal fun parseCreatedApiToken(data: JSONObject): CreatedApiToken? {
    val token = data.text("token").trim()
    if (token.isEmpty()) return null
    val item = data.optJSONObject("item")?.let(::parseApiTokenItem)
    val basePath = data.text("external_base_path").ifBlank { DEFAULT_EXTERNAL_BASE_PATH }
    return CreatedApiToken(token, item, basePath)
}

/** 解析 GET users/me/two-factor 响应。 */
internal fun parseTwoFactorStatus(data: JSONObject): TwoFactorStatus =
    TwoFactorStatus(
        enabled = data.optBoolean("enabled", false),
        recoveryCodesRemaining = data.optInt("recovery_codes_remaining", 0).coerceAtLeast(0),
    )

/** 解析 POST users/me/two-factor/setup 响应。 */
internal fun parseTwoFactorSetup(data: JSONObject): TwoFactorSetup =
    TwoFactorSetup(
        secret = data.text("secret").trim(),
        uri = data.text("uri").trim(),
        expiresAt = data.optLong("expires_at", 0L),
    )

/** 解析 enable/disable/recovery-codes 响应，忽略 access_token 且绝不落盘或记录日志。 */
internal fun parseTwoFactorOutcome(data: JSONObject): TwoFactorOutcome =
    TwoFactorOutcome(
        enabled = data.optBoolean("enabled", false),
        recoveryCodes = data.strings("recovery_codes").map { it.trim() }.filter { it.isNotBlank() },
    )

private fun twoFactorErrorMessage(error: Throwable): String =
    when (error) {
        is Fault ->
            when (error.status) {
                404 -> "当前服务端未启用双重验证功能"
                400,
                401,
                422 -> "密码或验证码不正确、已使用或已过期"
                429 -> "尝试次数过多，请稍后再试"
                else -> error.friendly()
            }
        is IllegalArgumentException -> "当前客户端未开放双重验证接口"
        else -> error.friendly()
    }

private fun apiTokenErrorMessage(error: Throwable, fallback: String): String =
    when (error) {
        is Fault ->
            when (error.status) {
                404 -> "当前服务端暂未开启外部调用 API 密钥功能"
                403 -> "当前账号没有管理 API 密钥的权限"
                400,
                409,
                422 -> "$fallback，请检查填写内容或刷新后重试"
                429 -> "操作过于频繁，请稍后重试"
                else -> error.friendly()
            }
        is IllegalArgumentException -> "当前客户端未开放外部调用 API 密钥接口"
        else -> error.friendly()
    }

/** 将一次性敏感文本写入剪贴板；在 Android 13+ 标记为敏感内容，避免进入剪贴板预览。 */
@Suppress("DEPRECATION")
private fun copyText(context: Context, label: String, text: String): Boolean {
    if (text.isEmpty()) return false
    val manager = context.getSystemService(ClipboardManager::class.java) ?: return false
    return runCatching {
            val clip = ClipData.newPlainText(label, text)
            if (Build.VERSION.SDK_INT >= 33) {
                val extras =
                    PersistableBundle().apply {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    }
                clip.description.extras = extras
            }
            manager.setPrimaryClip(clip)
        }
        .isSuccess
}

/** 卡片内眉标：Cyberpunk 使用强调色，Liquid Glass 使用次级文字色。 */
@Composable
private fun CardEyebrow(text: String, color: Color? = null) {
    val tokens = LocalHomeTokens.current
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium.copy(fontFamily = HomeMonoFont),
        color = color ?: if (tokens.isLiquid) tokens.textTertiary else tokens.accent,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ErrorText(text: String) {
    if (text.isNotBlank()) {
        val tokens = LocalHomeTokens.current
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = tokens.danger,
        )
    }
}

/** 个人资料卡片：展示昵称/手机号、HTTPS 服务根地址、会话状态与资料/密码修改入口。 */
@Composable
internal fun AccountProfileCard(
    family: Family,
    fallbackName: String,
    origin: String,
    mobile: Boolean,
    feedback: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalHomeTokens.current
    var profile by remember(family) { mutableStateOf(ProfileInfo(fallbackName, "")) }
    var loading by remember(family) { mutableStateOf(false) }
    var loadError by remember(family) { mutableStateOf("") }
    var reload by remember(family) { mutableIntStateOf(0) }
    var showNickname by remember(family) { mutableStateOf(false) }
    var showPassword by remember(family) { mutableStateOf(false) }

    LaunchedEffect(family, reload) {
        loading = true
        loadError = ""
        try {
            val data = family.read("users/me")
            profile = parseProfileInfo(data, fallbackName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError =
                when (e) {
                    is Fault -> if (e.status == 404) "服务端未提供个人资料接口" else e.friendly()
                    is IllegalArgumentException -> "当前客户端未开放个人资料接口"
                    else -> e.friendly()
                }
        } finally {
            loading = false
        }
    }

    val avatarShape = RoundedCornerShape(tokens.controlRadius)
    HomeCard(accentBarColor = tokens.accent, modifier = modifier) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(48.dp)
                    .clip(avatarShape)
                    .background(tokens.bgActive)
                    .border(1.dp, tokens.border, avatarShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    profile.displayName.trim().take(1).ifBlank { "家" },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = tokens.accent,
                )
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    profile.displayName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (profile.phone.isNotBlank()) {
                    Text(
                        "手机号 ${profile.phone}",
                        style =
                            MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                        color = tokens.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    HomeBadge(
                        text = if (mobile) "移动会话" else "网页登录",
                        color = if (mobile) tokens.success else tokens.warning,
                        dot = true,
                        mono = true,
                    )
                    if (loading) {
                        Text(
                            "同步中…",
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = HomeMonoFont
                                ),
                            color = tokens.textTertiary,
                        )
                    }
                }
            }
            IconButton(onClick = { reload++ }, enabled = !loading) {
                Icon(Icons.Rounded.Refresh, "刷新个人资料", tint = tokens.accent)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                "HTTPS 服务根地址",
                style = MaterialTheme.typography.labelSmall,
                color = tokens.textTertiary,
            )
            SelectionContainer {
                Text(
                    origin,
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                        ),
                    color = tokens.textSecondary,
                )
            }
        }
        if (!mobile) {
            Text(
                "当前服务使用网页登录。升级后端后重新登录，可使用移动会话和收件箱。",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.warning,
            )
        }
        if (loadError.isNotBlank()) {
            Text(
                "资料同步失败 · $loadError",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.warning,
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val buttonShape = RoundedCornerShape(tokens.controlRadius)
            OutlinedButton(
                onClick = { showNickname = true },
                modifier = Modifier.weight(1f),
                shape = buttonShape,
                border = BorderStroke(1.dp, tokens.border),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = tokens.textPrimary),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text("修改昵称", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = { showPassword = true },
                modifier = Modifier.weight(1f),
                shape = buttonShape,
                border = BorderStroke(1.dp, tokens.border),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = tokens.textPrimary),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text("修改密码", style = MaterialTheme.typography.labelMedium)
            }
        }
    }

    if (showNickname) {
        NicknameDialog(
            family = family,
            current = profile.displayName,
            onDismiss = { showNickname = false },
            feedback = feedback,
            onUpdated = { updated -> profile = updated },
        )
    }
    if (showPassword) {
        PasswordDialog(
            family = family,
            onDismiss = { showPassword = false },
            feedback = feedback,
        )
    }
}

@Composable
private fun NicknameDialog(
    family: Family,
    current: String,
    onDismiss: () -> Unit,
    feedback: (String) -> Unit,
    onUpdated: (ProfileInfo) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf(current) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            // 关闭弹窗后立即清空输入状态。
            input = ""
            error = ""
        }
    }
    val shape = RoundedCornerShape(tokens.controlRadius)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = tokens.bgDialog,
        shape = RoundedCornerShape(tokens.cardRadius),
        title = { Text("修改昵称", color = tokens.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "留空可清空昵称；昵称不能为纯数字，长度不超过 50 个字符。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        if (!busy) {
                            input = it.take(100)
                            error = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    label = { Text("昵称") },
                    singleLine = true,
                    shape = shape,
                )
                ErrorText(error)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (busy) return@Button
                    val invalid = validateNickname(input)
                    if (invalid != null) {
                        error = invalid
                        return@Button
                    }
                    val trimmed = input.trim()
                    busy = true
                    error = ""
                    scope.launch {
                        try {
                            val result =
                                family.write(
                                    "users/me",
                                    JSONObject().put("nickname", trimmed),
                                    "PUT",
                                )
                            val updated = parseProfileInfo(result, current)
                            input = ""
                            error = ""
                            busy = false
                            feedback("昵称已更新")
                            onUpdated(updated)
                            onDismiss()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            busy = false
                            input = ""
                            error =
                                when (e) {
                                    is Fault ->
                                        if (e.status == 400 || e.status == 422)
                                            "昵称不符合要求，请检查后重试"
                                        else e.friendly()
                                    is IllegalArgumentException -> "当前客户端未开放个人资料修改接口"
                                    else -> e.friendly()
                                }
                        }
                    }
                },
                enabled = !busy,
                shape = shape,
            ) {
                Text(if (busy) "保存中…" else "保存")
            }
        },
        dismissButton = {
            TextButton(onClick = { if (!busy) onDismiss() }, enabled = !busy) {
                Text("取消")
            }
        },
    )
}

@Composable
private fun PasswordDialog(
    family: Family,
    onDismiss: () -> Unit,
    feedback: (String) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val scope = rememberCoroutineScope()
    var oldPassword by remember { mutableStateOf("") }
    var freshPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            // 密码仅保存在弹窗内存中，销毁时立即清零。
            oldPassword = ""
            freshPassword = ""
            confirmPassword = ""
            error = ""
        }
    }
    val shape = RoundedCornerShape(tokens.controlRadius)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = tokens.bgDialog,
        shape = RoundedCornerShape(tokens.cardRadius),
        title = { Text("修改密码", color = tokens.textPrimary) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = oldPassword,
                    onValueChange = {
                        if (!busy) {
                            oldPassword = it.take(256)
                            error = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    label = { Text("当前密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Next,
                        ),
                    shape = shape,
                )
                OutlinedTextField(
                    value = freshPassword,
                    onValueChange = {
                        if (!busy) {
                            freshPassword = it.take(256)
                            error = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    label = { Text("新密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Next,
                        ),
                    shape = shape,
                )
                Text(
                    "至少 6 个字符，UTF-8 编码不超过 72 字节。",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textTertiary,
                )
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = {
                        if (!busy) {
                            confirmPassword = it.take(256)
                            error = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    label = { Text("确认新密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                    shape = shape,
                )
                ErrorText(error)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (busy) return@Button
                    val invalid =
                        validatePasswordChange(oldPassword, freshPassword, confirmPassword)
                    if (invalid != null) {
                        error = invalid
                        return@Button
                    }
                    busy = true
                    error = ""
                    scope.launch {
                        try {
                            family.write(
                                "users/me/password",
                                JSONObject()
                                    .put("old_password", oldPassword)
                                    .put("new_password", freshPassword),
                                "PUT",
                            )
                            // 成功后立即清空表单与内存中的密码。
                            oldPassword = ""
                            freshPassword = ""
                            confirmPassword = ""
                            error = ""
                            busy = false
                            feedback("密码已修改")
                            onDismiss()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            busy = false
                            error =
                                when (e) {
                                    is Fault ->
                                        when (e.status) {
                                            400,
                                            401,
                                            422 -> "当前密码不正确或新密码不符合服务端要求"
                                            429 -> "尝试次数过多，请稍后再试"
                                            else -> e.friendly()
                                        }
                                    is IllegalArgumentException -> "当前客户端未开放修改密码接口"
                                    else -> e.friendly()
                                }
                        }
                    }
                },
                enabled = !busy,
                shape = shape,
            ) {
                Text(if (busy) "提交中…" else "确认修改")
            }
        },
        dismissButton = {
            TextButton(onClick = { if (!busy) onDismiss() }, enabled = !busy) {
                Text("取消")
            }
        },
    )
}

private sealed interface ApiTokenListState {
    data object Loading : ApiTokenListState

    data class Ready(val items: List<ApiTokenItem>, val basePath: String) : ApiTokenListState

    data class Unsupported(val message: String) : ApiTokenListState

    data class Failed(val message: String) : ApiTokenListState
}

@Composable
private fun apiTokenStatusColor(status: String): Color {
    val tokens = LocalHomeTokens.current
    return when (status) {
        "active" -> tokens.success
        "disabled" -> tokens.warning
        "expired" -> tokens.warning
        "revoked" -> tokens.danger
        else -> tokens.textTertiary
    }
}

/** 外部调用 API 密钥管理卡片：列表、启停、吊销与一次性明文创建。 */
@Composable
internal fun ExternalApiKeysCard(
    family: Family,
    feedback: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalHomeTokens.current
    val scope = rememberCoroutineScope()
    var reload by remember(family) { mutableIntStateOf(0) }
    var state by remember(family) { mutableStateOf<ApiTokenListState>(ApiTokenListState.Loading) }
    var busyId by remember(family) { mutableStateOf<Int?>(null) }
    var actionError by remember(family) { mutableStateOf("") }
    var createOpen by remember(family) { mutableStateOf(false) }
    // 一次性明文密钥仅保存在此内存状态中，关闭弹窗或离开页面立即清空。
    var createdToken by remember(family) { mutableStateOf("") }
    var createdBasePath by remember(family) { mutableStateOf(DEFAULT_EXTERNAL_BASE_PATH) }
    var revokeTarget by remember(family) { mutableStateOf<ApiTokenItem?>(null) }

    DisposableEffect(family) {
        onDispose {
            // 页面销毁时清除一次性明文，绝不落盘或写入日志。
            createdToken = ""
            createdBasePath = DEFAULT_EXTERNAL_BASE_PATH
        }
    }

    LaunchedEffect(family, reload) {
        state = ApiTokenListState.Loading
        state =
            try {
                val data = family.read("users/me/api-tokens")
                val (items, basePath) = parseApiTokenList(data)
                ApiTokenListState.Ready(items, basePath)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                when {
                    e is Fault && e.status == 404 ->
                        ApiTokenListState.Unsupported("当前服务端暂未开启外部调用 API 密钥功能")
                    e is IllegalArgumentException ->
                        ApiTokenListState.Unsupported("当前客户端未开放外部调用 API 密钥接口")
                    else -> ApiTokenListState.Failed(apiTokenErrorMessage(e, "读取 API 密钥失败"))
                }
            }
    }

    fun toggleActive(item: ApiTokenItem) {
        if (busyId != null || isTokenRevoked(item)) return
        val nextActive = !item.isActive
        busyId = item.id
        actionError = ""
        scope.launch {
            try {
                // 仅提交 is_active 字段，其余配置保持不变。
                val updatedJson =
                    family.write(
                        "users/me/api-tokens/${item.id}",
                        JSONObject().put("is_active", nextActive),
                        "PATCH",
                    )
                val updated =
                    parseApiTokenItem(updatedJson)
                        ?: item.copy(
                            isActive = nextActive,
                            status = if (nextActive) "active" else "disabled",
                        )
                val current = state
                if (current is ApiTokenListState.Ready) {
                    state =
                        current.copy(
                            items = current.items.map { if (it.id == item.id) updated else it }
                        )
                }
                feedback(if (nextActive) "API 密钥已启用" else "API 密钥已停用")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = apiTokenErrorMessage(e, "切换密钥状态失败")
                actionError = message
                feedback(message)
            } finally {
                busyId = null
            }
        }
    }

    HomeCard(accentBarColor = tokens.accent, modifier = modifier) {
        CardEyebrow("EXTERNAL API / SCOPED KEYS")
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    "外部调用 API 密钥",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                Text(
                    "供 Muse 等外部助手或脚本固定调用影视检索与订阅接口，仅作用于 /api/v1/external/*，不开放后台管理权限。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                )
            }
            IconButton(onClick = { reload++ }, enabled = state !is ApiTokenListState.Loading) {
                Icon(Icons.Rounded.Refresh, "刷新 API 密钥", tint = tokens.accent)
            }
        }
        val canCreate = state is ApiTokenListState.Ready || state is ApiTokenListState.Failed
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = { createOpen = true },
                enabled = canCreate,
                shape = RoundedCornerShape(tokens.controlRadius),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Rounded.Add, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("新建密钥", style = MaterialTheme.typography.labelMedium)
            }
            if (state is ApiTokenListState.Loading) {
                LinearProgressIndicator(
                    modifier = Modifier.weight(1f),
                    color = tokens.accent,
                    trackColor = tokens.bgTrack,
                )
            }
        }
        when (val current = state) {
            ApiTokenListState.Loading -> {
                Caption("正在读取外部调用 API 密钥…")
            }
            is ApiTokenListState.Unsupported -> {
                Text(
                    current.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textTertiary,
                )
            }
            is ApiTokenListState.Failed -> {
                ErrorText(current.message)
                TextButton(onClick = { reload++ }) {
                    Text("重试", color = tokens.accent)
                }
            }
            is ApiTokenListState.Ready -> {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "接口前缀",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textTertiary,
                    )
                    SelectionContainer {
                        Text(
                            externalApiBase(family.origin, current.basePath),
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                ),
                            color = tokens.textSecondary,
                        )
                    }
                }
                if (current.items.isEmpty()) {
                    Box(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(tokens.controlRadius))
                            .background(tokens.bgInner)
                            .border(
                                1.dp,
                                tokens.border,
                                RoundedCornerShape(tokens.controlRadius),
                            )
                            .padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "还没有 API 密钥。点击“新建密钥”生成一个供外部助手使用的固定调用密钥。",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.textSecondary,
                        )
                    }
                } else {
                    current.items.forEach { item ->
                        key(item.id) {
                            ApiTokenRow(
                                item = item,
                                busy = busyId == item.id,
                                onToggle = { toggleActive(item) },
                                onRevoke = { revokeTarget = item },
                            )
                        }
                    }
                }
                if (actionError.isNotBlank()) ErrorText(actionError)
                Text(
                    "密钥明文仅在创建时显示一次，遗失后请吊销并重新创建；明文不会写入日志或本地存储。",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textTertiary,
                )
            }
        }
    }

    if (createOpen) {
        CreateApiTokenDialog(
            family = family,
            onDismiss = { createOpen = false },
            onCreated = { created ->
                createOpen = false
                createdToken = created.token
                createdBasePath = created.basePath
                val current = state
                if (current is ApiTokenListState.Ready) {
                    val item = created.item
                    val items =
                        if (item == null) current.items
                        else listOf(item) + current.items.filter { it.id != item.id }
                    state = current.copy(items = items, basePath = created.basePath)
                }
                actionError = ""
                feedback("API 密钥已创建，请立即保存明文")
            },
        )
    }

    if (createdToken.isNotEmpty()) {
        ApiTokenSecretDialog(
            token = createdToken,
            origin = family.origin,
            basePath = createdBasePath,
            feedback = feedback,
            onClose = {
                // 关闭一次性明文弹窗时立即清空内存中的密钥字符串。
                createdToken = ""
                createdBasePath = DEFAULT_EXTERNAL_BASE_PATH
            },
        )
    }

    revokeTarget?.let { target ->
        RevokeApiTokenDialog(
            family = family,
            item = target,
            feedback = feedback,
            onDismiss = { revokeTarget = null },
            onRevoked = { updated ->
                val current = state
                if (current is ApiTokenListState.Ready) {
                    state =
                        current.copy(
                            items =
                                current.items.map {
                                    if (it.id == target.id) {
                                        updated
                                            ?: it.copy(
                                                isActive = false,
                                                status = "revoked",
                                            )
                                    } else it
                                }
                        )
                }
            },
        )
    }
}

@Composable
private fun ApiTokenRow(
    item: ApiTokenItem,
    busy: Boolean,
    onToggle: () -> Unit,
    onRevoke: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.controlRadius)
    val revoked = isTokenRevoked(item)
    val statusColor = apiTokenStatusColor(item.status)
    Column(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(tokens.bgInner)
            .border(1.dp, if (revoked) tokens.borderLight else tokens.border, shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    item.name.ifBlank { "未命名密钥" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (revoked) tokens.textTertiary else tokens.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    (item.tokenPrefix.ifBlank { "hp_ext_" }) + "…",
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace
                        ),
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            HomeBadge(
                text = apiTokenStatusLabel(item.status),
                color = statusColor,
                dot = !revoked,
                mono = true,
            )
        }
        val meta =
            listOf(
                    "最高模式 " + apiModeLabel(item.maxMode),
                    "每日 ${item.dailyCreateLimit} 次",
                    "过期 " + formatApiTime(item.expiresAt, "永不过期"),
                    "最近调用 " + formatApiTime(item.lastUsedAt, "尚未使用"),
                )
                .joinToString(" · ")
        Text(
            meta,
            style =
                MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = tokens.textTertiary,
        )
        if (item.scopes.isNotEmpty()) {
            Text(
                "权限范围 " + item.scopes.joinToString("、"),
                style = MaterialTheme.typography.labelSmall,
                color = tokens.textTertiary,
            )
        }
        if (revoked) {
            Text(
                "已吊销，条目只读",
                style = MaterialTheme.typography.labelSmall,
                color = tokens.textTertiary,
            )
        } else {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onToggle,
                    enabled = !busy,
                    shape = shape,
                    border = BorderStroke(1.dp, tokens.border),
                    colors =
                        ButtonDefaults.outlinedButtonColors(contentColor = tokens.textPrimary),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = tokens.accent,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        if (item.isActive) "停用" else "启用",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                OutlinedButton(
                    onClick = onRevoke,
                    enabled = !busy,
                    shape = shape,
                    border = BorderStroke(1.dp, tokens.danger.copy(alpha = 0.55f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = tokens.danger),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text("吊销", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun ApiModeOptions(
    selected: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val modes =
        listOf(
            "watching" to "只记录订阅，不追踪更新",
            "tracking" to "追踪更新并发送通知（推荐）",
            "automatic" to "追踪更新并自动下载入库",
        )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        modes.forEach { (value, description) ->
            val active = selected == value
            val shape = RoundedCornerShape(tokens.controlRadius)
            Row(
                Modifier.fillMaxWidth()
                    .clip(shape)
                    .background(if (active) tokens.bgActive else tokens.bgInner)
                    .border(1.dp, if (active) tokens.accent else tokens.border, shape)
                    .clickable(enabled = enabled) { onSelect(value) }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                RadioButton(
                    selected = active,
                    onClick = { if (enabled) onSelect(value) },
                    enabled = enabled,
                    colors =
                        RadioButtonDefaults.colors(
                            selectedColor = tokens.accent,
                            unselectedColor = tokens.textSecondary,
                        ),
                )
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        apiModeLabel(value),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (active) tokens.accent else tokens.textPrimary,
                    )
                    Text(
                        description,
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textTertiary,
                    )
                }
            }
        }
    }
}

@Composable
private fun CreateApiTokenDialog(
    family: Family,
    onDismiss: () -> Unit,
    onCreated: (CreatedApiToken) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf("tracking") }
    var dailyLimit by remember { mutableStateOf("5") }
    var expiresDays by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            // 关闭弹窗后清空表单状态。
            name = ""
            mode = "tracking"
            dailyLimit = "5"
            expiresDays = null
            error = ""
        }
    }
    val fieldShape = RoundedCornerShape(tokens.controlRadius)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = tokens.bgDialog,
        shape = RoundedCornerShape(tokens.cardRadius),
        title = { Text("新建 API 密钥", color = tokens.textPrimary) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "密钥名称",
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.textSecondary,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        if (!busy) {
                            name = it.take(120)
                            error = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    placeholder = { Text("如 muse-recommender") },
                    singleLine = true,
                    shape = fieldShape,
                )
                Text(
                    "最高订阅模式",
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.textSecondary,
                )
                ApiModeOptions(
                    selected = mode,
                    enabled = !busy,
                    onSelect = {
                        mode = it
                        error = ""
                    },
                )
                Text(
                    "每日限额（0~100）",
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.textSecondary,
                )
                OutlinedTextField(
                    value = dailyLimit,
                    onValueChange = {
                        if (!busy) {
                            dailyLimit = it.filter { ch -> ch.isDigit() }.take(3)
                            error = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    shape = fieldShape,
                )
                Text(
                    "0 表示不允许新建订阅。",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textTertiary,
                )
                Text(
                    "有效期",
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.textSecondary,
                )
                HomeSectionTabs(
                    items = listOf<Int?>(null, 30, 90, 365),
                    selected = expiresDays,
                    label = { if (it == null) "永不过期" else "${it} 天" },
                    onSelect = {
                        expiresDays = it
                        error = ""
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "密钥仅能调用 /api/v1/external/* 下的影视检索与订阅接口，不开放后台管理权限。",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textTertiary,
                )
                ErrorText(error)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (busy) return@Button
                    val invalid = validateApiTokenForm(name, mode, dailyLimit, expiresDays)
                    if (invalid != null) {
                        error = invalid
                        return@Button
                    }
                    val draft = apiTokenDraft(name, mode, dailyLimit, expiresDays) ?: return@Button
                    busy = true
                    error = ""
                    scope.launch {
                        try {
                            val body =
                                JSONObject()
                                    .put("name", draft.name)
                                    .put("max_mode", draft.maxMode)
                                    .put("daily_create_limit", draft.dailyLimit)
                            if (draft.expiresDays == null) {
                                body.put("expires_days", JSONObject.NULL)
                            } else {
                                body.put("expires_days", draft.expiresDays)
                            }
                            val result = family.write("users/me/api-tokens", body, "POST")
                            val created = parseCreatedApiToken(result)
                            if (created == null) {
                                busy = false
                                error = "服务端未返回密钥明文，请刷新列表核对"
                                return@launch
                            }
                            // 表单字段在创建成功后立即清空。
                            name = ""
                            mode = "tracking"
                            dailyLimit = "5"
                            expiresDays = null
                            error = ""
                            busy = false
                            onCreated(created)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            busy = false
                            error = apiTokenErrorMessage(e, "创建密钥失败")
                        }
                    }
                },
                enabled = !busy,
                shape = fieldShape,
            ) {
                Text(if (busy) "创建中…" else "创建密钥")
            }
        },
        dismissButton = {
            TextButton(onClick = { if (!busy) onDismiss() }, enabled = !busy) {
                Text("取消")
            }
        },
    )
}

@Composable
private fun ApiTokenSecretDialog(
    token: String,
    origin: String,
    basePath: String,
    feedback: (String) -> Unit,
    onClose: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val context = LocalContext.current
    var saved by remember { mutableStateOf(false) }
    var example by remember { mutableStateOf(ApiCurlExample.Subscription) }
    DisposableEffect(token) {
        onDispose {
            // 弹窗销毁时清除确认状态；明文由父级状态统一清空。
            saved = false
        }
    }
    val shape = RoundedCornerShape(tokens.controlRadius)
    val curl = remember(token, origin, basePath, example) {
        buildApiCurl(origin, basePath, token, example)
    }
    AlertDialog(
        onDismissRequest = { if (saved) onClose() },
        containerColor = tokens.bgDialog,
        shape = RoundedCornerShape(tokens.cardRadius),
        title = { Text("保存 API 密钥", color = tokens.textPrimary) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .clip(shape)
                        .background(tokens.danger.copy(alpha = 0.12f))
                        .border(1.dp, tokens.danger.copy(alpha = 0.42f), shape)
                        .padding(10.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Rounded.Warning,
                        null,
                        Modifier.size(18.dp),
                        tint = tokens.danger,
                    )
                    Text(
                        "密钥明文仅显示一次，关闭后无法再次查看；遗失后请吊销并重新创建。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.danger,
                    )
                }
                Text(
                    "完整明文密钥",
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.textSecondary,
                )
                SelectionContainer {
                    Text(
                        token,
                        Modifier.fillMaxWidth()
                            .clip(shape)
                            .background(tokens.bgInput)
                            .border(1.dp, tokens.border, shape)
                            .padding(10.dp),
                        style =
                            MaterialTheme.typography.labelMedium.copy(
                                fontFamily = FontFamily.Monospace
                            ),
                        color = tokens.textPrimary,
                    )
                }
                Button(
                    onClick = {
                        if (copyText(context, "API 密钥", token)) {
                            feedback("API 密钥已复制")
                        } else {
                            feedback("复制失败，请手动选择内容复制")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = shape,
                ) {
                    Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("一键复制密钥")
                }
                Text(
                    "固定调用示例",
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.textSecondary,
                )
                Text(
                    "接口前缀 " + externalApiBase(origin, basePath),
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        ),
                    color = tokens.textTertiary,
                )
                HomeSectionTabs(
                    items = ApiCurlExample.entries.toList(),
                    selected = example,
                    label = { it.label },
                    onSelect = { example = it },
                    modifier = Modifier.fillMaxWidth(),
                )
                SelectionContainer {
                    Text(
                        curl,
                        Modifier.fillMaxWidth()
                            .clip(shape)
                            .background(tokens.bgInput)
                            .border(1.dp, tokens.border, shape)
                            .horizontalScroll(rememberScrollState())
                            .padding(10.dp),
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                            ),
                        color = tokens.textSecondary,
                    )
                }
                OutlinedButton(
                    onClick = {
                        if (copyText(context, "cURL 示例", curl)) {
                            feedback("cURL 示例已复制")
                        } else {
                            feedback("复制失败，请手动选择内容复制")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = shape,
                    border = BorderStroke(1.dp, tokens.border),
                    colors =
                        ButtonDefaults.outlinedButtonColors(contentColor = tokens.textPrimary),
                ) {
                    Text("一键复制 cURL 示例")
                }
                Row(
                    Modifier.fillMaxWidth()
                        .clip(shape)
                        .clickable { saved = !saved }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Checkbox(
                        checked = saved,
                        onCheckedChange = null,
                        colors =
                            CheckboxDefaults.colors(
                                checkedColor = tokens.accent,
                                checkmarkColor = tokens.textOnAccent,
                                uncheckedColor = tokens.textSecondary,
                            ),
                    )
                    Text(
                        "我已妥善保存该密钥",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textPrimary,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onClose, enabled = saved, shape = shape) {
                Icon(Icons.Rounded.Check, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("完成")
            }
        },
    )
}

@Composable
private fun RevokeApiTokenDialog(
    family: Family,
    item: ApiTokenItem,
    feedback: (String) -> Unit,
    onDismiss: () -> Unit,
    onRevoked: (ApiTokenItem?) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val shape = RoundedCornerShape(tokens.controlRadius)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = tokens.bgDialog,
        shape = RoundedCornerShape(tokens.cardRadius),
        title = { Text("吊销 API 密钥", color = tokens.textPrimary) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "确定要吊销密钥「${item.name}」（${item.tokenPrefix.ifBlank { "hp_ext_..." }}…）吗？",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textPrimary,
                )
                Text(
                    "吊销后该密钥将立即永久失效且无法重新启用，使用它的外部调用会立刻被拒绝。此操作不可撤销。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.danger,
                )
                ErrorText(error)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (busy) return@Button
                    busy = true
                    error = ""
                    scope.launch {
                        try {
                            // 吊销按契约发送空 JSON 对象。
                            val result =
                                family.write(
                                    "users/me/api-tokens/${item.id}/revoke",
                                    JSONObject(),
                                    "POST",
                                )
                            val updated = parseApiTokenItem(result)
                            busy = false
                            feedback("API 密钥已吊销")
                            onRevoked(updated)
                            onDismiss()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            busy = false
                            error = apiTokenErrorMessage(e, "吊销密钥失败")
                        }
                    }
                },
                enabled = !busy,
                shape = shape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = tokens.danger,
                        contentColor = tokens.textOnAccent,
                    ),
            ) {
                Text(if (busy) "吊销中…" else "确认吊销")
            }
        },
        dismissButton = {
            TextButton(onClick = { if (!busy) onDismiss() }, enabled = !busy) {
                Text("取消")
            }
        },
    )
}

private sealed interface TwoFactorState {
    data object Loading : TwoFactorState

    data class Ready(val status: TwoFactorStatus) : TwoFactorState

    data class Unsupported(val message: String) : TwoFactorState

    data class Failed(val message: String) : TwoFactorState
}

private enum class TwoFactorAction {
    Setup,
    Regenerate,
    Disable,
}

/** 双重验证卡片：状态展示、绑定、重新生成恢复码与关闭双重验证。 */
@Composable
internal fun TwoFactorCard(
    family: Family,
    feedback: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalHomeTokens.current
    var reload by remember(family) { mutableIntStateOf(0) }
    var state by remember(family) { mutableStateOf<TwoFactorState>(TwoFactorState.Loading) }
    var action by remember(family) { mutableStateOf<TwoFactorAction?>(null) }
    // 一次性恢复码仅保存在内存中，关闭弹窗或离开页面立即清空。
    var recoveryCodes by remember(family) { mutableStateOf<List<String>>(emptyList()) }

    DisposableEffect(family) { onDispose { recoveryCodes = emptyList() } }

    LaunchedEffect(family, reload) {
        state = TwoFactorState.Loading
        state =
            try {
                val data = family.read("users/me/two-factor")
                TwoFactorState.Ready(parseTwoFactorStatus(data))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                when {
                    e is Fault && e.status == 404 ->
                        TwoFactorState.Unsupported("当前服务端未启用双重验证功能")
                    e is IllegalArgumentException ->
                        TwoFactorState.Unsupported("当前客户端未开放双重验证接口")
                    else -> TwoFactorState.Failed(twoFactorErrorMessage(e))
                }
            }
    }

    HomeCard(accentBarColor = tokens.purple, modifier = modifier) {
        CardEyebrow("TWO-FACTOR / TOTP")
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    "双重验证（2FA）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                Text(
                    "使用 1Password 等验证器生成的 6 位动态验证码，为密码登录增加额外保护。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                )
            }
            IconButton(onClick = { reload++ }, enabled = state !is TwoFactorState.Loading) {
                Icon(Icons.Rounded.Refresh, "刷新双重验证状态", tint = tokens.purple)
            }
        }
        when (val current = state) {
            TwoFactorState.Loading -> {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = tokens.purple,
                    trackColor = tokens.bgTrack,
                )
                Caption("正在读取双重验证状态…")
            }
            is TwoFactorState.Unsupported -> {
                HomeBadge(
                    text = "服务端未启用",
                    color = tokens.textTertiary,
                    mono = true,
                )
                Text(
                    current.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textTertiary,
                )
            }
            is TwoFactorState.Failed -> {
                ErrorText(current.message)
                TextButton(onClick = { reload++ }) {
                    Text("重试", color = tokens.accent)
                }
            }
            is TwoFactorState.Ready -> {
                val status = current.status
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HomeBadge(
                        text = if (status.enabled) "已启用" else "尚未启用",
                        color = if (status.enabled) tokens.success else tokens.warning,
                        dot = true,
                        mono = true,
                    )
                    if (status.enabled) {
                        HomeBadge(
                            text = "剩余恢复码 ${status.recoveryCodesRemaining}",
                            color =
                                if (status.recoveryCodesRemaining > 0) tokens.accent
                                else tokens.warning,
                            mono = true,
                        )
                    }
                }
                if (status.enabled) {
                    Text(
                        "双重验证已启用；登录时需输入密码和动态验证码或一个恢复码。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                    val shape = RoundedCornerShape(tokens.controlRadius)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { action = TwoFactorAction.Regenerate },
                            modifier = Modifier.weight(1f),
                            shape = shape,
                            border = BorderStroke(1.dp, tokens.border),
                            colors =
                                ButtonDefaults.outlinedButtonColors(
                                    contentColor = tokens.textPrimary
                                ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        ) {
                            Text(
                                "重新生成恢复码",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            onClick = { action = TwoFactorAction.Disable },
                            modifier = Modifier.weight(1f),
                            shape = shape,
                            border = BorderStroke(1.dp, tokens.danger.copy(alpha = 0.55f)),
                            colors =
                                ButtonDefaults.outlinedButtonColors(
                                    contentColor = tokens.danger
                                ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        ) {
                            Text(
                                "关闭双重验证",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                } else {
                    Text(
                        "当前尚未启用双重验证。绑定后，登录需要额外输入验证器生成的 6 位动态验证码。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                    Button(
                        onClick = { action = TwoFactorAction.Setup },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(tokens.controlRadius),
                    ) {
                        Icon(Icons.Rounded.Lock, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("绑定验证器（2FA）")
                    }
                }
                Text(
                    "启用、关闭或重新生成恢复码后，其他设备上的登录会话将立即失效；如当前移动端会话被刷新或失效，请按需重新登录。",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textTertiary,
                )
            }
        }
    }

    action?.let { currentAction ->
        when (currentAction) {
            TwoFactorAction.Setup ->
                TwoFactorSetupDialog(
                    family = family,
                    feedback = feedback,
                    onDismiss = { action = null },
                    onEnabled = { outcome ->
                        val codes = outcome.recoveryCodes
                        state =
                            TwoFactorState.Ready(
                                TwoFactorStatus(
                                    enabled = true,
                                    recoveryCodesRemaining = codes.size,
                                )
                            )
                        action = null
                        recoveryCodes = codes
                        feedback("双重验证已启用，请妥善保存恢复码")
                    },
                )
            TwoFactorAction.Regenerate ->
                TwoFactorProofDialog(
                    family = family,
                    title = "重新生成恢复码",
                    description =
                        "请输入当前密码与动态验证码（或一个恢复码）。生成新恢复码后，旧恢复码和其他设备上的登录会话将立即失效。",
                    confirmLabel = "生成新恢复码",
                    path = "users/me/two-factor/recovery-codes",
                    danger = false,
                    onDismiss = { action = null },
                    onSuccess = { outcome ->
                        val codes = outcome.recoveryCodes
                        state =
                            TwoFactorState.Ready(
                                TwoFactorStatus(
                                    enabled = true,
                                    recoveryCodesRemaining = codes.size,
                                )
                            )
                        action = null
                        recoveryCodes = codes
                        feedback("新的恢复码已生成，请妥善保存")
                    },
                )
            TwoFactorAction.Disable ->
                TwoFactorProofDialog(
                    family = family,
                    title = "关闭双重验证",
                    description =
                        "关闭后登录只需密码。请输入当前密码与动态验证码（或一个恢复码）确认；其他设备的登录会话将失效。",
                    confirmLabel = "确认关闭",
                    path = "users/me/two-factor/disable",
                    danger = true,
                    onDismiss = { action = null },
                    onSuccess = {
                        state =
                            TwoFactorState.Ready(
                                TwoFactorStatus(enabled = false, recoveryCodesRemaining = 0)
                            )
                        action = null
                        recoveryCodes = emptyList()
                        feedback("双重验证已关闭；其他设备会话已失效，如当前移动端会话失效请重新登录")
                    },
                )
        }
    }

    if (recoveryCodes.isNotEmpty()) {
        RecoveryCodesDialog(
            codes = recoveryCodes,
            feedback = feedback,
            onClose = { recoveryCodes = emptyList() },
        )
    }
}

@Composable
private fun TwoFactorSetupDialog(
    family: Family,
    feedback: (String) -> Unit,
    onDismiss: () -> Unit,
    onEnabled: (TwoFactorOutcome) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var setup by remember { mutableStateOf<TwoFactorSetup?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun clearSensitive() {
        // 绑定密钥、otpauth 链接、密码与验证码仅保存在弹窗内存中，关闭/销毁即清零。
        password = ""
        code = ""
        setup = null
        error = ""
    }

    DisposableEffect(Unit) { onDispose { clearSensitive() } }

    val shape = RoundedCornerShape(tokens.controlRadius)
    val info = setup
    AlertDialog(
        onDismissRequest = {
            if (!busy) {
                clearSensitive()
                onDismiss()
            }
        },
        containerColor = tokens.bgDialog,
        shape = RoundedCornerShape(tokens.cardRadius),
        title = {
            Text(
                if (info == null) "绑定验证器（2FA）" else "绑定验证器（2FA）· 验证启用",
                color = tokens.textPrimary,
            )
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (info == null) {
                    Text(
                        "请输入当前密码以生成绑定密钥。绑定信息 10 分钟内有效；请勿向他人泄露密钥或 otpauth 链接。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            if (!busy) {
                                password = it.take(256)
                                error = ""
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                        label = { Text("当前密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions =
                            KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done,
                            ),
                        shape = shape,
                    )
                } else {
                    Text(
                        "在 1Password / Bitwarden / Authenticator 中添加“一次性密码”，可复制下方 otpauth 链接或手动输入 Base32 密钥。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                    Text(
                        "手动绑定密钥（Base32）",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textSecondary,
                    )
                    SelectionContainer {
                        Text(
                            info.secret,
                            Modifier.fillMaxWidth()
                                .clip(shape)
                                .background(tokens.bgInput)
                                .border(1.dp, tokens.border, shape)
                                .padding(10.dp),
                            style =
                                MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                ),
                            color = tokens.textPrimary,
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            if (copyText(context, "2FA 绑定密钥", info.secret)) {
                                feedback("绑定密钥已复制")
                            } else {
                                feedback("复制失败，请手动选择内容复制")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = shape,
                        border = BorderStroke(1.dp, tokens.border),
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                contentColor = tokens.textPrimary
                            ),
                    ) {
                        Text("一键复制密钥")
                    }
                    Text(
                        "otpauth 绑定链接",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textSecondary,
                    )
                    SelectionContainer {
                        Text(
                            info.uri,
                            Modifier.fillMaxWidth()
                                .clip(shape)
                                .background(tokens.bgInput)
                                .border(1.dp, tokens.border, shape)
                                .horizontalScroll(rememberScrollState())
                                .padding(10.dp),
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                ),
                            color = tokens.textSecondary,
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            if (copyText(context, "otpauth 链接", info.uri)) {
                                feedback("otpauth 链接已复制")
                            } else {
                                feedback("复制失败，请手动选择内容复制")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = shape,
                        border = BorderStroke(1.dp, tokens.border),
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                contentColor = tokens.textPrimary
                            ),
                    ) {
                        Text("一键复制 otpauth 链接")
                    }
                    if (info.expiresAt > 0) {
                        Text(
                            "绑定信息有效至 ${stamp(info.expiresAt * 1000)}（10 分钟内有效）",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textTertiary,
                        )
                    }
                    OutlinedTextField(
                        value = code,
                        onValueChange = {
                            if (!busy) {
                                code = it.filter { ch -> ch.isDigit() }.take(6)
                                error = ""
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                        label = { Text("6 位动态验证码") },
                        singleLine = true,
                        keyboardOptions =
                            KeyboardOptions(
                                keyboardType = KeyboardType.NumberPassword,
                                imeAction = ImeAction.Done,
                            ),
                        shape = shape,
                    )
                    Text(
                        "请妥善保存密钥；验证通过后才会启用，并一次性展示恢复码。启用后其他设备登录会话将失效，如当前移动端会话被刷新或失效，请按需重新登录。",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.textTertiary,
                    )
                }
                ErrorText(error)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (busy) return@Button
                    if (info == null) {
                        if (password.isEmpty()) {
                            error = "请输入当前密码"
                            return@Button
                        }
                        busy = true
                        error = ""
                        scope.launch {
                            try {
                                val result =
                                    family.write(
                                        "users/me/two-factor/setup",
                                        JSONObject().put("password", password),
                                        "POST",
                                    )
                                val parsed = parseTwoFactorSetup(result)
                                if (parsed.secret.isBlank() || parsed.uri.isBlank()) {
                                    busy = false
                                    error = "服务端未返回有效的绑定信息，请重试"
                                } else {
                                    setup = parsed
                                    code = ""
                                    error = ""
                                    busy = false
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                busy = false
                                error = twoFactorErrorMessage(e)
                            }
                        }
                    } else {
                        val trimmedCode = code.trim()
                        if (!trimmedCode.matches(Regex("[0-9]{6}"))) {
                            error = "请输入 6 位动态验证码"
                            return@Button
                        }
                        if (
                            info.expiresAt > 0 &&
                                System.currentTimeMillis() / 1000 >= info.expiresAt
                        ) {
                            error = "绑定已过期，请取消后重新开始"
                            return@Button
                        }
                        busy = true
                        error = ""
                        scope.launch {
                            try {
                                val result =
                                    family.write(
                                        "users/me/two-factor/enable",
                                        JSONObject()
                                            .put("password", password)
                                            .put("code", trimmedCode),
                                        "POST",
                                    )
                                val outcome = parseTwoFactorOutcome(result)
                                if (!outcome.enabled) {
                                    busy = false
                                    code = ""
                                    error = "服务端未确认启用状态，请刷新核对"
                                    return@launch
                                }
                                // 成功前先清空内存中的敏感字段，再交给父级展示一次性恢复码。
                                password = ""
                                code = ""
                                setup = null
                                error = ""
                                busy = false
                                onEnabled(outcome)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                busy = false
                                code = ""
                                error = twoFactorErrorMessage(e)
                            }
                        }
                    }
                },
                enabled = !busy,
                shape = shape,
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        color = tokens.textOnAccent,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    if (busy) "处理中…"
                    else if (info == null) "生成绑定信息" else "验证并启用"
                )
            }
        },
        dismissButton = {
            if (info == null) {
                TextButton(
                    onClick = {
                        if (!busy) {
                            clearSensitive()
                            onDismiss()
                        }
                    },
                    enabled = !busy,
                ) {
                    Text("取消")
                }
            } else {
                TextButton(
                    onClick = {
                        if (busy) return@TextButton
                        val currentPassword = password
                        if (currentPassword.isEmpty()) {
                            clearSensitive()
                            onDismiss()
                            return@TextButton
                        }
                        busy = true
                        error = ""
                        scope.launch {
                            try {
                                // 显式取消服务端待启用绑定。
                                family.write(
                                    "users/me/two-factor/cancel",
                                    JSONObject().put("password", currentPassword),
                                    "POST",
                                )
                                clearSensitive()
                                busy = false
                                feedback("已取消双重验证绑定")
                                onDismiss()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                busy = false
                                error = "取消绑定失败 · " + twoFactorErrorMessage(e)
                            }
                        }
                    },
                    enabled = !busy,
                ) {
                    Text("取消绑定")
                }
            }
        },
    )
}

@Composable
private fun TwoFactorProofDialog(
    family: Family,
    title: String,
    description: String,
    confirmLabel: String,
    path: String,
    danger: Boolean,
    onDismiss: () -> Unit,
    onSuccess: (TwoFactorOutcome) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            // 密码与验证码仅保存在内存中，关闭/销毁即清零。
            password = ""
            code = ""
            error = ""
        }
    }
    val shape = RoundedCornerShape(tokens.controlRadius)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = tokens.bgDialog,
        shape = RoundedCornerShape(tokens.cardRadius),
        title = { Text(title, color = tokens.textPrimary) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        if (!busy) {
                            password = it.take(256)
                            error = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    label = { Text("当前密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Next,
                        ),
                    shape = shape,
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = {
                        if (!busy) {
                            code = it.take(64)
                            error = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    label = { Text("6 位动态验证码或恢复码") },
                    singleLine = true,
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            imeAction = ImeAction.Done,
                        ),
                    shape = shape,
                )
                Text(
                    "启用、关闭或重新生成恢复码后，其他设备上的登录会话将立即失效；如当前移动端会话被刷新或失效，请按需重新登录。",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.textTertiary,
                )
                ErrorText(error)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (busy) return@Button
                    if (password.isEmpty()) {
                        error = "请输入当前密码"
                        return@Button
                    }
                    val trimmedCode = code.trim()
                    if (trimmedCode.isEmpty()) {
                        error = "请输入动态验证码或恢复码"
                        return@Button
                    }
                    busy = true
                    error = ""
                    scope.launch {
                        try {
                            val result =
                                family.write(
                                    path,
                                    JSONObject()
                                        .put("password", password)
                                        .put("code", trimmedCode),
                                    "POST",
                                )
                            val outcome = parseTwoFactorOutcome(result)
                            if (
                                path == "users/me/two-factor/recovery-codes" &&
                                    outcome.recoveryCodes.isEmpty()
                            ) {
                                busy = false
                                code = ""
                                error = "服务端未返回新的恢复码，请稍后重试"
                                return@launch
                            }
                            // 成功后立即清空密码与验证码。
                            password = ""
                            code = ""
                            error = ""
                            busy = false
                            onSuccess(outcome)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            busy = false
                            code = ""
                            error = twoFactorErrorMessage(e)
                        }
                    }
                },
                enabled = !busy,
                shape = shape,
                colors =
                    if (danger)
                        ButtonDefaults.buttonColors(
                            containerColor = tokens.danger,
                            contentColor = tokens.textOnAccent,
                        )
                    else ButtonDefaults.buttonColors(),
            ) {
                Text(if (busy) "处理中…" else confirmLabel)
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    if (!busy) {
                        password = ""
                        code = ""
                        onDismiss()
                    }
                },
                enabled = !busy,
            ) {
                Text("取消")
            }
        },
    )
}

@Composable
private fun RecoveryCodesDialog(
    codes: List<String>,
    feedback: (String) -> Unit,
    onClose: () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val context = LocalContext.current
    var saved by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { saved = false } }
    val shape = RoundedCornerShape(tokens.controlRadius)
    val allCodes = remember(codes) { codes.joinToString("\n") }
    AlertDialog(
        onDismissRequest = { if (saved) onClose() },
        containerColor = tokens.bgDialog,
        shape = RoundedCornerShape(tokens.cardRadius),
        title = { Text("保存恢复码", color = tokens.textPrimary) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "操作成功。以下恢复码只显示一次，每个仅能使用一次。请保存到安全位置；无法使用验证器时，可用密码和一个恢复码登录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                )
                Text(
                    "旧恢复码和其他设备上的登录会话已失效，当前设备保持登录；如当前移动端会话被刷新或失效，请按需重新登录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.warning,
                )
                SelectionContainer {
                    Column(
                        Modifier.fillMaxWidth()
                            .clip(shape)
                            .background(tokens.bgInput)
                            .border(1.dp, tokens.border, shape)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        codes.forEach { item ->
                            Text(
                                item,
                                style =
                                    MaterialTheme.typography.labelMedium.copy(
                                        fontFamily = FontFamily.Monospace
                                    ),
                                color = tokens.textPrimary,
                            )
                        }
                    }
                }
                Button(
                    onClick = {
                        if (copyText(context, "恢复码", allCodes)) {
                            feedback("恢复码已复制")
                        } else {
                            feedback("复制失败，请手动选择内容复制")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = shape,
                ) {
                    Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("一键复制全部恢复码")
                }
                Row(
                    Modifier.fillMaxWidth()
                        .clip(shape)
                        .clickable { saved = !saved }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Checkbox(
                        checked = saved,
                        onCheckedChange = null,
                        colors =
                            CheckboxDefaults.colors(
                                checkedColor = tokens.accent,
                                checkmarkColor = tokens.textOnAccent,
                                uncheckedColor = tokens.textSecondary,
                            ),
                    )
                    Text(
                        "我已妥善保存恢复码",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textPrimary,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onClose, enabled = saved, shape = shape) {
                Icon(Icons.Rounded.Check, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("完成")
            }
        },
    )
}
