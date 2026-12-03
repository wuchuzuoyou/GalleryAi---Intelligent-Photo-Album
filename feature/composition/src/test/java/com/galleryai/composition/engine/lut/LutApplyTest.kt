package com.galleryai.composition.engine.lut

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 应用与强度混合的口径。
 *
 * 这里最重要的是 [zeroStrengthIsBitExact]：**t=0 必须逐像素等于输入**。
 * 它既是最便宜的正确性断言，也是产品语义——用户把强度拖到 0，得到的就是原图，
 * 不是"经过一遍 LUT 管线后几乎一样"的图。GPU 预览路径也必须遵守同一条。
 */
class LutApplyTest {

    private fun rampLut(size: Int = 17): Lut3D {
        // 一个明确的"加暖 + 提亮"LUT，效果幅度足够大到能区分端点
        val data = FloatArray(size * size * size * 3)
        val n1 = (size - 1).toFloat()
        var i = 0
        for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
            val rf = r / n1; val gf = g / n1; val bf = b / n1
            data[i++] = (rf + 0.12f).coerceAtMost(1f)
            data[i++] = gf
            data[i++] = (bf - 0.10f).coerceAtLeast(0f)
        }
        return Lut3D(size, data)
    }

    private fun pixels(vararg argb: Int) = argb

    @Test
    fun zeroStrengthIsBitExact() {
        val lut = rampLut()
        val p = pixels(
            0xFF1A2B3C.toInt(), 0xFFFFFFFF.toInt(), 0x00000000,
            0xFF804020.toInt(), 0xFF00FF80.toInt(),
        )
        val before = p.copyOf()
        LutApply.applyArgbInPlace(p, lut, 0f)
        assertTrue("强度 0 时像素被改动了", before.contentEquals(p))
        // 负值同样应当是 no-op，而不是"反向应用"
        LutApply.applyArgbInPlace(p, lut, -1f)
        assertTrue(before.contentEquals(p))
    }

    @Test
    fun zeroStrengthIsBitExactForFloatPath() {
        val lut = rampLut()
        val rgb = floatArrayOf(0.1f, 0.2f, 0.3f, 0.9f, 0.5f, 0.7f)
        val before = rgb.copyOf()
        LutApply.applyRgbInPlace(rgb, 2, lut, 0f)
        assertTrue(before.contentEquals(rgb))
    }

    @Test
    fun fullStrengthEqualsPureLut() {
        val lut = rampLut()
        val rgb = floatArrayOf(0.30f, 0.60f, 0.20f)
        val expect = FloatArray(3)
        lut.sample(0.30f, 0.60f, 0.20f, expect)
        LutApply.applyRgbInPlace(rgb, 1, lut, 1f)
        for (c in 0..2) assertEquals(expect[c], rgb[c], 1e-5f)
        // 大于 1 的强度按 1 处理，不外推
        val rgb2 = floatArrayOf(0.30f, 0.60f, 0.20f)
        LutApply.applyRgbInPlace(rgb2, 1, lut, 3f)
        for (c in 0..2) assertEquals(expect[c], rgb2[c], 1e-5f)
    }

    @Test
    fun partialStrengthLandsBetweenSourceAndLut() {
        val lut = rampLut()
        val src = floatArrayOf(0.30f, 0.60f, 0.20f)
        val full = FloatArray(3)
        lut.sample(src[0], src[1], src[2], full)
        val half = src.copyOf()
        LutApply.applyRgbInPlace(half, 1, lut, 0.5f)
        for (c in 0..2) {
            val expect = src[c] + (full[c] - src[c]) * 0.5f
            assertEquals("通道 $c", expect, half[c], 1e-5f)
        }
    }

    @Test
    fun alphaIsPreservedAndTransparentPixelsUntouched() {
        val lut = rampLut()
        val p = intArrayOf(0x80112233.toInt(), 0x00AABBCC)
        LutApply.applyArgbInPlace(p, lut, 1f)
        assertEquals(0x80, p[0] ushr 24)
        assertEquals("alpha=0 的像素不应被处理", 0x00AABBCC, p[1])
    }

    @Test
    fun argbRoundTripDoesNotDriftOnIdentityLut() {
        // 恒等 LUT + 满强度：ARGB 往返只允许 0 误差（量化是精确的 255 倍数）
        val lut = Lut3D.identity(33)
        val p = intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(),
            0xFF7F7F7F.toInt(), 0xFF123456.toInt())
        val before = p.copyOf()
        LutApply.applyArgbInPlace(p, lut, 1f)
        assertTrue("恒等 LUT 下出现漂移", before.contentEquals(p))
    }

    @Test
    fun saturationRiseIsZeroForIdentityAndPositiveForVivid() {
        assertEquals(0f, LutApply.saturationRise(Lut3D.identity(33), 1f), 1e-4f)
        val vivid = Lut3D(5, FloatArray(5 * 5 * 5 * 3).also { d ->
            var i = 0
            for (b in 0 until 5) for (g in 0 until 5) for (r in 0 until 5) {
                val rf = r / 4f; val gf = g / 4f; val bf = b / 4f
                val mean = (rf + gf + bf) / 3f
                d[i++] = (mean + (rf - mean) * 1.6f).coerceIn(0f, 1f)
                d[i++] = (mean + (gf - mean) * 1.6f).coerceIn(0f, 1f)
                d[i++] = (mean + (bf - mean) * 1.6f).coerceIn(0f, 1f)
            }
        })
        assertTrue(LutApply.saturationRise(vivid, 1f) > 0.05f)
    }

    @Test
    fun strengthLabelAndVisibilityThreshold() {
        assertEquals("关闭", LutApply.strengthLabel(0f))
        assertEquals("轻微", LutApply.strengthLabel(0.3f))
        assertEquals("适中", LutApply.strengthLabel(0.6f))
        assertEquals("明显", LutApply.strengthLabel(0.9f))
        assertTrue(LutApply.visiblyDifferent(0.5f, 0.6f))
        assertTrue(!LutApply.visiblyDifferent(0.50f, 0.52f))
        assertNotEquals(LutApply.strengthLabel(0.1f), LutApply.strengthLabel(0.9f))
    }
}
