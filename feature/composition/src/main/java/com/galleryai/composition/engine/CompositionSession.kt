package com.galleryai.composition.engine

import android.graphics.RectF
import com.galleryai.composition.model.CropSuggestion
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 一次分析的不可变结果快照。
 *
 * 此前这些信息以 8 个可变字段散落在 [CompositionSession] 上,分析过程中逐个赋值——
 * 读者(裁剪页实时评分、AI 裁剪回评)可能读到"新图的主体框 + 旧图的 mask"这种
 * 混合状态;而 [ComposeEngine] 自身在并发分支里读 session 字段,也会和自己刚写的
 * 值打架(原图规则评分与字段写入并行,`RotCtx` 甚至要把 faceDir 再快照一次来绕开)。
 *
 * 现在改为:分析内部一律用局部变量,**结束时一次性发布**本快照。
 * 读者只取一次引用,拿到的永远是同一次分析的一致状态;[analysisId] 用于判断新旧。
 */
data class AnalysisSnapshot(
    /** 单调自增的分析代次,用于丢弃过期快照。 */
    val analysisId: Long,
    val imageUri: String?,
    val subjectBBox: RectF?,
    val subjectCenter: Pair<Float, Float>?,
    val mask: FloatArray?,
    val maskSize: Int,
    val faceBox: RectF?,
    val faceDir: Int,
    val heatmap: FloatArray?,
    val suggestions: List<CropSuggestion>,
    /** LUT 色彩通道(S6):影调推荐,裁剪页据此显示选择条;空 = 无推荐。 */
    val lutRecommendations: List<com.galleryai.composition.engine.lut.LutRecommendation> = emptyList(),
    /** A1 采纳埋点:本条分析事件入库后的 id;-1 = 尚未入库。 */
    val analysisEventId: Long,
    val publishedAtMs: Long,
)

/**
 * 分析快照的跨屏传递通道(分析页 → 裁剪页 → 结果页)。
 *
 * 只暴露一个 `@Volatile` 引用:写入是"整体替换",读取是"取一次引用",
 * 不存在逐字段混合;进程死亡后为 null,裁剪页回退到无主体信息的旧口径——可接受降级。
 */
@Singleton
class CompositionSession @Inject constructor() {

    @Volatile
    private var snapshot: AnalysisSnapshot? = null

    /** 当前快照;读者应在取到后一直用它,不要反复读。 */
    val current: AnalysisSnapshot? get() = snapshot

    /** 分析结束时的整体发布(替换语义,不是就地修改)。 */
    fun publish(newSnapshot: AnalysisSnapshot) {
        snapshot = newSnapshot
    }

    /**
     * 用新的建议列表替换快照中的建议(云端 AI 裁剪合并后调用)。
     * 其余字段保持不变,避免把主体/mask 换成另一次分析的数据。
     */
    fun updateSuggestions(suggestions: List<CropSuggestion>): AnalysisSnapshot? {
        val s = snapshot ?: return null
        val updated = s.copy(suggestions = suggestions)
        snapshot = updated
        return updated
    }

    /** 分析事件入库后回填 id(采纳埋点匹配用)。 */
    fun updateEventId(eventId: Long): AnalysisSnapshot? {
        val s = snapshot ?: return null
        val updated = s.copy(analysisEventId = eventId)
        snapshot = updated
        return updated
    }

    fun clear() {
        snapshot = null
    }
}
