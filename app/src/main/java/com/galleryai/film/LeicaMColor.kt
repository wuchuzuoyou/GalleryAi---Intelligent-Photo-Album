package com.galleryai.film

import com.galleryai.dcp.DcpProfile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.floor

private class MColorAsset(bytes: ByteArray, kind: Int) {
    private val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    init {
        require(bytes.size >= 16 && bytes.copyOf(8).toString(Charsets.US_ASCII) == "MCOLLOOK")
        require(input.getInt(8) == 1 && input.getInt(12) == kind)
        input.position(16)
    }

    fun int() = input.int
    fun float() = input.float.also { require(it.isFinite()) }
    fun floats(n: Int) = FloatArray(n) { float() }
    fun ushort(n: Int, divisor: Float = 1f) = FloatArray(n) { (input.short.toInt() and 0xffff) / divisor }
    fun byteTable(n: Int) = FloatArray(n) { (input.get().toInt() and 255) / 255f }

    fun adobe(fm1: FloatArray, fm2: FloatArray): LeicaM240Look.AdobeMapping {
        val h = int()
        val s = int()
        val t1 = float()
        val t2 = float()
        require(h > 0 && s >= 2 && t1 > 0 && t2 > 0)
        val cells = h.toLong() * s
        require(cells == input.remaining() / 24L && input.remaining() % 24 == 0)
        val n = cells.toInt() * 3
        return LeicaM240Look.AdobeMapping(fm1, fm2, h, s, t1, t2, floats(n), floats(n))
    }
}

