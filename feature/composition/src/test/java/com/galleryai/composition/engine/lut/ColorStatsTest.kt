package com.galleryai.composition.engine.lut

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ColorStats 是 LUT 推荐的全部输入依据，口径不能含糊。
 * 这里用**解析解**（纯色图、灰阶、棋盘）钉住每一项，而不是"跑一下看看像不像"。
 */
class ColorStatsTest {

    /**
     * 分位数由 256 档直方图求得，返回的是**档中心**而不是精确值：
     * 全 0 的分布返回 0.5/255 ≈ 0.00196，而不是 0。这不是缺陷——档中心是无偏估计，
     * 而且省掉了一次全量排序。断言必须按这个口径写，否则会误判成 bug。
     */
    private val halfBin = 0.5f / 255f

    private fun solid(r: Float, g: Float, b: Float, w: Int = 8, h: Int = 8): FloatArray {
        val a = FloatArray(w * h * 3)
        for (i in 0 until w * h) { a[i * 3] = r; a[i * 3 + 1] = g; a[i * 3 + 2] = b }
        return a
    }

    @Test
    fun neutralGrayIsFullyMonochrome() {
        val s = ColorStatsCalculator.compute(solid(0.5f, 0.5f, 0.5f), 8, 8)
        assertEquals(0.5f, s.p50Lum, 0.01f)
        assertEquals(0f, s.warmth, 1e-5f)
        assertEquals(0f, s.castGreen, 1e-5f)
        assertEquals(1f, s.monoRatio, 1e-5f)
        assertTrue(s.isMonochrome)
        assertEquals(halfBin, s.satP90, 1e-5f)
        assertEquals(0f, s.contrastGlobal, 1e-5f)
        assertEquals(0f, s.contrastLocal, 1e-5f)
        assertEquals(0f, s.noiseProxy, 1e-5f)
        assertEquals(0f, s.skinRatio, 1e-5f)
    }

    @Test
    fun warmSkinToneIsDetectedAsSkin() {
        // 0.90/0.62/0.35:chroma 0.55、色相 ≈29.5°、亮度 ≈0.65 —— 稳落在肤色判据内
        val s = ColorStatsCalculator.compute(solid(0.90f, 0.62f, 0.35f), 8, 8)
        assertEquals(1f, s.skinRatio, 1e-5f)
        assertFalse(s.isMonochrome)
        assertEquals(0.55f, s.warmth, 0.01f)
        assertEquals(0f, s.castGreen, 0.01f)
        // 色相略低于 30°，所以 skinWarmth 略负
        assertTrue("skinWarmth=${s.skinWarmth}", s.skinWarmth in -0.1f..0.1f)
    }

    @Test
    fun greenCastIsSigned() {
        val g = ColorStatsCalculator.compute(solid(0.40f, 0.60f, 0.40f), 8, 8)
        assertTrue("castGreen=${g.castGreen}", g.castGreen > 0.05f)
        val m = ColorStatsCalculator.compute(solid(0.60f, 0.40f, 0.60f), 8, 8)
        assertTrue("castGreen=${m.castGreen}", m.castGreen < -0.05f)
    }

    @Test
    fun blackAndWhiteImagesClipCompletely() {
        val black = ColorStatsCalculator.compute(solid(0f, 0f, 0f), 8, 8)
        assertEquals(1f, black.clipShadow, 1e-5f)
        assertEquals(halfBin, black.p95Lum, 1e-5f)
        assertTrue(black.isMonochrome)
        val white = ColorStatsCalculator.compute(solid(1f, 1f, 1f), 8, 8)
        assertEquals(1f, white.clipHighlight, 1e-5f)
        // 最高档的档中心本来是 255.5/255 > 1，实现里做了上钳位——分位数不能超出定义域
        assertEquals(1f, white.p05Lum, 1e-5f)
        assertTrue(white.p95Lum <= 1f)
    }

