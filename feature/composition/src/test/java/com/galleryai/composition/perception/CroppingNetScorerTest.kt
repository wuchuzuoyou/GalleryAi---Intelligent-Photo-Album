package com.galleryai.composition.perception

import com.galleryai.composition.api.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CroppingNetScorerTest {

    @Test
    fun `computeTargetSize aligns short edge near 256 and multiples of 32`() {
        val (w1, h1) = GaicMath.computeTargetSize(4000, 3000)
        assertEquals(0, w1 % 32)
        assertEquals(0, h1 % 32)
        assertEquals(256, h1)
        assertEquals(352, w1)

        val (w2, h2) = GaicMath.computeTargetSize(1080, 2400)
        assertEquals(256, w2)
        assertEquals(512, h2)
    }

    @Test
    fun `relativeRankBoost clamps extremes and preserves ordering`() {
        assertEquals(0f, GaicMath.relativeRankBoost(null, 3.0f), 1e-6f)
        val better = GaicMath.relativeRankBoost(4.1f, 3.2f)
        val worse = GaicMath.relativeRankBoost(2.1f, 3.2f)
        assertTrue("Better crop boost ($better) should be positive", better > 0.05f)
        assertTrue("Worse crop boost ($worse) should be negative", worse < -0.05f)
        assertTrue("Boost must stay bounded <= 0.14f", GaicMath.relativeRankBoost(5.0f, 1.0f) <= 0.14f)
    }

    @Test
    fun `packBoxes maps normalized coordinates inside target bounds`() {
        val packed = GaicMath.packBoxes(
            listOf(NormalizedRect(0f, 0f, 1f, 1f)),
            nw = 384,
            nh = 256,
        )
        assertEquals(0f, packed[0], 1e-4f)
        assertEquals(0f, packed[1], 1e-4f)
        assertEquals(383f, packed[2], 1e-4f)
        assertEquals(255f, packed[3], 1e-4f)
    }
}
