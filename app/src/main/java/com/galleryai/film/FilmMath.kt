package com.galleryai.film

/**
 * RAW 胶片链路的数值底座：3×3 矩阵、sRGB 传递函数、HSV 往返。
 *
 * **口径要求**：这里的每个常数都必须与 `AnythingFuji`（`anythingfuji/dcp.py`、
 * `gpu_engine.py`）里的对应值逐位一致，因为 Kotlin 引擎的对拍母本就是它。
 * 改动任何一个常数都会让 `FilmEngineTest` 的 705×N 组颜色对拍失败——这是设计。
 *
 * 与 `com.galleryai.dcp.DcpRenderer` 的区别：那里是"已显影 JPEG 的外观层"，矩阵按
 * sRGB/P3↔ProPhoto 走；这里是 RAW 显影链路，多一层相机矩阵（ForwardMatrix）和
 * 逆 HueSatMap，所以常数各自独立、不复用。
 */
internal object FilmMath {

    /** XYZ(D50) → ProPhoto(D50) 线性。 */
    val XYZ_TO_PROPHOTO = floatArrayOf(
        1.345886547f, -0.255603120f, -0.051037324f,
        -0.544480019f, 1.508096219f, 0.020476924f,
        0.000000000f, 0.000000000f, 1.212268154f,
    )

    /** ProPhoto(D50) 线性 → sRGB(D65) 线性（含 Bradford D50→D65）。 */
    val PROPHOTO_TO_SRGB = floatArrayOf(
        2.034157976f, -0.727368068f, -0.306789754f,
        -0.228911226f, 1.231769021f, -0.002857982f,
        -0.008551755f, -0.153314410f, 1.161866185f,
    )

    /** AdobeRGB(D65) 线性 → sRGB(D65) 线性。 */
    val ADOBE_TO_SRGB = floatArrayOf(
        1.398283396f, -0.398283117f, 0.000000044f,
        -0.000000123f, 0.999999995f, 0.000000031f,
        0.000000046f, -0.042938290f, 1.042938250f,
    )

    /** AdobeRGB(D65) 线性 → Display P3(D65) 线性。 */
    val ADOBE_TO_P3 = floatArrayOf(
        1.15015701f, -0.15009213f, -0.00003531f,
        0.04641974f, 0.95356952f, 0.00000245f,
        0.02388714f, 0.02650547f, 0.94960698f,
    )

    /** 富士引擎内部的 Rec.601 类 YCC 轴（Q10 定点，/1024）。 */
    val FW_YCC = floatArrayOf(
        0.298828125f, 0.586914062f, 0.114257812f,
        -0.168945312f, -0.331054688f, 0.500000000f,
        0.500000000f, -0.418945312f, -0.081054688f,
    )

    val FW_YCC_INV = floatArrayOf(
        1.000000000f, -0.001251085f, 1.401921020f,
        1.000000000f, -0.344258127f, -0.713977844f,
        1.000000000f, 1.771640737f, 0.000964546f,
    )

    /** 引擎内部的 Adobe RGB gamma（563/256 ≈ 2.19921875）。 */
    const val ADOBE_GAMMA = 563.0f / 256.0f

    fun mul(m: FloatArray, r: Float, g: Float, b: Float, out: FloatArray) {
        out[0] = m[0] * r + m[1] * g + m[2] * b
        out[1] = m[3] * r + m[4] * g + m[5] * b
        out[2] = m[6] * r + m[7] * g + m[8] * b
    }

    /** out = m · v（原地安全：out 可与 v 不同即可，调用方保证）。 */
    fun mulVec(m: FloatArray, v: FloatArray, out: FloatArray) = mul(m, v[0], v[1], v[2], out)

    /** 3×3 矩阵乘（行主序）。 */
    fun matMul(a: FloatArray, b: FloatArray): FloatArray {
        val o = FloatArray(9)
        for (r in 0 until 3) for (c in 0 until 3) {
            o[r * 3 + c] = a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
        }
        return o
    }

