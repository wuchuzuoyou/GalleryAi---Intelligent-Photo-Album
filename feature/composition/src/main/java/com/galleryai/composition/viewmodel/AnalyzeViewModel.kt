package com.galleryai.composition.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galleryai.composition.ai.VisionConfig
import com.galleryai.composition.ai.VisionEnhancer
import com.galleryai.composition.ai.VisionEnhancement
import com.galleryai.composition.api.CompositionCloudMode
import com.galleryai.composition.api.CropProposal
import com.galleryai.composition.api.NormalizedRect
import com.galleryai.composition.api.ProposalSource
import com.galleryai.composition.cloud.ContactSheetJudge
import com.galleryai.composition.cloud.GroundingRefiner
import com.galleryai.composition.engine.ComposeEngine
import com.galleryai.composition.model.AnalysisResult
import com.galleryai.composition.ranking.SourceImageMeta
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

    sealed class AnalyzeState {
        data object Idle : AnalyzeState()
        data object Loading : AnalyzeState()
        data class Success(
            val result: AnalysisResult,
            val preview: Bitmap,
            /** 已配置增强模式:分析完成即置 true,云端结果到达或失败后置 false */
            val enhancing: Boolean = false,
            /** 云端深度点评;null = 未启用/失败(离线保底) */
            val enhancement: VisionEnhancement? = null,
            /** 云端评议失败原因(已降级为本地结果时显示,用户才知道为什么没有 AI 部分) */
            val enhanceError: String? = null,
            /** 流式评议的累积草稿(零输出影响优化 B):SSE 增量原文预览,
             *  完整 VisionEnhancement 解析成功后置 null(由 enhancement 接管渲染) */
            val enhancementPartial: String? = null,
            /** AI 氛围一句话(影调建议区展示);null = 无 AI 影调建议 */
            val aiLutMood: String? = null,
            /** AI 对命中影调的理由(id→why) */
            val aiLutWhy: Map<String, String> = emptyMap(),
            /** v2.0 云端 2x2 接触表复核状态与交互能力 */
            val cloudMode: CompositionCloudMode = CompositionCloudMode.OFFLINE_ONLY,
            val cloudReviewing: Boolean = false,
            val canTriggerCloudReview: Boolean = false,
        ) : AnalyzeState()
        data class Error(val message: String) : AnalyzeState()
    }

