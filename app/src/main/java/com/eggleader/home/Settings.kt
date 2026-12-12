package com.eggleader.home

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eggleader.home.data.*
import com.eggleader.home.model.*
import org.unifiedpush.android.connector.UnifiedPush

fun LazyListScope.settings(
    ws: Workspace,
    feed: Feed,
    mode: String,
    design: String,
    enabled: Boolean,
    logout: () -> Unit,
) {
    val repo = ws.repo
    item {
        Panel {
            Text(
                repo.account.label,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Caption(repo.origin)
            if (!repo.mobile)
                Caption("当前服务使用网页登录。升级后端后重新登录，可使用移动会话和收件箱。", accent = palette.tertiary)
        }
    }
    if (repo.maySee(Page.Members))
        item {
            Line("家庭成员", "查看和调整账号权限", Page.Members.icon()) { ws.navigate(Screen(Page.Members)) }
        }
    item {
        Panel {
            Text("外观", fontWeight = FontWeight.Bold)
            Choices(mode, listOf("dark" to "深色", "light" to "浅色", "system" to "跟随系统")) {
                ws.setting("mode", it)
            }
            Text("主题", fontWeight = FontWeight.Bold)
            Choices(design, listOf("cyberpunk" to "赛博霓虹", "liquid" to "流光")) {
                ws.setting("style", it)
            }
        }
    }
    item { ConnectionSettings(ws) }
    item { UpdatesPanel(ws.updater) }
    if (repo.mobile) {
        item { Notifications(ws) }
        item { Title("登录设备", "撤销后该设备需要重新登录。") }
        items(feed.devices) { device ->
            Panel {
                Text(device.label, fontWeight = FontWeight.Bold)
                Caption("登录于 ${stamp(device.issued)} · 到期 ${stamp(device.expiry)}")
                if (device.current) Tag("本机")
                else
                    OutlinedButton(
                        {
                            ws.ask("撤销设备登录", device.label + " 将失去对此家庭服务的访问权限。", "撤销") {
                                repo.revoke(device)
                            }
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
                ws.dialog.value = Prompt("退出当前账号", "会清除本机凭据、摘要、通知和播放队列。", "退出", logout)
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

@Composable
private fun Notifications(ws: Workspace) {
    val home = ws.app
    val repo = ws.repo
    val opted by home.optedIn.collectAsStateWithLifecycle()
    val status by home.pushStatus.collectAsStateWithLifecycle()
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) home.enable(repo, true) else ws.feedback.value = "通知未获允许，仍可在收件箱中查看"
        }
    val distributors =
        remember(opted) {
            if (opted && repo.push) UnifiedPush.getDistributors(home) else emptyList()
        }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("家庭提醒", Modifier.weight(1f), fontWeight = FontWeight.Bold)
            Switch(
                opted,
                { on ->
                    if (!on || home.canNotify()) home.enable(repo, on)
                    else if (Build.VERSION.SDK_INT >= 33)
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else ws.feedback.value = "请在系统设置中允许通知"
                },
            )
        }
        Caption("定期检查个人收件箱。锁屏上隐藏消息内容，实际送达时间取决于系统调度。")
        if (opted) {
            if (!home.canNotify()) Caption("请在系统设置中允许通知", accent = palette.tertiary)
            when {
                !repo.push -> Caption("服务端尚未开启实时推送")
                distributors.isEmpty() -> Caption("安装 UnifiedPush 分发器后可启用实时提醒")
                else -> {
                    Caption(status.ifBlank { "选择受信任的分发器开启即时提醒。推送仅用于唤醒同步。" })
                    distributors.forEach { provider ->
                        OutlinedButton({ home.enable(repo, true, provider) }) { Text(provider) }
                    }
                }
            }
        }
    }
}
