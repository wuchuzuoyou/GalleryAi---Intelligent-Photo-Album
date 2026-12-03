package com.galleryai.composition.model

import org.junit.Assert.assertEquals
import org.junit.Test

class CompositionScoreTest {

    @Test
    fun allMaxScoresCompositeNormalizedToOne() {
        val s = CompositionScore(
            ruleOfThirds = 1f, goldenRatio = 1f, visualBalance = 1f,
            subjectIsolation = 1f, colorHarmony = 1f, boundarySimplicity = 1f,
            technicalQuality = 1f, horizonSymmetry = 1f,
            horizonPosition = 1f, negativeSpace = 1f, leadingLines = 1f,
            depthLayering = 1f, tonalStructure = 1f,
        )
        // M8 归一化:十二轴权重和 = 1.00(新增两轴的权重从既有轴匀出,总和不变)
        assertEquals(1.00f, s.composite, 1e-4f)
    }

    @Test
    fun allZeroScoresZero() {
        // 全零前提:显式把新轴也置零(默认中性 0.5 会贡献 0.205)
        val s = CompositionScore(
            ruleOfThirds = 0f, goldenRatio = 0f, visualBalance = 0f,
            subjectIsolation = 0f, colorHarmony = 0f, boundarySimplicity = 0f,
            technicalQuality = 0f, horizonSymmetry = 0f,
            horizonPosition = 0f, negativeSpace = 0f, leadingLines = 0f,
            depthLayering = 0f, tonalStructure = 0f,
        )
        assertEquals(0f, s.composite, 1e-6f)
    }

    @Test
    fun ruleOfThirdsAndGoldenTakeMaxNotSum() {
        // 0.16*0.8 + 0.06*1;隔离/色彩/边界默认 0;
        // 其余七轴默认 0.5 → (0.12+0.09+0.05+0.04+0.04+0.04+0.03)*0.5 = 0.205
        val s = CompositionScore(ruleOfThirds = 0.8f, goldenRatio = 0.2f, visualBalance = 1f)
        assertEquals(0.393f, s.composite, 1e-3f)
    }

    @Test
    fun missingSubscoresDefaultToNeutralHalf() {
        // 0.16*1 + 0.205(七个中性 0.5 轴的贡献);未传的旧轴 = 0
        val s = CompositionScore(ruleOfThirds = 1f, goldenRatio = 1f)
        assertEquals(0.365f, s.composite, 1e-3f)
    }

    /**
     * 新增两轴的权重必须**真的**影响排序:
     * 同一条候选,影调层次从 0.1 提到 0.9,composite 应上升 0.03*0.8 = 0.024。
     * 这条钉死"轴加了但忘了接进 composite"这种低级错误。
     */
    @Test
    fun newAxesActuallyContributeToComposite() {
        val grey = CompositionScore(tonalStructure = 0.1f, depthLayering = 0.5f)
        val rich = CompositionScore(tonalStructure = 0.9f, depthLayering = 0.5f)
        assertEquals(0.024f, rich.composite - grey.composite, 1e-4f)

        val flat = CompositionScore(tonalStructure = 0.5f, depthLayering = 0.5f)
        val deep = CompositionScore(tonalStructure = 0.5f, depthLayering = 1.0f)
        assertEquals(0.02f, deep.composite - flat.composite, 1e-4f)
    }

    /**
     * 权重按**实测鉴别力**重新分配(2026-11-09):视觉平衡 0.13→0.06,
     * 边界简洁 0.10→0.14,主体隔离 0.11→0.14。
     *
     * 这条钉死的是"权重被无声改回去"——三个变化各自单独断言,而不是只断言
     * 总和仍为 1(总和不变但分配改回去是最容易发生的回归)。
     */
    @Test
    fun weightsFollowMeasuredDiscrimination() {
        fun delta(block: (Float) -> CompositionScore) =
            block(1f).composite - block(0f).composite

        assertEquals("视觉平衡权重应降到 0.06", 0.06f, delta { CompositionScore(visualBalance = it) }, 1e-4f)
        assertEquals("边界简洁权重应升到 0.14", 0.14f, delta { CompositionScore(boundarySimplicity = it) }, 1e-4f)
        assertEquals("主体隔离权重应升到 0.14", 0.14f, delta { CompositionScore(subjectIsolation = it) }, 1e-4f)
        assertEquals("三分/黄金仍是最高权重", 0.16f, delta { CompositionScore(ruleOfThirds = it, goldenRatio = it) }, 1e-4f)
    }
}
