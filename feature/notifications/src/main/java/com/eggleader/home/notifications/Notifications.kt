package com.eggleader.home.notifications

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
import com.eggleader.home.designsystem.*
import com.eggleader.home.model.*

fun LazyListScope.inbox(messages: List<Notice>, open: (Notice) -> Unit) {
    item { Title("我的提醒", "仅显示与当前账号和权限相关的消息。点按消息标为已读。") }
    items(messages, key = { "notice-" + it.id }) { msg ->
        Line(msg.title, stamp(msg.at), msg.target?.icon(), if (msg.read) "已读" else "未读") {
            open(msg)
        }
    }
}

@Composable
fun Notifications(
    opted: Boolean,
    status: String,
    push: Boolean,
    distributors: List<String>,
    canNotify: () -> Boolean,
    enable: (Boolean, String?) -> Unit,
    feedback: (String) -> Unit,
) {
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) enable(true, null) else feedback("通知未获允许，仍可在收件箱中查看")
        }

    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("家庭提醒", Modifier.weight(1f), fontWeight = FontWeight.Bold)
            Switch(
                opted,
                { on ->
                    if (!on || canNotify()) enable(on, null)
                    else if (Build.VERSION.SDK_INT >= 33)
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else feedback("请在系统设置中允许通知")
                },
            )
        }
        Caption("定期检查个人收件箱。锁屏上隐藏消息内容，实际送达时间取决于系统调度。")
        if (opted) {
            if (!canNotify()) Caption("请在系统设置中允许通知", accent = palette.tertiary)
            when {
                !push -> Caption("服务端尚未开启实时推送")
                distributors.isEmpty() -> Caption("安装 UnifiedPush 分发器后可启用实时提醒")
                else -> {
                    Caption(status.ifBlank { "选择受信任的分发器开启即时提醒。推送仅用于唤醒同步。" })
                    distributors.forEach { provider ->
                        OutlinedButton({ enable(true, provider) }) { Text(provider) }
                    }
                }
            }
        }
    }
}
