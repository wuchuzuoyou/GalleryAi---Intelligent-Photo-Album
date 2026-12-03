package com.galleryai.composition.api

import android.content.Context
import android.graphics.Bitmap
import com.galleryai.composition.ai.VisionConfig
import com.galleryai.composition.cloud.CloudPrivacySanitizer
import com.galleryai.composition.cloud.ContactSheetJudge
import com.galleryai.composition.cloud.GroundingRefiner
import com.galleryai.composition.engine.ComposeEngine
import com.galleryai.composition.model.AnalysisResult
import com.galleryai.composition.model.CropSuggestion
import com.galleryai.composition.ranking.SourceImageMeta
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 智能构图 v2.0 统一对外协调入口（§6.1 CompositionOrchestrator）：
 * 协调端侧离线引擎（Stage 1~3）、隐私敏感路径熔断与云端增强策略决策。
 */
@Singleton
class CompositionOrchestrator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: ComposeEngine,
    private val contactSheetJudge: ContactSheetJudge,
    private val groundingRefiner: GroundingRefiner,
) {
    data class CloudPolicy(
        val mode: CompositionCloudMode,
        val sensitiveBlocked: Boolean,
        val autoAllowed: Boolean,
        val canTriggerOnDemand: Boolean,
    )

    fun evaluateCloudPolicy(sourceUriOrPath: String?): CloudPolicy {
        val mode = VisionConfig.cloudMode(context)
        val blocked = CloudPrivacySanitizer.isSensitiveSource(sourceUriOrPath)
        val auto = !blocked && VisionConfig.isAutoEnhanceAllowedNow(context)
        val onDemand = !blocked && mode != CompositionCloudMode.OFFLINE_ONLY &&
            VisionConfig.isOnDemandReady(context)
        return CloudPolicy(
            mode = mode,
            sensitiveBlocked = blocked,
            autoAllowed = auto,
            canTriggerOnDemand = onDemand,
        )
    }

    suspend fun analyzeOffline(
        bitmap: Bitmap,
        imageId: String? = null,
        sourceMeta: SourceImageMeta? = null,
    ): AnalysisResult = engine.analyze(bitmap, imageId = imageId, sourceMeta = sourceMeta)

    suspend fun judgeContactSheet(
        originalBitmap: Bitmap,
        localResult: CompositionResult,
        localSuggestions: List<CropSuggestion>,
    ): Pair<CompositionResult, List<CropSuggestion>> =
        contactSheetJudge.judgeAndRefine(originalBitmap, localResult, localSuggestions)

    suspend fun refineWithGrounding(
        originalBitmap: Bitmap,
        sourceMeta: SourceImageMeta?,
    ): CropSuggestion? = groundingRefiner.locateAndRefine(originalBitmap, engine, sourceMeta)
}
