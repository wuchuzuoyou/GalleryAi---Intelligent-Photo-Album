package com.galleryai.composition.engine

import android.graphics.Bitmap
import android.graphics.RectF
import kotlin.math.min

/**
 * B1:通用"窗口评分函数"(原 M4 热力图升维)。
 *
 * 128² 小图上做 Sobel 边缘 + 亮度/死白/死黑三张积分图,对任意
 * [窗口尺寸 × 网格密度] 输出五因子评分(落位 0.40 + 主体包含 0.25 +
 * 细节丰度钟形 0.15 + 边界带简洁 0.10 + 曝光惩罚 0.10):
 * - 16×16 @ 62% → 查看器/裁剪页热力图(与 M4 完全同口径);
 * - 16×16 @ 62% 原始分 → 候选前置筛(HeatmapPolicy.filterByHeatmap);
 * - 20×20 @ 80% / 16×16 @ 62% top-K → 热力图最优窗口直接成候选
 *   (替代"盲枚举网格锚点"的一部分,消除落在明确低分区的候选)。
 *
 * 积分图只建一次,多档窗口查询全部 O(1)/窗口。
 */
internal class WindowScorer(
    source: Bitmap,
    private val subjectBBox: RectF?,
    private val rules: CompositionRules,
) {
    private val w: Int
    private val h: Int
    private val edgesI: FloatArray
    private val brightI: FloatArray
    private val crushI: FloatArray
    private val globalEdge: Float
    private val normalizedCache = HashMap<Long, FloatArray>()
    private val rawCache = HashMap<Long, FloatArray>()

    init {
        val S = 128
        val small = Bitmap.createScaledBitmap(source, S, S, true)
        val px = IntArray(S * S)
        small.getPixels(px, 0, S, 0, 0, S, S)
        if (small !== source) small.recycle()

        w = S
        h = S
        val gray = FloatArray(w * h)
        val bright = FloatArray(w * h)
        val crush = FloatArray(w * h)
        for (i in px.indices) {
            val p = px[i]
            val gy = 0.299f * (p shr 16 and 0xFF) + 0.587f * (p shr 8 and 0xFF) + 0.114f * (p and 0xFF)
            gray[i] = gy
            bright[i] = if (gy >= 245f) 1f else 0f
            crush[i] = if (gy <= 10f) 1f else 0f
        }
        val edges = FloatArray(w * h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val gx = -gray[(y - 1) * w + x - 1] + gray[(y - 1) * w + x + 1] -
                    2 * gray[y * w + x - 1] + 2 * gray[y * w + x + 1] -
                    gray[(y + 1) * w + x - 1] + gray[(y + 1) * w + x + 1]
                val gy2 = -gray[(y - 1) * w + x - 1] - 2 * gray[(y - 1) * w + x] - gray[(y - 1) * w + x + 1] +
                    gray[(y + 1) * w + x - 1] + 2 * gray[(y + 1) * w + x] + gray[(y + 1) * w + x + 1]
                edges[y * w + x] = kotlin.math.sqrt(gx * gx + gy2 * gy2)
            }
        }
        edgesI = integral(edges)
        brightI = integral(bright)
        crushI = integral(crush)
        globalEdge = boxSum(edgesI, 0, 0, w, h) / (w * h)
    }

    private fun integral(src: FloatArray): FloatArray {
        val W = w + 1
        val ii = FloatArray(W * (h + 1))
        for (y in 0 until h) {
            var rowSum = 0f
            for (x in 0 until w) {
                rowSum += src[y * w + x]
                ii[(y + 1) * W + (x + 1)] = ii[y * W + (x + 1)] + rowSum
            }
        }
        return ii
    }

    private fun boxSum(ii: FloatArray, x0: Int, y0: Int, x1: Int, y1: Int): Float =
        ii[y1 * (w + 1) + x1] - ii[y0 * (w + 1) + x1] -
            ii[y1 * (w + 1) + x0] + ii[y0 * (w + 1) + x0]

    /** 五因子原始分(未归一),供排序/前置筛——跨窗口位置可比。 */
    fun rawScores(windowFrac: Float, gridN: Int = 16): FloatArray {
        val key = key(windowFrac, gridN)
        rawCache[key]?.let { return it }
        val thirds = listOf(1f / 3f, 2f / 3f)
        val scores = FloatArray(gridN * gridN)
        for (gy in 0 until gridN) {
            for (gx in 0 until gridN) {
                val cxN = (gx + 0.5f) / gridN
                val cyN = (gy + 0.5f) / gridN
                val left = (cxN - windowFrac / 2f).coerceIn(0f, 1f - windowFrac)
                val top = (cyN - windowFrac / 2f).coerceIn(0f, 1f - windowFrac)
                val right = left + windowFrac
                val bottom = top + windowFrac
                scores[gy * gridN + gx] = windowScore(left, top, right, bottom, thirds)
            }
        }
        rawCache[key] = scores
        return scores
    }

    /** min-max 归一分(渲染用,与 M4 热力图同口径)。 */
    fun normalizedScores(windowFrac: Float, gridN: Int = 16): FloatArray {
        val key = key(windowFrac, gridN)
        normalizedCache[key]?.let { return it }
        val raw = rawScores(windowFrac, gridN)
        var mn = Float.MAX_VALUE
        var mx = -Float.MAX_VALUE
        for (v in raw) {
            if (v < mn) mn = v
            if (v > mx) mx = v
        }
        val range = (mx - mn).coerceAtLeast(1e-6f)
        val out = FloatArray(raw.size) { (raw[it] - mn) / range }
        normalizedCache[key] = out
        return out
    }

    private fun windowScore(
        left: Float, top: Float, right: Float, bottom: Float,
        thirds: List<Float>,
    ): Float {
        // 1) 落位:窗口当作"主体框"到三分热点的距离分
        val placement = rules.scoreBoxToPoints(left, top, right, bottom, thirds)

        // 2) 主体包含度
        val subject = if (subjectBBox != null && subjectBBox.width() > 0f) {
            val ix0 = subjectBBox.left.coerceAtLeast(left)
            val ix1 = subjectBBox.right.coerceAtMost(right)
            val iy0 = subjectBBox.top.coerceAtLeast(top)
            val iy1 = subjectBBox.bottom.coerceAtMost(bottom)
            if (ix1 > ix0 && iy1 > iy0)
                ((ix1 - ix0) * (iy1 - iy0)) / (subjectBBox.width() * subjectBBox.height())
            else 0f
        } else 0.5f

        // 3) 细节丰度(窗口边缘密度 vs 全图均值,钟形——空白与杂乱都扣分)
        val ix0 = (left * w).toInt()
        val iy0 = (top * h).toInt()
        val ix1 = (right * w).toInt().coerceAtMost(w)
        val iy1 = (bottom * h).toInt().coerceAtMost(h)
        val area = ((ix1 - ix0) * (iy1 - iy0)).coerceAtLeast(1)
        val edgeMeanW = boxSum(edgesI, ix0, iy0, ix1, iy1) / area
        val ratio = (edgeMeanW / (globalEdge + 1e-3f)).coerceIn(0.125f, 8f)
        val detailBell = 1f - (kotlin.math.abs(kotlin.math.ln(ratio)) / kotlin.math.ln(8f))

        // 4) 边界带简洁:窗口边缘 12% 带的边缘密度应低于内部
        val band = (min(ix1 - ix0, iy1 - iy0) * 0.12f).toInt().coerceAtLeast(1)
        val innerSum = boxSum(edgesI, ix0 + band, iy0 + band, ix1 - band, iy1 - band)
        val innerArea = ((ix1 - ix0 - 2 * band) * (iy1 - iy0 - 2 * band)).coerceAtLeast(1)
        val borderSum = boxSum(edgesI, ix0, iy0, ix1, iy1) - innerSum
        val borderArea = (area - innerArea).coerceAtLeast(1)
        val boundary = (1f - (borderSum / borderArea) / (innerSum / innerArea + 1e-3f))
            .coerceIn(0f, 1f)

        // 5) 曝光惩罚
        val brightFrac = boxSum(brightI, ix0, iy0, ix1, iy1) / area
        val crushFrac = boxSum(crushI, ix0, iy0, ix1, iy1) / area
        val expPen = 1f - ((brightFrac + crushFrac) * 1.5f).coerceIn(0f, 1f)

        return (0.40f * placement + 0.25f * subject.coerceIn(0f, 1f) +
            0.15f * detailBell.coerceIn(0f, 1f) +
            0.10f * boundary + 0.10f * expPen).coerceIn(0f, 1f)
    }

    private fun key(windowFrac: Float, gridN: Int): Long =
        (Math.round(windowFrac * 1000).toLong() shl 16) or gridN.toLong()
}