internal class LeicaM10RLook private constructor(
    val adobe: LeicaM240Look.AdobeMapping,
    private val fwLow: FloatArray,
    private val fwHigh: FloatArray,
    private val lowKelvin: Float,
    private val highKelvin: Float,
    private val xyzToProPhoto: FloatArray,
    private val proPhotoToRgb: FloatArray,
    private val toneWeights: FloatArray,
    private val tone: FloatArray,
    private val diffGamma: FloatArray,
    private val yc: FloatArray,
    private val saturationSteps: FloatArray,
) {
    private val ycInv = FilmMath.inv3(yc)

    fun frame(
        source: DcpProfile,
        camMul: FloatArray,
        wb: String,
        contrast: Int,
        saturation: Int,
        mono: Boolean,
        awb: LeicaM10RWhiteBalance? = null,
        auto: LeicaM10RWhiteBalance.Balance? = null,
    ): Frame {
        val sceneWhite = LeicaDcpBridge.cameraWhite(source, camMul)
        val adobeNeutral = LeicaDcpBridge.neutralOfWhite(
            sceneWhite, CM1, CM2, adobe.illuminant1Kelvin, adobe.illuminant2Kelvin,
        )
        val trimmed = wb.trim()
        val targetNeutral: FloatArray
        val firmwareWhite: FloatArray
        val scale: FloatArray?
        when {
            trimmed.equals("camera", ignoreCase = true) -> {
                targetNeutral = adobeNeutral
                firmwareWhite = LeicaDcpBridge.sceneWhite(targetNeutral, fwLow, fwHigh, lowKelvin, highKelvin)
                scale = null
            }
            trimmed.equals("auto", ignoreCase = true) -> {
                targetNeutral = checkNotNull(auto) { "缺少 M10-R 自动白平衡结果" }.neutral
                firmwareWhite = LeicaDcpBridge.sceneWhite(targetNeutral, fwLow, fwHigh, lowKelvin, highKelvin)
                scale = FloatArray(3) { adobeNeutral[it] / targetNeutral[it] }
            }
            else -> {
                val presetPoint = awb?.pointFor(trimmed)
                if (presetPoint != null) {
                    targetNeutral = presetPoint.neutral()
                    firmwareWhite = LeicaDcpBridge.sceneWhite(targetNeutral, fwLow, fwHigh, lowKelvin, highKelvin)
                } else {
                    firmwareWhite = requireNotNull(
                        LeicaColorTemperature.manualWhite(trimmed, LeicaColorTemperature.duvOf(sceneWhite)),
                    ) { "不支持的 M10-R 白平衡格式: $wb" }
                    targetNeutral = LeicaDcpBridge.neutralOfWhite(
                        firmwareWhite, fwLow, fwHigh, lowKelvin, highKelvin,
                    )
                }
                scale = FloatArray(3) { adobeNeutral[it] / targetNeutral[it] }
            }
        }
        val cct = LeicaColorTemperature.nearestKelvin(firmwareWhite)
        val weight = DcpCalibration.weight(cct, lowKelvin, highKelvin)
        val cm = LeicaDcpBridge.mix(fwLow, fwHigh, weight)
        val whiteCamera = FloatArray(3)
        FilmMath.mulVec(cm, firmwareWhite, whiteCamera)
        val green = whiteCamera[1]
        val absorb = FilmMath.matMul(cm, LeicaDcpBridge.adapt(LeicaDcpBridge.D50, firmwareWhite))
        val cc0 = FilmMath.matMul(xyzToProPhoto, FilmMath.inv3(absorb))
        for (i in cc0.indices) cc0[i] *= whiteCamera[i % 3] / green

        val bridge = LeicaDcpBridge.create(source, adobe, sceneWhite, targetScale = scale)
        val satIndex = if (mono) 3 else saturation.coerceIn(-1, 1) + 1
        return Frame(bridge, cc0, (contrast.coerceIn(-1, 1) + 1) * TONE_SIZE, saturationSteps[satIndex])
    }

    inner class Frame(
        private val bridge: LeicaDcpBridge,
        private val cc0: FloatArray,
        private val toneOffset: Int,
        private val sat: Float,
    ) {
        private val values = FloatArray(3)
        private val rgb = FloatArray(3)

        fun render(input: FloatArray, count: Int, gain: Float) {
            bridge.toCameraCodes(input, count, gain, 15000f)
            for (i in 0 until count * 3 step 3) {
                FilmMath.mul(cc0, input[i], input[i + 1], input[i + 2], values)
                for (c in 0..2) values[c] = values[c].coerceIn(0f, 16383f)
                val y = (values[0] * toneWeights[0] + values[1] * toneWeights[1] +
                    values[2] * toneWeights[2]).coerceIn(0f, 16383f)
                val t = tone[toneOffset + (y * 0.5f).toInt().coerceAtMost(TONE_SIZE - 1)]
                FilmMath.mul(proPhotoToRgb, (values[0] * t).coerceIn(0f, 16383f),
                    (values[1] * t).coerceIn(0f, 16383f), (values[2] * t).coerceIn(0f, 16383f), rgb)
                for (c in 0..2) {
                    val x = rgb[c].coerceIn(0f, 32767f)
                    val bin = x.toInt().coerceAtMost(GAMMA_SIZE - 2)
                    val f = x - bin
                    rgb[c] = (diffGamma[bin] * (1f - f) + diffGamma[bin + 1] * f) / 16383f
                }
                if (abs(sat - 1f) > 1e-6f) {
                    FilmMath.mulVec(yc, rgb, values)
                    FilmMath.mul(ycInv, values[0], values[1] * sat, values[2] * sat, rgb)
                }
                for (c in 0..2) input[i + c] = rgb[c].coerceIn(0f, 1f)
            }
        }
    }

    companion object {
        const val ASSET = "film/anycam/leica_m10r.bin"
        private const val TONE_SIZE = 10240
        private const val GAMMA_SIZE = 32768
        internal val CM1 = floatArrayOf(0.6341f, -0.3301f, 0.0255f, -0.4841f, 1.2726f, 0.2354f, -0.0687f, 0.1987f, 0.6538f)
        internal val CM2 = floatArrayOf(0.5296f, -0.1881f, -0.0423f, -0.5483f, 1.3367f, 0.2327f, -0.1226f, 0.2594f, 0.555f)

        fun decode(bytes: ByteArray): LeicaM10RLook {
            val a = MColorAsset(bytes, 17)
            val steps = a.int()
            require(steps in 4..16)
            a.float() // Firmware gray code
            val low = a.float()
            val high = a.float()
            val fm1 = a.floats(9)
            val fm2 = a.floats(9)
            val cmLow = a.floats(9)
            val cmHigh = a.floats(9)
            val xyzToPro = a.floats(9)
            val proToRgb = a.floats(9)
            val weights = a.floats(3)
            val tone = a.ushort(3 * TONE_SIZE, 32768f)
            val gamma = a.ushort(GAMMA_SIZE)
            val yc = a.floats(9)
            val saturation = a.floats(steps)
            return LeicaM10RLook(a.adobe(fm1, fm2), cmLow, cmHigh, low, high, xyzToPro, proToRgb,
                weights, tone, gamma, yc, saturation)
        }
    }
}

