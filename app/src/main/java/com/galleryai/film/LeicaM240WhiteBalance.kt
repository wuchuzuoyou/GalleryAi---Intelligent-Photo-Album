package com.galleryai.film

import com.galleryai.dcp.DcpProfile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.floor
import kotlin.math.roundToInt

/** Leica Typ 240 AWB (`anycam/engines/m240_awb.py`): auto, presets, and 63-step Kelvin ladder. */
internal class LeicaM240WhiteBalance(bytes: ByteArray) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
        require(bytes.copyOf(8).toString(Charsets.US_ASCII) == "M240AWB1")
        position(8)
    }
    private fun shorts(n: Int) = IntArray(n) { data.short.toInt() }
    private fun ints(n: Int) = IntArray(n) { data.int }

    private val axis = shorts(4)
    private val pct = shorts(3)
    private val defaultX = shorts(16)
    private val defaultY = shorts(16)
    private val curves = Array(8) { shorts(7) }
    private val presetsXy = shorts(16).let { p -> List(8) { i -> p[2 * i] to p[2 * i + 1] } }
    private val kelvinXy = shorts(128).let { k -> List(64) { i -> k[2 * i] to k[2 * i + 1] } }
    private val gray = shorts(3)
    private val locus = shorts(7)
    private val threshold = IntArray(6) { data.short.toInt() and 65535 }
    private val calibration = IntArray(8) { data.short.toInt() and 65535 }
    private val xBounds = ints(data.int)
    private val pointers = ints(xBounds.size + 1)
    private val yBounds = ints(data.int)
    private val zones = ints(yBounds.size)
    private val reference = intArrayOf(
        div(calibration[0] shl 13, calibration[1] + calibration[2]),
        div(calibration[3] shl 13, calibration[1] + calibration[2]),
        div(calibration[4] shl 13, calibration[5] + calibration[6]),
        div(calibration[7] shl 13, calibration[5] + calibration[6]),
    )

    init { require(!data.hasRemaining() && pointers.last() == yBounds.size) }

    private fun findUpper(value: Int, table: IntArray, from: Int, until: Int): Int {
        if (value < 0 || until <= from || value >= table[until - 1]) return -1
        var low = from
        var high = until
        while (low < high) {
            val mid = (low + high) ushr 1
            if (table[mid] <= value) low = mid + 1 else high = mid
        }
        return low
    }

    private fun brightnessWeight(bv: Int, cluster: Int): Int {
        val column = BV_COLUMNS[cluster]
        val first = curves[0][column]
        val t0 = curves[1][column]
        val t1 = curves[2][column]
        val t2 = curves[3][column]
        val t3 = curves[4][column]
        val t4 = curves[5][column]
        val t5 = curves[6][column]
        val last = curves[7][column]
        val result = when {
            bv <= t0 -> 0
            bv < t1 -> div((bv - t0) * first, t1 - t0)
            bv <= t2 -> first
            bv <= t3 -> first - (bv - t2) * div(first, t3 - t2)
            bv <= t4 -> 0
            bv <= t5 -> div((bv - t4) * last, t5 - t4)
            else -> last
        }
        return result.toShort().toInt() shr 8
    }

    private fun percentageWeight(value: Int): Int {
        val (high, low, step) = pct
        if (high <= low) return 0
        val result = when {
            value <= step -> div(value * low, step)
            value <= 100 -> low + ((value - step) * div((high - low) shl 8, 100 - step) shr 8)
            else -> 0
        }
        return result.toShort().toInt().coerceAtLeast(0)
    }

    data class Point(val x: Int, val y: Int, val red: Int, val blue: Int)
    data class Balance(val point: Point, val white: FloatArray, val targetScale: FloatArray)

    fun select(counts: IntArray, bv: Int): Point {
        require(counts.size == 900 * 3)
        val (x0, x1, y0, y1) = axis
        val (r0, b0, r1, b1) = reference
        val sx = div((x0 - x1) shl 12, r0 - r1)
        val sy = div((y0 - y1) shl 12, b0 - b1)
        val xs = IntArray(16)
        val ys = IntArray(16)
        val size = IntArray(16)
        for (i in counts.indices step 3) {
            // Python's <<2/>>4 on the firmware's four-times-mean block yields these counts.
            val r = counts[i].coerceAtLeast(1)
            val g = counts[i + 1].coerceAtLeast(1)
            val b = counts[i + 2].coerceAtLeast(1)
            if (minOf(r, g, b) < threshold[0] || maxOf(r, g, b) > threshold[1]) continue
            val x = (((div(r shl 13, 2 * g) - r1) * sx shr 12) + x1).toShort().toInt()
            val y = (((div(b shl 13, 2 * g) - b1) * sy shr 12) + y1).toShort().toInt()
            val column = findUpper(x, xBounds, 0, xBounds.size)
            val row = if (column < 0) -1 else findUpper(y, yBounds, pointers[column], pointers[column + 1])
            val zone = if (row < 0) 0 else zones[row] and 255
            val cluster = when (zone) {
                in 1..15 -> zone
                0, in 16..19 -> 0
                else -> continue
            }
            xs[cluster] += x
            ys[cluster] += y
            size[cluster]++
        }
        val total = size.sum()
        val share = IntArray(16) { div(size[it] * 100, total) }
        fun center(sum: IntArray, defaults: IntArray, i: Int): Int = when {
            size[i] < 10 || i == 2 || i == 5 -> defaults[i]
            i == 0 -> sum[i] / size[i]
            else -> (3 * defaults[i] + sum[i] / size[i]) / 4
        }
        val px = IntArray(16) { center(xs, defaultX, it) }
        val py = IntArray(16) { center(ys, defaultY, it) }
        val bw = IntArray(16) { if (it in BRIGHTNESS_CLUSTERS) brightnessWeight(bv, it) else 0 }
        val pw = IntArray(16) { percentageWeight(share[it]) * if (it == 4 || it == 5) 2 else 1 }
        val p123 = share[1] + share[2] + share[3]
        val suppression = IntArray(16)
        if (p123 in 1..10) {
            val inverse = 1f / (0.1f * p123)
            for (i in 1..2) suppression[i] = ((-bw[i] * inverse).toDouble() * 0.9).toInt()
        }
        if (p123 >= 20) {
            val scale = if (p123 > 30) 1.0 else ((p123 - 10) * 0.05f).toDouble()
            for (i in BLENDED_CLUSTERS) suppression[i] = (-(bw[if (i >= 10) 11 else i] + pw[i]) * scale).toInt()
        } else {
            for (i in intArrayOf(7, 9)) if (share[i] in 1..7) suppression[i] = (-bw[i] * (1f / (0.125f * share[i]))).toInt()
            for (i in 10..14) if (share[i] in 1..14) suppression[i] = (-bw[11] * (1f / ((1f / 15f) * share[i]))).toInt()
        }
        val weights = CENTROID.map { (bw[if (it >= 10) 11 else it] + pw[it] + suppression[it]).coerceAtLeast(0) }
        val weightSum = weights.sum()
        fun combine(values: IntArray, defaults: IntArray): Int = when {
            total == 0 -> defaults[1]
            weightSum <= 2 -> (values[0] + defaults[1]) / 2
            else -> CENTROID.indices.sumOf { weights[it] * values[CENTROID[it]] } / weightSum
        }
        val grayPct = div(size[0] * 100, size[0] + total)
        val (grayMax, low, high) = gray
        val grayWeight = when {
            grayPct < low -> 0
            grayPct > high -> grayMax
            else -> (grayPct - low) * div(grayMax shl 8, high - low) shr 8
        }
        fun withGray(value: Int, grayPoint: Int) = (value * (100 - grayWeight) + grayPoint * grayWeight) / 100
        val xf = withGray(combine(px, defaultX), px[0])
        val yf = withGray(combine(py, defaultY), py[0])
        val pivotX = locus[2]
        val pivotY = locus[3]
        var x = xf
        var y = yf
        if (xf <= pivotX && yf <= pivotY) {
            x = (xf + 60).coerceAtMost(pivotX)
            y = (yf + 30).coerceAtMost(pivotY)
        } else if (xf <= pivotX) {
            val dx = locus[0] - pivotX
            val dy = locus[1] - pivotY
            if (((xf - pivotX) * div(dy shl 6, dx) shr 6) + pivotY >= yf) {
                x = if (dy == 0) 0 else (yf - pivotY) * dx / dy + pivotX
            }
        } else if (yf <= pivotY) {
            val limit = ((xf - pivotX) * div((locus[5] - pivotY) shl 6, locus[4] - pivotX) shr 6) + pivotY
            if (limit >= yf) y = limit
        }
        return gainsAt(x, y)
    }

    fun gainsAt(x: Int, y: Int): Point {
        val (x0, x1, y0, y1) = axis
        val (r0, b0, r1, b1) = reference
        val rx = ((x - x1) * div((r0 - r1) * 4, x0 - x1) + r1 * 4) shr 6
        val by = ((y - y1) * div((b0 - b1) * 4, y0 - y1) + b1 * 4) shr 6
        return Point(
            x, y,
            if (rx > 0) (65536 / rx).coerceAtMost(2000) else 0,
            if (by > 0) (65536 / by).coerceAtMost(2000) else 0,
        )
    }

    fun pointFor(spec: String): Point? {
        val key = spec.trim().lowercase()
        PRESET_NAMES[key]?.let { idx ->
            val (px, py) = presetsXy[idx.coerceIn(0, presetsXy.lastIndex)]
            return gainsAt(px, py)
        }
        if (',' in key) return null
        val kVal = (if (key.endsWith("k")) key.dropLast(1) else key).toDoubleOrNull() ?: return null
        if (!kVal.isFinite()) return null
        val kc = kVal.coerceIn(KELVIN_STEPS.first(), KELVIN_STEPS.last())
        var i = 0
        while (i < KELVIN_STEPS.size - 2 && KELVIN_STEPS[i + 1] < kc) i++
        val a = KELVIN_STEPS[i]
        val b = KELVIN_STEPS[i + 1]
        val t = if (kc <= a) 0.0 else (kc - a) / (b - a)
        val x = (kelvinXy[i].first + (kelvinXy[i + 1].first - kelvinXy[i].first) * t).roundToInt()
        val y = (kelvinXy[i].second + (kelvinXy[i + 1].second - kelvinXy[i].second) * t).roundToInt()
        return gainsAt(x, y)
    }

    fun targetScaleFor(look: LeicaM240Look, whiteScene: FloatArray, spec: String): FloatArray? {
        val trimmed = spec.trim()
        if (trimmed.equals("camera", ignoreCase = true)) return null
        val mapping = look.adobe
        val adobeNeutral = LeicaDcpBridge.neutralOfWhite(
            whiteScene, CM1, CM2, mapping.illuminant1Kelvin, mapping.illuminant2Kelvin,
        )
        pointFor(trimmed)?.let { pt ->
            return targetScale(adobeNeutral, pt)
        }
        val asShotDuv = LeicaColorTemperature.duvOf(whiteScene)
        val targetWhite = LeicaColorTemperature.manualWhite(trimmed, asShotDuv) ?: return null
        val targetNeutral = LeicaDcpBridge.neutralOfWhite(
            targetWhite, CM1, CM2, mapping.illuminant1Kelvin, mapping.illuminant2Kelvin,
        )
        return FloatArray(3) { adobeNeutral[it] / targetNeutral[it] }
    }

    /** Single-pass Typ 240 AWB bridged under the source's fixed scene white (`whiteScene`). */
    fun solve(
        profile: DcpProfile,
        camMul: FloatArray,
        look: LeicaM240Look,
        samples: ShortArray,
        exposureGain: Float,
        bv: Int,
        cancelled: () -> Boolean,
    ): Balance {
        require(samples.size >= 2700 && samples.size % 2700 == 0)
        if (cancelled()) throw CancellationException("已取消自动白平衡")
        val pixelsPerBlock = samples.size / 2700
        val linear = FloatArray(samples.size) { (samples[it].toInt() and 65535) / 65535f }
        val mapping = look.adobe
        val whiteScene = LeicaDcpBridge.cameraWhite(profile, camMul)
        val adobeNeutral = LeicaDcpBridge.neutralOfWhite(
            whiteScene, CM1, CM2, mapping.illuminant1Kelvin, mapping.illuminant2Kelvin,
        )
        val bridge = LeicaDcpBridge.create(
            profile, mapping, whiteScene, targetScale = adobeNeutral, iterativeInverseRounds = 24,
        )
        bridge.toCameraCodes(linear, linear.size / 3, exposureGain, 15000f, clampOutput = false)
        val counts = IntArray(2700)
        for (block in 0 until 900) {
            var r = 0.0
            var g = 0.0
            var b = 0.0
            val start = block * pixelsPerBlock * 3
            for (i in start until start + pixelsPerBlock * 3 step 3) {
                r += linear[i]
                g += linear[i + 1]
                b += linear[i + 2]
            }
            counts[block * 3] = floor(r / pixelsPerBlock).toInt().coerceIn(0, 16383)
            counts[block * 3 + 1] = floor(g / pixelsPerBlock).toInt().coerceIn(0, 16383)
            counts[block * 3 + 2] = floor(b / pixelsPerBlock).toInt().coerceIn(0, 16383)
        }
        val point = select(counts, bv)
        check(point.red > 0 && point.blue > 0) { "Typ 240 自动白平衡未得到可用增益" }
        return Balance(point, whiteScene, targetScale(adobeNeutral, point))
    }

    private fun targetScale(neutral: FloatArray, point: Point): FloatArray =
        floatArrayOf(neutral[0] * (point.red / 256f), neutral[1], neutral[2] * (point.blue / 256f))

    companion object {
        const val ASSET = "film/anycam/m240_awb.bin"
        val PRESET_NAMES: Map<String, Int> = mapOf(
            "daylight" to 0,
            "cloudy" to 1,
            "shade" to 2,
            "tungsten" to 3,
            "fluoro_warm" to 4,
            "fluorescent" to 4,
            "fluoro_cool" to 5,
            "flash" to 6,
        )
        private val KELVIN_STEPS = DoubleArray(63).also { arr ->
            var i = 0
            for (k in 2000..5000 step 100) arr[i++] = k.toDouble()
            for (k in 5200..8000 step 200) arr[i++] = k.toDouble()
            for (k in 8300..13100 step 300) arr[i++] = k.toDouble()
        }
        private val BV_COLUMNS = intArrayOf(0, 0, 1, 0, 2, 3, 0, 4, 0, 6, 5, 5, 5, 5, 5)
        private val CENTROID = intArrayOf(1, 2, 4, 5, 7, 9, 10, 11, 12, 13, 14)
        private val BRIGHTNESS_CLUSTERS = intArrayOf(1, 2, 4, 5, 7, 9, 11)
        private val BLENDED_CLUSTERS = intArrayOf(7, 9, 10, 11, 12, 13, 14)
        private val CM1 = floatArrayOf(0.7943f, -0.2597f, -0.0716f, -0.4639f, 1.4357f, 0.0141f, -0.0587f, 0.2188f, 0.7608f)
        private val CM2 = floatArrayOf(0.7199f, -0.2140f, -0.0712f, -0.4005f, 1.3327f, 0.0649f, -0.0810f, 0.2521f, 0.6673f)
        private fun div(a: Int, b: Int): Int = if (b == 0) 0 else a / b
    }
}
