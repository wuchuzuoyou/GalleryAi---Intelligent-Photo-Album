package com.galleryai.composition.geometry

import com.galleryai.composition.api.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.tan

class InscribedRectSolverTest {

    @Test
    fun safeStraightenBandRespectsSubtleAndDutchAngles() {
        assertFalse(InscribedRectSolver.shouldAutoStraighten(0.4f, confidence = 0.9f))
        assertTrue(InscribedRectSolver.shouldAutoStraighten(1.8f, confidence = 0.5f))
        assertTrue(InscribedRectSolver.shouldAutoStraighten(-4.5f, confidence = 0.5f))
        // > 6° 荷兰角不强行拉直
        assertFalse(InscribedRectSolver.shouldAutoStraighten(8.5f, confidence = 0.9f))
        // 置信度不足时不触发
        assertFalse(InscribedRectSolver.shouldAutoStraighten(2.5f, confidence = 0.05f))
    }

    @Test
    fun inscribedScaleShrinksMonotonicallyAndClampsCandidates() {
        val s0 = InscribedRectSolver.maxInscribedScaleInOriginal(4000f, 3000f, 0f)
        val s2 = InscribedRectSolver.maxInscribedScaleInOriginal(4000f, 3000f, 2f)
        val s5 = InscribedRectSolver.maxInscribedScaleInOriginal(4000f, 3000f, 5f)
        assertEquals(1f, s0, 1e-4f)
        assertTrue(s2 < s0 && s5 < s2 && s5 > 0.7f)

        val safe = InscribedRectSolver.safeRectInRotatedCanvas(4f / 3f, 3f)
        val clamped = InscribedRectSolver.clampToSafeRect(
            NormalizedRect(0.0f, 0.0f, 1.0f, 1.0f),
            safe,
        )
        assertTrue(clamped.left >= safe.left - 1e-5f && clamped.right <= safe.right + 1e-5f)
        assertTrue(clamped.top >= safe.top - 1e-5f && clamped.bottom <= safe.bottom + 1e-5f)
    }

    @Test
    fun horizonEstimatorDetectsTiltedHorizonWithinSafeBand() {
        val w = 160
        val h = 120
        val slope = tan(Math.toRadians(3.0)).toFloat()
        val luma = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val horizonY = h * 0.5f + (x - w * 0.5f) * slope
                luma[y * w + x] = if (y < horizonY) 0.85f else 0.25f
            }
        }
        val est = HorizonEstimator.estimateFromLuma(luma, w, h)
        assertTrue("Expected positive confidence, was ${est.confidence}", est.confidence >= 0.14f)
        assertTrue(est.autoStraightenRecommended)
        assertTrue("Expected tilt near ±3°, was ${est.degrees}", abs(abs(est.degrees) - 3.0f) < 1.2f)
    }
}
