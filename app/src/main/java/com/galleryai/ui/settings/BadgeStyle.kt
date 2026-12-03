package com.galleryai.ui.settings

import android.content.Context
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 列表态角标的三级分类（与数据层 RawKind + LeicaMoment 一一对应）。 */
enum class BadgeTier { RAW, ULTRA, LEICA }

/**
 * `U·RAW` 中间那个点的画法。
 * - [FONT]：整串 `U·RAW` 用一个 Text 画，点来自字体自带的 `·`（vc180 及更早的做法）。
 *   两侧空白由字形的 side bearing 决定，实测约 4dp，读起来偏松散。
 * - [AMBER] / [WHITE]：`U` / 圆点 / `RAW` 三段拼装，点是真正的 2dp 圆形，
 *   间距可控（1.8dp），这是"消除断裂感"的关键。
 */
enum class DotMode { FONT, AMBER, WHITE }

/**
 * 查看器顶栏（大图态）的排法。
 * - [FOLLOW]：跟随样式 —— 20dp 基准按 20/14 的比例整体放大，UltraRAW 也走单行 `U·RAW`。
 * - [LEGACY_V180]：vc180 原样 —— RAW 20dp / 11sp 单行；UltraRAW 26dp / 9sp **两行**
 *   `ULTRA` + `RAW`。两者框高不一致是当时的刻意设计（两行需要更高框），不是笔误。
 */
enum class LargeMode { FOLLOW, LEGACY_V180 }

const val PRESET_FIRMWARE = "firmware"
const val PRESET_CLASSIC = "classic"
const val PRESET_CUSTOM = "custom"

/**
 * 角标样式（列表态三级共用一套几何）。
 *
 * 2026-11-08 vc181：把角标从"写死的一版"改成"可搭配的样式对象"。
 * 2026-11-09 vc182：**默认档改为 [CLASSIC]**（= vc180 旧观感）。新方案退居第二档，
 * 想用新方案的自己到设置里点一下；老用户不需要重新适应角标。
 *
 * 三档预设：
 * - [CLASSIC]（默认）：vc180 原样 —— 1.26dp 圆头框 / 100% 白 / 透明底 / 软阴影 /
 *   字体自带中点 / 无红点。
 * - [FIRMWARE]：固件微雕 —— 1.15dp 平头细框 / 60~70% 白 / 24% 微暗柔光舱 /
 *   四角取景框 / 琥珀金中点 / 徕卡红点 / 框线内收 1.6dp。
 * - [CUSTOM]：用户自己搭配出来的组合。
 *
 * 尺寸不开放：三级统一 14dp 高 / 9sp 字。**任何一级高一点或小一点，
 * 同屏混排时一眼就能看出来**，这是硬约束（不是可选项）。
 */