@HiltViewModel
class AnalyzeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: ComposeEngine,
    private val visionEnhancer: VisionEnhancer,
    private val contactSheetJudge: ContactSheetJudge,
    private val groundingRefiner: GroundingRefiner,
    private val visionCache: com.galleryai.composition.ai.VisionCache,
    private val session: com.galleryai.composition.engine.CompositionSession,
    private val analysisEventDao: com.galleryai.composition.data.AnalysisEventDao,
    private val analysisCache: com.galleryai.composition.engine.AnalysisCache,
) : ViewModel() {

    var state by mutableStateOf<AnalyzeState>(AnalyzeState.Idle)
        private set

    /** 上次已完成分析的图;重组/重建导致同图重入时跳过,避免整条链路白跑 */
    private var lastAnalyzedUri: Uri? = null
    private var lastSourceMeta: SourceImageMeta? = null

    /**
     * 分析代次:每次 analyze 自增。云端评议、AI 裁剪回填等异步结果必须携带
     * 同一代次才允许写回 state——否则「A 图请求还在飞 → 用户切到 B 图 →
     * A 的结果贴到 B 图上」。
     */
    private var analysisGeneration = 0L

    /** 在飞的分析任务:换图时取消,避免旧图继续占用 CPU/内存。 */
    private var analyzeJob: kotlinx.coroutines.Job? = null

    fun analyze(bitmap: Bitmap, imageUri: Uri? = null, sourceMeta: SourceImageMeta? = null) {
        // 同图重入(重组/重建)跳过;不同图必须放行——旧实现一律 return,
        // 导致加载中切换图片时第二次分析被静默丢弃,用户看到上一张的结论。
        if (state is AnalyzeState.Loading && imageUri != null && imageUri == lastAnalyzedUri) return
        if (state is AnalyzeState.Success && imageUri != null && imageUri == lastAnalyzedUri) return
        // 缓存命中:同图同文件指纹直接复用上次结果(可用性:重进照片不必等十几秒)。
        // 云端增强不自动重跑——避免重复计费;其结果若晚于缓存到达,由下面的
        // updateSuggestions 回写刷新缓存。
        // 指纹要查 ContentResolver,必须在 IO 线程:放在协程里做,主线程不碰。
        val generation = ++analysisGeneration
        analyzeJob?.cancel()
        lastAnalyzedUri = imageUri
        lastSourceMeta = sourceMeta
        state = AnalyzeState.Loading
        analyzeJob = viewModelScope.launch {
            try {
                val hit = if (imageUri != null) {
                    withContext(Dispatchers.IO) { analysisCache.get(imageUri) }
                } else null
                val mode = VisionConfig.cloudMode(context)
                val sensitiveBlocked = com.galleryai.composition.cloud.CloudPrivacySanitizer.isSensitiveSource(
                    imageUri?.toString()
                )
                val canOnDemand = !sensitiveBlocked && mode != CompositionCloudMode.OFFLINE_ONLY &&
                    VisionConfig.isOnDemandReady(context)
                if (hit != null) {
                    session.publish(hit.snapshot.copy(analysisEventId = -1L))
                    android.util.Log.i("AnalyzeVM", "analysis cache hit: $imageUri")
                    state = AnalyzeState.Success(
                        result = hit.result,
                        preview = previewOf(bitmap),
                        enhancing = false,
                        cloudMode = mode,
                        canTriggerCloudReview = canOnDemand && hit.result.v2Result?.cloudEnhanced != true,
                    )
                    recordAnalysisEvent(imageUri, hit.result, System.currentTimeMillis())
                    if (!sensitiveBlocked) {
                        backfillEnhancementFromCache(bitmap, generation, imageUri)
                        if (hit.result.v2Result?.cloudEnhanced != true) {
                            backfillContactSheetFromCache(generation, imageUri)
                        }
                    }
                    return@launch
                }
                val startedAt = System.currentTimeMillis()
                val result = engine.analyze(
                    bitmap = bitmap,
                    imageId = imageUri?.toString(),
                    sourceMeta = sourceMeta,
                )
                android.util.Log.i(
                    "AnalyzePerf",
                    "offline=${result.durationMs}ms scene=${result.scene} cands=${result.candidateCount} scored=${result.scoredCount}"
                )
                val preview = previewOf(bitmap)
                imageUri?.let { uri ->
                    session.current?.let { snap ->
                        withContext(Dispatchers.IO) {
                            analysisCache.put(uri, com.galleryai.composition.engine.AnalysisCache.Hit(result, snap))
                        }
                    }
                }
                recordAnalysisEvent(imageUri, result, startedAt)
                val autoAllowed = !sensitiveBlocked && VisionConfig.isAutoEnhanceAllowedNow(context)
                state = AnalyzeState.Success(
                    result = result,
                    preview = preview,
                    enhancing = autoAllowed,
                    cloudMode = mode,
                    cloudReviewing = autoAllowed && result.v2Result?.proposals?.isNotEmpty() == true,
                    canTriggerCloudReview = canOnDemand,
                )
                if (autoAllowed) {
                    launchContactSheetJudge(bitmap, generation, imageUri, useDiskCache = true)
                    launchEnhancement(bitmap, generation, imageUri)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 换图/退出导致的取消是正常路径,不能显示成"分析失败"
                throw e
            } catch (e: Exception) {
                // 完整堆栈进 logcat:分析链路长,只显示 message 无法定位根因
                android.util.Log.e("AnalyzeVM", "analyze failed", e)
                // 界面只给"用户能行动"的一句话(OOM/权限/文件没了/解码失败…),
                // 不再把 e.message 直接抛给用户(它常常是 null 或纯技术串)
                state = AnalyzeState.Error(
                    com.galleryai.composition.engine.AnalysisFailure.describe(e)
                )
            }
        }
    }

    /**
     * 建议卡片缩略图只需要小图:成功后生成 600px 预览,避免卡片各自在主线程
     * 做全尺寸位图裁剪(进入结果页的卡顿源之一)。缓存命中路径同样走这里——
     * 不能把全尺寸位图塞进 state(那是几十 MB 的常驻内存)。
     */
    private suspend fun previewOf(bitmap: Bitmap): Bitmap = withContext(Dispatchers.Default) {
        val maxSide = maxOf(bitmap.width, bitmap.height)
        if (maxSide <= 800) bitmap
        else {
            val f = 800f / maxSide
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * f).toInt().coerceAtLeast(1),
                (bitmap.height * f).toInt().coerceAtLeast(1),
                true,
            )
        }
    }

    /** A1 采纳闭环:分析事件入库(采纳率的分母),建议列表进会话供保存时匹配。 */
    private fun recordAnalysisEvent(
        imageUri: Uri?,
        result: AnalysisResult,
        startedAt: Long,
    ) {
        viewModelScope.launch {
            try {
                val id = analysisEventDao.insert(
                    com.galleryai.composition.data.AnalysisEventEntity(
                        imageUri = imageUri?.toString().orEmpty(),
                        scene = result.scene,
                        candidateCount = result.candidateCount,
                        scoredCount = result.scoredCount,
                        suggestionCount = result.suggestions.size,
                        overallScore = result.overallScore,
                        nimaAvailable = result.nimaAvailable,
                        durationMs = result.durationMs,
                        topSuggestionLabels = result.suggestions.take(3)
                            .joinToString(",") { it.aspectLabel },
                        createdAt = startedAt,
                    )
                )
                session.updateEventId(id)
            } catch (e: Exception) {
                android.util.Log.w("AnalyzeVM", "analysis event insert failed: ${e.message}")
            }
        }
    }

    /**
     * 该异步结果是否仍属于当前这张图。代次 + 图片双重校验:
     * 只判 `state is Success` 是不够的——切换图片后 state 仍是 Success,
     * 旧图的评议和 AI 裁剪会贴到新图上。
     */
    private fun isCurrentResult(generation: Long, imageUri: Uri?): Boolean =
        generation == analysisGeneration && imageUri == lastAnalyzedUri

    /** 云端增强:离线结果先展示,评议异步到达后更新;AI 裁剪框过本地管线后与本地推荐并存。
     *  整体 try-catch 兜底:此协程抛出未捕获异常 = 应用崩溃(用户看到"分析到一半
     *  就消失"),任何失败都必须降级为本地结果 + 可读错误,不允许外溢。
     *  零输出影响优化 A/B:
     *  - A:同 uri+同模型的评议原文落盘缓存,命中直接复用(不重复上传+生成);
     *  - B:流式 SSE——增量原文经 onPartial 进 state(enhancementPartial 草稿预览),
     *    最终结果与整体模式同一解析函数,逐字一致。 */
    private fun launchEnhancement(bitmap: Bitmap, generation: Long, imageUri: Uri?) {
        viewModelScope.launch {
            try {
                // A:缓存命中(同 uri+同模型)直接复用评议原文
                val cachedJson = imageUri?.let { uri ->
                    withContext(Dispatchers.IO) {
                        visionCache.get(uri.toString(), visionEnhancer.modelName())
                    }
                }
                if (cachedJson != null) {
                    val cached = VisionEnhancer.fromCachedJson(cachedJson)
                    if (cached != null && isCurrentResult(generation, imageUri)) {
                        android.util.Log.i("AnalyzeVM", "enhancement cache hit: $imageUri")
                        applyEnhancementResult(bitmap, generation, imageUri, cached)
                        return@launch
                    }
                }
                val enhancement = visionEnhancer.enhance(
                    bitmap,
                    onPartial = { partial ->
                        // 流式草稿(优化 B):Compose state 写入线程安全;防串台后更新
                        if (isCurrentResult(generation, imageUri)) {
                            val s = state
                            if (s is AnalyzeState.Success) {
                                state = s.copy(enhancementPartial = partial)
                            }
                        }
                    },
                    onReviewJson = { json ->
                        // 评议原文落缓存:换模型(键含模型名)自动重评
                        imageUri?.let { uri ->
                            viewModelScope.launch {
                                visionCache.put(uri.toString(), visionEnhancer.modelName(), json)
                            }
                        }
                    },
                )
                // 请求期间用户可能已切图/退出:结果直接丢弃,不写 state、不入会话
                if (!isCurrentResult(generation, imageUri)) {
                    android.util.Log.i("AnalyzeVM", "enhancement discarded: stale generation")
                    return@launch
                }
                applyEnhancementResult(bitmap, generation, imageUri, enhancement)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 最后的兜底:增强链路的任何异常都不允许打崩应用
                android.util.Log.e("AnalyzeVM", "enhancement crashed, degraded to offline", e)
                val s = state
                if (s is AnalyzeState.Success && isCurrentResult(generation, imageUri)) {
                    state = s.copy(
                        enhancing = false,
                        enhanceError = "AI 评议异常：${e.message?.take(60) ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    /**
     * 本地分析缓存命中时的 AI 评议回填(零网络):VisionCache 存的是评议 JSON 原文,
     * 经 [VisionEnhancer.fromCachedJson] 走在线同源解析——显示结果与联网路径逐字一致。
     * AI 缓存未命中则保持静默(不发起网络请求,维持"不重复计费"的既有设计)。
     */
    private suspend fun backfillEnhancementFromCache(
        bitmap: Bitmap,
        generation: Long,
        imageUri: Uri?,
    ) {
        val uri = imageUri ?: return
        if (!visionEnhancer.available()) return
        val json = runCatching {
            withContext(Dispatchers.IO) {
                visionCache.get(uri.toString(), visionEnhancer.modelName())
            }
        }.getOrNull() ?: return
        val cached = VisionEnhancer.fromCachedJson(json) ?: return
        if (!isCurrentResult(generation, imageUri)) return
        android.util.Log.i("AnalyzeVM", "enhancement backfilled from cache (local hit path)")
        applyEnhancementResult(bitmap, generation, imageUri, cached)
    }

    /**
     * 评议结果回填(缓存命中与在线两条路径共用):AI 裁剪框过本地管线并入推荐、
     * 更新 state、同步会话与分析缓存。任何失败降级,不外溢。
     */
    private fun sheetCacheKey(imageUri: Uri): String = "sheet:$imageUri"

    private fun originalFinalScore(result: AnalysisResult): Float =
        if (result.nimaAvailable) {
            0.5f * (result.originalNimaScore / 10f) + 0.5f * result.originalComposition.composite
        } else {
            result.originalComposition.composite
        }

    /** 云端框准入底线：展示分不低于原图、排序分严格优于原图、主体安全达标且满足源图分辨率保底。 */
    private fun isCloudCropQualified(
        candidate: com.galleryai.composition.model.CropSuggestion,
        base: AnalysisResult,
        meta: SourceImageMeta?,
    ): Boolean {
        if (candidate.overallScore < base.overallScore) return false
        if (candidate.finalScore <= originalFinalScore(base)) return false
        if (candidate.subjectSafety < 0.85f) return false
        if (meta != null) {
            val r = candidate.cropRect
            val norm = NormalizedRect(r.left, r.top, r.right, r.bottom)
            if (!com.galleryai.composition.ranking.HardConstraintFilter.meetsPixelReserve(norm, meta)) {
                return false
            }
        }
        return true
    }

    private fun toCropProposal(
        suggestion: com.galleryai.composition.model.CropSuggestion,
        id: String,
        source: ProposalSource,
        origFinal: Float,
    ): CropProposal = CropProposal(
        id = id,
        intent = suggestion.intent ?: com.galleryai.composition.api.CompositionIntent.CINEMATIC,
        rotationDegrees = suggestion.rotationDegrees,
        normalizedRect = NormalizedRect(
            suggestion.cropRect.left, suggestion.cropRect.top,
            suggestion.cropRect.right, suggestion.cropRect.bottom,
        ),
        aspectLabel = suggestion.aspectLabel,
        score = suggestion.finalScore,
        gainOverOriginal = suggestion.finalScore - origFinal,
        overallScore = suggestion.overallScore,
        source = source,
        shortReason = suggestion.advice.firstOrNull().orEmpty(),
    )

    private suspend fun backfillContactSheetFromCache(
        generation: Long,
        imageUri: Uri?,
    ) {
        val uri = imageUri ?: return
        val json = runCatching {
            withContext(Dispatchers.IO) {
                visionCache.get(sheetCacheKey(uri), VisionConfig.effectiveModel(context))
            }
        }.getOrNull() ?: return
        if (!isCurrentResult(generation, imageUri)) return
        val s = state as? AnalyzeState.Success ?: return
        val localV2 = s.result.v2Result ?: return
        if (localV2.proposals.isEmpty() || localV2.cloudEnhanced) return
        val (sheetV2, sheetSuggestions) = ContactSheetJudge.applyCachedJudgment(
            localV2, s.result.suggestions, json
        ) ?: return
        mergeContactSheetIntoState(generation, imageUri, sheetV2, sheetSuggestions, persistCache = false)
    }

    private suspend fun applyEnhancementResult(
        bitmap: Bitmap,
        generation: Long,
        imageUri: Uri?,
        enhancement: VisionEnhancement?,
    ) {
        var mergedResult: AnalysisResult? = null
        if (enhancement != null && enhancement.crops.isNotEmpty()) {
            try {
                val aiSuggestions = engine.scoreExternalCrops(bitmap, enhancement.crops)
                if (!isCurrentResult(generation, imageUri)) return
                val s = state
                if (s is AnalyzeState.Success && aiSuggestions.isNotEmpty()) {
                    val origFinal = originalFinalScore(s.result)
                    val existing = s.result.suggestions
                    val deduped = aiSuggestions.filter { ai ->
                        isCloudCropQualified(ai, s.result, lastSourceMeta) &&
                            existing.none { iou(it.cropRect, ai.cropRect) > 0.95f }
                    }.map { ai ->
                        ai.copy(
                            proposalSource = ProposalSource.CLOUD_DIRECT,
                            gainOverOriginal = ai.finalScore - origFinal,
                        )
                    }
                    android.util.Log.i(
                        "AnalyzeVM",
                        "ai crops: scored=${aiSuggestions.size} kept=${deduped.size} " +
                            "local=${existing.size}"
                    )
                    if (deduped.isNotEmpty()) {
                        val baseV2 = s.result.v2Result
                        val syncedV2 = baseV2?.let { v2 ->
                            val newProps = deduped.mapIndexed { idx, ai ->
                                toCropProposal(ai, "V${idx + 1}", ProposalSource.CLOUD_DIRECT, origFinal)
                            }
                            v2.copy(proposals = v2.proposals + newProps)
                        }
                        mergedResult = s.result.copy(
                            suggestions = existing + deduped,
                            v2Result = syncedV2 ?: s.result.v2Result,
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("AnalyzeVM", "merge ai crops failed", e)
            }
        }
        if (!isCurrentResult(generation, imageUri)) return
        val s = state
        if (s is AnalyzeState.Success) {
            // AI 影调建议回流(用户诉求:"构图时才触发 AI 分析,影调推荐应吃到这份结果"):
            // 以**引擎已推荐列表**为闭集做加成重排——AI 只能提升引擎候选的顺序,
            // 不能引入新候选(比影调面板的池约束更严);未命中项保持引擎原序,只加不减。
            var reordered = mergedResult
            var aiWhy: Map<String, String> = emptyMap()
            if (enhancement != null && enhancement.lutPicks.isNotEmpty()) {
                val recs = (mergedResult ?: s.result).lutRecommendations
                val boosts = com.galleryai.composition.engine.lut.LutAiFusion
                    .boostMap(enhancement.lutPicks, recs.map { it.profile })
                if (boosts.isNotEmpty()) {
                    val (hit, rest) = recs.partition { boosts.containsKey(it.profile.id) }
                    val ordered = hit.sortedByDescending { boosts[it.profile.id] } + rest
                    aiWhy = enhancement.lutPicks
                        .filter { it.id in boosts }
                        .associate { it.id to it.why }
                    reordered = (mergedResult ?: s.result).copy(lutRecommendations = ordered)
                    android.util.Log.i(
                        "AnalyzeVM",
                        "ai lut reorder: ${ordered.map { it.profile.id }.take(3)} " +
                            "mood=${enhancement.mood}",
                    )
                }
            }
            state = s.copy(
                enhancing = false,
                enhancement = enhancement,
                // 流式草稿交给正式结果渲染,不留半截文本
                enhancementPartial = null,
                result = reordered ?: mergedResult ?: s.result,
                aiLutMood = enhancement?.mood,
                aiLutWhy = aiWhy,
                // 失败时给出可读原因(用户才知道"AI 部分"为什么没有)
                enhanceError = if (enhancement == null) "AI 评议失败，已保留本地结果" else null,
            )
            // AI 建议并入后同步会话列表:保存匹配才能命中 AI 来源建议
            mergedResult?.let {
                session.updateSuggestions(it.suggestions)
                // 回写缓存:否则重进照片会看到"没有 AI 建议"的旧版本
                imageUri?.let { uri -> session.current?.let { snap ->
                    withContext(Dispatchers.IO) {
                        analysisCache.put(uri, com.galleryai.composition.engine.AnalysisCache.Hit(it, snap))
                    }
                } }
            }
        }
    }

    /**
     * 按需触发「云端大师复核」：将本地正交候选拼成 2x2 接触表，仅发一次对比请求。
     */
    fun reviewWithCloudContactSheet() {
        val current = state as? AnalyzeState.Success ?: return
        if (current.cloudReviewing) return
        val localV2 = current.result.v2Result ?: return
        if (localV2.proposals.isEmpty()) return
        val gen = analysisGeneration
        val uri = lastAnalyzedUri
        state = current.copy(cloudReviewing = true)
        launchContactSheetJudge(current.preview, gen, uri, useDiskCache = false)
    }

    /**
     * 将接触表复核结果写回状态，同时保留已合并的非重复 `CLOUD_DIRECT` 建议并同步缓存。
     */
    private suspend fun mergeContactSheetIntoState(
        generation: Long,
        imageUri: Uri?,
        refinedV2: com.galleryai.composition.api.CompositionResult,
        refinedSuggestions: List<com.galleryai.composition.model.CropSuggestion>,
        persistCache: Boolean,
    ) {
        if (!isCurrentResult(generation, imageUri)) return
        val latest = state as? AnalyzeState.Success ?: return
        val origFinal = originalFinalScore(latest.result)
        val preservedDirect = latest.result.suggestions.filter { existing ->
            existing.proposalSource == ProposalSource.CLOUD_DIRECT &&
                refinedSuggestions.none { iou(it.cropRect, existing.cropRect) > 0.90f }
        }
        val finalSuggestions = refinedSuggestions + preservedDirect
        val extraProps = preservedDirect.mapIndexed { idx, sug ->
            toCropProposal(sug, "V${idx + 1}", ProposalSource.CLOUD_DIRECT, origFinal)
        }
        val syncedV2 = refinedV2.copy(proposals = refinedV2.proposals + extraProps)
        val updatedResult = latest.result.copy(
            suggestions = finalSuggestions,
            v2Result = syncedV2,
        )
        state = latest.copy(
            result = updatedResult,
            cloudReviewing = false,
            canTriggerCloudReview = latest.cloudMode != CompositionCloudMode.OFFLINE_ONLY &&
                !syncedV2.cloudEnhanced &&
                VisionConfig.isOnDemandReady(context),
        )
        if (persistCache && syncedV2.cloudEnhanced) {
            session.updateSuggestions(finalSuggestions)
            imageUri?.let { uri ->
                session.current?.let { snap ->
                    withContext(Dispatchers.IO) {
                        analysisCache.put(
                            uri,
                            com.galleryai.composition.engine.AnalysisCache.Hit(updatedResult, snap),
                        )
                    }
                }
            }
        }
    }

    private fun launchContactSheetJudge(
        bitmap: Bitmap,
        generation: Long,
        imageUri: Uri?,
        useDiskCache: Boolean = true,
    ) {
        viewModelScope.launch {
            try {
                val s = state as? AnalyzeState.Success ?: return@launch
                val localV2 = s.result.v2Result ?: run {
                    if (isCurrentResult(generation, imageUri)) {
                        state = s.copy(cloudReviewing = false)
                    }
                    return@launch
                }
                if (localV2.proposals.isEmpty()) {
                    if (isCurrentResult(generation, imageUri)) {
                        state = s.copy(cloudReviewing = false)
                    }
                    return@launch
                }
                val model = VisionConfig.effectiveModel(context)
                val cachedSheetJson = if (useDiskCache && imageUri != null) {
                    runCatching {
                        withContext(Dispatchers.IO) { visionCache.get(sheetCacheKey(imageUri), model) }
                    }.getOrNull()
                } else null
                suspend fun runNetworkJudge() = contactSheetJudge.judgeAndRefine(
                    originalBitmap = bitmap,
                    localResult = localV2,
                    localSuggestions = s.result.suggestions,
                    onJudgmentJson = { rawJson ->
                        imageUri?.let { uri ->
                            viewModelScope.launch { visionCache.put(sheetCacheKey(uri), model, rawJson) }
                        }
                    },
                )
                val (sheetV2, sheetSuggestions) = cachedSheetJson?.let {
                    ContactSheetJudge.applyCachedJudgment(localV2, s.result.suggestions, it)
                } ?: runNetworkJudge()
                // 方案 B（实验性）：若用户开启 Grounding-First，仅当其严格优于原图且满足像素/安全底线时追加
                var refinedV2 = sheetV2
                var refinedSuggestions = sheetSuggestions
                if (VisionConfig.groundingExperimental(context)) {
                    val grounded = groundingRefiner.locateAndRefine(
                        bitmap = bitmap,
                        engine = engine,
                        sourceMeta = lastSourceMeta,
                    )
                    val latestBase = (state as? AnalyzeState.Success)?.result ?: s.result
                    val origFinal = originalFinalScore(latestBase)
                    if (grounded != null &&
                        isCloudCropQualified(grounded, latestBase, lastSourceMeta) &&
                        sheetSuggestions.none { iou(it.cropRect, grounded.cropRect) > 0.90f }
                    ) {
                        val qualifiedGrounded = grounded.copy(
                            gainOverOriginal = grounded.finalScore - origFinal,
                        )
                        val grProp = toCropProposal(
                            qualifiedGrounded,
                            id = "G",
                            source = ProposalSource.CLOUD_GROUNDING,
                            origFinal = origFinal,
                        )
                        refinedV2 = refinedV2.copy(
                            proposals = listOf(grProp) + refinedV2.proposals,
                            cloudEnhanced = true,
                        )
                        refinedSuggestions = listOf(qualifiedGrounded) + refinedSuggestions
                    } else if (grounded != null) {
                        android.util.Log.i(
                            "AnalyzeVM",
                            "grounding skipped: score=${grounded.overallScore} < orig=${latestBase.overallScore} or safety=${grounded.subjectSafety}",
                        )
                    }
                }
                mergeContactSheetIntoState(generation, imageUri, refinedV2, refinedSuggestions, persistCache = true)
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                val latest = state as? AnalyzeState.Success
                if (latest != null && isCurrentResult(generation, imageUri)) {
                    val v2Fallback = latest.result.v2Result?.copy(
                        fallbackReason = "云端复核超时，已保留本地推荐",
                    )
                    state = latest.copy(
                        result = latest.result.copy(v2Result = v2Fallback),
                        cloudReviewing = false,
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                val latest = state as? AnalyzeState.Success
                if (latest != null && isCurrentResult(generation, imageUri)) {
                    val v2Fallback = latest.result.v2Result?.copy(
                        fallbackReason = "云端复核失败，已保留本地推荐",
                    )
                    state = latest.copy(
                        result = latest.result.copy(v2Result = v2Fallback),
                        cloudReviewing = false,
                    )
                }
            } finally {
                val latest = state as? AnalyzeState.Success
                if (latest != null && latest.cloudReviewing && isCurrentResult(generation, imageUri)) {
                    state = latest.copy(cloudReviewing = false)
                }
            }
        }
    }

    /** 交并比:统一走 CropGeometry(交集按 min/max 求,包含关系不再误判)。 */
    private fun iou(a: android.graphics.RectF, b: android.graphics.RectF): Float =
        com.galleryai.composition.engine.CropGeometry.iou(
            a.left, a.top, a.right, a.bottom,
            b.left, b.top, b.right, b.bottom,
        )
}
