package com.galleryai.composition.model

import android.graphics.RectF
import com.galleryai.composition.api.CompositionIntent
import com.galleryai.composition.api.CompositionResult
import com.galleryai.composition.api.ProposalSource

data class CompositionScore(
    val ruleOfThirds: Float = 0f,
    val goldenRatio: Float = 0f,
    val visualBalance: Float = 0f,
    val subjectIsolation: Float = 0f,
    val colorHarmony: Float = 0f,
    val boundarySimplicity: Float = 0f,
    // ---- M3 新增轴 ----
    val technicalQuality: Float = 0.5f,   // 技术质量:0.45锐度+0.30干净度+0.25曝光
    val horizonSymmetry: Float = 0.5f,    // 水平线水平度与对称性综合
    // ---- M6 新增轴(《构图与取舍》规则库 gl-03 / ws-01) ----
    val horizonPosition: Float = 0.5f,    // 地平线位置:居中禁区(0.42~0.58)罚分,上/下 1/3 加分;无地平线中性
    val negativeSpace: Float = 0.5f,      // 视线/运动方向留白:前方留白 20%~40% 加分,撞边罚分;无脸中性
    // ---- M7 新增轴(《构图与取舍》规则库 ln-05/pp-01) ----
    val leadingLines: Float = 0.5f,       // 引导线:主导线族延伸指向主体的质量占比;无主导线中性
    // ---- M8 新增轴(《电影镜头设计》纵深 / 《摄影画面语言》影调层次) ----
    val depthLayering: Float = 0.5f,      // 纵深分层:近-中-远三带的对比/亮度落差与空气透视单调性;无证据中性
    val tonalStructure: Float = 0.5f,     // 影调层次:动态范围跨度 + 中间调分布平坦度(专治"灰蒙蒙")
    /**
     * 主导水平线的归一化 y 位置,-1 = 未检出。
     *
     * **不是加权轴**,是给候选生成用的几何证据(`CropCandidateGenerator` 用它生成
     * "地平线压三分线"的裁剪)。放进这里是因为它的检测藏在 `evaluateQualityAxes`
     * 那一趟像素循环里——单独再跑一遍是重复计算,而抽成独立函数又要动那趟循环的
     * 职责划分。放在评分对象上最省事,代价是它会被当成"分"一起复制/比较。
     */
    val horizonY: Float = -1f,
    // 原始子轴(点评引用)
    val sharpness: Float = 0.5f,
    val noiseFree: Float = 0.5f,
    val exposure: Float = 0.5f,
    val horizon: Float = 0.5f,
    val symmetry: Float = 0.5f,
) {
    /**
     * M8 归一化:十二轴权重和 = 1.00。
     *
     * 新增两轴(纵深 0.04 / 影调层次 0.03)的权重从既有轴里按"证据强度"匀出来,
     * 不动主观权重排序:技术质量 0.15→0.12(它本身是三个子轴的加权和,已经很稳)、
     * 水平对称 0.11→0.09(只对含水平结构的图有效)、边界简洁 0.11→0.10、
     * 视觉平衡 0.14→0.13。
     *
     * 为什么不给新轴更高权重:纵深是**手段不是义务**(平光肖像、微距、平面构成
     * 本来就该是平的),影调层次在雾天/柔光人像上也会天然偏低——两者都可能
     * 冤枉合格照片,权重必须小于"硬伤类"轴(隔离/边界)。
     *
     * **权重按"实测鉴别力"重新分配**(2026-11-09,`tools/composition_fingerprint.py`)。
     * 旧口径下 0.13 权重的 `visualBalance` 实测跨度只有 0.224(24 张基准图
     * p10 0.834 / p50 0.934 / p90 0.981)——真实照片的象限权重本就接近均衡,
     * 这条轴**天生不鉴别**,却拿着第三高的权重;而 `boundarySimplicity`
     * 跨度 0.874、`subjectIsolation` 也是真正随裁剪变化的硬信号,权重反而更低。
     * 这不是"调参",是把权重从测不出差异的轴挪到测得出差异的轴:
     * - `visualBalance` 0.13 → 0.06(降权,不重标定曲线——拉伸只会放大噪声)
     * - `boundarySimplicity` 0.10 → 0.14(它最需要权重,也最容易过罚,见下)
     * - `subjectIsolation` 0.11 → 0.14
     * 合计仍为 1.00。`overallScore` 用的是八轴均值,不吃这套权重,不受影响。
     */
    val composite: Float
        get() = 0.16f * maxOf(ruleOfThirds, goldenRatio) +
                0.06f * visualBalance +
                0.14f * subjectIsolation +
                0.09f * colorHarmony +
                0.14f * boundarySimplicity +
                0.12f * technicalQuality +
                0.09f * horizonSymmetry +
                0.05f * horizonPosition +
                0.04f * negativeSpace +
                0.04f * leadingLines +
                0.04f * depthLayering +
                0.03f * tonalStructure
}

