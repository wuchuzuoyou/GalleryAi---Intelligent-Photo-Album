package com.galleryai.composition.engine

import kotlin.math.abs
import kotlin.math.hypot

/**
 * B1:热力图引导候选的纯函数策略层。
 * 全部走"纯 float 口径"(框 = [l,t,r,b] 四元组),无 Android 依赖,JVM 可测——
 * 与 CropCandidateGenerator.fallbackQuads / CompositionRulesHolder 同一惯例。
 */
object HeatmapPolicy {

    /** 网格分双线性采样:[cx, cy] ∈ [0,1] 归一化画面坐标;scores 为空返回中性 0.5。 */
    fun sampleBilinear(scores: FloatArray, gridN: Int, cx: Float, cy: Float): Float {
        if (scores.isEmpty()) return 0.5f
        // 网格中心位于 ((gx+0.5)/gridN,(gy+0.5)/gridN),反推连续格坐标
        val gx = (cx * gridN - 0.5f).coerceIn(0f, (gridN - 1).toFloat())
        val gy = (cy * gridN - 0.5f).coerceIn(0f, (gridN - 1).toFloat())
        val x0 = gx.toInt()
        val y0 = gy.toInt()
        val x1 = (x0 + 1).coerceAtMost(gridN - 1)
        val y1 = (y0 + 1).coerceAtMost(gridN - 1)
        val fx = gx - x0
        val fy = gy - y0
        val v00 = scores[y0 * gridN + x0]
        val v10 = scores[y0 * gridN + x1]
        val v01 = scores[y1 * gridN + x0]
        val v11 = scores[y1 * gridN + x1]
        return v00 * (1 - fx) * (1 - fy) + v10 * fx * (1 - fy) +
            v01 * (1 - fx) * fy + v11 * fx * fy
    }

    /**
     * 候选前置筛:返回保留下标的升序序列(保持原候选顺序)。
     * 候选数超过 [minKeep] 时,按"候选中心处窗口分"降序裁到 keepFraction——
     * 热力图明确低分区的候选不进 NIMA 批;保底 [minKeep] 个,宁多评几个
     * 也不饿死批推理;scores 为空(评分器降级)时全保留。
     */
    fun filterIndices(
        centerX: FloatArray,
        centerY: FloatArray,
        scores: FloatArray,
        gridN: Int,
        keepFraction: Float = 0.6f,
        minKeep: Int = 60,
    ): IntArray {
        val n = centerX.size
        if (n <= minKeep || scores.isEmpty()) return IntArray(n) { it }
        val keep = maxOf(minKeep, (n * keepFraction).toInt())
        if (keep >= n) return IntArray(n) { it }
        return (0 until n)
            .sortedByDescending { sampleBilinear(scores, gridN, centerX[it], centerY[it]) }
            .take(keep)
            .sorted()
            .toIntArray()
    }

    /**
     * 热力图最优窗口转裁剪框:按分降序贪心选中心距 ≥ [minCenterSep] 的
     * topK 个窗口(避免几乎重叠),返回 [l,t,r,b] 四元组并夹回画面。
     * 仅收相对峰值分 ≥ [minScoreFrac] 的窗口——好区域不足 topK 时宁缺毋滥,
     * 不用明确低分区的窗口凑数。窗口在归一化坐标里是正方形 → 像素长宽比 = 原图长宽比。
     */
    fun topWindowQuads(
        scores: FloatArray,
        gridN: Int,
        windowFrac: Float,
        topK: Int,
        minCenterSep: Float = 0.35f,
        minScoreFrac: Float = 0.6f,
    ): List<FloatArray> {
        if (scores.isEmpty() || topK <= 0) return emptyList()
        var best = -Float.MAX_VALUE
        for (v in scores) if (v > best) best = v
        val threshold = best * minScoreFrac
        val order = scores.indices.sortedByDescending { scores[it] }
        val pickedCenters = mutableListOf<Pair<Float, Float>>()
        val out = mutableListOf<FloatArray>()
        for (idx in order) {
            if (out.size >= topK) break
            if (scores[idx] < threshold) break   // 降序遍历:低于阈值即无更多合格窗口
            val cx = ((idx % gridN) + 0.5f) / gridN
            val cy = ((idx / gridN) + 0.5f) / gridN
            if (pickedCenters.any { (px, py) -> hypot(cx - px, cy - py) < minCenterSep }) continue
            pickedCenters += cx to cy
            val left = (cx - windowFrac / 2f).coerceIn(0f, 1f - windowFrac)
            val top = (cy - windowFrac / 2f).coerceIn(0f, 1f - windowFrac)
            out.add(floatArrayOf(left, top, left + windowFrac, top + windowFrac))
        }
        return out
    }

    /** 两候选是否近似重复(与生成器 0.02 容差同口径;不同画幅标签不算重复)。 */
    fun isNearDuplicate(
        aL: Float, aT: Float, aR: Float, aB: Float, aLabel: String,
        bL: Float, bT: Float, bR: Float, bB: Float, bLabel: String,
    ): Boolean {
        if (aLabel != bLabel) return false
        return abs(aL - bL) < 0.02f && abs(aT - bT) < 0.02f &&
            abs(aR - bR) < 0.02f && abs(aB - bB) < 0.02f
    }
}
