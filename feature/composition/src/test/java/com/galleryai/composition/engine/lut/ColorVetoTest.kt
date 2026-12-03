package com.galleryai.composition.engine.lut

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2-1 色彩硬否决 + P2-2 强度先验的纯函数层单测。
 */
class ColorVetoTest {

    /** 中性基准 stats(可按需覆写)。 */
    private fun base(
        clipHi: Float = 0.02f, p05: Float = 0.08f,
        skinRatio: Float = 0f, skinWarmth: Float = 0f,
    ) = ColorStats(
        p05Lum = p05, p50Lum = 0.45f, p95Lum = 0.85f, clipShadow = 0f,
        clipHighlight = clipHi, contrastGlobal = 0.18f, contrastLocal = 0.09f,
        warmth = 0.02f, castGreen = 0f, satP50 = 0.35f, satP90 = 0.55f,
        hueHist = FloatArray(12), dominantHue = 30f,
        skinRatio = skinRatio, skinWarmth = skinWarmth, monoRatio = 0f, noiseProxy = 0.02f,
    )

    // ---- P2-1 三条硬否决 ----

    @Test
    fun highlightBlowoutIsVetoed() {
        val before = base(clipHi = 0.02f)
        val after = base(clipHi = 0.15f)   // +0.13 > 0.10
        assertEquals("高光被推爆", ColorVeto.evaluate(before, after)?.take(5))
        // 增量在容差内 → 通过
        assertNull(ColorVeto.evaluate(before, base(clipHi = 0.08f)))
    }

    @Test
    fun shadowCrushIsVetoedOnlyWhenPreviouslyAlive() {
        val before = base(p05 = 0.08f)
        val after = base(p05 = 0.01f)
        assertEquals("暗部被压死", ColorVeto.evaluate(before, after)?.take(5))
        // 原本就已压死(<0.03)的图,进一步变黑不再算"压死"(已是死地)
        val dark = base(p05 = 0.01f)
        assertNull(ColorVeto.evaluate(dark, base(p05 = 0.005f)))
    }

    @Test
    fun skinWarmthDriftIsVetoedOnlyWhenSkinPresent() {
        val portrait = base(skinRatio = 0.25f, skinWarmth = 0.1f)
        // 无肤色(<=0.10) -> 肤色守卫不参与
        val noSkin = base(skinRatio = 0.05f, skinWarmth = 0.1f)
        assertNull(ColorVeto.evaluate(noSkin, base(skinRatio = 0.05f, skinWarmth = 0.6f)))
        // 暖向放宽:漂移 +0.5 < 0.55,夕阳/胶片暖调放行(旧对称阈值 0.4 会误杀)
        assertNull(ColorVeto.evaluate(portrait, base(skinRatio = 0.25f, skinWarmth = 0.6f)))
        // 暖向越界:漂移 +0.7 > 0.55,推成橙脸红
        assertNotNull(ColorVeto.evaluate(portrait, base(skinRatio = 0.25f, skinWarmth = 0.8f)))
        // 冷/青绿向收紧:漂移 -0.30 < -0.28 即否决(僵尸脸)
        assertNotNull(ColorVeto.evaluate(portrait, base(skinRatio = 0.25f, skinWarmth = -0.2f)))
    }

    @Test
    fun cleanApplyPasses() {
        val before = base()
        assertNull(ColorVeto.evaluate(before, base(clipHi = 0.05f, p05 = 0.06f)))
    }

    // ---- P2-2 强度先验 ----

    private val rec = LutRecommender()

    private val stats = base()

    private val profile = LutCatalog.ALL.first()

    @Test
    fun strengthPriorCountZeroMatchesLegacy() {
        // 方案验收 1:count=0 时结果与旧版逐位一致
        val legacy = rec.proposeStrength(stats, profile)
        val withPrior = rec.proposeStrength(stats, profile, profile.defaultStrength to 0)
        assertEquals(legacy, withPrior, 1e-6f)
    }

    @Test
    fun strengthPriorPullsTowardObservedValue() {
        // 方案验收 2:avg=0.45/count=20 → 几乎全信实测,显著低于 default
        val legacy = rec.proposeStrength(stats, profile)
        val blended = rec.proposeStrength(stats, profile, 0.45f to 20)
        assertTrue("融合值应显著低于默认: $blended vs $legacy", blended < legacy - 0.1f)
        // n0=3:融合 = (0.7×3 + 0.45×20)/23 ≈ 0.498
        val expected = (profile.defaultStrength * 3f + 0.45f * 20) / 23f
        assertEquals(expected, blended, 0.01f)
        // 上限约束仍然生效
        assertTrue(blended <= profile.maxStrength + 1e-6f)
    }

    @Test
    fun strengthPriorSmallSampleStaysCloseToDefault() {
        // 采纳 2 次(<n0=3) → 实测权重不足一半,仍贴近默认
        val blended = rec.proposeStrength(stats, profile, 0.10f to 2)
        val expected = (profile.defaultStrength * 3f + 0.10f * 2) / 5f
        assertEquals(expected, blended, 0.01f)
        assertTrue(blended > profile.defaultStrength * 0.6f)
    }
}
