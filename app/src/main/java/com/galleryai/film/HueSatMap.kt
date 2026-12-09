package com.galleryai.film

/**
 * Adobe `ProfileHueSatMap` 的正向施加与伪逆（2.5D HSV 查表）。
 *
 * 表布局：dims = (hue, sat, value)，存储序 **hue 最慢 → sat → value 最快**，
 * 每格 3 个 float = (色相偏移°, 饱和倍率, 明度倍率)，
 * 扁平索引 `((vi * hd + hi) * sd + si) * 3`。
 *
 * 默认对齐 `anythingfuji/gpu_engine.py` 的 `apply_hsm_t` / `inverse_hsm_t`：
 *  - 色相偏移单位是**度**，写入时 `/60` 转回 [0,6) 色相环；
 *  - 饱和/明度是**倍率**；正向把 s、v 各夹到 [0,1]，伪逆迭代的中间态 v 不夹；
 *  - 双光源（StdA/D65）由调用方先按 CCT 权重混合成一张表，这里只吃混合结果。
 *
 * **伪逆为什么要迭代**：正表在饱和度高时把多个输入压到 s=1（多对一），反函数没有唯一解。
 * 这里在 HSV 空间做不动点迭代求保守原像：16 轮 p95 残差 0.035 ΔE00、p99 0.083；
 * 8 轮 p95 0.2（肉眼不可见）、24 轮 p99 0.022 但算力翻半，所以默认 16 轮。
 *
 * **线程模型**：`HueSatOp` 持有 scratch，非线程安全。每个工作线程各建一个实例
 * （`FilmEngine` 按线程持有），不要用共享单例——否则并发渲染会互相踩中间量。
 */
class HueSatOp(private val preserveHighlightHeadroom: Boolean = false) {

    /** 默认迭代轮数。 */
    var rounds: Int = HueSatMap.DEFAULT_ROUNDS

    private val coeff3 = FloatArray(3)

