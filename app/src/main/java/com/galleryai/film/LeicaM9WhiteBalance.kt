package com.galleryai.film

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.round

internal class LeicaM9WhiteBalance(bytes: ByteArray) {
    private val table = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val xHi = short(2)
    private val xLo = short(4)
    private val yHi = short(6)
    private val yLo = short(8)
    private val r0 = (2110 shl 13) / (4596 + 4621)
    private val b0 = (3858 shl 13) / (4596 + 4621)
    private val r1 = (1719 shl 13) / (2644 + 2684)
    private val b1 = (1492 shl 13) / (2644 + 2684)

    init {
        require(bytes.size == 3528 && xHi != xLo && yHi != yLo) { "Invalid M9 white balance asset" }
    }

    data class Point(val x: Int, val y: Int)

    private val xCount = table.getInt(0x208)
    private val yCount = table.getInt(0x2d4)
    private val rowStarts = IntArray(xCount + 1) { if (it == xCount) yCount else table.getInt(0x20c + 4 * it) }
    private val xBreaks = IntArray(xCount) { table.getInt(0x2d8 + 4 * it) }
    private val yBreaks = IntArray(yCount) { table.getInt(0x3a0 + 4 * it) }
    private val zoneIds = IntArray(yCount) { table.getInt(0x8b4 + 4 * it) }

    fun neutral(spec: String): FloatArray =
        neutralOrNull(spec) ?: error("Invalid M9 white balance spec: $spec")

    fun neutralOrNull(spec: String): FloatArray? {
        val key = spec.trim().lowercase()
        val offsets = presets[key]
        val (x, y) = if (offsets != null) {
            short(offsets.first) to short(offsets.second)
        } else {
            if (',' in key) return null
            val temperature = (if (key.endsWith("k")) key.dropLast(1) else key).toFloatOrNull() ?: return null
            if (!temperature.isFinite()) return null
            kelvin(temperature)
        }
        return neutral(Point(x, y))
    }

    fun neutral(point: Point): FloatArray {
        val (x, y) = point
        val rq = r1 + (x - xLo).toFloat() * (r0 - r1) / (xHi - xLo)
        val bq = b1 + (y - yLo).toFloat() * (b0 - b1) / (yHi - yLo)
        return floatArrayOf(rq / 4096f, 1f, bq / 4096f)
    }

    /** BF547 1.216 AWB. Block means are unbalanced M9 14-bit codes. BV is APEX BV in Q8. */
    fun select(blocks: DoubleArray, bv: Int): Point {
        require(blocks.size == 20 * 30 * 3)
        val sx = ((xHi - xLo) shl 12) / (r0 - r1)
        val sy = ((yHi - yLo) shl 12) / (b0 - b1)
        val count = IntArray(14)
        val sumX = LongArray(14)
        val sumY = LongArray(14)
        val strict = (0 until blocks.size step 3).count { valid(blocks, it, false) } >= 10
        for (i in blocks.indices step 3) {
            if (!valid(blocks, i, !strict)) continue
            val green = blocks[i + 1]
            val rq = floor(blocks[i] / green * 4096).toLong()
            val bq = floor(blocks[i + 2] / green * 4096).toLong()
            val x = xLo + (((rq - r1) * sx) shr 12).toInt()
            val y = yLo + (((bq - b1) * sy) shr 12).toInt()
            val zone = zoneOf(x, y)
            count[zone]++
            sumX[zone] += x.toLong()
            sumY[zone] += y.toLong()
        }
        if (count.sum() == 0) return Point(short(0x1f2), short(0x200))
        val centersX = centers(count, sumX, 0x10)
        val centersY = centers(count, sumY, 0x38)
        val total = weightedZones.sumOf { count[it] }
        val weights = IntArray(14)
        if (total > 0) for (zone in weightedZones) weights[zone] = populationWeight(count[zone] * 100 / total)
        val inhibition = inhibition(weights)
        var sum = 0
        var xSum = 0
        var ySum = 0
        for ((zone, column) in meterZones) {
            val base = weights[zone] + inhibition[zone]
            val meter = meterWeight(bv, column)
            val weight = (base + if (base <= 0 && meter > 0) meter shr 1 else meter).coerceAtLeast(0)
            sum += weight
            xSum += weight * centersX[zone]
            ySum += weight * centersY[zone]
        }
        var x = if (sum > 0) xSum / sum else centersX[6]
        var y = if (sum > 0) ySum / sum else centersY[6]
        if (count[0] > 0) {
            val pct = count[0] * 100 / (total + count[0])
            val max = short(0x1d6)
            val lo = short(0x1d8)
            val hi = short(0x1da)
            val blend = when {
                pct < lo -> 0
                pct < hi -> ((pct - lo) * ((max shl 8) / (hi - lo))) shr 8
                else -> max
            }
            x = (((100 - blend) * x + blend * centersX[0]) / 100).coerceIn(x - 90, x + 90)
            y = (((100 - blend) * y + blend * centersY[0]) / 100).coerceIn(y - 50, y + 50)
        }
        return limitWhite(x, y)
    }

    private fun valid(blocks: DoubleArray, i: Int, relaxed: Boolean): Boolean {
        val min = minOf(blocks[i], blocks[i + 1], blocks[i + 2])
        val max = maxOf(blocks[i], blocks[i + 1], blocks[i + 2])
        return if (relaxed) min > 1 && max < 16300 else min > 100 && max <= 13499
    }

    private fun zoneOf(x: Int, y: Int): Int {
        val row = upperBound(x, xBreaks, 0, xBreaks.size)
        if (row < 0) return 0
        val col = upperBound(y, yBreaks, rowStarts[row], rowStarts[row + 1])
        return if (col < 0) 0 else zoneIds[col]
    }

