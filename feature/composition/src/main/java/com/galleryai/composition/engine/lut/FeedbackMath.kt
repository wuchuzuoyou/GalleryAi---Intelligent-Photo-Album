package com.galleryai.composition.engine.lut

import kotlin.math.exp

/**
 * P1-1 反馈去偏的**纯计算层**(无 Android 依赖,JVM 单测可跑):
 * 曝光去偏 + 贝叶斯平滑 CTR + scene 条件化分桶 + 冷启动开关。
 *
 * 核心思想:反馈奖励"**被选中的比例**"(CTR),而非"被曝光的次数"——
 * 旧 adoptRate = 采纳数/最高采纳数,展示 200 次的 LUT 天然占优(曝光偏差)。
 *
 * 参数与阈值见 [LutLibraryManager] companion(MIN_IMPRESSIONS/CTR_ALPHA/MIN_BUCKET)。
 */
object FeedbackMath {

    /** 曝光行(与 LutImpressionEntity 的聚合相关字段对齐)。 */
    data class Impression(val lutId: String, val scene: String, val imageUri: String)

    /** 采纳配对(与 AdoptedPair 对齐):(lutId, imageUri)。 */
    data class AdoptedPair(val lutId: String, val imageUri: String)

    /**
     * 聚合结果。ctrOf/globalCtrOf 返回**原始平滑 CTR**(0..1);
     * 反馈权重 = 0.6 + 0.4×ctr(0.6~1.0),映射由消费方做(唯一映射点在
     * LutLibraryManager.ctrToWeight)。
     */
    data class Smoothed(
        val enabled: Boolean,
        /** (lutId, scene) → 平滑 CTR;桶曝光 < minBucket 时回落 global。 */
        val ctrOf: (lutId: String, scene: String) -> Float,
        /** lutId → 全局平滑 CTR(不分 scene)。 */
        val globalCtrOf: (lutId: String) -> Float,
        /** 诊断/导出用:每 (lutId,scene) 桶的曝光图数。 */
        val bucketSizes: Map<Pair<String, String>, Int>,
    )

    /**
     * CTR 聚合主入口。
     *
     * @param impressions 曝光行(已按 (imageUri,lutId) 去重——DB 唯一索引保证)
     * @param adoptedPairs 采纳配对(去重后),按曝光行的 scene 归桶
     * @param totalImpressions 冷启动判据用的曝光行总量(与 impressions.size 同源,
     *   由调用方传入以保持"开关判据 = 全表行数"的语义)
     * @param minImpressions 冷启动阈值(低于此 enabled=false,全部回调中性)
     * @param alpha 贝叶斯平滑强度(等效先验样本数)
     * @param minBucket scene 分桶生效的最小曝光数
     * @param priorCtrOverride 先验 CTR 覆盖(测试注入;null = 用全库均值)
     */
    fun aggregate(
        impressions: List<Impression>,
        adoptedPairs: List<AdoptedPair>,
        totalImpressions: Int = impressions.size,
        minImpressions: Int,
        alpha: Float,
        minBucket: Int,
        priorCtrOverride: Float? = null,
    ): Smoothed {
        if (totalImpressions < minImpressions) {
            return Smoothed(
                enabled = false,
                ctrOf = { _, _ -> 0.5f },
                globalCtrOf = { _ -> 0.5f },
                bucketSizes = emptyMap(),
            )
        }

        class Bucket(val imgs: MutableSet<String> = mutableSetOf(), val adopts: MutableSet<String> = mutableSetOf())
        val byLutScene = HashMap<Pair<String, String>, Bucket>()
        val byLut = HashMap<String, Bucket>()
        for (e in impressions) {
            byLutScene.getOrPut(e.lutId to e.scene) { Bucket() }.imgs.add(e.imageUri)
            byLut.getOrPut(e.lutId) { Bucket() }.imgs.add(e.imageUri)
        }
        // 采纳配对:该 (lutId,imageUri) 曝光在哪个 scene 桶,就记入哪个桶
        val sceneOf = impressions.associate { (it.lutId to it.imageUri) to it.scene }
        for (p in adoptedPairs) {
            sceneOf[p.lutId to p.imageUri]?.let { scene ->
                byLutScene[p.lutId to scene]?.adopts?.add(p.imageUri)
            }
            byLut[p.lutId]?.adopts?.add(p.imageUri)
        }

        val totalAdopts = byLut.values.sumOf { it.adopts.size }
        val totalImgs = byLut.values.sumOf { it.imgs.size }
        val prior = priorCtrOverride ?: if (totalImgs > 0) totalAdopts.toFloat() / totalImgs else 0.5f

        fun smooth(adopts: Int, impressions: Int): Float =
            (adopts + alpha * prior) / (impressions + alpha)

        val globalCtrOf = { lutId: String ->
            byLut[lutId]?.let { smooth(it.adopts.size, it.imgs.size) } ?: prior
        }
        val ctrOf = { lutId: String, scene: String ->
            val bucket = byLutScene[lutId to scene]
            if (bucket != null && bucket.imgs.size >= minBucket) {
                smooth(bucket.adopts.size, bucket.imgs.size)
            } else {
                globalCtrOf(lutId)
            }
        }
        return Smoothed(
            enabled = true,
            ctrOf = ctrOf,
            globalCtrOf = globalCtrOf,
            bucketSizes = byLutScene.mapValues { it.value.imgs.size },
        )
    }

    /**
     * 最近采纳的时间衰减(P1-1④,替代固定 0.9):
     * 刚采纳 = 0.70,3 天前 ≈ 0.89,6 天前 ≈ 0.96,指数恢复到 1.0。
     */
    fun recentDecay(daysAgo: Double): Float =
        (1.0 - 0.3 * exp(-daysAgo / 3.0)).toFloat()

    /**
     * CTR → 反馈权重的**唯一映射点**:0.6 + 0.4×ctr(0.6~1.0);
     * disabled(enabled=false)恒 1.0——反馈关闭 = 纯画像 + 用户显式权重。
     * 冷启动时 aggregate 返回中性 CTR 0.5,**直接映射会得 0.8**——
     * 必须经过本函数的 enabled 分支,这是它独立成公共 API 的原因。
     */
    fun ctrToWeight(enabled: Boolean, ctr: Float): Float =
        if (enabled) 0.6f + 0.4f * ctr.coerceIn(0f, 1f) else 1f
}