    /**
     * 正向施加（原地）。
     *
     * @param srgbEncoded 表是否按 sRGB 编码域定义。DNG 规范里 `ProfileHueSatMapEncoding`
     *   缺省 = 1（sRGB 编码），14U 四份 profile 没有该标签，所以规范上应为 true；
     *   但当前链路口径与 AnythingFuji 一致取 **false**（线性域）。改这里必须同步重生成
     *   `tools/film/gen_fixtures.py` 的夹具，否则对拍会失败——这是有意的护栏。
     */
    fun applyInPlace(rgb: FloatArray, table: FloatArray, dims: IntArray, srgbEncoded: Boolean = false) {
        val hd = dims[0]
        val sd = dims[1]
        val vd = dims[2]
        if (hd <= 0 || sd <= 0 || vd <= 0) return

        var r = rgb[0]
        var g = rgb[1]
        var b = rgb[2]
        if (srgbEncoded) {
            r = FilmMath.srgbEncode(r)
            g = FilmMath.srgbEncode(g)
            b = FilmMath.srgbEncode(b)
        }
        if (r < 0f) r = 0f
        if (g < 0f) g = 0f
        if (b < 0f) b = 0f

        FilmMath.rgbToHsv(r, g, b, hsv)
        val hue = hsv[0]
        val sat = hsv[1]
        val value = hsv[2]

        val hs = hue * (hd / 6f)
        val ss = sat * (sd - 1)
        val hf0 = kotlin.math.floor(hs)
        val h0 = (hf0.toInt() % hd + hd) % hd
        val hf = hs - hf0
        val h1 = (h0 + 1) % hd
        var s0 = kotlin.math.floor(ss).toInt()
        if (s0 < 0) s0 = 0
        if (s0 > sd - 2) s0 = sd - 2
        if (s0 < 0) s0 = 0
        val sf = ss - s0
        val s1 = if (s0 + 1 > sd - 1) sd - 1 else s0 + 1

        var mh: Float
        var ms: Float
        var mv: Float
        if (vd > 1) {
            // Sample the last calibrated value plane for highlights outside the
            // table. Extrapolating table coefficients can create false hues.
            val vs = (if (preserveHighlightHeadroom) value.coerceIn(0f, 1f) else value) * (vd - 1)
            var v0 = kotlin.math.floor(vs).toInt()
            if (v0 < 0) v0 = 0
            if (v0 > vd - 2) v0 = vd - 2
            val vf = vs - v0
            val v1 = if (v0 + 1 > vd - 1) vd - 1 else v0 + 1
            val w00 = (1f - vf) * (1f - hf) * (1f - sf)
            val w01 = (1f - vf) * (1f - hf) * sf
            val w10 = (1f - vf) * hf * (1f - sf)
            val w11 = (1f - vf) * hf * sf
            val u00 = vf * (1f - hf) * (1f - sf)
            val u01 = vf * (1f - hf) * sf
            val u10 = vf * hf * (1f - sf)
            val u11 = vf * hf * sf
            val i00 = ((v0 * hd + h0) * sd + s0) * 3
            val i01 = ((v0 * hd + h0) * sd + s1) * 3
            val i10 = ((v0 * hd + h1) * sd + s0) * 3
            val i11 = ((v0 * hd + h1) * sd + s1) * 3
            val j00 = ((v1 * hd + h0) * sd + s0) * 3
            val j01 = ((v1 * hd + h0) * sd + s1) * 3
            val j10 = ((v1 * hd + h1) * sd + s0) * 3
            val j11 = ((v1 * hd + h1) * sd + s1) * 3
            mh = w00 * table[i00] + w01 * table[i01] + w10 * table[i10] + w11 * table[i11] +
                u00 * table[j00] + u01 * table[j01] + u10 * table[j10] + u11 * table[j11]
            ms = w00 * table[i00 + 1] + w01 * table[i01 + 1] + w10 * table[i10 + 1] + w11 * table[i11 + 1] +
                u00 * table[j00 + 1] + u01 * table[j01 + 1] + u10 * table[j10 + 1] + u11 * table[j11 + 1]
            mv = w00 * table[i00 + 2] + w01 * table[i01 + 2] + w10 * table[i10 + 2] + w11 * table[i11 + 2] +
                u00 * table[j00 + 2] + u01 * table[j01 + 2] + u10 * table[j10 + 2] + u11 * table[j11 + 2]
        } else {
            val w00 = (1f - hf) * (1f - sf)
            val w01 = (1f - hf) * sf
            val w10 = hf * (1f - sf)
            val w11 = hf * sf
            val i00 = (h0 * sd + s0) * 3
            val i01 = (h0 * sd + s1) * 3
            val i10 = (h1 * sd + s0) * 3
            val i11 = (h1 * sd + s1) * 3
            mh = w00 * table[i00] + w01 * table[i01] + w10 * table[i10] + w11 * table[i11]
            ms = w00 * table[i00 + 1] + w01 * table[i01 + 1] + w10 * table[i10 + 1] + w11 * table[i11 + 1]
            mv = w00 * table[i00 + 2] + w01 * table[i01 + 2] + w10 * table[i10 + 2] + w11 * table[i11 + 2]
        }

        val h2 = FilmMath.rem6(hue + mh / 60f)
        var s2 = sat * ms
        if (s2 < 0f) s2 = 0f
        if (s2 > 1f) s2 = 1f
        var v2 = value * mv
        if (v2 < 0f) v2 = 0f
        if (!preserveHighlightHeadroom && v2 > 1f) v2 = 1f

        FilmMath.hsvToRgb(h2, s2, v2, out3)
        var or = out3[0]
        var og = out3[1]
        var ob = out3[2]
        if (srgbEncoded) {
            or = FilmMath.srgbDecode(or)
            og = FilmMath.srgbDecode(og)
            ob = FilmMath.srgbDecode(ob)
        }
        rgb[0] = or
        rgb[1] = og
        rgb[2] = ob
    }

