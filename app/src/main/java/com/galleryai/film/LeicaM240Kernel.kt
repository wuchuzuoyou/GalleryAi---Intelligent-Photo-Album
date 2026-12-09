package com.galleryai.film

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal enum class LeicaM240Mode { STANDARD, VIVID, NATURAL }

internal class LeicaM240Look private constructor(
    val colorComp: FloatArray,
    val toneGain: FloatArray,
    val gamma: FloatArray,
    val lumaSaturation: FloatArray,
    val adobe: AdobeMapping,
) {
    data class AdobeMapping(
        val forwardMatrix1: FloatArray,
        val forwardMatrix2: FloatArray,
        val hueDivisions: Int,
        val satDivisions: Int,
        val illuminant1Kelvin: Float,
        val illuminant2Kelvin: Float,
        val hueSat1: FloatArray,
        val hueSat2: FloatArray,
    )

    companion object {
        const val ASSET = "film/anycam/leica_m240p.bin"
        const val TONE_LENGTH = 4096
        const val GAMMA_LENGTH = 4096
        const val SAT_LENGTH = 256
        private const val MODE_COUNT = 7
        private const val HEADER_SIZE = 16
        private const val MAPPING_HEADER_SIZE = 2 * 9 * 4 + 4 * 4
        private const val MINIMUM_SIZE = HEADER_SIZE + 9 * 4 +
            MODE_COUNT * TONE_LENGTH * 2 + GAMMA_LENGTH + MODE_COUNT * SAT_LENGTH + MAPPING_HEADER_SIZE

        fun decode(bytes: ByteArray): LeicaM240Look {
            require(bytes.size >= MINIMUM_SIZE) { "Typ 240 look is truncated" }
            val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(8).also { input.get(it) }.toString(Charsets.US_ASCII)
            require(magic == "M240LOOK") { "Invalid Typ 240 look magic" }
            val version = input.int
            val kind = input.int
            require(version == 1 && kind == 240) { "Unsupported Typ 240 look ($version, $kind)" }

            val colorComp = readFloats(input, 9)
            val toneGain = FloatArray(MODE_COUNT * TONE_LENGTH) {
                (input.short.toInt() and 0xffff) / 2048f
            }
            val gamma = FloatArray(GAMMA_LENGTH) { (input.get().toInt() and 0xff) / 255f }
            val lumaSaturation = FloatArray(MODE_COUNT * SAT_LENGTH) { (input.get().toInt() and 0xff) / 128f }
            val fm1 = readFloats(input, 9)
            val fm2 = readFloats(input, 9)
            val hueDivisions = input.int
            val satDivisions = input.int
            val t1 = input.float
            val t2 = input.float
            require(hueDivisions > 0 && satDivisions >= 2) { "Invalid Typ 240 HueSatMap dimensions" }
            require(t1.isFinite() && t2.isFinite() && t1 > 0f && t2 > 0f) {
                "Invalid Typ 240 illuminants"
            }
            val entries = hueDivisions.toLong() * satDivisions
            // Each cell holds three float32 values in each of the two illuminant maps.
            val bytesPerCell = 2 * 3 * Float.SIZE_BYTES
            require(entries <= input.remaining() / bytesPerCell &&
                entries * bytesPerCell == input.remaining().toLong()) {
                "Typ 240 HueSatMap size does not match the asset"
            }
            val components = entries.toInt() * 3
            val hueSat1 = readFloats(input, components)
            val hueSat2 = readFloats(input, components)
            val adobe = AdobeMapping(fm1, fm2, hueDivisions, satDivisions, t1, t2, hueSat1, hueSat2)
            return LeicaM240Look(colorComp, toneGain, gamma, lumaSaturation, adobe)
        }

        private fun readFloats(input: ByteBuffer, count: Int): FloatArray =
            FloatArray(count) {
                input.float.also { require(it.isFinite()) { "Non-finite Typ 240 asset value" } }
            }
    }
}