data class BadgeStyle(
    val preset: String = PRESET_FIRMWARE,
    /** RAW（普通 DNG）是否画完整四角；false = 理论上的"对角双折" */
    val fourCorners: Boolean = true,
    /** 框线线宽（dp，按 14dp 基准；大图态按比例放大） */
    val strokeDp: Float = 1.15f,
    /** 端点：false = Butt 平切（相机蚀刻感），true = Round 圆头（旧观感） */
    val capRound: Boolean = false,
    /** U·RAW / LEICA 的框线白度 */
    val frameAlpha: Float = 0.70f,
    /** RAW 的框线白度（比另两级更淡一档，用来体现"基础档"） */
    val rawFrameAlpha: Float = 0.60f,
    /** 框线拐角外圆角 */
    val cornerRadiusDp: Float = 1.5f,
    /** 框线相对外框的内收量；0 = 贴边（旧行为，半线宽会溢出） */
    val insetDp: Float = 1.6f,
    /** 四角折线臂长（水平 / 垂直）；0 = 按高度 0.30 比例 */
    val armHDp: Float = 4.0f,
    val armVDp: Float = 3.5f,
    /** 文字左右内边距基准（光学修正在此基础上 ±0.5dp） */
    val padDp: Float = 5.0f,
    /** 是否启用首尾字母的光学内边距补偿（RAW 右收 1dp、LEICA 左收 0.5dp） */
    val optical: Boolean = true,
    /** 框内微暗柔光舱不透明度；0 = 透明 */
    val scrimAlpha: Float = 0.24f,
    val scrimRadiusDp: Float = 3.0f,
    /** 是否画文字 / 框线的软阴影（经典档才有；有新暗舱时不需要） */
    val shadow: Boolean = false,
    /** 照片上的文字不透明度（经典档 1.0 = 纯白；新方案 0.95 略收，配合半透明框线） */
    val textAlpha: Float = 0.95f,
    /** 查看器顶栏（大图态）排法，见 [LargeMode]。 */
    val largeMode: LargeMode = LargeMode.FOLLOW,
    val dot: DotMode = DotMode.AMBER,
    val redDot: Boolean = true,
    /** LEICA 字距（德系铭牌感；经典档是 0.3sp） */
    val leicaTrackingSp: Float = 0.9f,
    /** RAW 三字母字距（0.5sp 避免 A-W 之间出现斜向空洞；经典档 0.3sp） */
    val rawTrackingSp: Float = 0.5f,
) {
    /** 该档的框线白度。 */
    fun frameAlphaFor(tier: BadgeTier): Float =
        if (tier == BadgeTier.RAW) rawFrameAlpha else frameAlpha

    /**
     * 该档的左右内边距。启用光学补偿时：
     * - RAW：右侧再收 1dp（`W` 右下斜边悬空，视觉轻，右留白要小于左）；
     * - LEICA：左侧收 0.5dp（`L` 右上大面积留白，视觉重心偏右）。
     * 这两条是文档里最有价值、也最容易被忽略的细节。
     */
    fun paddings(tier: BadgeTier): Pair<Float, Float> = when {
        !optical -> padDp to padDp
        tier == BadgeTier.RAW -> (padDp - 0.5f) to (padDp - 1.0f)
        tier == BadgeTier.ULTRA -> padDp to padDp
        else -> (padDp - 0.5f) to padDp
    }

    companion object {
        /** 三级共用：高度 / 字号。改动这两项等于改"家族尺寸"，不要按档位区分。 */
        const val HEIGHT_DP = 14f
        const val TEXT_SP = 9f

        /** 固件微雕（第二档；vc181 曾作默认）。 */
        val FIRMWARE = BadgeStyle()

        /** vc180 原样（默认）：透明底 + 白框 + 软阴影，逐项对齐当时的常量。 */
        val CLASSIC = BadgeStyle(
            preset = PRESET_CLASSIC,
            fourCorners = true,
            strokeDp = 1.26f,
            capRound = true,
            frameAlpha = 1f,
            rawFrameAlpha = 1f,
            cornerRadiusDp = 0f,
            insetDp = 0f,
            armHDp = 4.2f,
            armVDp = 4.2f,
            padDp = 2.8f,
            optical = false,
            scrimAlpha = 0f,
            scrimRadiusDp = 0f,
            shadow = true,
            textAlpha = 1f,
            largeMode = LargeMode.LEGACY_V180,
            dot = DotMode.FONT,
            redDot = false,
            leicaTrackingSp = 0.3f,
            rawTrackingSp = 0.3f,
        )

        fun ofPreset(id: String): BadgeStyle = when (id) {
            PRESET_FIRMWARE -> FIRMWARE
            else -> CLASSIC
        }
    }
}

/**
 * 角标样式落到 `ui_prefs`（与 [BottomBarPrefs] 同一个 SharedPreferences）。
 * 逐键存而不是存 JSON：真机上可以直接 `su -c cat` 读，出问题能当场对齐。
 */
object BadgePrefs {
    private const val PREF = "ui_prefs"
    private const val K_STYLE_VER = "badge_style_ver"
    private const val K_PRESET = "badge_preset"
    private const val K_FOUR = "badge_four_corners"
    private const val K_STROKE = "badge_stroke_dp"
    private const val K_CAP_ROUND = "badge_cap_round"
    private const val K_FRAME_ALPHA = "badge_frame_alpha"
    private const val K_RAW_ALPHA = "badge_raw_frame_alpha"
    private const val K_RADIUS = "badge_corner_radius"
    private const val K_INSET = "badge_frame_inset"
    private const val K_ARM_H = "badge_arm_h"
    private const val K_ARM_V = "badge_arm_v"
    private const val K_PAD = "badge_pad_dp"
    private const val K_OPTICAL = "badge_optical"
    private const val K_SCRIM = "badge_scrim_alpha"
    private const val K_SCRIM_R = "badge_scrim_radius"
    private const val K_SHADOW = "badge_shadow"
    private const val K_TEXT_ALPHA = "badge_text_alpha"
    private const val K_LARGE_MODE = "badge_large_mode"
    private const val K_DOT = "badge_dot_mode"
    private const val K_RED_DOT = "badge_leica_red_dot"
    private const val K_TRACKING = "badge_leica_tracking"
    private const val K_RAW_TRACKING = "badge_raw_tracking"

    private fun sp(context: Context) =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /**
     * prefs 结构版本。**2 = vc182 起默认档改为「经典（vc180）」**。
     *
     * 为什么要版本号：vc181 的实验包已经把 `badge_preset=firmware` 及一整套新方案参数
     * 写进了 `ui_prefs`。只改代码里的默认值，对"已经装过 vc181"的人完全无效 ——
     * 读到的仍是存进去的固件微雕。所以这里做一次性复位：遇到旧版本整体写回 [BadgeStyle.CLASSIC]。
     * 用户之后自己在设置里改的任何值都不会再被覆盖（版本号已经写成 2）。
     */
    private const val STYLE_VER = 2

