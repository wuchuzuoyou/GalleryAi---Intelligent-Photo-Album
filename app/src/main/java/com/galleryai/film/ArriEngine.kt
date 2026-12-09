package com.galleryai.film

import com.galleryai.dcp.DcpProfile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * ARRI 3D LUT（.cube 的 fp16 打包形态）。
 *
 * 布局与 AnyCam 一致：索引 `((b*n + g)*n + r)*3`，即 R 变化最快。三线性插值，
 * 输入惯例 clamp 到 0..1（ARRI 的 LogC3 与显示 LUT 都在这个域内）。
 */
internal class ArriLut private constructor(val size: Int, private val data: FloatArray) {

    fun sample(r: Float, g: Float, b: Float, out: FloatArray) {
        val n = size
        val last = n - 1
        val x = (r.coerceIn(0f, 1f) * last)
        val y = (g.coerceIn(0f, 1f) * last)
        val z = (b.coerceIn(0f, 1f) * last)
        val x0 = x.toInt().coerceAtMost(last - 1)
        val y0 = y.toInt().coerceAtMost(last - 1)
        val z0 = z.toInt().coerceAtMost(last - 1)
        val fx = x - x0
        val fy = y - y0
        val fz = z - z0
        val n2 = n * n
        val i000 = (z0 * n2 + y0 * n + x0) * 3
        val i100 = i000 + 3
        val i010 = i000 + n * 3
        val i110 = i010 + 3
        val i001 = i000 + n2 * 3
        val i101 = i001 + 3
        val i011 = i001 + n * 3
        val i111 = i011 + 3
        for (c in 0..2) {
            val c00 = data[i000 + c] * (1f - fx) + data[i100 + c] * fx
            val c10 = data[i010 + c] * (1f - fx) + data[i110 + c] * fx
            val c01 = data[i001 + c] * (1f - fx) + data[i101 + c] * fx
            val c11 = data[i011 + c] * (1f - fx) + data[i111 + c] * fx
            val c0 = c00 * (1f - fy) + c10 * fy
            val c1 = c01 * (1f - fy) + c11 * fy
            out[c] = c0 * (1f - fz) + c1 * fz
        }
    }

    companion object {
        private val MAGIC = byteArrayOf('A'.code.toByte(), 'R'.code.toByte(), 'R'.code.toByte(), 'I'.code.toByte(),
            'L'.code.toByte(), 'U'.code.toByte(), 'T'.code.toByte(), 0)
        private const val VERSION_F16 = 1
        private const val VERSION_F32 = 2

        fun decode(bytes: ByteArray): ArriLut {
            val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(8).also { input.get(it) }
            require(magic.contentEquals(MAGIC)) { "ARRI LUT 魔数不匹配" }
            val version = input.int
            val size = input.int
            val count = input.int
            require(version in VERSION_F16..VERSION_F32 && count == 1 && size in 2..65) {
                "ARRI LUT 头无效 $version/$size/$count"
            }
            val values = (size.toLong() * size * size * 3).toInt()
            val data = if (version == VERSION_F32) {
                FloatArray(values).also { input.asFloatBuffer().get(it) }
            } else {
                val shorts = ShortArray(values).also { input.asShortBuffer().get(it) }
                FloatArray(values) { java.lang.Float.float16ToFloat(shorts[it]) }
            }
            return ArriLut(size, data)
        }
    }
}

/**
 * ARRI LogC3 引擎（AnyCam `engines/arri.py` 的 Kotlin 移植，SDR 支路）。
 *
 * 链路：源 Adobe Standard（CM/FM + HueSatMap）→ 线性 ProPhoto D50 → ×曝光 → AWG3 →
 * LogC3 EI800 → 可选 Look Library（log→log 3D LUT）→ 显示 LUT（LogC3→Gamma2.4 Rec709）→
 * BT.1886 解码 → sRGB OETF → 高光去饱和。
 *
 * 输入是线性相机 RGB（`raw / white level`，与电脑端 rawpy 的 cam_rgb 同标度）。
 */
