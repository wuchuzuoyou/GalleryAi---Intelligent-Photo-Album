package com.galleryai.composition.engine.lut

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * LUT 应用的**唯一口径实现**。GPU（AGSL）与 CPU（导出）两条路径都必须复现这里的语义。
 *
 * 口径（与 tools/lut/lut_reference.py 等价）：
 *  - 像素是**非线性 sRGB 编码值**。采样前必须先归一到 sRGB（Display P3 源要先转，
 *    否则会偏色）；采样后按 sRGB 写回。
 *  - 强度混合在同一 sRGB 域做线性插值：`out = lerp(src, lut(src), t)`。
 *  - **t = 0 必须逐像素等于输入**——这是最便宜也最有效的正确性断言，见单测。
 *
 * 为什么强度混合不做在线性域：LUT 的作者是在 gamma 编码值上设计的，在线性域插值
 * 会让中间调的混合结果偏离两端，看起来"灰一下"。业界普遍口径也是保持编码域。
 */
object LutApply {

    /** Display P3 D65 → sRGB D65(传递函数相同,纯色域基变换)。行主序 9 元素。 */
    val P3_TO_SRGB = floatArrayOf(
        1.2249402f, -0.2249402f, 0f,
        -0.0420569f, 1.0420571f, 0f,
        -0.0196376f, -0.0786360f, 1.0982735f,
    )

    /** sRGB D65 → Display P3 D65(P3_TO_SRGB 的逆)。 */
    val SRGB_TO_P3 = floatArrayOf(
        0.8224621f, 0.1775380f, 0f,
        0.0331941f, 0.9668058f, 0f,
        0.0170827f, 0.0723974f, 0.9105199f,
    )

    /**
     * 就地对 ARGB_8888 像素套 LUT。alpha 原样保留。
     * [strength] ≤ 0 时直接返回（不做任何写入），保证 t=0 的位级一致性。
     * [count] 只处理前 count 个像素（分条带应用时末条带不足 256 行用）。
     */
    fun applyArgbInPlace(pixels: IntArray, lut: Lut3D, strength: Float, count: Int = pixels.size) {
        if (strength <= 0f) return
        val t = if (strength > 1f) 1f else strength
        val n = minOf(count, pixels.size)
        val src = FloatArray(3)
        val dst = FloatArray(3)
        for (i in 0 until n) {
            val p = pixels[i]
            val a = p ushr 24
            if (a == 0) continue
            val r = ((p shr 16) and 0xFF) * INV255
            val g = ((p shr 8) and 0xFF) * INV255
            val b = (p and 0xFF) * INV255
            src[0] = r; src[1] = g; src[2] = b
            lut.sample(src, dst)
            val nr = if (t >= 1f) dst[0] else r + (dst[0] - r) * t
            val ng = if (t >= 1f) dst[1] else g + (dst[1] - g) * t
            val nb = if (t >= 1f) dst[2] else b + (dst[2] - b) * t
            pixels[i] = (a shl 24) or
                (to255(nr) shl 16) or (to255(ng) shl 8) or to255(nb)
        }
    }

    /** 就地对 0..1 的 RGB 浮点数组套 LUT（count 个像素）。 */
    fun applyRgbInPlace(rgb: FloatArray, count: Int, lut: Lut3D, strength: Float) {
        if (strength <= 0f) return
        val t = if (strength > 1f) 1f else strength
        val src = FloatArray(3)
        val dst = FloatArray(3)
        for (i in 0 until count) {
            val o = i * 3
            val r = rgb[o]; val g = rgb[o + 1]; val b = rgb[o + 2]
            src[0] = r; src[1] = g; src[2] = b
            lut.sample(src, dst)
            rgb[o] = if (t >= 1f) dst[0] else r + (dst[0] - r) * t
            rgb[o + 1] = if (t >= 1f) dst[1] else g + (dst[1] - g) * t
            rgb[o + 2] = if (t >= 1f) dst[2] else b + (dst[2] - b) * t
        }
    }

    /**
     * 单像素变换核心(分条带循环内逐像素调用):
     *  - [m1] == null:标准 sRGB 路径,语义与旧实现**完全一致**;
     *  - [m1]/[m2] 非 null:P3 宽色域路径——像素先经 [m1](P3→sRGB)变到 LUT
     *    定标域,查表混合后再经 [m2](sRGB→P3)变回目标色域。
     *    矩阵结果在 [0,1] 内 clamp(超出色域的 P3 值压回),alpha 原样。
     */
    private fun transformPixel(
        argb: Int,
        lut: Lut3D,
        t: Float,
        m1: FloatArray?,
        m2: FloatArray?,
    ): Int {
        val a = argb ushr 24
        if (a == 0) return argb
        var r = ((argb shr 16) and 0xFF) * INV255
        var g = ((argb shr 8) and 0xFF) * INV255
        var b = (argb and 0xFF) * INV255
        if (m1 != null) {
            // P3 → sRGB:行主序矩阵乘,行 3 是 r/c/b 的线性组合
            val nr = m1[0] * r + m1[1] * g + m1[2] * b
            val ng = m1[3] * r + m1[4] * g + m1[5] * b
            val nb = m1[6] * r + m1[7] * g + m1[8] * b
            r = clamp01(nr); g = clamp01(ng); b = clamp01(nb)
        }
        val src = FloatArray(3)
        val dst = FloatArray(3)
        src[0] = r; src[1] = g; src[2] = b
        lut.sample(src, dst)
        var nr = if (t >= 1f) dst[0] else r + (dst[0] - r) * t
        var ng = if (t >= 1f) dst[1] else g + (dst[1] - g) * t
        var nb = if (t >= 1f) dst[2] else b + (dst[2] - b) * t
        if (m2 != null) {
            // sRGB → P3:同样在 [0,1] clamp(混合结果仍可能在目标色域外)
            val pr = m2[0] * nr + m2[1] * ng + m2[2] * nb
            val pg = m2[3] * nr + m2[4] * ng + m2[5] * nb
            val pb = m2[6] * nr + m2[7] * ng + m2[8] * nb
            nr = clamp01(pr); ng = clamp01(pg); nb = clamp01(pb)
        }
        return (a shl 24) or (to255(nr) shl 16) or (to255(ng) shl 8) or to255(nb)
    }

