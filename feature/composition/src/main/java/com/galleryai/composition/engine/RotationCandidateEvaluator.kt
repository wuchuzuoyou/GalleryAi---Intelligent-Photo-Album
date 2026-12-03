package com.galleryai.composition.engine

import android.graphics.Bitmap
import android.graphics.RectF
import com.galleryai.composition.geometry.InscribedRectSolver
import com.galleryai.composition.model.CompositionScore
import com.galleryai.composition.model.CropSuggestion
import com.galleryai.composition.util.ImageUtils
import com.galleryai.composition.util.rethrowIfCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.abs

/**
 * 旋转拉直候选评估器（§6.1 从 ComposeEngine 抽离）：
 * 仅在检出处于安全范围 `[0.6°, 6.0°]` 的倾角时，对 `-tilt ± 1.5°` 生成 512px 无黑边内接旋转图，
 * 完成 NIMA 批打分与规则精评。
 */
internal object RotationCandidateEvaluator {

    data class Input(
        val scoringSource: Bitmap,
        val origWidth: Int,
        val origHeight: Int,
        val tiltDegrees: Float,
        val adjustedCenterX: Float,
        val adjustedCenterY: Float,
        val subjectBBox: RectF?,
        val subjectMask: FloatArray?,
        val subjectMaskSize: Int,
        val faceBox: RectF?,
        val faceDir: Int,
        val originalComposition: CompositionScore,
        val sceneLabel: String,
    )

