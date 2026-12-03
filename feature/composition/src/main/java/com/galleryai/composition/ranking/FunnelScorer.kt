package com.galleryai.composition.ranking

import com.galleryai.composition.api.NormalizedRect
import com.galleryai.composition.engine.CropCandidateGenerator
import com.galleryai.composition.engine.CropGeometry
import com.galleryai.composition.engine.SubjectProtection
import com.galleryai.composition.model.CropSuggestion
import com.galleryai.composition.perception.EdgeClutterAnalyzer
import com.galleryai.composition.perception.GaicMath
import kotlin.math.abs

/**
 * 端侧构图两段式打分器（§6.1 从 ComposeEngine 解耦）：
 * 1. [buildFunnelCandidates]：Stage-1 零裁图快速评定全候选池（GAIC + 几何三分 + 边缘干扰 + 像素余量 + 人体骨架）；
 * 2. [scoreFinalRank]：Stage-2 终选排序分 $S_{\text{local}}(c)$。
 */
internal object FunnelScorer {

    data class Context(
        val imageWidth: Int,
        val imageHeight: Int,
        val subjectCenterX: Float,
        val subjectCenterY: Float,
        val preferredAspects: Set<String>,
        val lumaGrid: EdgeClutterAnalyzer.LumaGrid,
        val faceNorm: NormalizedRect?,
        val faceDir: Int,
        val subjectNormBox: NormalizedRect?,
        val people: List<DetectedPerson>,
        val allFaceBoxes: List<FloatArray>,
        val subjectMask: FloatArray?,
        val subjectMaskSize: Int,
        val sourceMeta: SourceImageMeta,
    )

    fun buildFunnelCandidates(
        candidates: List<CropCandidateGenerator.CropCandidate>,
        gaicScores: List<Float>?,
        originalGaic: Float?,
        ctx: Context,
    ): List<FunnelCandidate> = candidates.mapIndexed { idx, candidate ->
        val r = candidate.rect
        val norm = NormalizedRect(r.left, r.top, r.right, r.bottom)
        val candGaic = gaicScores?.getOrNull(idx)
        val gaicTerm = GaicMath.relativeRankBoost(candGaic, originalGaic)
        val aspectPrior = if (candidate.aspectLabel in ctx.preferredAspects) 0.03f else 0f
        val clutterPenalty = EdgeClutterAnalyzer.analyzeCropBorder(
            ctx.lumaGrid, r.left, r.top, r.right, r.bottom
        ).totalPenalty * 0.055f
        val leadRoom = HardConstraintFilter.leadRoomAdjustment(norm, ctx.faceNorm, ctx.faceDir)
        val pixelOk = HardConstraintFilter.meetsPixelReserve(norm, ctx.sourceMeta)
        val baseSafety = SubjectProtection.subjectSafety(
            ctx.allFaceBoxes,
            ctx.subjectMask,
            ctx.subjectMaskSize,
            r.left, r.top, r.right, r.bottom,
        )
        val poseSafety = HardConstraintFilter.evaluatePeopleSafety(
            crop = norm,
            people = ctx.people,
            subjectBox = ctx.subjectNormBox,
        )
        val safety = minOf(baseSafety, poseSafety)
        val relX = ((ctx.subjectCenterX - r.left) / r.width().coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
        val relY = ((ctx.subjectCenterY - r.top) / r.height().coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
        val distThird = minOf(abs(relX - 1f / 3f), abs(relX - 2f / 3f)) +
            minOf(abs(relY - 1f / 3f), abs(relY - 2f / 3f))
        val thirdsBonus = 0.04f * (1f - distThird * 1.5f).coerceIn(0f, 1f)
        val stage1Score = gaicTerm + aspectPrior - clutterPenalty + leadRoom + thirdsBonus +
            (if (!pixelOk) -0.25f else 0f) +
            (if (safety < 0.85f) -(1f - safety) * 0.25f else 0f)
        FunnelCandidate(
            index = idx,
            rect = norm,
            aspectLabel = candidate.aspectLabel,
            stage1Score = stage1Score,
            safeToKeep = pixelOk && safety >= 0.85f,
        )
    }

    fun scoreFinalRank(
        suggestion: CropSuggestion,
        gaicBoost: Float,
        rotationRankBonus: Float,
        ctx: Context,
        personalPreferenceStore: PersonalPreferenceStore,
    ): Float {
        var score = suggestion.finalScore
        if (suggestion.aspectLabel in ctx.preferredAspects) score += 0.03f
        if (suggestion.rotationDegrees != 0f) score += rotationRankBonus
        score += gaicBoost
        if (suggestion.subjectSafety < 0.85f) {
            score -= (1f - suggestion.subjectSafety) * 0.25f
        }
        val r = suggestion.cropRect
        val norm = NormalizedRect(r.left, r.top, r.right, r.bottom)
        val pxAspect = CropGeometry.pixelAspectRatio(
            r.left, r.top, r.right, r.bottom, ctx.imageWidth, ctx.imageHeight
        )
        if (abs(suggestion.rotationDegrees) < 0.05f) {
            score -= EdgeClutterAnalyzer.analyzeCropBorder(
                ctx.lumaGrid, r.left, r.top, r.right, r.bottom
            ).totalPenalty * 0.055f
            score += HardConstraintFilter.leadRoomAdjustment(norm, ctx.faceNorm, ctx.faceDir)
        }
        if (!HardConstraintFilter.meetsPixelReserve(norm, ctx.sourceMeta)) {
            score -= 0.25f
        }
        score += personalPreferenceStore.scoreOffset(
            rect = norm,
            pixelAspect = pxAspect,
            rotationDegrees = suggestion.rotationDegrees,
            score = suggestion.compositionScore,
            intent = suggestion.intent,
        )
        return score
    }
}