    @Test
    fun verticalGradientOrdersPercentiles() {
        val w = 1
        val h = 256
        val a = FloatArray(w * h * 3)
        for (y in 0 until h) {
            val v = y / (h - 1f)
            a[y * 3] = v; a[y * 3 + 1] = v; a[y * 3 + 2] = v
        }
        val s = ColorStatsCalculator.compute(a, w, h)
        assertTrue(s.p05Lum < s.p50Lum)
        assertTrue(s.p50Lum < s.p95Lum)
        assertEquals(0.05f, s.p05Lum, 0.02f)
        assertEquals(0.95f, s.p95Lum, 0.02f)
        assertTrue("contrastGlobal=${s.contrastGlobal}", s.contrastGlobal > 0.25f)
    }

    @Test
    fun checkerboardRaisesHighFrequencyEnergy() {
        val w = 16
        val h = 16
        val flat = FloatArray(w * h * 3)
        val checker = FloatArray(w * h * 3)
        for (y in 0 until h) for (x in 0 until w) {
            val i = (y * w + x) * 3
            checker[i] = if ((x + y) % 2 == 0) 1f else 0f
            checker[i + 1] = checker[i]; checker[i + 2] = checker[i]
        }
        val sf = ColorStatsCalculator.compute(flat, w, h)
        val sc = ColorStatsCalculator.compute(checker, w, h)
        assertTrue("noiseProxy 未响应高频：${sc.noiseProxy} vs ${sf.noiseProxy}",
            sc.noiseProxy > sf.noiseProxy + 0.2f)
        assertTrue(sc.contrastLocal > sf.contrastLocal + 0.3f)
    }

    @Test
    fun hueHistogramIsNormalizedAndWeightedByChroma() {
        val s = ColorStatsCalculator.compute(solid(0.9f, 0.62f, 0.35f), 8, 8)
        val sum = s.hueHist.sum()
        assertEquals(1f, sum, 1e-4f)
        // 色相 29.5° 落在第 0 档（0~30°）
        assertEquals(1f, s.hueHist[0], 1e-4f)
        assertEquals(15f, s.dominantHue, 1e-3f)
    }

    @Test
    fun pureGrayHasNoHueWeight() {
        val s = ColorStatsCalculator.compute(solid(0.5f, 0.5f, 0.5f), 8, 8)
        assertEquals(0f, s.hueHist.sum(), 1e-6f)
    }

    @Test
    fun argbPathMatchesFloatPath() {
        val w = 4
        val h = 4
        val rgb = FloatArray(w * h * 3)
        val argb = IntArray(w * h)
        for (i in 0 until w * h) {
            val r = (i % 4) / 3f
            val g = 0.4f
            val b = ((i / 4) % 4) / 3f
            rgb[i * 3] = r; rgb[i * 3 + 1] = g; rgb[i * 3 + 2] = b
            argb[i] = (0xFF shl 24) or
                ((r * 255 + 0.5f).toInt() shl 16) or
                ((g * 255 + 0.5f).toInt() shl 8) or
                (b * 255 + 0.5f).toInt()
        }
        val a = ColorStatsCalculator.compute(rgb, w, h)
        val c = ColorStatsCalculator.computeFromArgb(argb, w, h)
        assertEquals(a.warmth, c.warmth, 0.01f)
        assertEquals(a.monoRatio, c.monoRatio, 0.01f)
        assertEquals(a.p50Lum, c.p50Lum, 0.02f)
    }

    @Test
    fun percentileFromHistMatchesNearestRank() {
        // 100 个样本全落在第 128 档 → 任何分位数都应返回 (128+0.5)/255
        val hist = IntArray(256)
        hist[128] = 100
        assertEquals(128.5f / 255f, ColorStatsCalculator.percentileFromHist(hist, 100, 5.0), 1e-6f)
        assertEquals(128.5f / 255f, ColorStatsCalculator.percentileFromHist(hist, 100, 95.0), 1e-6f)
        assertEquals(0f, ColorStatsCalculator.percentileFromHist(hist, 0, 50.0), 0f)
    }

    @Test
    fun degenerateInputDoesNotCrash() {
        val one = ColorStatsCalculator.compute(floatArrayOf(0.3f, 0.4f, 0.5f), 1, 1)
        assertEquals(0.4f, one.p50Lum, 0.05f)
        val single = ColorStatsCalculator.compute(solid(0.2f, 0.2f, 0.2f, 1, 1), 1, 1)
        assertTrue(single.p50Lum in 0f..1f)
    }
}
