package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M6:题材判定决策树与题材画幅预设的单测。
 */
class ScenePresetsTest {

    private fun stats(
        faceCount: Int = 0,
        maxFaceArea: Float = 0f,
        greenRatio: Float = 0f,
        skyRatio: Float = 0f,
        flatRatio: Float = 0f,
        symmetry: Float = 0f,
    ) = SceneStats(faceCount, maxFaceArea, greenRatio, skyRatio, flatRatio, symmetry)

    @Test
    fun largeFaceMeansPortrait() {
        // 脸是最强题材证据:占 2% 画面即判人像,哪怕绿色/天空也高
        assertEquals(
            SceneType.PORTRAIT,
            ScenePresets.classify(stats(faceCount = 1, maxFaceArea = 0.02f, greenRatio = 0.5f)),
        )
    }

    @Test
    fun tinyFaceDoesNotForcePortrait() {
        // 远景里的小脸(0.3%)不构成人像判定
        assertEquals(
            SceneType.LANDSCAPE,
            ScenePresets.classify(stats(faceCount = 1, maxFaceArea = 0.003f, greenRatio = 0.3f)),
        )
    }

    @Test
    fun manySmallFacesMeansStreet() {
        assertEquals(
            SceneType.STREET,
            ScenePresets.classify(stats(faceCount = 3, maxFaceArea = 0.005f)),
        )
    }

    @Test
    fun greenOrSkyMeansLandscape() {
        assertEquals(
            SceneType.LANDSCAPE,
            ScenePresets.classify(stats(greenRatio = 0.25f)),
        )
        assertEquals(
            SceneType.LANDSCAPE,
            ScenePresets.classify(stats(skyRatio = 0.3f)),
        )
    }

    @Test
    fun highSymmetryMeansArchitecture() {
        assertEquals(
            SceneType.ARCHITECTURE,
            ScenePresets.classify(stats(symmetry = 0.85f)),
        )
    }

    @Test
    fun mostlyFlatMeansMinimal() {
        assertEquals(
            SceneType.MINIMAL,
            ScenePresets.classify(stats(flatRatio = 0.65f)),
        )
    }

    @Test
    fun ambiguousStatsFallBackToGeneral() {
        assertEquals(
            SceneType.GENERAL,
            ScenePresets.classify(stats(greenRatio = 0.1f, skyRatio = 0.1f, symmetry = 0.5f, flatRatio = 0.3f)),
        )
    }

    @Test
    fun portraitPrefersPortraitAspects() {
        val preferred = ScenePresets.preferredAspects(SceneType.PORTRAIT)
        assertTrue("3:4" in preferred)
        assertTrue("2:3" in preferred)
        // 人像不应优先横幅
        assertTrue("4:3" !in preferred)
    }

    @Test
    fun landscapePrefersLandscapeAspects() {
        val preferred = ScenePresets.preferredAspects(SceneType.LANDSCAPE)
        assertTrue("3:2" in preferred)
        assertTrue("16:9" in preferred)
        assertTrue("9:16" !in preferred)
    }

    @Test
    fun generalKeepsLegacyPreference() {
        assertEquals(setOf("4:3", "3:2"), ScenePresets.preferredAspects(SceneType.GENERAL))
    }

    // ---------- §2.3 画幅动态提权 ----------

    private fun routed(
        scene: SceneType,
        symmetry: Float = 0f,
        horizonY: Float = -1f,
        landscape: Boolean = true,
    ) = ScenePresets.dynamicPreferredAspects(scene, symmetry, horizonY, landscape)

    @Test
    fun symmetryPromotesSquareFrameEvenOnGeneralScene() {
        // 通用题材里的一张中心对称图:此前永远试不到 1:1
        val p = routed(SceneType.GENERAL, symmetry = 0.80f)
        assertTrue("1:1" in p)
        // 基线不能被顶掉
        assertTrue("4:3" in p)
        assertTrue("3:2" in p)
    }

    @Test
    fun squareStaysOutJustBelowThreshold() {
        assertTrue("1:1" !in routed(SceneType.GENERAL, symmetry = 0.74f))
        assertTrue("1:1" in routed(SceneType.GENERAL, symmetry = ScenePresets.SQUARE_SYMMETRY_THRESHOLD))
    }

    @Test
    fun minimalAlwaysGetsSquareEvenWithoutSymmetry() {
        assertTrue("1:1" in routed(SceneType.MINIMAL, symmetry = 0.1f))
    }

    @Test
    fun horizonPromotesCinemascopeOnLandscapeImage() {
        val p = routed(SceneType.GENERAL, horizonY = 0.35f, landscape = true)
        assertTrue("16:9" in p)
        assertTrue("4:3" in p)
    }

    @Test
    fun cinemascopeIsNotPromotedForPortraitImages() {
        // 竖图里裁 16:9 是一条细扁带,白占候选名额 —— 动态路由不主动加。
        // (风光题材基线里本来就带 16:9,那是既有行为,本项不动。)
        for (scene in listOf(SceneType.GENERAL, SceneType.STREET, SceneType.PORTRAIT)) {
            assertTrue(
                "$scene 不该给竖图提权 16:9",
                "16:9" !in routed(scene, horizonY = 0.35f, landscape = false),
            )
        }
        assertTrue("16:9" in routed(SceneType.GENERAL, horizonY = 0.35f, landscape = true))
    }

    @Test
    fun dynamicRoutingNeverDropsBaselineAspects() {
        for (scene in SceneType.values()) {
            val baseline = ScenePresets.preferredAspects(scene)
            val routed = routed(scene, symmetry = 0f, horizonY = -1f, landscape = false)
            assertTrue("$scene 丢了基线画幅", routed.containsAll(baseline))
        }
    }
}
