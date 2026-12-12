package com.eggleader.home

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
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
import com.eggleader.home.data.*
import com.eggleader.home.model.*
import kotlinx.coroutines.flow.first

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
                        is Gate.SignedOut -> SignIn(model)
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

val palette: ColorScheme
    @Composable get() = MaterialTheme.colorScheme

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

@Composable
private fun SignIn(model: HomeModel) {
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var secondFactor by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }
    val busy by model.signingIn.collectAsStateWithLifecycle()
    val error by model.formError.collectAsStateWithLifecycle()
    val second by model.second.collectAsStateWithLifecycle()
    val localPermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        val value = model.auth.preferences.lastOrigin.first()
        if (address.isEmpty()) address = value
    }
    val brush =
        Brush.linearGradient(
            listOf(
                palette.primary.copy(alpha = 0.09f),
                Color.Transparent,
                palette.secondary.copy(alpha = 0.08f),
            )
        )
    Box(
        Modifier.fillMaxSize().background(brush).safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier.widthIn(max = 510.dp)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        ) {
            Brand()
            Spacer(Modifier.height(8.dp))
            Text(if (second) "确认是你本人" else "连接家庭服务", fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Caption(if (second) "输入验证器的动态码，或使用一次性恢复码。" else "使用家庭服务器的 HTTPS 地址和现有账号登录。")
            Spacer(Modifier.height(1.dp))
            if (!second) {
                OutlinedTextField(
                    address,
                    { address = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("服务地址") },
                    placeholder = { Text("https://home.example.com") },
                    singleLine = true,
                    enabled = !busy,
                    shape = MaterialTheme.shapes.medium,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    leadingIcon = { Icon(Icons.Rounded.Https, null) },
                )
                OutlinedTextField(
                    user,
                    { user = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("手机号或昵称") },
                    singleLine = true,
                    enabled = !busy,
                    shape = MaterialTheme.shapes.medium,
                    leadingIcon = { Icon(Icons.Rounded.PersonOutline, null) },
                )
                OutlinedTextField(
                    password,
                    { password = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("密码") },
                    singleLine = true,
                    enabled = !busy,
                    shape = MaterialTheme.shapes.medium,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation =
                        if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                    leadingIcon = { Icon(Icons.Rounded.Lock, null) },
                    trailingIcon = {
                        IconButton({ reveal = !reveal }) {
                            Icon(
                                if (reveal) Icons.Rounded.VisibilityOff
                                else Icons.Rounded.Visibility,
                                "显示或隐藏密码",
                            )
                        }
                    },
                )
            } else {
                Caption(address)
                OutlinedTextField(
                    secondFactor,
                    { secondFactor = it.take(64) },
                    Modifier.fillMaxWidth(),
                    enabled = !busy,
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text("动态码或恢复码") },
                )
            }
            if (error.isNotBlank()) Text(error, color = palette.error)
            Button(
                onClick = { model.login(address, user, password, secondFactor) },
                modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = MaterialTheme.shapes.medium,
                enabled =
                    !busy &&
                        user.isNotBlank() &&
                        password.isNotBlank() &&
                        address.isNotBlank() &&
                        (!second || secondFactor.isNotBlank()),
            ) {
                if (busy)
                    CircularProgressIndicator(
                        Modifier.size(22.dp),
                        color = palette.onPrimary,
                        strokeWidth = 2.dp,
                    )
                else {
                    Text(
                        if (second) "验证并登录" else "登录",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(20.dp))
                }
            }
            if (second) {
                TextButton(
                    onClick = {
                        secondFactor = ""
                        model.second.value = false
                        model.formError.value = ""
                    },
                    enabled = !busy,
                ) {
                    Text("返回修改登录信息")
                }
                if (password.isEmpty()) LaunchedEffect(Unit) { model.second.value = false }
            } else {
                Caption("仅连接你信任的服务。密码和验证码不会保存在手机上。")
                if (Build.VERSION.SDK_INT >= 37)
                    TextButton({
                        localPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                    }) {
                        Text("允许连接局域网服务")
                    }
            }
        }
    }
}
