package com.galleryai.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 间距标尺(4dp 网格)。
 */
object Space {
    /** 4dp:图标与文字之间、紧贴元素之间 */
    val xs: Dp = 4.dp

    /** 8dp:同一组内的行间距 */
    val s: Dp = 8.dp

    /** 12dp:控件内部左右留白 */
    val m: Dp = 12.dp

    /** 16dp:页面左右版心、卡片内边距 */
    val l: Dp = 16.dp

    /** 20dp:卡片内边距(大) */
    val xl: Dp = 20.dp

    /** 24dp:分组之间 */
    val xxl: Dp = 24.dp

    /** 32dp:区块之间、空态正文左右收窄 */
    val section: Dp = 32.dp
}

/**
 * 圆角标尺(Apple HIG 同心圆角层级)。
 * 嵌套规则:`inner = outer - padding`,不低于 4dp。
 */
object Radius {
    /** 4dp:缩略图微圆角 */
    val micro: Dp = 4.dp

    /** 10dp:按钮、输入框、图标徽章 */
    val control: Dp = 10.dp

    /** 14dp:列表卡片、分组行 */
    val row: Dp = 14.dp

    /** 18dp:相册与内容卡片 */
    val card: Dp = 18.dp

    /** 24dp:面板、弹层 */
    val panel: Dp = 24.dp

    /** 视觉内圆:外圆减内边距,最低 4dp。 */
    fun inner(outer: Dp, padding: Dp): Dp = (outer - padding).coerceAtLeast(4.dp)
}

/**
 * 图标尺寸:两档规范。
 */
object Glyph {
    /** 18dp:与文字同行的内联图标 */
    val inline: Dp = 18.dp

    /** 24dp:可点击的动作图标(触摸区 ≥44dp) */
    val action: Dp = 24.dp
}

/**
 * Apple HIG 语义调色板(支持 Light / Dark / Darkroom Elevated 层级)。
 */
@Immutable
data class AppleColorPalette(
    val isDark: Boolean,
    val background: Color,
    val groupedBackground: Color,
    val secondaryGrouped: Color,
    val tertiaryGrouped: Color,
    val fill: Color,
    val secondaryFill: Color,
    val label: Color,
    val secondaryLabel: Color,
    val tertiaryLabel: Color,
    val quaternaryLabel: Color,
    val separator: Color,
    val opaqueSeparator: Color,
    val blue: Color,
    val indigo: Color,
    val teal: Color,
    val green: Color,
    val orange: Color,
    val amber: Color,
    val red: Color,
    val pink: Color,
    val purple: Color,
    val glassTint: Color,
    val glassBorderTop: Color,
    val glassBorderBottom: Color,
)

val LightApplePalette = AppleColorPalette(
    isDark = false,
    background = Color(0xFFFFFFFF),
    groupedBackground = Color(0xFFF2F2F7),
    secondaryGrouped = Color(0xFFFFFFFF),
    tertiaryGrouped = Color(0xFFE5E5EA),
    fill = Color(0x1F787880),
    secondaryFill = Color(0x14787880),
    label = Color(0xFF000000),
    secondaryLabel = Color(0x993C3C43),
    tertiaryLabel = Color(0x5C3C3C43),
    quaternaryLabel = Color(0x2E3C3C43),
    separator = Color(0x2E3C3C43),
    opaqueSeparator = Color(0xFFC6C6C8),
    blue = Color(0xFF007AFF),
    indigo = Color(0xFF5856D6),
    teal = Color(0xFF30B0C7),
    green = Color(0xFF34C759),
    orange = Color(0xFFFF9500),
    amber = Color(0xFFFFCC00),
    red = Color(0xFFFF3B30),
    pink = Color(0xFFFF2D55),
    purple = Color(0xFFAF52DE),
    glassTint = Color(0xCCF9F9FB),
    glassBorderTop = Color(0xB3FFFFFF),
    glassBorderBottom = Color(0x1F000000),
)

val DarkApplePalette = AppleColorPalette(
    isDark = true,
    background = Color(0xFF000000),
    groupedBackground = Color(0xFF000000),
    secondaryGrouped = Color(0xFF1C1C1E),
    tertiaryGrouped = Color(0xFF2C2C2E),
    fill = Color(0x52787880),
    secondaryFill = Color(0x3D787880),
    label = Color(0xFFFFFFFF),
    secondaryLabel = Color(0x99EBEBF5),
    tertiaryLabel = Color(0x5CEBEBF5),
    quaternaryLabel = Color(0x2EEBEBF5),
    separator = Color(0x99545458),
    opaqueSeparator = Color(0xFF38383A),
    blue = Color(0xFF0A84FF),
    indigo = Color(0xFF5E5CE6),
    teal = Color(0xFF40CBE0),
    green = Color(0xFF30D158),
    orange = Color(0xFFFF9F0A),
    amber = Color(0xFFFFD60A),
    red = Color(0xFFFF453A),
    pink = Color(0xFFFF375F),
    purple = Color(0xFFBF5AF2),
    glassTint = Color(0xCC1E1E22),
    glassBorderTop = Color(0x47FFFFFF),
    glassBorderBottom = Color(0x33FFFFFF),
)

val LocalAppleColors = staticCompositionLocalOf { LightApplePalette }

/**
 * 动态墨色阶(自动响应 Light / Dark Mode,同时保持对既有调用方完全兼容)。
 */
object Ink {
    val primary: Color
        @Composable @ReadOnlyComposable get() = LocalAppleColors.current.label

    val secondary: Color
        @Composable @ReadOnlyComposable get() = LocalAppleColors.current.secondaryLabel

    val muted: Color
        @Composable @ReadOnlyComposable get() = LocalAppleColors.current.tertiaryLabel

    val onDark: Color = Color(0xFFFFFFFF)
}
