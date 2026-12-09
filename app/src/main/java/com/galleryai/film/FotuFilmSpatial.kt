package com.galleryai.film

import java.util.Random
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Physical acetate-base halation, clipped light-source boost (`light_sources.py`),
 * and Poisson clump-field film grain (`film_spatial.py`).
 *
 * Designed with streaming row chunks for full 12.6MP+ execution inside mobile heap budgets
 * while preserving exact mathematical parity with AnyCam PyTorch reference.
 */
internal object FotuFilmSpatial {
    val FRAMES: Map<String, Double> = linkedMapOf(
        "half" to 30.0,
        "135" to hypot(36.0, 24.0),
        "645" to 69.7,
        "6x6" to 79.2,
        "6x7" to 89.6,
        "4x5" to 162.9,
    )

    val FRAME_LABELS: Map<String, String> = linkedMapOf(
        "half" to "半格 (Half)",
        "135" to "135 全画幅",
        "645" to "645 中画幅",
        "6x6" to "6×6 中画幅",
        "6x7" to "6×7 中画幅",
        "4x5" to "4×5 大画幅",
    )

    data class BoostProfile(
        val id: String,
        val label: String,
        val peak: Float,
        val whiteLo: Float,
        val dualLo: Float,
        val dualSpan: Float,
        val dualWeight: Float,
        val promLo: Float,
        val promHi: Float,
        val rampDamp: Float,
        val macroDiv: Float,
        val sheetLo: Float,
        val sheetHi: Float,
        val winFloor: Float,
        val domeBase: Float,
        val skirtGain: Float,
    )

    val BOOSTS: Map<String, BoostProfile> = linkedMapOf(
        "gentle" to BoostProfile("gentle", "轻", 9f, 0.92f, 0.40f, 0.36f, 0.72f, 1.30f, 3.80f, 0.88f, 6.4f, 0.34f, 0.48f, 0.12f, 0.72f, 0.25f),
        "moderate" to BoostProfile("moderate", "中", 20f, 0.90f, 0.34f, 0.32f, 0.86f, 0.90f, 2.90f, 0.78f, 5.8f, 0.36f, 0.50f, 0.24f, 0.86f, 0.35f),
        "bold" to BoostProfile("bold", "强", 42f, 0.88f, 0.26f, 0.28f, 0.98f, 0.55f, 2.10f, 0.64f, 5.3f, 0.38f, 0.52f, 0.38f, 1.00f, 0.50f),
    )

    private const val APERTURE_RADIUS_MM = 0.024
    private const val SIGMA_FLOOR = 0.151
    private const val RIDGE = 2e-3
    private const val LINEAR_EXP = 2.2
    private const val INV_LINEAR_EXP = (1.0 / LINEAR_EXP).toFloat()
    private const val LN10 = 2.302585092994046
    private const val POW_LUT_N = 4096
    private val POW_INV_LINEAR_LUT = FloatArray(POW_LUT_N + 2) { i ->
        minOf(1.0, i.toDouble() / POW_LUT_N).pow(1.0 / LINEAR_EXP).toFloat()
    }

    private fun powInvLinear(c: Float): Float {
        if (c <= 0f) return 0f
        if (c >= 1f) return 1f
        if (c < 0.002f) return c.coerceAtLeast(1e-7f).pow(INV_LINEAR_EXP)
        val f = c * POW_LUT_N
        val idx = f.toInt()
        val v0 = POW_INV_LINEAR_LUT[idx]
        return v0 + (POW_INV_LINEAR_LUT[idx + 1] - v0) * (f - idx)
    }
    private const val LIGHT_FRAME_MM = 43.266615305567875 // hypot(36, 24)
    private const val LIGHT_CELL_MIN = 8
    private const val LIGHT_FINEST_MM = 0.22

