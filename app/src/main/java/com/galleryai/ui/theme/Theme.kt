package com.galleryai.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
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

val ScoreGreen = Color(0xFF4CAF50)
val ScoreYellow = Color(0xFFFFC107)
val ScoreRed = Color(0xFFF44336)
val GuideAmber = Color(0xFFFFB700)
val GuideWhite = Color(0xFFFFFFFF)

private val DarkScheme = darkColorScheme()
private val LightScheme = lightColorScheme()

/**
 * 字阶(unslop pass 5):一套小档位 + 两档字重。
 *
 * 原状是各屏幕各写 `fontSize = 10/11/11.5/12/12.5/13/14.sp`,层级靠"更小一号"表达,
 * 于是正文普遍 12sp 偏小、同一屏里出现六种字号。现在收敛为:
 * 正文 13、次级 14、标题 16/20、大标题 32,字重只用 400 / 500(600 留给少量强调)。
 *
 * 层级由**字号 + 颜色**表达,不靠 700 粗体硬压。`titleSmall` 保持 14/20 不动:
 * 主页日期头按 32dp 固定高度算过几何,改它会破 `computeChunkHeightsPx` 的快滚条对位。
 */
private val GalleryTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.Normal,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.Medium,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium,
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal,
    ),
    // 正文最小一档:12 → 13,行高同步放宽,12sp 只留给真正的注释级文字
    bodySmall = TextStyle(
        fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium,
    ),
    // 标签不再用 500 加粗抢层级,交给颜色
    labelSmall = TextStyle(
        fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Normal,
    ),
)

/**
 * 主题桥:外层是 MiuixTheme(HyperOS 配色/水波纹/过滚动),
 * 这里把 miuix 的配色映射进 material3 ColorScheme,
 * 让所有沿用 MaterialTheme.colorScheme 取色的现有界面统一跟随 HyperOS 配色。
 */
@Composable
fun GalleryAiTheme(content: @Composable () -> Unit) {
    val miuix = MiuixTheme.colorScheme
    val dark = miuix.background.luminance() < 0.5f

    fun map(scheme: androidx.compose.material3.ColorScheme) = scheme.copy(
        background = miuix.background,
        onBackground = miuix.onBackground,
        primary = miuix.primary,
        onPrimary = miuix.onPrimary,
        primaryContainer = miuix.primaryContainer,
        onPrimaryContainer = miuix.onPrimaryContainer,
        secondary = miuix.secondary,
        onSecondary = miuix.onSecondary,
        secondaryContainer = miuix.secondaryContainer,
        onSecondaryContainer = miuix.onSecondaryContainer,
        error = miuix.error,
        onError = miuix.onError,
        surface = miuix.surface,
        onSurface = miuix.onSurface,
        surfaceVariant = miuix.surfaceVariant,
        onSurfaceVariant = miuix.onBackgroundVariant,
    )

    MaterialTheme(
        colorScheme = if (dark) map(DarkScheme) else map(LightScheme),
        typography = GalleryTypography,
        content = content,
    )
}