    private fun upperBound(value: Int, breaks: IntArray, start: Int, end: Int): Int {
        if (value < 0 || start >= end || value >= breaks[end - 1]) return -1
        var lo = start
        var hi = end
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (value < breaks[mid]) hi = mid else lo = mid + 1
        }
        return lo
    }

    private fun centers(count: IntArray, sums: LongArray, offset: Int) = IntArray(14) { z ->
        val center = short(offset + z * 2)
        val n = count[z]
        when {
            n == 0 || z == 9 -> center
            n <= 10 -> ((10 - n) * center + n * (sums[z] / n).toInt()) / 10
            else -> (sums[z] / n).toInt()
        }
    }

    private fun populationWeight(pct: Int): Int {
        val max = short(0x0a)
        val min = short(0x0c)
        val knee = short(0x0e)
        if (max <= min || knee !in 1..99 || pct !in 1..100) return 0
        if (pct <= knee) return pct * min / knee
        return min + ((((max - min) shl 8) / (100 - knee) * (pct - knee)) shr 8)
    }

    private fun meterWeight(bv: Int, col: Int): Int {
        fun row(index: Int) = short(0x60 + index * 14 + col * 2)
        val peak = row(0)
        val start = row(1)
        val rise = row(2)
        val fall = row(3)
        val end = row(4)
        val secondStart = row(5)
        val secondEnd = row(6)
        val secondPeak = row(7)
        return when {
            bv <= start -> 0
            bv <= rise -> ((bv - start) * (peak / (rise - start))) shr 8
            bv <= fall -> peak shr 8
            bv <= end -> (peak - (bv - fall) * (peak / (end - fall))) shr 8
            bv <= secondStart -> 0
            bv > secondEnd -> secondPeak shr 8
            else -> (secondPeak - (bv - secondStart) * (secondPeak / (secondEnd - secondStart))) shr 8
        }
    }

    private fun inhibition(w: IntArray): IntArray {
        val z1 = w[1]
        val z3 = w[3]
        val z4 = w[4]
        val z5 = w[5]
        val z6 = w[6]
        val z7 = w[7]
        val z8 = w[8]
        val z9 = w[9]
        val z10 = w[10]
        val z11 = w[11]
        val z12 = w[12]
        val z13 = w[13]
        return IntArray(14).also {
            it[7] = z4 - z13 - ((z10 + z9 + z1 + z3 + z11) shr 1) - z12
            it[3] = -(z4 shr 1) - (z8 shl 1) - z7 + z12 - 3 * (z9 + z10 + z11)
            it[8] = (z6 shr 1) + 2 * z4 - z1 - z3 + 2 * z11 - z12 - z13 + (z7 shr 2)
            it[6] = -z10
            it[1] = -z4 - ((z8 + z10) shl 1) - (z9 shl 2) + z13 - z7 - 3 * z11
            it[10] = -z4 - (z6 shr 1) - z7 - z1 - z12 - z13 - 2 * (z3 + z11)
            it[9] = -z4 - 5 * (z1 + z3 + z12 + z13)
            it[5] = (z3 shr 1) + (z7 shr 1) + (z12 shr 1) - z8 - 4 * (z9 + z10 + z11 + z13)
        }
    }

    private fun limitWhite(x: Int, y: Int): Point {
        val xl = short(0x1dc)
        val yl = short(0x1de)
        val xm = short(0x1e0)
        val ym = short(0x1e2)
        val xr = short(0x1e4)
        val yr = short(0x1e6)
        if (x <= xm) {
            if (y <= ym) return Point(xm, ym)
            if (xl != xm && yl != ym) {
                val edge = ym + ((Math.floorDiv((yl - ym) shl 6, xl - xm) * (x - xm)) shr 6)
                if (y >= edge) return Point(xm + (y - ym) * (xl - xm) / (yl - ym), y)
            }
        } else if (y <= ym && xr != xm) {
            val edge = ym + ((Math.floorDiv((yr - ym) shl 6, xr - xm) * (x - xm)) shr 6)
            return Point(x, maxOf(y, edge))
        }
        return Point(x, y)
    }

    private fun short(offset: Int) = table.getShort(offset).toInt()

    private fun kelvin(temperature: Float): Pair<Int, Int> {
        val target = temperature.coerceIn(steps.first().toFloat(), steps.last().toFloat())
        val upper = steps.indexOfFirst { it >= target }.coerceAtLeast(1)
        val lower = upper - 1
        val fraction = (target - steps[lower]) / (steps[upper] - steps[lower])
        fun interpolate(offset: Int): Int {
            val a = short(offset + lower * 2)
            val b = short(offset + upper * 2)
            return round(a + (b - a) * fraction).toInt()
        }
        return interpolate(0xd6) to interpolate(0x156)
    }

    companion object {
        const val ASSET = "film/anycam/awb_p3.bin"
        private val weightedZones = intArrayOf(1, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13)
        private val meterZones = listOf(1 to 0, 3 to 1, 6 to 2, 7 to 3, 5 to 3, 8 to 4, 9 to 5, 10 to 6)
        private val steps = (2000..5000 step 100).toList() +
            (5200..8000 step 200).toList() + (8300..13100 step 300).toList()
        private val presets = mapOf(
            "daylight" to (0x1f2 to 0x200), "cloudy" to (0x1f8 to 0x206), "shade" to (0x1f6 to 0x204),
            "tungsten" to (0x1ec to 0x1fa), "fluorescent" to (0x1ee to 0x1fc),
            "flash" to (0x1f0 to 0x1fe), "preset6" to (0x1f4 to 0x202),
        )
    }
}
