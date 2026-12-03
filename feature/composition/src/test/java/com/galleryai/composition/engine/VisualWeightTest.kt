package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §2.4 视觉权重升级:色度显著性 + 人脸引力核。
 *
 * 最容易被写坏的是"门控"——没有色度证据或没有人脸时必须**逐位退回旧口径**,
 * 否则每一张照片的 visualBalance 都会无声漂移,而这条轴吃 0.13 权重。
 */
class VisualWeightTest {

    private val w = 64
    private val h = 64
    private val n = w * h

    /** 均匀灰底:灰度 128、无边缘。base = 0.5 * 128/255 ≈ 0.2510 */
    private fun flatGray() = IntArray(n) { 128 }
    private fun flatEdges() = FloatArray(n)
    private fun packed(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private val base = 0.5f * 128f / 255f

    @Test
    fun nullPixelSourceReproducesLegacyWeightsExactly() {
        val out = FloatArray(n)
        CompositionRules().fillVisualWeights(flatGray(), flatEdges(), w, h, out)
        for (i in 0 until n) assertEquals(base, out[i], 1e-6f)
    }

    @Test
    fun grayPixelsAreNotBoostedBecauseSaturationIsZero() {
        // 纯灰:max == min → 饱和度 0 → 色度项必须是恒等
        val px = IntArray(n) { packed(128, 128, 128) }
        val out = FloatArray(n)
        CompositionRules().fillVisualWeights(flatGray(), flatEdges(), w, h, out, px = px)
        for (i in 0 until n) assertEquals(base, out[i], 1e-6f)
    }

    @Test
    fun warmSaturatedPixelsWeighMoreThanCoolOnes() {
        val px = IntArray(n) { packed(255, 128, 0) }        // 色相约 30°(橙)
        val out = FloatArray(n)
        CompositionRules().fillVisualWeights(flatGray(), flatEdges(), w, h, out, px = px)
        val expected = base * (1f + CompositionRules.CHROMA_WARM_GAIN)
        assertEquals(expected, out[n / 2], 2e-3f)

        val cool = IntArray(n) { packed(0, 128, 255) }      // 色相 240°(蓝)
        val out2 = FloatArray(n)
        CompositionRules().fillVisualWeights(flatGray(), flatEdges(), w, h, out2, px = cool)
        assertEquals(base, out2[n / 2], 1e-6f)
        assertTrue(out[n / 2] > out2[n / 2])
    }

    @Test
    fun warmBoostPeaksAtAmberAndFallsOff() {
        fun weightOf(r: Int, g: Int, b: Int): Float {
            val out = FloatArray(n)
            CompositionRules().fillVisualWeights(
                flatGray(), flatEdges(), w, h, out, px = IntArray(n) { packed(r, g, b) },
            )
            return out[0]
        }
        val amber = weightOf(255, 128, 0)     // 30°
        val yellow = weightOf(255, 255, 0)    // 60°
        val green = weightOf(0, 255, 0)       // 120°
        assertTrue("琥珀应重于黄", amber > yellow)
        assertTrue("黄应重于绿", yellow > green)
        // 120° 时 cos(90°)=0,暖色项归零 → 回到 base
        assertEquals(base, green, 1e-4f)
    }

    @Test
    fun faceKernelAddsWeightAtTheFaceAndNowhereElse() {
        val out = FloatArray(n)
        CompositionRules().fillVisualWeights(
            flatGray(), flatEdges(), w, h, out,
            faceBoxes = listOf(floatArrayOf(0.4f, 0.4f, 0.6f, 0.6f)),
        )
        val center = out[(h / 2) * w + w / 2]
        val corner = out[0]
        assertTrue("脸心必须重于画面角落", center > corner)
        assertEquals("人脸引力核峰值", CompositionRules.FACE_GRAVITY, center - base, 2e-2f)
    }

    @Test
    fun faceKernelDecaysToZeroAtFaceBoxEdge() {
        // 抛物线核:框边归零,因此在框边外侧的像素不该被改动
        val out = FloatArray(n)
        CompositionRules().fillVisualWeights(
            flatGray(), flatEdges(), w, h, out,
            faceBoxes = listOf(floatArrayOf(0.4f, 0.4f, 0.6f, 0.6f)),
        )
        assertEquals(base, out[0], 1e-6f)
        assertEquals(base, out[h - 1], 1e-6f)
        // 框内靠近边界处应明显小于中心
        val nearEdge = (((0.4f * h) + 1).toInt() * w + ((0.4f * w) + 1).toInt()).toInt()
        assertTrue(out[nearEdge] < out[(h / 2) * w + w / 2])
    }

    @Test
    fun faceEntirelyOutsideTheCropChangesNothing() {
        val out = FloatArray(n)
        CompositionRules().fillVisualWeights(
            flatGray(), flatEdges(), w, h, out,
            faceBoxes = listOf(floatArrayOf(-1.2f, 0.4f, -0.8f, 0.6f)),
        )
        for (i in 0 until n) assertEquals(base, out[i], 1e-6f)
    }

    @Test
    fun kernelRespectsTheSharedBufferContract() {
        // Scratch 的约定:数组长度可能大于 w×h,只有 [0, w×h) 有效。
        // 引力核必须一格都不写进尾段残留区,否则下一次复用会读到假权重。
        val big = FloatArray(n * 2) { 7f }
        CompositionRules().fillVisualWeights(
            flatGray(), flatEdges(), w, h, big,
            faceBoxes = listOf(floatArrayOf(0.4f, 0.4f, 0.6f, 0.6f)),
        )
        for (i in n until n * 2) assertEquals("尾段被污染 @$i", 7f, big[i], 0f)
    }
}
