package com.galleryai.composition.cloud

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.galleryai.composition.ai.VisionConfig
import com.galleryai.composition.ai.VisionCrop
import com.galleryai.composition.ai.VisionEnhancer
import com.galleryai.composition.api.CompositionIntent
import com.galleryai.composition.api.NormalizedRect
import com.galleryai.composition.api.ProposalSource
import com.galleryai.composition.engine.ComposeEngine
import com.galleryai.composition.engine.CropGeometry
import com.galleryai.composition.model.CropSuggestion
import com.galleryai.composition.ranking.HardConstraintFilter
import com.galleryai.composition.ranking.SourceImageMeta
import com.galleryai.composition.util.rethrowIfCancellation
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * 方案 B：Grounding-First 云端语义定位结果（归一化 0~1000 原图坐标解析）。
 */
data class GroundingProposal(
    val primarySubject: NormalizedRect?,
    val recommendedCrop: NormalizedRect,
    val distractors: List<String>,
    val reason: String,
)

/**
 * 方案 B：云端语义定位 + 本地像素级吸附精炼器（Phase 3 §4.2）：
 * - 云端负责看懂多主体、叙事陪衬物与边缘干扰物，输出 `[ymin, xmin, ymax, xmax]`（0~1000 尺度）；
 * - 端侧负责将粗框吸附至标准画幅、校验像素余量下限 A_min 与关节/主体保护底线，再经本地引擎精排打分。
 */
