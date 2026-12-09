package com.galleryai.composition.cloud

import android.content.Context
import android.graphics.Bitmap
import com.galleryai.composition.ai.VisionConfig
import com.galleryai.composition.ai.VisionEnhancer
import com.galleryai.composition.api.CompositionIntent
import com.galleryai.composition.api.CompositionResult
import com.galleryai.composition.api.CropProposal
import com.galleryai.composition.api.ProposalSource
import com.galleryai.composition.model.CropSuggestion
import com.galleryai.composition.util.rethrowIfCancellation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 方案 A：2x2 接触表视觉对比优选结果（纯 Kotlin 结构）。
 */
data class ContactSheetJudgment(
    val keepOriginal: Boolean,
    val bestId: String?,
    val runnerUpId: String?,
    val eliminated: Map<String, String>,
    val summary: String,
    val suggestedAspectIntent: String?,
)

/**
 * 方案 A 云端强 VLM 接触表优选器：
 * 将本地引擎产出的 [Orig + 候选 A/B/C] 拼成 <=1024px 无元数据 2x2 对比图，
 * 仅发起一次相对比较请求选出最优方案与淘汰原因；任何网络/超时/限流异常均无缝保底回退本地结果。
 */
@Singleton
class ContactSheetJudge @Inject constructor(
    @ApplicationContext private val context: Context,
    private val visionEnhancer: VisionEnhancer,
) {

    suspend fun judgeAndRefine(
        originalBitmap: Bitmap,
        localResult: CompositionResult,
        localSuggestions: List<CropSuggestion>,
        budgetMs: Long = VisionConfig.timeoutMs(context).toLong().coerceAtLeast(15_000L),
        onJudgmentJson: ((String) -> Unit)? = null,
    ): Pair<CompositionResult, List<CropSuggestion>> {
        if (localResult.proposals.isEmpty() || localSuggestions.isEmpty()) {
            return localResult to localSuggestions
        }
        return try {
            val candidates = localResult.proposals.take(3)
            val b64 = withContext(Dispatchers.Default) {
                val sheet = CloudPrivacySanitizer.buildContactSheetBitmap(originalBitmap, candidates)
                try {
                    CloudPrivacySanitizer.encodeSanitizedJpegBase64(sheet)
                } finally {
                    sheet.recycle()
                }
            }
            val model = VisionConfig.effectiveModel(context)
            val validIds = candidates.map { it.id }
            android.util.Log.i("ContactSheetJudge", "requesting 2x2 compare model=$model ids=$validIds budget=${budgetMs}ms")
            val json = visionEnhancer.postCustomVisionJson(
                bodyWithThinking = buildRequestBody(model, b64, validIds, disableThinking = true),
                bodyWithoutThinking = buildRequestBody(model, b64, validIds, disableThinking = false),
                budgetMs = budgetMs,
            )
            val judgment = parseJudgmentJson(json)
                ?: run {
                    android.util.Log.w("ContactSheetJudge", "parse failed raw=${json.take(160)}")
                    return localResult.copy(fallbackReason = "云端对比返回格式异常，已保留本地排序") to localSuggestions
                }
            onJudgmentJson?.invoke(json)
            android.util.Log.i(
                "ContactSheetJudge",
                "judge ok: keepOrig=${judgment.keepOriginal} best=${judgment.bestId} runner=${judgment.runnerUpId}"
            )
            applyJudgment(localResult, localSuggestions, judgment)
        } catch (t: kotlinx.coroutines.TimeoutCancellationException) {
            android.util.Log.w("ContactSheetJudge", "timed out after ${budgetMs}ms")
            localResult.copy(fallbackReason = "云端对比超时，已自动回退本地推荐") to localSuggestions
        } catch (t: Throwable) {
            t.rethrowIfCancellation()
            val reason = t.message?.takeIf { it.isNotBlank() } ?: "云端复核超时或不可用"
            android.util.Log.w("ContactSheetJudge", "failed: $reason")
            localResult.copy(fallbackReason = "$reason，已自动回退本地推荐") to localSuggestions
        }
    }

    companion object {

        internal fun buildRequestBody(
            model: String,
            sheetBase64: String,
            candidateIds: List<String>,
            disableThinking: Boolean,
        ): String {
            val idList = candidateIds.joinToString("/")
            val system = "你是一位资深摄影图片编辑，正在看一张 2x2 拼合对比图：左上角是 Orig（原图），其余格子标有 $idList（裁切方案）。" +
                "请做横向视觉对比选择：优先检查是否切到人物肢体关节/头顶、边缘是否残留半个路人或高光杂物、视线前方呼吸感是否合理。" +
                "只输出严格 JSON（不要 markdown 代码块与多余文字）：" +
                "{\"keep_original\":false,\"best_id\":\"A\",\"runner_up_id\":\"B\"," +
                "\"eliminated\":{\"C\":\"一句话具体原因\"}," +
                "\"summary\":\"1~2句具体摄影编辑总评（必须指涉画面元素）\"," +
                "\"suggested_aspect_intent\":\"REFINE|CINEMATIC|FOCUS_TIGHT\"}"

            val userArr = JSONArray().apply {
                put(JSONObject().apply {
                    put("type", "image_url")
                    put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$sheetBase64"))
                })
                put(JSONObject().apply {
                    put("type", "text")
                    put("text", "请对比 Orig 与候选方案 ($idList)，决定是否保留原图(keep_original)，或选出最佳 best_id 与次佳 runner_up_id。")
                })
            }
            val messages = JSONArray().apply {
                put(JSONObject().apply { put("role", "system"); put("content", system) })
                put(JSONObject().apply { put("role", "user"); put("content", userArr) })
            }
            return JSONObject().apply {
                put("model", model)
                put("messages", messages)
                put("temperature", 0.2)
                put("max_tokens", 360)
                if (disableThinking) put("thinking", JSONObject().put("type", "disabled"))
            }.toString()
        }

        internal fun parseJudgmentJson(raw: String): ContactSheetJudgment? = runCatching {
            val obj = JSONObject(raw)
            val keepOrig = obj.optBoolean("keep_original", false)
            val bestId = obj.optString("best_id", "").trim().uppercase().ifBlank { null }
            val runnerUp = obj.optString("runner_up_id", "").trim().uppercase().ifBlank { null }
            val elimObj = obj.optJSONObject("eliminated")
            val elim = buildMap {
                if (elimObj != null) {
                    val keys = elimObj.keys()
                    while (keys.hasNext()) {
                        val rawKey = keys.next()
                        val k = rawKey.trim().uppercase()
                        val vRaw = elimObj.optString(rawKey, "").trim()
                        val v = vRaw.removePrefix(k).removePrefix(k.lowercase())
                            .trimStart(':', '：', ' ', '、', '方', '案')
                            .let { cleaned -> if (cleaned.isBlank()) vRaw else if (vRaw.startsWith("${k}方案")) vRaw else cleaned }
                        if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                    }
                }
            }
            val summary = obj.optString("summary", "").trim()
            val intent = obj.optString("suggested_aspect_intent", "").trim().uppercase().ifBlank { null }
            ContactSheetJudgment(
                keepOriginal = keepOrig,
                bestId = bestId,
                runnerUpId = runnerUp,
                eliminated = elim,
                summary = summary,
                suggestedAspectIntent = intent,
            )
        }.getOrNull()

        internal fun applyCachedJudgment(
            localResult: CompositionResult,
            localSuggestions: List<CropSuggestion>,
            rawJson: String,
        ): Pair<CompositionResult, List<CropSuggestion>>? {
            val judgment = parseJudgmentJson(rawJson) ?: return null
            return applyJudgment(localResult, localSuggestions, judgment)
        }

        internal fun applyJudgment(
            localResult: CompositionResult,
            localSuggestions: List<CropSuggestion>,
            judgment: ContactSheetJudgment,
        ): Pair<CompositionResult, List<CropSuggestion>> {
            val paired = localResult.proposals.zip(localSuggestions).toMutableList()
            if (paired.isEmpty()) {
                return localResult.copy(
                    shouldKeepOriginal = (judgment.keepOriginal || localResult.shouldKeepOriginal) &&
                        localResult.straightenOnlyDegrees == null,
                    cloudEnhanced = true,
                    cloudSummary = judgment.summary.ifBlank { null },
                    eliminatedReasons = judgment.eliminated,
                ) to localSuggestions
            }

            val byId = paired.associateBy { it.first.id.uppercase() }
            val ordered = mutableListOf<Pair<CropProposal, CropSuggestion>>()
            val seen = HashSet<String>()

            fun addId(id: String?, promoted: Boolean) {
                if (id == null) return
                val entry = byId[id.uppercase()] ?: return
                if (!seen.add(entry.first.id.uppercase())) return
                var proposal = entry.first
                var sug = entry.second
                if (promoted) {
                    proposal = proposal.copy(
                        source = ProposalSource.CLOUD_CONTACT_SHEET,
                        shortReason = if (id == judgment.bestId && judgment.summary.isNotBlank()) {
                            judgment.summary
                        } else proposal.shortReason,
                    )
                    sug = sug.copy(
                        proposalSource = ProposalSource.CLOUD_CONTACT_SHEET,
                        advice = if (id == judgment.bestId && judgment.summary.isNotBlank()) {
                            listOf("云端复核优选：${judgment.summary}") + sug.advice
                        } else sug.advice,
                    )
                }
                ordered += proposal to sug
            }

            addId(judgment.bestId, promoted = true)
            addId(judgment.runnerUpId, promoted = true)
            for (item in paired) {
                if (seen.add(item.first.id.uppercase())) {
                    ordered += item
                }
            }

            val updatedResult = localResult.copy(
                shouldKeepOriginal = judgment.keepOriginal && localResult.straightenOnlyDegrees == null,
                straightenOnlyDegrees = localResult.straightenOnlyDegrees,
                proposals = ordered.map { it.first },
                cloudEnhanced = true,
                cloudSummary = judgment.summary.ifBlank { null },
                eliminatedReasons = judgment.eliminated,
                fallbackReason = null,
            )
            return updatedResult to ordered.map { it.second }
        }
    }
}
