package com.galleryai.film

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.floor

/**
 * 目标 HueSatMap 的**预计算逆映射表**（严格对齐 AnyCam `engines/fuji.py: build_fuji_inv_table`
 * 与 `fuji_inverse_hsm_fast_t`）。
 *
 * - **网格 1440 × 513**：色相每 0.25°、饱和每 1/512 一个采样，在 V = 0.5 处用固定 16 轮不动点迭代求解。
 * - **粗糙格判定**：每格中心再算一次精确逆，与双线性插值对比，任一通道误差 > [TOL] 标记为 `rough`，
 *   推理时落入该格回退完整精确求解。
 * - **明度兜底**：`v >= safeV` 或 `v <= 1e-5` 时同样回退精确求解。
 * - **线程安全**：查表所需的临时缓冲由调用方每线程独立传入，避免多线程 `renderBand` 互相踩踏。
 */
object HueSatInverse {

    private const val GRID_H = 1440
    private const val GRID_S = 513
    private const val TOL = 2e-5f
    private const val BUILD_ROUNDS = HueSatMap.DEFAULT_ROUNDS

    /** 低于此像素数（如缩略图）走逐像素迭代，避免为 20 套小图各建 9.6MB 逆表。 */
    const val TABLE_MIN_PIXELS = 200_000

    class Table(
        val hd: Int,
        val sd: Int,
        val data: FloatArray,
        val rough: BooleanArray,
        val safeV: Float,
        val unclampedHighlight: Boolean,
    )

