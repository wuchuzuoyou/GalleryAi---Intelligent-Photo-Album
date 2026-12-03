package com.galleryai.composition.api

/**
 * 智能构图 v2.0 云端隐私与触发模式。
 * 默认保持 [OFFLINE_ONLY]：严格零网络请求，完全离线闭环。
 */
enum class CompositionCloudMode(
    val storageKey: String,
    val displayName: String,
    val description: String,
) {
    OFFLINE_ONLY(
        storageKey = "offline_only",
        displayName = "完全离线（默认）",
        description = "零网络请求，严格断网可用；仅运行本地构图引擎",
    ),
    ON_DEMAND_CLOUD(
        storageKey = "on_demand_cloud",
        displayName = "离线优先 + 按需云端（推荐）",
        description = "本地先出构图结果；仅在点击「云端大师复核」时上传脱敏对比图",
    ),
    AUTO_CLOUD_ENHANCE(
        storageKey = "auto_cloud_enhance",
        displayName = "自动云端增强",
        description = "本地初筛后自动用强 VLM 进行 2x2 对比优选，超时或离线自动回退",
    );

    companion object {
        fun fromStorageKey(raw: String?): CompositionCloudMode =
            entries.firstOrNull { it.storageKey == raw } ?: OFFLINE_ONLY
    }
}

/**
 * 构图建议的正交摄影意图槽位：
 * 取代以往 Top-3 同质微调框，每张图至多产出三个流派清晰的独立视角。
 */
enum class CompositionIntent(
    val displayName: String,
    val subtitle: String,
) {
    REFINE("克制微调", "保底去杂 · 保留原构图神韵"),
    CINEMATIC("叙事重构", "宽幅呼吸感 · 强化纵深与视线"),
    FOCUS_TIGHT("极简特写", "二次构图 · 提炼核心视觉焦点"),
}

/**
 * 方案决策来源标识（UI 透明展示「本地引擎 / 云端复核」）。
 */
enum class ProposalSource(
    val displayName: String,
) {
    LOCAL_ENGINE("本地引擎"),
    CLOUD_CONTACT_SHEET("云端复核"),
    CLOUD_GROUNDING("云端定位"),
    CLOUD_DIRECT("云端建议"),
}

/**
 * 纯 Kotlin 归一化裁切框 [0, 1]（摆脱 Android RectF 耦合，便于纯 JVM 单元测试）。
 */
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val area: Float get() = width * height
}

/**
 * 统一构图推荐槽位契约。
 */
data class CropProposal(
    val id: String,
    val intent: CompositionIntent,
    val rotationDegrees: Float,
    val normalizedRect: NormalizedRect,
    val aspectLabel: String,
    val score: Float,
    val gainOverOriginal: Float,
    val overallScore: Int,
    val source: ProposalSource,
    val shortReason: String,
)

/**
 * v2.0 构图分析聚合结论（支持弃权判定与多槽位正交输出）。
 */
data class CompositionResult(
    val shouldKeepOriginal: Boolean,
    val straightenOnlyDegrees: Float? = null,
    val proposals: List<CropProposal> = emptyList(),
    val cloudEnhanced: Boolean = false,
    val cloudSummary: String? = null,
    val eliminatedReasons: Map<String, String> = emptyMap(),
    val fallbackReason: String? = null,
)
