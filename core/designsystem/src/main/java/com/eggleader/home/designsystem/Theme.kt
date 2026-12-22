package com.eggleader.home.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 双主题设计令牌：同时承载 Cyberpunk 与 Liquid Glass 的语义色、材质参数和几何规则。
 * 所有界面组件都从这里读取颜色与圆角，避免在页面里散落硬编码色值。
 */
data class HomeTokens(
    val bgApp: Color,
    val bgBar: Color,
    val bgSurface: Color,
    val bgCard: Color,
    val bgInner: Color,
    val bgInput: Color,
    val bgDialog: Color,
    val bgActive: Color,
    val bgTrack: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val textOnAccent: Color,
    val accent: Color,
    val success: Color,
    val danger: Color,
    val warning: Color,
    val purple: Color,
    val border: Color,
    val borderLight: Color,
    val gridColor: Color,
    val cardRadius: Dp,
    val controlRadius: Dp,
    val isLiquid: Boolean,
    val isDark: Boolean,
) {
    companion object {
        /** Cyberpunk 深色（默认主题）。 */
        val CyberDark =
            HomeTokens(
                bgApp = Color(0xFF070B12),
                bgBar = Color(0xFF0A1019),
                bgSurface = Color(0xFF0C131D),
                bgCard = Color(0xFF101924),
                bgInner = Color(0xFF0B131E),
                bgInput = Color(0xFF080F18),
                bgDialog = Color(0xFF101B29),
                bgActive = Color(0xFF132E38),
                bgTrack = Color(0xFF223442),
                textPrimary = Color(0xFFE5F3F5),
                textSecondary = Color(0xFFADBBC9),
                textTertiary = Color(0xFF8B9EAF),
                textOnAccent = Color(0xFF041316),
                accent = Color(0xFF42E8E0),
                success = Color(0xFF8EEA97),
                danger = Color(0xFFFF5C91),
                warning = Color(0xFFF3D569),
                purple = Color(0xFFB9A1FF),
                border = Color(0xFF293B4B),
                borderLight = Color(0xFF1E2B39),
                gridColor = Color(0xFF42E8E0).copy(alpha = 0.04f),
                cardRadius = 0.dp,
                controlRadius = 0.dp,
                isLiquid = false,
                isDark = true,
            )

        /** Cyberpunk 浅色。 */
        val CyberLight =
            HomeTokens(
                bgApp = Color(0xFFEDF3F4),
                bgBar = Color(0xFFE6EEF1),
                bgSurface = Color(0xFFF7FAFB),
                bgCard = Color(0xFFFFFFFF),
                bgInner = Color(0xFFF0F6F7),
                bgInput = Color(0xFFF3F8F9),
                bgDialog = Color(0xFFFFFFFF),
                bgActive = Color(0xFFD4ECEF),
                bgTrack = Color(0xFFD5E1E6),
                textPrimary = Color(0xFF132C39),
                textSecondary = Color(0xFF395565),
                textTertiary = Color(0xFF506775),
                textOnAccent = Color(0xFFFFFFFF),
                accent = Color(0xFF006C75),
                success = Color(0xFF22693C),
                danger = Color(0xFFB31C50),
                warning = Color(0xFF806000),
                purple = Color(0xFF7045B5),
                border = Color(0xFFB9CDD3),
                borderLight = Color(0xFFD1E0E4),
                gridColor = Color(0xFF006C75).copy(alpha = 0.045f),
                cardRadius = 0.dp,
                controlRadius = 0.dp,
                isLiquid = false,
                isDark = false,
            )

        /** Liquid Glass 深色。 */
        val LiquidDark =
            HomeTokens(
                bgApp = Color(0xFF121B2B),
                bgBar = Color(0xFF1E293D).copy(alpha = 0.88f),
                bgSurface = Color(0xFF243148).copy(alpha = 0.62f),
                bgCard = Color(0xFF202C41).copy(alpha = 0.68f),
                bgInner = Color(0xFF1A2538).copy(alpha = 0.72f),
                bgInput = Color(0xFF162133).copy(alpha = 0.82f),
                bgDialog = Color(0xFF1D2A3F).copy(alpha = 0.96f),
                bgActive = Color(0xFF293C5E).copy(alpha = 0.80f),
                bgTrack = Color(0xFF30415E),
                textPrimary = Color(0xFFEEF3FC),
                textSecondary = Color(0xFFBFCBDF),
                textTertiary = Color(0xFF8FA0BD),
                textOnAccent = Color(0xFF0C1B33),
                accent = Color(0xFF91B9FF),
                success = Color(0xFF8CDDBB),
                danger = Color(0xFFFF6B6B),
                warning = Color(0xFFF0C086),
                purple = Color(0xFFBFAFFF),
                border = Color(0xFFB7CCF0).copy(alpha = 0.22f),
                borderLight = Color(0xFFDBE7FF).copy(alpha = 0.28f),
                gridColor = Color.Transparent,
                cardRadius = 24.dp,
                controlRadius = 14.dp,
                isLiquid = true,
                isDark = true,
            )

        /** Liquid Glass 浅色。 */
        val LiquidLight =
            HomeTokens(
                bgApp = Color(0xFFEDF2F8),
                bgBar = Color(0xFFFFFFFF).copy(alpha = 0.76f),
                bgSurface = Color(0xFFFFFFFF).copy(alpha = 0.55f),
                bgCard = Color(0xFFFFFFFF).copy(alpha = 0.68f),
                bgInner = Color(0xFFF2F6FC).copy(alpha = 0.75f),
                bgInput = Color(0xFFF7FAFF).copy(alpha = 0.85f),
                bgDialog = Color(0xFFF6F9FE).copy(alpha = 0.96f),
                bgActive = Color(0xFFDCE8FC),
                bgTrack = Color(0xFFD2DDF0),
                textPrimary = Color(0xFF243149),
                textSecondary = Color(0xFF41506A),
                textTertiary = Color(0xFF667691),
                textOnAccent = Color(0xFFFFFFFF),
                accent = Color(0xFF2866DE),
                success = Color(0xFF217250),
                danger = Color(0xFFB42318),
                warning = Color(0xFF945111),
                purple = Color(0xFF6941C6),
                border = Color(0xFFFFFFFF).copy(alpha = 0.85f),
                borderLight = Color(0xFFFFFFFF).copy(alpha = 0.95f),
                gridColor = Color.Transparent,
                cardRadius = 24.dp,
                controlRadius = 14.dp,
                isLiquid = true,
                isDark = false,
            )

        /** 按深浅与主题风格选择对应令牌。 */
        fun of(dark: Boolean, liquid: Boolean): HomeTokens =
            when {
                liquid && dark -> LiquidDark
                liquid -> LiquidLight
                dark -> CyberDark
                else -> CyberLight
            }
    }
}