    /** 3×3 求逆（伴随/行列式）。奇异时抛异常——DCP 矩阵不该奇异。 */
    fun inv3(m: FloatArray): FloatArray {
        val a = m[0].toDouble(); val b = m[1].toDouble(); val c = m[2].toDouble()
        val d = m[3].toDouble(); val e = m[4].toDouble(); val f = m[5].toDouble()
        val g = m[6].toDouble(); val h = m[7].toDouble(); val i = m[8].toDouble()
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        require(kotlin.math.abs(det) > 1e-12) { "DCP 矩阵奇异，det=$det" }
        val id = 1.0 / det
        return floatArrayOf(
            ((e * i - f * h) * id).toFloat(), ((c * h - b * i) * id).toFloat(), ((b * f - c * e) * id).toFloat(),
            ((f * g - d * i) * id).toFloat(), ((a * i - c * g) * id).toFloat(), ((c * d - a * f) * id).toFloat(),
            ((d * h - e * g) * id).toFloat(), ((b * g - a * h) * id).toFloat(), ((a * e - b * d) * id).toFloat(),
        )
    }

    fun srgbEncode(x: Float): Float =
        if (x <= 0.0031308f) x * 12.92f else 1.055f * pow(clampMin(x, 1e-9f), 1f / 2.4f) - 0.055f

    fun srgbDecode(x: Float): Float =
        if (x <= 0.04045f) x / 12.92f else pow((clampMin(x, 0f) + 0.055f) / 1.055f, 2.4f)

    fun pow(a: Float, b: Float): Float = Math.pow(a.toDouble(), b.toDouble()).toFloat()

    fun clampMin(x: Float, lo: Float) = if (x < lo) lo else x

    /**
     * RGB → HSV（h∈[0,6)、s=Δ/max、v=max），与 `gpu_engine._rgb_to_hsv_t` 同序：
     * 先判 `mx == r`（精确相等，不近似），再 g，否则 b。**顺序不能换**，否则纯红/纯绿
     * 边界像素的结果会和参考实现差 1 个色相格。
     */
    fun rgbToHsv(r: Float, g: Float, b: Float, out: FloatArray) {
        var mx = r
        if (g > mx) mx = g
        if (b > mx) mx = b
        var mn = r
        if (g < mn) mn = g
        if (b < mn) mn = b
        val d = mx - mn
        val ds = if (d > 1e-12f) d else 1f

        var h = when {
            mx == r -> rem6((g - b) / ds)
            mx == g -> (b - r) / ds + 2f
            else -> (r - g) / ds + 4f
        }
        if (d <= 1e-12f) h = 0f
        h = rem6(h)

        val s = if (mx > 1e-12f) d / mx else 0f
        out[0] = h
        out[1] = s
        out[2] = mx
    }

    /** HSV → RGB。v 不做 clamp（伪逆迭代里 v 可以 >1）。 */
    fun hsvToRgb(h: Float, s: Float, v: Float, out: FloatArray) {
        var hh = rem6(h)
        val i = kotlin.math.floor(hh).toInt()
        val f = hh - kotlin.math.floor(hh)
        val p = v * (1f - s)
        val q = v * (1f - s * f)
        val t = v * (1f - s * (1f - f))
        when (i) {
            0 -> { out[0] = v; out[1] = t; out[2] = p }
            1 -> { out[0] = q; out[1] = v; out[2] = p }
            2 -> { out[0] = p; out[1] = v; out[2] = t }
            3 -> { out[0] = p; out[1] = q; out[2] = v }
            4 -> { out[0] = t; out[1] = p; out[2] = v }
            else -> { out[0] = v; out[1] = p; out[2] = q }
        }
    }

    /** torch.remainder(x, 6)：结果符号跟随除数（恒为 [0,6)）。 */
    fun rem6(x: Float): Float {
        var v = x % 6f
        if (v < 0f) v += 6f
        return v
    }

    /** 角度版的 remainder（伪逆里 hf-ha+3 的处理）。 */
    fun rem(x: Float, m: Float): Float {
        var v = x % m
        if (v < 0f) v += m
        return v
    }
}
