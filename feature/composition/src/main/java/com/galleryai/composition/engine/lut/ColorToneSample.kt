package com.galleryai.composition.engine.lut

/**
 * 套用 LUT 前后**只随色彩变化**的三轴采样(审美升维 §3.1)。
 *
 * 为什么不用 [com.galleryai.composition.model.CompositionScore]:
 * 套 LUT 不改变主体坐标、人脸大小、地平线或引导线几何——12 轴里 8 个几何轴
 * (权重约 0.68)算出来几乎不变,却把真正受色彩影响的轴的变化量稀释了 3 倍以上,
 * 实测量级只有 ±0.02~0.05,被迫用 `lambda = 8` 硬放大噪声。
 *
 * 这里的 composite 只保留三个"套 LUT 会质变"的维度:
 *  - 色彩和谐 0.42:杂色是否被收拢进互补/邻近色模板;
 *  - 影调层次 0.33:直方图跨度与平坦度是否变通透(专治灰闷);
 *  - 主体分离 0.25:主体与背景的明暗差是否被拉开(主体"立"起来)。
 *
 * 同时携带否决所需的四个量,让 [ColorVeto] 不必为了四个数去构造完整
 * [ColorStats](那会为每个候选分配 `n×3` 的 FloatArray)。
 */
internal data class ColorToneSample(
    val colorHarmony: Float,
    val tonalStructure: Float,
    val subjectIsolation: Float,
    override val clipHighlight: Float,
    override val p05Lum: Float,
    override val skinRatio: Float,
    override val skinWarmth: Float,
) : VetoMetrics {
    /** 调色微评分:0.42 和谐 + 0.33 层次 + 0.25 分离。 */
    val composite: Float
        get() = 0.42f * colorHarmony + 0.33f * tonalStructure + 0.25f * subjectIsolation
}
