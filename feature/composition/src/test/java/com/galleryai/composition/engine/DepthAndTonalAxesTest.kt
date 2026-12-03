package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M8:《电影镜头设计》纵深分层(sp)与《摄影画面语言》影调层次(lm)的纯函数单测。
 *
 * 两轴都是"只在有证据时才向上开口"的设计,所以测试的重点不是"差图得低分",
 * 而是**"没有证据不许定罪"**——这是它们与硬伤轴(隔离/边界)最大的区别。
 */
class DepthAndTonalAxesTest {

    private val rules = CompositionRules()

    // ---------- 纵深分层 ----------

    @Test
    fun flatSceneIsNeutralNotPenalized() {
        // 三带对比度都低于证据门槛:平光墙面/雾天,不做判断。
        // 若这里返回 0.5 以下,等于"没拍到纵深"被当成构图失败。
        assertEquals(
            0.5f,
            rules.scoreDepthLayering(
                nearContrast = 4f, midContrast = 3f, farContrast = 2f,
                nearLuma = 0.4f, midLuma = 0.45f, farLuma = 0.5f,
            ),
            1e-4f,
        )
    }

    @Test
    fun aerialPerspectiveScoresHigh() {
        // 教科书式的空气透视:近处高对比,远处低对比且更亮。
        val s = rules.scoreDepthLayering(
            nearContrast = 60f, midContrast = 35f, farContrast = 14f,
            nearLuma = 0.30f, midLuma = 0.45f, farLuma = 0.72f,
        )
        assertTrue("strong aerial perspective should score > 0.85, got $s", s > 0.85f)
    }

    @Test
    fun inverseGradientIsNeutralNotPunished() {
        // 前景虚化 + 远景清晰(大光圈人像、花卉)是极常见的好照片,
        // 梯度与空气透视相反 —— 必须落回中性,不许罚。
        val s = rules.scoreDepthLayering(
            nearContrast = 12f, midContrast = 55f, farContrast = 40f,
            nearLuma = 0.75f, midLuma = 0.5f, farLuma = 0.35f,
        )
        assertTrue("inverse gradient must stay neutral-ish, got $s", s in 0.5f..0.65f)
    }

    @Test
    fun weakEvidenceDoesNotEarnFullPraise() {
        // 真机教训(2026-11-07,24 图离线复算):三带对比度只有 13/11/9 的软画面,
        // 若不做证据强度折算能拿到 0.81,点评会夸一张糊片"纵深分层 81%"——开始撒谎。
        val weak = rules.scoreDepthLayering(13f, 11f, 9f, 0.55f, 0.60f, 0.67f)
        val strong = rules.scoreDepthLayering(60f, 40f, 14f, 0.30f, 0.45f, 0.72f)
        assertTrue("weak-evidence depth must stay below praise line, got $weak", weak < 0.75f)
        assertTrue("evidence strength must separate $weak from $strong", strong - weak > 0.25f)
    }

    @Test
    fun depthAxisNeverGoesBelowNeutral() {
        // 纵深是手段不是义务:任何输入都不能低于 0.5,否则等于逼所有照片拍风景。
        var min = 1f
        for (nc in listOf(0f, 10f, 50f, 200f)) {
            for (fc in listOf(0f, 10f, 50f, 200f)) {
                for (nl in listOf(0f, 0.5f, 1f)) {
                    for (fl in listOf(0f, 0.5f, 1f)) {
                        val s = rules.scoreDepthLayering(nc, (nc + fc) / 2f, fc, nl, 0.5f, fl)
                        if (s < min) min = s
                    }
                }
            }
        }
        assertEquals(0.5f, min, 1e-4f)
    }

    // ---------- 影调层次 ----------

    @Test
    fun emptyHistogramIsNeutral() {
        assertEquals(0.5f, rules.scoreTonalStructure(IntArray(16), 0), 1e-4f)
    }

    @Test
    fun fullRangeImageScoresHigh() {
        // 两端都有料、中间展开:10% 暗部 + 80% 中间 + 10% 亮部
        val hist = IntArray(16)
        repeat(10) { hist[1] += 100 }
        for (i in 4..12) hist[i] += 100
        repeat(10) { hist[14] += 100 }
        val total = hist.sum()
        val s = rules.scoreTonalStructure(hist, total)
        assertTrue("full-range image should score > 0.8, got $s", s > 0.8f)
    }

    @Test
    fun washedOutImageIsPenalized() {
        // 灰蒙蒙:全部挤在 5~10 档,单峰堆叠 —— 这就是曝光轴罚不到的那类废片
        val hist = IntArray(16)
        hist[7] = 600
        hist[8] = 400
        val s = rules.scoreTonalStructure(hist, hist.sum())
        assertTrue("washed-out image should score < 0.3, got $s", s < 0.3f)
    }

    @Test
    fun highKeyImageIsNotPunishedAsWashedOut() {
        // 白底人像:90% 落在亮部,但暗部还有 10% 细节。
        // 跨度靠这 10% 撑住,不该被判成灰蒙蒙。
        val hist = IntArray(16)
        repeat(900) { hist[12] += 1 }
        hist[13] = 300
        hist[14] = 400
        hist[3] = 100
        hist[5] = 200
        val s = rules.scoreTonalStructure(hist, hist.sum())
        assertTrue("high-key portrait must not be judged washed-out, got $s", s > 0.45f)
    }

    @Test
    fun peakInSingleBinFailsEvenWithWideSpan() {
        // 双峰极端(纯黑底 + 纯白字)跨度满分,但单 bin 堆叠 → 平坦度拉低
        val hist = IntArray(16)
        hist[0] = 4900
        hist[15] = 4900
        hist[7] = 200
        val s = rules.scoreTonalStructure(hist, hist.sum())
        assertTrue("single-bin dominated histogram should lose flatness, got $s", s < 0.7f)
    }
}