/** Port of AnyCam's Typ 240 colorcomp kernel (`m240p.py`). Input is white-balanced target camera RGB in 12-bit units. */
internal class LeicaM240Kernel(
    private val look: LeicaM240Look,
    mode: LeicaM240Mode = LeicaM240Mode.STANDARD,
    contrast: Int = 0,
    saturation: Int = 0,
    private val monochrome: Boolean = false,
    /** 仅 `enhance = soft` 时给出：高光肩部与饱和度软限。 */
    softShoulderGain: Float? = null,
    /** `enhance = gamut`：lumisat 推出 sRGB 的饱和色在 Display P3 内保留，输出 P3 编码。 */
    private val gamut: Boolean = false,
) {
    /** 输出是否为 Display P3（sRGB 传递函数）编码。 */
    val outputP3: Boolean get() = gamut && !monochrome
    private val lin = FloatArray(3)
    private val p3 = FloatArray(3)

    private val toneOffset = tableIndex(mode, contrast) * LeicaM240Look.TONE_LENGTH
    private val satOffset = tableIndex(mode, saturation) * LeicaM240Look.SAT_LENGTH
    private val highlight: LeicaHighlight? = softShoulderGain?.let { gain ->
        val curve = FloatArray(LeicaM240Look.TONE_LENGTH) { x ->
            val idx = (x * look.toneGain[toneOffset + x]).toInt()
                .coerceIn(0, LeicaM240Look.GAMMA_LENGTH - 1)
            look.gamma[idx]
        }
        LeicaHighlight(curve, gain * 3750f)
    }

    /** Writes interleaved sRGB-encoded RGB. Input and output may be the same array. */
    fun render(camera12: FloatArray, pixels: Int, out: FloatArray) {
        require(pixels in 0..minOf(camera12.size, out.size) / 3)
        val matrix = look.colorComp
        val hl = highlight
        for (i in 0 until pixels * 3 step 3) {
            val r = camera12[i]
            val g = camera12[i + 1]
            val b = camera12[i + 2]
            val red = toneAndGamma(matrix[0] * r + matrix[1] * g + matrix[2] * b, hl)
            val green = toneAndGamma(matrix[3] * r + matrix[4] * g + matrix[5] * b, hl)
            val blue = toneAndGamma(matrix[6] * r + matrix[7] * g + matrix[8] * b, hl)
            val y = 0.299f * red + 0.587f * green + 0.114f * blue
            if (monochrome) {
                out[i] = y
                out[i + 1] = y
                out[i + 2] = y
            } else {
                val sat = lookup(look.lumaSaturation, satOffset, LeicaM240Look.SAT_LENGTH, y * 255f)
                val pr = y + (red - y) * sat
                val pg = y + (green - y) * sat
                val pb = y + (blue - y) * sat
                if (hl != null) {
                    val before = gamutReach(red, green, blue, y).coerceAtMost(1f)
                    val reach = gamutReach(pr, pg, pb, y)
                    val start = before.coerceAtLeast(0.8f)
                    val keep = if (reach > start) {
                        val u = reach - start
                        val room = (1f - start).coerceAtLeast(0f)
                        val softR = if (room > 0f) room * u / (room + u) else 0f
                        (start + softR) / reach.coerceAtLeast(1e-6f)
                    } else 1f
                    out[i] = (y + (pr - y) * keep).coerceIn(0f, 1f)
                    out[i + 1] = (y + (pg - y) * keep).coerceIn(0f, 1f)
                    out[i + 2] = (y + (pb - y) * keep).coerceIn(0f, 1f)
                } else if (gamut) {
                    gamutP3(pr, pg, pb)
                    out[i] = FilmMath.srgbEncode(p3[0])
                    out[i + 1] = FilmMath.srgbEncode(p3[1])
                    out[i + 2] = FilmMath.srgbEncode(p3[2])
                } else {
                    out[i] = pr.coerceIn(0f, 1f)
                    out[i + 1] = pg.coerceIn(0f, 1f)
                    out[i + 2] = pb.coerceIn(0f, 1f)
                }
            }
        }
    }

    /** `m240_kernel_t` 的 gamut 支路：带符号 sRGB 解码 → P3 线性，按 P3 亮度保色相压回 [0, 1]。 */
    private fun gamutP3(r: Float, g: Float, b: Float) {
        lin[0] = decodeSigned(r); lin[1] = decodeSigned(g); lin[2] = decodeSigned(b)
        FilmMath.mulVec(SRGB_TO_P3, lin, p3)
        val y = P3_LUMA[0] * p3[0] + P3_LUMA[1] * p3[1] + P3_LUMA[2] * p3[2]
        val mn = minOf(p3[0], minOf(p3[1], p3[2]))
        val negS = if (mn < 0f) y / (y - mn).coerceAtLeast(1e-12f) else 1f
        for (c in 0..2) p3[c] = y + (p3[c] - y) * negS
        val mx = maxOf(p3[0], maxOf(p3[1], p3[2]))
        val hiS = if (mx > 1f) (1f - y).coerceAtLeast(0f) / (mx - y).coerceAtLeast(1e-12f) else 1f
        for (c in 0..2) {
            p3[c] = when {
                y <= 0f -> 0f
                y >= 1f -> 1f
                else -> y + (p3[c] - y) * hiS
            }.coerceIn(0f, 1f)
        }
    }

    private fun decodeSigned(x: Float): Float {
        val a = kotlin.math.abs(x)
        val m = if (a <= 0.04045f) a / 12.92f else FilmMath.pow(((a + 0.055f) / 1.055f).coerceAtLeast(1e-9f), 2.4f)
        return if (x < 0f) -m else m
    }

    private fun toneAndGamma(code: Float, hl: LeicaHighlight?): Float {
        val raw = code.coerceAtLeast(0f)
        if (hl != null && raw > hl.knee) return hl.sampleSoft(raw)
        val rgb = raw.coerceAtMost((LeicaM240Look.TONE_LENGTH - 1).toFloat())
        val gain = lookup(look.toneGain, toneOffset, LeicaM240Look.TONE_LENGTH, rgb)
        return lookup(look.gamma, 0, LeicaM240Look.GAMMA_LENGTH, rgb * gain)
    }

    private fun gamutReach(r: Float, g: Float, b: Float, y: Float): Float {
        fun ch(v: Float): Float {
            val d = v - y
            if (d == 0f) return 0f
            val room = (if (d > 0f) 1f - y else y).coerceAtLeast(1e-6f)
            return kotlin.math.abs(d) / room
        }
        return maxOf(ch(r), ch(g), ch(b))
    }

    private fun lookup(table: FloatArray, offset: Int, size: Int, value: Float): Float {
        val x = value.coerceIn(0f, (size - 1).toFloat())
        val index = x.toInt().coerceAtMost(size - 2)
        val fraction = x - index
        return table[offset + index] * (1f - fraction) + table[offset + index + 1] * fraction
    }

    private fun tableIndex(mode: LeicaM240Mode, adjustment: Int): Int = when (mode) {
        LeicaM240Mode.STANDARD -> adjustment.coerceIn(-2, 2) + 2
        LeicaM240Mode.VIVID -> 5
        LeicaM240Mode.NATURAL -> 6
    }
}

private val P3_TO_XYZ_M240 = floatArrayOf(
    0.48657095f, 0.26566769f, 0.19821729f,
    0.22897456f, 0.69173852f, 0.07928691f,
    0.00000000f, 0.04511338f, 1.04394437f,
)
private val SRGB_TO_XYZ_M240 = floatArrayOf(
    0.4124564f, 0.3575761f, 0.1804375f,
    0.2126729f, 0.7151522f, 0.0721750f,
    0.0193339f, 0.1191920f, 0.9503041f,
)
private val SRGB_TO_P3 = FilmMath.matMul(FilmMath.inv3(P3_TO_XYZ_M240), SRGB_TO_XYZ_M240)
private val P3_LUMA = floatArrayOf(P3_TO_XYZ_M240[3], P3_TO_XYZ_M240[4], P3_TO_XYZ_M240[5])
