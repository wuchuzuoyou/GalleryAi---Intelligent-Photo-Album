package com.galleryai.composition.ui.lut

import androidx.compose.ui.graphics.Color
import com.galleryai.composition.engine.lut.LutProfile

/**
 * LUT 词条色调条的共享取色(裁剪页 chips 与查看器面板同源,观感一致):
 * 由画像的暖偏/饱和度折算的分段示意色(暖→冷),非精确预览。
 */
fun lutProbeColor(profile: LutProfile, i: Int, segments: Int = 6): Color {
    val base = 0.30f + (0.55f / segments) * i
    val warm = profile.warmthShift.coerceIn(-0.3f, 0.3f)
    val r = (base + warm).coerceIn(0.15f, 0.9f)
    val b = (base - warm).coerceIn(0.15f, 0.9f)
    val g = (base * (1f + profile.saturationGain * 0.15f)).coerceIn(0.15f, 0.9f)
    return Color(r, g, b)
}
