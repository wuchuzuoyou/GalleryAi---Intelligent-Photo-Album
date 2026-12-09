package com.galleryai.film

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.tanh

/**
 * Kotlin port of `anycam/engines/film_model.py`:
 * 81-band spectral physical exposure -> DIR developer -> Print / Digital Reference / Reversal / Negative.
 */
internal class FotuPreparedFilm private constructor(
    private val data: FotuData,
    val stock: FotuStock,
    val options: FotuOptions,
    val knee: Double,
    private val expModel: ExposureModel,
    private val devModel: DeveloperModel,
    private val chain: DisplayChain,
) {
    fun newWorker(): Worker = Worker()

    fun renderP3Linear(ppR: Double, ppG: Double, ppB: Double, outP3: DoubleArray, worker: Worker = Worker()) {
        worker.renderP3Linear(ppR, ppG, ppB, outP3)
    }

    fun exposureSingle(ppR: Double, ppG: Double, ppB: Double, outExp: DoubleArray) {
        expModel.layer(ppR, ppG, ppB, 1.0 / 0.18, outExp, DoubleArray(81))
    }

    fun developSingle(exp: DoubleArray, outDens: DoubleArray) {
        devModel.density(exp, outDens)
    }

    inner class Worker {
        private val refl = DoubleArray(N_BANDS)
        private val exp = DoubleArray(4)
        private val dens = DoubleArray(3)
        private val workVec = DoubleArray(N_BANDS)
        private val statusUnmix = DoubleArray(3)

        fun renderP3Linear(ppR: Double, ppG: Double, ppB: Double, outP3: DoubleArray) {
            expModel.layer(ppR, ppG, ppB, 1.0 / 0.18, exp, refl)
            devModel.density(exp, dens)
            chain.view(dens, outP3, refl, workVec, statusUnmix)
            if (knee < 1.0) {
                val room = 1.0 - knee
                for (c in 0..2) {
                    val v = outP3[c]
                    if (v > knee) {
                        val over = v - knee
                        outP3[c] = knee + room * over / (over + room)
                    }
                }
            }
        }
    }

    private class ExposureModel(
        private val d: FotuData,
        private val s: FotuStock,
    ) {
        private val bands: IntArray
        private val chromaX: DoubleArray
        private val chromaY: DoubleArray
        private val den = DoubleArray(3)
        private val sensEff = DoubleArray(3 * N_BANDS)
        private val donorEff: DoubleArray?
        private val donorDen: Double
        private val ly: Double
        private val targetScale: Double
        private val filterT: DoubleArray = s.filterT ?: DoubleArray(N_BANDS) { 1.0 }

        init {
            val idxList = mutableListOf<Int>()
            for (k in 0 until N_BANDS) if (d.ybar[k] >= 0.01) idxList += k
            bands = idxList.toIntArray()
            chromaX = DoubleArray(bands.size)
            chromaY = DoubleArray(bands.size)
            for (i in bands.indices) {
                val b = bands[i]
                val x = d.xbar[b]; val y = d.ybar[b]; val z = d.zbar[b]
                val rgb = DoubleArray(3)
                mulVec(XYZ_TO_REC2020_VIA_P3, x, y, z, rgb)
                chromaX[i] = rgb[0] / y - 1.0
                chromaY[i] = rgb[1] / y - 1.0
            }

            var sumY = 0.0
            for (k in 0 until N_BANDS) sumY += s.refSpec[k] * d.ybar[k]
            ly = sumY
            val light = DoubleArray(N_BANDS) { s.refSpec[it] / ly }
            var ts = 0.0
            for (k in 0 until N_BANDS) ts += light[k] * d.ybar[k]
            targetScale = ts

            for (c in 0..2) {
                var sum = 0.0
                for (k in 0 until N_BANDS) sum += s.sens[c * N_BANDS + k] * light[k]
                den[c] = sum.coerceAtLeast(1e-12)
                for (k in 0 until N_BANDS) {
                    sensEff[c * N_BANDS + k] = (s.sens[c * N_BANDS + k] * light[k] * filterT[k] * s.filterGain) / den[c]
                }
            }
            val don = s.donor
            if (don != null) {
                var dsum = 0.0
                for (k in 0 until N_BANDS) dsum += don.sens[k] * light[k]
                donorDen = dsum.coerceAtLeast(1e-12)
                donorEff = DoubleArray(N_BANDS) { k ->
                    (don.sens[k] * light[k] * filterT[k] * s.filterGain) / donorDen
                }
            } else {
                donorDen = 1.0
                donorEff = null
            }
        }

        private fun reflectance(r: Double, g: Double, b: Double, reflOut: DoubleArray) {
            val peak = maxOf(r, maxOf(g, b))
            if (peak <= 0.0) {
                reflOut.fill(0.0)
                return
            }
            val anchor = d.priorAnchor
            val dim = d.priorDim
            val ext = (dim - 1).toDouble()
            val ray = peak / anchor
            val a0 = r / ray; val a1 = g / ray; val a2 = b / ray
            var dom = if (a1 >= a0) 1 else 0
            val aDom = if (dom == 1) a1 else a0
            if (a2 >= aDom) dom = 2
            val c1 = when ((dom + 1) % 3) { 0 -> a0; 1 -> a1; else -> a2 }
            val c2 = when ((dom + 2) % 3) { 0 -> a0; 1 -> a1; else -> a2 }
            val x = (c1 / anchor * ext).coerceIn(0.0, ext)
            val y = (c2 / anchor * ext).coerceIn(0.0, ext)
            val xi = minOf(x.toInt(), dim - 2)
            val yi = minOf(y.toInt(), dim - 2)
            val xf = x - xi
            val yf = y - yi
            val pr = d.prior
            val bandsN = d.priorBands
            val base00 = ((dom * dim + yi) * dim + xi) * bandsN
            val base01 = base00 + bandsN
            val base10 = base00 + dim * bandsN
            val base11 = base10 + bandsN
            for (k in 0 until bandsN) {
                val p00 = pr[base00 + k].toDouble()
                val p01 = pr[base01 + k].toDouble()
                val p10 = pr[base10 + k].toDouble()
                val p11 = pr[base11 + k].toDouble()
                val lo = p00 + xf * (p01 - p00)
                val hi = p10 + xf * (p11 - p10)
                val valK = (lo + yf * (hi - lo)) * ray
                reflOut[k] = if (valK > 0.0) valK else 0.0
            }
        }

        private fun anchored(r: Double, g: Double, b: Double, outExp: DoubleArray, off: Int, refl: DoubleArray) {
            val peak = maxOf(r, maxOf(g, b))
            if (peak <= 0.0) {
                outExp[off] = 0.0; outExp[off + 1] = 0.0; outExp[off + 2] = 0.0
                if (donorEff != null) outExp[off + 3] = 0.0
                return
            }
            val rad = peak / K_RECON_ANCHOR
            reflectance(r / rad, g / rad, b / rad, refl)
            for (c in 0..2) {
                var sum = 0.0
                val rowOff = c * N_BANDS
                for (k in 0 until N_BANDS) sum += refl[k] * sensEff[rowOff + k]
                outExp[off + c] = sum * rad
            }
            val de = donorEff
            if (de != null) {
                var sum = 0.0
                for (k in 0 until N_BANDS) sum += refl[k] * de[k]
                outExp[off + 3] = sum * rad
            }
        }

        fun layer(ppR: Double, ppG: Double, ppB: Double, gain: Double, outExp: DoubleArray, refl: DoubleArray) {
            val recR = PROPHOTO_D50_TO_REC2020[0] * ppR + PROPHOTO_D50_TO_REC2020[1] * ppG + PROPHOTO_D50_TO_REC2020[2] * ppB
            val recG = PROPHOTO_D50_TO_REC2020[3] * ppR + PROPHOTO_D50_TO_REC2020[4] * ppG + PROPHOTO_D50_TO_REC2020[5] * ppB
            val recB = PROPHOTO_D50_TO_REC2020[6] * ppR + PROPHOTO_D50_TO_REC2020[7] * ppG + PROPHOTO_D50_TO_REC2020[8] * ppB

            val y = REC2020_LUMA[0] * recR + REC2020_LUMA[1] * recG + REC2020_LUMA[2] * recB
            val pre = s.cameraPreflash
            val nCh = if (donorEff != null) 4 else 3
            if (y <= 0.0) {
                for (c in 0 until nCh) outExp[c] = pre
                return
            }

            var d0 = REC2020_TO_DOMAIN[0] * recR + REC2020_TO_DOMAIN[1] * recG + REC2020_TO_DOMAIN[2] * recB
            var d1 = REC2020_TO_DOMAIN[3] * recR + REC2020_TO_DOMAIN[4] * recG + REC2020_TO_DOMAIN[5] * recB
            var d2 = REC2020_TO_DOMAIN[6] * recR + REC2020_TO_DOMAIN[7] * recG + REC2020_TO_DOMAIN[8] * recB

            if (d0 < 0.0 || d1 < 0.0 || d2 < 0.0) {
                var k = 1.0
                if (d0 < 0.0) k = minOf(k, y / (y - d0))
                if (d1 < 0.0) k = minOf(k, y / (y - d1))
                if (d2 < 0.0) k = minOf(k, y / (y - d2))
                d0 = y + k * (d0 - y)
                d1 = y + k * (d1 - y)
                d2 = y + k * (d2 - y)
            }
            if (d0 < 0.0) d0 = 0.0
            if (d1 < 0.0) d1 = 0.0
            if (d2 < 0.0) d2 = 0.0
            val rad = maxOf(1e-6, maxOf(d0, maxOf(d1, d2)))
            val p0 = d0 / rad; val p1 = d1 / rad; val p2 = d2 / rad

            // _domain_v for 1 point
            val rgb0 = DOMAIN_TO_REC2020[0] * p0 + DOMAIN_TO_REC2020[1] * p1 + DOMAIN_TO_REC2020[2] * p2
            val rgb1 = DOMAIN_TO_REC2020[3] * p0 + DOMAIN_TO_REC2020[4] * p1 + DOMAIN_TO_REC2020[5] * p2
            val rgb2 = DOMAIN_TO_REC2020[6] * p0 + DOMAIN_TO_REC2020[7] * p1 + DOMAIN_TO_REC2020[8] * p2
            val peak = maxOf(rgb0, maxOf(rgb1, rgb2))
            val binding = minOf(rgb0, minOf(rgb1, rgb2))
            val isRefl = !(binding < -1e-6 * maxOf(peak, 1.0))

            if (isRefl) {
                anchored(rgb0.coerceAtLeast(0.0), rgb1.coerceAtLeast(0.0), rgb2.coerceAtLeast(0.0), outExp, 0, refl)
            } else {
                val lum = REC2020_LUMA[0] * rgb0 + REC2020_LUMA[1] * rgb1 + REC2020_LUMA[2] * rgb2
                if (lum <= 0.0) {
                    for (c in 0 until nCh) outExp[c] = pre
                    return
                }
                var cube = 1.0
                if (rgb0 < 0.0) cube = minOf(cube, lum / (lum - rgb0))
                if (rgb1 < 0.0) cube = minOf(cube, lum / (lum - rgb1))
                if (rgb2 < 0.0) cube = minOf(cube, lum / (lum - rgb2))
                val f0 = (lum + cube * (rgb0 - lum)).coerceAtLeast(0.0)
                val f1 = (lum + cube * (rgb1 - lum)).coerceAtLeast(0.0)
                val f2 = (lum + cube * (rgb2 - lum)).coerceAtLeast(0.0)

                val wantLocus = binding < -K_PROJ_MARGIN * peak
                var hasHit = false
                var alpha = 1.0
                var beta = 0.0
                var loB = 0
                var hiB = 0
                if (wantLocus) {
                    val dx = rgb0 / lum - 1.0
                    val dy = rgb1 / lum - 1.0
                    val m = bands.size
                    var bestA = Double.POSITIVE_INFINITY
                    var bestB = 0.0
                    var bestIdx = 0
                    for (i in 0 until m) {
                        val ni = if (i + 1 == m) 0 else i + 1
                        val fx = chromaX[i]; val fy = chromaY[i]
                        val ex = chromaX[ni] - fx; val ey = chromaY[ni] - fy
                        val det = -dx * ey + ex * dy
                        if (abs(det) <= 1e-18) continue
                        val al = (-fx * ey + ex * fy) / det
                        val be = (dx * fy - dy * fx) / det
                        if (al > 0.0 && be >= -1e-9 && be <= 1.0 + 1e-9 && al < bestA) {
                            hasHit = true
                            bestA = al
                            bestB = be.coerceIn(0.0, 1.0)
                            bestIdx = i
                        }
                    }
                    if (hasHit) {
                        alpha = bestA; beta = bestB
                        loB = bands[bestIdx]
                        hiB = bands[(bestIdx + 1) % m]
                    }
                }

                val ef = DoubleArray(4)
                val em = DoubleArray(4)
                if (!(wantLocus && hasHit)) {
                    val m0 = (2.0 * f0 - rgb0).coerceAtLeast(0.0)
                    val m1 = (2.0 * f1 - rgb1).coerceAtLeast(0.0)
                    val m2 = (2.0 * f2 - rgb2).coerceAtLeast(0.0)
                    anchored(f0, f1, f2, ef, 0, refl)
                    anchored(m0, m1, m2, em, 0, refl)
                    for (c in 0 until nCh) outExp[c] = (2.0 * ef[c] - em[c]).coerceAtLeast(0.0)
                } else {
                    val depth = lum - binding
                    val rise = peak - lum
                    val start = lum * (1.0 + K_PROJ_MARGIN) / (depth - K_PROJ_MARGIN * rise)
                    val mp0 = lum + start * (rgb0 - lum)
                    val mp1 = lum + start * (rgb1 - lum)
                    val mp2 = lum + start * (rgb2 - lum)
                    val m0 = (2.0 * f0 - mp0).coerceAtLeast(0.0)
                    val m1 = (2.0 * f1 - mp1).coerceAtLeast(0.0)
                    val m2 = (2.0 * f2 - mp2).coerceAtLeast(0.0)
                    anchored(f0, f1, f2, ef, 0, refl)
                    anchored(m0, m1, m2, em, 0, refl)

                    val share = if ((alpha - start) > 1e-6) ((1.0 - start) / (alpha - start)).coerceIn(0.0, 1.0) else 1.0
                    val target = lum * targetScale
                    val pLo = (1.0 - beta) * target / d.ybar[loB].coerceAtLeast(1e-12)
                    val pHi = beta * target / d.ybar[hiB].coerceAtLeast(1e-12)
                    for (c in 0..2) {
                        val edge = (2.0 * ef[c] - em[c]).coerceAtLeast(0.0)
                        val monoE = pLo * filterT[loB] * s.sens[c * N_BANDS + loB] +
                            pHi * filterT[hiB] * s.sens[c * N_BANDS + hiB]
                        val mono = s.filterGain * monoE / den[c]
                        outExp[c] = (1.0 - share) * edge + share * mono
                    }
                    val don = s.donor
                    if (don != null) {
                        val edged = (2.0 * ef[3] - em[3]).coerceAtLeast(0.0)
                        val md = s.filterGain * (pLo * filterT[loB] * don.sens[loB] + pHi * filterT[hiB] * don.sens[hiB]) / donorDen
                        outExp[3] = (1.0 - share) * edged + share * md
                    }
                }
            }
            val totalGain = rad * gain
            for (c in 0 until nCh) {
                outExp[c] = outExp[c].coerceAtLeast(0.0) * totalGain + pre
            }
        }
    }

    private class DeveloperModel(
        private val s: FotuStock,
        couplerScale: Double,
    ) {
        private val scale: Double
        private val K = DoubleArray(9)
        private val gamma = s.releaseGamma
        private val dMin = DoubleArray(3) { s.curves[it].dMin }
        private val dMax = DoubleArray(3) { s.curves[it].dMax() }
        private val dRng = DoubleArray(3) { dMax[it] - dMin[it] }
        private val hasInh: Boolean
        private val nonlinear: Boolean
        private val warpTbl = Array(3) { DoubleArray(K_WARP) }

        init {
            val v = couplerScale.coerceAtLeast(0.0)
            scale = if (v <= 1.0) v else 1.0 + (v - 1.0) / v
            if (s.geometry) {
                for (r in 0..2) {
                    for (d in 0..2) {
                        K[r * 3 + d] = if (r == d) {
                            s.release[r] * s.selfRetention
                        } else {
                            var c = 1.0
                            for (gap in minOf(r, d) until maxOf(r, d)) c *= s.transmission[gap]
                            s.release[d] * c
                        }
                    }
                }
            } else {
                s.inhibition.copyInto(K)
            }
            val anyK = K.any { it != 0.0 } || (s.donor?.inhibition?.any { it != 0.0 } == true)
            hasInh = anyK && scale > 0.0
            nonlinear = gamma.any { it != 1.0 } || (s.donor != null && s.donor.releaseGamma != 1.0)
            if (hasInh) buildWarp()
        }

        private fun inhibitorRelease(a: Double, g: Double): Double {
            val ac = a.coerceIn(0.0, 1.0)
            if (g == 1.0) return ac
            val r = ac.pow(g)
            val t = (1.0 - ac).pow(g)
            return r / maxOf(r + t, 1e-300)
        }

        private fun buildWarp() {
            val kMin = -4.0; val kMax = 4.0
            val n = 4 * K_WARP
            val l = DoubleArray(n) { i -> (kMin - 1.0) + ((kMax - kMin + 2.0) * i / (n - 1)) }
            val act = Array(3) { ch ->
                DoubleArray(n) { i ->
                    inhibitorRelease((s.curves[ch].density(l[i]) - dMin[ch]) / dRng[ch], gamma[ch])
                }
            }
            val dAct: DoubleArray? = s.donor?.let { don ->
                val dc = don.curve
                val dr = dc.dMax() - dc.dMin
                if (dr > 0.0) DoubleArray(n) { i -> inhibitorRelease((dc.density(l[i]) - dc.dMin) / dr, don.releaseGamma) }
                else null
            }
            val targets = DoubleArray(K_WARP) { i -> kMin + (kMax - kMin) * i / (K_WARP - 1) }
            val u = DoubleArray(n)
            val offset = DoubleArray(n)
            for (ch in 0..2) {
                for (i in 0 until n) {
                    var rel = act[0][i] * K[ch * 3] + act[1][i] * K[ch * 3 + 1] + act[2][i] * K[ch * 3 + 2]
                    if (dAct != null) rel += s.donor.inhibition[ch] * dAct[i]
                    val off = scale * rel
                    offset[i] = off
                    u[i] = l[i] - off
                }
                for (i in 1 until n) if (u[i] <= u[i - 1]) u[i] = u[i - 1] + 1e-6
                var ui = 0
                for (ti in 0 until K_WARP) {
                    val t = targets[ti]
                    if (t <= u[0]) {
                        warpTbl[ch][ti] = offset[0]
                    } else if (t >= u[n - 1]) {
                        warpTbl[ch][ti] = offset[n - 1]
                    } else {
                        while (ui < n - 2 && u[ui + 1] < t) ui++
                        val f = (t - u[ui]) / (u[ui + 1] - u[ui])
                        warpTbl[ch][ti] = offset[ui] * (1.0 - f) + offset[ui + 1] * f
                    }
                }
            }
        }

        private fun warp(ch: Int, u: Double): Double {
            val q = ((u + 4.0) * ((K_WARP - 1) / 8.0)).coerceIn(0.0, (K_WARP - 1).toDouble())
            val i = minOf(q.toInt(), K_WARP - 2)
            val f = q - i
            val b = warpTbl[ch]
            val lo = b[i]; val hi = b[i + 1]
            if (!nonlinear) return lo + f * (hi - lo)
            val prev = b[maxOf(i - 1, 0)]
            val nxt = b[minOf(i + 2, K_WARP - 1)]
            val delta = maxOf(hi - lo, 0.0)
            val ls = (0.5 * (hi - prev)).coerceIn(0.0, 3.0 * delta)
            val hs = (0.5 * (nxt - lo)).coerceIn(0.0, 3.0 * delta)
            val f2 = f * f; val f3 = f2 * f
            return (2 * f3 - 3 * f2 + 1) * lo + (f3 - 2 * f2 + f) * ls + (-2 * f3 + 3 * f2) * hi + (f3 - f2) * hs
        }

        fun density(exposure: DoubleArray, outDens: DoubleArray) {
            val le0 = log10(maxOf(exposure[0], 1e-6))
            val le1 = log10(maxOf(exposure[1], 1e-6))
            val le2 = log10(maxOf(exposure[2], 1e-6))
            var e0 = le0; var e1 = le1; var e2 = le2
            if (hasInh) {
                val a0 = inhibitorRelease((s.curves[0].density(le0) - dMin[0]) / dRng[0], gamma[0])
                val a1 = inhibitorRelease((s.curves[1].density(le1) - dMin[1]) / dRng[1], gamma[1])
                val a2 = inhibitorRelease((s.curves[2].density(le2) - dMin[2]) / dRng[2], gamma[2])
                var inh0 = scale * (a0 * K[0] + a1 * K[1] + a2 * K[2])
                var inh1 = scale * (a0 * K[3] + a1 * K[4] + a2 * K[5])
                var inh2 = scale * (a0 * K[6] + a1 * K[7] + a2 * K[8])
                val don = s.donor
                if (don != null) {
                    val dc = don.curve
                    val dlog = log10(maxOf(exposure[3], 1e-6))
                    val dact = (dc.density(dlog) - dc.dMin) / maxOf(dc.dMax() - dc.dMin, 1e-6)
                    val dr = inhibitorRelease(dact, don.releaseGamma)
                    inh0 += dr * don.inhibition[0] * scale
                    inh1 += dr * don.inhibition[1] * scale
                    inh2 += dr * don.inhibition[2] * scale
                }
                val u0 = le0 - inh0; val u1 = le1 - inh1; val u2 = le2 - inh2
                e0 = u0 + warp(0, u0)
                e1 = u1 + warp(1, u1)
                e2 = u2 + warp(2, u2)
            }
            outDens[0] = s.curves[0].density(e0)
            outDens[1] = s.curves[1].density(e1)
            outDens[2] = s.curves[2].density(e2)
            if (s.reversal) {
                for (c in 0..2) outDens[c] = dMin[c] + dMax[c] - outDens[c]
            }
        }

        companion object { private const val K_WARP = 128 }
    }

    private interface DisplayChain {
        fun view(d: DoubleArray, outP3: DoubleArray, tmp81: DoubleArray, tmpWork: DoubleArray, tmpUnmix: DoubleArray)
    }

    private class DigitalReferenceChain(
        private val d: FotuData,
        private val s: FotuStock,
        o: FotuOptions,
    ) : DisplayChain {
        private val style = if (o.style == 1) 1 else 0
        private val grade = if (o.grade.isFinite()) o.grade.toDouble().coerceIn(0.0, 5.0) else 2.0
        private val refCurve = s.paperCurve ?: FotuCurve(0.07, 2.60, -0.52, 0.16, 0.42, 0.14)
        private val straight = FotuCurve(0.0, 1.0, -0.8, 0.01, 0.9, 0.01)
        private val floor = 10.0.pow(-(refCurve.dMax() - refCurve.dMin))
        private val anchor = refCurve.logExposureForDensity(refCurve.dMin + 0.744)
        private val baseTarget = refCurve.logExposureForDensity(refCurve.dMax() - 0.03) - anchor
        private val curve = if (style == 0) refCurve else straight
        private val xMid = curve.logExposureForDensity(curve.dMin + 0.744)
        private val rows = DoubleArray(9)
        private val offset = filmOffset(s)
        private val midEnergy = DoubleArray(3)
        private val shadowScale: Double
        private val levelScale: Double
        private val shDet = o.shadowDetail.toDouble().coerceIn(0.0, 1.0)
        private val hiDet = o.highlightDetail.toDouble().coerceIn(0.0, 1.0)
        private val detail: Boolean
        private var black = 0.0
        private var knee = 0.0
        private var white = 0.0

        init {
            val w = DoubleArray(3 * N_BANDS)
            for (c in 0..2) {
                var sum = 0.0
                for (k in 0 until N_BANDS) sum += d.edgeSens[c * N_BANDS + k]
                for (k in 0 until N_BANDS) w[c * N_BANDS + k] = d.edgeSens[c * N_BANDS + k] / sum
            }
            val mat = DoubleArray(9)
            for (r in 0..2) for (c in 0..2) {
                var sum = 0.0
                for (k in 0 until N_BANDS) sum += w[r * N_BANDS + k] * d.kodakDyes[c * N_BANDS + k]
                mat[r * 3 + c] = sum
            }
            val inv = inv3(mat)
            for (r in 0..2) {
                val rs = inv[r * 3] + inv[r * 3 + 1] + inv[r * 3 + 2]
                for (c in 0..2) rows[r * 3 + c] = inv[r * 3 + c] / rs
            }
            val mid = DoubleArray(3) { s.curves[it].density(0.0) }
            energy(mid, midEnergy, DoubleArray(N_BANDS))
            val base = maxOf(baseRead(), 0.05)
            shadowScale = if (style == 0) baseTarget / base else 1.0
            levelScale = if (style == 1 && !s.reflectionPrint) 0.54 * (0.73 / 0.54) / base else 1.0
            var det = shDet > 0.0 || hiDet > 0.0
            if (det) {
                val dMinArr = DoubleArray(3) { s.curves[it].dMin }
                val dMaxArr = DoubleArray(3) { s.curves[it].dMax() }
                val axMin = DoubleArray(3); val axMax = DoubleArray(3)
                axisOf(dMinArr, axMin, DoubleArray(N_BANDS))
                axisOf(dMaxArr, axMax, DoubleArray(N_BANDS))
                val bMin = 0.25 * axMin[0] + 0.65 * axMin[1] + 0.10 * axMin[2]
                val bMax = 0.25 * axMax[0] + 0.65 * axMax[1] + 0.10 * axMax[2]
                black = maxOf(bMin, bMax)
                if (style == 0) {
                    val lightest = refCurve.dMin + 0.03
                    val bright = maxOf(refCurve.dMin + 0.744 - LOG10_2, lightest + 0.01)
                    knee = refCurve.logExposureForDensity(bright)
                    white = refCurve.logExposureForDensity(lightest)
                } else {
                    fun dShowing(tgt: Double): Double {
                        var lo = 0.0; var hi = 0.744
                        repeat(40) {
                            val m = 0.5 * (lo + hi)
                            if (screenChannel(m) > tgt) lo = m else hi = m
                        }
                        return 0.5 * (lo + hi)
                    }
                    val greyY = screenChannel(0.744)
                    val sKnee = dShowing(minOf(greyY * 2.0, 0.99))
                    val pw = 10.0.pow(-0.03)
                    val sWhite = if (screenChannel(0.0) > pw) dShowing(pw) else 0.0
                    knee = curve.logExposureForDensity(curve.dMin + sKnee)
                    white = curve.logExposureForDensity(curve.dMin + sWhite)
                }
                det = knee.isFinite() && white.isFinite() && black.isFinite() && knee > white
            }
            detail = det
        }

        private fun baseRead(): Double =
            if (s.monochrome) (s.curves[0].density(0.0) + s.curves[1].density(0.0) + s.curves[2].density(0.0)) / 3.0 -
                (s.curves[0].dMin + s.curves[1].dMin + s.curves[2].dMin) / 3.0
            else s.curves[1].density(0.0) - s.curves[1].dMin

        private fun energy(dens: DoubleArray, out: DoubleArray, tmp81: DoubleArray) {
            for (k in 0 until N_BANDS) {
                var dd = dens[0] * s.dye[k] + dens[1] * s.dye[N_BANDS + k] + dens[2] * s.dye[2 * N_BANDS + k]
                if (offset != null) dd += offset[k]
                tmp81[k] = exp(-dd * LN10)
            }
            for (c in 0..2) {
                var sum = 0.0
                val off = c * N_BANDS
                for (k in 0 until N_BANDS) sum += tmp81[k] * d.edgeSens[off + k]
                out[c] = sum
            }
        }

        private fun axisOf(dens: DoubleArray, outAxis: DoubleArray, tmp81: DoubleArray) {
            val r0: Double; val r1: Double; val r2: Double
            if (s.monochrome) {
                val mid = (s.curves[0].density(0.0) + s.curves[1].density(0.0) + s.curves[2].density(0.0)) / 3.0
                fun chRel(c: Int): Double {
                    val cv = s.curves[c]
                    val dd = dens[c].coerceIn(cv.dMin, cv.dMax())
                    val le = cv.logExposureForDensity(dd)
                    val nd = (s.curves[0].density(le) + s.curves[1].density(le) + s.curves[2].density(le)) / 3.0
                    return mid - nd
                }
                r0 = chRel(0); r1 = chRel(1); r2 = chRel(2)
            } else {
                val e = DoubleArray(3)
                energy(dens, e, tmp81)
                val lr0 = log10(maxOf(e[0], 1e-12) / maxOf(midEnergy[0], 1e-12))
                val lr1 = log10(maxOf(e[1], 1e-12) / maxOf(midEnergy[1], 1e-12))
                val lr2 = log10(maxOf(e[2], 1e-12) / maxOf(midEnergy[2], 1e-12))
                r0 = rows[0] * lr0 + rows[1] * lr1 + rows[2] * lr2
                r1 = rows[3] * lr0 + rows[4] * lr1 + rows[5] * lr2
                r2 = rows[6] * lr0 + rows[7] * lr1 + rows[8] * lr2
            }
            fun adj(r: Double) = if (style == 0 && r > 0.0) r + (shadowScale - 1.0) * r * (1.0 - exp(-r / 0.08)) else r
            outAxis[0] = xMid + levelScale * adj(r0)
            outAxis[1] = xMid + levelScale * adj(r1)
            outAxis[2] = xMid + levelScale * adj(r2)
        }

        private fun screenChannel(dv: Double): Double {
            if (style == 0) {
                val t = exp(-dv * LN10)
                return maxOf((t - floor) / (1.0 - floor), 0.0)
            }
            val kAnchor = 0.744; val kGradAnchor = 0.46; val kReadPerVal = 0.73 / 0.54
            val kBaseRead = (1.0 - kGradAnchor) * kReadPerVal
            val k = 2.894 * exp(0.225 * (grade - 2.0))
            val ratio = k / 2.894
            val rel = dv - kAnchor
            val vStar = 0.6955
            val pivot = kGradAnchor - vStar / k
            var v = k * (rel / kReadPerVal + kGradAnchor - pivot)
            v += 0.03 * tanh((v - vStar) / 0.6)
            val v1 = 0.004 + softplus(3.0 * (v - 0.004)) / 3.0
            val dm = 2.295 - softplus(6.0 * (2.295 - v1)) / 6.0
            val blk = 10.0.pow(-2.3)
            val hiV = ((exp(-dm * LN10) - blk) / (1.0 - blk)).coerceIn(0.0, 1.0)
            val graded = if (abs(ratio - 1.0) < 1e-12) rel else {
                val u = rel / kBaseRead
                when {
                    rel <= 0.0 -> ratio * rel
                    rel < kBaseRead -> kBaseRead * ratio * u / (1.0 + (ratio - 1.0) * u)
                    else -> rel
                }
            }
            val sc = baseTarget / kBaseRead
            val shRead = if (graded <= 0.0) graded else graded + (sc - 1.0) * graded * (1.0 - exp(-graded / 0.08))
            val sd = refCurve.density(anchor + shRead) - refCurve.dMin
            val shV = maxOf((exp(-sd * LN10) - floor) / (1.0 - floor), 0.0)
            val t = ((rel + 0.04) / 0.08).coerceIn(0.0, 1.0)
            val blend = t * t * (3.0 - 2.0 * t)
            return hiV * (1.0 - blend) + shV * blend
        }

        override fun view(d: DoubleArray, outP3: DoubleArray, tmp81: DoubleArray, tmpWork: DoubleArray, tmpUnmix: DoubleArray) {
            val axis = DoubleArray(3)
            axisOf(d, axis, tmp81)
            if (detail) {
                val key = 0.25 * axis[0] + 0.65 * axis[1] + 0.10 * axis[2]
                val hold = detailHold(key, xMid, black, knee, white, shDet, hiDet)
                axis[0] -= hold; axis[1] -= hold; axis[2] -= hold
            }
            for (c in 0..2) {
                val cd = curve.density(axis[c]) - curve.dMin
                outP3[c] = screenChannel(cd)
            }
            if (s.monochrome) {
                val avg = (outP3[0] + outP3[1] + outP3[2]) / 3.0
                outP3[0] = avg; outP3[1] = avg; outP3[2] = avg
            }
        }
    }

    private class ReversalDirectChain(
        private val d: FotuData,
        private val s: FotuStock,
        o: FotuOptions,
    ) : DisplayChain {
        private val dispM = displayMatrix(d, d.d65) // 81 * 3
        private val offset = filmOffset(s)
        private val kind = when {
            s.minDensity != null -> 0
            s.reflectionPrint -> 1
            else -> 2
        }
        private val fit = DoubleArray(12)
        private val balance = DoubleArray(3)
        private val shDet = o.shadowDetail.toDouble().coerceIn(0.0, 1.0)
        private val hiDet = o.highlightDetail.toDouble().coerceIn(0.0, 1.0)
        private val detail = shDet > 0.0 || hiDet > 0.0
        private var black = 0.0
        private var knee = 0.0
        private var white = 0.0
        private val statusANorm = DoubleArray(3 * N_BANDS)

        init {
            for (c in 0..2) {
                var sum = 0.0
                val off = c * N_BANDS
                for (k in 0 until N_BANDS) sum += d.statusA[off + k]
                for (k in 0 until N_BANDS) statusANorm[off + k] = d.statusA[off + k] / sum
            }
            if (kind == 1) {
                val norm = Array(3) { DoubleArray(16) }
                val mom = Array(3) { DoubleArray(4) }
                var le = -1.5
                while (le <= 0.75 + 1e-9) {
                    val dens = DoubleArray(3) { s.curves[it].dMin + s.curves[it].dMax() - s.curves[it].density(le) }
                    val neutral = (dens[0] + dens[1] + dens[2]) / 3.0
                    val w = 10.0.pow(-neutral)
                    for (l in 0..2) {
                        val dd = dens[l]
                        val t0 = 1.0; val t1 = dd; val t2 = dd * dd; val t3 = t2 * dd
                        val ts = doubleArrayOf(t0, t1, t2, t3)
                        for (r in 0..3) {
                            mom[l][r] += w * ts[r] * neutral
                            for (c in 0..3) norm[l][r * 4 + c] += w * ts[r] * ts[c]
                        }
                    }
                    le += 0.025
                }
                for (l in 0..2) {
                    val sol = solveLinear4(norm[l], mom[l]) ?: doubleArrayOf(0.0, 1.0, 0.0, 0.0)
                    for (k in 0..3) fit[l * 4 + k] = sol[k]
                }
            }
            val mid = DoubleArray(3) { s.curves[it].dMin + s.curves[it].dMax() - s.curves[it].density(0.0) }
            val raw = DoubleArray(3)
            val tmp81 = DoubleArray(N_BANDS); val tmpW = DoubleArray(N_BANDS); val tmpU = DoubleArray(3)
            basis(mid, tmpU, tmp81, tmpW)
            rgbOf(tmpU, raw, tmp81)
            for (c in 0..2) balance[c] = 0.18 / maxOf(raw[c], 1e-6)
            if (s.reflectionPrint) {
                val clr = DoubleArray(3) { s.curves[it].dMin }
                val whiteRgb = DoubleArray(3)
                rawView(clr, whiteRgb, tmp81, tmpW, tmpU)
                val lvl = maxOf(P3_LUMA[0] * whiteRgb[0] + P3_LUMA[1] * whiteRgb[1] + P3_LUMA[2] * whiteRgb[2], 1e-6)
                for (c in 0..2) balance[c] /= lvl
            }
            if (detail) {
                val dMin = DoubleArray(3) { s.curves[it].dMin }
                val dMax = DoubleArray(3) { s.curves[it].dMax() }
                val rgbDmin = DoubleArray(3); val rgbDmax = DoubleArray(3)
                rawView(dMin, rgbDmin, tmp81, tmpW, tmpU)
                rawView(dMax, rgbDmax, tmp81, tmpW, tmpU)
                val vg = -log10(0.18)
                black = -log10(maxOf(P3_LUMA[0] * rgbDmax[0] + P3_LUMA[1] * rgbDmax[1] + P3_LUMA[2] * rgbDmax[2], 1e-6))
                knee = vg - LOG10_2
                white = -log10(maxOf(P3_LUMA[0] * rgbDmin[0] + P3_LUMA[1] * rgbDmin[1] + P3_LUMA[2] * rgbDmin[2], 1e-6)) + 0.03
            }
        }

        fun basis(dens: DoubleArray, outBasis: DoubleArray, tmp81: DoubleArray, tmpW: DoubleArray) {
            when (kind) {
                0 -> for (c in 0..2) outBasis[c] = maxOf(dens[c], 0.0)
                1 -> for (c in 0..2) {
                    val v = dens[c]
                    val o = c * 4
                    outBasis[c] = maxOf(fit[o] + fit[o + 1] * v + fit[o + 2] * v * v + fit[o + 3] * v * v * v, 0.0)
                }
                else -> statusAUnmix(statusANorm, s.dye, dens, outBasis, tmp81, tmpW)
            }
        }

        private fun rgbOf(amounts: DoubleArray, outRgb: DoubleArray, tmp81: DoubleArray) {
            outRgb[0] = 0.0; outRgb[1] = 0.0; outRgb[2] = 0.0
            for (k in 0 until N_BANDS) {
                var dd = amounts[0] * s.dye[k] + amounts[1] * s.dye[N_BANDS + k] + amounts[2] * s.dye[2 * N_BANDS + k]
                if (offset != null) dd += offset[k]
                val t = exp(-dd * LN10)
                val dm = k * 3
                outRgb[0] += t * dispM[dm]
                outRgb[1] += t * dispM[dm + 1]
                outRgb[2] += t * dispM[dm + 2]
            }
        }

        private fun rawView(d: DoubleArray, outRgb: DoubleArray, tmp81: DoubleArray, tmpW: DoubleArray, tmpU: DoubleArray) {
            basis(d, tmpU, tmp81, tmpW)
            rgbOf(tmpU, outRgb, tmp81)
            for (c in 0..2) outRgb[c] = maxOf(outRgb[c] * balance[c], 0.0)
        }

        override fun view(d: DoubleArray, outP3: DoubleArray, tmp81: DoubleArray, tmpWork: DoubleArray, tmpUnmix: DoubleArray) {
            rawView(d, outP3, tmp81, tmpWork, tmpUnmix)
            if (detail) {
                val lum = maxOf(P3_LUMA[0] * outP3[0] + P3_LUMA[1] * outP3[1] + P3_LUMA[2] * outP3[2], 1e-6)
                val vk = -log10(lum)
                val hold = detailHold(vk, -log10(0.18), black, knee, white, shDet, hiDet)
                val sc = 10.0.pow(hold)
                outP3[0] *= sc; outP3[1] *= sc; outP3[2] *= sc
            }
        }
    }

    private class NegativeViewChain(
        d: FotuData,
        private val s: FotuStock,
        o: FotuOptions,
    ) : DisplayChain {
        private val dispM = displayMatrix(d, d.d65)
        private val offset = filmOffset(s)
        private val bleach = if (s.monochrome) 0.0 else o.bleach.toDouble().coerceIn(0.0, 1.0)
        private val dMin = DoubleArray(3) { s.curves[it].dMin }
        private val divisor = DoubleArray(3)

        init {
            val base = DoubleArray(3)
            rgbOf(dMin, 0.0, base)
            val peak = maxOf(base[0], maxOf(base[1], base[2]))
            if (o.negativeScanner) {
                for (c in 0..2) divisor[c] = maxOf(base[c], 1e-6)
            } else {
                val dv = maxOf(peak, 1e-6) / 0.9
                divisor.fill(dv)
            }
        }

        private fun rgbOf(dens: DoubleArray, neutral: Double, outRgb: DoubleArray) {
            outRgb[0] = 0.0; outRgb[1] = 0.0; outRgb[2] = 0.0
            for (k in 0 until N_BANDS) {
                var dd = dens[0] * s.dye[k] + dens[1] * s.dye[N_BANDS + k] + dens[2] * s.dye[2 * N_BANDS + k] + neutral
                if (offset != null) dd += offset[k]
                val t = exp(-dd * LN10)
                val dm = k * 3
                outRgb[0] += t * dispM[dm]
                outRgb[1] += t * dispM[dm + 1]
                outRgb[2] += t * dispM[dm + 2]
            }
        }

        override fun view(d: DoubleArray, outP3: DoubleArray, tmp81: DoubleArray, tmpWork: DoubleArray, tmpUnmix: DoubleArray) {
            val neutral = bleach * (maxOf(d[0] - dMin[0], 0.0) + maxOf(d[1] - dMin[1], 0.0) + maxOf(d[2] - dMin[2], 0.0))
            rgbOf(d, neutral, outP3)
            for (c in 0..2) outP3[c] = maxOf(outP3[c] / divisor[c], 0.0)
            if (s.monochrome) {
                val avg = (outP3[0] + outP3[1] + outP3[2]) / 3.0
                outP3[0] = avg; outP3[1] = avg; outP3[2] = avg
            }
        }
    }

    private class PrintChain(
        private val d: FotuData,
        private val s: FotuStock,
        private val ps: FotuPrintStock,
        o: FotuOptions,
    ) : DisplayChain {
        private val revBasis = if (s.reversal) ReversalDirectChain(d, s, o) else null
        private val unmixSa = DoubleArray(3 * N_BANDS)
        private val unmixInv: DoubleArray
        private val dispM: DoubleArray
        private val preflash = maxOf(o.printerPreflash.toDouble(), 0.0)
        private val bleach = if (s.reversal || s.monochrome) 0.0 else o.bleach.toDouble().coerceIn(0.0, 1.0)
        private val dMin = DoubleArray(3) { s.curves[it].dMin }
        private val dMax = DoubleArray(3) { s.curves[it].dMax() }
        private val offset = filmOffset(s)
        private val dir = if (ps.positiveWorking) -1.0 else 1.0
        private val xMid = DoubleArray(3)
        private val lamp: DoubleArray
        private val midEnergy = DoubleArray(3)
        private val shDet = o.shadowDetail.toDouble().coerceIn(0.0, 1.0)
        private val hiDet = o.highlightDetail.toDouble().coerceIn(0.0, 1.0)
        private val detail: Boolean
        private var knee = 0.0
        private var white = 0.0
        private var black = 0.0

        init {
            for (c in 0..2) {
                var sum = 0.0
                val off = c * N_BANDS
                for (k in 0 until N_BANDS) sum += d.statusA[off + k]
                for (k in 0 until N_BANDS) unmixSa[off + k] = d.statusA[off + k] / sum
            }
            val cols = DoubleArray(9)
            val tmp = DoubleArray(3)
            for (di in 0..2) {
                val a = DoubleArray(3); a[di] = 1.0
                unmixRead(a, tmp)
                for (r in 0..2) cols[r * 3 + di] = tmp[r]
            }
            unmixInv = inv3(cols)

            val kv = o.viewingKelvin.toDouble()
            val vill = when {
                kv <= 0.0 -> if (ps.projected) d.xenon else d.d50
                abs(kv - 5003.0) < 50.0 -> d.d50
                abs(kv - 6504.0) < 50.0 -> d.daylight6504
                abs(kv - 2856.0) < 50.0 -> d.tungsten2856
                else -> throw IllegalArgumentException("Unsupported viewingKelvin=$kv")
            }
            dispM = displayMatrix(d, vill)

            val midT = if (ps.projected) 1.0 else 0.744
            for (c in 0..2) {
                val cv = ps.curves[if (s.monochrome) 1 else c]
                xMid[c] = when {
                    s.monochrome -> cv.logExposureForDensity(cv.dMin + midT)
                    ps.lad != null -> cv.logExposureForDensity(ps.lad[c])
                    else -> cv.logExposureForDensity(cv.dMin + midT + (if (ps.projected) 0.0 else ps.trim[c]))
                }
            }

            val mid0 = DoubleArray(3) { s.curves[it].density(0.0) }
            if (s.reversal) for (c in 0..2) mid0[c] = dMin[c] + dMax[c] - mid0[c]
            val midB = DoubleArray(3)
            basisOf(mid0, midB, DoubleArray(N_BANDS), DoubleArray(N_BANDS))
            val midN = bleach * (maxOf(midB[0] - dMin[0], 0.0) + maxOf(midB[1] - dMin[1], 0.0) + maxOf(midB[2] - dMin[2], 0.0))

            if (!ps.projected) {
                val baseLamp = d.enlarger3200
                exposureOf(midB, baseLamp, midN, midEnergy)
                if (o.printerFilter) {
                    lamp = filteredLamp(o.magenta.toDouble(), o.yellow.toDouble())
                    exposureOf(midB, filteredLamp(0.4, 0.5), midN, midEnergy)
                } else {
                    lamp = baseLamp
                }
            } else {
                val aim = DoubleArray(3) { c ->
                    val cv = ps.curves[c]
                    10.0.pow(xMid[c] - cv.logExposureForDensity(if (ps.sensAboveMin) cv.dMin + 1.0 else 1.0))
                }
                var rawLamp = releaseLamp(midB, midN, aim, null)
                var peak = 1e-12
                for (v in rawLamp) if (v > peak) peak = v
                val rL = o.printerLightR.toDouble(); val gL = o.printerLightG.toDouble(); val bL = o.printerLightB.toDouble()
                if (rL != 25.0 || gL != 25.0 || bL != 25.0) {
                    val bg = doubleArrayOf(
                        10.0.pow((rL.coerceIn(1.0, 50.0) - 25.0) * 0.025),
                        10.0.pow((gL.coerceIn(1.0, 50.0) - 25.0) * 0.025),
                        10.0.pow((bL.coerceIn(1.0, 50.0) - 25.0) * 0.025),
                    )
                    rawLamp = releaseLamp(midB, midN, aim, bg)
                }
                lamp = DoubleArray(N_BANDS) { rawLamp[it] / peak }
                for (c in 0..2) midEnergy[c] = aim[c] / peak
            }

            detail = shDet > 0.0 || hiDet > 0.0
            if (detail) {
                val wt = doubleArrayOf(0.25, 0.65, 0.10)
                var kAcc = 0.0; var wAcc = 0.0
                for (r in 0..2) {
                    val cv = ps.curves[if (s.monochrome) 1 else r]
                    val lightest = cv.dMin + 0.03
                    val bright = maxOf(cv.density(xMid[r]) - LOG10_2, lightest + 0.01)
                    kAcc += wt[r] * cv.logExposureForDensity(bright)
                    wAcc += wt[r] * cv.logExposureForDensity(lightest)
                }
                knee = kAcc; white = wAcc
                val rMin = DoubleArray(3); val rMax = DoubleArray(3)
                readOf(dMin, rMin, DoubleArray(N_BANDS), DoubleArray(N_BANDS), DoubleArray(3))
                readOf(dMax, rMax, DoubleArray(N_BANDS), DoubleArray(N_BANDS), DoubleArray(3))
                var blA = 0.0; var blB = 0.0
                for (c in 0..2) {
                    blA += (xMid[c] + dir * rMin[c]) * wt[c]
                    blB += (xMid[c] + dir * rMax[c]) * wt[c]
                }
                black = maxOf(blA, blB)
            }
        }

        private fun filteredLamp(mgIn: Double, ylIn: Double): DoubleArray {
            val mg = mgIn.coerceIn(0.0, 1.2)
            val yl = ylIn.coerceIn(0.0, 1.2)
            return DoubleArray(N_BANDS) { i ->
                val wl = 380.0 + 5.0 * i
                val z = (wl - 550.0) / 45.0
                val m = exp(-0.5 * z * z)
                val y = 1.0 / (1.0 + exp((wl - 500.0) / 12.0))
                d.planck3200[i] * exp(-(mg * m + yl * y) * LN10)
            }
        }

        private fun releaseLamp(dens: DoubleArray, neutral: Double, target: DoubleArray, beamGain: DoubleArray?): DoubleArray {
            val e0Arr = intArrayOf(590, 490, 400); val e1Arr = intArrayOf(610, 510, 410)
            val e2Arr = intArrayOf(700, 580, 480); val e3Arr = intArrayOf(730, 610, 500)
            val beams = Array(3) { DoubleArray(N_BANDS) }
            val cols = DoubleArray(9)
            val norms = DoubleArray(3)
            val resp = DoubleArray(3)
            for (b in 0..2) {
                for (i in 0 until N_BANDS) {
                    val wl = 380.0 + 5.0 * i
                    val t = minOf((wl - e0Arr[b]) / (e1Arr[b] - e0Arr[b]), (e3Arr[b] - wl) / (e3Arr[b] - e2Arr[b])).coerceIn(0.0, 1.0)
                    beams[b][i] = d.enlarger3200[i] * t
                }
                exposureOf(dens, beams[b], neutral, resp)
                norms[b] = maxOf(resp[0], maxOf(resp[1], resp[2])).coerceAtLeast(1e-12)
                for (r in 0..2) cols[r * 3 + b] = resp[r] / norms[b]
            }
            val lights = doubleArrayOf(1.0, 1.0, 1.0)
            val residual = DoubleArray(3) { r -> cols[r * 3] + cols[r * 3 + 1] + cols[r * 3 + 2] - target[r] }
            repeat(64) {
                for (ch in 0..2) {
                    val c0 = cols[ch]; val c1 = cols[3 + ch]; val c2 = cols[6 + ch]
                    val cc = maxOf(c0 * c0 + c1 * c1 + c2 * c2, 1e-12)
                    val cr = c0 * residual[0] + c1 * residual[1] + c2 * residual[2]
                    val nxt = maxOf(0.0, lights[ch] - cr / cc)
                    val dl = nxt - lights[ch]
                    residual[0] += c0 * dl; residual[1] += c1 * dl; residual[2] += c2 * dl
                    lights[ch] = nxt
                }
            }
            val out = DoubleArray(N_BANDS)
            for (b in 0..2) {
                val g = lights[b] / norms[b] * (beamGain?.get(b) ?: 1.0)
                for (k in 0 until N_BANDS) out[k] += beams[b][k] * g
            }
            return out
        }

        private fun basisOf(dens: DoubleArray, outBasis: DoubleArray, tmp81: DoubleArray, tmpW: DoubleArray) {
            val rb = revBasis
            if (rb != null) rb.basis(dens, outBasis, tmp81, tmpW)
            else { outBasis[0] = dens[0]; outBasis[1] = dens[1]; outBasis[2] = dens[2] }
        }

        private fun exposureOf(dens: DoubleArray, lmp: DoubleArray, neutral: Double, outExp: DoubleArray) {
            outExp[0] = 0.0; outExp[1] = 0.0; outExp[2] = 0.0
            for (k in 0 until N_BANDS) {
                var dd = dens[0] * s.dye[k] + dens[1] * s.dye[N_BANDS + k] + dens[2] * s.dye[2 * N_BANDS + k] + neutral
                if (offset != null) dd += offset[k]
                val lt = lmp[k] * exp(-dd * LN10)
                outExp[0] += lt * ps.sens[k]
                outExp[1] += lt * ps.sens[N_BANDS + k]
                outExp[2] += lt * ps.sens[2 * N_BANDS + k]
            }
        }

        private fun readOf(d: DoubleArray, outRel: DoubleArray, tmp81: DoubleArray, tmpW: DoubleArray, db: DoubleArray) {
            basisOf(d, db, tmp81, tmpW)
            val neutral = bleach * (maxOf(db[0] - dMin[0], 0.0) + maxOf(db[1] - dMin[1], 0.0) + maxOf(db[2] - dMin[2], 0.0))
            exposureOf(db, lamp, neutral, outRel)
            for (c in 0..2) outRel[c] = log10(maxOf(outRel[c], 1e-12) / maxOf(midEnergy[c], 1e-12))
        }

        private fun unmixRead(a: DoubleArray, outR: DoubleArray) {
            outR[0] = 0.0; outR[1] = 0.0; outR[2] = 0.0
            for (k in 0 until N_BANDS) {
                val t = exp(-(a[0] * ps.analyticalDyes[k] + a[1] * ps.analyticalDyes[N_BANDS + k] + a[2] * ps.analyticalDyes[2 * N_BANDS + k]) * LN10)
                outR[0] += t * unmixSa[k]
                outR[1] += t * unmixSa[N_BANDS + k]
                outR[2] += t * unmixSa[2 * N_BANDS + k]
            }
            outR[0] = -log10(maxOf(outR[0], 1e-12))
            outR[1] = -log10(maxOf(outR[1], 1e-12))
            outR[2] = -log10(maxOf(outR[2], 1e-12))
        }

        private fun unmixAmounts(target: DoubleArray, a: DoubleArray, r: DoubleArray) {
            mulVec(unmixInv, target[0], target[1], target[2], a)
            repeat(16) {
                unmixRead(a, r)
                val r0 = r[0] - target[0]; val r1 = r[1] - target[1]; val r2 = r[2] - target[2]
                if (maxOf(abs(r0), maxOf(abs(r1), abs(r2))) < 1e-6) return
                a[0] -= unmixInv[0] * r0 + unmixInv[1] * r1 + unmixInv[2] * r2
                a[1] -= unmixInv[3] * r0 + unmixInv[4] * r1 + unmixInv[5] * r2
                a[2] -= unmixInv[6] * r0 + unmixInv[7] * r1 + unmixInv[8] * r2
            }
            for (c in 0..2) if (a[c] < 0.0) a[c] = 0.0
        }

        override fun view(d: DoubleArray, outP3: DoubleArray, tmp81: DoubleArray, tmpWork: DoubleArray, tmpUnmix: DoubleArray) {
            val rel = DoubleArray(3)
            readOf(d, rel, tmp81, tmpWork, tmpUnmix)
            if (preflash > 0.0) {
                for (c in 0..2) rel[c] = log10(maxOf(exp(rel[c] * LN10) + preflash, 1e-12))
            }
            val ax0 = xMid[0] + dir * rel[0]
            val ax1 = xMid[1] + dir * rel[1]
            val ax2 = xMid[2] + dir * rel[2]
            var u0 = ax0; var u1 = ax1; var u2 = ax2
            if (detail) {
                val key = 0.25 * ax0 + 0.65 * ax1 + 0.10 * ax2
                val xm = 0.25 * xMid[0] + 0.65 * xMid[1] + 0.10 * xMid[2]
                val hold = detailHold(key, xm, black, knee, white, shDet, hiDet)
                u0 -= hold; u1 -= hold; u2 -= hold
            }
            if (s.monochrome) {
                val cv = ps.curves[1]
                val p0 = cv.density(u0) - cv.dMin
                val p1 = cv.density(u1) - cv.dMin
                val p2 = cv.density(u2) - cv.dMin
                outP3[0] = 0.0; outP3[1] = 0.0; outP3[2] = 0.0
                for (k in 0 until N_BANDS) {
                    val t = exp(-(p0 * ps.dyes[k] + p1 * ps.dyes[N_BANDS + k] + p2 * ps.dyes[2 * N_BANDS + k]) * LN10)
                    val dm = k * 3
                    outP3[0] += t * dispM[dm]
                    outP3[1] += t * dispM[dm + 1]
                    outP3[2] += t * dispM[dm + 2]
                }
                val avg = (outP3[0] + outP3[1] + outP3[2]) / 3.0
                outP3[0] = avg; outP3[1] = avg; outP3[2] = avg
                return
            }
            val printed = doubleArrayOf(
                ps.curves[0].density(u0) - ps.curves[0].dMin,
                ps.curves[1].density(u1) - ps.curves[1].dMin,
                ps.curves[2].density(u2) - ps.curves[2].dMin,
            )
            val amounts = DoubleArray(3)
            unmixAmounts(printed, amounts, tmpUnmix)
            for (c in 0..2) if (amounts[c] < 0.0) amounts[c] = 0.0
            outP3[0] = 0.0; outP3[1] = 0.0; outP3[2] = 0.0
            for (k in 0 until N_BANDS) {
                val t = exp(-(amounts[0] * ps.analyticalDyes[k] + amounts[1] * ps.analyticalDyes[N_BANDS + k] + amounts[2] * ps.analyticalDyes[2 * N_BANDS + k]) * LN10)
                val dm = k * 3
                outP3[0] += t * dispM[dm]
                outP3[1] += t * dispM[dm + 1]
                outP3[2] += t * dispM[dm + 2]
            }
        }
    }

    companion object {
        private const val N_BANDS = FotuData.N_BANDS
        private val LN10 = ln(10.0)
        private val LOG10_2 = log10(2.0)
        private const val K_RECON_ANCHOR = 0.25
        private const val K_PROJ_MARGIN = 1.5 / 32.0

        private val XYZ_TO_P3 = doubleArrayOf(
            2.4934969, -0.9313836, -0.4027108,
            -0.8294890, 1.7626641, 0.0236247,
            0.0358458, -0.0761724, 0.9568845,
        )
        private val P3_TO_REC2020 = doubleArrayOf(
            0.753833034, 0.198597369, 0.047569597,
            0.045743849, 0.941777220, 0.012478931,
            -0.001210340, 0.017601717, 0.983608623,
        )
        private val REC2020_TO_DOMAIN = doubleArrayOf(
            0.670231843, 0.152168745, 0.177599412,
            0.044501114, 0.854482372, 0.101016514,
            0.0, 0.025777047, 0.974222953,
        )
        private val DOMAIN_TO_REC2020 = doubleArrayOf(
            1.509371119, -0.261310044, -0.248061075,
            -0.078854123, 1.187622946, -0.108768823,
            0.002086408, -0.031423416, 1.029337008,
        )
        private val BRADFORD = doubleArrayOf(
            0.8951, 0.2664, -0.1614,
            -0.7502, 1.7135, 0.0367,
            0.0389, -0.0685, 1.0296,
        )
        private val BRADFORD_INV = doubleArrayOf(
            0.9869929, -0.1470543, 0.1599627,
            0.4323053, 0.5183603, 0.0492912,
            -0.0085287, 0.0400428, 0.9684867,
        )
        private val REC2020_LUMA = doubleArrayOf(0.2627002, 0.6779981, 0.0593017)
        private val P3_LUMA = doubleArrayOf(0.2289746, 0.6917385, 0.0792869)
        private val PROPHOTO_TO_XYZ_D50 = doubleArrayOf(
            0.7977604896723027, 0.13518583717574031, 0.0313493495815248,
            0.2880711282292934, 0.7118432178101014, 0.00008565396060525902,
            0.0, 0.0, 0.8251046025104601,
        )
        private val BRADFORD_D50_D65 = doubleArrayOf(
            0.9555766, -0.0230393, 0.0631636,
            -0.0282895, 1.0099416, 0.0210077,
            0.0122982, -0.0204830, 1.3299098,
        )
        private val XYZ_D65_TO_REC2020 = doubleArrayOf(
            1.7166512, -0.3556708, -0.2533663,
            -0.6666844, 1.6164812, 0.0157685,
            0.0176399, -0.0427706, 0.9421031,
        )
        private val PROPHOTO_D50_TO_REC2020 = matMul3(
            XYZ_D65_TO_REC2020,
            matMul3(BRADFORD_D50_D65, PROPHOTO_TO_XYZ_D50),
        )
        private val XYZ_TO_REC2020_VIA_P3 = matMul3(P3_TO_REC2020, XYZ_TO_P3)

        fun create(data: FotuData, options: FotuOptions): FotuPreparedFilm {
            val base = requireNotNull(data.stocks[options.film]) { "Unknown film '${options.film}'" }
            val stock = applyProcessing(data, base, options)
            val expModel = ExposureModel(data, stock)
            val devModel = DeveloperModel(stock, options.dirStrength.toDouble())

            var med = options.medium.trim().lowercase()
            if (med == "match-film") {
                med = if (stock.reversal) "digital-reference" else (stock.nativePrint.ifEmpty { "ektacolor-edge" })
                if (med == "screen") med = "digital-reference"
                else if (med !in data.prints) med = "ektacolor-edge"
            }

            val chain: DisplayChain
            val carriesHeadroom: Boolean
            when {
                med == "digital-reference" -> {
                    chain = if (stock.reversal) ReversalDirectChain(data, stock, options)
                    else DigitalReferenceChain(data, stock, options)
                    carriesHeadroom = stock.reversal && !stock.reflectionPrint
                }
                med == "negative" -> {
                    require(!stock.reversal) { "Reversal film '${options.film}' has no negative view" }
                    chain = NegativeViewChain(data, stock, options)
                    carriesHeadroom = false
                }
                med == "print" -> {
                    var psKey = options.printStock.ifEmpty { stock.nativePrint.ifEmpty { "ektacolor-edge" } }
                    if (stock.reversal && options.printStock.isEmpty()) {
                        chain = ReversalDirectChain(data, stock, options)
                        carriesHeadroom = !stock.reflectionPrint
                    } else {
                        val candidate = data.prints[psKey]
                        if (psKey == "screen" || candidate == null || candidate.positiveWorking != stock.reversal) {
                            psKey = if (stock.reversal) "ilfochrome-cps-1k" else "ektacolor-edge"
                        }
                        chain = PrintChain(data, stock, data.prints.getValue(psKey), options)
                        carriesHeadroom = false
                    }
                }
                med in data.prints -> {
                    val ps = data.prints.getValue(med)
                    require(stock.reversal == ps.positiveWorking) {
                        "Incompatible print stock '$med' for film '${options.film}'"
                    }
                    chain = PrintChain(data, stock, ps, options)
                    carriesHeadroom = false
                }
                else -> throw IllegalArgumentException("Unknown medium / print stock '${options.medium}'")
            }
            return FotuPreparedFilm(data, stock, options, if (carriesHeadroom) 0.7 else 1.0, expModel, devModel, chain)
        }

        private fun applyProcessing(data: FotuData, base: FotuStock, o: FotuOptions): FotuStock {
            val out = base.clone()
            out.cameraPreflash = maxOf(o.cameraPreflash.toDouble(), 0.0)
            if (o.filterId.isNotEmpty()) {
                val match = data.filters.firstOrNull { it.id == o.filterId }
                    ?: throw IllegalArgumentException("Unknown lens filter '${o.filterId}'")
                out.filterT = match.transmittance.copyOf()
                var wsum = 0.0; var tsum = 0.0
                for (k in 0 until N_BANDS) {
                    val w = base.refSpec[k] * data.ybar[k]
                    wsum += w
                    tsum += w * match.transmittance[k]
                }
                out.filterGain = 1.0 / maxOf(if (wsum > 0.0) tsum / wsum else 1.0, 1e-6)
            }
            if (abs(o.push) > 1e-4f) {
                val cond = base.conditions.firstOrNull { abs(it.stops - o.push) <= 1e-3 }
                if (cond == null || (base.donor != null && cond.donorCurve == null)) {
                    throw IllegalArgumentException("${base.id} has no push/pull at ${o.push} stops")
                }
                out.curves = cond.curves.map { it.copy() }
                if (out.donor != null && cond.donorCurve != null) out.donor.curve = cond.donorCurve.copy()
                if (out.reversal) {
                    val shiftStops = o.push * LOG10_2
                    for (c in out.curves) c.shift(shiftStops, 0.0)
                    out.donor?.curve?.shift(shiftStops, 0.0)
                }
            }
            if (o.expiredYears > 0f) {
                val weights = doubleArrayOf(0.7, 1.0, 1.3)
                val decades = o.expiredYears / 10.0
                var fogTotal = 0.0
                for (l in 0..2) {
                    val lost = decades * weights[l]
                    val fog = 0.08 * lost
                    fogTotal += fog
                    out.curves[l].shift(lost * LOG10_2, fog)
                    val md = out.minDensity
                    if (md != null) {
                        for (k in 0 until N_BANDS) md[k] += fog * base.dye[l * N_BANDS + k]
                    }
                }
                out.grain.strength *= 1.0 + fogTotal / 3.0
                out.grain.fog += fogTotal / 3.0
            }
            val rec = out.reciprocity
            if (rec != null && o.shutterSeconds > 0f && o.shutterSeconds > rec.threshold && rec.rate > 0.0) {
                val covered = minOf(
                    o.shutterSeconds.toDouble(),
                    if (rec.through > 0.0) rec.through else o.shutterSeconds.toDouble(),
                )
                val decades = log10(covered / rec.threshold)
                val fallback = doubleArrayOf(1.2, 0.8, 1.0)
                for (l in 0..2) {
                    val w = rec.weights?.get(l) ?: (if (out.monochrome) 1.0 else fallback[l])
                    val lost = rec.rate * decades * w * LOG10_2
                    val c = out.curves[l]
                    c.toe += lost; c.sh += lost
                    if (c.sampled) for (i in c.x.indices) c.x[i] += lost
                }
            }
            return out
        }

        private fun displayMatrix(data: FotuData, ill: DoubleArray): DoubleArray {
            val wxyz = DoubleArray(N_BANDS * 3)
            var wx = 0.0; var wy = 0.0; var wz = 0.0
            for (k in 0 until N_BANDS) {
                val x = ill[k] * data.xbar[k]
                val y = ill[k] * data.ybar[k]
                val z = ill[k] * data.zbar[k]
                wxyz[k * 3] = x; wxyz[k * 3 + 1] = y; wxyz[k * 3 + 2] = z
                wx += x; wy += y; wz += z
            }
            val safeWy = maxOf(wy, 1e-12)
            val w0 = wx / safeWy; val w1 = 1.0; val w2 = wz / safeWy
            var dx = 0.0; var dy = 0.0; var dz = 0.0
            for (k in 0 until N_BANDS) {
                dx += data.d65[k] * data.xbar[k]
                dy += data.d65[k] * data.ybar[k]
                dz += data.d65[k] * data.zbar[k]
            }
            val safeDy = maxOf(dy, 1e-12)
            val dw0 = dx / safeDy; val dw1 = 1.0; val dw2 = dz / safeDy
            val src = DoubleArray(3); val dst = DoubleArray(3)
            mulVec(BRADFORD, w0, w1, w2, src)
            mulVec(BRADFORD, dw0, dw1, dw2, dst)
            val scaled = DoubleArray(9) { i -> BRADFORD[i] * (dst[i / 3] / maxOf(src[i / 3], 1e-12)) }
            val cat = matMul3(BRADFORD_INV, scaled)
            val chain = matMul3(XYZ_TO_P3, cat)
            val p3W = DoubleArray(3)
            mulVec(XYZ_TO_P3, dw0, dw1, dw2, p3W)
            val m = DoubleArray(9) { i -> chain[i] / p3W[i / 3] }
            val out = DoubleArray(N_BANDS * 3)
            for (k in 0 until N_BANDS) {
                val x = wxyz[k * 3]; val y = wxyz[k * 3 + 1]; val z = wxyz[k * 3 + 2]
                out[k * 3] = (m[0] * x + m[1] * y + m[2] * z) / safeWy
                out[k * 3 + 1] = (m[3] * x + m[4] * y + m[5] * z) / safeWy
                out[k * 3 + 2] = (m[6] * x + m[7] * y + m[8] * z) / safeWy
            }
            return out
        }

        private fun filmOffset(s: FotuStock): DoubleArray? {
            val md = s.minDensity ?: return null
            val m0 = s.curves[0].dMin; val m1 = s.curves[1].dMin; val m2 = s.curves[2].dMin
            return DoubleArray(N_BANDS) { k ->
                md[k] - (m0 * s.dye[k] + m1 * s.dye[N_BANDS + k] + m2 * s.dye[2 * N_BANDS + k])
            }
        }

        private fun detailHold(at: Double, mid: Double, black: Double, knee: Double, white: Double, shadows: Double, highlights: Double): Double {
            var hold = 0.0
            val span = black - mid
            if (shadows > 0.0 && span > 0.05) {
                val u = (at - mid) / span
                val t1 = (u / 0.7).coerceIn(0.0, 1.0)
                val t2 = ((u - 0.75) / 0.25).coerceIn(0.0, 1.0)
                val shape = (t1 * t1 * (3.0 - 2.0 * t1)) * (1.0 - t2 * t2 * (3.0 - 2.0 * t2))
                hold += shadows * 0.22 * span * shape
            }
            val room = knee - white
            if (highlights > 0.0 && room > 0.05) {
                val past = maxOf(knee - at, 0.0)
                hold -= highlights * (past * past) / (past + room)
            }
            return hold
        }

        private fun statusAUnmix(sa: DoubleArray, dyes: DoubleArray, target: DoubleArray, amounts: DoubleArray, t81: DoubleArray, dens: DoubleArray) {
            amounts[0] = 0.0; amounts[1] = 0.0; amounts[2] = 0.0
            val jac = DoubleArray(9) // [c * 3 + j]
            fun measure(a0: Double, a1: Double, a2: Double) {
                dens[0] = 0.0; dens[1] = 0.0; dens[2] = 0.0
                var s0 = 0.0; var s1 = 0.0; var s2 = 0.0
                var m00 = 0.0; var m01 = 0.0; var m02 = 0.0
                var m10 = 0.0; var m11 = 0.0; var m12 = 0.0
                var m20 = 0.0; var m21 = 0.0; var m22 = 0.0
                for (k in 0 until N_BANDS) {
                    val d0 = dyes[k]; val d1 = dyes[N_BANDS + k]; val d2 = dyes[2 * N_BANDS + k]
                    val t = exp(-(a0 * d0 + a1 * d1 + a2 * d2) * LN10)
                    t81[k] = t
                    val sa0 = sa[k]; val sa1 = sa[N_BANDS + k]; val sa2 = sa[2 * N_BANDS + k]
                    val tsa0 = t * sa0; val tsa1 = t * sa1; val tsa2 = t * sa2
                    s0 += tsa0; s1 += tsa1; s2 += tsa2
                    m00 += tsa0 * d0; m01 += tsa0 * d1; m02 += tsa0 * d2
                    m10 += tsa1 * d0; m11 += tsa1 * d1; m12 += tsa1 * d2
                    m20 += tsa2 * d0; m21 += tsa2 * d1; m22 += tsa2 * d2
                }
                s0 = maxOf(s0, 1e-20); s1 = maxOf(s1, 1e-20); s2 = maxOf(s2, 1e-20)
                dens[0] = -log10(s0); dens[1] = -log10(s1); dens[2] = -log10(s2)
                jac[0] = m00 / s0; jac[1] = m01 / s0; jac[2] = m02 / s0
                jac[3] = m10 / s1; jac[4] = m11 / s1; jac[5] = m12 / s1
                jac[6] = m20 / s2; jac[7] = m21 / s2; jac[8] = m22 / s2
            }

            val reg = 1e-7
            val best = DoubleArray(3)
            val cand = DoubleArray(3)
            val normal = DoubleArray(9)
            val b = DoubleArray(3)
            val rhs = DoubleArray(3)
            repeat(24) {
                measure(amounts[0], amounts[1], amounts[2])
                val r0 = dens[0] - target[0]; val r1 = dens[1] - target[1]; val r2 = dens[2] - target[2]
                if (maxOf(abs(r0), maxOf(abs(r1), abs(r2))) < 1e-6) return
                b[0] = jac[0] * amounts[0] + jac[1] * amounts[1] + jac[2] * amounts[2] - r0
                b[1] = jac[3] * amounts[0] + jac[4] * amounts[1] + jac[5] * amounts[2] - r1
                b[2] = jac[6] * amounts[0] + jac[7] * amounts[1] + jac[8] * amounts[2] - r2
                for (i in 0..2) {
                    var ri = 0.0
                    for (c in 0..2) ri += jac[c * 3 + i] * b[c]
                    rhs[i] = reg * amounts[i] + ri
                    for (j in 0..2) {
                        var sum = 0.0
                        for (c in 0..2) sum += jac[c * 3 + i] * jac[c * 3 + j]
                        if (i == j) sum += reg
                        normal[i * 3 + j] = sum
                    }
                }
                best[0] = 0.0; best[1] = 0.0; best[2] = 0.0
                var bestErr = b[0] * b[0] + b[1] * b[1] + b[2] * b[2] +
                    reg * (amounts[0] * amounts[0] + amounts[1] * amounts[1] + amounts[2] * amounts[2])

                for (mask in 1..7) {
                    cand[0] = 0.0; cand[1] = 0.0; cand[2] = 0.0
                    val ok = when (mask) {
                        1 -> solve1(normal[0], rhs[0], cand, 0)
                        2 -> solve1(normal[4], rhs[1], cand, 1)
                        4 -> solve1(normal[8], rhs[2], cand, 2)
                        3 -> solve2(normal[0], normal[1], normal[3], normal[4], rhs[0], rhs[1], cand, 0, 1)
                        5 -> solve2(normal[0], normal[2], normal[6], normal[8], rhs[0], rhs[2], cand, 0, 2)
                        6 -> solve2(normal[4], normal[5], normal[7], normal[8], rhs[1], rhs[2], cand, 1, 2)
                        else -> solve3(normal, rhs, cand)
                    }
                    if (!ok) continue
                    val p0 = jac[0] * cand[0] + jac[1] * cand[1] + jac[2] * cand[2] - b[0]
                    val p1 = jac[3] * cand[0] + jac[4] * cand[1] + jac[5] * cand[2] - b[1]
                    val p2 = jac[6] * cand[0] + jac[7] * cand[1] + jac[8] * cand[2] - b[2]
                    val d0 = cand[0] - amounts[0]; val d1 = cand[1] - amounts[1]; val d2 = cand[2] - amounts[2]
                    val score = p0 * p0 + p1 * p1 + p2 * p2 + reg * (d0 * d0 + d1 * d1 + d2 * d2)
                    if (score < bestErr) {
                        bestErr = score
                        best[0] = cand[0]; best[1] = cand[1]; best[2] = cand[2]
                    }
                }
                val st0 = best[0] - amounts[0]; val st1 = best[1] - amounts[1]; val st2 = best[2] - amounts[2]
                if (maxOf(abs(st0), maxOf(abs(st1), abs(st2))) < 2e-7) return
                val err0 = r0 * r0 + r1 * r1 + r2 * r2
                var sc = 1.0
                var accepted = false
                for (step in 0 until 12) {
                    val ca0 = amounts[0] + sc * st0; val ca1 = amounts[1] + sc * st1; val ca2 = amounts[2] + sc * st2
                    measure(ca0, ca1, ca2)
                    val e0 = dens[0] - target[0]; val e1 = dens[1] - target[1]; val e2 = dens[2] - target[2]
                    if (e0 * e0 + e1 * e1 + e2 * e2 < err0) {
                        amounts[0] = ca0; amounts[1] = ca1; amounts[2] = ca2
                        accepted = true
                        break
                    }
                    sc *= 0.5
                }
                if (!accepted) return
            }
        }

        private fun solve1(a: Double, b: Double, out: DoubleArray, i0: Int): Boolean {
            if (abs(a) < 1e-18) return false
            val v = b / a
            if (v < 0.0) return false
            out[i0] = v
            return true
        }

        private fun solve2(a00: Double, a01: Double, a10: Double, a11: Double, b0: Double, b1: Double, out: DoubleArray, i0: Int, i1: Int): Boolean {
            val det = a00 * a11 - a01 * a10
            if (abs(det) < 1e-18) return false
            val v0 = (b0 * a11 - a01 * b1) / det
            val v1 = (a00 * b1 - b0 * a10) / det
            if (v0 < 0.0 || v1 < 0.0) return false
            out[i0] = v0; out[i1] = v1
            return true
        }

        private fun solve3(a: DoubleArray, b: DoubleArray, out: DoubleArray): Boolean {
            val d = a[0] * (a[4] * a[8] - a[5] * a[7]) -
                a[1] * (a[3] * a[8] - a[5] * a[6]) +
                a[2] * (a[3] * a[7] - a[4] * a[6])
            if (abs(d) < 1e-18) return false
            val v0 = (b[0] * (a[4] * a[8] - a[5] * a[7]) - a[1] * (b[1] * a[8] - a[5] * b[2]) + a[2] * (b[1] * a[7] - a[4] * b[2])) / d
            val v1 = (a[0] * (b[1] * a[8] - a[5] * b[2]) - b[0] * (a[3] * a[8] - a[5] * a[6]) + a[2] * (a[3] * b[2] - b[1] * a[6])) / d
            val v2 = (a[0] * (a[4] * b[2] - b[1] * a[7]) - a[1] * (a[3] * b[2] - b[1] * a[6]) + b[0] * (a[3] * a[7] - a[4] * a[6])) / d
            if (v0 < 0.0 || v1 < 0.0 || v2 < 0.0) return false
            out[0] = v0; out[1] = v1; out[2] = v2
            return true
        }

        private fun solveLinear4(aIn: DoubleArray, bIn: DoubleArray): DoubleArray? {
            val a = DoubleArray(16) { aIn[it] }
            val b = DoubleArray(4) { bIn[it] }
            for (p in 0..3) {
                var piv = p
                var mx = abs(a[p * 4 + p])
                for (r in p + 1..3) if (abs(a[r * 4 + p]) > mx) { mx = abs(a[r * 4 + p]); piv = r }
                if (mx < 1e-14) return null
                if (piv != p) {
                    for (c in p..3) { val t = a[p * 4 + c]; a[p * 4 + c] = a[piv * 4 + c]; a[piv * 4 + c] = t }
                    val t = b[p]; b[p] = b[piv]; b[piv] = t
                }
                val diag = a[p * 4 + p]
                for (r in p + 1..3) {
                    val f = a[r * 4 + p] / diag
                    for (c in p..3) a[r * 4 + c] -= f * a[p * 4 + c]
                    b[r] -= f * b[p]
                }
            }
            val x = DoubleArray(4)
            for (r in 3 downTo 0) {
                var s = b[r]
                for (c in r + 1..3) s -= a[r * 4 + c] * x[c]
                x[r] = s / a[r * 4 + r]
            }
            return x
        }

        private fun softplus(z: Double): Double = if (z > 30.0) z else ln(1.0 + exp(z))

        private fun mulVec(m: DoubleArray, x: Double, y: Double, z: Double, out: DoubleArray) {
            out[0] = m[0] * x + m[1] * y + m[2] * z
            out[1] = m[3] * x + m[4] * y + m[5] * z
            out[2] = m[6] * x + m[7] * y + m[8] * z
        }

        private fun matMul3(a: DoubleArray, b: DoubleArray): DoubleArray = DoubleArray(9) { idx ->
            val r = idx / 3; val c = idx % 3
            a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
        }

        private fun inv3(m: DoubleArray): DoubleArray {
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
}
