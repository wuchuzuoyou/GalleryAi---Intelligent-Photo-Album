package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M7:引导线轴(ln-05)与边缘亮斑(rc-02)的纯函数单测。
 * 用合成灰度图验证:对角线指向主体 → 高分;线条指向别处 → 低分;
 * 无线条 → 中性。亮斑:边界带平坦亮块 → 高罚项,均匀图 → 零。
 */
class LeadingLinesAndBrightSpotTest {

    private val rules = CompositionRules()

    private fun blank(n: Int, v: Int = 0) = IntArray(n * n) { v }

    /** 在灰度图上画一条 3px 粗的亮线(参数化直线,简单起见支持水平/垂直/对角)。 */
    private fun drawLine(g: IntArray, n: Int, from: Pair<Int, Int>, to: Pair<Int, Int>, v: Int = 255) {
        val (x0, y0) = from
        val (x1, y1) = to
        val steps = maxOf(abs(x1 - x0), abs(y1 - y0)) * 2
        for (s in 0..steps) {
            val x = x0 + (x1 - x0) * s / steps
            val y = y0 + (y1 - y0) * s / steps
            for (dy in -1..1) for (dx in -1..1) {
                val xx = x + dx; val yy = y + dy
                if (xx in 0 until n && yy in 0 until n) g[yy * n + xx] = v
            }
        }
    }

    private fun abs(v: Int) = kotlin.math.abs(v)

    // ---------- 引导线 ----------

    @Test
    fun diagonalLineThroughSubjectScoresHigh() {
        val n = 64
        val g = blank(n)
        // 对角线从左上角穿过中心(主体位置)
        drawLine(g, n, 0 to 0, 40 to 40)
        val score = rules.leadingLinesFromGray(g, n, n, 0.6f, 0.6f)
        assertTrue("diagonal through subject should score high, got $score", score > 0.5f)
    }

    @Test
    fun linePointingAwayScoresLow() {
        val n = 64
        val g = blank(n)
        // 垂直线在 x=8,主体在 (0.75, 0.5)——延伸线离主体很远
        drawLine(g, n, 8 to 0, 8 to 63)
        val score = rules.leadingLinesFromGray(g, n, n, 0.75f, 0.5f)
        assertTrue("line pointing away should score low, got $score", score < 0.4f)
    }

    @Test
    fun noLinesIsNeutral() {
        val n = 64
        // 均匀灰图:无强边缘
        val g = blank(n, 128)
        assertEquals(0.5f, rules.leadingLinesFromGray(g, n, n, 0.5f, 0.5f), 0.01f)
    }

    @Test
    fun horizontalLineThroughSubjectLeadsWell() {
        val n = 64
        val g = blank(n)
        // 水平线 y=32 正好穿过主体 (0.5, 0.5)
        drawLine(g, n, 0 to 32, 63 to 32)
        val score = rules.leadingLinesFromGray(g, n, n, 0.5f, 0.5f)
        assertTrue("horizontal line through subject should lead, got $score", score > 0.5f)
    }

    // ---------- 边缘亮斑 ----------

    @Test
    fun uniformImageHasNoBrightSpots() {
        val n = 64
        val g = blank(n, 128)
        assertEquals(0f, rules.brightSpotFraction(g, n, n), 0.01f)
    }

    @Test
    fun allBrightImageHasNoSpots() {
        // 全图都亮 → 中位数高,阈值随之抬高,不应误报
        val n = 64
        val g = blank(n, 240)
        assertEquals(0f, rules.brightSpotFraction(g, n, n), 0.01f)
    }

    @Test
    fun brightFlatBorderBandIsSpotted() {
        val n = 64
        val band = 8
        val g = blank(n, 50)   // 暗底
        for (y in 0 until n) for (x in 0 until n) {
            if (x < band || x >= n - band || y < band || y >= n - band) g[y * n + x] = 240
        }
        val frac = rules.brightSpotFraction(g, n, n)
        // 边界带占画面的比例 = 1 - (48/64)^2 ≈ 0.44
        assertTrue("bright border band should be detected, got $frac", frac > 0.3f)
    }

    @Test
    fun brightCenterDoesNotAffectBorder() {
        val n = 64
        val g = blank(n, 50)
        for (y in 16 until 48) for (x in 16 until 48) g[y * n + x] = 240   // 亮块在中央
        assertEquals(0f, rules.brightSpotFraction(g, n, n), 0.01f)
    }
}