    private fun clamp01(v: Float): Float = if (v < 0f) 0f else if (v > 1f) 1f else v

    /**
     * 位图级应用(**分条带**,导出路径专用):
     * 旧实现一次性 IntArray(宽×高) 装整图——24MP ≈ 96MB 单次分配,加位图本体
     * 峰值逼近 200MB(低端机 OOM 风险)。改为 256px 行带
     * getPixels→apply→setPixels 循环,峰值 <3MB;逐像素语义不变(ΔE 对拍回归)。
     * immutable 输入(createBitmap 系产物)在此统一 copy,调用方无需关心可写性。
     * [strength] ≤ 0 原样返回(t=0 位级一致)。
     * [p3] = true 时走宽色域路径:位图像素是 Display P3 编码值,套 LUT 前先
     * P3→sRGB 矩阵变换到 LUT 定标域,套完再 sRGB→P3 变回(见类注释口径)。
     * 默认 false,sRGB 调用方行为零改动。
     */
    fun applyToBitmap(bmp: Bitmap, lut: Lut3D, strength: Float, p3: Boolean = false): Bitmap {
        if (strength <= 0f) return bmp
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return bmp
        val target = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true)
        val t = if (strength > 1f) 1f else strength
        // P3 路径的色域变换矩阵对;sRGB 路径保持 null(null = 旧语义)
        val m1: FloatArray? = if (p3) P3_TO_SRGB else null
        val m2: FloatArray? = if (p3) SRGB_TO_P3 else null
        val band = 256
        var px = IntArray(w * minOf(band, h))
        var y = 0
        while (y < h) {
            val rows = minOf(band, h - y)
            if (rows != px.size / w) px = IntArray(w * rows)   // 末条带收缩缓冲
            target.getPixels(px, 0, w, 0, y, w, rows)
            if (m1 == null) {
                applyArgbInPlace(px, lut, strength, rows * w)
            } else {
                for (i in 0 until rows * w) {
                    px[i] = transformPixel(px[i], lut, t, m1, m2)
                }
            }
            target.setPixels(px, 0, w, 0, y, w, rows)
            y += rows
        }
        return target
    }

    /** 应用后是否比原图更容易溢出（推荐排序的守卫条件之一）。 */
    fun clipsAfterApply(stats: ColorStats, lut: Lut3D, strength: Float): Boolean {
        val rise = saturationRise(lut, strength)
        return stats.clipHighlight + rise > 0.20f
    }

    /** 该 LUT 在给定强度下输出彩度相对输入的典型放大倍数（探针式快速估计）。 */
    fun saturationRise(lut: Lut3D, strength: Float): Float {
        if (strength <= 0f) return 0f
        val src = FloatArray(3)
        val dst = FloatArray(3)
        var sum = 0f
        var n = 0
        var i = 0
        while (i + 2 < PROBES.size) {
            src[0] = PROBES[i]; src[1] = PROBES[i + 1]; src[2] = PROBES[i + 2]
            lut.sample(src, dst)
            sum += (chroma(dst) - chroma(src)).coerceAtLeast(0f)
            n++
            i += 3
        }
        return if (n > 0) sum / n * strength else 0f
    }

    /** 彩度探针：红/绿/蓝/肤色/植被/日落，覆盖会被增艳 LUT 推溢出的典型色。 */
    private val PROBES = floatArrayOf(
        0.85f, 0.20f, 0.10f,
        0.10f, 0.80f, 0.20f,
        0.20f, 0.25f, 0.85f,
        0.90f, 0.55f, 0.35f,
        0.30f, 0.50f, 0.22f,
        0.76f, 0.58f, 0.48f,
    )

    private fun chroma(v: FloatArray): Float =
        maxOf(v[0], v[1], v[2]) - minOf(v[0], v[1], v[2])

    private fun to255(v: Float): Int =
        (v * 255f + 0.5f).toInt().let { if (it < 0) 0 else if (it > 255) 255 else it }

    private const val INV255 = 1f / 255f

    /** 供 UI 文案使用：给定强度下的定性描述。 */
    fun strengthLabel(strength: Float): String = when {
        strength <= 0.05f -> "关闭"
        strength < 0.45f -> "轻微"
        strength < 0.75f -> "适中"
        else -> "明显"
    }

    /** 两个强度之间的差异是否在肉眼可辨范围（用于避免无意义的 UI 抖动）。 */
    fun visiblyDifferent(a: Float, b: Float): Boolean = abs(a - b) >= 0.05f
}
