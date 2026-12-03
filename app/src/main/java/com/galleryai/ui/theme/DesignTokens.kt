package com.galleryai.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 间距标尺(4dp 网格)。
 *
 * unslop pass 1 的落地:界面上不再出现 13 / 18 / 22 这类"那天随手打的值",
 * 一律就近落到标尺上。2dp 只留给小控件内部的微调(格间距、胶囊补偿)。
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
 * 圆角标尺:按元素体量取,不按心情取。
 *
 * 嵌套规则:`inner = outer - padding`,不低于 4dp。
 * 例:16dp 卡片、内边距 8dp → 内部控件用 8dp,视觉上两段圆角同心。
 */
object Radius {
    /** 4dp:缩略图微圆角(比这更小读不出圆,更大就成卡片) */
    val micro: Dp = 4.dp

    /** 10dp:按钮、输入框、列表行 */
    val control: Dp = 10.dp

    /** 12dp:小卡片、选中药丸、分段控件 */
    val row: Dp = 12.dp

    /** 16dp:卡片 */
    val card: Dp = 16.dp

    /** 20dp:面板、弹层 */
    val panel: Dp = 20.dp

    /** 视觉内圆:外圆减内边距,最低 4dp。 */
    fun inner(outer: Dp, padding: Dp): Dp = (outer - padding).coerceAtLeast(4.dp)
}

/**
 * 图标尺寸:全应用只有两档。
 *
 * 图标跟随文字颜色(primary / secondary / muted),不单独上色;
 * 同一行里图标占位宽度一致,标签才能对齐。
 */
object Glyph {
    /** 18dp:与文字同行的内联图标 */
    val inline: Dp = 18.dp

    /** 24dp:可点击的动作图标(触摸区 48dp 不变) */
    val action: Dp = 24.dp
}

/**
 * 墨色三阶(纯白极简体系的文字/图标专用色,2026-11-08 照片主页重构)。
 *
 * 为什么不复用 colorScheme.onSurface:本应用的 colorScheme 来自 miuix,
 * onSurface 与 surfaceVariant 在纯白页上只差几级,做"主/次/注"三档层次时
 * 拉不开;而且底栏是玻璃材质(下方是照片的本色),需要一个**与背景无关**的
 * 固定墨色才不会在暗部照片上糊掉。
 *
 * 三档只用于"文字与图标",不用于大面积底色(底色一律走主题 surface/background)。
 */
object Ink {
    /** 主文字:深炭黑(日期、选中项文字) */
    val primary: Color = Color(0xFF111827)

    /** 次文字:中深灰(未选中图标与文字) */
    val secondary: Color = Color(0xFF4B5563)

    /** 附注:浅灰(张数、单位) */
    val muted: Color = Color(0xFF9CA3AF)

    /** 反白(在深色药丸/角标上) */
    val onDark: Color = Color(0xFFFFFFFF)
}
