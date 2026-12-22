package com.eggleader.home.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggleader.home.designsystem.HomeBadge
import com.eggleader.home.designsystem.HomeCard
import com.eggleader.home.designsystem.HomeMonoFont
import com.eggleader.home.designsystem.HomePageHeader
import com.eggleader.home.designsystem.HomeSectionTabs
import com.eggleader.home.designsystem.HomeTokens
import com.eggleader.home.designsystem.LocalHomeTokens
import com.eggleader.home.designsystem.Title
import com.eggleader.home.designsystem.cyberFocusFrame
import com.eggleader.home.domain.Family
import com.eggleader.home.model.Account
import com.eggleader.home.model.DeviceSession
import com.eggleader.home.model.stamp

/**
 * 个人账户安全与偏好设置页。
 *
 * 仅通过 [Family] 调用已放行的账号安全路由（个人资料、修改密码、外部调用 API 密钥与双重验证），
 * 一次性明文密钥、密码、2FA 密钥与恢复码全部只保存在界面内存中，关闭弹窗或离开页面立即清空。
 */
fun LazyListScope.preferences(
    family: Family,
    account: Account,
    origin: String,
    mobile: Boolean,
    canManage: Boolean,
    mode: String,
    design: String,
    devices: List<DeviceSession>,
    enabled: Boolean,
    setPreference: (String, String) -> Unit,
    members: () -> Unit,
    revoke: (DeviceSession) -> Unit,
    logout: () -> Unit,
    feedback: (String) -> Unit,
    connection: @Composable () -> Unit,
    updates: @Composable () -> Unit,
    notifications: @Composable () -> Unit,
) {
    item(key = "prefs-header") {
        HomePageHeader(eyebrow = "ACCOUNT / SECURITY & PREFS", title = "账户安全与偏好")
    }
    item(key = "prefs-profile") {
        AccountProfileCard(
            family = family,
            fallbackName = account.label,
            origin = origin,
            mobile = mobile,
            feedback = feedback,
        )
    }
    item(key = "prefs-appearance") {
        AppearanceCard(mode = mode, design = design, setPreference = setPreference)
    }
    item(key = "prefs-api-keys") {
        ExternalApiKeysCard(family = family, feedback = feedback)
    }
    item(key = "prefs-two-factor") {
        TwoFactorCard(family = family, feedback = feedback)
    }
    if (canManage) {
        item(key = "prefs-members") { MembersEntryCard(members = members) }
    }
    item(key = "prefs-connection") { connection() }
    item(key = "prefs-updates") { updates() }
    if (mobile) {
        item(key = "prefs-notifications") { notifications() }
        item(key = "prefs-devices-title") {
            Title("已登录设备", "撤销后该设备需要重新登录；本机与其他设备均在列表中展示。")
        }
        items(devices, key = { "device-${it.id}" }) { device ->
            DeviceCard(device = device, enabled = enabled, revoke = revoke)
        }
    }
    item(key = "prefs-logout") { LogoutButton(logout = logout) }
}

/** 外观主题卡片：双主题可视化预览切换 + 明暗模式分段切换。 */
@Composable
private fun AppearanceCard(
    mode: String,
    design: String,
    setPreference: (String, String) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    HomeCard(accentBarColor = tokens.accent) {
        Text(
            "APPEARANCE / THEME",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = HomeMonoFont),
            color = if (tokens.isLiquid) tokens.textTertiary else tokens.accent,
        )
        Text(
            "外观主题",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = tokens.textPrimary,
        )
        Text(
            "选择主题风格与明暗模式，切换后立即应用并同步到桌面小组件。",
            style = MaterialTheme.typography.bodySmall,
            color = tokens.textSecondary,
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThemePreviewCard(
                title = "赛博朋克",
                selected = design == "cyberpunk",
                onClick = { setPreference("style", "cyberpunk") },
                modifier = Modifier.weight(1f),
            ) {
                CyberpunkPreview()
            }
            ThemePreviewCard(
                title = "流光玻璃",
                selected = design == "liquid",
                onClick = { setPreference("style", "liquid") },
                modifier = Modifier.weight(1f),
            ) {
                LiquidPreview()
            }
        }
        Text(
            "明暗模式",
            style = MaterialTheme.typography.labelMedium,
            color = tokens.textSecondary,
        )
        HomeSectionTabs(
            items = listOf("dark", "light", "system"),
            selected = mode,
            label = {
                when (it) {
                    "dark" -> "深色"
                    "light" -> "浅色"
                    else -> "跟随系统"
                }
            },
            onSelect = { setPreference("mode", it) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 主题预览卡片：微缩预览 + 标题 + 选中态标识。 */
@Composable
private fun ThemePreviewCard(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    preview: @Composable () -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.cardRadius)
    Column(
        modifier.fillMaxWidth()
            .clip(shape)
            .background(if (selected) tokens.bgActive.copy(alpha = 0.55f) else tokens.bgInner)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) tokens.accent else tokens.border,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(88.dp)) { preview() }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                title,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = if (selected) tokens.accent else tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (selected) {
                Icon(
                    Icons.Rounded.Check,
                    "当前主题",
                    Modifier.size(16.dp),
                    tint = tokens.accent,
                )
            }
        }
    }
}

