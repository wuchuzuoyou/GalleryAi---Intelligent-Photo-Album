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

    init {
        val n = curve.size
        var k = 1
        while (k < n - 2 && curve[k] < 0.9f) k++
        knee = k.toFloat()
        val room = ln((n - 1).toFloat() / knee)
        val range = ln(maxOf(sensorClip, 1f) / knee).coerceAtLeast(0f)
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
}
