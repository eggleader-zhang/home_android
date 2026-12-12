package com.eggleader.home.auth

import android.Manifest
import android.os.Build
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eggleader.home.designsystem.*
import com.eggleader.home.model.*
import kotlinx.coroutines.flow.first

@Composable
fun SignIn(
    lastOrigin: kotlinx.coroutines.flow.Flow<String>,
    signingIn: kotlinx.coroutines.flow.StateFlow<Boolean>,
    formError: kotlinx.coroutines.flow.StateFlow<String>,
    challenge: kotlinx.coroutines.flow.StateFlow<Boolean>,
    login: (String, String, String, String) -> Unit,
    cancelChallenge: () -> Unit,
    brand: @Composable () -> Unit,
) {
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var secondFactor by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }
    val busy by signingIn.collectAsStateWithLifecycle()
    val error by formError.collectAsStateWithLifecycle()
    val second by challenge.collectAsStateWithLifecycle()
    val localPermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        val value = lastOrigin.first()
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
            brand()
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
                onClick = { login(address, user, password, secondFactor) },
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
                        cancelChallenge()
                    },
                    enabled = !busy,
                ) {
                    Text("返回修改登录信息")
                }
                if (password.isEmpty()) LaunchedEffect(Unit) { cancelChallenge() }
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