    /**
     * 伪逆（原地）：求 x 使 `apply(x) ≈ rgb`。
     * @return 最后一轮的相对残差之和（诊断用，正常 <1e-3；接近 1 表示撞到截断天花板、无解）
     */
    /**
     * 目标 HueSatMap 的逆映射，**按参考实现的 (h,s) 空间不动点迭代**。
     *
     * 与 [invertInPlace] 的区别（这也是 OPPO 大师模式整幅偏品红的原因）：
     *  - [invertInPlace] 在 RGB 空间迭代，每轮用"当前点的正向响应"修正并重建 RGB，
     *    v 会随之漂移；OPPO 的 X9U profile sat 增益达 1.82，微小的 v 漂移会让
     *    迭代落到不同的不动点，残留一部分饱和放大（实测 R +24% / G −15%）。
     *  - 这里照 `gpu.py: inverse_hsm_t` 的做法：固定目标 (h1,s1) 只迭代 h/s，
     *    每轮查表的**系数**而不是正向响应的比值，v 只在最后除一次。
     *
     * 表按 `vd == 1`（DNG 的 2D HueSatMap）处理；vd > 1 时退回 [invertInPlace]。
     */
    fun invertInPlaceHs(
        rgb: FloatArray,
        table: FloatArray,
        dims: IntArray,
        maxRounds: Int = rounds,
        srgbEncoded: Boolean = false,
    ) {
        if (dims.size < 3 || dims[2] != 1) {
            invertInPlace(rgb, table, dims)
            return
        }
        var r = rgb[0]
        var g = rgb[1]
        var b = rgb[2]
        if (r < 0f) r = 0f
        if (g < 0f) g = 0f
        if (b < 0f) b = 0f
        if (srgbEncoded) {
            r = FilmMath.srgbEncode(r)
            g = FilmMath.srgbEncode(g)
            b = FilmMath.srgbEncode(b)
        }
        FilmMath.rgbToHsv(r, g, b, hsv0)
        val h1 = hsv0[0]
        val s1 = hsv0[1]
        val v1 = hsv0[2]
        var h = h1
        var s = s1
        var mh = 0f
        var ms = 1f
        var mv = 1f
        for (i in 0 until maxRounds) {
            sampleCoeffs(h, s, table, dims[0], dims[1], coeff3)
            mh = coeff3[0]
            ms = coeff3[1]
            mv = coeff3[2]
            h = FilmMath.rem6(h1 - mh / 60f)
            val ns = s1 / (if (ms > 1e-4f) ms else 1e-4f)
            s = if (ns < 0f) 0f else if (ns > 1f) 1f else ns
        }
        sampleCoeffs(h, s, table, dims[0], dims[1], coeff3)
        mv = coeff3[2]
        FilmMath.hsvToRgb(h, s, v1 / (if (mv > 1e-4f) mv else 1e-4f), next3)
        rgb[0] = if (srgbEncoded) FilmMath.srgbDecode(next3[0]) else next3[0]
        rgb[1] = if (srgbEncoded) FilmMath.srgbDecode(next3[1]) else next3[1]
        rgb[2] = if (srgbEncoded) FilmMath.srgbDecode(next3[2]) else next3[2]
    }

    /** 只查表返回 (hueShift, satGain, valueGain)，2D 双线性（vd == 1）。 */
    private fun sampleCoeffs(
        hue: Float,
        sat: Float,
        table: FloatArray,
        hd: Int,
        sd: Int,
        out: FloatArray,
    ) {
        val hs = hue * (hd / 6f)
        val ss = sat * (sd - 1)
        val hf0 = kotlin.math.floor(hs)
        val h0 = (hf0.toInt() % hd + hd) % hd
        val hf = hs - hf0
        val h1 = (h0 + 1) % hd
        var s0 = kotlin.math.floor(ss).toInt()
        if (s0 < 0) s0 = 0
        if (s0 > sd - 2) s0 = sd - 2
        val sf = ss - s0
        val s1 = if (s0 + 1 > sd - 1) sd - 1 else s0 + 1
        val w00 = (1f - hf) * (1f - sf)
        val w01 = (1f - hf) * sf
        val w10 = hf * (1f - sf)
        val w11 = hf * sf
        val i00 = (h0 * sd + s0) * 3
        val i01 = (h0 * sd + s1) * 3
        val i10 = (h1 * sd + s0) * 3
        val i11 = (h1 * sd + s1) * 3
        out[0] = w00 * table[i00] + w01 * table[i01] + w10 * table[i10] + w11 * table[i11]
        out[1] = w00 * table[i00 + 1] + w01 * table[i01 + 1] + w10 * table[i10 + 1] + w11 * table[i11 + 1]
        out[2] = w00 * table[i00 + 2] + w01 * table[i01 + 2] + w10 * table[i10 + 2] + w11 * table[i11 + 2]
    }

