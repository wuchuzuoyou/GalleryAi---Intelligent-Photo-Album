package com.galleryai.film

import com.galleryai.dcp.DcpProfile
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow

/** Decoded Hasselblad X2D II 100C HNCS assets (`assets/film/anycam/hasselblad_x2d.bin`). */
internal class X2dLook private constructor(
    val gw: Int,
    val gh: Int,
    val cbStart: Float,
    val crStart: Float,
    val divFactor: Float,
    val matMax: Float,
    val tblMax: Float,
    val phocusCamToXyz: FloatArray,
    val matrices: List<Pair<Float, FloatArray>>,
    val tables: List<Pair<Float, FloatArray>>,
    val reproTables: List<Pair<Float, FloatArray>>,
    val hdrStd: FloatArray,
    val hdrOld: FloatArray,
    val hdrRep: FloatArray,
    val lightenGrad: FloatArray,
    val kStd: Float,
    val kOld: Float,
    val kRep: Float,
) {
    companion object {
        const val ASSET = "film/anycam/hasselblad_x2d.bin"
        const val ADOBE_DCP_ASSET = "film/anycam/hasselblad_x2d_adobe.dcp"

        private const val HLG_A = 0.17883277
        private const val HLG_B = 0.28466892
        private const val HLG_C = 0.55991073
        internal const val HDR_MAX_GAIN = 10000.0 / 203.0
        internal const val GAMMA_HASS = 563.0 / 256.0
        internal val HDR_RGB_LIMIT = HDR_MAX_GAIN.pow(1.0 / GAMMA_HASS)
        internal val GREY_SCENE = 0.18 * ((exp((0.75 - HLG_C) / HLG_A) + HLG_B) / 12.0)

        fun decode(bytes: ByteArray): X2dLook {
            require(bytes.size >= 64 && bytes.copyOf(8).toString(Charsets.US_ASCII) == "X2DHNCS1") {
                "Invalid X2D HNCS asset magic"
            }
            val hdr = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            hdr.position(8)
            val ver = hdr.int
            val gw = hdr.int
            val gh = hdr.int
            val cbS = hdr.float
            val crS = hdr.float
            val divF = hdr.float
            val matMax = hdr.float
            val tblMax = hdr.float
            val kStd = hdr.float
            val kOld = hdr.float
            val kRep = hdr.float
            val rawLen = hdr.int
            val zLen = hdr.int
            require(ver == 1 && 60 + zLen == bytes.size) { "Corrupt X2D HNCS header ($ver, $zLen)" }

            val raw = inflate(bytes, 60, zLen, rawLen)
            val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            fun floats(n: Int) = FloatArray(n) { buf.float }

            val camToXyz = floats(9)
            val nMat = buf.int
            val matrices = List(nMat) {
                val t = buf.float
                t to floats(9)
            }
            val nTbl = buf.int
            val tblLen = gw * gh * 2
            val tables = List(nTbl) {
                val t = buf.float
                t to floats(tblLen)
            }
            val nRep = buf.int
            val reproTables = List(nRep) {
                val t = buf.float
                t to floats(tblLen)
            }
            fun u16Curve(): DoubleArray = DoubleArray(65536) { (buf.short.toInt() and 0xFFFF) / 65535.0 }
            val filmStd = u16Curve()
            val filmOld = u16Curve()
            val filmRep = u16Curve()
            val lightenGrad = FloatArray(65536) { (buf.short.toInt() and 0xFFFF) / 65535f }
            require(!buf.hasRemaining()) { "Trailing bytes in X2D HNCS payload" }

            return X2dLook(
                gw = gw, gh = gh, cbStart = cbS, crStart = crS, divFactor = divF,
                matMax = matMax, tblMax = tblMax, phocusCamToXyz = camToXyz,
                matrices = matrices, tables = tables, reproTables = reproTables,
                hdrStd = buildHdrFilmCurve(filmStd, compandingGamma = false, isRepro = false),
                hdrOld = buildHdrFilmCurve(filmOld, compandingGamma = true, isRepro = false),
                hdrRep = buildHdrFilmCurve(filmRep, compandingGamma = false, isRepro = true),
                lightenGrad = lightenGrad,
                kStd = kStd, kOld = kOld, kRep = kRep,
            )
        }

        private fun inflate(src: ByteArray, offset: Int, length: Int, expected: Int): ByteArray {
            val inf = Inflater()
            try {
                inf.setInput(src, offset, length)
                val out = ByteArrayOutputStream(expected)
                val tmp = ByteArray(16384)
                while (!inf.finished()) {
                    val count = inf.inflate(tmp)
                    if (count == 0 && inf.needsInput()) break
                    out.write(tmp, 0, count)
                }
                val res = out.toByteArray()
                require(res.size == expected) { "Corrupt X2D zlib length ${res.size} != $expected" }
                return res
            } finally {
                inf.end()
            }
        }

        private fun invLstar(t: Double): Double =
            if (t <= 0.08) t * (2700.0 / 24389.0) else ((t + 0.16) / 1.16).pow(3.0)

        private fun buildHdrFilmCurve(film: DoubleArray, compandingGamma: Boolean, isRepro: Boolean): FloatArray {
            if (isRepro) return FloatArray(65536) { it / 65535f }
            val baseLin = DoubleArray(65536) { i ->
                val v = film[i].coerceAtLeast(0.0)
                if (compandingGamma) v.pow(GAMMA_HASS) else invLstar(v)
            }
            val n = 65535.0
            val xStop = n / kotlin.math.sqrt(2.0)
            val curve = DoubleArray(65536)
            var joinI = 0
            var mJoin = 1.0
            var bJoin = 0.0
            for (i in 0 until 65536) {
                val pos = i * HDR_MAX_GAIN
                if (pos >= 65535.0) break
                val lo = pos.toInt()
                val hi = minOf(lo + 1, 65535)
                val f = pos - lo
                curve[i] = baseLin[lo] * (1.0 - f) + baseLin[hi] * f
                joinI = i
                if (pos >= 20000.0 && lo >= 20) {
                    val r8 = lo - 20
                    val m = (baseLin[lo] - baseLin[r8]) / 20.0
                    val b = baseLin[r8] - m * r8
                    if (m * xStop + b < 1.0) {
                        mJoin = m
                        bJoin = b
                        break
                    }
                }
            }
            for (i in (joinI + 1) until 65536) {
                curve[i] = mJoin * (i * HDR_MAX_GAIN) + bJoin
            }
            val x1 = maxOf(10, joinI)
            val y1 = curve[x1]
            val m1 = (curve[x1 + 10] - curve[x1 - 10]) / 20.0
            val x2 = n / HDR_MAX_GAIN
            if (x2 > x1 + 2) {
                val dx = x2 - x1
                val yt = kotlin.math.sqrt(2.0)
                val a = (yt - y1 - m1 * dx) / (dx * dx)
                val b = m1 - 2.0 * a * x1
                val c = y1 - a * x1 * x1 - b * x1
                val mEnd = 2.0 * a * x2 + b
                for (i in x1 until 65536) {
                    val idx = i.toDouble()
                    curve[i] = if (idx <= x2) a * idx * idx + b * idx + c else yt + mEnd * (idx - x2)
                }
            }
            return FloatArray(65536) { (curve[it] / HDR_MAX_GAIN).toFloat() }
        }
    }
}

