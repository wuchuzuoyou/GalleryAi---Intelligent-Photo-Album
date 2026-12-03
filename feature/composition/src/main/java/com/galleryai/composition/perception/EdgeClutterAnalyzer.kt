package com.galleryai.composition.perception

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * 边缘干扰能量分析器（Phase 2 §3.3）：
 * 在 384px 级降采样亮度网格上扫描候选框四条内边缘带 B_edge（内缩 ~4%），检测两类边界硬伤：
 * 1. **高光刺眼能量（Glare）**：框边缘孤立极亮斑（如切了一半的亮窗、反光招牌），远高于框内平均亮度；
 * 2. **边缘截断突变（Edge Gradient Cut）**：紧贴裁切外框 1~2 像素的高对比突变（疑似切穿路人/灯杆等边界干扰物）。
 *
 * 核心算法全部面向纯浮点亮度网格，可在 JVM 单测上确定性验证。
 */
object EdgeClutterAnalyzer {

    data class LumaGrid(
        val width: Int,
        val height: Int,
        val luma: FloatArray, // [0f..1f] row-major
    )

    data class ClutterReport(
        val glareEnergy: Float,
        val gradientCutEnergy: Float,
        val totalPenalty: Float,
    )

    fun extractLumaGrid(bitmap: Bitmap, maxEdge: Int = 384): LumaGrid {
        val longest = maxOf(bitmap.width, bitmap.height).coerceAtLeast(1)
        val scale = if (longest > maxEdge) maxEdge.toFloat() / longest else 1f
        val w = (bitmap.width * scale).toInt().coerceAtLeast(16)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(16)
        val src = if (w != bitmap.width || h != bitmap.height) {
            Bitmap.createScaledBitmap(bitmap, w, h, true)
        } else bitmap
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        if (src !== bitmap) src.recycle()

        val luma = FloatArray(w * h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            luma[i] = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        }
        return LumaGrid(w, h, luma)
    }

    /**
     * 计算指定归一化裁切框四条内边缘带的综合干扰能量 [0f, 1f]。
     */
    fun analyzeCropBorder(
        grid: LumaGrid,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ): ClutterReport {
        val w = grid.width
        val h = grid.height
        if (w < 8 || h < 8 || grid.luma.size < w * h) {
            return ClutterReport(0f, 0f, 0f)
        }
        val x0 = (left * w).toInt().coerceIn(0, w - 2)
        val y0 = (top * h).toInt().coerceIn(0, h - 2)
        val x1 = (right * w).toInt().coerceIn(x0 + 2, w - 1)
        val y1 = (bottom * h).toInt().coerceIn(y0 + 2, h - 1)
        val cw = x1 - x0 + 1
        val ch = y1 - y0 + 1
        val band = maxOf(1, (minOf(cw, ch) * 0.04f).toInt()).coerceAtMost(minOf(cw, ch) / 4)

        // 先抽样估算框内中心区平均亮度，用于辨别"边缘反常高光"
        var interiorSum = 0f
        var interiorCount = 0
        val step = maxOf(1, minOf(cw, ch) / 24)
        var sy = y0 + band
        while (sy <= y1 - band) {
            var sx = x0 + band
            while (sx <= x1 - band) {
                interiorSum += grid.luma[sy * w + sx]
                interiorCount++
                sx += step
            }
            sy += step
        }
        val meanLuma = if (interiorCount > 0) interiorSum / interiorCount else 0.5f
        val glareThreshold = (meanLuma + 0.30f).coerceIn(0.76f, 0.96f)

        var edgePixels = 0
        var glareHits = 0f
        var gradHits = 0f

        for (y in y0..y1) {
            val inTopBottom = (y - y0 < band) || (y1 - y < band)
            for (x in x0..x1) {
                val inLeftRight = (x - x0 < band) || (x1 - x < band)
                if (!inTopBottom && !inLeftRight) continue

                val idx = y * w + x
                val lum = grid.luma[idx]
                edgePixels++
                if (lum >= glareThreshold) {
                    val excess = ((lum - glareThreshold) / (1f - glareThreshold).coerceAtLeast(0.05f))
                        .coerceIn(0f, 1f)
                    glareHits += 0.4f + 0.6f * excess
                }
                val gxPlus = if (x + 1 < w) abs(grid.luma[idx + 1] - lum) else 0f
                val gxMinus = if (x - 1 >= 0) abs(lum - grid.luma[idx - 1]) else 0f
                val gyPlus = if (y + 1 < h) abs(grid.luma[idx + w] - lum) else 0f
                val gyMinus = if (y - 1 >= 0) abs(lum - grid.luma[idx - w]) else 0f
                val grad = maxOf(gxPlus, gxMinus, gyPlus, gyMinus)
                if (grad >= 0.16f) {
                    gradHits += ((grad - 0.16f) / 0.45f).coerceIn(0f, 1f)
                }
            }
        }
        if (edgePixels == 0) return ClutterReport(0f, 0f, 0f)

        val glareEnergy = (glareHits / edgePixels * 4.5f).coerceIn(0f, 1f)
        val gradCutEnergy = (gradHits / edgePixels * 3.5f).coerceIn(0f, 1f)
        val total = (0.55f * glareEnergy + 0.45f * gradCutEnergy).coerceIn(0f, 1f)
        return ClutterReport(glareEnergy, gradCutEnergy, total)
    }
}