internal class LeicaM9Look private constructor(
    val adobe: LeicaM240Look.AdobeMapping,
    private val matrices: FloatArray,
    private val tone: FloatArray,
    private val monochromeMatrix: FloatArray,
    private val monochromeTone: FloatArray,
) {
    data class AutoWhite(
        val point: LeicaM9WhiteBalance.Point,
        val white: FloatArray,
        val neutral: FloatArray,
    )

    /** Single-pass M9 AWB bridged under the source's fixed scene white (`asShot`). */
    fun solveAuto(
        source: DcpProfile, camMul: FloatArray, awb: LeicaM9WhiteBalance, samples: ShortArray,
        gain: Float, bv: Int, isCancelled: () -> Boolean,
    ): AutoWhite {
        val pairCount = 19 * 29
        require(samples.isNotEmpty() && samples.size % (pairCount * 6) == 0)
        if (isCancelled()) throw CancellationException("胶片渲染已取消")
        val windowSize = samples.size / (pairCount * 2)
        val pixelsPerWindow = windowSize / 3
        val transformed = FloatArray(samples.size) { (samples[it].toInt() and 0xffff) / 65535f }
        val blocks = DoubleArray(20 * 30 * 3)
        val white = LeicaDcpBridge.cameraWhite(source, camMul)
        val bridge = LeicaDcpBridge.create(
            source, adobe, white, targetScale = targetNeutral(white), iterativeInverseRounds = 24,
        )
        bridge.toCameraCodes(
            transformed, transformed.size / 3, gain * EXPOSURE_SCALE, WHITE_LEVEL, clampOutput = false,
        )
        for (block in 0 until pairCount) {
            if ((block and 63) == 0 && isCancelled()) throw CancellationException("胶片渲染已取消")
            val offset = block * windowSize * 2
            var red = 0.0
            var green = 0.0
            var blue = 0.0
            for (i in offset until offset + windowSize step 3) {
                red += transformed[i]
                green += transformed[i + 1]
                blue += transformed[i + windowSize + 2]
            }
            val index = ((block / 29 + 1) * 30 + (block % 29 + 1)) * 3
            blocks[index] = red / pixelsPerWindow
            blocks[index + 1] = green / pixelsPerWindow
            blocks[index + 2] = blue / pixelsPerWindow
        }
        val point = awb.select(blocks, bv)
        val neutral = awb.neutral(point)
        return AutoWhite(point, white, neutral)
    }

    fun frame(
        source: DcpProfile, camMul: FloatArray, wb: String, contrast: Int, saturation: Int, awb: LeicaM9WhiteBalance,
        auto: AutoWhite? = null,
        monochrome: Boolean = false,
        softShoulderGain: Float? = null,
    ): Frame {
        val white = LeicaDcpBridge.cameraWhite(source, camMul)
        val trimmed = wb.trim()
        val scale = when {
            trimmed.equals("camera", ignoreCase = true) -> null
            trimmed.equals("auto", ignoreCase = true) -> {
                val balance = checkNotNull(auto) { "缺少 M9 自动白平衡结果" }
                targetNeutral(white).also { for (i in it.indices) it[i] /= balance.neutral[i] }
            }
            else -> {
                val chosenNeutral = awb.neutralOrNull(trimmed) ?: run {
                    val manual = requireNotNull(
                        LeicaColorTemperature.manualWhite(trimmed, LeicaColorTemperature.duvOf(white)),
                    ) { "不支持的 M9 白平衡格式: $wb" }
                    targetNeutral(manual)
                }
                targetNeutral(white).also { for (i in it.indices) it[i] /= chosenNeutral[i] }
            }
        }
        return Frame(
            LeicaDcpBridge.create(source, adobe, white, targetScale = scale),
            contrast.coerceIn(-2, 2) + 2,
            saturation.coerceIn(-2, 2) + 2,
            monochrome,
            softShoulderGain,
        )
    }

    private fun sceneWhite(neutral: FloatArray) =
        LeicaDcpBridge.sceneWhite(neutral, CM1, CM2, adobe.illuminant1Kelvin, adobe.illuminant2Kelvin)

    private fun targetNeutral(white: FloatArray) =
        LeicaDcpBridge.neutralOfWhite(white, CM1, CM2, adobe.illuminant1Kelvin, adobe.illuminant2Kelvin)

    inner class Frame(
        private val bridge: LeicaDcpBridge,
        contrast: Int,
        saturation: Int,
        monochrome: Boolean,
        softShoulderGain: Float? = null,
    ) {
        private val toneOffset = contrast * 2048
        private val matrixOffset = saturation * 18
        private val colorMatrix = if (monochrome) monochromeMatrix else matrices
        private val curve = if (monochrome) monochromeTone else tone
        private val useMono = monochrome
        private val codeScale = if (monochrome) 32768f else 65536f
        private val highlight: LeicaHighlight? = softShoulderGain?.let { g ->
            val slice = FloatArray(2048) { curve[toneOffset + it] }
            LeicaHighlight(slice, g * EXPOSURE_SCALE * WHITE_LEVEL * 8192f / codeScale)
        }

        fun render(input: FloatArray, count: Int, gain: Float) = render(input, count, gain, null)

        /**
         * [hdr] 非 null 时（`enhance = range` 的 Ultra HDR 导出）同时写出每个像素的 HDR 线性值：
         * 拐点以上按 [LeicaHighlight.extendedLinear] 延展，sRGB 原色、SDR 白 = 1。
         */
        fun render(input: FloatArray, count: Int, gain: Float, hdr: FloatArray?) {
            bridge.toCameraCodes(input, count, gain * EXPOSURE_SCALE, WHITE_LEVEL)
            val hl = highlight
            for (i in 0 until count * 3 step 3) {
                val r: Float
                val g: Float
                val b: Float
                if (hl != null) {
                    r = floor(input[i].coerceAtLeast(0f))
                    g = floor(input[i + 1].coerceAtLeast(0f))
                    b = floor(input[i + 2].coerceAtLeast(0f))
                } else {
                    r = input[i].coerceIn(0f, 16383f).toInt().toFloat()
                    g = input[i + 1].coerceIn(0f, 16383f).toInt().toFloat()
                    b = input[i + 2].coerceIn(0f, 16383f).toInt().toFloat()
                }
                val matrix = if (useMono) 0 else matrixOffset + if (r >= g) 0 else 9
                for (c in 0..2) {
                    val at = matrix + c * 3
                    val y = colorMatrix[at] * r + colorMatrix[at + 1] * g + colorMatrix[at + 2] * b
                    if (hl != null) {
                        val idxF = floor(y / codeScale).coerceAtLeast(0f)
                        input[i + c] = hl.sampleSoft(idxF)
                        if (hdr != null) hdr[i + c] = hl.extendedLinear(idxF)
                    } else {
                        val index = floor(y / codeScale).toInt().coerceIn(0, 2047)
                        input[i + c] = curve[toneOffset + index]
                    }
                }
            }
        }
    }

    companion object {
        const val ASSET = "film/anycam/leica_m9.bin"
        /** `2^(-BE_M9)` with `BE_M9 = 0.60` (`anycam/engines/m9.py`). */
        internal const val EXPOSURE_SCALE = 0.65975396f
        private const val WHITE_LEVEL = 16383f
        private val CM1 = floatArrayOf(0.6433f, -0.2244f, 0.0626f, -0.2873f, 0.9694f, 0.3728f, -0.0204f, 0.1456f, 0.8029f)
        private val CM2 = floatArrayOf(0.6687f, -0.1751f, -0.0291f, -0.3556f, 1.1373f, 0.2492f, -0.0548f, 0.2204f, 0.7146f)

        fun decode(bytes: ByteArray): LeicaM9Look {
            val a = MColorAsset(bytes, 10)
            a.float() // Legacy scale; exposure is applied in the dual-DCP bridge.
            val fm1 = a.floats(9)
            val fm2 = a.floats(9)
            val matrices = FloatArray(90) { a.int().toFloat() }
            val curves = a.byteTable(5 * 2048)
            val mono = FloatArray(9) { a.int().toFloat() }
            val monoCurves = a.byteTable(5 * 2048)
            return LeicaM9Look(a.adobe(fm1, fm2), matrices, curves, mono, monoCurves)
        }
    }
}
