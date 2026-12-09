package com.galleryai.composition.ranking

import com.galleryai.composition.api.CompositionIntent
import com.galleryai.composition.api.CompositionResult
import com.galleryai.composition.api.CropProposal
import com.galleryai.composition.api.NormalizedRect
import com.galleryai.composition.api.ProposalSource
import com.galleryai.composition.engine.CropGeometry
import kotlin.math.abs

/**
 * 参与槽位筛选与弃权判定的轻量纯 Kotlin 候选描述。
 */
data class RankedCropCandidate(
    val rect: NormalizedRect,
    val aspectLabel: String,
    val pixelAspect: Float,
    val rotationDegrees: Float,
    val score: Float,
    val rankScore: Float,
    val overallScore: Int,
    val subjectSafety: Float,
    val shortReason: String,
)

/**
 * v2.0 正交三槽位选择器与弃权门控（纯 Kotlin，不依赖 Android Framework，JVM 单测全覆盖）。
 *
 * 1. 按 [CompositionIntent.REFINE]（克制微调）、[CompositionIntent.CINEMATIC]（叙事重构）、
 *    [CompositionIntent.FOCUS_TIGHT]（极简特写）分桶选优；
 * 2. 使用强 IoU 抑制（< 0.65）避免产出近似同质框；
 * 3. 通过弃权门控检查增益阈值：若原图已足够稳健，主动建议保留原图或仅拉平水平。
 */
object DiversitySlotSelector {

    /** 认为裁切能带来明确正向构图收益的最低分差阈值。 */
    const val CROP_ABSTAIN_GAIN = 0.018f

    /** 原图即便未达 68 分，若所有裁切增益均低于此值，仍不强行裁切。 */
    const val MIN_USEFUL_GAIN = 0.006f

    /** 需要提示“建议仅校正水平”的最小倾斜角（度）。 */
    const val STRAIGHTEN_MIN_TILT_DEG = 0.8f

    /** 槽位间的最大允许重叠 IoU（同角度下）。 */
    const val MAX_SLOT_IOU = 0.65f

    private val WIDE_LABELS = setOf("16:9", "2.39:1", "21:9", "3:2", "16:10")
    private val TIGHT_LABELS = setOf("4:5", "3:4", "1:1", "2:3", "9:16")

    data class SelectionOutput(
        val result: CompositionResult,
        val orderedIndices: List<Int>,
        val assignedIntents: List<CompositionIntent>,
    )

