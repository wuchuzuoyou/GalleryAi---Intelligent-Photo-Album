package com.galleryai.film

import com.galleryai.dcp.DcpProfile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import java.lang.Math.rint
import kotlin.math.roundToInt

/** Leica M10-R AWB solver (`anycam/engines/m10r_awb.py`, backed by `m10r_awb.bin`). */
internal class LeicaM10RWhiteBalance(bytes: ByteArray) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
        require(bytes.size == 40672 && bytes.copyOf(8).toString(Charsets.US_ASCII) == "M10RAWB1") {
            "Invalid M10-R AWB asset"
        }
        position(8)
    }

    private fun i16(n: Int) = IntArray(n) { data.short.toInt() }
    private fun i32(n: Int) = IntArray(n) { data.int }
    private fun u16(n: Int) = IntArray(n) { data.short.toInt() and 0xFFFF }

    private val x0: Int
    private val x1: Int
    private val y0: Int
    private val y1: Int
    private val pctM: Int
    private val pctMin: Int
    private val pctCut: Int
    private val bvDiff: IntArray
    private val z1A: Int
    private val z1B: Int
    private val z1C: Int
    private val defX: IntArray
    private val defY: IntArray
    private val bvCurves: Array<IntArray>
    private val presetsXy: List<Pair<Int, Int>>
    private val kelvinXy: List<Pair<Int, Int>>
    private val loStill: Int
    private val hiStill: Int
    private val loLive: Int
    private val hiLive: Int
    private val sb: Int
    private val r8: Int
    private val sl: Int
    private val r5: Int
    private val zoneLut: ByteArray

    init {
        val axis = i16(4)
        x0 = axis[0]; x1 = axis[1]; y0 = axis[2]; y1 = axis[3]
        val pct = i16(3)
        pctM = pct[0]; pctMin = pct[1]; pctCut = pct[2]
        bvDiff = i16(6)
        val z1 = i16(3)
        z1A = z1[0]; z1B = z1[1]; z1C = z1[2]
        defX = i16(17)
        defY = i16(17)
        val bvFlat = i32(64)
        bvCurves = Array(8) { r -> IntArray(8) { c -> bvFlat[r * 8 + c] } }
        val pxy = i16(16)
        presetsXy = List(8) { i -> pxy[2 * i] to pxy[2 * i + 1] }
        val kxy = i16(126)
        kelvinXy = List(63) { i -> kxy[2 * i] to kxy[2 * i + 1] }
        val lim = u16(4)
        loStill = lim[0]; hiStill = lim[1]; loLive = lim[2]; hiLive = lim[3]
        val cal = u16(8)
        val gH = cal[1] + cal[2]
        val gL = cal[5] + cal[6]
        sb = tdiv(cal[3] shl 13, gH)
        r8 = tdiv(cal[0] shl 13, gH)
        sl = tdiv(cal[7] shl 13, gL)
        r5 = tdiv(cal[4] shl 13, gL)
        zoneLut = ByteArray(40000).also { data.get(it) }
        require(!data.hasRemaining()) { "Unexpected trailing bytes in M10-R AWB asset" }
    }

    data class Point(val x: Int, val y: Int, val red: Int, val blue: Int) {
        fun neutral(): FloatArray = floatArrayOf(256f / red, 1f, 256f / blue)
    }

    data class Balance(val point: Point, val sceneWhite: FloatArray, val neutral: FloatArray)

    fun gainsAt(fx: Int, fy: Int): Point {
        val dxG = if (x0 != x1) tdiv((sb - sl) shl 2, x0 - x1) else 0
        val dyG = if (y0 != y1) tdiv((r8 - r5) shl 2, y0 - y1) else 0
        val rx = ((fx - x1) * dxG + (sl shl 2)) shr 6
        val byV = ((fy - y1) * dyG + (r5 shl 2)) shr 6
        val gR = if (rx == 0) 0 else tdiv(0x10000, rx)
        val gB = if (byV == 0) 0 else tdiv(0x10000, byV)
        return Point(fx, fy, gR, gB)
    }

    fun pointFor(spec: String): Point? {
        val key = spec.trim().lowercase()
        PRESET_NAMES[key]?.let { idx ->
            val (x, y) = presetsXy[idx.coerceIn(0, presetsXy.lastIndex)]
            return gainsAt(x, y)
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

    private fun bvWeight(cid: Int, extBv: Int): Int {
        val c = bvCurves[cid]
        val wPos = c[0]; val b1 = c[1]; val b2 = c[2]; val b3 = c[3]
        val b4 = c[4]; val b5 = c[5]; val b6 = c[6]; val wNeg = c[7]
        val r = when {
            b1 >= extBv -> 0
            extBv < b2 -> tdiv((extBv - b1) * wPos, b2 - b1)
            extBv <= b3 -> wPos
            extBv <= b4 -> wPos + (b3 - extBv) * tdiv(wPos, b4 - b3)
            extBv <= b5 -> 0
            extBv <= b6 -> tdiv((extBv - b5) * wNeg, b6 - b5)
            else -> wNeg
        }
        return r shr 8
    }

    private fun bvDiffWeights(dw: IntArray, extBv: Int, ir: Int = 0) {
        val b1 = bvDiff[0]; val b2 = bvDiff[1]; val b3 = bvDiff[2]
        val b4 = bvDiff[3]; val wPos = bvDiff[4]; val wNeg = bvDiff[5]
        var diff = (extBv - ir) and 0xFFFF
        if (diff >= 0x8000) diff -= 0x10000
        var v = when {
            b1 >= diff -> wNeg
            diff < b2 -> tdiv((b1 - diff) * wNeg, b2 - b1) + wNeg
            b3 >= diff -> 0
            diff >= b4 -> wPos
            else -> tdiv((diff - b3) * wPos, b4 - b3)
        }
        if (extBv < -80) {
            v = 0
        } else if (extBv < 0) {
            v *= tdiv(extBv + 80, 80)
        }
        if (v < 0) {
            for (zoff in BV_NEG_SLOTS) dw[zoff] = v
        }
        val d = tdiv(-v, 25)
        dw[0x5C] = d
        dw[0x5E] = d
    }

    private fun pctWeight(p: Int): Int {
        if (pctM <= pctMin || p > 100) return 0
        val v = if (p <= pctCut) {
            tdiv(pctMin * p, pctCut)
        } else {
            pctMin + (((p - pctCut) * tdiv((pctM - pctMin) shl 8, 100 - pctCut)) shr 8)
        }
        return v.coerceAtLeast(0)
    }

    fun select(rBlk: LongArray, gBlk: LongArray, bBlk: LongArray, extBv: Int, mode: Int = 1): Point {
        require(rBlk.size == 4096 && gBlk.size == 4096 && bBlk.size == 4096)
        val lo = if (mode == 2) loLive else loStill
        val hi = if (mode == 2) hiLive else hiStill
        val dx = tdiv((x0 - x1) shl 12, sb - sl)
        val dy = tdiv((y0 - y1) shl 12, r8 - r5)

        val accX = LongArray(17)
        val accY = LongArray(17)
        val accN = IntArray(17)
        for (idx in 0 until 4096) {
            val r = rBlk[idx]; val g = gBlk[idx]; val b = bBlk[idx]
            if (r < lo || g < lo || b < lo || r > hi || g > hi || b > hi) continue
            val gv = g shl 1
            val rq = if (gv != 0L) (r shl 13) / gv else 0L
            val bq = if (gv != 0L) (b shl 13) / gv else 0L
            val bx = x1 + (((rq - sl) * dx) shr 12).toInt()
            val by = y1 + (((bq - r5) * dy) shr 12).toInt()
            val ix = (bx * 0x6667) shr 17
            val iy = (by * 0x6667) shr 17
            val z = if (ix in 0..199 && iy in 0..199) zoneLut[iy * 200 + ix].toInt() and 0xFF else 1
            val slot = if (z in 2..16) z else 1
            accX[slot] += bx.toLong()
            accY[slot] += by.toLong()
            accN[slot]++
        }

        val meanX = IntArray(17)
        val meanY = IntArray(17)
        for (k in 1..16) {
            val mx = if (accN[k] > 9) tdiv(accX[k], accN[k].toLong()).toInt() else defX[k]
            val my = if (accN[k] > 9) tdiv(accY[k], accN[k].toLong()).toInt() else defY[k]
            when (k) {
                1 -> { meanX[k] = mx; meanY[k] = my }
                5, 6, 9 -> { meanX[k] = defX[k]; meanY[k] = defY[k] }
                11 -> {
                    meanX[k] = tdiv(mx + 3 * defX[k], 4)
                    meanY[k] = tdiv(my + 3 * defY[k], 4)
                }
                2 -> {
                    meanX[k] = tdiv(2 * mx + defX[k], 3)
                    meanY[k] = tdiv(2 * my + defY[k], 3)
                }
                3 -> {
                    meanX[k] = tdiv(2 * mx + 3 * defX[k], 5)
                    meanY[k] = tdiv(2 * my + 3 * defY[k], 5)
                }
                else -> {
                    meanX[k] = tdiv(mx + defX[k], 2)
                    meanY[k] = tdiv(my + defY[k], 2)
                }
            }
        }

        var tot = 0
        for (k in 1..16) tot += accN[k]
        val pct = IntArray(17) { k -> if (tot > 0) tdiv(accN[k] * 100, tot) else 0 }

        val dw = IntArray(0x7A)
        dw[0x0A] = bvWeight(0, extBv)
        dw[0x0C] = bvWeight(1, extBv)
        dw[0x10] = bvWeight(2, extBv)
        dw[0x12] = bvWeight(3, extBv)
        dw[0x16] = bvWeight(4, extBv)
        dw[0x18] = bvWeight(7, extBv)
        dw[0x1A] = bvWeight(6, extBv)
        dw[0x1C] = bvWeight(5, extBv)
        bvDiffWeights(dw, extBv)

        val pw = IntArray(17) { k -> pctWeight(pct[k]) * if (k == 5 || k == 6) 2 else 1 }
        for (i in 0 until 9) dw[0x1E + i * 2] = pw[2 + i]
        for (i in 0 until 6) dw[0x32 + i * 2] = pw[11 + i]

        val lowSum = pct[2] + pct[3] + pct[4] + pct[5]
        if (lowSum <= 10) {
            val t = 1.0f - lowSum.toFloat() / 10.0f
            dw[0x44] = -((dw[0x10] + dw[0x62]).toFloat() * t).toInt()
            dw[0x40] = (((-(dw[0x0C] + dw[0x5E])).toFloat() * t).toDouble() * 0.9).toInt()
            dw[0x3E] = (((-(dw[0x0A] + dw[0x5C])).toFloat() * t).toDouble() * 0.9).toInt()
        } else if (dw[0x10] < 0) {
            dw[0x44] = dw[0x10]
        }

        if (lowSum > 30) {
            for ((zoff, fwOff, pwOff, dOff) in LOW_PCT_SLOTS) {
                dw[zoff] = -(dw[fwOff] + dw[pwOff] + dw[dOff])
            }
        } else if (lowSum >= 20) {
            val f = (lowSum.toFloat() - 10.0f) / 20.0f
            for ((zoff, fwOff, pwOff, dOff) in LOW_PCT_SLOTS) {
                dw[zoff] = ((-(dw[fwOff] + dw[pwOff] + dw[dOff])).toFloat() * f).toInt()
            }
        } else {
            if (pct[8] < 8) dw[0x4A] = ((-dw[0x16]).toFloat() * (1.0f - pct[8].toFloat() * 0.125f)).toInt()
            if (pct[9] < 8) dw[0x4C] = ((-dw[0x18]).toFloat() * (1.0f - pct[9].toFloat() * 0.125f)).toInt()
            if (pct[10] < 8) dw[0x4E] = ((-dw[0x1A]).toFloat() * (1.0f - pct[10].toFloat() * 0.125f)).toInt()
            for ((idxP, zoff) in HIGH_PCT_SLOTS) {
                if (pct[idxP] < 15) dw[zoff] = ((-dw[0x1C]).toFloat() * (1.0f - pct[idxP].toFloat() / 15.0f)).toInt()
            }
        }
        for (zoff in 0x3E until 0x5C step 2) {
            if (dw[zoff] > 0) dw[zoff] = 0
        }

        var wsum = 0
        var wxNum = 0
        var wyNum = 0
        for ((k, fwOff, pwOff, zOff, dOff) in FINAL_WEIGHT_DEFS) {
            val wk = (dw[fwOff] + dw[pwOff] + dw[zOff] + dw[dOff]).coerceAtLeast(0)
            wsum += wk
            wxNum += meanX[k] * wk
            wyNum += meanY[k] * wk
        }
        val wx: Int
        val wy: Int
        if (tot == 0 || wsum <= 2) {
            wx = defX[2]; wy = defY[2]
        } else {
            wx = tdiv(wxNum, wsum)
            wy = tdiv(wyNum, wsum)
        }

        val denom1 = tot + accN[1]
        val pct1 = if (accN[1] != 0 && denom1 != 0) tdiv(accN[1] * 100, denom1) else 0
        val w1 = when {
            pct1 < z1A -> 0
            pct1 > z1B -> z1C
            else -> {
                val slope = if (z1B != z1A) tdiv(z1C shl 8, z1B - z1A) else 0
                ((pct1 - z1A) * slope) shr 8
            }
        }
        val fx = tdiv(meanX[1] * w1 + wx * (100 - w1), 100)
        val fy = tdiv(meanY[1] * w1 + wy * (100 - w1), 100)
        return gainsAt(fx, fy)
    }

    /** M10-R AWB runs once on the 64x64 lattice bridged under the source's fixed scene white. */
    fun solve(
        source: DcpProfile,
        camMul: FloatArray,
        look: LeicaM10RLook,
        samples: ShortArray,
        exposureGain: Float,
        bv: Int,
        cancelled: () -> Boolean,
    ): Balance {
        require(samples.size >= 4096 * 3 && samples.size % (4096 * 3) == 0) {
            "Invalid M10-R AWB sample buffer size ${samples.size}"
        }
        if (cancelled()) throw CancellationException("已取消自动白平衡")
        val pixelsPerBlock = samples.size / (4096 * 3)
        val sceneWhite = LeicaDcpBridge.cameraWhite(source, camMul)
        val adobeNeutral = LeicaDcpBridge.neutralOfWhite(
            sceneWhite, LeicaM10RLook.CM1, LeicaM10RLook.CM2,
            look.adobe.illuminant1Kelvin, look.adobe.illuminant2Kelvin,
        )
        val transformed = FloatArray(samples.size) { (samples[it].toInt() and 0xFFFF) / 65535f }
        val bridge = LeicaDcpBridge.create(
            source, look.adobe, sceneWhite, targetScale = adobeNeutral, iterativeInverseRounds = 24,
        )
        // clampOutput=false matches DualDcpBridge(patches_t) before mean().
        bridge.toCameraCodes(transformed, samples.size / 3, exposureGain, WHITE_LEVEL, clampOutput = false)

        val rBlk = LongArray(4096)
        val gBlk = LongArray(4096)
        val bBlk = LongArray(4096)
        for (block in 0 until 4096) {
            if ((block and 255) == 0 && cancelled()) throw CancellationException("已取消自动白平衡")
            var r = 0.0
            var g = 0.0
            var b = 0.0
            val start = block * pixelsPerBlock * 3
            for (i in start until start + pixelsPerBlock * 3 step 3) {
                r += transformed[i]
                g += transformed[i + 1]
                b += transformed[i + 2]
            }
            rBlk[block] = rint(r / pixelsPerBlock).toLong().coerceIn(0L, 16383L)
            gBlk[block] = rint(g / pixelsPerBlock).toLong().coerceIn(0L, 16383L)
            bBlk[block] = rint(b / pixelsPerBlock).toLong().coerceIn(0L, 16383L)
        }
        val point = select(rBlk, gBlk, bBlk, bv + 256, mode = 1)
        check(point.red > 0 && point.blue > 0) { "M10-R 自动白平衡未得到可用增益" }
        return Balance(point, sceneWhite, point.neutral())
    }

    companion object {
        const val ASSET = "film/anycam/m10r_awb.bin"
        private const val WHITE_LEVEL = 15000f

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

        private val BV_NEG_SLOTS = intArrayOf(0x6E, 0x70, 0x72, 0x76, 0x78)

        private val LOW_PCT_SLOTS = arrayOf(
            intArrayOf(0x4A, 0x16, 0x2A, 0x68),
            intArrayOf(0x4C, 0x18, 0x2C, 0x6A),
            intArrayOf(0x4E, 0x1A, 0x2E, 0x6C),
            intArrayOf(0x50, 0x1C, 0x32, 0x6E),
            intArrayOf(0x52, 0x1C, 0x34, 0x70),
            intArrayOf(0x54, 0x1C, 0x36, 0x72),
            intArrayOf(0x56, 0x1C, 0x38, 0x74),
            intArrayOf(0x58, 0x1C, 0x3A, 0x76),
            intArrayOf(0x5A, 0x1C, 0x3C, 0x78),
        )

        private val HIGH_PCT_SLOTS = arrayOf(
            11 to 0x50, 12 to 0x52, 13 to 0x54, 14 to 0x56, 15 to 0x58, 16 to 0x5A,
        )

        private val FINAL_WEIGHT_DEFS = arrayOf(
            intArrayOf(2, 0x0A, 0x1E, 0x3E, 0x5C),
            intArrayOf(3, 0x0C, 0x20, 0x40, 0x5E),
            intArrayOf(5, 0x10, 0x24, 0x44, 0x62),
            intArrayOf(8, 0x16, 0x2A, 0x4A, 0x68),
            intArrayOf(9, 0x18, 0x2C, 0x4C, 0x6A),
            intArrayOf(10, 0x1A, 0x2E, 0x4E, 0x6C),
            intArrayOf(11, 0x1C, 0x32, 0x50, 0x6E),
            intArrayOf(12, 0x1C, 0x34, 0x52, 0x70),
            intArrayOf(13, 0x1C, 0x36, 0x54, 0x72),
            intArrayOf(14, 0x1C, 0x38, 0x56, 0x74),
            intArrayOf(15, 0x1C, 0x3A, 0x58, 0x76),
            intArrayOf(16, 0x1C, 0x3C, 0x5A, 0x78),
        )

        private fun tdiv(a: Int, b: Int): Int = if (b == 0) 0 else a / b
        private fun tdiv(a: Long, b: Long): Long = if (b == 0L) 0L else a / b
    }
}
