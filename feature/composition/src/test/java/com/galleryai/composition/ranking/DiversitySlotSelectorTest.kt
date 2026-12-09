package com.galleryai.composition.ranking

import com.galleryai.composition.api.CompositionIntent
import com.galleryai.composition.api.NormalizedRect
import com.galleryai.composition.engine.CropGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiversitySlotSelectorTest {

    private fun cand(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        aspectLabel: String,
        pixelAspect: Float,
        score: Float,
        overall: Int = 72,
        rot: Float = 0f,
        safety: Float = 1f,
        reason: String = "test",
    ) = RankedCropCandidate(
        rect = NormalizedRect(left, top, right, bottom),
        aspectLabel = aspectLabel,
        pixelAspect = pixelAspect,
        rotationDegrees = rot,
        score = score,
        rankScore = score,
        overallScore = overall,
        subjectSafety = safety,
        shortReason = reason,
    )

    @Test
    fun selectsThreeOrthogonalSlotsWithIouBelowThreshold() {
        val pool = listOf(
            // 克制微调(大面积保留 85%)
            cand(0.05f, 0.05f, 0.96f, 0.96f, "4:3", 4f / 3f, score = 0.72f),
            // 与微调近似的高重叠框(应被 IoU<0.65 过滤)
            cand(0.06f, 0.06f, 0.95f, 0.95f, "4:3", 4f / 3f, score = 0.715f),
            // 叙事重构(16:9 宽幅)
            cand(0.0f, 0.25f, 1.0f, 0.75f, "16:9", 16f / 9f, score = 0.74f),
            // 极简特写(紧致 4:5，高主体安全)
            cand(0.55f, 0.45f, 0.95f, 0.95f, "4:5", 0.8f, score = 0.73f, safety = 1f),
        )

        val out = DiversitySlotSelector.selectAndEvaluate(
            candidates = pool,
            originalScore = 0.65f,
            originalOverallScore = 62,
            originalAspect = 4f / 3f,
            tiltDegrees = 0.2f,
        )

        assertFalse(out.result.shouldKeepOriginal)
        assertNull(out.result.straightenOnlyDegrees)
        assertEquals(
            listOf(
                CompositionIntent.REFINE,
                CompositionIntent.CINEMATIC,
                CompositionIntent.FOCUS_TIGHT,
            ),
            out.assignedIntents,
        )
        assertEquals(3, out.result.proposals.size)
        // 任意同角度槽位之间 IoU < 0.65
        val rects = out.result.proposals.map { it.normalizedRect }
        for (i in rects.indices) {
            for (j in i + 1 until rects.size) {
                val iou = CropGeometry.iou(
                    rects[i].left, rects[i].top, rects[i].right, rects[i].bottom,
                    rects[j].left, rects[j].top, rects[j].right, rects[j].bottom,
                )
                assertTrue("Expected IoU < 0.65, was $iou", iou < DiversitySlotSelector.MAX_SLOT_IOU)
            }
        }
    }

    @Test
    fun tightSlotRejectsUnsafeJointChopCandidate() {
        val pool = listOf(
            // 唯一特写框触发了主体保护惩罚 (safety = 0.70 < 0.90)，不能放进 FOCUS_TIGHT
            cand(0.1f, 0.1f, 0.6f, 0.6f, "4:5", 0.8f, score = 0.78f, safety = 0.70f),
        )
        val out = DiversitySlotSelector.selectAndEvaluate(
            candidates = pool,
            originalScore = 0.60f,
            originalOverallScore = 58,
            originalAspect = 4f / 3f,
            tiltDegrees = 0f,
        )
        assertTrue(out.assignedIntents.none { it == CompositionIntent.FOCUS_TIGHT })
    }

    @Test
    fun triggersAbstentionKeepOriginalWhenGainTinyOnStrongPhoto() {
        val pool = listOf(
            cand(0.03f, 0.03f, 0.97f, 0.97f, "4:3", 4f / 3f, score = 0.758f, overall = 76),
        )
        val out = DiversitySlotSelector.selectAndEvaluate(
            candidates = pool,
            originalScore = 0.750f,
            originalOverallScore = 75,
            originalAspect = 4f / 3f,
            tiltDegrees = 0.3f,
        )
        assertTrue(out.result.shouldKeepOriginal)
        assertNull(out.result.straightenOnlyDegrees)
        assertEquals(1, out.result.proposals.size) // 备选方案仍保留在抽屉中
    }

    @Test
    fun triggersStraightenOnlyWhenTiltedAndCropGainWeak() {
        val pool = listOf(
            cand(0f, 0f, 1f, 1f, "4:3", 4f / 3f, score = 0.755f, rot = -2.4f),
        )
        val out = DiversitySlotSelector.selectAndEvaluate(
            candidates = pool,
            originalScore = 0.750f,
            originalOverallScore = 72,
            originalAspect = 4f / 3f,
            tiltDegrees = 2.4f,
        )
        assertFalse(out.result.shouldKeepOriginal)
        assertNotNull(out.result.straightenOnlyDegrees)
        assertEquals(-2.4f, out.result.straightenOnlyDegrees!!, 0.01f)
    }

    @Test
    fun refineRejectsCrookedRotationWhenImageIsLevel() {
        val pool = listOf(
            // 原图水平端正时，一个意外得高分的 -12° 倾斜框不能进入 REFINE
            cand(0f, 0f, 1f, 1f, "4:3", 4f / 3f, score = 0.80f, rot = -12f),
            cand(0.04f, 0.04f, 0.96f, 0.96f, "4:3", 4f / 3f, score = 0.72f, rot = 0f),
        )
        val out = DiversitySlotSelector.selectAndEvaluate(
            candidates = pool,
            originalScore = 0.65f,
            originalOverallScore = 60,
            originalAspect = 4f / 3f,
            tiltDegrees = 0.1f,
        )
        val refine = out.result.proposals.firstOrNull { it.intent == CompositionIntent.REFINE }
        assertNotNull(refine)
        assertEquals(0f, refine!!.rotationDegrees, 0.01f)
    }

    @Test
    fun rejectsCandidateWhoseDisplayOverallDropsBelowOriginal() {
        val pool = listOf(
            cand(0.05f, 0.05f, 0.90f, 0.90f, "4:3", 4f / 3f, score = 0.78f, overall = 49),
            cand(0.10f, 0.10f, 0.85f, 0.85f, "3:4", 3f / 4f, score = 0.76f, overall = 46),
        )
        val out = DiversitySlotSelector.selectAndEvaluate(
            candidates = pool,
            originalScore = 0.70f,
            originalOverallScore = 53,
            originalAspect = 4f / 3f,
            tiltDegrees = 0.1f,
        )
        assertTrue(out.result.shouldKeepOriginal)
        assertTrue(out.result.proposals.isEmpty())
    }
}
