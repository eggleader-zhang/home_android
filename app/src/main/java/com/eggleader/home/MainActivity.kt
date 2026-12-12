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
            HomeTheme(dark, design == "liquid") {
                val workspace = ws
                Surface(Modifier.fillMaxSize(), color = palette.background) {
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
                                Text("需要验证身份", style = MaterialTheme.typography.headlineSmall)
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
                                CircularProgressIndicator()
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

private val night =
    darkColorScheme(
        background = Color(0xFF0A111C),
        surface = Color(0xFF101C29),
        surfaceVariant = Color(0xFF172636),
        surfaceContainer = Color(0xFF12202F),
        surfaceContainerHigh = Color(0xFF1A2A3A),
        primary = Color(0xFF6CECD1),
        onPrimary = Color(0xFF00382E),
        primaryContainer = Color(0xFF12463F),
        onPrimaryContainer = Color(0xFF9FFBE4),
        secondary = Color(0xFFC0B4FF),
        secondaryContainer = Color(0xFF283458),
        onSecondaryContainer = Color(0xFFE1E4FF),
        tertiary = Color(0xFFFFCD88),
        onSurface = Color(0xFFF2F6FF),
        onSurfaceVariant = Color(0xFFA5B6CA),
        onBackground = Color(0xFFF2F6FF),
        outline = Color(0xFF526379),
        outlineVariant = Color(0xFF243648),
    )
private val day =
    lightColorScheme(
        background = Color(0xFFF3F7FA),
        surface = Color.White,
        surfaceContainer = Color(0xFFEBF1F6),
        surfaceVariant = Color(0xFFE9F1F6),
        primary = Color(0xFF006B5A),
        onPrimary = Color.White,
        secondary = Color(0xFF5946AE),
        tertiary = Color(0xFF8D5400),
        onSurface = Color(0xFF112034),
        primaryContainer = Color(0xFFB7F4E4),
        onPrimaryContainer = Color(0xFF00382E),
        secondaryContainer = Color(0xFFE5E1FF),
        onSecondaryContainer = Color(0xFF392978),
        outlineVariant = Color(0xFFDCE5EB),
        onSurfaceVariant = Color(0xFF47596C),
    )

@Composable
fun HomeTheme(dark: Boolean, liquid: Boolean, content: @Composable () -> Unit) {
    val colors = if (dark) night else day
    val active =
        if (!liquid) colors
        else
            colors.copy(
                primary = if (dark) Color(0xFFA9CAFF) else Color(0xFF2759AF),
                onPrimary = if (dark) Color(0xFF0C2753) else Color.White,
                primaryContainer = if (dark) Color(0xFF23365A) else Color(0xFFD7E5FF),
                onPrimaryContainer = if (dark) Color(0xFFCDE1FF) else Color(0xFF112E64),
            )
    MaterialTheme(
        colorScheme = active,
        shapes =
            Shapes(
                large = RoundedCornerShape(if (liquid) 30.dp else 19.dp),
                medium = RoundedCornerShape(if (liquid) 24.dp else 14.dp),
                small = RoundedCornerShape(if (liquid) 20.dp else 10.dp),
            ),
        content = content,
    )
}

@Composable
fun Brand() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(50.dp).background(Color(0xFF132D38), RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Image(painterResource(R.drawable.mark), null, Modifier.size(36.dp))
        }
        Column {
            Text(
                "EGG & Ping",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "H O M E",
                style = MaterialTheme.typography.labelMedium,
                letterSpacing = 2.sp,
                color = palette.primary,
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