/**
 * Hasselblad X2D II 100C / Phocus HNCS engine (`anycam/engines/x2d.py`, SDR sRGB branch).
 * Each [Worker] holds pixel scratch buffers and must stay bound to one thread.
 */
internal class X2dEngine private constructor(
    private val mapping: LeicaM240Look.AdobeMapping,
    private val cm1: FloatArray,
    private val cm2: FloatArray,
    private val source: DcpProfile,
    private val whiteScene: FloatArray,
    private val postMatrix: FloatArray,
    private val colorTable: FloatArray,
    private val gw: Int,
    private val gh: Int,
    private val cbStart: Float,
    private val crStart: Float,
    private val divFactor: Float,
    private val hdrFilm: FloatArray,
    private val lightenGrad: FloatArray?,
    private val satScale: Float,
    private val contrast: Float,
    private val gamma: Float,
    private val useHs: Boolean,
) {
    private val nAdobeScene: FloatArray = LeicaDcpBridge.neutralOfWhite(
        whiteScene, cm1, cm2, mapping.illuminant1Kelvin, mapping.illuminant2Kelvin,
    )

    fun newWorker(): Worker = Worker(
        LeicaDcpBridge.create(source, mapping, whiteScene, targetScale = nAdobeScene),
    )

    inner class Worker(private val bridge: LeicaDcpBridge) {
        private val raw3 = FloatArray(3)
        private val hass3 = FloatArray(3)
        private val ycc3 = FloatArray(3)
        private val hslA = FloatArray(3)
        private val hslB = FloatArray(3)
        private val p3 = FloatArray(3)
        private val srgb = FloatArray(3)

        /**
         * Renders [count] linear camera RGB pixels in `cam` into interleaved Display P3（sRGB 传递函数）floats `out`
         * (AnyCam `out_space = p3`)。[hdr] 非 null 时同时写出 HDR 支路的 P3 线性值
         * （`display = hdr` 的色域回拉，峰值 `HNCS_HDR_PEAK`，SDR 白 = 1），供 Ultra HDR 增益图用。
         */
        fun render(cam: FloatArray, count: Int, sceneExposure: Float, out: FloatArray, hdr: FloatArray? = null) {
            bridge.toCameraCodes(cam, count, sceneExposure, 1f, clampOutput = true)
            val hdrMaxGain = X2dLook.HDR_MAX_GAIN.toFloat()
            val hdrLimit = X2dLook.HDR_RGB_LIMIT.toFloat()
            val invGamma = 1f / gamma
            for (i in 0 until count * 3 step 3) {
                FilmMath.mul(postMatrix, cam[i], cam[i + 1], cam[i + 2], raw3)
                colorMap(raw3, hdrMaxGain, hass3)

                var r = eval1d(hdrFilm, hass3[0] / hdrMaxGain)
                var g = eval1d(hdrFilm, hass3[1] / hdrMaxGain)
                var b = eval1d(hdrFilm, hass3[2] / hdrMaxGain)

                var pr = (fwdLstar(r * hdrMaxGain) / hdrLimit).coerceIn(0f, 1f)
                var pg = (fwdLstar(g * hdrMaxGain) / hdrLimit).coerceIn(0f, 1f)
                var pb = (fwdLstar(b * hdrMaxGain) / hdrLimit).coerceIn(0f, 1f)

                val grad = lightenGrad
                if (grad != null || gamma != 1f || contrast != 0f) {
                    val x0 = (pr * hdrLimit).coerceIn(0f, hdrLimit)
                    val x1 = (pg * hdrLimit).coerceIn(0f, hdrLimit)
                    val x2 = (pb * hdrLimit).coerceIn(0f, hdrLimit)
                    val y0: Float
                    val y1: Float
                    val y2: Float
                    if (grad != null) {
                        y0 = if (x0 <= 1f) eval1d(grad, x0) else x0
                        y1 = if (x1 <= 1f) eval1d(grad, x1) else x1
                        y2 = if (x2 <= 1f) eval1d(grad, x2) else x2
                    } else {
                        val g0 = FilmMath.pow(x0.coerceAtLeast(0f), invGamma)
                        val g1 = FilmMath.pow(x1.coerceAtLeast(0f), invGamma)
                        val g2 = FilmMath.pow(x2.coerceAtLeast(0f), invGamma)
                        y0 = g0 + 0.5f * contrast * contrastS6(g0)
                        y1 = g1 + 0.5f * contrast * contrastS6(g1)
                        y2 = g2 + 0.5f * contrast * contrastS6(g2)
                    }
                    rgb2hsl(pr, pg, pb, hslA)
                    rgb2hsl((y0 / hdrLimit).coerceIn(0f, 1f), (y1 / hdrLimit).coerceIn(0f, 1f), (y2 / hdrLimit).coerceIn(0f, 1f), hslB)
                    hsl2rgb(hslA[0], hslB[1], hslB[2], raw3)
                    pr = raw3[0]; pg = raw3[1]; pb = raw3[2]
                }

                if (satScale != 1f) {
                    rgb2hsl(pr, pg, pb, hslA)
                    hsl2rgb(hslA[0], (hslA[1] * satScale).coerceIn(0f, 1f), hslA[2], raw3)
                    pr = raw3[0]; pg = raw3[1]; pb = raw3[2]
                }

                r = invLstar(pr * hdrLimit) / hdrMaxGain
                g = invLstar(pg * hdrLimit) / hdrMaxGain
                b = invLstar(pb * hdrLimit) / hdrMaxGain

                if (useHs) {
                    applyHs(r, g, b, raw3)
                    r = raw3[0]; g = raw3[1]; b = raw3[2]
                }

                FilmMath.mul(HASS_TO_P3, r * hdrMaxGain, g * hdrMaxGain, b * hdrMaxGain, p3)
                if (hdr != null) {
                    srgb[0] = p3[0]; srgb[1] = p3[1]; srgb[2] = p3[2]
                    pullP3Gamut(srgb, HNCS_HDR_PEAK)
                    hdr[i] = srgb[0]; hdr[i + 1] = srgb[1]; hdr[i + 2] = srgb[2]
                }
                val y = P3_LUMA[0] * p3[0] + P3_LUMA[1] * p3[1] + P3_LUMA[2] * p3[2]
                val mn = minOf(p3[0], minOf(p3[1], p3[2]))
                val negScale = if (mn < 0f) y / (y - mn).coerceAtLeast(1e-12f) else 1f
                val nr = y + (p3[0] - y) * negScale
                val ng = y + (p3[1] - y) * negScale
                val nb = y + (p3[2] - y) * negScale

                val u = (y - 0.35f).coerceAtLeast(0f)
                val room = 1f - 0.35f
                val y2 = if (y <= 0.35f) y.coerceAtLeast(0f) else 0.35f + room * (u / (u + room))
                if (y > 0f) {
                    val ys = y2 / y.coerceAtLeast(1e-12f)
                    p3[0] = nr * ys
                    p3[1] = ng * ys
                    p3[2] = nb * ys
                } else {
                    p3[0] = 0f; p3[1] = 0f; p3[2] = 0f
                }
                pullP3Gamut(p3, 1f)
                out[i] = FilmMath.srgbEncode(p3[0])
                out[i + 1] = FilmMath.srgbEncode(p3[1])
                out[i + 2] = FilmMath.srgbEncode(p3[2])
            }
        }

        private fun colorMap(hass: FloatArray, hdrMaxGain: Float, out: FloatArray) {
            val r = hass[0].coerceIn(0f, hdrMaxGain)
            val g = hass[1].coerceIn(0f, hdrMaxGain)
            val b = hass[2].coerceIn(0f, hdrMaxGain)
            FilmMath.mul(RGB_TO_YCC, r, g, b, ycc3)
            val y = ycc3[0]
            if (y <= 1e-6f) {
                out[0] = r; out[1] = g; out[2] = b
                return
            }
            val px = (divFactor * ycc3[1] / y - cbStart).coerceIn(0f, (gw - 1).toFloat())
            val py = (divFactor * ycc3[2] / y - crStart).coerceIn(0f, (gh - 1).toFloat())
            val x0 = px.toInt().coerceIn(0, gw - 2)
            val y0 = py.toInt().coerceIn(0, gh - 2)
            val fx = px - x0
            val fy = py - y0
            val i00 = (y0 * gw + x0) * 2
            val i10 = i00 + 2
            val i01 = i00 + gw * 2
            val i11 = i01 + 2
            val mCb = ((colorTable[i00] * (1f - fx) + colorTable[i10] * fx) * (1f - fy) +
                (colorTable[i01] * (1f - fx) + colorTable[i11] * fx) * fy)
            val mCr = ((colorTable[i00 + 1] * (1f - fx) + colorTable[i10 + 1] * fx) * (1f - fy) +
                (colorTable[i01 + 1] * (1f - fx) + colorTable[i11 + 1] * fx) * fy)

            val mean = (r + g + b) / 3f
            val sat = if (mean > 1e-12f) {
                maxOf(abs(r - mean), maxOf(abs(g - mean), abs(b - mean))) / mean.coerceAtLeast(1e-12f)
            } else 0f
            val grayW = if (sat < CC_GRAY_HIGH) (sat - CC_GRAY_LOW) / (CC_GRAY_HIGH - CC_GRAY_LOW) else 1f
            val tDark = (1f - y / CC_DARK_LUMA_LIMIT).coerceAtLeast(0f)
            val darkW = 1f - CC_DARK_DROP * tDark * tDark
            val w = minOf(grayW, darkW).coerceAtLeast(0f)
            val scale = y * w / divFactor
            FilmMath.mul(YCC_TO_RGB, y, mCb * scale, mCr * scale, out)
            out[0] = out[0].coerceIn(0f, hdrMaxGain)
            out[1] = out[1].coerceIn(0f, hdrMaxGain)
            out[2] = out[2].coerceIn(0f, hdrMaxGain)
        }

        private fun eval1d(tbl: FloatArray, x: Float): Float {
            val n = tbl.size
            val p = x.coerceIn(0f, 1f) * (n - 1)
            val i0 = p.toInt().coerceIn(0, n - 2)
            val f = p - i0
            return tbl[i0] * (1f - f) + tbl[i0 + 1] * f
        }

        private fun fwdLstar(x: Float): Float =
            if (x <= 216f / 24389f) x * (24389f / 2700f)
            else 1.16f * FilmMath.pow(x.coerceAtLeast(1e-12f), 1f / 3f) - 0.16f

        private fun invLstar(t: Float): Float {
            if (t <= 0.08f) return t * (2700f / 24389f)
            val u = (t + 0.16f) / 1.16f
            return u * u * u
        }

        private fun contrastS6(x: Float): Float = when {
            x < 0.5f -> 2f * x * x - x
            x < 0.9267767f -> 3f * x - 2f * x * x - 1f
            x < 1.103553f -> 2f * x * x - 4.4142137f * x + 2.43566f
            else -> 0f
        }

        private fun applyHs(rIn: Float, gIn: Float, bIn: Float, out: FloatArray) {
            val r = rIn.coerceIn(0f, 1f)
            val g = gIn.coerceIn(0f, 1f)
            val b = bIn.coerceIn(0f, 1f)
            fun curve(x: Float): Float {
                if (x < HS_X1) return x
                if (x < HS_X2) return (HS_P_A * x + HS_P_B) * x + HS_P_C
                return ((HS_PH_A * x + HS_PH_B) * x + HS_PH_C).coerceIn(0f, 1f)
            }
            rgb2hsl(r, g, b, hslA)
            rgb2hsl(curve(r), curve(g), curve(b), hslB)
            val a = hslB[1] - hslA[1]
            val base = hslA[1] - 0.5f * a * HS_ASF
            val sNew = (a * HS_SAT_B + base).coerceIn(0f, 1f)
            val lNew = (1f - HS_SB) * hslA[2] + HS_SB * hslB[2]
            hsl2rgb(hslA[0], sNew, lNew, out)
        }

        /** `_pull_p3_gamut_t`：按 P3 亮度保色相，把负值与超过 [maxVal] 的通道压回。 */
        private fun pullP3Gamut(rgb: FloatArray, maxVal: Float) {
            val y = P3_LUMA[0] * rgb[0] + P3_LUMA[1] * rgb[1] + P3_LUMA[2] * rgb[2]
            if (y <= 0f) { rgb[0] = 0f; rgb[1] = 0f; rgb[2] = 0f; return }
            if (y >= maxVal) { rgb[0] = maxVal; rgb[1] = maxVal; rgb[2] = maxVal; return }
            val mn = minOf(rgb[0], minOf(rgb[1], rgb[2]))
            val negScale = if (mn < 0f) y / (y - mn).coerceAtLeast(1e-12f) else 1f
            val rr = y + (rgb[0] - y) * negScale
            val gg = y + (rgb[1] - y) * negScale
            val bb = y + (rgb[2] - y) * negScale
            val mx = maxOf(rr, maxOf(gg, bb))
            val hiScale = if (mx > maxVal) (maxVal - y).coerceAtLeast(0f) / (mx - y).coerceAtLeast(1e-12f) else 1f
            rgb[0] = (y + (rr - y) * hiScale).coerceIn(0f, maxVal)
            rgb[1] = (y + (gg - y) * hiScale).coerceIn(0f, maxVal)
            rgb[2] = (y + (bb - y) * hiScale).coerceIn(0f, maxVal)
        }
    }

    companion object {
        private const val CC_GRAY_LOW = 0.005f
        private const val CC_GRAY_HIGH = 0.07f
        private const val CC_DARK_DROP = 0.123f
        private const val CC_DARK_LUMA_LIMIT = 15500f / 65535f

        private const val HS_X1 = 0.008346685f
        private const val HS_X2 = 0.0203f
        private val HS_P_A: Float
        private val HS_P_B: Float
        private val HS_P_C: Float
        private val HS_PH_A: Float
        private val HS_PH_B: Float
        private val HS_PH_C: Float
        private val HS_SB: Float
        private val HS_ASF: Float
        private const val HS_SAT_B = 0.5f

        init {
            val x1 = 0.0083466849774929425
            val x2 = 0.0203
            val y2 = 2.0.pow(0.6) * x2
            val pa = (y2 - x1 - 0.01195331502250706) / 0.00014288174002729295
            val pb = 1.0 - 2.0 * pa * x1
            val pc = x1 - pa * x1 * x1 - pb * x1
            val c0 = 0.020284740745262004
            val xmm4 = pa * c0 * c0 + pb * c0 + pc
            val la = (y2 - xmm4) / 1.5259254737998162e-05
            val pha = ((1.0 - y2) - 0.9797 * la) / 0.95981209
            val phb = la - 2.0 * pha * x2
            val phc = y2 - pha * x2 * x2 - phb * x2
            val sb = 50.0 * (50.0 * 4.5e-5 + 0.01)
            HS_P_A = pa.toFloat(); HS_P_B = pb.toFloat(); HS_P_C = pc.toFloat()
            HS_PH_A = pha.toFloat(); HS_PH_B = phb.toFloat(); HS_PH_C = phc.toFloat()
            HS_SB = sb.toFloat(); HS_ASF = (1.0 - sb).toFloat()
        }


        private val XYZ_D50_TO_HASS = floatArrayOf(
            1.768049f, -0.490119f, -0.260191f,
            -0.805970f, 1.750069f, 0.032788f,
            0.034066f, -0.093962f, 1.286342f,
        )
        private val RGB_TO_YCC = floatArrayOf(
            0.2989f, 0.5866f, 0.1145f,
            -0.2989f / (2f * (1f - 0.1145f)), -0.5866f / (2f * (1f - 0.1145f)), 0.5f,
            0.5f, -0.5866f / (2f * (1f - 0.2989f)), -0.1145f / (2f * (1f - 0.2989f)),
        )
        private val YCC_TO_RGB = FilmMath.inv3(RGB_TO_YCC)
        private val P3_TO_XYZ = floatArrayOf(
            0.48657095f, 0.26566770f, 0.19821729f,
            0.22897456f, 0.69173852f, 0.07928691f,
            0.00000000f, 0.04511338f, 1.04394437f,
        )
        private val P3_LUMA = floatArrayOf(P3_TO_XYZ[3], P3_TO_XYZ[4], P3_TO_XYZ[5])
        /** HNCS HDR 支路的峰值（AnyCam `HNCS_HDR_PEAK`）。 */
        private const val HNCS_HDR_PEAK = 10.23f
        private val HASS_TO_P3 = FilmMath.matMul(
            FilmMath.matMul(
                FilmMath.inv3(P3_TO_XYZ),
                LeicaDcpBridge.adapt(LeicaDcpBridge.D50, floatArrayOf(0.95047f, 1f, 1.08883f)),
            ),
            FilmMath.inv3(XYZ_D50_TO_HASS),
        )

        private val ROB_TABLE = arrayOf(
            doubleArrayOf(0.0, 0.18006, 0.26352, -0.24341), doubleArrayOf(10.0, 0.18066, 0.26589, -0.25479),
            doubleArrayOf(20.0, 0.18133, 0.26846, -0.26876), doubleArrayOf(30.0, 0.18208, 0.27119, -0.28539),
            doubleArrayOf(40.0, 0.18293, 0.27407, -0.30470), doubleArrayOf(50.0, 0.18388, 0.27709, -0.32675),
            doubleArrayOf(60.0, 0.18494, 0.28021, -0.35156), doubleArrayOf(70.0, 0.18611, 0.28342, -0.37915),
            doubleArrayOf(80.0, 0.18740, 0.28668, -0.40955), doubleArrayOf(90.0, 0.18880, 0.28997, -0.44278),
            doubleArrayOf(100.0, 0.19032, 0.29326, -0.47888), doubleArrayOf(125.0, 0.19462, 0.30141, -0.58204),
            doubleArrayOf(150.0, 0.19962, 0.30921, -0.70471), doubleArrayOf(175.0, 0.20525, 0.31647, -0.84901),
            doubleArrayOf(200.0, 0.21142, 0.32312, -1.01820), doubleArrayOf(225.0, 0.21807, 0.32909, -1.21680),
            doubleArrayOf(250.0, 0.22511, 0.33439, -1.45120), doubleArrayOf(275.0, 0.23247, 0.33904, -1.72980),
            doubleArrayOf(300.0, 0.24010, 0.34308, -2.06370), doubleArrayOf(325.0, 0.24702, 0.34655, -2.46810),
            doubleArrayOf(350.0, 0.25591, 0.34951, -2.96410), doubleArrayOf(375.0, 0.26400, 0.35200, -3.58140),
            doubleArrayOf(400.0, 0.27218, 0.35407, -4.36330), doubleArrayOf(425.0, 0.28039, 0.35577, -5.37620),
            doubleArrayOf(450.0, 0.28863, 0.35714, -6.72620), doubleArrayOf(475.0, 0.29685, 0.35823, -8.59550),
            doubleArrayOf(500.0, 0.30505, 0.35907, -11.3240), doubleArrayOf(525.0, 0.31320, 0.35968, -15.6280),
            doubleArrayOf(550.0, 0.32129, 0.36011, -23.3250), doubleArrayOf(575.0, 0.32931, 0.36038, -40.7700),
            doubleArrayOf(600.0, 0.33724, 0.36051, -116.450),
        )

        private fun xyzToRobertsonCct(xyz: FloatArray): Float = xyzToTempTint(xyz).first.toFloat()

        /** `xyz_to_temp_tint_robertson`。 */
        internal fun xyzToTempTint(xyz: FloatArray): Pair<Double, Double> {
            val den = (xyz[0] + 15.0 * xyz[1] + 3.0 * xyz[2]).coerceAtLeast(1e-12)
            val u = 4.0 * xyz[0] / den
            val v = 6.0 * xyz[1] / den
            val ds = DoubleArray(ROB_TABLE.size) { i ->
                val (_, ru, rv, sl) = ROB_TABLE[i]
                (-(u - ru) * sl + (v - rv)) / hypot(1.0, sl)
            }
            for (i in 0 until ROB_TABLE.size - 1) {
                if (ds[i] * ds[i + 1] <= 0.0) {
                    val f = abs(ds[i]) / (abs(ds[i]) + abs(ds[i + 1]) + 1e-18)
                    val mired = ROB_TABLE[i][0] * (1.0 - f) + ROB_TABLE[i + 1][0] * f
                    val temp = if (mired > 1e-9) 1e6 / mired else 50000.0
                    val s0 = ROB_TABLE[i][3]
                    val s1 = ROB_TABLE[i + 1][3]
                    var vx = (1.0 / hypot(1.0, s0)) * (1.0 - f) + (1.0 / hypot(1.0, s1)) * f
                    var vy = (s0 / hypot(1.0, s0)) * (1.0 - f) + (s1 / hypot(1.0, s1)) * f
                    val nrm = hypot(vx, vy)
                    vx /= nrm; vy /= nrm
                    val u0 = ROB_TABLE[i][1] * (1.0 - f) + ROB_TABLE[i + 1][1] * f
                    val v0 = ROB_TABLE[i][2] * (1.0 - f) + ROB_TABLE[i + 1][2] * f
                    return temp to ((u - u0) * vx + (v - v0) * vy)
                }
            }
            return 5500.0 to 0.0
        }

        /** `temp_tint_to_xyz_robertson`（Y = 1）。 */
        internal fun tempTintToXyz(temp: Double, tint: Double): FloatArray {
            val mired = (1e6 / maxOf(temp, 1667.0)).coerceIn(0.0, 600.0)
            var idx = 0
            for (i in 0 until ROB_TABLE.size - 1) if (mired >= ROB_TABLE[i][0]) idx = i
            val (m0, u0, v0, s0) = ROB_TABLE[idx]
            val (m1, u1, v1, s1) = ROB_TABLE[idx + 1]
            val w0 = (m1 - mired) / (m1 - m0)
            val w1 = 1.0 - w0
            val n0 = hypot(s0, 1.0)
            val n1 = hypot(s1, 1.0)
            val nu = w0 * (1.0 / n0) + w1 * (1.0 / n1)
            val nv = w0 * (s0 / n0) + w1 * (s1 / n1)
            val nn = hypot(nu, nv)
            val u = w0 * u0 + w1 * u1 + tint * (nu / nn)
            val v = w0 * v0 + w1 * v1 + tint * (nv / nn)
            val den = u - 4.0 * v + 2.0
            val x = 1.5 * u / den
            val y = v / den
            return floatArrayOf((x / y).toFloat(), 1f, ((1.0 - x - y) / y).toFloat())
        }

        private fun interpMatrix(anchors: List<Pair<Float, FloatArray>>, t: Float): FloatArray {
            if (t <= anchors.first().first) return anchors.first().second
            if (t >= anchors.last().first) return anchors.last().second
            for (i in 0 until anchors.size - 1) {
                val (t0, m0) = anchors[i]
                val (t1, m1) = anchors[i + 1]
                if (t0 <= t && t <= t1) {
                    val w = (t - t0) / (t1 - t0)
                    return FloatArray(m0.size) { j -> m0[j] * (1f - w) + m1[j] * w }
                }
            }
            return anchors.last().second
        }

        private fun rgb2hsl(r: Float, g: Float, b: Float, out: FloatArray) {
            val mn = minOf(r, minOf(g, b))
            val mx = maxOf(r, maxOf(g, b))
            val l = 0.5f * (mx + mn)
            val d = mx - mn
            if (d <= 1e-12f || l <= 1e-12f || l >= 1f - 1e-12f) {
                out[0] = 0f; out[1] = 0f; out[2] = l
                return
            }
            val s = (if (l <= 0.5f) 0.5f * d / l else 0.5f * d / (1f - l).coerceAtLeast(1e-12f)).coerceIn(0f, 1f)
            var h = when (mx) {
                r -> 60f * FilmMath.rem((g - b) / d, 6f)
                g -> 60f * ((b - r) / d + 2f)
                else -> 60f * ((r - g) / d + 4f)
            }
            if (h < 0f) h += 360f
            out[0] = h % 360f; out[1] = s; out[2] = l
        }

        private fun hsl2rgb(h: Float, s: Float, l: Float, out: FloatArray) {
            if (s <= 1e-12f) {
                out[0] = l; out[1] = l; out[2] = l
                return
            }
            val q = if (l <= 0.5f) l * (1f + s) else l + s - l * s
            val p = 2f * l - q
            val hk = (h / 360f) % 1f
            fun ch(tIn: Float): Float {
                var u = tIn % 1f
                if (u < 0f) u += 1f
                return when {
                    u < 1f / 6f -> p + (q - p) * 6f * u
                    u < 0.5f -> q
                    u < 2f / 3f -> p + (q - p) * 6f * (2f / 3f - u)
                    else -> p
                }
            }
            out[0] = ch(hk + 1f / 3f)
            out[1] = ch(hk)
            out[2] = ch(hk - 1f / 3f)
        }

        fun create(
            lookData: X2dLook,
            adobeDcp: DcpProfile,
            source: DcpProfile,
            camMul: FloatArray,
            wb: String = "camera",
            lookName: String = "standard",
            wbTemp: Float = 0f,
            wbTint: Float = 0f,
        ): X2dEngine {
            val mapping = LeicaDcpBridge.mappingOf(adobeDcp)
            val cm1 = requireNotNull(adobeDcp.colorMatrix1) { "X2D Adobe DCP 缺 ColorMatrix1" }
            val cm2 = adobeDcp.colorMatrix2 ?: cm1
            val whiteScene = LeicaDcpBridge.cameraWhite(source, camMul)
            var targetWhite = LeicaColorTemperature.manualWhite(wb, LeicaColorTemperature.duvOf(whiteScene))
                ?: whiteScene
            // `solve_wb` 的 --wb-temp / --wb-tint：在 Robertson 温度/色调上微调目标白点
            val dTemp = wbTemp.coerceIn(-800f, 800f).toDouble()
            val dTint = wbTint.coerceIn(-50f, 50f).toDouble()
            if (dTemp != 0.0 || dTint != 0.0) {
                val (t0, ti0) = xyzToTempTint(targetWhite)
                targetWhite = tempTintToXyz((t0 + dTemp).coerceIn(1667.0, 20000.0), ti0 - dTint * 0.0002)
            }
            val nTarget = LeicaDcpBridge.neutralOfWhite(
                targetWhite, cm1, cm2, mapping.illuminant1Kelvin, mapping.illuminant2Kelvin,
            )
            val gainX2d = FloatArray(3) { 1f / nTarget[it] }
            val minGain = minOf(gainX2d[0], minOf(gainX2d[1], gainX2d[2]))
            val nPh = FloatArray(3) { minGain / gainX2d[it] }
            val phocusXyz = FloatArray(3)
            FilmMath.mulVec(lookData.phocusCamToXyz, nPh, phocusXyz)
            val cctPhocus = xyzToRobertsonCct(phocusXyz)

            val ttab = cctPhocus.toInt().toFloat().coerceIn(2000f, lookData.tblMax)
            val tmat = cctPhocus.coerceIn(2000f, lookData.matMax)
            val isRepro = lookName == "reproduction"
            val tbl = interpMatrix(if (isRepro) lookData.reproTables else lookData.tables, ttab)
            val matPhocus = interpMatrix(lookData.matrices, tmat)
            val camToHass = FilmMath.matMul(XYZ_D50_TO_HASS, matPhocus)

            val kEng = when (lookName) {
                "old_standard" -> lookData.kOld
                "reproduction" -> lookData.kRep
                else -> lookData.kStd
            }
            val hdrFilm = when (lookName) {
                "old_standard" -> lookData.hdrOld
                "reproduction" -> lookData.hdrRep
                else -> lookData.hdrStd
            }
            val scaleFactor = (X2dLook.GREY_SCENE / 0.18 * kEng).toFloat()
            val postMatrix = FloatArray(9) { idx ->
                val col = idx % 3
                camToHass[idx] * gainX2d[col] * scaleFactor
            }

            return X2dEngine(
                mapping = mapping,
                cm1 = cm1,
                cm2 = cm2,
                source = source,
                whiteScene = whiteScene,
                postMatrix = postMatrix,
                colorTable = tbl,
                gw = lookData.gw,
                gh = lookData.gh,
                cbStart = lookData.cbStart,
                crStart = lookData.crStart,
                divFactor = lookData.divFactor,
                hdrFilm = hdrFilm,
                lightenGrad = if (lookName == "lighten") lookData.lightenGrad else null,
                satScale = if (lookName == "saturated") 1.10f else 1f,
                contrast = if (lookName == "extra_contrast") 0.20f else 0f,
                gamma = if (lookName == "extra_contrast") 1.20f else 1f,
                useHs = !isRepro,
            )
        }
    }
}
