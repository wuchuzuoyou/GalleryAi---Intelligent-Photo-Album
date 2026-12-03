package com.galleryai.film

import com.galleryai.dcp.DcpProfile
import kotlin.math.abs
import kotlin.math.min

/**
 * RAW 显影的第一个闭环：**相机会话 → 摄制色温 → 相机矩阵 → ProPhoto(D50) 线性**。
 *
 * 这是 `anythingfuji/dcp.py` 里 `DcpProfile.weight/cm/forward_matrix/white_from_neutral`
 * 与 `load_raw_to_prophoto` 的 1:1 移植，也是整个双 DCP 链条的前半段（文章 §五 的第一步）：
 *
 * ```
 * cam_rgb ──diag(wb_gain)──► 白平衡归一 ──ForwardMatrix──► ProPhoto(D50) ──HSM_A──► 参考空间
 * ```
 *
 * ## 为什么要解 CCT，而不是直接用固定矩阵
 * DCP 有两套矩阵（`CalibrationIlluminant1/2`，14U 四份都是 StdA 2856K + D65 6504K）。
 * 正确做法是先由 `AsShotNeutral` 反解出这张片子实际的白点色温，再按 1/T 权重在两套
 * 矩阵之间插值。`AnythingFuji` 为了对齐 X100VI ISP 的固定矩阵，**固定取 fm2(D65)**，
 * 本类保留了两条路径：
 *  - [FmPolicy.FIXED_D65]：与参考实现逐位一致，对拍用；
 *  - [FmPolicy.BLEND_BY_CCT]：Adobe 语义。钨丝灯样张上两者差 ΔE00 mean 2.3 / p95 5.5
 *    （见 docs 分析 §3.3），室内场景建议 A/B 后再定默认值。
 */
object DcpCalibration {

    /** `CalibrationIlluminant` → 色温（K）。DCP 用的是 EXIF LightSource 枚举。 */
    private val ILLUM_T = mapOf(
        17 to 2856f, 18 to 4874f, 19 to 6774f, 20 to 5503f, 21 to 6504f,
        22 to 7504f, 23 to 5003f, 24 to 3200f,
    )

    enum class FmPolicy {
        /** 固定用 ForwardMatrix2（D65 表）——与 AnythingFuji 一致，对拍基线。 */
        FIXED_D65,

        /** 按 CCT 在 FM1/FM2 间插值——Adobe 语义，钨丝灯更准。 */
        BLEND_BY_CCT,
    }

    data class Result(
        /** 已并入白平衡增益与总增益的 3×3：cam_rgb · M → ProPhoto(D50) 线性。 */
        val camToPp: FloatArray,
        val cct: Float,
        /** 双光源插值权重（0 = StdA 表，1 = D65 表）。 */
        val weight: Float,
        /** 按 CCT 混合后的源相机 HueSatMap（`hue×sat×value×3`，hue 最慢）。 */
        val srcHueSat: FloatArray,
        val hueSatDims: IntArray,
        /** 源 profile 的 HueSatMap 编码域（DNG 规范缺省为 sRGB 编码；当前链路取 false）。 */
        val hueSatSrgbEncoded: Boolean,
        /** 白平衡归一后的中性值（`wb/wb[G]`），诊断/日志用。 */
        val neutral: FloatArray,
    )

    /**
     * @param camMul 相机 as-shot 白平衡乘数（libraw `color.cam_mul`，通常已按 G=1 归一）。
     * @param totalGain 曝光总增益 `2^(ev + baseline_ev + raw_base_ev)`。
     */
    fun build(
        profile: DcpProfile,
        camMul: FloatArray,
        totalGain: Float = 1f,
        fmPolicy: FmPolicy = FmPolicy.FIXED_D65,
        cctOverride: Float? = null,
    ): Result {
        val cm1 = profile.colorMatrix1 ?: error("profile 缺 ColorMatrix1，无法解 CCT")
        val cm2 = profile.colorMatrix2 ?: cm1
        val t1 = ILLUM_T[profile.illuminant1] ?: 2856f
        val t2 = ILLUM_T[profile.illuminant2] ?: 6504f

        // 与 dcp.py 同式：neutral = wb[G] / wb[c]（as-shot 中性值），其倒数就是白平衡增益。
        // 写反成 wb[c]/wb[G] 会让 CCT 一路撞到 hi 夹逼（实测直接跳到 6504K）。
        val gRef = if (camMul.size > 1 && abs(camMul[1]) > 1e-9f) camMul[1] else 1f
        val neutral = FloatArray(3) { i ->
            val w = if (i < camMul.size) camMul[i] else gRef
            if (abs(w) > 1e-9f) gRef / w else 1f
        }
        val (_, cctSolved) = whiteFromNeutral(cm1, cm2, t1, t2, neutral)
        val cct = cctOverride ?: cctSolved
        val w = weight(cct, t1, t2)

        val fm1 = profile.forwardMatrix1
        val fm2 = profile.forwardMatrix2 ?: fm1
        val camToPp = when {
            fmPolicy == FmPolicy.BLEND_BY_CCT && fm1 != null && fm2 != null -> {
                val fm = blend(fm1, fm2, w)
                FilmMath.matMul(FilmMath.XYZ_TO_PROPHOTO, fm)
            }
            fm2 != null -> FilmMath.matMul(FilmMath.XYZ_TO_PROPHOTO, fm2)
            else -> {
                // 没有 ForwardMatrix：用 ColorMatrix 反解 + Bradford 适应（DCP 规范的回退路径）。
                // 与 dcp.py 的 else 分支同构：cam_to_xyz = CAT(w_xyz→D50) @ (s · inv(CM))
                val cm = blend(cm1, cm2, w)
                val xy = whiteFromNeutral(cm1, cm2, t1, t2, neutral).first
                val cat = bradford(whiteXyz(xy), D50)
                val invCm = FilmMath.inv3(cm)
                val tmp1 = invCm[3] * neutral[0] + invCm[4] * neutral[1] + invCm[5] * neutral[2]
                val scale = if (abs(tmp1) > 1e-12f) 1f / tmp1 else 1f
                val scaled = FloatArray(9) { i -> invCm[i] * scale }
                FilmMath.matMul(FilmMath.XYZ_TO_PROPHOTO, FilmMath.matMul(cat, scaled))
            }
        }

        // 白平衡增益折进列（等价 numpy: cam_to_pp @ diag(wb_gain)），再乘总增益
        val gain = FloatArray(9)
        for (c in 0 until 3) {
            val g = if (abs(neutral[c]) > 1e-9f) 1f / neutral[c] else 1f
            for (r in 0 until 3) gain[r * 3 + c] = camToPp[r * 3 + c] * g * totalGain
        }

        val hsm = profile.hueSat1
        val hsm2 = profile.hueSat2 ?: hsm
        val table = if (hsm == null || hsm2 == null) FloatArray(0) else HueSatMap.mix(hsm, hsm2, w)

        return Result(
            camToPp = gain,
            cct = cct,
            weight = w,
            srcHueSat = table,
            hueSatDims = profile.hueSatDims,
            hueSatSrgbEncoded = profile.hueSatEncoding == 1,
            neutral = neutral,
        )
    }