    private fun ss(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    internal fun coreWeight(c0: Float, c1: Float, c2: Float, b: BoostProfile): Float {
        var s0 = c0.coerceIn(0f, 1f)
        var s1 = c1.coerceIn(0f, 1f)
        var s2 = c2.coerceIn(0f, 1f)
        if (s0 > s1) { val t = s0; s0 = s1; s1 = t }
        if (s1 > s2) { val t = s1; s1 = s2; s2 = t }
        if (s0 > s1) { val t = s0; s0 = s1; s1 = t }
        val wWhite = ss(b.whiteLo, 0.995f, s0)
        val geo = sqrt((s0 * s1).coerceAtLeast(0f))
        val wDual = ss(b.dualLo, b.dualLo + b.dualSpan, geo) * ss(0.92f, 0.996f, s2)
        return maxOf(wWhite, b.dualWeight * wDual)
    }

    /** Separable 2D Gaussian blur with replicate padding on planar `(channels, gh, gw)` float buffers. */
    internal fun blurPlane(src: FloatArray, gw: Int, gh: Int, sigmaIn: Float): FloatArray {
        val s = maxOf(sigmaIn, 0.5f)
        val r = maxOf(1, ceil(3.0 * s).toInt())
        val k = FloatArray(2 * r + 1)
        var kSum = 0.0
        for (i in -r..r) {
            val w = exp(-0.5 * (i / s.toDouble()) * (i / s.toDouble()))
            k[i + r] = w.toFloat()
            kSum += w
        }
        val invK = (1.0 / kSum).toFloat()
        for (i in k.indices) k[i] *= invK

        val tmp = FloatArray(gw * gh)
        for (y in 0 until gh) {
            val rowOff = y * gw
            for (x in 0 until gw) {
                var acc = 0f
                for (dx in -r..r) {
                    val sx = (x + dx).coerceIn(0, gw - 1)
                    acc += src[rowOff + sx] * k[dx + r]
                }
                tmp[rowOff + x] = acc
            }
        }
        val dst = FloatArray(gw * gh)
        for (y in 0 until gh) {
            val rowOff = y * gw
            for (x in 0 until gw) {
                var acc = 0f
                for (dy in -r..r) {
                    val sy = (y + dy).coerceIn(0, gh - 1)
                    acc += tmp[sy * gw + x] * k[dy + r]
                }
                dst[rowOff + x] = acc
            }
        }
        return dst
    }

    private fun blurSepRgb(src: FloatArray, w: Int, h: Int, sigmas: DoubleArray): FloatArray {
        val out = src.copyOf()
        for (c in 0..2) {
            val s = sigmas[c]
            if (s <= 0.25) continue
            val r = maxOf(1, minOf(64, ceil(3.0 * s).toInt()))
            val k = FloatArray(2 * r + 1)
            var sum = 0.0
            for (i in -r..r) {
                val v = exp(-0.5 * (i / s) * (i / s))
                k[i + r] = v.toFloat()
                sum += v
            }
            for (i in k.indices) k[i] /= sum.toFloat()
            val plane = FloatArray(w * h) { out[it * 3 + c] }
            val horiz = FloatArray(w * h)
            for (y in 0 until h) {
                val ro = y * w
                for (x in 0 until w) {
                    var acc = 0f
                    for (dx in -r..r) acc += plane[ro + (x + dx).coerceIn(0, w - 1)] * k[dx + r]
                    horiz[ro + x] = acc
                }
            }
            for (y in 0 until h) {
                for (x in 0 until w) {
                    var acc = 0f
                    for (dy in -r..r) acc += horiz[(y + dy).coerceIn(0, h - 1) * w + x] * k[dy + r]
                    out[(y * w + x) * 3 + c] = acc
                }
            }
        }
        return out
    }

    private fun bilerp(grid: FloatArray, gw: Int, gh: Int, stride: Int, ch: Int, x: Float, y: Float, dstW: Int, dstH: Int): Float {
        val fx = ((x + 0.5f) * gw / dstW - 0.5f).coerceIn(0f, (gw - 1).toFloat())
        val fy = ((y + 0.5f) * gh / dstH - 0.5f).coerceIn(0f, (gh - 1).toFloat())
        val x0 = floor(fx).toInt().coerceIn(0, maxOf(0, gw - 2))
        val y0 = floor(fy).toInt().coerceIn(0, maxOf(0, gh - 2))
        val x1 = minOf(x0 + 1, gw - 1)
        val y1 = minOf(y0 + 1, gh - 1)
        val tx = (fx - x0).coerceIn(0f, 1f)
        val ty = (fy - y0).coerceIn(0f, 1f)
        val v00 = grid[(y0 * gw + x0) * stride + ch]
        val v10 = grid[(y0 * gw + x1) * stride + ch]
        val v01 = grid[(y1 * gw + x0) * stride + ch]
        val v11 = grid[(y1 * gw + x1) * stride + ch]
        val a = v00 + tx * (v10 - v00)
        val b = v01 + tx * (v11 - v01)
        return a + ty * (b - a)
    }

    internal data class LightBoostField(
        val cell: Int,
        val gw: Int,
        val gh: Int,
        val extraCell: FloatArray, // gw * gh * 3
        val wG: FloatArray,        // gw * gh
        val boost: BoostProfile,
    ) {
        fun sampleExtra(x: Int, y: Int, w: Int, h: Int, c0: Float, c1: Float, c2: Float, outExtra: FloatArray) {
            val wClip = coreWeight(c0, c1, c2, boost)
            val upWg = bilerp(wG, gw, gh, 1, 0, x.toFloat(), y.toFloat(), w, h).coerceAtLeast(1e-4f)
            val ratio = (wClip / upWg).coerceIn(0f, 1f)
            val upW = gw * cell
            val upH = gh * cell
            for (c in 0..2) {
                outExtra[c] = bilerp(extraCell, gw, gh, 3, c, x.toFloat(), y.toFloat(), upW, upH) * ratio
            }
        }
    }

    /**
     * Exact cell-grid computation of `light_sources.extra_light(lin, b)`.
     * `linHw3` is interleaved linear ProPhoto normalized `[0..1]`, shape `(H, W, 3)`.
     */
    internal fun computeLightBoostField(
        w: Int,
        h: Int,
        boost: BoostProfile,
        readPixel: (x: Int, y: Int, outRgb: FloatArray) -> Unit,
    ): LightBoostField {
        val pxMm = hypot(w.toDouble(), h.toDouble()) / LIGHT_FRAME_MM
        var cell = LIGHT_CELL_MIN
        while (cell < 32 && LIGHT_FINEST_MM * pxMm / (2 * cell) >= 2.0) cell *= 2
        val h2 = (h + 1) / 2
        val w2 = (w + 1) / 2
        val q = cell / 2
        val gw = (w2 + q - 1) / q
        val gh = (h2 + q - 1) / q

        val ringR = FloatArray(gw * gh); val ringG = FloatArray(gw * gh); val ringB = FloatArray(gw * gh)
        val clipR = FloatArray(gw * gh); val clipG = FloatArray(gw * gh); val clipB = FloatArray(gw * gh)
        val wG = FloatArray(gw * gh); val yG = FloatArray(gw * gh); val shG = FloatArray(gw * gh)
        val cminNum = FloatArray(gw * gh)
        val px = FloatArray(3)
        val qArea = (q * q).toFloat()

        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                var rR = 0f; var rG = 0f; var rB = 0f
                var kR = 0f; var kG = 0f; var kB = 0f
                var sumW = 0f; var sumY = 0f; var sumSh = 0f; var sumCmin = 0f
                val by = gy * q; val bx = gx * q
                for (dy in 0 until q) {
                    val sy = minOf(by + dy, h2 - 1) * 2
                    for (dx in 0 until q) {
                        val sx = minOf(bx + dx, w2 - 1) * 2
                        readPixel(sx, sy, px)
                        val c0 = px[0].coerceIn(0f, 1f)
                        val c1 = px[1].coerceIn(0f, 1f)
                        val c2 = px[2].coerceIn(0f, 1f)
                        val sMin = minOf(c0, minOf(c1, c2))
                        val sMax = maxOf(c0, maxOf(c1, c2))
                        val wc = coreWeight(c0, c1, c2, boost)
                        val y = 0.2289746f * c0 + 0.6917385f * c1 + 0.0792869f * c2
                        val wSh = ss(0.40f, 0.62f, y) * (1f - wc)
                        val wRing = ss(0.12f, 0.35f, sMax) * (1f - ss(0.82f, 0.97f, sMin))
                        rR += wRing * c0; rG += wRing * c1; rB += wRing * c2
                        kR += wc * c0; kG += wc * c1; kB += wc * c2
                        sumW += wc; sumY += y; sumSh += wSh; sumCmin += wc * sMin
                    }
                }
                val gi = gy * gw + gx
                ringR[gi] = rR / qArea; ringG[gi] = rG / qArea; ringB[gi] = rB / qArea
                clipR[gi] = kR / qArea; clipG[gi] = kG / qArea; clipB[gi] = kB / qArea
                wG[gi] = sumW / qArea; yG[gi] = sumY / qArea; shG[gi] = sumSh / qArea
                val wgVal = wG[gi]
                cminNum[gi] = if (wgVal > 1e-4f / 4f) (sumCmin / qArea) / maxOf(wgVal, 1e-4f) else 0f
            }
        }

        val nCells = gw * gh
        val unclip = FloatArray(nCells) { 1f - wG[it] }
        val yUnclip = FloatArray(nCells) { yG[it] * unclip[it] }
        val wPlusSh = FloatArray(nCells) { (wG[it] + shG[it]).coerceIn(0f, 1f) }
        var sumYu = 0.0; var sumU = 0.0; var sumB = 0.0
        for (i in 0 until nCells) {
            sumYu += yUnclip[i]; sumU += unclip[i]; sumB += wPlusSh[i]
        }
        val globalY = (sumYu / maxOf(sumU, 1e-3)).toFloat()
        val globalBright = (sumB / nCells).toFloat()

        val minDim = minOf(h, w).toDouble()
        val sigChroma = maxOf(1.5, 0.35 * pxMm / cell).toFloat()
        val sigIn = maxOf(1.0, 0.16 * pxMm / cell).toFloat()
        val sigOut = maxOf(2.5, 0.65 * pxMm / cell).toFloat()
        val sigDome = maxOf(1.0, 0.20 * pxMm / cell).toFloat()
        val sigEnv = maxOf(3.0, minDim / 9.0 / cell).toFloat()
        val sigSh = maxOf(2.5, minDim / 10.0 / cell).toFloat()
        val sigMacro = maxOf(3.5, minDim / boost.macroDiv / cell).toFloat()

        val vecBlurR = blurPlane(ringR, gw, gh, sigChroma)
        val vecBlurG = blurPlane(ringG, gw, gh, sigChroma)
        val vecBlurB = blurPlane(ringB, gw, gh, sigChroma)
        val envY = blurPlane(yUnclip, gw, gh, sigEnv)
        val envU = blurPlane(unclip, gw, gh, sigEnv)
        val skirtIn = blurPlane(yUnclip, gw, gh, sigIn)
        val outY = blurPlane(yUnclip, gw, gh, sigOut)
        val outU = blurPlane(unclip, gw, gh, sigOut)
        val shBlur = blurPlane(shG, gw, gh, sigSh)

        val skirtExcess = FloatArray(nCells) { i -> maxOf(skirtIn[i] - 1.10f * outY[i], 0f) * unclip[i] }
        val shMask = FloatArray(nCells) { ss(0.11f, 0.25f, shBlur[it]) }
        val skirtSupport = blurPlane(skirtExcess, gw, gh, sigIn * 1.5f)
        val shSpread = blurPlane(shMask, gw, gh, sigSh * 0.8f)
        val wDome = blurPlane(wG, gw, gh, sigDome)

