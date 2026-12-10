package com.galleryai.film

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * OPPO 大师模式（Find X9 Ultra）的数值内核 —— 逐函数对齐 `anycam/engines/oppo.py`。
 *
 * 三块：
 * 1. **ProProc 编码**：线性 → 16-bit code（内置 gamma 表 + cap 截断；lux 混合支路也保留了）。
 * 2. **BasicTone**：6 槽 LMT 按 (avg_luma, bright/dark ratio) 取权重，再对 64³ 立方做三线性查表。
 * 3. **HDRTransform（processMasterV2）SDR 支路**：HLG→SDR 的局部色调映射（引导滤波 + 区域重采样）。
 *
 * 纯 Kotlin（无 Android 依赖），单测用 `app/src/test/resources/oppo` 下的 .npy 金标准逐值比对。
 */
internal object OppoKernel {

    /** 矩形窗（与 AnyCam `_box` 逐位一致，默认）。 */
    const val KERNEL_BOX = 0

    /** 二项式级联（[1,2,1]/4 反复作用，近似高斯），边缘比方窗柔和、无方块感。 */
    const val KERNEL_GAUSSIAN = 1

    private const val HLG_A = 0.17883277f
    private const val HLG_B = 0.28466892f
    private const val HLG_C = 0.55991073f
    private const val W601_R = 0.299f
    private const val W601_G = 0.587f
    private const val W601_B = 0.114f
    private const val W2100_R = 0.2627f
    private const val W2100_G = 0.6780f
    private const val W2100_B = 0.0593f
    private const val EPS23 = 8.388608E-7f // 2^-23

    // ------------------------------------------------------------ 传递函数

    internal fun hlgEotf(v: Float): Float =
        if (v <= 0.5f) v * v * (1f / 3f)
        else (kotlin.math.exp((v - HLG_C) / HLG_A) + HLG_B) / 12f

    /** processMasterV2 用的 sRGB OETF（常数与 AnyCam 一致，和标准 1.055 略差）。 */
    fun srgbOetfHdrt(v: Float): Float {
        if (v < 0.0030412825601275209f) return v * 12.92f
        val x = v.coerceAtLeast(0f)
        return x.pow(1f / 2.4f) * 1.0550107189475866f - 0.0550107189475866f
    }

    fun srgbEotfHdrt(e: Float): Float {
        if (e <= 0.04045f) return e / 12.92f
        return ((e + 0.0550107189475866f) / 1.0550107189475866f).coerceAtLeast(0f).pow(2.4f)
    }

    private fun y601(r: Float, g: Float, b: Float) = r * W601_R + g * W601_G + b * W601_B

    // ------------------------------------------------------------ ProProc

    /**
     * `_encode_main_t`：线性 → code。
     * @param luxBlend lux > lux_thr 时的色度混合支路（默认关闭）
     */
    fun encodeMain(
        lin: FloatArray,
        count: Int,
        builtin: FloatArray,
        cap: Float,
        luxBlend: Boolean,
        out: FloatArray = FloatArray(count * 3),
    ): FloatArray {
        for (i in 0 until count) {
            val o = i * 3
            val r = lin[o].coerceIn(0f, 1f)
            val g = lin[o + 1].coerceIn(0f, 1f)
            val b = lin[o + 2].coerceIn(0f, 1f)
            val ir = builtin[(r * 65535f).toInt().coerceIn(0, 65535)]
            val ig = builtin[(g * 65535f).toInt().coerceIn(0, 65535)]
            val ib = builtin[(b * 65535f).toInt().coerceIn(0, 65535)]
            if (!luxBlend) {
                out[o] = ir.coerceAtMost(cap)
                out[o + 1] = ig.coerceAtMost(cap)
                out[o + 2] = ib.coerceAtMost(cap)
                continue
            }
            // proproc_rgb_p010_pixel_u16 的 luxIndex 色度混合（`_encode_main_t` 的 lux_blend 支路）
            val mn = min(r, min(g, b))
            val md = max(min(r, g), min(max(r, g), b))
            val spread = (md - mn).coerceIn(0f, 1f) + 1e-9f
            val gray = y601(r, g, b)
            val g1 = builtin[(gray * 65535f).toInt().coerceIn(0, 65535)]
            val scale = g1 / gray.pow(1f / 2.2f).coerceIn(1e-9f, 1f)
            out[o] = luxMix(r, ir, spread, scale, cap)
            out[o + 1] = luxMix(g, ig, spread, scale, cap)
            out[o + 2] = luxMix(b, ib, spread, scale, cap)
        }
        return out
    }