    /** 双光源矩阵插值。 */
    fun blend(a: FloatArray, b: FloatArray, w: Float): FloatArray {
        if (w <= 0.001f) return a
        if (w >= 0.999f) return b
        return FloatArray(9) { i -> a[i] + (b[i] - a[i]) * w }
    }

    fun weight(cct: Float, t1: Float, t2: Float): Float {
        if (abs(t2 - t1) < 1e-6f) return 0.5f
        return ((1f / cct - 1f / t1) / (1f / t2 - 1f / t1)).coerceIn(0f, 1f)
    }

    /**
     * 由白平衡中性值反解 (x,y) 白点与色温。迭代 100 次、收敛阈值 1e-8（与参考实现同）。
     * 返回 `(xy, cct)`。
     */
    fun whiteFromNeutral(
        cm1: FloatArray,
        cm2: FloatArray,
        t1: Float,
        t2: Float,
        neutral: FloatArray,
    ): Pair<FloatArray, Float> {
        var x = 0.3457f
        var y = 0.3585f
        val lo = min(t1, t2)
        val hi = maxOf(t1, t2)
        var cct = 0f
        for (i in 0 until 100) {
            val t = mccamy(x, y).coerceIn(lo, hi)
            cct = t
            val cm = blend(cm1, cm2, weight(t, t1, t2))
            val inv = FilmMath.inv3(cm)
            val xyz0 = inv[0] * neutral[0] + inv[1] * neutral[1] + inv[2] * neutral[2]
            val xyz1 = inv[3] * neutral[0] + inv[4] * neutral[1] + inv[5] * neutral[2]
            val xyz2 = inv[6] * neutral[0] + inv[7] * neutral[1] + inv[8] * neutral[2]
            val s = xyz0 + xyz1 + xyz2
            if (abs(s) < 1e-12f) break
            val nx = xyz0 / s
            val ny = xyz1 / s
            val done = abs(nx - x) + abs(ny - y) < 1e-8f
            x = nx
            y = ny
            if (done) break
        }
        return floatArrayOf(x, y) to mccamy(x, y).coerceIn(lo, hi)
    }

    /** McCamy 近似：xy → CCT。 */
    fun mccamy(x: Float, y: Float): Float {
        val dy = y - 0.1858f
        if (abs(dy) < 1e-9f) return 5500f
        val n = (x - 0.3320f) / dy
        return -449f * n * n * n + 3525f * n * n - 6823.3f * n + 5520.33f
    }

    private val D50 = floatArrayOf(0.9642f, 1.0f, 0.8249f)

    private fun whiteXyz(xy: FloatArray): FloatArray {
        val x = xy[0]
        val y = xy[1]
        return floatArrayOf(x / y, 1f, (1f - x - y) / y)
    }

    private fun bradford(src: FloatArray, dst: FloatArray): FloatArray {
        val b = floatArrayOf(
            0.8951f, 0.2664f, -0.1614f,
            -0.7502f, 1.7135f, 0.0367f,
            0.0389f, -0.0685f, 1.0296f,
        )
        val bi = FilmMath.inv3(b)
        val s = FloatArray(3) { i -> b[i * 3] * src[0] + b[i * 3 + 1] * src[1] + b[i * 3 + 2] * src[2] }
        val d = FloatArray(3) { i -> b[i * 3] * dst[0] + b[i * 3 + 1] * dst[1] + b[i * 3 + 2] * dst[2] }
        val diag = floatArrayOf(
            d[0] / s[0], 0f, 0f,
            0f, d[1] / s[1], 0f,
            0f, 0f, d[2] / s[2],
        )
        return FilmMath.matMul(FilmMath.matMul(bi, diag), b)
    }
}