/** 赛博朋克微缩预览：深黑夜幕、直角、霓虹青/玫粉卡片与 cyberFocusFrame 玫粉角标。 */
@Composable
private fun CyberpunkPreview() {
    val shape = RoundedCornerShape(0.dp)
    // 预览固定使用 Cyberpunk 深色令牌，确保当前主题为 Liquid Glass 时预览外观仍准确。
    CompositionLocalProvider(LocalHomeTokens provides HomeTokens.CyberDark) {
        Box(
            Modifier.fillMaxSize()
                .clip(shape)
                .background(Color(0xFF070B12))
                .cyberFocusFrame(accent = Color(0xFF42E8E0), cornerColor = Color(0xFFFF5C91))
                .padding(8.dp)
        ) {
            // 微缩技术网格。
            Canvas(Modifier.fillMaxSize()) {
                val step = 12.dp.toPx()
                val lineColor = Color(0xFF42E8E0).copy(alpha = 0.08f)
                var x = 0f
                while (x <= size.width) {
                    drawLine(lineColor, Offset(x, 0f), Offset(x, size.height), 1f)
                    x += step
                }
                var y = 0f
                while (y <= size.height) {
                    drawLine(lineColor, Offset(0f, y), Offset(size.width, y), 1f)
                    y += step
                }
            }
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(width = 34.dp, height = 8.dp).background(Color(0xFF42E8E0)))
                    Box(Modifier.size(width = 14.dp, height = 8.dp).background(Color(0xFFFF5C91)))
                }
                Box(
                    Modifier.fillMaxWidth()
                        .height(26.dp)
                        .background(Color(0xFF101924))
                        .border(1.dp, Color(0xFF42E8E0).copy(alpha = 0.6f), shape)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        Modifier.weight(1f)
                            .height(16.dp)
                            .background(Color(0xFFFF5C91).copy(alpha = 0.24f))
                            .border(1.dp, Color(0xFFFF5C91).copy(alpha = 0.7f), shape)
                    )
                    Box(
                        Modifier.weight(1f)
                            .height(16.dp)
                            .background(Color(0xFF42E8E0).copy(alpha = 0.18f))
                            .border(1.dp, Color(0xFF42E8E0).copy(alpha = 0.7f), shape)
                    )
                }
            }
        }
    }
}

/** 流光玻璃微缩预览：柔雾渐变、16dp 圆角、冰蓝半透明玻璃胶囊与冰蓝标识。 */
@Composable
private fun LiquidPreview() {
    val shape = RoundedCornerShape(16.dp)
    Box(
        Modifier.fillMaxSize()
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors =
                        listOf(
                            Color(0xFF8FB6EE),
                            Color(0xFFA9D8E8),
                            Color(0xFFB9A6E8),
                        )
                )
            )
            .border(1.dp, Color.White.copy(alpha = 0.65f), shape)
            .padding(8.dp)
    ) {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(12.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0xFF2866DE))
                )
                Box(
                    Modifier.size(width = 42.dp, height = 7.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.75f))
                )
            }
            Box(
                Modifier.fillMaxWidth()
                    .height(26.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.46f))
                    .border(1.dp, Color.White.copy(alpha = 0.8f), RoundedCornerShape(10.dp))
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    Modifier.weight(1f)
                        .height(16.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0xFF91B9FF).copy(alpha = 0.42f))
                        .border(
                            1.dp,
                            Color.White.copy(alpha = 0.65f),
                            RoundedCornerShape(999.dp),
                        )
                )
                Box(
                    Modifier.weight(1f)
                        .height(16.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.38f))
                        .border(
                            1.dp,
                            Color.White.copy(alpha = 0.65f),
                            RoundedCornerShape(999.dp),
                        )
                )
            }
        }
    }
}

/** 家庭成员入口卡片：点击跳转家庭成员页。 */
@Composable
private fun MembersEntryCard(members: () -> Unit) {
    val tokens = LocalHomeTokens.current
    val iconShape = RoundedCornerShape(tokens.controlRadius)
    HomeCard(onClick = members, accentBarColor = tokens.accent) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(42.dp)
                    .clip(iconShape)
                    .background(tokens.bgActive)
                    .border(1.dp, tokens.border, iconShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Group, null, Modifier.size(22.dp), tint = tokens.accent)
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    "家庭成员",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.textPrimary,
                )
                Text(
                    "查看家庭成员并调整账号权限",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                )
            }
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                null,
                Modifier.size(18.dp),
                tint = tokens.textSecondary,
            )
        }
    }
}

/** 已登录设备卡片：本机展示 HomeBadge，其他设备提供撤销入口（二次确认由外层统一触发）。 */
@Composable
private fun DeviceCard(
    device: DeviceSession,
    enabled: Boolean,
    revoke: (DeviceSession) -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.controlRadius)
    HomeCard {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    device.label.ifBlank { "未知设备" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "登录于 ${stamp(device.issued)} · 到期 ${stamp(device.expiry)}",
                    style =
                        MaterialTheme.typography.labelSmall.copy(fontFamily = HomeMonoFont),
                    color = tokens.textTertiary,
                )
            }
            if (device.current) {
                HomeBadge(text = "本机", color = tokens.success, dot = true, mono = true)
            } else {
                OutlinedButton(
                    onClick = { revoke(device) },
                    enabled = enabled,
                    shape = shape,
                    border = BorderStroke(1.dp, tokens.danger.copy(alpha = 0.55f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = tokens.danger),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("撤销登录", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

/** 底部全宽危险描边按钮：退出登录并撤销本机会话。 */
@Composable
private fun LogoutButton(logout: () -> Unit) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.controlRadius)
    OutlinedButton(
        onClick = logout,
        modifier = Modifier.fillMaxWidth().height(52.dp),
        shape = shape,
        border = BorderStroke(1.dp, tokens.danger.copy(alpha = 0.7f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = tokens.danger),
    ) {
        Text(
            "退出登录并撤销本机会话",
            style = MaterialTheme.typography.labelLarge,
            color = tokens.danger,
        )
    }
}