    private fun luxMix(v: Float, ori: Float, spread: Float, scale: Float, cap: Float): Float {
        val d = (1f - (0.01f - v).coerceIn(0f, 0.01f) * 90f).coerceIn(0f, 1f)
        val w = spread.pow(d * d * d)
        val gv = (v.pow(1f / 2.2f) * scale).coerceIn(0f, 1f)
        return (ori * (1f - w) + gv * w).coerceAtMost(cap)
    }

    /** `builtin` 的反函数（code → 线性），供 AEC 统计用；与 np.interp 同式。 */
    fun decodeMain(code: Float, builtin: FloatArray): Float {
        // builtin 单调递增：二分找区间后线性插值
        var lo = 0
        var hi = 65536 - 1
        if (code <= builtin[0]) return 0f
        if (code >= builtin[hi]) return 1f
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (builtin[mid] <= code) lo = mid else hi = mid
        }
        val a = builtin[lo]
        val b = builtin[lo + 1]
        val t = if (b > a) (code - a) / (b - a) else 0f
        return (lo + t) / 65535f
    }

    // ------------------------------------------------------------ TriggerBIN

    fun triggerLmtWeights(avgLuma: Float, ratio: Float, trigX: FloatArray, trigY: FloatArray): FloatArray {
        val x = avgLuma * 10f + 0.5f
        val y = ratio * 10f + 0.5f
        val x0 = trigX[0]
        val x1 = trigX[1]
        val wx = ((x - x0) / (x1 - x0)).coerceIn(0f, 1f)
        val y0 = trigY[0]
        val y1 = trigY[1]
        val y2 = trigY[2]
        val y3 = trigY[3]
        val wy = when {
            y <= y0 -> 0f
            y < y1 -> (y - y0) / (y1 - y0)
            y <= y2 -> 1f
            y < y3 -> 1f + (y - y2) / (y3 - y2)
            else -> 2f
        }
        val c0 = min(floor(wy).toInt(), 1)
        val fc = wy - c0
        val w = FloatArray(6)
        w[c0] = (1f - wx) * (1f - fc)
        w[c0 + 1] = (1f - wx) * fc
        w[3 + c0] = wx * (1f - fc)
        w[3 + c0 + 1] = wx * fc
        return w
    }

    // ------------------------------------------------------------ LMT

    /** 6 槽加权求和（布局 `[slot][c][b][g][r]`），返回 `3×n³` float。 */
    fun composeLmt(slots: FloatArray, slotsCount: Int, n: Int, weights: FloatArray): FloatArray {
        val vol = n * n * n
        val out = FloatArray(3 * vol)
        for (s in 0 until slotsCount) {
            val w = weights[s]
            if (w == 0f) continue
            val base = s * 3 * vol
            for (i in 0 until 3 * vol) out[i] += slots[base + i] * w
        }
        return out
    }

    /** `_blend_grid_3x3`：9 张 16³ 表在 [-100, 100]² 上双线性（axis1 = 行，axis2 = 列）。 */
    fun blendGrid3x3(tables: ShortArray, axis1: Float, axis2: Float): FloatArray {
        val vol = 3 * 16 * 16 * 16
        fun pos(v: Float): Pair<Int, Float> {
            val u = v.coerceIn(-100f, 100f) / 100f + 1f
            val i0 = if (u < 1f) 0 else 1
            return i0 to (u - i0)
        }
        val (r0, fr) = pos(axis1)
        val (c0, fc) = pos(axis2)
        val r1 = min(r0 + 1, 2)
        val c1 = min(c0 + 1, 2)
        val w00 = (1f - fr) * (1f - fc)
        val w01 = (1f - fr) * fc
        val w10 = fr * (1f - fc)
        val w11 = fr * fc
        val out = FloatArray(vol)
        fun t(k: Int, i: Int) = java.lang.Float.float16ToFloat(tables[k * vol + i])
        for (i in 0 until vol) {
            out[i] = w00 * t(r0 * 3 + c0, i) + w01 * t(r0 * 3 + c1, i) +
                w10 * t(r1 * 3 + c0, i) + w11 * t(r1 * 3 + c1, i)
        }
        return out
    }

    /**
     * `_compose_basictone_lut`：LMT 6 槽加权，再把 64³ 格点依次过 SC（饱和 × 影调）与
     * CWCM（冷暖 × 色调）两张 16³ 表。
     */
    fun composeBasicTone(
        slots: FloatArray, weights: FloatArray, sc: ShortArray, cwcm: ShortArray,
        tone: Float, saturation: Float, warmth: Float, tint: Float,
    ): FloatArray {
        val n = 64
        val vol = n * n * n
        val lmt = composeLmt(slots, 6, n, weights)
        val useSc = abs(tone) >= 1e-4f || abs(saturation) >= 1e-4f
        val useCw = abs(warmth) >= 1e-4f || abs(tint) >= 1e-4f
        if (!useSc && !useCw) return lmt
        val pts = FloatArray(vol * 3)
        for (i in 0 until vol) {
            pts[i * 3] = lmt[i]
            pts[i * 3 + 1] = lmt[vol + i]
            pts[i * 3 + 2] = lmt[2 * vol + i]
        }
        val tmp = FloatArray(vol * 3)
        var cur = pts
        if (useSc) {
            trilinear(blendGrid3x3(sc, saturation, tone), 16, cur, vol, tmp)
            cur = tmp.copyOf()
        }
        if (useCw) {
            trilinear(blendGrid3x3(cwcm, warmth, tint), 16, cur, vol, tmp)
            cur = tmp
        }
        val out = FloatArray(3 * vol)
        for (i in 0 until vol) {
            out[i] = cur[i * 3]
            out[vol + i] = cur[i * 3 + 1]
            out[2 * vol + i] = cur[i * 3 + 2]
        }
        return out
    }

    /** `np.percentile` 的默认线性插值。[sorted] 已升序。 */
    fun percentile(sorted: FloatArray, q: Float): Float {
        if (sorted.isEmpty()) return 0f
        val pos = (sorted.size - 1) * q / 100f
        val lo = floor(pos).toInt().coerceIn(0, sorted.size - 1)
        val hi = (lo + 1).coerceAtMost(sorted.size - 1)
        val f = pos - lo
        return sorted[lo] * (1f - f) + sorted[hi] * f
    }

    /**
     * 三线性查表：lut 布局 `[c][b][g][r]`（与 torch 的 N,C,D,H,W 一致）。
     * @param pts 展平 `[n*3]`，取值 0..1
     */
    fun trilinear(lut: FloatArray, n: Int, pts: FloatArray, count: Int, out: FloatArray): FloatArray {
        val vol = n * n * n
        for (i in 0 until count) {
            val o = i * 3
            // torch grid_sample align_corners=True: 坐标 = 值*2-1，映射回 [0, n-1]
            val fx = pts[o].coerceIn(0f, 1f) * (n - 1)
            val fy = pts[o + 1].coerceIn(0f, 1f) * (n - 1)
            val fz = pts[o + 2].coerceIn(0f, 1f) * (n - 1)
            val x0 = floor(fx).toInt().coerceIn(0, n - 2)
            val y0 = floor(fy).toInt().coerceIn(0, n - 2)
            val z0 = floor(fz).toInt().coerceIn(0, n - 2)
            val tx = fx - x0
            val ty = fy - y0
            val tz = fz - z0
            val x1 = x0 + 1
            val y1 = y0 + 1
            val z1 = z0 + 1
            for (c in 0 until 3) {
                val cb = c * vol
                val i000 = cb + (z0 * n + y0) * n + x0
                val i100 = cb + (z0 * n + y0) * n + x1
                val i010 = cb + (z0 * n + y1) * n + x0
                val i110 = cb + (z0 * n + y1) * n + x1
                val i001 = cb + (z1 * n + y0) * n + x0
                val i101 = cb + (z1 * n + y0) * n + x1
                val i011 = cb + (z1 * n + y1) * n + x0
                val i111 = cb + (z1 * n + y1) * n + x1
                val c00 = lut[i000] * (1 - tx) + lut[i100] * tx
                val c10 = lut[i010] * (1 - tx) + lut[i110] * tx
                val c01 = lut[i001] * (1 - tx) + lut[i101] * tx
                val c11 = lut[i011] * (1 - tx) + lut[i111] * tx
                val c0 = c00 * (1 - ty) + c10 * ty
                val c1 = c01 * (1 - ty) + c11 * ty
                out[o + c] = c0 * (1 - tz) + c1 * tz
            }
        }
        return out
    }

    // ------------------------------------------------------------ HDRTransform

    /**
     * processMasterV2 的 SDR 支路。
     *
     * @param small 已经 area 重采样到 ~1K 的 HLG 图（`3×sh×sw`，按通道分离的数组数组）
     * @return 小图上的系数 (a, b)，按 `out = a*hlg + b` 作用到全分辨率
     */
    fun hdrtCoefficients(
        smallR: FloatArray,
        smallG: FloatArray,
        smallB: FloatArray,
        sw: Int,
        sh: Int,
        toneCurve: FloatArray,
        kernel: Int = KERNEL_BOX,
    ): Pair<FloatArray, FloatArray> {
        val n = sw * sh
        val linR = FloatArray(n)
        val linG = FloatArray(n)
        val linB = FloatArray(n)
        for (i in 0 until n) {
            linR[i] = hlgEotf(smallR[i])
            linG[i] = hlgEotf(smallG[i])
            linB[i] = hlgEotf(smallB[i])
        }
        val covert = FloatArray(n)
        val tone = FloatArray(n)
        val colorR = FloatArray(n)
        val colorG = FloatArray(n)
        val colorB = FloatArray(n)
        for (i in 0 until n) {
            covert[i] = y601(srgbOetfHdrt(linR[i]), srgbOetfHdrt(linG[i]), srgbOetfHdrt(linB[i]))
            val ir = (floor(smallR[i] * 1023f + 0.5f)).toInt().coerceIn(0, 1023)
            val ig = (floor(smallG[i] * 1023f + 0.5f)).toInt().coerceIn(0, 1023)
            val ib = (floor(smallB[i] * 1023f + 0.5f)).toInt().coerceIn(0, 1023)
            tone[i] = y601(toneCurve[ir], toneCurve[ig], toneCurve[ib])

            val ootf = (linR[i] * W2100_R + linG[i] * W2100_G + linB[i] * W2100_B).coerceAtLeast(0f)
            val p = ootf.pow(0.2f)
            val dr = srgbOetfHdrt((linR[i] * p).coerceIn(0f, 1f))
            val dg = srgbOetfHdrt((linG[i] * p).coerceIn(0f, 1f))
            val db = srgbOetfHdrt((linB[i] * p).coerceIn(0f, 1f))
            val denom = y601(dr, dg, db).coerceIn(0f, 1f) + EPS23
            colorR[i] = dr / denom
            colorG[i] = dg / denom
            colorB[i] = db / denom
        }

        val cg1 = avgPool2(guided(covert, covert, sw, sh, 7, 0.1f, kernel = kernel), sw, sh)
        val cg1w = cg1.w
        val cg1h = cg1.h
        val tg1 = avgPool2(guided(tone, tone, sw, sh, 7, 0.1f, kernel = kernel), sw, sh)
        val cg1Up = resizeBilinear(cg1.data, cg1w, cg1h, sw, sh)
        val lap = FloatArray(n) { covert[it] - cg1Up[it] }

        var mask = FloatArray(cg1w * cg1h) { 1f - ((tg1.data[it] - 0.84f) * 6.25f).coerceIn(0f, 1f) }
        mask = guided(mask, cg1.data, cg1w, cg1h, 11, 0.01f, kernel = kernel).also { g -> for (i in g.indices) g[i] = g[i].coerceIn(0f, 1f) }

        val coarse = FloatArray(cg1w * cg1h) {
            val t = tg1.data[it]
            val m = mask[it]
            t.pow(1.5f) * (1f - m) + t * m
        }
        var coarseGain = FloatArray(cg1w * cg1h) {
            (coarse[it] / (cg1.data[it] + EPS23)).coerceIn(0.99f, 3f)
        }
        coarseGain = guided(coarseGain, cg1.data, cg1w, cg1h, 11, 1e-4f, kernel = kernel).also { g ->
            for (i in g.indices) g[i] = g[i].coerceIn(0.99f, 3f)
        }
        val coarse2 = FloatArray(cg1w * cg1h) { (cg1.data[it] * coarseGain[it]).coerceIn(0f, 1f) }
        val detailScaleSmall = FloatArray(cg1w * cg1h) { 1f + 2f * (coarseGain[it] - 1f) }
        val coarseUp = resizeBilinear(coarse2, cg1w, cg1h, sw, sh)
        val detailUp = resizeBilinear(detailScaleSmall, cg1w, cg1h, sw, sh)
        val rebuilt = FloatArray(n) { coarseUp[it] + lap[it] * detailUp[it] }
        var gain = FloatArray(n) { (rebuilt[it] / (covert[it] + EPS23)).coerceIn(0.99f, 3f) }
        gain = guided(gain, covert, sw, sh, 11, 1e-4f, kernel = kernel).also { g ->
            for (i in g.indices) g[i] = g[i].coerceIn(0.99f, 3f)
        }
        val targetR = FloatArray(n)
        val targetG = FloatArray(n)
        val targetB = FloatArray(n)
        for (i in 0 until n) {
            val luma = (covert[i] * gain[i]).coerceIn(0f, 1f)
            targetR[i] = (luma * colorR[i]).coerceIn(0f, 1f)
            targetG[i] = (luma * colorG[i]).coerceIn(0f, 1f)
            targetB[i] = (luma * colorB[i]).coerceIn(0f, 1f)
        }
        // coefficients(target, hdr, 3, 1e-7, reflect101=True)：对每通道独立做
        val aR = FloatArray(n)
        val aG = FloatArray(n)
        val aB = FloatArray(n)
        val bR = FloatArray(n)
        val bG = FloatArray(n)
        val bB = FloatArray(n)
        coefficientsInto(targetR, smallR, sw, sh, 3, 1e-7f, true, aR, bR, kernel)
        coefficientsInto(targetG, smallG, sw, sh, 3, 1e-7f, true, aG, bG, kernel)
        coefficientsInto(targetB, smallB, sw, sh, 3, 1e-7f, true, aB, bB, kernel)
        return Pair(interleave3(aR, aG, aB, n), interleave3(bR, bG, bB, n))
    }

    /**
     * `_apply_hdrt_region`：全分辨率上按 `a*hlg + b` 逐像素（系数来自小图，双线性放大）。
     * [hlgR]/[hlgG]/[hlgB] 只含这条 strip（`rows × fullW`），[top] 是它在整幅里的行号。
     */
    fun applyHdrtRegion(
        hlgR: FloatArray, hlgG: FloatArray, hlgB: FloatArray,
        fullW: Int, fullH: Int, top: Int, rows: Int,
        aSmall: FloatArray, bSmall: FloatArray, smallW: Int, smallH: Int,
        out: FloatArray,
    ) {
        for (y in 0 until rows) {
            val gy = ((top + y + 0.5f) * 2f / fullH) - 1f
            for (x in 0 until fullW) {
                val gx = ((x + 0.5f) * 2f / fullW) - 1f
                for (c in 0 until 3) {
                    val a = sampleBilinear(aSmall, smallW, smallH, c, gx, gy)
                    val b = sampleBilinear(bSmall, smallW, smallH, c, gx, gy)
                    val h = when (c) {
                        0 -> hlgR[y * fullW + x]
                        1 -> hlgG[y * fullW + x]
                        else -> hlgB[y * fullW + x]
                    }
                    out[((y * fullW + x) * 3) + c] = (a * h + b).coerceIn(0f, 1f)
                }
            }
        }
    }

    // ------------------------------------------------------------ GainMap (Ultra HDR)

    /** `HDR_REF_SCALE`：1000/203，把参考白 0.75 归一到 1.0。 */
    private const val HDR_REF_SCALE = 1000f / 203f

    /** `GAIN_MAP_FACTOR = log(5)`；增益图存 log(ratio)/factor，上限即 5× 动态范围。 */
    private const val GAIN_MAP_FACTOR = 1.6094379124341003f

    /**
     * `_hlg_to_hdr_linear_t`：HLG P3 编码 → Display P3 线性（HDR，参考白归一）。
     */
    fun hlgToHdrLinear(hr: Float, hg: Float, hb: Float, out: FloatArray) {
        val lr = hlgEotf(hr)
        val lg = hlgEotf(hg)
        val lb = hlgEotf(hb)
        val y = (lr * W2100_R + lg * W2100_G + lb * W2100_B).coerceAtLeast(0f)
        val p = y.pow(0.2f) * HDR_REF_SCALE
        out[0] = lr * p
        out[1] = lg * p
        out[2] = lb * p
    }

    /**
     * 一条 strip 的 GainMap：2×2 线性平均后取 HDR/SDR 比值的对数，量化到 0..255。
     *
     * 与 `processMasterV2` 的 uhdr 支路同式（`out_space = "srgb"`）：
     * HDR 线性（P3→sRGB）与 SDR 线性（P3→sRGB）各自 2×2 平均，再逐通道相除。
     *
     * @param sdrP3 strip 的 SDR 值（P3，sRGB 编码域，HWC 布局，长度 rows*width*3）
     * @param out 半分辨率输出（RGB 三通道交错，长度 (rows/2)*(width/2)*3）
     */
    fun gainmapStrip(
        hlgR: FloatArray,
        hlgG: FloatArray,
        hlgB: FloatArray,
        width: Int,
        top: Int,
        rows: Int,
        sdrP3: FloatArray,
        p3ToSrgb: FloatArray,
        out: ByteArray,
        outW: Int,
    ) {
        val hdr = FloatArray(3)
        val sdrLin = FloatArray(3)
        val hdrSum = FloatArray(3)
        val sdrSum = FloatArray(3)
        val halfRows = rows / 2
        for (hy in 0 until halfRows) {
            for (hx in 0 until outW) {
                hdrSum[0] = 0f; hdrSum[1] = 0f; hdrSum[2] = 0f
                sdrSum[0] = 0f; sdrSum[1] = 0f; sdrSum[2] = 0f
                for (dy in 0 until 2) {
                    val y = hy * 2 + dy
                    val gRow = (top + y) * width
                    val sRow = (y * width) * 3
                    for (dx in 0 until 2) {
                        val x = hx * 2 + dx
                        hlgToHdrLinear(hlgR[gRow + x], hlgG[gRow + x], hlgB[gRow + x], hdr)
                        val o = sRow + x * 3
                        val sr = srgbEotfHdrt(sdrP3[o])
                        val sg = srgbEotfHdrt(sdrP3[o + 1])
                        val sb = srgbEotfHdrt(sdrP3[o + 2])
                        sdrLin[0] = p3ToSrgb[0] * sr + p3ToSrgb[1] * sg + p3ToSrgb[2] * sb
                        sdrLin[1] = p3ToSrgb[3] * sr + p3ToSrgb[4] * sg + p3ToSrgb[5] * sb
                        sdrLin[2] = p3ToSrgb[6] * sr + p3ToSrgb[7] * sg + p3ToSrgb[8] * sb
                        for (c in 0 until 3) {
                            val h = p3ToSrgb[c * 3] * hdr[0] + p3ToSrgb[c * 3 + 1] * hdr[1] + p3ToSrgb[c * 3 + 2] * hdr[2]
                            hdrSum[c] += if (h > 0f) h else 0f
                            val s = if (sdrLin[c] > 0f) sdrLin[c] else 0f
                            sdrSum[c] += s
                        }
                    }
                }
                val o = (hy * outW + hx) * 3
                for (c in 0 until 3) {
                    val h = hdrSum[c] * 0.25f
                    val s = sdrSum[c] * 0.25f
                    val ratio = h / (if (s > 1e-6f) s else 1e-6f)
                    val v = (kotlin.math.ln(if (ratio > 1e-6f) ratio else 1e-6f) / GAIN_MAP_FACTOR)
                        .coerceIn(0f, 1f)
                    out[o + c] = (v * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
                }
            }
        }
    }

    // ------------------------------------------------------------ 基础算子

    private class Plane(val data: FloatArray, val w: Int, val h: Int)

    private fun avgPool2(src: FloatArray, w: Int, h: Int): Plane {
        val ow = w / 2
        val oh = h / 2
        val out = FloatArray(ow * oh)
        for (y in 0 until oh) {
            for (x in 0 until ow) {
                val i = (y * 2) * w + x * 2
                out[y * ow + x] = (src[i] + src[i + 1] + src[i + w] + src[i + w + 1]) * 0.25f
            }
        }
        return Plane(out, ow, oh)
    }

    private fun padIndex(v: Int, n: Int, reflect101: Boolean): Int = when {
        v < 0 -> if (reflect101) -v else -v - 1
        v >= n -> if (reflect101) 2 * n - 2 - v else 2 * n - 1 - v
        else -> v
    }

    private fun box(src: FloatArray, w: Int, h: Int, size: Int, reflect101: Boolean): FloatArray {
        val r = size / 2
        val out = FloatArray(w * h)
        val inv = 1f / (size * size)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var acc = 0f
                for (dy in -r..r) {
                    val yy = padIndex(y + dy, h, reflect101)
                    val row = yy * w
                    for (dx in -r..r) {
                        acc += src[row + padIndex(x + dx, w, reflect101)]
                    }
                }
                out[y * w + x] = acc * inv
            }
        }
        return out
    }

    /**
     * 引导滤波用的低通：`KERNEL_BOX` 走矩形窗，`KERNEL_GAUSSIAN` 走二项式级联。
     *
     * 二项式级联的等效 sigma ≈ sqrt(passes/2)，`passes = size/2 + 1` 时与同尺寸方窗接近
     * （方窗 sigma = size/√12）。级联是分离式横+纵，复杂度 O(passes·N)，不随半径线性增长。
     */
    private fun blur(
        src: FloatArray,
        w: Int,
        h: Int,
        size: Int,
        reflect101: Boolean,
        kernel: Int,
    ): FloatArray {
        if (kernel != KERNEL_GAUSSIAN) return box(src, w, h, size, reflect101)
        val passes = maxOf(1, (size - 1) / 2 + 1)
        var cur = src
        repeat(passes) { cur = binomial(cur, w, h, reflect101) }
        return if (cur === src) src.copyOf() else cur
    }

    /** 一次 [1,2,1]/4 分离卷积（横 → 纵），边界与 `box` 同规则。 */
    private fun binomial(src: FloatArray, w: Int, h: Int, reflect101: Boolean): FloatArray {
        val tmp = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val a = src[row + padIndex(x - 1, w, reflect101)]
                val c = src[row + padIndex(x + 1, w, reflect101)]
                tmp[row + x] = (a + 2f * src[row + x] + c) * 0.25f
            }
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val up = padIndex(y - 1, h, reflect101) * w
            val dn = padIndex(y + 1, h, reflect101) * w
            val row = y * w
            for (x in 0 until w) {
                out[row + x] = (tmp[up + x] + 2f * tmp[row + x] + tmp[dn + x]) * 0.25f
            }
        }
        return out
    }

    private fun guided(
        src: FloatArray, guide: FloatArray, w: Int, h: Int, size: Int, eps: Float,
        reflect101: Boolean = false, kernel: Int = KERNEL_BOX,
    ): FloatArray {
        val mi = blur(guide, w, h, size, reflect101, kernel)
        val mp = blur(src, w, h, size, reflect101, kernel)
        val gg = FloatArray(w * h) { guide[it] * guide[it] }
        val gs = FloatArray(w * h) { guide[it] * src[it] }
        val varG = blur(gg, w, h, size, reflect101, kernel)
        val covG = blur(gs, w, h, size, reflect101, kernel)
        val a = FloatArray(w * h) { covG[it].let { c -> (c - mi[it] * mp[it]) / (varG[it] - mi[it] * mi[it] + eps) } }
        val b = FloatArray(w * h) { mp[it] - a[it] * mi[it] }
        val ba = blur(a, w, h, size, reflect101, kernel)
        val bb = blur(b, w, h, size, reflect101, kernel)
        return FloatArray(w * h) { ba[it] * guide[it] + bb[it] }
    }

    private fun coefficientsInto(
        target: FloatArray, guide: FloatArray, w: Int, h: Int, size: Int, eps: Float,
        reflect101: Boolean, aOut: FloatArray, bOut: FloatArray, kernel: Int = KERNEL_BOX,
    ) {
        val mi = blur(guide, w, h, size, reflect101, kernel)
        val mp = blur(target, w, h, size, reflect101, kernel)
        val gg = FloatArray(w * h) { guide[it] * guide[it] }
        val gs = FloatArray(w * h) { guide[it] * target[it] }
        val varG = blur(gg, w, h, size, reflect101, kernel)
        val covG = blur(gs, w, h, size, reflect101, kernel)
        for (i in 0 until w * h) {
            val a = (covG[i] - mi[i] * mp[i]) / (varG[i] - mi[i] * mi[i] + eps)
            aOut[i] = a
            bOut[i] = mp[i] - a * mi[i]
        }
    }

    private fun interleave3(r: FloatArray, g: FloatArray, b: FloatArray, n: Int): FloatArray {
        val out = FloatArray(n * 3)
        for (i in 0 until n) {
            out[i * 3] = r[i]
            out[i * 3 + 1] = g[i]
            out[i * 3 + 2] = b[i]
        }
        return out
    }

    /** torch `F.interpolate(..., align_corners=False)` 的双线性等价实现。 */
    fun resizeBilinear(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        if (sw == dw && sh == dh) return src.copyOf()
        val out = FloatArray(dw * dh)
        val sx = sw.toFloat() / dw
        val sy = sh.toFloat() / dh
        for (y in 0 until dh) {
            val fy = ((y + 0.5f) * sy - 0.5f).coerceIn(0f, (sh - 1).toFloat())
            val y0 = floor(fy).toInt().coerceAtMost(sh - 1)
            val y1 = min(y0 + 1, sh - 1)
            val ty = fy - y0
            for (x in 0 until dw) {
                val fx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, (sw - 1).toFloat())
                val x0 = floor(fx).toInt().coerceAtMost(sw - 1)
                val x1 = min(x0 + 1, sw - 1)
                val tx = fx - x0
                val c00 = src[y0 * sw + x0]
                val c10 = src[y0 * sw + x1]
                val c01 = src[y1 * sw + x0]
                val c11 = src[y1 * sw + x1]
                val c0 = c00 * (1 - tx) + c10 * tx
                val c1 = c01 * (1 - tx) + c11 * tx
                out[y * dw + x] = c0 * (1 - ty) + c1 * ty
            }
        }
        return out
    }

    private fun sampleBilinear(plane: FloatArray, w: Int, h: Int, c: Int, gx: Float, gy: Float): Float {
        // grid_sample 坐标 -1..1，align_corners=False（与 Python 的 _apply_hdrt_region 一致）
        val fx = ((gx + 1f) * 0.5f * w) - 0.5f
        val fy = ((gy + 1f) * 0.5f * h) - 0.5f
        val x0 = floor(fx).toInt().coerceIn(-1, w - 1)
        val y0 = floor(fy).toInt().coerceIn(-1, h - 1)
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val tx = fx - floor(fx)
        val ty = fy - floor(fy)
        fun at(x: Int, y: Int): Float {
            val cx = x.coerceIn(0, w - 1)
            val cy = y.coerceIn(0, h - 1)
            return plane[(cy * w + cx) * 3 + c]
        }
        val c00 = at(x0, y0)
        val c10 = at(x1, y0)
        val c01 = at(x0, y1)
        val c11 = at(x1, y1)
        val c0 = c00 * (1 - tx) + c10 * tx
        val c1 = c01 * (1 - tx) + c11 * tx
        return c0 * (1 - ty) + c1 * ty
    }

    /**
     * `_area`：按覆盖率（累加和线性插值）的面积重采样，与 AnyCam 的 `_area` 同式。
     * 注意不是"整数格平均"——它对每个输出像素取 `[p0,p1)` 的积分再除以宽度。
     */
    fun areaResize(
        srcR: FloatArray, srcG: FloatArray, srcB: FloatArray,
        sw: Int, sh: Int, dw: Int, dh: Int,
    ): Triple<FloatArray, FloatArray, FloatArray> {
        fun one(src: FloatArray): FloatArray {
            val tmp = FloatArray(dw * sh)
            for (y in 0 until sh) {
                val prefix = DoubleArray(sw + 1)
                for (x in 0 until sw) prefix[x + 1] = prefix[x] + src[y * sw + x]
                for (x in 0 until dw) {
                    val p0 = x.toDouble() * sw / dw
                    val p1 = (x + 1).toDouble() * sw / dw
                    tmp[y * dw + x] = ((integ(prefix, p1) - integ(prefix, p0)) / (p1 - p0)).toFloat()
                }
            }
            val out = FloatArray(dw * dh)
            for (x in 0 until dw) {
                val prefix = DoubleArray(sh + 1)
                for (y in 0 until sh) prefix[y + 1] = prefix[y] + tmp[y * dw + x]
                for (y in 0 until dh) {
                    val p0 = y.toDouble() * sh / dh
                    val p1 = (y + 1).toDouble() * sh / dh
                    out[y * dw + x] = ((integ(prefix, p1) - integ(prefix, p0)) / (p1 - p0)).toFloat()
                }
            }
            return out
        }
        return Triple(one(srcR), one(srcG), one(srcB))
    }

    /** 累加和的线性插值（对应 `prefix[lo]*(1-frac)+prefix[hi]*frac`）。 */
    private fun integ(prefix: DoubleArray, pos: Double): Double {
        val n = prefix.size - 1
        val clamped = pos.coerceIn(0.0, n.toDouble())
        var lo = clamped.toInt()
        if (lo > n) lo = n
        val frac = clamped - lo
        val hi = (lo + 1).coerceAtMost(n)
        return prefix[lo] * (1.0 - frac) + prefix[hi] * frac
    }
}
