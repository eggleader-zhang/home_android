package com.eggleader.home

import android.app.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eggleader.home.designsystem.*
import com.eggleader.home.music.TransportButtons
import kotlinx.coroutines.launch

@Suppress("DEPRECATION")
@Composable
fun OfflineGate(app: HomeApp) {
    val offline = app.localMusic
    if (!offline.canUnlock) return
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val unlock =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result
            ->
            if (result.resultCode == Activity.RESULT_OK)
                scope.launch {
                    open = offline.unlock()
                    if (!open) error = "暂无有效的离线授权，请联网核验" else app.player.restore(null)
                }
        }
    if (open) {
        val library by offline.cache.collectAsStateWithLifecycle()
        val state by app.player.state.collectAsStateWithLifecycle()
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("本机离线音乐") },
            text = {
                Column {
                    if (state.title.isNotBlank()) {
                        Section(state.title, state.artist)
                        TransportButtons(app.player, state)
                    }
                    val available = library.songs.filter { it.ready }.map { it.song }
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        itemsIndexed(available) { i, s ->
                            ActionLine(s.title, s.artist, "播放") { app.player.play(available, i) }
                        }
                    }
                    Detail(state.error, true)
                }
            },
            confirmButton = {
                TextButton({
                    app.player.clear()
                    open = false
                }) {
                    Text("停止并关闭")
                }
            },
        )
    }
    if (error.isNotEmpty()) Detail(error, true)
    OutlinedButton({
        val intent =
            app.getSystemService(KeyguardManager::class.java)
                ?.createConfirmDeviceCredentialIntent("解锁本机音乐", "只开放仍在授权期内的曲目")
        if (intent != null) unlock.launch(intent) else error = "请先设置系统锁屏"
    }) {
        Text("验证锁屏凭据并听离线音乐")
    }
}