/** 当前主题令牌，默认使用 Cyberpunk 深色。 */
val LocalHomeTokens = staticCompositionLocalOf { HomeTokens.CyberDark }

/** 等宽字体：用于眉标、数字和状态标签，配合 tnum 保证数字等宽对齐。 */
val HomeMonoFont =
    FontFamily(
        Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
        Font(R.font.jetbrains_mono_bold, FontWeight.Bold),
    )

private fun monoStyle(
    size: Int,
    line: Int,
    weight: FontWeight,
    letter: Float = 0.4f,
) = TextStyle(
    fontFamily = HomeMonoFont,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = letter.sp,
    fontFeatureSettings = "tnum",
)

/** 全局排版层级：标签与数字使用等宽字体并开启 tnum。 */
val HomeTypography =
    Typography(
        headlineSmall =
            TextStyle(
                fontWeight = FontWeight.Bold,
                fontSize = 26.sp,
                lineHeight = 32.sp,
                letterSpacing = 0.sp,
            ),
        titleLarge =
            TextStyle(
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
                lineHeight = 28.sp,
            ),
        titleMedium =
            TextStyle(
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
                lineHeight = 24.sp,
            ),
        titleSmall =
            TextStyle(
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                lineHeight = 20.sp,
            ),
        bodyLarge =
            TextStyle(
                fontSize = 16.sp,
                lineHeight = 23.sp,
            ),
        bodyMedium =
            TextStyle(
                fontSize = 14.sp,
                lineHeight = 21.sp,
                fontFeatureSettings = "tnum",
            ),
        bodySmall =
            TextStyle(
                fontSize = 12.sp,
                lineHeight = 17.sp,
            ),
        labelLarge = monoStyle(14, 20, FontWeight.Bold, 0.4f),
        labelMedium = monoStyle(12, 16, FontWeight.Bold, 0.6f),
        labelSmall = monoStyle(11, 14, FontWeight.Normal, 0.8f),
    )