    fun selectAndEvaluate(
        candidates: List<RankedCropCandidate>,
        originalScore: Float,
        originalOverallScore: Int,
        originalAspect: Float,
        tiltDegrees: Float,
    ): SelectionOutput {
        if (candidates.isEmpty()) {
            val straightenOnly = if (abs(tiltDegrees) >= STRAIGHTEN_MIN_TILT_DEG) -tiltDegrees else null
            return SelectionOutput(
                result = CompositionResult(
                    shouldKeepOriginal = straightenOnly == null,
                    straightenOnlyDegrees = straightenOnly,
                    proposals = emptyList(),
                ),
                orderedIndices = emptyList(),
                assignedIntents = emptyList(),
            )
        }

        val indexed = candidates.mapIndexed { index, c -> index to c }
        val sortedAll = indexed.sortedByDescending { it.second.rankScore }

        val pickedIndices = mutableListOf<Int>()
        val pickedIntents = mutableListOf<CompositionIntent>()
        val pickedRects = mutableListOf<RankedCropCandidate>()

        fun isDistinctFromPicked(c: RankedCropCandidate): Boolean = pickedRects.none { p ->
            abs(p.rotationDegrees - c.rotationDegrees) < 1.5f &&
                CropGeometry.iou(
                    p.rect.left, p.rect.top, p.rect.right, p.rect.bottom,
                    c.rect.left, c.rect.top, c.rect.right, c.rect.bottom,
                ) >= MAX_SLOT_IOU
        }

        fun pickFor(intent: CompositionIntent, filter: (RankedCropCandidate) -> Boolean, scoreAdjust: (RankedCropCandidate) -> Float) {
            val winner = sortedAll
                .filter { (_, c) ->
                    c.score > originalScore &&
                        c.overallScore >= originalOverallScore &&
                        filter(c) &&
                        isDistinctFromPicked(c)
                }
                .maxByOrNull { (_, c) -> scoreAdjust(c) }
                ?: return
            pickedIndices += winner.first
            pickedIntents += intent
            pickedRects += winner.second
        }

        // 1) 克制微调：大面积保留(>= 0.72, 优先 >= 0.78)，贴近原图比例；原图本身端正(<0.8°)时不选大角歪斜框
        val imageIsLevel = abs(tiltDegrees) < STRAIGHTEN_MIN_TILT_DEG
        pickFor(
            intent = CompositionIntent.REFINE,
            filter = { c -> c.rect.area >= 0.72f && (!imageIsLevel || abs(c.rotationDegrees) < 0.5f) },
            scoreAdjust = { c ->
                val areaBonus = if (c.rect.area >= 0.78f) 0.025f else 0f
                val aspectPenalty = abs(c.pixelAspect - originalAspect).coerceAtMost(1f) * 0.02f
                c.rankScore + areaBonus - aspectPenalty
            },
        )

        // 2) 叙事重构（电影感宽幅）：优先 16:9 / 2.39:1 / 3:2 或明显横幅延展
        pickFor(
            intent = CompositionIntent.CINEMATIC,
            filter = { c ->
                c.aspectLabel in WIDE_LABELS || c.pixelAspect >= maxOf(1.44f, originalAspect * 1.12f)
            },
            scoreAdjust = { c ->
                val wideBonus = if (c.aspectLabel == "16:9" || c.aspectLabel == "2.39:1") 0.02f else 0f
                c.rankScore + wideBonus
            },
        )

        // 3) 极简特写（二次构图）：裁剪力度更大(area <= 0.75 或紧凑画幅)且必须严格保护主体/关节完整
        pickFor(
            intent = CompositionIntent.FOCUS_TIGHT,
            filter = { c ->
                c.subjectSafety >= 0.90f &&
                    (c.rect.area <= 0.75f || (c.aspectLabel in TIGHT_LABELS && c.rect.area <= 0.86f))
            },
            scoreAdjust = { c ->
                val focusBonus = if (c.rect.area in 0.30f..0.68f) 0.02f else 0f
                c.rankScore + focusBonus
            },
        )

        // 若三槽位均有约束空缺，在剩余高质量且正交(IoU < 0.65)候选中补齐（至多 3 个）
        if (pickedIndices.size < 3) {
            for ((idx, c) in sortedAll) {
                if (pickedIndices.size >= 3) break
                if (idx in pickedIndices || c.score <= originalScore || c.overallScore < originalOverallScore || c.subjectSafety < 0.85f) continue
                if (!isDistinctFromPicked(c)) continue
                val fallbackIntent = inferIntent(c, originalAspect, pickedIntents)
                pickedIndices += idx
                pickedIntents += fallbackIntent
                pickedRects += c
            }
        }

        // 弃权门控判定：仅统计展示分与排序分均不劣于原图的有效候选
        val bestCropGain = sortedAll
            .filter { (_, c) ->
                (c.rect.area < 0.96f || abs(c.rotationDegrees) < 0.05f) &&
                    c.overallScore >= originalOverallScore
            }
            .maxOfOrNull { (_, c) -> c.score - originalScore }
            ?: 0f

        val significantTilt = abs(tiltDegrees) >= STRAIGHTEN_MIN_TILT_DEG
        val origIsStrong = originalOverallScore >= 68
        val cropGainWeak = pickedIndices.isEmpty() ||
            (origIsStrong && bestCropGain < CROP_ABSTAIN_GAIN) ||
            bestCropGain < MIN_USEFUL_GAIN

        val straightenOnlyDegrees = if (significantTilt && cropGainWeak) -tiltDegrees else null
        val shouldKeepOriginal = !significantTilt && cropGainWeak

        val slotIds = listOf("A", "B", "C")
        val proposals = pickedIndices.mapIndexed { pos, idx ->
            val c = candidates[idx]
            CropProposal(
                id = slotIds.getOrElse(pos) { "P${pos + 1}" },
                intent = pickedIntents[pos],
                rotationDegrees = c.rotationDegrees,
                normalizedRect = c.rect,
                aspectLabel = c.aspectLabel,
                score = c.score,
                gainOverOriginal = c.score - originalScore,
                overallScore = c.overallScore,
                source = ProposalSource.LOCAL_ENGINE,
                shortReason = c.shortReason,
            )
        }

        return SelectionOutput(
            result = CompositionResult(
                shouldKeepOriginal = shouldKeepOriginal,
                straightenOnlyDegrees = straightenOnlyDegrees,
                proposals = proposals,
                cloudEnhanced = false,
            ),
            orderedIndices = pickedIndices,
            assignedIntents = pickedIntents,
        )
    }

    private fun inferIntent(
        candidate: RankedCropCandidate,
        originalAspect: Float,
        alreadyPicked: List<CompositionIntent>,
    ): CompositionIntent {
        val wide = candidate.aspectLabel in WIDE_LABELS || candidate.pixelAspect >= maxOf(1.44f, originalAspect * 1.12f)
        val allowTight = candidate.subjectSafety >= 0.90f
        val candidatesOrder = when {
            wide -> listOf(CompositionIntent.CINEMATIC, CompositionIntent.REFINE) +
                if (allowTight) listOf(CompositionIntent.FOCUS_TIGHT) else emptyList()
            candidate.rect.area <= 0.72f && allowTight ->
                listOf(CompositionIntent.FOCUS_TIGHT, CompositionIntent.REFINE, CompositionIntent.CINEMATIC)
            else -> listOf(CompositionIntent.REFINE, CompositionIntent.CINEMATIC) +
                if (allowTight) listOf(CompositionIntent.FOCUS_TIGHT) else emptyList()
        }
        return candidatesOrder.firstOrNull { it !in alreadyPicked } ?: candidatesOrder.first()
    }
}