@Singleton
class GroundingRefiner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val visionEnhancer: VisionEnhancer,
) {

    suspend fun locateAndRefine(
        bitmap: Bitmap,
        engine: ComposeEngine,
        sourceMeta: SourceImageMeta?,
        preferredAspects: Set<String> = emptySet(),
        budgetMs: Long = VisionConfig.timeoutMs(context).toLong().coerceAtLeast(15_000L),
    ): CropSuggestion? {
        return try {
            val b64 = CloudPrivacySanitizer.encodeSanitizedJpegBase64(bitmap)
            val model = VisionConfig.effectiveModel(context)
            val json = visionEnhancer.postCustomVisionJson(
                bodyWithThinking = buildRequestBody(model, b64, disableThinking = true),
                bodyWithoutThinking = buildRequestBody(model, b64, disableThinking = false),
                budgetMs = budgetMs,
            )
            val parsed = parseGroundingJson(json) ?: return null
            val snapped = snapToStandardAspect(
                raw = parsed.recommendedCrop,
                imageWidth = bitmap.width,
                imageHeight = bitmap.height,
                sourceMeta = sourceMeta,
                preferredAspects = preferredAspects,
            )
            val reasonText = buildString {
                if (parsed.reason.isNotBlank()) append(parsed.reason)
                if (parsed.distractors.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append("已避开干扰: ")
                    append(parsed.distractors.take(2).joinToString("、"))
                }
            }.ifBlank { "云端语义定位重构" }

            val scored = engine.scoreExternalCrops(
                bitmap,
                listOf(
                    VisionCrop(
                        left = snapped.left,
                        top = snapped.top,
                        right = snapped.right,
                        bottom = snapped.bottom,
                        reason = reasonText,
                    )
                ),
            ).firstOrNull() ?: return null

            val area = snapped.area
            val inferredIntent = when {
                area >= 0.72f -> CompositionIntent.REFINE
                scored.aspectLabel in setOf("16:9", "2.39:1", "3:2") -> CompositionIntent.CINEMATIC
                else -> CompositionIntent.FOCUS_TIGHT
            }
            scored.copy(
                cropRect = RectF(snapped.left, snapped.top, snapped.right, snapped.bottom),
                intent = inferredIntent,
                proposalSource = ProposalSource.CLOUD_GROUNDING,
                source = "ai_grounding",
            )
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            null
        } catch (t: Throwable) {
            t.rethrowIfCancellation()
            null
        }
    }

    companion object {

        internal fun buildRequestBody(
            model: String,
            imageB64: String,
            disableThinking: Boolean,
        ): String {
            val sys = "你是视觉构图定位专家。分析图片中的主体、叙事陪衬物与边缘干扰物，" +
                "使用 0 到 1000 归一化坐标 [ymin, xmin, ymax, xmax] 返回最合理的构图裁切方案。" +
                "严禁切到人物头顶或四肢关节。只输出严格 JSON：" +
                "{\"primary_subject\":[ymin,xmin,ymax,xmax]," +
                "\"distractors\":[\"干扰物描述\"]," +
                "\"recommended_crop\":[ymin,xmin,ymax,xmax]," +
                "\"reason\":\"1句具体构图取舍说明\"}"

            val userArr = JSONArray().apply {
                put(JSONObject().apply {
                    put("type", "image_url")
                    put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$imageB64"))
                })
                put(JSONObject().apply {
                    put("type", "text")
                    put("text", "请输出 primary_subject、distractors 与推荐构图区域 recommended_crop（[ymin,xmin,ymax,xmax], 0..1000）。")
                })
            }
            val messages = JSONArray().apply {
                put(JSONObject().apply { put("role", "system"); put("content", sys) })
                put(JSONObject().apply { put("role", "user"); put("content", userArr) })
            }
            return JSONObject().apply {
                put("model", model)
                put("messages", messages)
                put("temperature", 0.2)
                put("max_tokens", 320)
                if (disableThinking) put("thinking", JSONObject().put("type", "disabled"))
            }.toString()
        }

        /** 解析 `[ymin, xmin, ymax, xmax]`（0~1000 尺度）为 [NormalizedRect]。 */
        internal fun parseBox1000(arr: JSONArray?): NormalizedRect? {
            if (arr == null || arr.length() < 4) return null
            val yMin = (arr.optDouble(0, Double.NaN).toFloat() / 1000f).coerceIn(0f, 1f)
            val xMin = (arr.optDouble(1, Double.NaN).toFloat() / 1000f).coerceIn(0f, 1f)
            val yMax = (arr.optDouble(2, Double.NaN).toFloat() / 1000f).coerceIn(0f, 1f)
            val xMax = (arr.optDouble(3, Double.NaN).toFloat() / 1000f).coerceIn(0f, 1f)
            if (yMin.isNaN() || xMin.isNaN() || yMax.isNaN() || xMax.isNaN()) return null
            if (xMax - xMin < 0.15f || yMax - yMin < 0.15f) return null
            return NormalizedRect(xMin, yMin, xMax, yMax)
        }

        internal fun parseGroundingJson(raw: String): GroundingProposal? = runCatching {
            val obj = JSONObject(raw)
            val crop = parseBox1000(obj.optJSONArray("recommended_crop")) ?: return null
            val primary = parseBox1000(obj.optJSONArray("primary_subject"))
            val distArr = obj.optJSONArray("distractors")
            val distractors = buildList {
                if (distArr != null) {
                    for (i in 0 until distArr.length()) {
                        val s = distArr.optString(i, "").trim()
                        if (s.isNotBlank()) add(s)
                    }
                }
            }
            val reason = obj.optString("reason", "").trim()
            GroundingProposal(primary, crop, distractors, reason)
        }.getOrNull()

        /**
         * 将云端粗框吸附到最邻近的标准摄影画幅，并确保满足最小像素余量 A_min。
         */
        internal fun snapToStandardAspect(
            raw: NormalizedRect,
            imageWidth: Int,
            imageHeight: Int,
            sourceMeta: SourceImageMeta? = null,
            preferredAspects: Set<String> = emptySet(),
        ): NormalizedRect {
            val imgAspect = imageWidth.toFloat() / imageHeight.coerceAtLeast(1)
            val rawPixelAspect = CropGeometry.pixelAspectRatio(
                raw.left, raw.top, raw.right, raw.bottom, imageWidth, imageHeight
            )
            val standardRatios = listOf(
                4f / 3f to "4:3",
                3f / 2f to "3:2",
                16f / 9f to "16:9",
                1f to "1:1",
                4f / 5f to "4:5",
                3f / 4f to "3:4",
                2f / 3f to "2:3",
            )
            val chosen = standardRatios.minByOrNull { (r, label) ->
                val bonus = if (label in preferredAspects) -0.04f else 0f
                abs(r - rawPixelAspect) + bonus
            }?.first ?: rawPixelAspect

            // 以云端框中心为锚点，按 chosen 像素比例构造紧贴外框并夹紧在 [0, 1]
            val cx = (raw.left + raw.right) / 2f
            val cy = (raw.top + raw.bottom) / 2f
            val normRatio = chosen / imgAspect

            var w = raw.width
            var h = raw.height
            if (w / h.coerceAtLeast(1e-4f) > normRatio) {
                h = (w / normRatio).coerceAtMost(1f)
                w = (h * normRatio).coerceAtMost(1f)
            } else {
                w = (h * normRatio).coerceAtMost(1f)
                h = (w / normRatio).coerceAtMost(1f)
            }

            // 遵守源图最小像素余量下限
            if (sourceMeta != null && !HardConstraintFilter.meetsPixelReserve(
                    NormalizedRect(0f, 0f, w, h),
                    sourceMeta,
                )
            ) {
                val minArea = HardConstraintFilter.minAllowedCropArea(sourceMeta)
                val curArea = (w * h).coerceAtLeast(1e-4f)
                if (curArea < minArea) {
                    val scale = kotlin.math.sqrt(minArea / curArea)
                    val maxScale = minOf(1f / w, 1f / h)
                    val applied = minOf(scale, maxScale)
                    w = (w * applied).coerceAtMost(1f)
                    h = (h * applied).coerceAtMost(1f)
                }
            }

            val left = (cx - w / 2f).coerceIn(0f, (1f - w).coerceAtLeast(0f))
            val top = (cy - h / 2f).coerceIn(0f, (1f - h).coerceAtLeast(0f))
            return NormalizedRect(left, top, (left + w).coerceAtMost(1f), (top + h).coerceAtMost(1f))
        }
    }
}
