package com.galleryai.film

import kotlin.math.exp
import kotlin.math.ln

/**
 * Shared Leica highlight soft-shoulder math (`anycam/engines/_leica_enhance.py`).
 * Smoothly rolls off tone-curve indices above the `0.9` knee up to [sensorClip] instead of hard clipping.
 */
internal class LeicaHighlight(curve: FloatArray, sensorClip: Float) {
    val curve: FloatArray = curve.copyOf()
    val knee: Float
    private val bend: Float
    /** 曲线在拐点处的线性亮度（sRGB 解码）。 */
    val kneeLight: Float
    /** 传感器剪切点相对拐点的对数余量。 */
    val range: Float

    init {
        val n = curve.size
        var k = 1
        while (k < n - 2 && curve[k] < 0.9f) k++
        knee = k.toFloat()
        kneeLight = FilmMath.srgbDecode(curve[k].coerceAtLeast(0f))
        val room = ln((n - 1).toFloat() / knee)
        range = ln(maxOf(sensorClip, 1f) / knee).coerceAtLeast(0f)
        bend = if (range > room && room > 0f) {
            1f / (1f / room - 1f / range)
        } else {
            0f
        }
    }

    fun sampleSoft(index: Float): Float {
        val n = curve.size
        val mapped = if (index <= knee) {
            index
        } else if (bend > 0f) {
            val u = ln(maxOf(index / knee, 1f))
            knee * exp(u / (1f + u / bend))
        } else {
            index
        }
        val pos = mapped.coerceIn(0f, (n - 1).toFloat())
        val i0 = pos.toInt().coerceAtMost(n - 2)
        val f = pos - i0
        return curve[i0] * (1f - f) + curve[i0 + 1] * f
    }

    /** HDR 峰值：`1.25 · knee_light · e^(0.6 · range)`（`m9_kernel_t` 的 range 支路）。 */
    val peak: Float get() = 1.25f * kneeLight * exp(MASTER_SLOPE * range)

    /** `extended_linear_t`：拐点以下取曲线的线性值，以上按 0.6 次幂延展，截在 [peak]。 */
    fun extendedLinear(index: Float): Float {
        val n = curve.size
        val v = if (index <= knee) {
            val i0 = index.coerceIn(0f, (n - 1).toFloat()).toInt().coerceIn(0, n - 1)
            FilmMath.srgbDecode(curve[i0].coerceAtLeast(0f))
        } else {
            kneeLight * FilmMath.pow(maxOf(index / knee, 1f), MASTER_SLOPE)
        }
        return minOf(v, peak)
    }

    companion object {
        const val MASTER_SLOPE = 0.6f
    }
}
