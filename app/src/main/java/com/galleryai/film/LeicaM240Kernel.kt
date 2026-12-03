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

/** Port of AnyCam's Typ 240 colorcomp kernel. Input is white-balanced target camera RGB in 12-bit units. */
internal class LeicaM240Kernel(
    private val look: LeicaM240Look,
    mode: LeicaM240Mode = LeicaM240Mode.STANDARD,
    contrast: Int = 0,
    saturation: Int = 0,
    private val monochrome: Boolean = false,
) {
    private val toneOffset = tableIndex(mode, contrast) * LeicaM240Look.TONE_LENGTH
    private val satOffset = tableIndex(mode, saturation) * LeicaM240Look.SAT_LENGTH

    /** Writes interleaved sRGB-encoded RGB. Input and output may be the same array. */
    fun render(camera12: FloatArray, pixels: Int, out: FloatArray) {
        require(pixels in 0..minOf(camera12.size, out.size) / 3)
        val matrix = look.colorComp
        for (i in 0 until pixels * 3 step 3) {
            val r = camera12[i]
            val g = camera12[i + 1]
            val b = camera12[i + 2]
            val red = toneAndGamma(matrix[0] * r + matrix[1] * g + matrix[2] * b)
            val green = toneAndGamma(matrix[3] * r + matrix[4] * g + matrix[5] * b)
            val blue = toneAndGamma(matrix[6] * r + matrix[7] * g + matrix[8] * b)
            val y = 0.299f * red + 0.587f * green + 0.114f * blue
            if (monochrome) {
                out[i] = y
                out[i + 1] = y
                out[i + 2] = y
            } else {
                val sat = lookup(look.lumaSaturation, satOffset, LeicaM240Look.SAT_LENGTH, y * 255f)
                out[i] = (y + (red - y) * sat).coerceIn(0f, 1f)
                out[i + 1] = (y + (green - y) * sat).coerceIn(0f, 1f)
                out[i + 2] = (y + (blue - y) * sat).coerceIn(0f, 1f)
            }
        }
    }

    private fun toneAndGamma(code: Float): Float {
        val rgb = code.coerceIn(0f, (LeicaM240Look.TONE_LENGTH - 1).toFloat())
        val gain = lookup(look.toneGain, toneOffset, LeicaM240Look.TONE_LENGTH, rgb)
        return lookup(look.gamma, 0, LeicaM240Look.GAMMA_LENGTH, rgb * gain)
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
