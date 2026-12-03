package com.galleryai.composition.ranking

import com.galleryai.composition.api.CompositionIntent
import com.galleryai.composition.api.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortlistSelectorTest {

    @Test
    fun `selectIndices preserves bucket diversity on portrait source using real pixelAspect`() {
        val portraitAspect = 9f / 16f
        val candidates = mutableListOf<FunnelCandidate>()
        var idx = 0
        // 15 REFINE candidates (area >= 0.72, pixelAspect close to 9:16)
        for (i in 0 until 15) {
            candidates += FunnelCandidate(
                index = idx++,
                rect = NormalizedRect(0.02f + i * 0.005f, 0.02f, 0.98f, 0.98f),
                aspectLabel = "9:16",
                stage1Score = 0.90f - i * 0.01f,
                safeToKeep = true,
            )
        }
        // 10 CINEMATIC candidates
        for (i in 0 until 10) {
            candidates += FunnelCandidate(
                index = idx++,
                rect = NormalizedRect(0.0f, 0.25f + i * 0.01f, 1.0f, 0.56f + i * 0.01f),
                aspectLabel = "16:9",
                stage1Score = 0.75f - i * 0.01f,
                safeToKeep = true,
            )
        }
        // 10 FOCUS_TIGHT 1:1 square crops on portrait photo (pixelAspect=1.0 -> normRatio=1.78, MUST stay FOCUS_TIGHT!)
        for (i in 0 until 10) {
            candidates += FunnelCandidate(
                index = idx++,
                rect = NormalizedRect(0.10f, 0.20f + i * 0.01f, 0.90f, 0.65f + i * 0.01f),
                aspectLabel = "1:1",
                stage1Score = 0.70f - i * 0.01f,
                safeToKeep = true,
            )
        }

        val selected = ShortlistSelector.selectIndices(
            candidates,
            originalAspect = portraitAspect,
            maxTotal = 16,
            perBucketQuota = 5,
        )
        assertEquals(16, selected.size)
        val selectedBuckets = selected.map { i -> ShortlistSelector.bucketOf(candidates[i], portraitAspect) }.toSet()
        assertTrue("REFINE bucket should be represented", CompositionIntent.REFINE in selectedBuckets)
        assertTrue("CINEMATIC bucket should be represented", CompositionIntent.CINEMATIC in selectedBuckets)
        assertTrue("FOCUS_TIGHT bucket should be represented", CompositionIntent.FOCUS_TIGHT in selectedBuckets)
    }

    @Test
    fun `selectIndices deprioritizes unsafe candidates`() {
        val list = listOf(
            FunnelCandidate(0, NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f), "4:3", 0.99f, safeToKeep = false),
            FunnelCandidate(1, NormalizedRect(0.0f, 0.15f, 1.0f, 0.75f), "16:9", 0.60f, safeToKeep = true),
            FunnelCandidate(2, NormalizedRect(0.15f, 0.15f, 0.75f, 0.80f), "3:4", 0.55f, safeToKeep = true),
        )
        val picked = ShortlistSelector.selectIndices(list, originalAspect = 4f / 3f, maxTotal = 2, perBucketQuota = 1)
        assertEquals(listOf(1, 2), picked)
    }
}
