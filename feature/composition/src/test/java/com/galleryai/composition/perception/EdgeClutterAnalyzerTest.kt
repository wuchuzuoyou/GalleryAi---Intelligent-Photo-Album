package com.galleryai.composition.perception

import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeClutterAnalyzerTest {

    @Test
    fun cleanBorderProducesNearZeroClutterWhileBrightGlarePenalizes() {
        val w = 100
        val h = 100
        val cleanLuma = FloatArray(w * h) { 0.45f }
        val clean = EdgeClutterAnalyzer.analyzeCropBorder(
            EdgeClutterAnalyzer.LumaGrid(w, h, cleanLuma),
            0.1f, 0.1f, 0.9f, 0.9f,
        )
        assertTrue("Clean border expected <= 0.01, was ${clean.totalPenalty}", clean.totalPenalty <= 0.01f)

        // 在右边缘 4% 窄带上注入刺眼孤立高光斑(亮度 0.98)
        val dirtyLuma = cleanLuma.copyOf()
        for (y in 20 until 80) {
            for (x in 89 until 91) {
                dirtyLuma[y * w + x] = 0.98f
            }
        }
        val dirty = EdgeClutterAnalyzer.analyzeCropBorder(
            EdgeClutterAnalyzer.LumaGrid(w, h, dirtyLuma),
            0.1f, 0.1f, 0.9f, 0.9f,
        )
        assertTrue("Dirty glare energy expected > 0.25, was ${dirty.glareEnergy}", dirty.glareEnergy > 0.25f)
        assertTrue("Dirty cut energy expected > 0.05, was ${dirty.gradientCutEnergy}", dirty.gradientCutEnergy > 0.05f)
        assertTrue("Dirty total expected > clean", dirty.totalPenalty > clean.totalPenalty + 0.15f)
    }
}
