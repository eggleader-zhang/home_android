package com.eggleader.home

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eggleader.home.data.*
import com.eggleader.home.model.*
import com.eggleader.home.notifications.Notifications
import com.eggleader.home.settings.preferences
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

    preferences(
        repo,
        repo.account,
        repo.origin,
        repo.mobile,
        repo.maySee(Page.Members),
        mode,
        design,
        feed.devices,
        enabled,
        ws::setting,
        { ws.navigate(Screen(Page.Members)) },
        { device ->
            ws.ask("撤销设备登录", device.label + " 将失去对此家庭服务的访问权限。", "撤销") { repo.revoke(device) }
        },
        { ws.dialog.value = Prompt("退出当前账号", "会清除本机凭据、摘要、通知和播放队列。", "退出", logout) },
        { ws.feedback.value = it },
        { ConnectionSettings(ws) },
        { UpdatesPanel(ws.updater) },
    ) {
        val home = ws.app
        val opted by home.optedIn.collectAsStateWithLifecycle()
        val status by home.pushStatus.collectAsStateWithLifecycle()
        val distributors =
            remember(opted) {
                if (opted && repo.push) UnifiedPush.getDistributors(home) else emptyList()
            }
        Notifications(
            opted,
            status,
            repo.push,
            distributors,
            { home.canNotify() },
            { on, provider -> home.enable(repo, on, provider) },
            { ws.feedback.value = it },
        )
    }
}