    fun style(context: Context): BadgeStyle {
        val p = sp(context)
        if (p.getInt(K_STYLE_VER, 0) < STYLE_VER) {
            save(context, BadgeStyle.CLASSIC)
            return BadgeStyle.CLASSIC
        }
        val d = BadgeStyle.CLASSIC
        return BadgeStyle(
            preset = p.getString(K_PRESET, null) ?: d.preset,
            fourCorners = p.getBoolean(K_FOUR, d.fourCorners),
            strokeDp = p.getFloat(K_STROKE, d.strokeDp).coerceIn(0.6f, 2.4f),
            capRound = p.getBoolean(K_CAP_ROUND, d.capRound),
            frameAlpha = p.getFloat(K_FRAME_ALPHA, d.frameAlpha).coerceIn(0.2f, 1f),
            rawFrameAlpha = p.getFloat(K_RAW_ALPHA, d.rawFrameAlpha).coerceIn(0.2f, 1f),
            cornerRadiusDp = p.getFloat(K_RADIUS, d.cornerRadiusDp).coerceIn(0f, 4f),
            insetDp = p.getFloat(K_INSET, d.insetDp).coerceIn(0f, 4f),
            armHDp = p.getFloat(K_ARM_H, d.armHDp).coerceIn(2f, 8f),
            armVDp = p.getFloat(K_ARM_V, d.armVDp).coerceIn(2f, 8f),
            padDp = p.getFloat(K_PAD, d.padDp).coerceIn(1.5f, 8f),
            optical = p.getBoolean(K_OPTICAL, d.optical),
            scrimAlpha = p.getFloat(K_SCRIM, d.scrimAlpha).coerceIn(0f, 0.6f),
            scrimRadiusDp = p.getFloat(K_SCRIM_R, d.scrimRadiusDp).coerceIn(0f, 8f),
            shadow = p.getBoolean(K_SHADOW, d.shadow),
            textAlpha = p.getFloat(K_TEXT_ALPHA, d.textAlpha).coerceIn(0.5f, 1f),
            largeMode = runCatching {
                LargeMode.valueOf(p.getString(K_LARGE_MODE, d.largeMode.name) ?: d.largeMode.name)
            }.getOrDefault(d.largeMode),
            dot = runCatching {
                DotMode.valueOf(p.getString(K_DOT, d.dot.name) ?: d.dot.name)
            }.getOrDefault(d.dot),
            redDot = p.getBoolean(K_RED_DOT, d.redDot),
            leicaTrackingSp = p.getFloat(K_TRACKING, d.leicaTrackingSp).coerceIn(0f, 2f),
            rawTrackingSp = p.getFloat(K_RAW_TRACKING, d.rawTrackingSp).coerceIn(0f, 2f),
        )
    }

    fun save(context: Context, v: BadgeStyle) {
        sp(context).edit()
            .putInt(K_STYLE_VER, STYLE_VER)
            .putString(K_PRESET, v.preset)
            .putBoolean(K_FOUR, v.fourCorners)
            .putFloat(K_STROKE, v.strokeDp)
            .putBoolean(K_CAP_ROUND, v.capRound)
            .putFloat(K_FRAME_ALPHA, v.frameAlpha)
            .putFloat(K_RAW_ALPHA, v.rawFrameAlpha)
            .putFloat(K_RADIUS, v.cornerRadiusDp)
            .putFloat(K_INSET, v.insetDp)
            .putFloat(K_ARM_H, v.armHDp)
            .putFloat(K_ARM_V, v.armVDp)
            .putFloat(K_PAD, v.padDp)
            .putBoolean(K_OPTICAL, v.optical)
            .putFloat(K_SCRIM, v.scrimAlpha)
            .putFloat(K_SCRIM_R, v.scrimRadiusDp)
            .putBoolean(K_SHADOW, v.shadow)
            .putFloat(K_TEXT_ALPHA, v.textAlpha)
            .putString(K_LARGE_MODE, v.largeMode.name)
            .putString(K_DOT, v.dot.name)
            .putBoolean(K_RED_DOT, v.redDot)
            .putFloat(K_TRACKING, v.leicaTrackingSp)
            .putFloat(K_RAW_TRACKING, v.rawTrackingSp)
            .apply()
    }
}

/**
 * 当前生效的角标样式。**只在 AppNavHost 提供一次**，网格与查看器通过它读取 ——
 * 若经参数逐层下传，MediaThumbnail 已经有 15 个入参了，再加一个会一路改到 PhotosScreen。
 */
val LocalBadgeStyle = compositionLocalOf { BadgeStyle.CLASSIC }