internal class ArriEngine private constructor(
    private val sourceMatrix: FloatArray,
    private val sourceHueSat: LeicaHueSat2d?,
    private val hueSatEncoded: Boolean,
    private val proPhotoToAwg3: FloatArray,
    private val look: ArriLut?,
    private val display: ArriLut,
    private val exposure: Float,
    private val encoding: LogEncoding,
) {
    /** 场景 → log 的编码：ARRI 为 AWG3 + LogC3 EI800，徕卡为 BT.2020 + L-Log（AnyCam `llog.py`）。 */
    enum class LogEncoding { LOGC3, LLOG }

    private val pixel = FloatArray(3)
    private val awg = FloatArray(3)
    private val logIn = FloatArray(3)
    private val mapped = FloatArray(3)

    fun render(cam: FloatArray, count: Int, out: FloatArray) {
        require(count in 0..minOf(cam.size, out.size) / 3)
        for (i in 0 until count * 3 step 3) {
            val cr = cam[i]
            val cg = cam[i + 1]
            val cb = cam[i + 2]
            FilmMath.mul(sourceMatrix, cr, cg, cb, pixel)
            pixel[0] = pixel[0].coerceAtLeast(0f)
            pixel[1] = pixel[1].coerceAtLeast(0f)
            pixel[2] = pixel[2].coerceAtLeast(0f)
            sourceHueSat?.let { applySource(it) }
            FilmMath.mul(proPhotoToAwg3, pixel[0] * exposure, pixel[1] * exposure, pixel[2] * exposure, awg)
            for (c in 0..2) logIn[c] = if (encoding == LogEncoding.LLOG) lLog(awg[c]) else logC3(awg[c])
            val graded = look?.let { lut -> lut.sample(logIn[0], logIn[1], logIn[2], mapped); mapped } ?: logIn
            display.sample(graded[0], graded[1], graded[2], mapped)
            // Gamma 2.4 显示 → BT.1886 线性 Rec.709（sRGB 同基色）
            var r = FilmMath.srgbEncode(max(mapped[0], 0f).coerceAtMost(1f).pow(2.4f))
            var g = FilmMath.srgbEncode(max(mapped[1], 0f).coerceAtMost(1f).pow(2.4f))
            var b = FilmMath.srgbEncode(max(mapped[2], 0f).coerceAtMost(1f).pow(2.4f))
            // 高光去饱和：与 AnyCam desat_highlights_t 同式，向最亮通道收敛，避免截断处偏色
            val v = maxOf(r, g, b)
            val srcMax = maxOf(cr, cg, cb)
            var w = ((v - HIGHLIGHT_START) / (1f - HIGHLIGHT_START)).coerceIn(0f, 1f)
            w = maxOf(w, ((srcMax - HIGHLIGHT_START) / (1f - HIGHLIGHT_START)).coerceIn(0f, 1f))
            // L-Log 电脑端不做这一步
            if (w > 0f && encoding == LogEncoding.LOGC3) {
                w = w * w * (3f - 2f * w)
                r += (v - r) * w
                g += (v - g) * w
                b += (v - b) * w
            }
            out[i] = r
            out[i + 1] = g
            out[i + 2] = b
        }
    }

    private fun applySource(table: LeicaHueSat2d) {
        if (hueSatEncoded) for (c in 0..2) pixel[c] = FilmMath.pow(pixel[c], 1f / 2.2f)
        FilmMath.rgbToHsv(pixel[0], pixel[1], pixel[2], hsv)
        table.sample(hsv[0], hsv[1], coefficients)
        FilmMath.hsvToRgb(
            hsv[0] + coefficients[0] / 60f,
            (hsv[1] * coefficients[1]).coerceIn(0f, 1f),
            (hsv[2] * coefficients[2]).coerceAtLeast(0f),
            pixel,
        )
        if (hueSatEncoded) for (c in 0..2) pixel[c] = FilmMath.pow(pixel[c], 2.2f)
    }

    private val hsv = FloatArray(3)
    private val coefficients = FloatArray(3)

    companion object {
        /** ARRI 的 display mid grey 在 LogC3 里是 0.18，ACR 参考渲染对应输入 0.0941414。 */
        private const val ACR_GREY_IN = 0.0941414f
        private const val ACR_BLACK = 5f * 0.001f
        private const val HIGHLIGHT_START = 0.90f

        // LogC3 EI 800（"ALEXA Log C Curve - Usage in VFX"）
        private const val CUT = 0.010591f
        private const val A = 5.555556f
        private const val B = 0.052272f
        private const val C = 0.247190f
        private const val D = 0.385537f
        private const val E = 5.367655f
        private const val F = 0.092809f

        private val xyzToAwg3 = floatArrayOf(
            1.789066f, -0.482534f, -0.200076f,
            -0.639849f, 1.396400f, 0.194432f,
            -0.041532f, 0.082335f, 0.878868f,
        )

        // ProPhoto D50 -> XYZ D50（与 LeicaDcpBridge 内同一组常数）
        private val proPhotoToXyz = floatArrayOf(
            0.7976749f, 0.1351917f, 0.0313534f,
            0.2880402f, 0.7118741f, 0.0000857f,
            0f, 0f, 0.8252100f,
        )
        private val xyzToProPhoto = FilmMath.inv3(proPhotoToXyz)
        private val d50 = floatArrayOf(0.9642f, 1f, 0.8249f)
        private val d65 = floatArrayOf(0.95047f, 1f, 1.08883f)
        private val illuminants = mapOf(
            17 to 2856f, 18 to 4874f, 19 to 6774f, 20 to 5503f,
            21 to 6504f, 22 to 7504f, 23 to 5003f, 24 to 3200f,
        )

        /** 曝光增益：线性把源 18% 灰（ACR3 0.0941414·2^-BE）映射到 LogC3 的 0.18（对齐 AnyCam `scene_exposure`）。 */
        fun exposure(baselineEv: Float, ev: Float, headroom: Float = 1f): Float =
            headroom * 2f.pow(ev + baselineEv) * (0.18f / ACR_GREY_IN)

        fun create(
            source: DcpProfile,
            camMul: FloatArray,
            look: ArriLut?,
            display: ArriLut,
            exposure: Float,
            useHueSat: Boolean = true,
            encoding: LogEncoding = LogEncoding.LOGC3,
        ): ArriEngine {
            val cm1 = requireNotNull(source.colorMatrix1) { "源 DCP 缺少 ColorMatrix1" }
            val cm2 = source.colorMatrix2 ?: cm1
            val fm1 = source.forwardMatrix1
            val t1 = illuminants[source.illuminant1] ?: 2856f
            val t2 = illuminants[source.illuminant2] ?: 6504f
            val white = LeicaDcpBridge.cameraWhite(source, camMul)
            val cct = LeicaColorTemperature.nearestKelvin(white)
            val weight = DcpCalibration.weight(cct, t1, t2)
            val cm = LeicaDcpBridge.mix(cm1, cm2, weight)
            val sourceMatrix = if (fm1 == null) {
                val xyz = FilmMath.matMul(LeicaDcpBridge.adapt(white, d50), FilmMath.inv3(cm))
                val green = cm[3] * white[0] + cm[4] * white[1] + cm[5] * white[2]
                FilmMath.matMul(xyzToProPhoto, xyz).also { matrix ->
                    for (i in matrix.indices) matrix[i] *= green
                }
            } else {
                val neutral = LeicaDcpBridge.neutralOfWhite(white, cm1, cm2, t1, t2)
                FilmMath.matMul(xyzToProPhoto, LeicaDcpBridge.mix(fm1, source.forwardMatrix2 ?: fm1, weight))
                    .also { matrix -> for (i in matrix.indices) matrix[i] /= neutral[i % 3] }
            }
            val table = if (useHueSat && source.hueSat1 != null) {
                require(source.hueSatDims.size >= 3 && source.hueSatDims[0] > 0 && source.hueSatDims[1] >= 1 && source.hueSatDims[2] >= 1) {
                    "ARRI 显影的源 DCP HueSatMap 维度无效"
                }
                LeicaHueSat2d(
                    source.hueSatDims[0],
                    source.hueSatDims[1],
                    LeicaDcpBridge.mix(source.hueSat1, source.hueSat2 ?: source.hueSat1, weight),
                    source.hueSatDims[2],
                )
            } else null
            val toLogSpace = if (encoding == LogEncoding.LLOG) xyzToBt2020 else xyzToAwg3
            val awg = FilmMath.matMul(toLogSpace, FilmMath.matMul(LeicaDcpBridge.adapt(d50, d65), proPhotoToXyz))
            return ArriEngine(sourceMatrix, table, source.hueSatEncoding == 1, awg, look, display, exposure, encoding)
        }

        /** 由 BT.2020 原色与 D65 白点（与 [d65] 同值）精确推出，中性白映射到 (1, 1, 1)。 */
        private val xyzToBt2020: FloatArray = run {
            val xs = floatArrayOf(0.708f, 0.170f, 0.131f)
            val ys = floatArrayOf(0.292f, 0.797f, 0.046f)
            val prim = FloatArray(9)
            for (j in 0..2) {
                prim[j] = xs[j] / ys[j]; prim[3 + j] = 1f; prim[6 + j] = (1f - xs[j] - ys[j]) / ys[j]
            }
            val sc = FloatArray(3).also { FilmMath.mulVec(FilmMath.inv3(prim), d65, it) }
            FilmMath.inv3(FloatArray(9) { prim[it] * sc[it % 3] })
        }

        /** Leica L-Log OETF（L-Log Reference Manual）。 */
        private fun lLog(x: Float): Float {
            val lin = max(x, 0f)
            return if (lin <= 0.006f) 8f * lin + 0.09f else 0.27f * log10(max(1.3f * lin + 0.0115f, 1e-12f)) + 0.6f
        }

        private fun logC3(x: Float): Float =
            if (x > CUT) C * log10(max(A * x + B, 1e-12f)) + D else E * x + F
    }
}