    suspend fun evaluate(
        scope: CoroutineScope,
        input: Input,
        nimaScorer: NimaScorer,
        compositionRules: CompositionRules,
        advisor: CompositionAdvisor,
        ruleGate: Semaphore,
        downsample: (Bitmap, Int) -> Bitmap,
        logStage: (String, Throwable) -> Unit,
    ): List<CropSuggestion> {
        val rotationAngles = if (abs(input.tiltDegrees) in InscribedRectSolver.SAFE_MIN_ABS_DEG..InscribedRectSolver.SAFE_MAX_ABS_DEG) {
            listOf(-input.tiltDegrees, -input.tiltDegrees + 1.5f, -input.tiltDegrees - 1.5f)
                .map { it.coerceIn(-InscribedRectSolver.SAFE_MAX_ABS_DEG, InscribedRectSolver.SAFE_MAX_ABS_DEG) }
                .distinctBy { Math.round(it * 10) }
        } else {
            return emptyList()
        }

        val rotSource = downsample(input.scoringSource, 512)
        val rotW = rotSource.width.toFloat()
        val rotH = rotSource.height.toFloat()
        val rotRects = listOf(
            RectF(0f, 0f, 1f, 1f),
            RectF(0.04f, 0.04f, 0.96f, 0.96f),
        )
        data class RotCtx(
            val angle: Float, val bitmap: Bitmap,
            val cx: Float, val cy: Float,
            val bbox: RectF?, val mask: FloatArray?,
            val faceBox: RectF?, val faceDir: Int,
        )
        data class RotCrop(val rect: RectF, val angle: Float, val crop: Bitmap)

        val rotCtxs = rotationAngles.map { angle ->
            scope.async {
                val rotated = ImageUtils.rotateScaleFill(rotSource, angle)
                val (cx, cy) = RotationMath.rotatePointNorm(
                    input.adjustedCenterX, input.adjustedCenterY, angle, rotW, rotH
                )
                val bbox = input.subjectBBox?.let { b ->
                    val r = RotationMath.rotateRectNorm(b.left, b.top, b.right, b.bottom, angle, rotW, rotH)
                    RectF(r[0], r[1], r[2], r[3])
                }
                val fBox = input.faceBox?.let { b ->
                    val r = RotationMath.rotateRectNorm(b.left, b.top, b.right, b.bottom, angle, rotW, rotH)
                    RectF(r[0], r[1], r[2], r[3])
                }
                val mask = if (input.subjectMask != null && input.subjectMaskSize > 0) {
                    RotationMath.rotateMask(input.subjectMask, input.subjectMaskSize, angle)
                } else null
                RotCtx(angle, rotated, cx, cy, bbox, mask, fBox, input.faceDir)
            }
        }.awaitAll()

        val rotCrops = rotCtxs.flatMap { ctx ->
            rotRects.map { rect ->
                scope.async {
                    try {
                        val cx = (rect.left * rotW).toInt().coerceIn(0, rotSource.width - 1)
                        val cy = (rect.top * rotH).toInt().coerceIn(0, rotSource.height - 1)
                        val cw = ((rect.right - rect.left) * rotW).toInt().coerceIn(1, rotSource.width - cx)
                        val ch = ((rect.bottom - rect.top) * rotH).toInt().coerceIn(1, rotSource.height - cy)
                        RotCrop(rect, ctx.angle, Bitmap.createBitmap(ctx.bitmap, cx, cy, cw, ch))
                    } catch (t: Throwable) {
                        t.rethrowIfCancellation()
                        logStage("rot-crop:${ctx.angle}", t); null
                    }
                }
            }
        }.awaitAll().filterNotNull()

        val rotNima = nimaScorer.scoreBatch(rotCrops.map { it.crop })
        rotCrops.forEach { it.crop.recycle() }

        val origAspectLabel = CropGeometry.aspectLabelOfRatio(
            input.origWidth.toFloat() / input.origHeight.coerceAtLeast(1)
        )
        val out = rotCrops.zip(rotNima).map { (rc, nimaOpt) ->
            scope.async {
                val ctx = rotCtxs.first { it.angle == rc.angle }
                ruleGate.withPermit {
                    try {
                        val nima = nimaOpt ?: 0f
                        val nimaOk = nimaOpt != null
                        val compScore = compositionRules.scoreWithCrop(
                            ctx.bitmap, rc.rect, ctx.cx, ctx.cy,
                            ctx.bbox, ctx.mask, input.subjectMaskSize,
                            ctx.faceBox, ctx.faceDir,
                        )
                        val relX = ((ctx.cx - rc.rect.left) / rc.rect.width()).coerceIn(0f, 1f)
                        val relY = ((ctx.cy - rc.rect.top) / rc.rect.height()).coerceIn(0f, 1f)
                        val advice = advisor.advise(
                            subjectCenterX = relX, subjectCenterY = relY,
                            composition = compScore, nimaScore = nima,
                            aspectLabel = origAspectLabel,
                            original = input.originalComposition,
                            sceneLabel = input.sceneLabel,
                            cropAreaFraction = rc.rect.width() * rc.rect.height(),
                        ) + "画面旋转 ${String.format("%+.0f", rc.angle)}°：拉直水平线，倾斜的地平线/建筑线条回到水平。"
                        val faceBoxes = ctx.faceBox?.let {
                            listOf(floatArrayOf(it.left, it.top, it.right, it.bottom))
                        } ?: emptyList()
                        val safety = SubjectProtection.subjectSafety(
                            faceBoxes, ctx.mask, input.subjectMaskSize,
                            rc.rect.left, rc.rect.top, rc.rect.right, rc.rect.bottom,
                        )
                        CropSuggestion(
                            cropRect = rc.rect,
                            nimaScore = nima,
                            compositionScore = compScore,
                            aspectLabel = origAspectLabel,
                            advice = advice,
                            overallScore = advisor.overallScore(nima, compScore, nimaOk),
                            rotationDegrees = rc.angle,
                            nimaAvailable = nimaOk,
                            subjectSafety = safety,
                        )
                    } catch (t: Throwable) {
                        t.rethrowIfCancellation()
                        logStage("rot-candidate:${rc.angle}", t); null
                    }
                }
            }
        }.awaitAll().filterNotNull()

        rotCtxs.forEach { if (it.bitmap !== rotSource) it.bitmap.recycle() }
        if (rotSource !== input.scoringSource) rotSource.recycle()
        return out
    }
}
