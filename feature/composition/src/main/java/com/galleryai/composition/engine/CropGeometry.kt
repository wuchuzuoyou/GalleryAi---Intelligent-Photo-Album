package com.galleryai.composition.engine

/**
 * 裁剪几何纯函数(无 android.* 依赖,可在 JVM 单测直接覆盖)。
 *
 * 坐标约定:除特别说明外,矩形一律是**相对原图**的归一化坐标(0~1,左上原点),
 * 与 ComposeEngine / CropCandidateGenerator / VisionCrop 的约定一致。
 *
 * 这些函数集中承载三处曾各自手写的换算——交并比、裁剪局部坐标回映射、
 * 真实像素宽高比。集中一处的目的是:口径只有一份,反例测试才有意义。
 */
object CropGeometry {

    /** 归一化矩形的面积(负宽高按 0 计)。 */
    fun area(left: Float, top: Float, right: Float, bottom: Float): Float {
        val w = (right - left).coerceAtLeast(0f)
        val h = (bottom - top).coerceAtLeast(0f)
        return w * h
    }

    /**
     * 归一化矩形交并比。
     *
     * 交集宽必须取 `min(右) - max(左)`(高同理)。早期实现写成
     * `(a.right - b.left).coerceAtMost(b.right - a.left)`,只在"两框左上角
     * 互相落在对方内部"的常见情形下凑巧正确;一旦出现包含关系(全幅框 vs
     * 中央 80% 框),交集会被算成被包含框的整块面积:
     * 全幅与 [0.1,0.1,0.9,0.9] 的真实 IoU 是 0.64,旧式得 0.975904——
     * 超过 0.95 的"几乎完全相同"阈值,于是 AI 视角的有效方案被当成重复丢掉。
     */
    fun iou(
        l1: Float, t1: Float, r1: Float, b1: Float,
        l2: Float, t2: Float, r2: Float, b2: Float,
    ): Float {
        val interW = minOf(r1, r2) - maxOf(l1, l2)
        val interH = minOf(b1, b2) - maxOf(t1, t2)
        if (interW <= 0f || interH <= 0f) return 0f
        val inter = interW * interH
        val union = area(l1, t1, r1, b1) + area(l2, t2, r2, b2) - inter
        if (union <= 0f) return 0f
        return (inter / union).coerceIn(0f, 1f)
    }

    /**
     * 裁剪工作图内的归一化位置 (u, v) → 原图归一化坐标。
     *
     * 必须乘以裁剪框自身的归一化宽高:u 是"在这张裁剪图里的比例",不是
     * "在原图里的比例"。漏乘会退化成 `cropLeft + u`,在非全幅裁剪上把
     * mask 采样点整体推偏——例如 left=0.2、width=0.6、u=0.5,
     * 正确值 0.5,漏乘得 0.7(已跑到裁剪框右半之外)。
     * 隔离度与边界截断惩罚都吃这个映射,偏移会让主体判定失真。
     */
    fun cropLocalToSource(
        cropLeft: Float, cropTop: Float,
        cropWidth: Float, cropHeight: Float,
        u: Float, v: Float,
    ): FloatArray = floatArrayOf(cropLeft + u * cropWidth, cropTop + v * cropHeight)

    /**
     * 归一化框在**真实像素**下的宽高比。
     *
     * 画幅标签必须走这里:归一化宽高之比只在原图是正方形时才等于真实比例。
     * 4000×3000 的图等比保留中央 80%,归一化宽高都是 0.8(比值 1.0,会被
     * 标成 1:1),真实比例仍是 4:3。
     */
    fun pixelAspectRatio(
        left: Float, top: Float, right: Float, bottom: Float,
        imageWidth: Int, imageHeight: Int,
    ): Float {
        val w = (right - left) * imageWidth
        val h = (bottom - top) * imageHeight
        if (w <= 0f || h <= 0f) return 1f
        return w / h
    }

    /** 已知画幅的标准比例表(展示标签与画幅偏好判断共用)。 */
    private val KNOWN_ASPECTS = listOf(
        "1:1" to 1f,
        "4:3" to 4f / 3f, "3:4" to 3f / 4f,
        "3:2" to 3f / 2f, "2:3" to 2f / 3f,
        "16:9" to 16f / 9f, "9:16" to 9f / 16f,
    )

    /** 真实宽高比 → 展示标签(2% 容差内归到标准画幅,否则给 `x.x:1`)。 */
    fun aspectLabelOfRatio(ratio: Float): String {
        for ((label, v) in KNOWN_ASPECTS) {
            if (kotlin.math.abs(ratio - v) / v < 0.02f) return label
        }
        return String.format("%.1f:1", ratio)
    }
}
