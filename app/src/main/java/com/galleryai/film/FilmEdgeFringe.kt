package com.galleryai.film

import java.util.BitSet
import java.util.concurrent.CancellationException

/** Removes local magenta and cyan outliers at high contrast boundaries. */
internal object FilmEdgeFringe {
    private const val RADIUS = 8
    private const val ROW_COUNT = RADIUS * 2 + 1
    private val axisY = intArrayOf(0, 1, 1, 1)
    private val axisX = intArrayOf(1, 0, 1, -1)

    /**
     * [skip] 中的像素不做紫边/绿边修复 —— 高光去饱和把像素拉向白后，
     * "半拉白"的中间值会落在紫边判定区间（min(R,B)-G ≥ 12），强行修色反而产生杂色。
     */
    fun apply(pixels: IntArray, width: Int, height: Int, cancelled: () -> Boolean, skip: BitSet? = null) {
        if (width < 3 || height < 3) return
        val purpleSeeds = BitSet()
        val greenSeeds = BitSet()
        // Keep original neighbours in rolling rows without copying the entire frame.
        val rows = Array(ROW_COUNT) { IntArray(width) }
        for (y in 0..minOf(RADIUS, height - 1)) {
            pixels.copyInto(rows[y], 0, y * width, (y + 1) * width)
        }
        for (y in 0 until height) {
            if (cancelled()) throw CancellationException("胶片渲染已取消")
            val next = y + RADIUS
            if (y > 0 && next < height) {
                pixels.copyInto(rows[next % ROW_COUNT], 0, next * width, (next + 1) * width)
            }
            val row = rows[y % ROW_COUNT]
            for (x in 0 until width) {
                if (skip != null && skip.get(y * width + x)) continue
                val pixel = row[x]
                val r = red(pixel)
                val g = green(pixel)
                val b = blue(pixel)
                val purple = minOf(r, b) - g
                if (purple >= 12 && minOf(r, b) >= 96) {
                    if (isPurpleFringe(rows, x, y, width, height, luma(pixel), purple)) {
                        val index = y * width + x
                        pixels[index] = removePurple(pixel)
                        purpleSeeds.set(index)
                    }
                } else if (g >= 105 && g - minOf(r, b) >= 13 && g >= b - 8) {
                    // 绿边不只表现为 G>R（对红欠佳的镜头）：G>B 的青绿偏移同属杂色，
                    // 但必须排除正常蓝天（B 明显高于 G）在暗树枝边界处被误判并染成橙边。
                    val excess = greenExcess(rows, x, y, width, height, luma(pixel), g - minOf(r, b))
                    if (excess == 0) continue
                    val index = y * width + x
                    val corrected = removeGreen(pixel, excess - 4)
                    pixels[index] = corrected
                    if (corrected != pixel) greenSeeds.set(index)
                }
            }
        }
        // Some fringe pixels are too pale to confidently detect by
        // themselves. Use only confirmed neighbouring pixels as seeds.
        if (!purpleSeeds.isEmpty) softenFringeFalloff(pixels, width, height, purpleSeeds, true, cancelled)
        if (!greenSeeds.isEmpty) softenFringeFalloff(pixels, width, height, greenSeeds, false, cancelled)
    }

    private fun softenFringeFalloff(
        pixels: IntArray, width: Int, height: Int, seeds: BitSet,
        isPurple: Boolean, cancelled: () -> Boolean,
    ) {
        val handled = BitSet()
        val reach = if (isPurple) 3 else 2
        var seed = seeds.nextSetBit(0)
        var lastRow = -1
        while (seed >= 0) {
            val y = seed / width
            val x = seed % width
            if (y != lastRow) {
                if (cancelled()) throw CancellationException("胶片渲染已取消")
                lastRow = y
            }
            val light = luma(pixels[seed])
            for (ny in maxOf(0, y - reach)..minOf(height - 1, y + reach)) {
                for (nx in maxOf(0, x - reach)..minOf(width - 1, x + reach)) {
                    val distance = kotlin.math.abs(nx - x) + kotlin.math.abs(ny - y)
                    if (distance > reach) continue
                    val index = ny * width + nx
                    if (seeds[index] || handled[index]) continue
                    val pixel = pixels[index]
                    val r = red(pixel)
                    val g = green(pixel)
                    val b = blue(pixel)
                    val relativeLight = luma(pixel) - light
                    val corrected = if (isPurple) {
                        val excess = minOf(r, b) - g
                        if (excess < 3 || minOf(r, b) < 92 || relativeLight < -32) continue
                        removePurple(pixel)
                    } else {
                        val excess = g - minOf(r, b)
                        if (excess < 10 || g < 112 || g < b - 8 || relativeLight < -14) continue
                        // Near the brighter side only; keep green in the
                        // darker leaf itself and leave a natural transition.
                        removeGreen(pixel, (excess - 7) * 3 / 4)
                    }
                    if (corrected != pixel) {
                        pixels[index] = corrected
                        handled.set(index)
                    }
                }
            }
            seed = seeds.nextSetBit(seed + 1)
        }
    }

    private fun removePurple(pixel: Int): Int {
        val red = red(pixel)
        val green = green(pixel)
        val blue = blue(pixel)
        // Red and blue may both overshoot green by different amounts.
        // Balance the two before removing the magenta excess so a blue
        // or pink tint does not remain around the white reflection.
        val balance = (red - blue) * 3 / 8
        val r = red - balance
        val b = blue + balance
        val step = (minOf(r, b) - green - 2).coerceAtLeast(0) / 2
        return pack(pixel, r - step, green + step, b - step)
    }