        val macroBlur = blurPlane(wPlusSh, gw, gh, sigMacro)
        val macroSs = FloatArray(nCells) { ss(boost.sheetLo, boost.sheetHi, macroBlur[it]) }
        val sheet = blurPlane(macroSs, gw, gh, sigMacro * 1.15f)

        val indoor = (1f - ss(0.025f, 0.065f, globalY)) * (1f - ss(0.28f, 0.46f, globalBright))
        val extraCell = FloatArray(nCells * 3)
        for (i in 0 until nCells) {
            val yEnv = (envY[i] + 0.06f * globalY) / (envU[i] + 0.06f)
            val nearClip = maxOf(1f - outU[i], 0f)
            val rawSkirt = ss(0.003f, 0.045f, skirtSupport[i]) * ss(0.01f, 0.10f, nearClip)
            val effSharp = maxOf(1f - boost.rampDamp * ss(0.04f, 0.22f, shSpread[i]), rawSkirt)
            val yRef = 0.70f * yEnv + 0.30f * globalY
            val evEnv = (ln((0.98f + 0.003f) / (yRef + 0.003f)) / ln(2f))
            val prominence = ss(boost.promLo, boost.promHi, evEnv)
            val compactMacro = 1f - ss(0.02f, 0.10f, sheet[i])
            val windowFloor = boost.winFloor * indoor * ss(1.8f, 4.0f, evEnv)
            val compactness = maxOf(compactMacro, windowFloor)
            val dome = boost.domeBase + 0.26f * wDome[i]
            val spatial = ((0.95f * prominence * effSharp + boost.skirtGain * rawSkirt) * compactness).coerceIn(0f, 1f)
            val mult = maxOf(boost.peak - 1f, 0f) * dome * spatial

            val cR = clipR[i]; val cG = clipG[i]; val cB = clipB[i]
            val eSum = cR + cG + cB
            val safeE = maxOf(eSum, 1e-6f)
            val vR = vecBlurR[i]; val vG = vecBlurG[i]; val vB = vecBlurB[i]
            val den = vR + vG + vB
            val safeDen = maxOf(den, 1e-6f)
            val blend = ss(0.01f, 0.08f, den) * ss(0.75f, 0.98f, cminNum[i])
            val o = i * 3
            extraCell[o] = ((1f - blend) * (cR / safeE) + blend * (vR / safeDen)) * mult * eSum
            extraCell[o + 1] = ((1f - blend) * (cG / safeE) + blend * (vG / safeDen)) * mult * eSum
            extraCell[o + 2] = ((1f - blend) * (cB / safeE) + blend * (vB / safeDen)) * mult * eSum
        }
        return LightBoostField(cell, gw, gh, extraCell, wG, boost)
    }

    internal class HalationModel(
        private val hk: FotuHalation,
        prepared: FotuPreparedFilm,
        private val ppClip: Float,
        private val frameKey: String,
        private val boost: BoostProfile?,
    ) {
        val active: Boolean
        private val sources = BooleanArray(3)
        private val latN = 33
        private val expVol: FloatArray // latN^3 * 3 log10(E)
        private val invVol: FloatArray // latN^3 * 9

        init {
            var anySrc = false
            for (j in 0..2) {
                for (c in 0..2) if (hk.matrix[c * 3 + j] > 0.0) { sources[j] = true; anySrc = true }
            }
            active = anySrc
            if (active) {
                val n = latN
                val total = n * n * n
                val linAx = DoubleArray(n) { (it.toDouble() / (n - 1)).pow(LINEAR_EXP) }
                val expGrid = DoubleArray(total * 3)
                val outExp = DoubleArray(4)
                expVol = FloatArray(total * 3)
                for (bi in 0 until n) for (gi in 0 until n) for (ri in 0 until n) {
                    val idx = (bi * n + gi) * n + ri
                    prepared.exposureSingle(linAx[ri] * ppClip, linAx[gi] * ppClip, linAx[bi] * ppClip, outExp)
                    for (c in 0..2) {
                        expGrid[idx * 3 + c] = outExp[c]
                        expVol[idx * 3 + c] = log10(maxOf(outExp[c], 1e-6)).toFloat()
                    }
                }
                val span = DoubleArray(n) { i -> linAx[minOf(i + 1, n - 1)] - linAx[maxOf(i - 1, 0)] }
                invVol = FloatArray(total * 9)
                val dExp = DoubleArray(9)
                val jtj = DoubleArray(9)
                for (bi in 0 until n) for (gi in 0 until n) for (ri in 0 until n) {
                    val idx = (bi * n + gi) * n + ri
                    val hiR = ((bi * n + gi) * n + minOf(ri + 1, n - 1)) * 3
                    val loR = ((bi * n + gi) * n + maxOf(ri - 1, 0)) * 3
                    val hiG = ((bi * n + minOf(gi + 1, n - 1)) * n + ri) * 3
                    val loG = ((bi * n + maxOf(gi - 1, 0)) * n + ri) * 3
                    val hiB = ((minOf(bi + 1, n - 1) * n + gi) * n + ri) * 3
                    val loB = ((maxOf(bi - 1, 0) * n + gi) * n + ri) * 3
                    for (i in 0..2) {
                        dExp[i * 3] = (expGrid[hiR + i] - expGrid[loR + i]) / span[ri]
                        dExp[i * 3 + 1] = (expGrid[hiG + i] - expGrid[loG + i]) / span[gi]
                        dExp[i * 3 + 2] = (expGrid[hiB + i] - expGrid[loB + i]) / span[bi]
                    }
                    for (r in 0..2) for (c in 0..2) {
                        var sum = if (r == c) 1e-6 else 0.0
                        for (i in 0..2) sum += dExp[i * 3 + r] * dExp[i * 3 + c]
                        jtj[r * 3 + c] = sum
                    }
                    val invJtj = inv3d(jtj)
                    for (r in 0..2) for (c in 0..2) {
                        var sum = 0.0
                        for (m in 0..2) sum += invJtj[r * 3 + m] * dExp[c * 3 + m]
                        invVol[idx * 9 + r * 3 + c] = sum.toFloat()
                    }
                }
            } else {
                expVol = FloatArray(0)
                invVol = FloatArray(0)
            }
            require(frameKey in FRAMES) { "Unknown frame '$frameKey'" }
        }

        private fun sampleExp(u0: Float, u1: Float, u2: Float, outE: FloatArray) {
            val n = latN
            val m = n - 1
            val pr = u0.coerceIn(0f, 1f) * m
            val pg = u1.coerceIn(0f, 1f) * m
            val pb = u2.coerceIn(0f, 1f) * m
            val r0 = pr.toInt().coerceIn(0, n - 2); val g0 = pg.toInt().coerceIn(0, n - 2); val b0 = pb.toInt().coerceIn(0, n - 2)
            val fr = pr - r0; val fg = pg - g0; val fb = pb - b0
            val s0 = n * 3; val s1 = n * n * 3
            val base = b0 * s1 + g0 * s0 + r0 * 3
            for (c in 0..2) {
                val c000 = expVol[base + c]; val c100 = expVol[base + 3 + c]
                val c010 = expVol[base + s0 + c]; val c110 = expVol[base + s0 + 3 + c]
                val c001 = expVol[base + s1 + c]; val c101 = expVol[base + s1 + 3 + c]
                val c011 = expVol[base + s1 + s0 + c]; val c111 = expVol[base + s1 + s0 + 3 + c]
                val y0 = (c000 + fr * (c100 - c000)) + fg * ((c010 + fr * (c110 - c010)) - (c000 + fr * (c100 - c000)))
                val y1 = (c001 + fr * (c101 - c001)) + fg * ((c011 + fr * (c111 - c011)) - (c001 + fr * (c101 - c001)))
                outE[c] = exp((y0 + fb * (y1 - y0)).toDouble() * LN10).toFloat()
            }
        }

        private fun sampleInvJ(u0: Float, u1: Float, u2: Float, outJ: FloatArray) {
            val n = latN
            val m = n - 1
            val pr = u0.coerceIn(0f, 1f) * m
            val pg = u1.coerceIn(0f, 1f) * m
            val pb = u2.coerceIn(0f, 1f) * m
            val r0 = pr.toInt().coerceIn(0, n - 2); val g0 = pg.toInt().coerceIn(0, n - 2); val b0 = pb.toInt().coerceIn(0, n - 2)
            val fr = pr - r0; val fg = pg - g0; val fb = pb - b0
            val s0 = n * 9; val s1 = n * n * 9
            val base = b0 * s1 + g0 * s0 + r0 * 9
            for (c in 0 until 9) {
                val c000 = invVol[base + c]; val c100 = invVol[base + 9 + c]
                val c010 = invVol[base + s0 + c]; val c110 = invVol[base + s0 + 9 + c]
                val c001 = invVol[base + s1 + c]; val c101 = invVol[base + s1 + 9 + c]
                val c011 = invVol[base + s1 + s0 + c]; val c111 = invVol[base + s1 + s0 + 9 + c]
                val y0 = (c000 + fr * (c100 - c000)) + fg * ((c010 + fr * (c110 - c010)) - (c000 + fr * (c100 - c000)))
                val y1 = (c001 + fr * (c101 - c001)) + fg * ((c011 + fr * (c111 - c011)) - (c001 + fr * (c101 - c001)))
                outJ[c] = y0 + fb * (y1 - y0)
            }
        }

        internal class PreparedField(
            val cell: Int,
            val gridW: Int,
            val gridH: Int,
            val scattered: FloatArray,
        )

        fun prepareField(w: Int, h: Int, readPp: (Int, Int, FloatArray) -> Unit): PreparedField? {
            if (!active) return null
            val frameMm = FRAMES.getValue(frameKey)
            val pxMm = hypot(w.toDouble(), h.toDouble()) / frameMm
            var finestMm = Double.POSITIVE_INFINITY
            for (k in 0..2) {
                val colSum = hk.weights[k] + hk.weights[3 + k] + hk.weights[6 + k]
                if (colSum > 1e-4) finestMm = minOf(finestMm, hk.sigmaMm[k])
            }
            if (!finestMm.isFinite()) finestMm = 0.22
            val finest = finestMm * pxMm
            var cell = 8
            while (cell < 32 && finest / (2 * cell) >= 2.0) cell *= 2
            val gridW = (w + cell - 1) / cell
            val gridH = (h + cell - 1) / cell
            val invClip = 1f / maxOf(ppClip, 1e-6f)

            val lightField = boost?.let { b ->
                computeLightBoostField(w, h, b) { x, y, out ->
                    readPp(x, y, out)
                    out[0] *= invClip; out[1] *= invClip; out[2] *= invClip
                }
            }

            val srcGrid = FloatArray(gridW * gridH * 3)
            fun processCellRow(gy: Int, px: FloatArray, extra: FloatArray, eBase: FloatArray, eUnit: FloatArray) {
                val yStart = floor(gy * h.toDouble() / gridH).toInt()
                val yEnd = ceil((gy + 1) * h.toDouble() / gridH).toInt()
                for (gx in 0 until gridW) {
                    val xStart = floor(gx * w.toDouble() / gridW).toInt()
                    val xEnd = ceil((gx + 1) * w.toDouble() / gridW).toInt()
                    var s0 = 0.0; var s1 = 0.0; var s2 = 0.0
                    var count = 0
                    for (y in yStart until yEnd) {
                        for (x in xStart until xEnd) {
                            readPp(x, y, px)
                            val c0 = (px[0] * invClip).coerceIn(0f, 1f)
                            val c1 = (px[1] * invClip).coerceIn(0f, 1f)
                            val c2 = (px[2] * invClip).coerceIn(0f, 1f)
                            val u0 = powInvLinear(c0)
                            val u1 = powInvLinear(c1)
                            val u2 = powInvLinear(c2)
                            sampleExp(u0, u1, u2, eBase)
                            if (lightField != null) {
                                lightField.sampleExtra(x, y, w, h, c0, c1, c2, extra)
                                val pk = maxOf(extra[0], maxOf(extra[1], extra[2]))
                                if (pk > 0f) {
                                    val spk = maxOf(pk, 1e-6f)
                                    sampleExp(
                                        powInvLinear(extra[0] / spk),
                                        powInvLinear(extra[1] / spk),
                                        powInvLinear(extra[2] / spk),
                                        eUnit,
                                    )
                                    eBase[0] += eUnit[0] * pk
                                    eBase[1] += eUnit[1] * pk
                                    eBase[2] += eUnit[2] * pk
                                }
                            }
                            s0 += eBase[0]; s1 += eBase[1]; s2 += eBase[2]
                            count++
                        }
                    }
                    val invN = 1.0 / maxOf(count, 1)
                    val o = (gy * gridW + gx) * 3
                    srcGrid[o] = (s0 * invN).toFloat()
                    srcGrid[o + 1] = (s1 * invN).toFloat()
                    srcGrid[o + 2] = (s2 * invN).toFloat()
                }
            }

            if (w * h >= 200_000 && gridH >= 8) {
                val workers = minOf(maxOf(Runtime.getRuntime().availableProcessors() - 1, 2), 6)
                val nextY = AtomicInteger(0)
                val pool = Executors.newFixedThreadPool(workers)
                try {
                    val futures = (0 until workers).map {
                        pool.submit {
                            val px = FloatArray(3); val extra = FloatArray(3)
                            val eBase = FloatArray(3); val eUnit = FloatArray(3)
                            while (true) {
                                val gy = nextY.getAndIncrement()
                                if (gy >= gridH) break
                                processCellRow(gy, px, extra, eBase, eUnit)
                            }
                        }
                    }
                    for (f in futures) {
                        try { f.get() } catch (e: ExecutionException) { throw (e.cause ?: e) }
                    }
                } finally {
                    pool.shutdownNow()
                }
            } else {
                val px = FloatArray(3); val extra = FloatArray(3)
                val eBase = FloatArray(3); val eUnit = FloatArray(3)
                for (gy in 0 until gridH) processCellRow(gy, px, extra, eBase, eUnit)
            }

            val scattered = FloatArray(gridW * gridH * 3)
            for (k in 0..2) {
                val sMm = hk.sigmaMm[k] * pxMm
                val sigC = sqrt(maxOf(sMm * sMm - cell * cell / 4.0, 0.25 * cell * cell)) / cell
                val bk = blurSepRgb(srcGrid, gridW, gridH, doubleArrayOf(sigC, sigC, sigC))
                val w0 = hk.weights[k].toFloat()
                val w1 = hk.weights[3 + k].toFloat()
                val w2 = hk.weights[6 + k].toFloat()
                for (i in 0 until gridW * gridH) {
                    val o = i * 3
                    scattered[o] += w0 * bk[o]
                    scattered[o + 1] += w1 * bk[o + 1]
                    scattered[o + 2] += w2 * bk[o + 2]
                }
            }
            return PreparedField(cell, gridW, gridH, scattered)
        }

        fun applyPixel(
            field: PreparedField,
            x: Int,
            y: Int,
            w: Int,
            h: Int,
            ppInOut: FloatArray,
            eBase: FloatArray,
            invJ: FloatArray,
            dE: FloatArray,
            dLin: FloatArray,
        ) {
            val invClip = 1f / maxOf(ppClip, 1e-6f)
            val p0 = ppInOut[0]; val p1 = ppInOut[1]; val p2 = ppInOut[2]
            val c0 = (p0 * invClip).coerceIn(0f, 1f)
            val c1 = (p1 * invClip).coerceIn(0f, 1f)
            val c2 = (p2 * invClip).coerceIn(0f, 1f)
            val u0 = powInvLinear(c0)
            val u1 = powInvLinear(c1)
            val u2 = powInvLinear(c2)
            sampleExp(u0, u1, u2, eBase)
            val gw = field.gridW; val gh = field.gridH; val sc = field.scattered
            val r0 = if (sources[0]) maxOf(bilerp(sc, gw, gh, 3, 0, x.toFloat(), y.toFloat(), w, h) - eBase[0], 0f) else 0f
            val r1 = if (sources[1]) maxOf(bilerp(sc, gw, gh, 3, 1, x.toFloat(), y.toFloat(), w, h) - eBase[1], 0f) else 0f
            val r2 = if (sources[2]) maxOf(bilerp(sc, gw, gh, 3, 2, x.toFloat(), y.toFloat(), w, h) - eBase[2], 0f) else 0f
            for (c in 0..2) {
                dE[c] = (hk.matrix[c * 3] * r0 + hk.matrix[c * 3 + 1] * r1 + hk.matrix[c * 3 + 2] * r2).toFloat()
            }
            sampleInvJ(u0, u1, u2, invJ)
            for (c in 0..2) {
                dLin[c] = invJ[c * 3] * dE[0] + invJ[c * 3 + 1] * dE[1] + invJ[c * 3 + 2] * dE[2]
            }
            val pd0 = maxOf(dLin[0], 0f); val pd1 = maxOf(dLin[1], 0f); val pd2 = maxOf(dLin[2], 0f)
            val posReq = maxOf(pd0, maxOf(pd1, pd2))
            val posAch = maxOf(minOf(pd0, maxOf(1f - c0, 0f)), maxOf(minOf(pd1, maxOf(1f - c1, 0f)), minOf(pd2, maxOf(1f - c2, 0f))))
            val negScale = if (posReq > 1e-6f) posAch / maxOf(posReq, 1e-6f) else 1f
            val o0 = (c0 + pd0 + minOf(dLin[0], 0f) * negScale).coerceIn(0f, 1f) * ppClip
            val o1 = (c1 + pd1 + minOf(dLin[1], 0f) * negScale).coerceIn(0f, 1f) * ppClip
            val o2 = (c2 + pd2 + minOf(dLin[2], 0f) * negScale).coerceIn(0f, 1f) * ppClip
            ppInOut[0] = if (p0 > ppClip) p0 else o0
            ppInOut[1] = if (p1 > ppClip) p1 else o1
            ppInOut[2] = if (p2 > ppClip) p2 else o2
        }

        fun applyInPlace(w: Int, h: Int, frameKey: String, readPp: (Int, Int, FloatArray) -> Unit, writePp: (Int, Int, Float, Float, Float) -> Unit) {
            val field = prepareField(w, h, readPp) ?: return
            val px = FloatArray(3)
            val eBase = FloatArray(3)
            val invJ = FloatArray(9)
            val dE = FloatArray(3)
            val dLin = FloatArray(3)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    readPp(x, y, px)
                    applyPixel(field, x, y, w, h, px, eBase, invJ, dE, dLin)
                    writePp(x, y, px[0], px[1], px[2])
                }
            }
        }
    }

    internal class GrainModel(
        private val g: FotuGrain,
        prepared: FotuPreparedFilm,
        axisToScene: (Double) -> Double,
    ) {
        val active: Boolean = g.strength > 0.0 && g.sizeMm > 0.0
        private val latN = 33
        private val gainVol: FloatArray // 33^3 * 9
        private val anchor = DoubleArray(3)
        private val clumpsPerMm2: Double

        init {
            if (active) {
                val dMin = DoubleArray(3)
                for (c in 0..2) {
                    val cv = prepared.stock.curves[c]
                    val rngD = cv.dMax() - cv.dMin
                    val net = if (g.readGross) 1.0 - cv.dMin else 1.0
                    val read = if (rngD > 0.0) net.coerceIn(0.05 * rngD, 0.9 * rngD) else 0.5
                    anchor[c] = read + g.fog
                    dMin[c] = cv.dMin
                }
                val coverage = (1.0 - 10.0.pow(-maxOf(anchor[1], 1e-3))).coerceIn(1e-4, 0.99)
                clumpsPerMm2 = -ln(1.0 - coverage) / (Math.PI * g.sizeMm * g.sizeMm)

                val n = latN
                val total = n * n * n
                val scAx = DoubleArray(n) { axisToScene(it.toDouble() / (n - 1)) }
                val dens = DoubleArray(total * 3)
                val outExp = DoubleArray(4)
                val outDens = DoubleArray(3)
                for (bi in 0 until n) for (gi in 0 until n) for (ri in 0 until n) {
                    val idx = (bi * n + gi) * n + ri
                    prepared.exposureSingle(scAx[ri], scAx[gi], scAx[bi], outExp)
                    prepared.developSingle(outExp, outDens)
                    dens[idx * 3] = outDens[0]; dens[idx * 3 + 1] = outDens[1]; dens[idx * 3 + 2] = outDens[2]
                }

                val step = 1.0 / (n - 1)
                val span = DoubleArray(n) { i -> if (i == 0 || i == n - 1) step else 2.0 * step }
                val jac = DoubleArray(9)
                val jtj = DoubleArray(9)
                val anchorVar = DoubleArray(3) { c ->
                    maxOf(grainVariance(g, c, anchor[c]), if (g.law == 3) 1e-20 else 1e-6)
                }
                gainVol = FloatArray(total * 9)
                for (bi in 0 until n) for (gi in 0 until n) for (ri in 0 until n) {
                    val idx = (bi * n + gi) * n + ri
                    val hiR = ((bi * n + gi) * n + minOf(ri + 1, n - 1)) * 3
                    val loR = ((bi * n + gi) * n + maxOf(ri - 1, 0)) * 3
                    val hiG = ((bi * n + minOf(gi + 1, n - 1)) * n + ri) * 3
                    val loG = ((bi * n + maxOf(gi - 1, 0)) * n + ri) * 3
                    val hiB = ((minOf(bi + 1, n - 1) * n + gi) * n + ri) * 3
                    val loB = ((maxOf(bi - 1, 0) * n + gi) * n + ri) * 3
                    for (i in 0..2) {
                        jac[i * 3] = (dens[hiR + i] - dens[loR + i]) / span[ri]
                        jac[i * 3 + 1] = (dens[hiG + i] - dens[loG + i]) / span[gi]
                        jac[i * 3 + 2] = (dens[hiB + i] - dens[loB + i]) / span[bi]
                    }
                    for (r in 0..2) for (c in 0..2) {
                        var sum = if (r == c) RIDGE else 0.0
                        for (i in 0..2) sum += jac[i * 3 + r] * jac[i * 3 + c]
                        jtj[r * 3 + c] = sum
                    }
                    val invJtj = inv3d(jtj)
                    val mod = DoubleArray(3) { c ->
                        val here = maxOf(dens[idx * 3 + c] - dMin[c], 0.0) + g.fog
                        sqrt(maxOf(grainVariance(g, c, here) / anchorVar[c], 0.0))
                    }
                    for (r in 0..2) for (c in 0..2) {
                        var sum = 0.0
                        for (m in 0..2) sum += invJtj[r * 3 + m] * jac[c * 3 + m]
                        gainVol[idx * 9 + r * 3 + c] = (sum * mod[c]).toFloat()
                    }
                }
            } else {
                clumpsPerMm2 = 0.0
                gainVol = FloatArray(0)
            }
        }

        private fun sampleGain(c0: Float, c1: Float, c2: Float, outG: FloatArray) {
            val n = latN
            val m = n - 1
            val pr = c0.coerceIn(0f, 1f) * m
            val pg = c1.coerceIn(0f, 1f) * m
            val pb = c2.coerceIn(0f, 1f) * m
            val r0 = pr.toInt().coerceIn(0, n - 2); val g0 = pg.toInt().coerceIn(0, n - 2); val b0 = pb.toInt().coerceIn(0, n - 2)
            val fr = pr - r0; val fg = pg - g0; val fb = pb - b0
            val s0 = n * 9; val s1 = n * n * 9
            val base = b0 * s1 + g0 * s0 + r0 * 9
            for (c in 0 until 9) {
                val c000 = gainVol[base + c]; val c100 = gainVol[base + 9 + c]
                val c010 = gainVol[base + s0 + c]; val c110 = gainVol[base + s0 + 9 + c]
                val c001 = gainVol[base + s1 + c]; val c101 = gainVol[base + s1 + 9 + c]
                val c011 = gainVol[base + s1 + s0 + c]; val c111 = gainVol[base + s1 + s0 + 9 + c]
                val y0 = (c000 + fr * (c100 - c000)) + fg * ((c010 + fr * (c110 - c010)) - (c000 + fr * (c100 - c000)))
                val y1 = (c001 + fr * (c101 - c001)) + fg * ((c011 + fr * (c111 - c011)) - (c001 + fr * (c101 - c001)))
                outG[c] = y0 + fb * (y1 - y0)
            }
        }

        /**
         * Generates physical grain noise in bounded horizontal strips (`< 10 MB` RAM)
         * and modulates pixel codes `[0, 1]` directly inside [codeRow].
         */
        fun applyToStrip(
            w: Int,
            h: Int,
            frameKey: String,
            seed: Int,
            getCodeRow: (y: Int, rowOut: FloatArray) -> Unit,
            putCodeRow: (y: Int, rowIn: FloatArray) -> Unit,
        ) {
            if (!active) return
            val frameMm = FRAMES.getValue(frameKey)
            val pxMm = hypot(w.toDouble(), h.toDouble()) / frameMm
            val rho = g.luma.coerceIn(0.0, 1.0)
            val share = g.mottleShare.coerceIn(0.0, 0.9)
            val ownW = sqrt(1.0 - rho).toFloat()
            val shW = sqrt(rho).toFloat()
            val nPops = if (share > 0.0) 2 else 1

            val popSigmas = Array(nPops) { DoubleArray(3) }
            val popAmps = Array(nPops) { FloatArray(3) }
            val popLam = DoubleArray(nPops)
            val popNorm = FloatArray(nPops)
            var maxRadius = 0
            for (pop in 0 until nPops) {
                val ratio = if (pop > 0) g.mottleRatio else 1.0
                val lam = clumpsPerMm2 / (pxMm * pxMm) / (ratio * ratio)
                popLam[pop] = lam
                popNorm[pop] = (1.0 / sqrt(maxOf(lam, 1e-4))).toFloat()
                for (c in 0..2) {
                    val clumpMm = g.sizeMm * 0.5 * g.layerSizeRatio[c] * ratio
                    val s = discreteGrainSigma(clumpMm * pxMm)
                    popSigmas[pop][c] = s
                    if (s > 0.25) maxRadius = maxOf(maxRadius, minOf(64, ceil(3.0 * s).toInt()))
                    val ap = sqrt(Math.PI) * APERTURE_RADIUS_MM * pxMm / apertureResponse(clumpMm)
                    popAmps[pop][c] = (g.strength * g.layerWeights[c] * ap * sqrt(if (pop > 0) share else 1.0 - share)).toFloat()
                }
            }

            // Build Gaussian 1D kernels per population/channel
            val kernels = Array(nPops) { pop ->
                Array(3) { c ->
                    val s = popSigmas[pop][c]
                    if (s <= 0.25) floatArrayOf(1f)
                    else {
                        val r = maxOf(1, minOf(64, ceil(3.0 * s).toInt()))
                        val k = FloatArray(2 * r + 1)
                        var sum = 0.0
                        for (i in -r..r) {
                            val v = exp(-0.5 * (i / s) * (i / s))
                            k[i + r] = v.toFloat()
                            sum += v
                        }
                        for (i in k.indices) k[i] /= sum.toFloat()
                        k
                    }
                }
            }

            val baseSeed = (if (seed != 0) seed else 1337).toLong()
            // Ring buffer of horizontally-blurred noise rows of height (2*maxRadius + 1) so vertical blur uses O(maxRadius * W) memory.
            val ringH = maxRadius * 2 + 1
            val hBlurred = Array(nPops) { Array(ringH) { FloatArray(w * 3) } }
            val rawRow = FloatArray(w * 3)

            fun fillHorizRow(pop: Int, y: Int, dst: FloatArray) {
                val rng = Random(baseSeed * 1000003L + pop * 65537L + y * 997L)
                val lam = popLam[pop]
                val norm = popNorm[pop]
                fun sampleUnit(): Float {
                    if (lam < 40.0) {
                        val l = exp(-lam)
                        var k = 0; var p = 1.0
                        do { k++; p *= rng.nextDouble() } while (p > l)
                        return ((k - 1) - lam).toFloat() * norm
                    }
                    return rng.nextGaussian().toFloat()
                }
                for (x in 0 until w) {
                    val sh = if (shW > 0f) shW * sampleUnit() else 0f
                    val o = x * 3
                    rawRow[o] = ownW * sampleUnit() + sh
                    rawRow[o + 1] = ownW * sampleUnit() + sh
                    rawRow[o + 2] = ownW * sampleUnit() + sh
                }
                for (c in 0..2) {
                    val k = kernels[pop][c]
                    val r = k.size / 2
                    for (x in 0 until w) {
                        var acc = 0f
                        for (dx in -r..r) {
                            val sx = (x + dx).coerceIn(0, w - 1)
                            acc += rawRow[sx * 3 + c] * k[dx + r]
                        }
                        dst[x * 3 + c] = acc
                    }
                }
            }

            // Preload initial rows [0..maxRadius] clamped for top boundary
            for (pop in 0 until nPops) {
                for (ry in -maxRadius..maxRadius) {
                    val sy = ry.coerceIn(0, h - 1)
                    fillHorizRow(pop, sy, hBlurred[pop][(ry + maxRadius * 1000) % ringH])
                }
            }

            val codeRow = FloatArray(w * 3)
            val m = FloatArray(9)
            val nPix = FloatArray(3)
            for (y in 0 until h) {
                if (y > 0) {
                    val nextY = (y + maxRadius).coerceIn(0, h - 1)
                    val slot = (y + maxRadius + maxRadius * 1000) % ringH
                    for (pop in 0 until nPops) fillHorizRow(pop, nextY, hBlurred[pop][slot])
                }
                getCodeRow(y, codeRow)
                for (x in 0 until w) {
                    nPix[0] = 0f; nPix[1] = 0f; nPix[2] = 0f
                    for (pop in 0 until nPops) {
                        for (c in 0..2) {
                            val k = kernels[pop][c]
                            val r = k.size / 2
                            var acc = 0f
                            for (dy in -r..r) {
                                val slot = (y + dy + maxRadius * 1000) % ringH
                                acc += hBlurred[pop][slot][x * 3 + c] * k[dy + r]
                            }
                            nPix[c] += acc * popAmps[pop][c]
                        }
                    }
                    val o = x * 3
                    sampleGain(codeRow[o], codeRow[o + 1], codeRow[o + 2], m)
                    for (c in 0..2) {
                        val d = (m[c * 3] * nPix[0] + m[c * 3 + 1] * nPix[1] + m[c * 3 + 2] * nPix[2]).coerceIn(-0.12f, 0.12f)
                        codeRow[o + c] = (codeRow[o + c] + d).coerceIn(0f, 1f)
                    }
                }
                putCodeRow(y, codeRow)
            }
        }

        /**
         * Parallel horizontal strip grain processor matching [applyToStrip] row-for-row
         * via deterministic `(baseSeed, pop, y)` PRNG seeds.
         */
        fun applyParallel(
            w: Int,
            h: Int,
            frameKey: String,
            seed: Int,
            isCancelled: () -> Boolean,
            fillInputBand: (yStart: Int, rows: Int, codeBand: FloatArray) -> Unit,
            consumeOutputBand: (yStart: Int, rows: Int, codeBand: FloatArray) -> Unit,
            onProgress: ((Float) -> Unit)? = null,
        ) {
            if (!active) return
            val frameMm = FRAMES.getValue(frameKey)
            val pxMm = hypot(w.toDouble(), h.toDouble()) / frameMm
            val rho = g.luma.coerceIn(0.0, 1.0)
            val share = g.mottleShare.coerceIn(0.0, 0.9)
            val ownW = sqrt(1.0 - rho).toFloat()
            val shW = sqrt(rho).toFloat()
            val nPops = if (share > 0.0) 2 else 1

            val popSigmas = Array(nPops) { DoubleArray(3) }
            val popAmps = Array(nPops) { FloatArray(3) }
            val popLam = DoubleArray(nPops)
            val popNorm = FloatArray(nPops)
            var maxRadius = 0
            for (pop in 0 until nPops) {
                val ratio = if (pop > 0) g.mottleRatio else 1.0
                val lam = clumpsPerMm2 / (pxMm * pxMm) / (ratio * ratio)
                popLam[pop] = lam
                popNorm[pop] = (1.0 / sqrt(maxOf(lam, 1e-4))).toFloat()
                for (c in 0..2) {
                    val clumpMm = g.sizeMm * 0.5 * g.layerSizeRatio[c] * ratio
                    val s = discreteGrainSigma(clumpMm * pxMm)
                    popSigmas[pop][c] = s
                    if (s > 0.25) maxRadius = maxOf(maxRadius, minOf(64, ceil(3.0 * s).toInt()))
                    val ap = sqrt(Math.PI) * APERTURE_RADIUS_MM * pxMm / apertureResponse(clumpMm)
                    popAmps[pop][c] = (g.strength * g.layerWeights[c] * ap * sqrt(if (pop > 0) share else 1.0 - share)).toFloat()
                }
            }

            val kernels = Array(nPops) { pop ->
                Array(3) { c ->
                    val s = popSigmas[pop][c]
                    if (s <= 0.25) floatArrayOf(1f)
                    else {
                        val r = maxOf(1, minOf(64, ceil(3.0 * s).toInt()))
                        val k = FloatArray(2 * r + 1)
                        var sum = 0.0
                        for (i in -r..r) {
                            val v = exp(-0.5 * (i / s) * (i / s))
                            k[i + r] = v.toFloat()
                            sum += v
                        }
                        for (i in k.indices) k[i] /= sum.toFloat()
                        k
                    }
                }
            }

            val baseSeed = (if (seed != 0) seed else 1337).toLong()
            val ringH = maxRadius * 2 + 1
            val stripRows = maxOf(16, minOf(64, 65536 / maxOf(w, 1)))
            val totalStrips = (h + stripRows - 1) / stripRows
            val workers = if (h * w >= 120_000) {
                minOf(maxOf(Runtime.getRuntime().availableProcessors() - 1, 2), minOf(6, totalStrips))
            } else 1
            val nextStrip = AtomicInteger(0)
            val doneRows = AtomicInteger(0)

            fun fillHorizRow(pop: Int, y: Int, rawRow: FloatArray, dst: FloatArray) {
                val rng = Random(baseSeed * 1000003L + pop * 65537L + y * 997L)
                val lam = popLam[pop]
                val norm = popNorm[pop]
                fun sampleUnit(): Float {
                    if (lam < 40.0) {
                        val l = exp(-lam)
                        var k = 0; var p = 1.0
                        do { k++; p *= rng.nextDouble() } while (p > l)
                        return ((k - 1) - lam).toFloat() * norm
                    }
                    return rng.nextGaussian().toFloat()
                }
                for (x in 0 until w) {
                    val sh = if (shW > 0f) shW * sampleUnit() else 0f
                    val o = x * 3
                    rawRow[o] = ownW * sampleUnit() + sh
                    rawRow[o + 1] = ownW * sampleUnit() + sh
                    rawRow[o + 2] = ownW * sampleUnit() + sh
                }
                for (c in 0..2) {
                    val k = kernels[pop][c]
                    val r = k.size / 2
                    if (r == 0) {
                        for (x in 0 until w) dst[x * 3 + c] = rawRow[x * 3 + c] * k[0]
                    } else if (w > 2 * r) {
                        for (x in 0 until r) {
                            var acc = 0f
                            for (dx in -r..r) acc += rawRow[((x + dx).coerceIn(0, w - 1)) * 3 + c] * k[dx + r]
                            dst[x * 3 + c] = acc
                        }
                        for (x in r until w - r) {
                            var acc = 0f
                            var p = (x - r) * 3 + c
                            for (ki in 0..2 * r) {
                                acc += rawRow[p] * k[ki]
                                p += 3
                            }
                            dst[x * 3 + c] = acc
                        }
                        for (x in (w - r) until w) {
                            var acc = 0f
                            for (dx in -r..r) acc += rawRow[((x + dx).coerceIn(0, w - 1)) * 3 + c] * k[dx + r]
                            dst[x * 3 + c] = acc
                        }
                    } else {
                        for (x in 0 until w) {
                            var acc = 0f
                            for (dx in -r..r) acc += rawRow[((x + dx).coerceIn(0, w - 1)) * 3 + c] * k[dx + r]
                            dst[x * 3 + c] = acc
                        }
                    }
                }
            }

            fun runWorker() {
                val hBlurred = Array(nPops) { Array(ringH) { FloatArray(w * 3) } }
                val rawRow = FloatArray(w * 3)
                val codeBand = FloatArray(stripRows * w * 3)
                val m = FloatArray(9)
                val nPix = FloatArray(3)
                val slotsBase = maxRadius + ringH * 1024

                while (true) {
                    if (isCancelled()) throw CancellationException("胶片渲染已取消")
                    val s = nextStrip.getAndIncrement()
                    if (s >= totalStrips) break
                    val y0 = s * stripRows
                    val rows = minOf(stripRows, h - y0)

                    fillInputBand(y0, rows, codeBand)

                    for (pop in 0 until nPops) {
                        for (ry in -maxRadius..maxRadius) {
                            val sy = (y0 + ry).coerceIn(0, h - 1)
                            val slot = (y0 + ry + slotsBase) % ringH
                            fillHorizRow(pop, sy, rawRow, hBlurred[pop][slot])
                        }
                    }

                    for (ly in 0 until rows) {
                        val y = y0 + ly
                        if (ly > 0) {
                            val nextY = (y + maxRadius).coerceIn(0, h - 1)
                            val slot = (y + maxRadius + slotsBase) % ringH
                            for (pop in 0 until nPops) fillHorizRow(pop, nextY, rawRow, hBlurred[pop][slot])
                        }
                        val rowBase = ly * w * 3
                        for (x in 0 until w) {
                            nPix[0] = 0f; nPix[1] = 0f; nPix[2] = 0f
                            for (pop in 0 until nPops) {
                                val popKernel = kernels[pop]
                                val popRing = hBlurred[pop]
                                val amp = popAmps[pop]
                                for (c in 0..2) {
                                    val k = popKernel[c]
                                    val r = k.size / 2
                                    var acc = 0f
                                    for (dy in -r..r) {
                                        val slot = (y + dy + slotsBase) % ringH
                                        acc += popRing[slot][x * 3 + c] * k[dy + r]
                                    }
                                    nPix[c] += acc * amp[c]
                                }
                            }
                            val o = rowBase + x * 3
                            sampleGain(codeBand[o], codeBand[o + 1], codeBand[o + 2], m)
                            for (c in 0..2) {
                                val d = (m[c * 3] * nPix[0] + m[c * 3 + 1] * nPix[1] + m[c * 3 + 2] * nPix[2]).coerceIn(-0.12f, 0.12f)
                                codeBand[o + c] = (codeBand[o + c] + d).coerceIn(0f, 1f)
                            }
                        }
                    }

                    consumeOutputBand(y0, rows, codeBand)
                    val done = doneRows.addAndGet(rows)
                    onProgress?.invoke(0.25f + 0.75f * done / maxOf(h, 1))
                }
            }

            if (workers <= 1) {
                runWorker()
            } else {
                val pool = Executors.newFixedThreadPool(workers)
                try {
                    val futures = (0 until workers).map { pool.submit { runWorker() } }
                    for (f in futures) {
                        try { f.get() } catch (e: ExecutionException) { throw (e.cause ?: e) }
                    }
                } finally {
                    pool.shutdownNow()
                }
            }
        }
    }

    private fun gaussianRadius(sigma: Double): Int {
        if (sigma <= 0.15) return 0
        val `var` = 2.0 * sigma * sigma
        val limit = ceil(4.0 * sigma).toInt() + 1
        val tail = DoubleArray(limit) { k -> exp(-((k + 1) * (k + 1)) / `var`) }
        val total = 1.0 + 2.0 * tail.sum()
        var dropped = 0.0
        for (r in limit downTo 1) {
            dropped += 2.0 * tail[r - 1]
            if (dropped > 0.0027 * total) return r
        }
        return 1
    }

    private fun sampledCorr(sigma: Double): Double {
        val r = gaussianRadius(sigma)
        if (r <= 0 || sigma <= 0.0) return 0.0
        val taps = DoubleArray(2 * r + 1) { idx ->
            val k = idx - r
            exp(-(k * k) / (2.0 * sigma * sigma))
        }
        var zero = 0.0
        for (t in taps) zero += t * t
        var one = 0.0
        for (i in 0 until taps.size - 1) one += taps[i] * taps[i + 1]
        return if (zero > 0.0) one / zero else 0.0
    }

    private fun latticeCov(t: Double, sigma: Double): Double {
        val s = sqrt(maxOf(2.0 * sigma * sigma, 1e-8))
        fun phi(x: Double) = exp(-0.5 * x * x) / sqrt(2.0 * Math.PI)
        fun cdf(x: Double) = 0.5 * (1.0 + erf(x / sqrt(2.0)))
        val z0 = (0.0 - t) / s; val zm1 = (-1.0 - t) / s; val zp1 = (1.0 - t) / s
        return (1.0 + t) * (cdf(z0) - cdf(zm1)) + (1.0 - t) * (cdf(zp1) - cdf(z0)) +
            s * (phi(zm1) - 2.0 * phi(z0) + phi(zp1))
    }

    fun discreteGrainSigma(clumpPx: Double): Double {
        val r0 = latticeCov(0.0, clumpPx)
        val target = if (r0 > 0.0) latticeCov(1.0, clumpPx) / r0 else 0.0
        if (target <= 0.0) return SIGMA_FLOOR
        var high = 1.0
        while (sampledCorr(high) < target && high < 64.0) high *= 2.0
        var low = SIGMA_FLOOR
        if (sampledCorr(low) >= target) return low
        repeat(40) {
            val mid = 0.5 * (low + high)
            if (sampledCorr(mid) < target) low = mid else high = mid
        }
        return 0.5 * (low + high)
    }

    private fun scaledI0(x: Double): Double {
        val ax = abs(x)
        if (ax < 3.75) {
            val t = (ax / 3.75).pow(2)
            return (1.0 + t * (3.5156229 + t * (3.0899424 + t * (1.2067492 + t * (0.2659732 + t * (0.0360768 + t * 0.0045813)))))) * exp(-ax)
        }
        val t = 3.75 / ax
        return (0.39894228 + t * (0.01328592 + t * (0.00225319 + t * (-0.00157565 + t * (0.00916281 + t * (-0.02057706 + t * (0.02635537 + t * (-0.01647633 + t * 0.00392377)))))))) / sqrt(ax)
    }

    private fun scaledI1(x: Double): Double {
        val ax = abs(x)
        if (ax < 3.75) {
            val t = (ax / 3.75).pow(2)
            return ax * (0.5 + t * (0.87890594 + t * (0.51498869 + t * (0.15084934 + t * (0.02658733 + t * (0.00301532 + t * 0.00032411)))))) * exp(-ax)
        }
        val t = 3.75 / ax
        val tail = 0.02282967 + t * (-0.02895312 + t * (0.01787654 - t * 0.00420059))
        return (0.39894228 + t * (-0.03988024 + t * (-0.00362018 + t * (0.00163801 + t * (-0.01031555 + t * tail))))) / sqrt(ax)
    }

    private fun apertureResponse(sigmaMm: Double): Double {
        if (sigmaMm <= 0.0) return 1.0
        val z = APERTURE_RADIUS_MM * APERTURE_RADIUS_MM / (2.0 * sigmaMm * sigmaMm)
        return sqrt(maxOf(1.0 - (scaledI0(z) + scaledI1(z)), 1e-4))
    }

    fun grainVariance(g: FotuGrain, layer: Int, d: Double): Double {
        if (g.law == 1) return d * 10.0.pow(0.21004 * d + 0.06114 * d * d)
        if (g.law == 2) return d
        if (g.law == 3) {
            val p = (maxOf(d, 0.0) / maxOf(g.reversal[1], 1e-4)).pow(2.0 * g.reversal[0])
            return p / (1.0 + p)
        }
        val offR = layer * 6
        val r0 = g.profile[offR]; val r1 = g.profile[offR + 1]; val r2 = g.profile[offR + 2]
        val r3 = g.profile[offR + 3]; val r4 = g.profile[offR + 4]; val r5 = g.profile[offR + 5]
        val off = (d - r4) / maxOf(r5, 1e-4)
        return (1.0 - exp(-d / maxOf(r1, 1e-4))) * (1.0 + r0 * exp(-d / maxOf(r2, 1e-4)) + r3 * exp(-0.5 * off * off))
    }

    private fun erf(x: Double): Double {
        // Abramowitz & Stegun 7.1.26 (~1.5e-7 max error)
        val s = if (x < 0) -1.0 else 1.0
        val ax = abs(x)
        val t = 1.0 / (1.0 + 0.3275911 * ax)
        val poly = (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t
        return s * (1.0 - poly * exp(-ax * ax))
    }

    private fun inv3d(m: DoubleArray): DoubleArray {
        val a = m[0]; val b = m[1]; val c = m[2]
        val d = m[3]; val e = m[4]; val f = m[5]
        val g = m[6]; val h = m[7]; val i = m[8]
        val c00 = e * i - f * h; val c01 = -(d * i - f * g); val c02 = d * h - e * g
        val c10 = -(b * i - c * h); val c11 = a * i - c * g; val c12 = -(a * h - b * g)
        val c20 = b * f - c * e; val c21 = -(a * f - c * d); val c22 = a * e - b * d
        val det = a * c00 + b * c01 + c * c02
        return doubleArrayOf(
            c00 / det, c10 / det, c20 / det,
            c01 / det, c11 / det, c21 / det,
            c02 / det, c12 / det, c22 / det,
        )
    }
}