    fun invertInPlace(rgb: FloatArray, table: FloatArray, dims: IntArray): Float {
        var r = rgb[0]
        var g = rgb[1]
        var b = rgb[2]
        if (r < 0f) r = 0f
        if (g < 0f) g = 0f
        if (b < 0f) b = 0f
        FilmMath.rgbToHsv(r, g, b, hsv0)
        val h1 = hsv0[0]
        val s1 = hsv0[1]
        val v1 = hsv0[2]

        var a0 = r
        var a1 = g
        var a2 = b
        var worst = 0f

        for (i in 0 until rounds) {
            FilmMath.rgbToHsv(a0, a1, a2, ha)
            apply3[0] = a0
            apply3[1] = a1
            apply3[2] = a2
            applyInPlace(apply3, table, dims, srgbEncoded = false)
            FilmMath.rgbToHsv(apply3[0], apply3[1], apply3[2], hf)

            val dh = FilmMath.rem(hf[0] - ha[0] + 3f, 6f) - 3f
            val sa = ha[1]
            val va = ha[2]
            var ms = if (sa > 1e-4f) hf[1] / sa else 1f
            var mv = if (va > 1e-6f) hf[2] / va else 1f
            if (ms <= 1e-3f) ms = 1f
            if (mv <= 1e-3f) mv = 1f

            var ns = s1 / ms
            if (ns < 0f) ns = 0f
            if (ns > 1f) ns = 1f
            val nv = v1 / mv
            FilmMath.hsvToRgb(h1 - dh, ns, nv, next3)
            a0 = next3[0]
            a1 = next3[1]
            a2 = next3[2]
            worst = kotlin.math.abs(ms - 1f) + kotlin.math.abs(mv - 1f) + kotlin.math.abs(dh)
        }

        rgb[0] = a0
        rgb[1] = a1
        rgb[2] = a2
        return worst
    }

    private val hsv = FloatArray(3)
    private val hsv0 = FloatArray(3)
    private val ha = FloatArray(3)
    private val hf = FloatArray(3)
    private val out3 = FloatArray(3)
    private val next3 = FloatArray(3)
    private val apply3 = FloatArray(3)
}

object HueSatMap {

    /** 默认迭代轮数（16 轮是从残差曲线取的拐点，见类注释）。 */
    const val DEFAULT_ROUNDS = 16

    /** 按 CCT 权重在双光源表之间线性插值（w=0 → 表1/StdA，w=1 → 表2/D65）。 */
    fun mix(table1: FloatArray, table2: FloatArray, w: Float): FloatArray {
        if (w <= 0.001f) return table1
        if (w >= 0.999f) return table2
        val o = FloatArray(table1.size)
        for (i in table1.indices) o[i] = table1[i] + (table2[i] - table1[i]) * w
        return o
    }

    /** 双光源插值权重：按 1/T 倒数线性（Adobe `HueSatMapForWhite_Dual` 的做法）。 */
    fun weight(cct: Float, t1: Float, t2: Float): Float {
        if (kotlin.math.abs(t2 - t1) < 1e-6f) return 0.5f
        val w = (1f / cct - 1f / t1) / (1f / t2 - 1f / t1)
        return w.coerceIn(0f, 1f)
    }
}
