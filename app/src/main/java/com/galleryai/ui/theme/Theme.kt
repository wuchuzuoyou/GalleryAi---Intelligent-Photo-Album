package com.galleryai.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.theme.MiuixTheme

val Purple80 = Color(0xFFD0BCFF)
val PurpleGrey80 = Color(0xFFCCC2DC)
val Pink80 = Color(0xFFEFB8C8)

val Purple40 = Color(0xFF6650a4)
val PurpleGrey40 = Color(0xFF625b71)
val Pink40 = Color(0xFF7D5260)

val ScoreGreen = Color(0xFF34C759)
val ScoreYellow = Color(0xFFFFCC00)
val ScoreRed = Color(0xFFFF3B30)
val GuideAmber = Color(0xFFFF9F0A)
val GuideWhite = Color(0xFFFFFFFF)

/**
 * Apple HIG 字体字阶（保留 `titleSmall = 14/20` 以保证照片主页快滚条几何一致）。
 * 采用更紧凑的标题字距（-0.4sp）与清晰字重差（Bold/SemiBold/Medium/Regular），
 * 对齐 iOS Large Title (34sp) / Title (22sp/17sp) / Body (15sp) / Footnote (13sp) / Caption (12sp/11sp)。
 */
private val GalleryTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal, letterSpacing = (-0.15).sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal, letterSpacing = (-0.1).sp,
    ),
    bodySmall = TextStyle(
        fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium,
    ),
)

private val AppleLightScheme = lightColorScheme(
    background = LightApplePalette.background,
    onBackground = LightApplePalette.label,
    primary = LightApplePalette.blue,
    onPrimary = Color.White,
    primaryContainer = Color(0x1F007AFF),
    onPrimaryContainer = LightApplePalette.blue,
    secondary = LightApplePalette.indigo,
    onSecondary = Color.White,
    secondaryContainer = Color(0x1A5856D6),
    onSecondaryContainer = LightApplePalette.indigo,
    tertiary = LightApplePalette.orange,
    tertiaryContainer = Color(0x1AFF9500),
    onTertiaryContainer = Color(0xFFB25000),
    error = LightApplePalette.red,
    onError = Color.White,
    surface = LightApplePalette.background,
    onSurface = LightApplePalette.label,
    surfaceVariant = LightApplePalette.groupedBackground,
    onSurfaceVariant = LightApplePalette.secondaryLabel,
    surfaceContainer = LightApplePalette.groupedBackground,
    surfaceContainerLow = LightApplePalette.secondaryGrouped,
    surfaceContainerHigh = LightApplePalette.tertiaryGrouped,
    outline = LightApplePalette.separator,
    outlineVariant = LightApplePalette.quaternaryLabel,
)

private val AppleDarkScheme = darkColorScheme(
    background = DarkApplePalette.background,
    onBackground = DarkApplePalette.label,
    primary = DarkApplePalette.blue,
    onPrimary = Color.White,
    primaryContainer = Color(0x2E0A84FF),
    onPrimaryContainer = DarkApplePalette.blue,
    secondary = DarkApplePalette.indigo,
    onSecondary = Color.White,
    secondaryContainer = Color(0x295E5CE6),
    onSecondaryContainer = DarkApplePalette.indigo,
    tertiary = DarkApplePalette.orange,
    tertiaryContainer = Color(0x29FF9F0A),
    onTertiaryContainer = DarkApplePalette.orange,
    error = DarkApplePalette.red,
    onError = Color.White,
    surface = DarkApplePalette.background,
    onSurface = DarkApplePalette.label,
    surfaceVariant = DarkApplePalette.secondaryGrouped,
    onSurfaceVariant = DarkApplePalette.secondaryLabel,
    surfaceContainer = DarkApplePalette.secondaryGrouped,
    surfaceContainerLow = DarkApplePalette.secondaryGrouped,
    surfaceContainerHigh = DarkApplePalette.tertiaryGrouped,
    outline = DarkApplePalette.separator,
    outlineVariant = DarkApplePalette.quaternaryLabel,
)

/**
 * 便捷访问 Apple 语义色板（Light / Dark 自动适配）。
 */
object AppleTheme {
    val colors: AppleColorPalette
        @Composable @ReadOnlyComposable get() = LocalAppleColors.current
}

/**
 * Apple HIG 主题容器：外层保留 MiuixTheme 控制器以衔接系统深浅色切换，
 * 内部将 MaterialTheme.colorScheme 与 [LocalAppleColors] 全面映射为 Apple iOS/Photos 语义体系。
 */
@Composable
fun GalleryAiTheme(content: @Composable () -> Unit) {
    val miuix = MiuixTheme.colorScheme
    val dark = miuix.background.luminance() < 0.5f
    val applePalette = if (dark) DarkApplePalette else LightApplePalette

    CompositionLocalProvider(LocalAppleColors provides applePalette) {
        MaterialTheme(
            colorScheme = if (dark) AppleDarkScheme else AppleLightScheme,
            typography = GalleryTypography,
            content = content,
        )
    }
}
