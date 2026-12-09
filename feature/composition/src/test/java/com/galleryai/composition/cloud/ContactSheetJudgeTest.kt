package com.galleryai.composition.cloud

import android.graphics.RectF
import com.galleryai.composition.api.CompositionIntent
import com.galleryai.composition.api.CompositionResult
import com.galleryai.composition.api.CropProposal
import com.galleryai.composition.api.NormalizedRect
import com.galleryai.composition.api.ProposalSource
import com.galleryai.composition.model.CompositionScore
import com.galleryai.composition.model.CropSuggestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactSheetJudgeTest {

    @Test
    fun parsesContactSheetJsonWithLowercaseIdsAndEliminations() {
        val raw = """
            {
              "keep_original": false,
              "best_id": "b",
              "runner_up_id": "a",
              "eliminated": {
                "c": "右侧边缘残留半个路人"
              },
              "summary": "B 方案去除边缘杂牌并保持街道纵深。",
              "suggested_aspect_intent": "cinematic"
            }
        """.trimIndent()

        val parsed = ContactSheetJudge.parseJudgmentJson(raw)
        assertNotNull(parsed)
        assertFalse(parsed!!.keepOriginal)
        assertEquals("B", parsed.bestId)
        assertEquals("A", parsed.runnerUpId)
        assertEquals("右侧边缘残留半个路人", parsed.eliminated["C"])
        assertEquals("CINEMATIC", parsed.suggestedAspectIntent)
    }

    @Test
    fun applyJudgmentPromotesBestAndRunnerUpWithCloudSource() {
        val proposals = listOf("A", "B", "C").mapIndexed { idx, id ->
            CropProposal(
                id = id,
                intent = CompositionIntent.entries[idx],
                rotationDegrees = 0f,
                normalizedRect = NormalizedRect(0.1f * idx, 0.1f, 0.9f, 0.9f),
                aspectLabel = "4:3",
                score = 0.7f - idx * 0.02f,
                gainOverOriginal = 0.05f,
                overallScore = 75 - idx * 3,
                source = ProposalSource.LOCAL_ENGINE,
                shortReason = "local $id",
            )
        }
        val suggestions = proposals.map {
            CropSuggestion(
                cropRect = RectF(0f, 0f, 1f, 1f),
                nimaScore = 6.5f,
                compositionScore = CompositionScore(),
                aspectLabel = it.aspectLabel,
                advice = listOf(it.shortReason),
                overallScore = it.overallScore,
                intent = it.intent,
            )
        }
        val localResult = CompositionResult(
            shouldKeepOriginal = false,
            proposals = proposals,
        )
        val judgment = ContactSheetJudgment(
            keepOriginal = false,
            bestId = "B",
            runnerUpId = "C",
            eliminated = mapOf("A" to "裁切太紧"),
            summary = "B 方案主体视线留白更自然",
            suggestedAspectIntent = "CINEMATIC",
        )

        val (updatedResult, updatedSuggestions) =
            ContactSheetJudge.applyJudgment(localResult, suggestions, judgment)

        assertTrue(updatedResult.cloudEnhanced)
        assertEquals(listOf("B", "C", "A"), updatedResult.proposals.map { it.id })
        assertEquals(ProposalSource.CLOUD_CONTACT_SHEET, updatedResult.proposals[0].source)
        assertEquals(ProposalSource.CLOUD_CONTACT_SHEET, updatedResult.proposals[1].source)
        assertEquals(ProposalSource.LOCAL_ENGINE, updatedResult.proposals[2].source)
        assertEquals(ProposalSource.CLOUD_CONTACT_SHEET, updatedSuggestions[0].proposalSource)
        assertTrue(updatedSuggestions[0].advice.first().contains("B 方案主体视线留白更自然"))
    }

    @Test
    fun keepOriginalDoesNotEraseDetectedStraightenHintAndCachedJsonReplays() {
        val proposal = CropProposal(
            id = "A",
            intent = CompositionIntent.REFINE,
            rotationDegrees = -2.4f,
            normalizedRect = NormalizedRect(0.02f, 0.02f, 0.98f, 0.98f),
            aspectLabel = "4:3",
            score = 0.75f,
            gainOverOriginal = 0.01f,
            overallScore = 72,
            source = ProposalSource.LOCAL_ENGINE,
            shortReason = "local",
        )
        val sug = CropSuggestion(
            cropRect = RectF(0.02f, 0.02f, 0.98f, 0.98f),
            nimaScore = 6.5f,
            compositionScore = CompositionScore(),
            aspectLabel = "4:3",
            advice = listOf("local"),
            overallScore = 72,
            rotationDegrees = -2.4f,
            intent = CompositionIntent.REFINE,
        )
        val localResult = CompositionResult(
            shouldKeepOriginal = false,
            straightenOnlyDegrees = -2.4f,
            proposals = listOf(proposal),
        )
        val rawJson = """
            {
              "keep_original": true,
              "best_id": "A",
              "eliminated": {},
              "summary": "原构图无需大幅裁剪"
            }
        """.trimIndent()
        val replayed = ContactSheetJudge.applyCachedJudgment(localResult, listOf(sug), rawJson)
        assertNotNull(replayed)
        assertFalse(replayed!!.first.shouldKeepOriginal)
        assertEquals(-2.4f, replayed.first.straightenOnlyDegrees!!, 0.01f)
        assertTrue(replayed.first.cloudEnhanced)
    }
}