/** 将语义令牌映射为 Material 3 配色，保证既有组件与页面无需改动即可跟随主题。 */
private fun HomeTokens.toColorScheme(): ColorScheme {
    val base =
        if (isDark) {
            darkColorScheme(
                primary = accent,
                onPrimary = textOnAccent,
                primaryContainer = bgActive,
                onPrimaryContainer = textPrimary,
                inversePrimary = accent,
                secondary = purple,
                onSecondary = textOnAccent,
                secondaryContainer = bgActive,
                onSecondaryContainer = textPrimary,
                tertiary = warning,
                onTertiary = textOnAccent,
                tertiaryContainer = bgActive,
                onTertiaryContainer = textPrimary,
                background = bgApp,
                onBackground = textPrimary,
                surface = bgCard,
                onSurface = textPrimary,
                surfaceVariant = bgInner,
                onSurfaceVariant = textSecondary,
                surfaceTint = Color.Transparent,
                inverseSurface = textPrimary,
                inverseOnSurface = bgApp,
                error = danger,
                onError = textOnAccent,
                errorContainer = bgActive,
                onErrorContainer = danger,
                outline = border,
                outlineVariant = borderLight,
                scrim = Color.Black,
                surfaceBright = bgCard,
                surfaceDim = bgSurface,
                surfaceContainer = bgSurface,
                surfaceContainerHigh = bgCard,
                surfaceContainerHighest = bgCard,
                surfaceContainerLow = bgInner,
                surfaceContainerLowest = bgInput,
            )
        } else {
            lightColorScheme(
                primary = accent,
                onPrimary = textOnAccent,
                primaryContainer = bgActive,
                onPrimaryContainer = textPrimary,
                inversePrimary = accent,
                secondary = purple,
                onSecondary = textOnAccent,
                secondaryContainer = bgActive,
                onSecondaryContainer = textPrimary,
                tertiary = warning,
                onTertiary = textOnAccent,
                tertiaryContainer = bgActive,
                onTertiaryContainer = textPrimary,
                background = bgApp,
                onBackground = textPrimary,
                surface = bgCard,
                onSurface = textPrimary,
                surfaceVariant = bgInner,
                onSurfaceVariant = textSecondary,
                surfaceTint = Color.Transparent,
                inverseSurface = textPrimary,
                inverseOnSurface = bgApp,
                error = danger,
                onError = textOnAccent,
                errorContainer = bgActive,
                onErrorContainer = danger,
                outline = border,
                outlineVariant = borderLight,
                scrim = Color.Black,
                surfaceBright = bgCard,
                surfaceDim = bgSurface,
                surfaceContainer = bgSurface,
                surfaceContainerHigh = bgCard,
                surfaceContainerHighest = bgCard,
                surfaceContainerLow = bgInner,
                surfaceContainerLowest = bgInput,
            )
        }
    return base
}

/** 几何规则：Cyberpunk 全直角，Liquid Glass 采用 10/14/24/28dp 圆角。 */
private fun homeShapes(liquid: Boolean): Shapes =
    Shapes(
        extraSmall = RoundedCornerShape(if (liquid) 10.dp else 0.dp),
        small = RoundedCornerShape(if (liquid) 10.dp else 0.dp),
        medium = RoundedCornerShape(if (liquid) 14.dp else 0.dp),
        large = RoundedCornerShape(if (liquid) 24.dp else 0.dp),
        extraLarge = RoundedCornerShape(if (liquid) 28.dp else 0.dp),
    )

/** 设计系统入口对象，提供令牌与配色快捷访问。 */
object HomeTheme {
    val tokens: HomeTokens
        @Composable @ReadOnlyComposable get() = LocalHomeTokens.current

    val colors: ColorScheme
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme

    val typography: Typography
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography
}

/**
 * 全局双主题入口：根据深浅与风格选择令牌，并同步注入 Material 3 配色、圆角与排版。
 */
@Composable
fun HomeTheme(dark: Boolean, liquid: Boolean, content: @Composable () -> Unit) {
    val tokens = remember(dark, liquid) { HomeTokens.of(dark, liquid) }
    val colors = remember(tokens) { tokens.toColorScheme() }
    val shapes = remember(liquid) { homeShapes(liquid) }
    CompositionLocalProvider(LocalHomeTokens provides tokens) {
        MaterialTheme(
            colorScheme = colors,
            typography = HomeTypography,
            shapes = shapes,
            content = content,
        )
    }
}