data class CropSuggestion(
    val cropRect: RectF,
    val nimaScore: Float,
    val compositionScore: CompositionScore,
    val aspectLabel: String,
    val advice: List<String> = emptyList(),
    val overallScore: Int = 50,   // 校准综合分 0-100,与原图 overallScore 同口径可比
    val rotationDegrees: Float = 0f,  // M5:拉直旋转角(顺时针,°);0 = 不旋转
    val source: String = "local",     // A1 采纳埋点:local=本地引擎 / ai=云端评议
    /**
     * 本候选的 [nimaScore] 是否来自模型实测。
     *
     * false 时 [nimaScore] 只是占位值(0),**不得**参与任何排序或展示:
     * 旧实现让模型失败时的虚构 5.0 混进 finalScore,于是"模型没加载"这件事
     * 会伪装成"候选审美中等",既污染排序又骗用户。
     */
    val nimaAvailable: Boolean = true,
    /**
     * 主体保护系数(只降不升):人脸被裁这类硬伤的排序罚。
     * 见 [com.galleryai.composition.engine.SubjectProtection]——只罚"明确缺陷",
     * 不参与"哪个更好"的排序,好候选之间相对关系不变。
     */
    val subjectSafety: Float = 1f,
    // ---- v2.0 槽位意图与来源契约 ----
    val intent: CompositionIntent? = null,
    val proposalSource: ProposalSource = ProposalSource.LOCAL_ENGINE,
    val gainOverOriginal: Float = 0f,
    val suggestedLutId: String? = null,
) {
    /**
     * 排序分。有 NIMA 时 50/50 融合;模型不可用时**退化为纯构图规则分**,
     * 而不是拿虚构值凑一半权重——同一次分析内所有候选与"原图基线"用同一口径,
     * 相对排序仍然有效,只是含义从"审美+构图"变成"构图"。
     */
    val finalScore: Float
        get() {
            val base = if (nimaAvailable) {
                0.5f * (nimaScore / 10f) + 0.5f * compositionScore.composite
            } else {
                compositionScore.composite
            }
            return base * subjectSafety
        }
}

data class ComposedAnalysis(
    val subjectCenter: Pair<Float, Float>,
    val composition: CompositionScore,
    val nimaScore: Float?,
    val aspectLabel: String,
    val advice: List<String>,
    val originalComposition: CompositionScore? = null,
    val originalNimaScore: Float? = null,
) {
    val improvement: Float?
        get() = originalComposition?.let { composition.composite - it.composite }
}

data class AnalysisResult(
    val originalNimaScore: Float,
    val nimaAvailable: Boolean = true,   // false = 模型不可用,NIMA 按 5 分降级参与排序
    val originalComposition: CompositionScore,
    val suggestions: List<CropSuggestion>,
    val subjectCenter: Pair<Float, Float>,
    val overallScore: Int = 60,              // 校准后的综合分 0-100
    val calibratedAxes: List<Float> = emptyList(),  // 雷达图八轴校准值
    val critique: PhotoCritique? = null,     // 原图犀利点评
    val heatmap: FloatArray = FloatArray(0), // M4:16×16 最佳裁剪热力图(0..1)
    // ---- LUT 色彩通道(lut-stable 移植):影调建议,≤3 条;空 = 这张照片的色彩已成立 ----
    val lutRecommendations: List<com.galleryai.composition.engine.lut.LutRecommendation> = emptyList(),
    // ---- A1 采纳埋点遥测(分析事件入库用,UI 不展示) ----
    val scene: String = "通用",
    val candidateCount: Int = 0,
    val scoredCount: Int = 0,
    val durationMs: Long = 0,
    // ---- v2.0 构图聚合结果(弃权/三槽位/云端复核来源) ----
    val v2Result: CompositionResult? = null,
)

/** 原图点评(言辞偏犀利):一句话总评 + 优点/缺点/建议。 */
data class PhotoCritique(
    val verdict: String,
    val strengths: List<String>,
    val weaknesses: List<String>,
    val suggestions: List<String>,
)