    private val cache = object : LinkedHashMap<Long, Table>(2, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Table>?): Boolean = size > 2
    }

    fun get(
        target: FloatArray,
        hd: Int,
        sd: Int,
        preserveHighlightHeadroom: Boolean,
    ): Table? {
        if (target.isEmpty() || hd <= 0 || sd <= 0) return null
        val key = keyOf(target, hd, sd, preserveHighlightHeadroom)
        synchronized(cache) { cache[key]?.let { return it } }
        val built = build(target, intArrayOf(hd, sd, 1), preserveHighlightHeadroom)
        synchronized(cache) { cache[key] = built }
        return built
    }

    private fun keyOf(t: FloatArray, hd: Int, sd: Int, preserve: Boolean): Long {
        var h = 1125899906842597L
        h = h * 31 + hd
        h = h * 31 + sd
        h = h * 31 + t.size
        h = h * 31 + BUILD_ROUNDS
        h = h * 31 + if (preserve) 1 else 0
        for (v in t) {
            h = h * 31 + java.lang.Float.floatToIntBits(v)
        }
        return h
    }

    private fun build(table: FloatArray, dims: IntArray, preserve: Boolean): Table {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        val data = FloatArray(GRID_H * GRID_S * 3)
        val rough = BooleanArray(GRID_H * GRID_S)

        runParallel(GRID_H, threads, preserve) { i, op ->
            val h = i * (6f / GRID_H)
            val base = i * GRID_S * 3
            val rgb = FloatArray(3)
            val hsv0 = FloatArray(3)
            val hsv1 = FloatArray(3)
            for (j in 0 until GRID_S) {
                FilmMath.hsvToRgb(h, j / (GRID_S - 1f), 0.5f, rgb)
                FilmMath.rgbToHsv(rgb[0], rgb[1], rgb[2], hsv0)
                op.invertInPlace(rgb, table, dims)
                FilmMath.rgbToHsv(rgb[0], rgb[1], rgb[2], hsv1)
                var dh = FilmMath.rem(hsv1[0] - hsv0[0] + 3f, 6f) - 3f
                if (dh.isNaN()) dh = 0f
                val sa = if (hsv1[1].isNaN()) hsv0[1] else hsv1[1]
                val vr = if (hsv0[2] > 1e-6f) hsv1[2] / hsv0[2] else 1f
                val o = base + j * 3
                data[o] = dh
                data[o + 1] = sa
                data[o + 2] = if (vr.isNaN() || vr <= 0f) 1f else vr
            }
        }

        runParallel(GRID_H, threads, preserve) { i, op ->
            val hCenter = i * (6f / GRID_H) + 3f / GRID_H
            val rgb = FloatArray(3)
            val hsv = FloatArray(3)
            val h1 = (i + 1) % GRID_H
            val h0 = i
            for (j in 0 until GRID_S - 1) {
                val sCenter = j / (GRID_S - 1f) + 0.5f / (GRID_S - 1f)
                FilmMath.hsvToRgb(hCenter, sCenter, 0.5f, rgb)
                op.invertInPlace(rgb, table, dims)
                FilmMath.rgbToHsv(rgb[0], rgb[1], rgb[2], hsv)
                val dhE = FilmMath.rem(hsv[0] - hCenter + 3f, 6f) - 3f
                val saE = hsv[1]
                val vrE = if (hsv[2] == 0f) 1f else hsv[2] / 0.5f
                val i00 = (h0 * GRID_S + j) * 3
                val i01 = (h0 * GRID_S + j + 1) * 3
                val i10 = (h1 * GRID_S + j) * 3
                val i11 = (h1 * GRID_S + j + 1) * 3
                val a0 = (data[i00] + data[i01] + data[i10] + data[i11]) * 0.25f
                val a1 = (data[i00 + 1] + data[i01 + 1] + data[i10 + 1] + data[i11 + 1]) * 0.25f
                val a2 = (data[i00 + 2] + data[i01 + 2] + data[i10 + 2] + data[i11 + 2]) * 0.25f
                val err = maxOf(abs(a0 - dhE), abs(a1 - saE), abs(a2 - vrE))
                if (err > TOL) rough[i * GRID_S + j] = true
            }
        }

        var vMin = Float.MAX_VALUE
        var vMax = 0f
        var k = 2
        while (k < table.size) {
            val v = table[k]
            if (v < vMin) vMin = v
            if (v > vMax) vMax = v
            k += 3
        }
        val safeV = if (vMax > 1e-6f) (vMin / vMax) * 0.999f else 0.999f
        return Table(GRID_H, GRID_S, data, rough, safeV.coerceIn(0f, 1f), preserve)
    }

    private fun runParallel(rows: Int, threads: Int, preserve: Boolean, body: (Int, HueSatOp) -> Unit) {
        if (threads <= 1) {
            val op = HueSatOp(preserve).apply { rounds = BUILD_ROUNDS }
            for (i in 0 until rows) body(i, op)
            return
        }
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val tasks = (0 until threads).map { t ->
                Callable {
                    val op = HueSatOp(preserve).apply { rounds = BUILD_ROUNDS }
                    var i = t
                    while (i < rows) {
                        body(i, op)
                        i += threads
                    }
                }
            }
            pool.invokeAll(tasks).forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    fun applyInPlace(
        rgb: FloatArray,
        inv: Table,
        hsv: FloatArray,
        out: FloatArray,
        fallback: (FloatArray) -> Unit,
    ) {
        var r = rgb[0]
        var g = rgb[1]
        var b = rgb[2]
        if (r < 0f) r = 0f
        if (g < 0f) g = 0f
        if (b < 0f) b = 0f
        FilmMath.rgbToHsv(r, g, b, hsv)
        val hue = hsv[0]
        val sat = hsv[1]
        val value = hsv[2]

        val hd = inv.hd
        val sd = inv.sd
        val hs = hue * (hd / 6f)
        val hf0 = floor(hs)
        var h0 = hf0.toInt() % hd
        if (h0 < 0) h0 += hd
        val hf = hs - hf0
        val h1 = (h0 + 1) % hd
        val ss = sat * (sd - 1f)
        var s0 = floor(ss).toInt()
        if (s0 < 0) s0 = 0
        if (s0 > sd - 2) s0 = sd - 2
        if (s0 < 0) s0 = 0
        val sf = ss - s0

        if ((!inv.unclampedHighlight && value >= inv.safeV) || value <= 1e-5f || inv.rough[h0 * sd + s0]) {
            rgb[0] = r; rgb[1] = g; rgb[2] = b
            fallback(rgb)
            return
        }

        val i00 = (h0 * sd + s0) * 3
        val i01 = (h0 * sd + s0 + 1) * 3
        val i10 = (h1 * sd + s0) * 3
        val i11 = (h1 * sd + s0 + 1) * 3
        val d = inv.data
        val w00 = (1f - hf) * (1f - sf)
        val w01 = (1f - hf) * sf
        val w10 = hf * (1f - sf)
        val w11 = hf * sf
        val dh = d[i00] * w00 + d[i01] * w01 + d[i10] * w10 + d[i11] * w11
        var ns = d[i00 + 1] * w00 + d[i01 + 1] * w01 + d[i10 + 1] * w10 + d[i11 + 1] * w11
        val vr = d[i00 + 2] * w00 + d[i01 + 2] * w01 + d[i10 + 2] * w10 + d[i11 + 2] * w11
        if (ns < 0f) ns = 0f
        if (ns > 1f) ns = 1f
        FilmMath.hsvToRgb(FilmMath.rem6(hue + dh), ns, value * (if (abs(vr) < 1e-6f) 1f else vr), out)
        rgb[0] = out[0]
        rgb[1] = out[1]
        rgb[2] = out[2]
    }
}
