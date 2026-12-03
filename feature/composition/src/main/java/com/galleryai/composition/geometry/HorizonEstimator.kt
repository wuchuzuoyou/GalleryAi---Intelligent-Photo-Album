package com.galleryai.composition.geometry

import com.galleryai.composition.perception.EdgeClutterAnalyzer
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * 几何水平/竖线倾角估计器（Phase 3 §3.1）：
 * 1. Android 端优先调用 NDK C++17 梯度区域生长 LSD 线段主方向拟合（`libcomposition_geom.so`，
 *    同步检出 Roll 水平倾角与左右建筑竖线汇聚偏差）；JVM 单元测试环境优雅降级纯 Kotlin 实现；
 * 2. 若无明显长直线段（非建筑/纯自然纹理场景），退化为局部积分梯度方向直方图；
 * 3. 仅在高置信度且位于 [0.6°, 6.0°] 安全拉直区间时建议自动拉直（保留刻意“荷兰角”）。
 */
internal object NativeHorizonBridge {
    private val loaded: Boolean by lazy {
        try {
            System.loadLibrary("composition_geom")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    @JvmStatic
    external fun nativeEstimateLs(
        luma: FloatArray,
        width: Int,
        height: Int,
        out3: FloatArray,
    ): Boolean

    fun tryEstimate(luma: FloatArray, width: Int, height: Int): FloatArray? {
        if (!loaded) return null
        val out = FloatArray(3)
        return try {
            if (nativeEstimateLs(luma, width, height, out)) out else null
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }
}

object HorizonEstimator {

    data class TiltEstimate(
        val degrees: Float,
        val confidence: Float,
        val autoStraightenRecommended: Boolean,
        val verticalSkewDegrees: Float = 0f,
        val fromNativeLsd: Boolean = false,
    )

    fun estimate(grid: EdgeClutterAnalyzer.LumaGrid): TiltEstimate {
        NativeHorizonBridge.tryEstimate(grid.luma, grid.width, grid.height)?.let { out ->
            val deg = out[0]
            val conf = out[1]
            val vSkew = out[2]
            if (conf >= 0.14f) {
                return TiltEstimate(
                    degrees = deg,
                    confidence = conf,
                    autoStraightenRecommended = InscribedRectSolver.shouldAutoStraighten(
                        deg, conf, minConfidence = 0.14f
                    ),
                    verticalSkewDegrees = vSkew,
                    fromNativeLsd = true,
                )
            }
        }
        return estimateFromLuma(grid.luma, grid.width, grid.height)
    }

    fun estimateFromLuma(luma: FloatArray, width: Int, height: Int): TiltEstimate {
        if (width < 12 || height < 12 || luma.size < width * height) {
            return TiltEstimate(0f, 0f, false)
        }
        val n = width * height
        val smoothed = FloatArray(n)
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val i = y * width + x
                smoothed[i] = (
                    luma[i] + luma[i - 1] + luma[i + 1] +
                        luma[i - width] + luma[i + width] +
                        luma[i - width - 1] + luma[i - width + 1] +
                        luma[i + width - 1] + luma[i + width + 1]
                    ) / 9f
            }
        }

        val gradMag = FloatArray(n)
        val rawGx = FloatArray(n)
        val rawGy = FloatArray(n)
        for (y in 2 until height - 2) {
            for (x in 2 until width - 2) {
                val i = y * width + x
                val gx = smoothed[i + 1] - smoothed[i - 1]
                val gy = smoothed[i + width] - smoothed[i - width]
                rawGx[i] = gx
                rawGy[i] = gy
                gradMag[i] = sqrt(gx * gx + gy * gy)
            }
        }

        // Phase A: 确定性共线长弦线段投票 (0.5°/bin, [-45°, +45°])
        val bins = 180
        val binStep = 90f / bins
        val chordHist = FloatArray(bins)
        var chordEnergy = 0f

        val edgePts = ArrayList<Int>(160)
        val step = maxOf(2, minOf(width, height) / 48)
        for (y in 3 until height - 3 step step) {
            for (x in 3 until width - 3 step step) {
                // 在小步长邻域内寻找局部最强的真实边缘像素
                var bestIdx = -1
                var bestM = 0.12f
                for (dy in 0 until step) {
                    val yy = (y + dy).coerceAtMost(height - 3)
                    for (dx in 0 until step) {
                        val xx = (x + dx).coerceAtMost(width - 3)
                        val idx = yy * width + xx
                        if (gradMag[idx] > bestM) {
                            bestM = gradMag[idx]
                            bestIdx = idx
                        }
                    }
                }
                if (bestIdx >= 0) edgePts += bestIdx
                if (edgePts.size >= 140) break
            }
            if (edgePts.size >= 140) break
        }

        fun hasEdgeNear(fx: Float, fy: Float): Boolean {
            val cx = fx.toInt().coerceIn(2, width - 3)
            val cy = fy.toInt().coerceIn(2, height - 3)
            for (oy in -1..1) {
                for (ox in -1..1) {
                    if (gradMag[(cy + oy) * width + (cx + ox)] >= 0.10f) return true
                }
            }
            return false
        }

        val minChord = maxOf(16f, minOf(width, height) * 0.18f)
        for (i in edgePts.indices) {
            val p1 = edgePts[i]
            val x1 = (p1 % width).toFloat()
            val y1 = (p1 / width).toFloat()
            val m1 = gradMag[p1]
            for (j in i + 1 until edgePts.size) {
                val p2 = edgePts[j]
                val x2 = (p2 % width).toFloat()
                val y2 = (p2 / width).toFloat()
                val dx = x2 - x1
                val dy = y2 - y1
                val dist = sqrt(dx * dx + dy * dy)
                if (dist < minChord) continue
                // 验证四分之一/二分之一/四分之三处同处于边缘上，过滤偶然跨线噪声
                if (!hasEdgeNear(x1 + dx * 0.5f, y1 + dy * 0.5f)) continue
                if (!hasEdgeNear(x1 + dx * 0.25f, y1 + dy * 0.25f)) continue
                if (!hasEdgeNear(x1 + dx * 0.75f, y1 + dy * 0.75f)) continue

                var deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
                deg = ((deg % 90f) + 90f) % 90f
                if (deg > 45f) deg -= 90f
                val w = dist * minOf(m1, gradMag[p2])
                val b = ((deg + 45f) / binStep).toInt().coerceIn(0, bins - 1)
                chordHist[b] += w
                chordEnergy += w
            }
        }

        if (chordEnergy > 0f) {
            return extractPeak(chordHist, chordEnergy, bins, binStep, minConf = 0.14f)
        }

        // Phase B: 无长直结构时回退至局部积分梯度方向直方图
        val intGx = boxFilterSeparable(rawGx, width, height, radius = 3)
        val intGy = boxFilterSeparable(rawGy, width, height, radius = 3)
        val hist = FloatArray(bins)
        var totalEnergy = 0f
        for (y in 4 until height - 4) {
            for (x in 4 until width - 4) {
                val i = y * width + x
                val gx = intGx[i]
                val gy = intGy[i]
                val mag = sqrt(gx * gx + gy * gy)
                if (mag < 0.02f) continue
                var tangentDeg = Math.toDegrees(atan2((-gx).toDouble(), gy.toDouble())).toFloat()
                tangentDeg = ((tangentDeg % 90f) + 90f) % 90f
                if (tangentDeg > 45f) tangentDeg -= 90f
                val b = ((tangentDeg + 45f) / binStep).toInt().coerceIn(0, bins - 1)
                hist[b] += mag
                totalEnergy += mag
            }
        }
        if (totalEnergy <= 1e-4f) return TiltEstimate(0f, 0f, false)
        return extractPeak(hist, totalEnergy, bins, binStep, minConf = 0.14f)
    }

    private fun extractPeak(
        hist: FloatArray,
        totalEnergy: Float,
        bins: Int,
        binStep: Float,
        minConf: Float,
    ): TiltEstimate {
        val smoothHist = FloatArray(bins)
        for (b in 0 until bins) {
            val bm2 = hist[(b - 2 + bins) % bins]
            val bm1 = hist[(b - 1 + bins) % bins]
            val bp1 = hist[(b + 1) % bins]
            val bp2 = hist[(b + 2) % bins]
            smoothHist[b] = bm2 * 0.1f + bm1 * 0.2f + hist[b] * 0.4f + bp1 * 0.2f + bp2 * 0.1f
        }
        var bestBin = 0
        for (b in 1 until bins) {
            if (smoothHist[b] > smoothHist[bestBin]) bestBin = b
        }
        var wSum = 0f
        var angSum = 0f
        for (delta in -3..3) {
            val b = (bestBin + delta + bins) % bins
            val weight = hist[b]
            wSum += weight
            angSum += weight * (-45f + (bestBin + delta + 0.5f) * binStep)
        }
        var refinedDeg = if (wSum > 1e-5f) angSum / wSum else (-45f + (bestBin + 0.5f) * binStep)
        if (refinedDeg > 45f) refinedDeg -= 90f
        if (refinedDeg <= -45f) refinedDeg += 90f

        val confidence = (wSum / totalEnergy).coerceIn(0f, 1f)
        val recommend = InscribedRectSolver.shouldAutoStraighten(refinedDeg, confidence, minConfidence = minConf)
        return TiltEstimate(
            degrees = if (abs(refinedDeg) < 0.25f) 0f else refinedDeg,
            confidence = confidence,
            autoStraightenRecommended = recommend,
        )
    }

    private fun boxFilterSeparable(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val tmp = FloatArray(w * h)
        val dst = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val x0 = (x - radius).coerceAtLeast(0)
                val x1 = (x + radius).coerceAtMost(w - 1)
                var s = 0f
                for (xx in x0..x1) s += src[row + xx]
                tmp[row + x] = s / (x1 - x0 + 1)
            }
        }
        for (x in 0 until w) {
            for (y in 0 until h) {
                val y0 = (y - radius).coerceAtLeast(0)
                val y1 = (y + radius).coerceAtMost(h - 1)
                var s = 0f
                for (yy in y0..y1) s += tmp[yy * w + x]
                dst[y * w + x] = s / (y1 - y0 + 1)
            }
        }
        return dst
    }
}
