package com.eggleader.home

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eggleader.home.auth.SignIn
import com.eggleader.home.data.*
import com.eggleader.home.designsystem.*
import com.eggleader.home.model.*

class MainActivity : ComponentActivity() {
    private val model: HomeModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null && intent.opensInbox()) model.openNotification()
        setContent {
            val auth = model.auth
            val mode by auth.preferences.appearance.collectAsStateWithLifecycle("dark")
            val design by auth.preferences.design.collectAsStateWithLifecycle("cyberpunk")
            val gate by auth.gate.collectAsStateWithLifecycle()
            val ws by model.work.collectAsStateWithLifecycle()
            val dark = mode == "dark" || mode == "system" && isSystemInDarkTheme()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).run {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.foreground() }
            // 同步小组件主题镜像，确保外观切换后桌面组件立即刷新。
            LaunchedEffect(design) { HomeWidget.mirrorTheme(applicationContext, design) }
            HomeTheme(dark = dark, liquid = design == "liquid") {
                val workspace = ws
                // 背景由设计系统统一绘制，登录、锁屏与主壳共享同一双主题背景。
                HomeBackdrop(Modifier.fillMaxSize()) {
                    when (val state = gate) {
                        is Gate.SignedOut ->
                            SignIn(
                                auth.preferences.lastOrigin,
                                model.signingIn,
                                model.formError,
                                model.second,
                                model::login,
                                model::cancelChallenge,
                            ) {
                                Brand()
                            }
                        is Gate.Locked ->
                            CenterPage {
                                Brand()
                                Text(
                                    "需要验证身份",
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = LocalHomeTokens.current.textPrimary,
                                )
                                Caption(state.reason)
                                OfflineGate(model.app)
                                Button(model::retry) { Text("重新连接") }
                                TextButton(model::logout) { Text("清除本机登录") }
                            }
                        is Gate.Open ->
                            if (workspace != null && workspace.repo === state.repository)
                                key(workspace) { Shell(workspace, mode, design, model::logout) }
                        Gate.Checking ->
                            CenterPage {
                                Brand()
                                CircularProgressIndicator(color = LocalHomeTokens.current.accent)
                            }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.opensInbox()) model.openNotification() else model.work.value?.go(Page.Home)
    }
}

@Composable
fun Brand() {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.cardRadius)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(50.dp)
                .clip(shape)
                .background(tokens.bgActive)
                .border(1.dp, tokens.border, shape),
            contentAlignment = Alignment.Center,
        ) {
            Image(painterResource(R.drawable.mark), null, Modifier.size(36.dp))
        }
        Column {
            Text(
                "EGG & Ping",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = tokens.textPrimary,
            )
            Text(
                "H O M E",
                style = MaterialTheme.typography.labelMedium,
                letterSpacing = 2.sp,
                color = tokens.accent,
            )
        }
    }
}

@Composable
private fun CenterPage(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}
