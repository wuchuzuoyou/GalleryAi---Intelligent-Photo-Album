package com.galleryai.composition.engine.lut

/**
 * P2-1 色彩硬否决的**纯函数层**(无 Android 依赖,JVM 单测可跑):
 * 对比"套用前/后"的色彩统计,判定该候选是否造成**色彩损伤**。
 *
 * 动机(方案 H6):旧重评用构图分回答"套上去是否变好"——构图分对"高光被推爆/
 * 暗部被压死/肤色被推走"这类色彩灾难**不敏感**(构图分主要由画面结构驱动),
 * 存在漏杀。本层用色彩度量做硬否决,连续量(质量分)待定标后引入(分阶段切换:
 * 带内决胜暂保留构图分 delta)。
 *
 * **为什么抽象成接口**(审美升维 §3.1):否决需要"套用后"的统计,而完整
 * [ColorStats] 每次都要分配 `n×3` 的 FloatArray(1024² 源 ≈ 12MB/候选),
 * 重评 8 个候选就是 96MB 的分配 churn。否决真正只看四个量,所以重评链路改用
 * 单趟扫描直接产出的轻量样本([ColorToneSample]),两者共享同一套判据。
 */
internal interface VetoMetrics {
    /** 亮度高于 98% 的像素占比(死白)。 */
    val clipHighlight: Float
    /** 最暗 5% 的亮度。 */
    val p05Lum: Float
    /** 肤色像素占比。 */
    val skinRatio: Float
    /** 肤色区色相相对 30° 的偏移(归一化到 [-1,1],正 = 偏黄)。 */
    val skinWarmth: Float
}

/**
 * P2-1 硬否决判据。
 *
 * 阈值(2026-09-24 拍定,2026-11-09 按审美升维 §1.3 改为**非对称**):
 *  - 高光:溢出比例增量 > 0.10(溢出是硬损伤,小增量也该拦)
 *  - 暗部:最暗 5% 从"未压死"(≥0.03)跌穿 0.03
 *  - 肤色:**方向敏感**。人眼对肤色有色彩恒常性——夕阳/霓虹把肤色推暖是氛围,
 *    推青绿/死灰才是灾难。旧的对称阈值 |Δ| > 0.40 会把黄金时刻的暖调一起杀掉。
 *    暖向放宽到 +0.55(≈16.5°),冷/青绿向收紧到 -0.28(≈8.4°)。
 *
 * **已知局限(必须在 P1 补)**:这里只有肤色**平均色相**一个自由度。若 LUT 把肤色
 * 推向绿色,那些像素会掉出 `SKIN_HUE_LO..HI` 判定窗口,均值反而"看起来没动"——
 * 绿向漏杀。修法是把肤色探针改成固定位置采样(不随 LUT 重新判定),而不是继续
 * 在均值上做文章;本轮不做,避免把否决逻辑改成不可解释的黑箱。
 */
internal object ColorVeto {

    /** 高光溢出增量的否决阈值。 */
    const val HIGHLIGHT_DELTA = 0.10f

    /** 暗部"压死"判定线(p05 亮度)。 */
    const val SHADOW_FLOOR = 0.03f

    /** 肤色条件化的最低肤色占比。 */
    const val SKIN_RATIO_MIN = 0.10f

    /** 暖向容差(skinWarmth 归一单位;0.55 ≈ 16.5°)。 */
    const val SKIN_WARM_LIMIT = 0.55f

    /** 冷/青绿向容差(0.28 ≈ 8.4°,比暖向严一倍以上)。 */
    const val SKIN_COOL_LIMIT = 0.28f

    /**
     * @return null = 通过(无硬损伤);非 null = 否决原因(中文,可直接进日志/理由)
     */
    fun evaluate(before: VetoMetrics, after: VetoMetrics): String? {
        if (after.clipHighlight > before.clipHighlight + HIGHLIGHT_DELTA) {
            return "高光被推爆(溢出 %.0f%%→%.0f%%)".format(
                before.clipHighlight * 100, after.clipHighlight * 100,
            )
        }
        if (after.p05Lum < SHADOW_FLOOR && before.p05Lum >= SHADOW_FLOOR) {
            return "暗部被压死(最暗 %.2f→%.2f)".format(before.p05Lum, after.p05Lum)
        }
        if (before.skinRatio > SKIN_RATIO_MIN) {
            val drift = after.skinWarmth - before.skinWarmth
            if (drift > SKIN_WARM_LIMIT) {
                return "肤色被推向暖橙(漂移 %+.2f)".format(drift)
            }
            if (drift < -SKIN_COOL_LIMIT) {
                return "肤色被推向青绿(漂移 %+.2f)".format(drift)
            }
        }
        return null
    }
}
