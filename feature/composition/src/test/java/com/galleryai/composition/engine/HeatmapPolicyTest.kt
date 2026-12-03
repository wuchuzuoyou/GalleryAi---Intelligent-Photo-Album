package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/**
 * B1 热力图引导候选:纯函数策略层单测(采样/前置筛/topK 窗口/去重判定)。
 * 全部纯 float 口径,无 Android 依赖。
 */
class HeatmapPolicyTest {

    // ---------- sampleBilinear ----------

    @Test
    fun uniformGridSamplesConstant() {
        val scores = FloatArray(16 * 16) { 0.7f }
        assertEquals(0.7f, HeatmapPolicy.sampleBilinear(scores, 16, 0.37f, 0.81f), 1e-5f)
    }

    @Test
    fun peakGridSamplesHighestAtPeakCenter() {
        val n = 16
        val scores = FloatArray(n * n)
        // 右下半区高分
        for (y in 0 until n) for (x in 0 until n) {
            scores[y * n + x] = if (x >= 8 && y >= 8) 1f else 0f
        }
        val atPeak = HeatmapPolicy.sampleBilinear(scores, n, 0.75f, 0.75f)
        val offPeak = HeatmapPolicy.sampleBilinear(scores, n, 0.15f, 0.15f)
        assertTrue("atPeak=$atPeak", atPeak > 0.8f)
        assertTrue("offPeak=$offPeak", offPeak < 0.2f)
    }

    @Test
    fun outOfRangeCoordinatesClamped() {
        val scores = FloatArray(16 * 16) { 0.5f }
        assertEquals(0.5f, HeatmapPolicy.sampleBilinear(scores, 16, -0.5f, 1.5f), 1e-5f)
    }

    @Test
    fun emptyScoresReturnNeutral() {
        assertEquals(0.5f, HeatmapPolicy.sampleBilinear(FloatArray(0), 16, 0.5f, 0.5f), 1e-5f)
    }

    // ---------- filterIndices ----------

    @Test
    fun smallCandidateListUnchanged() {
        val n = 30
        val cx = FloatArray(n) { 0.05f + it * 0.9f / (n - 1) }
        val out = HeatmapPolicy.filterIndices(cx, FloatArray(n) { 0.5f }, FloatArray(16 * 16) { 0.5f }, 16)
        assertEquals(n, out.size)
        assertEquals(IntArray(n) { it }.toList(), out.toList())
    }

    @Test
    fun emptyScoresKeepAll() {
        val n = 200
        val cx = FloatArray(n) { 0.05f + it * 0.9f / (n - 1) }
        val out = HeatmapPolicy.filterIndices(cx, FloatArray(n) { 0.5f }, FloatArray(0), 16)
        assertEquals(n, out.size)
    }

    @Test
    fun largeCandidateListTrimmedAndKeepsHighScoreSide() {
        val n = 200
        // 候选中心 x 均匀铺开 0.05..0.95
        val cx = FloatArray(n) { 0.05f + it * 0.9f / (n - 1) }
        val cy = FloatArray(n) { 0.5f }
        // 网格分:左半区格子高分
        val g = 16
        val scores = FloatArray(g * g) { idx -> if (idx % g < g / 2) 1f else 0f }
        val out = HeatmapPolicy.filterIndices(cx, cy, scores, g, keepFraction = 0.6f, minKeep = 60)
        assertEquals(120, out.size)
        // 保留下来的候选中心应绝大多数落在左半区
        val leftCount = out.count { cx[it] < 0.55f }
        assertTrue("leftCount=$leftCount", leftCount >= 100)
        // 升序保持原顺序
        val ordered = out.toList()
        assertTrue(ordered.zipWithNext().all { (a, b) -> a < b })
    }

    // ---------- topWindowQuads ----------

    @Test
    fun topWindowsRespectCountAndBounds() {
        val n = 20
        val scores = FloatArray(n * n) { (it % n).toFloat() / n }  // 越靠右分越高
        val quads = HeatmapPolicy.topWindowQuads(scores, n, windowFrac = 0.8f, topK = 4)
        assertEquals(4, quads.size)
        for (q in quads) {
            assertTrue("l=${q[0]}", q[0] >= 0f)
            assertTrue("t=${q[1]}", q[1] >= 0f)
            assertTrue("r=${q[2]}", q[2] <= 1f)
            assertTrue("b=${q[3]}", q[3] <= 1f)
            assertEquals(0.8f, q[2] - q[0], 1e-4f)
            assertEquals(0.8f, q[3] - q[1], 1e-4f)
        }
    }

    @Test
    fun topWindowsKeepMinSeparation() {
        val n = 16
        // 两个相邻等高峰 + 一个远处峰:贪心必须有间距约束,否则相邻峰出两个窗
        val scores = FloatArray(n * n)
        scores[4 * n + 4] = 1f
        scores[4 * n + 5] = 1f
        scores[11 * n + 11] = 0.9f
        val quads = HeatmapPolicy.topWindowQuads(scores, n, 0.62f, topK = 3, minCenterSep = 0.35f)
        assertEquals(2, quads.size)
        val centers = quads.map { Pair((it[0] + it[2]) / 2f, (it[1] + it[3]) / 2f) }
        for (i in centers.indices) for (j in i + 1 until centers.size) {
            val d = hypot(
                (centers[i].first - centers[j].first).toDouble(),
                (centers[i].second - centers[j].second).toDouble(),
            )
            assertTrue("sep=$d", d >= 0.35)
        }
    }

    @Test
    fun topWindowsEmptyScoresReturnEmpty() {
        assertTrue(HeatmapPolicy.topWindowQuads(FloatArray(0), 16, 0.62f, 4).isEmpty())
    }

    // ---------- isNearDuplicate ----------

    @Test
    fun nearIdenticalQuadsDetected() {
        assertTrue(
            HeatmapPolicy.isNearDuplicate(
                0.10f, 0.10f, 0.80f, 0.60f, "4:3",
                0.108f, 0.095f, 0.795f, 0.605f, "4:3",
            )
        )
    }

    @Test
    fun differentLabelNotDuplicate() {
        assertFalse(
            HeatmapPolicy.isNearDuplicate(
                0.10f, 0.10f, 0.80f, 0.60f, "4:3",
                0.10f, 0.10f, 0.80f, 0.60f, "3:2",
            )
        )
    }

    @Test
    fun differentPositionNotDuplicate() {
        assertFalse(
            HeatmapPolicy.isNearDuplicate(
                0.10f, 0.10f, 0.80f, 0.60f, "4:3",
                0.30f, 0.10f, 0.90f, 0.60f, "4:3",
            )
        )
    }
}
