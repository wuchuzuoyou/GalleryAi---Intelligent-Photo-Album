package com.galleryai.composition.ranking

import com.galleryai.composition.api.CompositionIntent
import com.galleryai.composition.api.NormalizedRect
import com.galleryai.composition.engine.lut.LutCatalog
import com.galleryai.composition.engine.lut.LutRecommendation
import com.galleryai.composition.model.CompositionScore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PersonalPreferenceStoreTest {

    @Test
    fun coldStartReturnsZeroBeforeThirtyPairsAndRespectsAmplitudeClamp() {
        val compactRect = NormalizedRect(0.2f, 0.2f, 0.8f, 0.8f) // compact area = 0.36
        val wideRect = NormalizedRect(0.02f, 0.02f, 0.98f, 0.98f) // spacious area = 0.92
        val compFeat = BradleyTerryModel.featureVector(
            compactRect, pixelAspect = 0.8f, rotationDegrees = 0f,
            score = CompositionScore(), intent = CompositionIntent.FOCUS_TIGHT,
        )
        val wideFeat = BradleyTerryModel.featureVector(
            wideRect, pixelAspect = 1.77f, rotationDegrees = 0f,
            score = CompositionScore(), intent = CompositionIntent.REFINE,
        )
        val weights = FloatArray(BradleyTerryModel.FEATURE_DIM)

        // 29 组以内必须保持冷启动安全值 0f
        repeat(29) {
            BradleyTerryModel.sgdUpdate(weights, winFeatures = compFeat, loseFeatures = wideFeat)
        }
        assertEquals(0f, BradleyTerryModel.scoreOffset(weights, pairCount = 29, compFeat), 1e-6f)

        // 超过 30 组后应显著偏向紧凑特写、略压低宽松保留，但绝对值严守 [-0.15, +0.15]
        repeat(15) {
            BradleyTerryModel.sgdUpdate(weights, winFeatures = compFeat, loseFeatures = wideFeat, importance = 1.5f)
        }
        val compactOffset = BradleyTerryModel.scoreOffset(weights, pairCount = 44, compFeat)
        val wideOffset = BradleyTerryModel.scoreOffset(weights, pairCount = 44, wideFeat)
        assertTrue("Compact preference should be positive, was $compactOffset", compactOffset > 0.02f)
        assertTrue("Wide preference should be lower, was $wideOffset", compactOffset > wideOffset)
        assertTrue(abs(compactOffset) <= BradleyTerryModel.MAX_USER_OFFSET + 1e-5f)
        assertTrue(abs(wideOffset) <= BradleyTerryModel.MAX_USER_OFFSET + 1e-5f)
    }

    @Test
    fun lutSynergySuggestsMatchingCinematicFilmLut() {
        val stdKodak = LutCatalog.ALL.first { it.id == "kodak_std_classic" }
        val cineFuji = LutCatalog.ALL.first { it.id == "fuji_eterna_cine" }
        val clean = LutRecommendation(
            profile = stdKodak,
            strength = 0.7f,
            matchScore = 0.85f,
            scoreDelta = 0.02f,
            rankScore = 0.85f,
            reason = "test",
        )
        val cine = LutRecommendation(
            profile = cineFuji,
            strength = 0.8f,
            matchScore = 0.78f,
            scoreDelta = 0.03f,
            rankScore = 0.78f,
            reason = "test",
        )
        val hint = BradleyTerryModel.lutSynergyHint(CompositionIntent.CINEMATIC, listOf(clean, cine))
        assertNotNull(hint)
        assertTrue("Expected movie/film LUT fuji_eterna_cine, got $hint", hint!!.contains(cineFuji.displayName))
    }
}
