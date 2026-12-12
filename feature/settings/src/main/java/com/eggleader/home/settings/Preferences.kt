package com.eggleader.home.settings

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.eggleader.home.designsystem.*
import com.eggleader.home.model.*

fun LazyListScope.preferences(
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
    connection: @Composable () -> Unit,
    updates: @Composable () -> Unit,
    notifications: @Composable () -> Unit,
) {
    item {
        Panel {
            Text(
                account.label,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Caption(origin)
            if (!mobile) Caption("当前服务使用网页登录。升级后端后重新登录，可使用移动会话和收件箱。", accent = palette.tertiary)
        }
    }
    if (canManage)
        item {
            Line("家庭成员", "查看和调整账号权限", Page.Members.icon()) { members() }
        }
    item {
        Panel {
            Text("外观", fontWeight = FontWeight.Bold)
            Choices(mode, listOf("dark" to "深色", "light" to "浅色", "system" to "跟随系统")) {
                setPreference("mode", it)
            }
            Text("主题", fontWeight = FontWeight.Bold)
            Choices(design, listOf("cyberpunk" to "赛博霓虹", "liquid" to "流光")) {
                setPreference("style", it)
            }
        }
    }
    item { connection() }
    item { updates() }
    if (mobile) {
        item { notifications() }
        item { Title("登录设备", "撤销后该设备需要重新登录。") }
        items(devices, key = { it.id }) { device ->
            Panel {
                Text(device.label, fontWeight = FontWeight.Bold)
                Caption("登录于 ${stamp(device.issued)} · 到期 ${stamp(device.expiry)}")
                if (device.current) Tag("本机")
                else
                    OutlinedButton(
                        {
                            revoke(device)
                        },
                        enabled = enabled,
                    ) {
                        Text("撤销登录")
                    }
            }
        }
    }
    item {
        OutlinedButton(
            {
                logout()
            },
            Modifier.fillMaxWidth().height(52.dp),
        ) {
            Text("退出登录", color = palette.error)
        }
    }
}

@Composable
private fun Choices(current: String, items: List<Pair<String, String>>, select: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (key, label) ->
            FilterChip(current == key, { select(key) }, { Text(label) })
        }
    }
}