    private fun removeGreen(pixel: Int, excess: Int): Int {
        val r = red(pixel)
        val g = green(pixel)
        val b = blue(pixel)
        // A green halo need not have an elevated blue channel. Protect
        // blue where it is already low and preserve weighted luma.
        val cyan = b >= g - 14
        val redGain = if (cyan) 3 else 2
        val step = minOf(excess / (redGain + 1), (255 - r) / redGain, if (cyan) minOf(g, b) else g)
        return if (step > 0) pack(pixel, r + redGain * step, g - step, if (cyan) b - step else b) else pixel
    }

    private fun isPurpleFringe(
        rows: Array<IntArray>, x: Int, y: Int, w: Int, h: Int, center: Int, purple: Int,
    ): Boolean {
        val similar = maxOf(9, purple * 65 / 100)
        val nearSimilar = maxOf(9, purple * 70 / 100)
        var dark = 255
        var darkAny = 255
        var neutral = 0
        var white = 0
        var nearby = 0
        var narrowest = Int.MAX_VALUE
        var boundedAxes = 0
        var darkAcross = false
        for (axis in axisX.indices) {
            val dx = axisX[axis]
            val dy = axisY[axis]
            var width = 0
            var cleanSides = 0
            var darkSides = 0
            for (side in 0..1) {
                val direction = if (side == 0) 1 else -1
                var cleanDistance = RADIUS + 1
                var sideDark = 255
                for (distance in 1..RADIUS) {
                    val d = direction * distance
                    val p = sample(rows, x + dx * d, y + dy * d, w, h)
                    val r = red(p)
                    val g = green(p)
                    val b = blue(p)
                    val magenta = minOf(r, b) - g
                    val light = luma(p)
                    darkAny = minOf(darkAny, light)
                    sideDark = minOf(sideDark, light)
                    if (magenta < similar && cleanDistance > RADIUS) cleanDistance = distance
                    if (distance == 1 && magenta >= nearSimilar) nearby++
                    if (magenta <= 9) dark = minOf(dark, light)
                    val spread = maxOf(r, g, b) - minOf(r, g, b)
                    if (distance <= 6) {
                        if (magenta <= 10 && spread <= 48) neutral = maxOf(neutral, light)
                        if (magenta <= 8 && spread <= 30) white = maxOf(white, light)
                    }
                }
                width += cleanDistance
                if (cleanDistance <= RADIUS) cleanSides++
                if (sideDark <= center - 26) darkSides++
            }
            if (cleanSides == 2) boundedAxes++
            if (darkSides == 2) darkAcross = true
            narrowest = minOf(narrowest, width)
        }
        val isolatedEdge = nearby <= 5 && narrowest <= 5 && dark <= center - 31 &&
            neutral >= maxOf(150, center - 36) && neutral - dark >= 53
        // A thin coloured reflection can fill every immediate neighbour.
        // Require a clean white core and a finite spot or dark on both sides.
        val specular = narrowest <= 7 && (boundedAxes == 4 || darkAcross) &&
            white >= maxOf(205, center - 12) && darkAny <= center - 26 && white - darkAny >= 68
        // 密集边缘（逆光树枝 vs 过曝天空这类剪影边界）：紫边沿边界连续分布，
        // isolatedEdge 的"孤立"假设不成立。用「两侧都暗」的结构特征识别——
        // 真实的紫色物体（花/灯）两侧不会同时压暗，因此不会误伤。
        val denseEdge = purple >= 14 && darkAcross &&
            nearby >= 6 && narrowest <= 12 && dark <= center - 20
        return isolatedEdge || specular || denseEdge
    }

    private fun greenExcess(
        rows: Array<IntArray>, x: Int, y: Int, w: Int, h: Int, center: Int, greenRed: Int,
    ): Int {
        var excess = 0
        for (axis in axisX.indices) {
            for (side in 0..1) {
                val direction = if (side == 0) 1 else -1
                val dx = axisX[axis] * direction
                val dy = axisY[axis] * direction
                for (a in 1..6) {
                    val lightPixel = sample(rows, x + dx * a, y + dy * a, w, h)
                    val light = luma(lightPixel)
                    if (light < maxOf(197, center - 12)) continue
                    val lightGreen = green(lightPixel) - minOf(red(lightPixel), blue(lightPixel))
                    if (lightGreen > 15 || greenRed - lightGreen < 7) continue
                    val firstDistance = maxOf(if (a % 2 == 0) 2 else 1, a - 4)
                    for (b in firstDistance..minOf(6, a + 4) step 2) {
                        val darkPixel = sample(rows, x - dx * b, y - dy * b, w, h)
                        val dark = luma(darkPixel)
                        if (dark > center - 10 || light - dark < 44) continue
                        val darkGreen = green(darkPixel) - minOf(red(darkPixel), blue(darkPixel))
                        if (darkGreen > 24 || greenRed - darkGreen < 7) continue
                        val span = light - dark
                        val fromDark = (center - dark).coerceIn(0, span)
                        val expected = ((darkGreen * (span - fromDark) + lightGreen * fromDark) / span)
                            .coerceAtLeast(1)
                        val delta = greenRed - expected
                        if (delta >= 12) excess = maxOf(excess, delta)
                    }
                }
            }
        }
        return excess
    }

    private fun sample(rows: Array<IntArray>, x: Int, y: Int, w: Int, h: Int): Int =
        rows[y.coerceIn(0, h - 1) % ROW_COUNT][x.coerceIn(0, w - 1)]

    private fun red(pixel: Int) = pixel ushr 16 and 255
    private fun green(pixel: Int) = pixel ushr 8 and 255
    private fun blue(pixel: Int) = pixel and 255
    private fun luma(pixel: Int) = (red(pixel) + 2 * green(pixel) + blue(pixel)) / 4
    private fun pack(pixel: Int, r: Int, g: Int, b: Int) =
        (pixel and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
}
