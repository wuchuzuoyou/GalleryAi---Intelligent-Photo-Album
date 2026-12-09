package com.galleryai.film

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 富士 X100VI kind-13 引擎（`anythingfuji/gpu_engine.py:render_image_gpu` 的 1:1 移植）。
 *
 * ## 输入在哪、输出在哪
 * 入口拿到的是**已经过双 DCP 校准的 ProPhoto(D50) 线性值**（`cam_rgb · camToPp`
 * → 正向 `HSM_A` → 逆向 `HueSatMap_X100VI⁻¹`），也就是"X100VI 那颗传感器在这个场景下
 * 会看到的线性数据"。输出是 sRGB / P3 编码值。**中间一切都不在你以为的色域里**：
 * 引擎内部先转 Adobe RGB 编码（gamma 563/256），所有 tone/LUT/CCE 都在那里做。
 *
 * ## 12 级顺序（顺序不可换，任何一步挪位都会让对拍失败）
 * ```
 *  1 正/逆 HSM（由 FilmPipeline 在进引擎前做完）→ 2 FRONT_M 到工作空间
 *  3 1:2:1 亮度 → tone40（DR100/200 + Highlight/Shadow）→ 按亮度求 gain
 *  4 胶片矩阵 → 3×31 编码曲线
 *  5 chroma4 混色 → Rec.601 ±0.5 夹
 *  6 gmod（亮度对比保护）→ 7 17³ 3D LUT → 8 huegain → 9 hueres
 * 10 Color Chrome Effect / FX Blue → 11 编码 sRGB/P3
 * ```
 *
 * ## 线程模型
 * 一个实例绑定一个线程（内部持有 [HueSatOp] 与像素 scratch）。多线程渲染时每线程各建一个，
 * 不要共享——scratch 会互相踩。
 */
class FilmEngine(
    private val look: X100Look,
    private val params: Params,
    private val srcHueSat: FloatArray?,
    private val srcHueSatDims: IntArray,
    private val srcHueSatSrgb: Boolean,
    cct: Float,
    /** 伪逆迭代轮数：16 = 保证原始效果；8 = 快速模式（ΔE00 p95 仅 +0.2，肉眼不可见）。 */
    hsmRounds: Int = HueSatMap.DEFAULT_ROUNDS,
    /** 关闭仅用于复现原始参考实现的高光截断。 */
    private val preserveHighlightHeadroom: Boolean = true,
    /** 目标 HueSatMap 的预计算逆映射表（AnyCam `inverse="table"`）；null 时退回逐像素迭代。 */
    private val inverseTable: HueSatInverse.Table? = null,
) {

    /** 与 `render_image_gpu` 的参数一一对应（默认值即"直出"）。 */
    data class Params(
        val useHsm: Boolean = true,
        val dr: Int = 100,
        val highlight: Float = 0f,
        val shadow: Float = 0f,
        /** -4..+4 */
        val colorStep: Int = 0,
        /** -9..+9 */
        val wbR: Int = 0,
        /** -9..+9 */
        val wbB: Int = 0,
        /** 0=off 1=weak 2=strong */
        val colorChrome: Int = 0,
        /** 0=off 1=weak 2=strong */
        val colorChromeBlue: Int = 0,
        val outSpace: OutSpace = OutSpace.SRGB,
    )

    enum class OutSpace { SRGB, P3, ADOBE }

    private val tone: FloatArray = resolveTone(look, params.highlight, params.shadow, params.dr)
    private val colorMat: FloatArray = FloatArray(9) { i ->
        val r = i / 3
        val c = i % 3
        look.luma[c] + COLOR_GAIN[params.colorStep.coerceIn(-4, 4) + 4] * (look.color[r * 3 + c] - look.luma[c])
    }
    private val wbMul = floatArrayOf(
        WB_SHIFT_R[params.wbR.coerceIn(-9, 9) + 9],
        1f,
        WB_SHIFT_B[params.wbB.coerceIn(-9, 9) + 9],
    )
    private val dstHueSat: FloatArray? =
        if (params.useHsm) look.mixedHueSat(cct) else null
    private val srcTable: FloatArray? = if (params.useHsm) srcHueSat?.takeIf { it.isNotEmpty() } else null
    private val ef = params.colorChrome.coerceIn(0, 2)
    private val bf = params.colorChromeBlue.coerceIn(0, 2)
    private val modeD = look.modeD
    private val dstDims = intArrayOf(look.hsmH, look.hsmS, 1)

    private val hsm = HueSatOp(preserveHighlightHeadroom).apply { rounds = hsmRounds }
    private val knotK = IntArray(2)
    private val knotF = FloatArray(2)
    private val p3 = FloatArray(3)
    private val lin3 = FloatArray(3)
    private val rgb3 = FloatArray(3)
    private val enc3 = FloatArray(3)
    private val ycc3 = FloatArray(3)
    private val code3 = FloatArray(3)
    private val hsv3 = FloatArray(3)
    private val out3 = FloatArray(3)

    /**
     * 逐点渲染。
     * @param src 展平的 ProPhoto(D50) 线性输入 `[n*3]`（尚未做 HSM）
     * @param out 展平的输出 `[n*3]`
     */
    fun render(src: FloatArray, count: Int, out: FloatArray) {
        for (i in 0 until count) {
            val o = i * 3
            p3[0] = src[o]
            p3[1] = src[o + 1]
            p3[2] = src[o + 2]

            // 2. 正向穿源相机 HueSatMap → 公共参考（双 DCP 第一步）
            if (srcTable != null) hsm.applyInPlace(p3, srcTable, srcHueSatDims, srcHueSatSrgb)
            // 3. 逆向穿 X100VI HueSatMap → 目标传感器视角（双 DCP 第二步）
            if (dstHueSat != null) {
                val inv = inverseTable
                if (inv != null) {
                    HueSatInverse.applyInPlace(p3, inv, hsv3, out3) { hsm.invertInPlace(it, dstHueSat, dstDims) }
                } else {
                    hsm.invertInPlace(p3, dstHueSat, dstDims)
                }
            }

            // 4. 前置：ProPhoto → sRGB 线性 → FRONT_M → 工作空间
            FilmMath.mul(FilmMath.PROPHOTO_TO_SRGB, p3[0], p3[1], p3[2], lin3)
            lin3[0] = (lin3[0] - FRONT_PEDESTAL) * FRONT_GAIN * wbMul[0]
            lin3[1] = (lin3[1] - FRONT_PEDESTAL) * FRONT_GAIN * wbMul[1]
            lin3[2] = (lin3[2] - FRONT_PEDESTAL) * FRONT_GAIN * wbMul[2]
            FilmMath.mul(FRONT_M, lin3[0], lin3[1], lin3[2], rgb3)
            for (k in 0 until 3) if (rgb3[k] < 0f) rgb3[k] = 0f
            rgb3[0] *= look.scale
            rgb3[1] *= look.scale
            rgb3[2] *= look.scale
            if (preserveHighlightHeadroom) rollOffHighlights(rgb3)

            // 5. 1:2:1 亮度 → tone40 → 按亮度求增益（保色相）
            val lum0 = 0.25f * rgb3[0] + 0.5f * rgb3[1] + 0.25f * rgb3[2]
            val lum = if (lum0 > 0f) lum0 else 0f
            val x = (lum * 16384f).coerceIn(0f, 16384f)
            val toneOut = (x / 16384f) * bezier(tone, TONE_EDGES, x)
            var gain = if (lum > 0f) toneOut / (if (lum < 1e-12f) 1e-12f else lum) else 1f
            if (params.dr == 200 && lum > 1f) {
                val tLast = tone[tone.size - 1]
                val tPrev = tone[tone.size - 2]
                gain = tLast * FilmMath.pow(lum, 12f * (tLast - tPrev) / tLast)
            }

            // 6. 胶片矩阵 → 3×31 编码曲线
            FilmMath.mul(
                look.matrix,
                rgb3[0] * gain, rgb3[1] * gain, rgb3[2] * gain,
                enc3,
            )
            if (preserveHighlightHeadroom) fitHighlightGamut(enc3, knee = 0.9f, ceiling = 0.998f)
            for (k in 0 until 3) {
                if (enc3[k] < 0f) enc3[k] = 0f
                enc3[k] = bezierRow(
                    look.curves, k * 31, look.edges,
                    (enc3[k] * 16384f).coerceIn(0f, 16384f),
                )
            }

            // 7. chroma4 混色 → Rec.601 ±0.5 夹
            FilmMath.mul(colorMat, enc3[0], enc3[1], enc3[2], ycc3)
            FilmMath.mul(FilmMath.FW_YCC, ycc3[0], ycc3[1], ycc3[2], code3)
            if (code3[1] < -0.5f) code3[1] = -0.5f
            if (code3[1] > 0.5f) code3[1] = 0.5f
            if (code3[2] < -0.5f) code3[2] = -0.5f
            if (code3[2] > 0.5f) code3[2] = 0.5f
            FilmMath.mul(FilmMath.FW_YCC_INV, code3[0], code3[1], code3[2], rgb3)

            // 8. gmod：亮度对比保护
            look.gmod?.let { gm ->
                val luma = dot(FilmMath.FW_YCC, 0, rgb3[0], rgb3[1], rgb3[2])
                val yy = luma.coerceIn(0f, 1f) * 255f
                var gi = 0
                while (gi < 4 && gm[gi] <= yy) gi++
                if (gi > 4) gi = 4
                val gg = (gm[9 + gi] + gm[4 + gi] * yy / 256f) / 256f
                rgb3[0] = luma + gg * (rgb3[0] - luma)
                rgb3[1] = luma + gg * (rgb3[1] - luma)
                rgb3[2] = luma + gg * (rgb3[2] - luma)
            }

            // 9. 17³ 3D LUT 三线性（LUT_CODE_MAX = 1.5）
            applyCube(rgb3, look.cube, out3)

            // 10. huegain + hueres
            look.hueGain?.let { hg ->
                var luma = dot(FilmMath.FW_YCC, 0, out3[0], out3[1], out3[2])
                var cb = dot(FilmMath.FW_YCC, 1, out3[0], out3[1], out3[2])
                var cr = dot(FilmMath.FW_YCC, 2, out3[0], out3[1], out3[2])
                var hue = hueDeg(cb, cr)
                var hp = hue / 10f - 0.5f
                val i0f = floor(hp)
                val i0 = mod(i0f.toInt(), HUEGAIN_HUES)
                val i1 = mod(i0 + 1, HUEGAIN_HUES)
                val fh = hp - i0f
                val yp = ((luma - HUEGAIN_Y0) / HUEGAIN_DY).coerceIn(0f, HUEGAIN_YS - 1f)
                var j0 = floor(yp).toInt()
                if (j0 > HUEGAIN_YS - 2) j0 = HUEGAIN_YS - 2
                if (j0 < 0) j0 = 0
                val fy = yp - j0
                var g = hg[i0 * HUEGAIN_YS + j0] * (1f - fh) * (1f - fy) +
                    hg[i1 * HUEGAIN_YS + j0] * fh * (1f - fy) +
                    hg[i0 * HUEGAIN_YS + j0 + 1] * (1f - fh) * fy +
                    hg[i1 * HUEGAIN_YS + j0 + 1] * fh * fy
                val chroma0 = hypot(cb, cr)
                val w = ((chroma0 - 0.03f) / 0.05f).coerceIn(0f, 1f)
                g = 1f + w * (g - 1f)
                out3[0] = luma + g * (out3[0] - luma)
                out3[1] = luma + g * (out3[1] - luma)
                out3[2] = luma + g * (out3[2] - luma)

                look.hueRes?.let { hr ->
                    luma = dot(FilmMath.FW_YCC, 0, out3[0], out3[1], out3[2])
                    cb = dot(FilmMath.FW_YCC, 1, out3[0], out3[1], out3[2])
                    cr = dot(FilmMath.FW_YCC, 2, out3[0], out3[1], out3[2])
                    var chroma = hypot(cb, cr)
                    hue = hueDeg(cb, cr)
                    hp = hue / 10f - 0.5f
                    val j0f = floor(hp)
                    val j0i = mod(j0f.toInt(), HUEGAIN_HUES)
                    val j1i = mod(j0i + 1, HUEGAIN_HUES)
                    val fh2 = hp - j0f
                    knotPos(HUERES_YK, luma, 0)
                    val yJ = knotK[0]
                    val yFr = knotF[0]
                    knotPos(HUERES_CK, chroma, 1)
                    val cK = knotK[1]
                    val cFr = knotF[1]
                    var d0 = 0f
                    var d1 = 0f
                    var d2 = 0f
                    for (hh in 0 until 2) {
                        val hi = if (hh == 0) j0i else j1i
                        val wh = if (hh == 0) 1f - fh2 else fh2
                        if (wh == 0f) continue
                        for (yy in 0 until 2) {
                            val jy = yJ + yy
                            val wy = if (yy == 0) 1f - yFr else yFr
                            if (wy == 0f) continue
                            for (cc in 0 until 2) {
                                val kc = cK + cc
                                val wc = if (cc == 0) 1f - cFr else cFr
                                if (wc == 0f) continue
                                val wgt = wh * wy * wc
                                val base = (hi * HUERES_YKN + jy) * HUERES_CKN + kc
                                d0 += hr[base] * wgt
                                d1 += hr[HUEGAIN_HUES * HUERES_YKN * HUERES_CKN + base] * wgt
                                d2 += hr[2 * HUEGAIN_HUES * HUERES_YKN * HUERES_CKN + base] * wgt
                            }
                        }
                    }
                    val w2 = ((chroma - 0.03f) / 0.05f).coerceIn(0f, 1f)
                    val ang = Math.toRadians((hue + d2 * w2).toDouble()).toFloat()
                    chroma *= (1f + d1 * w2)
                    val y0 = luma + d0 * w2
                    val y1 = -chroma * cos(ang)
                    val y2 = -chroma * sin(ang)
                    FilmMath.mul(FilmMath.FW_YCC_INV, y0, y1, y2, out3)
                }
            }

            // 11. Color Chrome Effect / FX Blue
            if (ef != 0 || bf != 0 || modeD) applyCce(out3)

            // 12. 输出编码
            encode(out3, params.outSpace, pb)

            out[o] = pb[0]
            out[o + 1] = pb[1]
            out[o + 2] = pb[2]
        }
    }

    private val pb = FloatArray(3)

    private fun rollOffHighlights(rgb: FloatArray) {
        val peak = maxOf(rgb[0], rgb[1], rgb[2])
        val knee = if (params.dr == 200) 0.73f else 0.67f
        if (peak <= knee) return

        // Reserve room below the film curves' upper endpoint. The shared
        // gain keeps RGB ratios intact and the shoulder has no flat cutoff.
        val gain = shoulder(peak, knee, 0.98f) / peak
        for (c in 0..2) rgb[c] *= gain
    }

    private fun shoulder(value: Float, knee: Float, ceiling: Float): Float {
        if (value <= knee) return value
        val range = ceiling - knee
        val above = value - knee
        return knee + range * (above / (above + range))
    }

    private fun fitHighlightGamut(rgb: FloatArray, knee: Float, ceiling: Float) {
        val peak = maxOf(rgb[0], rgb[1], rgb[2])
        if (peak <= knee) return

        // Contract chroma about a shared neutral axis. This keeps the
        // direction of the colour and avoids darkening a bright sky just
        // because its blue channel would hit the boundary first.
        val gray = (rgb[0] + 2f * rgb[1] + rgb[2]) * 0.25f
        val mappedGray = shoulder(gray, knee, ceiling)
        val spread = peak - gray
        val chroma = if (spread > 1e-6f) {
            ((shoulder(peak, knee, ceiling) - mappedGray) / spread).coerceIn(0f, 1f)
        } else 1f
        for (i in 0..2) rgb[i] = mappedGray + (rgb[i] - gray) * chroma
    }

    // ---------------------------------------------------------------- 基础算子

    /** 单段贝塞尔查表（`_bezier_t`），values 为整张表（tone 40 点）。 */
    private fun bezier(
        values: FloatArray,
        edges: FloatArray,
        x: Float,
    ): Float = bezierRow(values, 0, edges, x)

    /**
     * 从多行表里取一行做贝塞尔：`curves` 是 3 条 31 点曲线（每行 10 段 × 3 + 1），
     * `offset = 通道序号 × 31`。段内 4 个控制点连续排布（步长 1），与 `_bezier_t` 的
     * `values[k*3 .. k*3+3]` 同构。
     */
    private fun bezierRow(
        values: FloatArray,
        offset: Int,
        edges: FloatArray,
        x: Float,
    ): Float {
        var k = 0
        while (k < edges.size - 1 && edges[k + 1] <= x) k++
        if (k > edges.size - 2) k = edges.size - 2
        if (k < 0) k = 0
        val e0 = edges[k]
        val e1 = edges[k + 1]
        val t = if (e1 - e0 != 0f) (x - e0) / (e1 - e0) else 0f
        val s = 1f - t
        val base = offset + k * 3
        val v0 = values[base]
        val v1 = values[base + 1]
        val v2 = values[base + 2]
        val v3 = values[base + 3]
        return v0 * (s * s * s) + 3f * v1 * t * (s * s) + 3f * v2 * (t * t) * s + v3 * (t * t * t)
    }

    private fun dot(m: FloatArray, row: Int, r: Float, g: Float, b: Float): Float =
        m[row * 3] * r + m[row * 3 + 1] * g + m[row * 3 + 2] * b

    private fun hueDeg(cb: Float, cr: Float): Float {
        val d = Math.toDegrees(atan2(-cr, -cb).toDouble()).toFloat()
        return FilmMath.rem(d, 360f)
    }

    private fun mod(a: Int, m: Int): Int = ((a % m) + m) % m

    /**
     * `_knot_pos_t`：把值映射到节点轴上的位置，返回 (k0, frac)，写进 [knotK]/[knotF] 的
     * 第 `slot` 格（0 = 亮度轴，1 = 彩度轴）。用预分配数组避免逐像素分配。
     */
    private fun knotPos(knots: FloatArray, v: Float, slot: Int) {
        var k = 0
        while (k < knots.size - 1 && knots[k + 1] <= v) k++
        if (k > knots.size - 2) k = knots.size - 2
        if (k < 0) k = 0
        val x0 = knots[k]
        val x1 = knots[k + 1]
        val t = if (x1 - x0 != 0f) ((v - x0) / (x1 - x0)).coerceIn(0f, 1f) else 0f
        val p = (k + t).coerceIn(0f, knots.size - 1f)
        var k0 = floor(p).toInt()
        if (k0 > knots.size - 2) k0 = knots.size - 2
        if (k0 < 0) k0 = 0
        knotK[slot] = k0
        knotF[slot] = p - k0
    }

    private fun applyCube(rgb: FloatArray, cube: FloatArray, out: FloatArray) {
        val bx = cubeBase(rgb[0])
        val by = cubeBase(rgb[1])
        val bz = cubeBase(rgb[2])
        val fx = cubeFrac(rgb[0], bx)
        val fy = cubeFrac(rgb[1], by)
        val fz = cubeFrac(rgb[2], bz)
        var r0 = 0f
        var r1 = 0f
        var r2 = 0f
        for (zz in 0 until 2) {
            val wz = if (zz == 0) 1f - fz else fz
            if (wz == 0f) continue
            for (yy in 0 until 2) {
                val wy = if (yy == 0) 1f - fy else fy
                if (wy == 0f) continue
                for (xx in 0 until 2) {
                    val wx = if (xx == 0) 1f - fx else fx
                    if (wx == 0f) continue
                    val w = wx * wy * wz
                    val idx = (((bz + zz) * 17 + (by + yy)) * 17 + (bx + xx)) * 3
                    r0 += w * cube[idx]
                    r1 += w * cube[idx + 1]
                    r2 += w * cube[idx + 2]
                }
            }
        }
        out[0] = r0
        out[1] = r1
        out[2] = r2
    }

    /** `clamp(floor(clamp(code,0,1.5) * 4095 / 256), max 15)`。 */
    private fun cubeBase(v: Float): Int {
        val code = v.coerceIn(0f, 1.5f) * 4095f
        var b = floor(code / 256f).toInt()
        if (b > 15) b = 15
        if (b < 0) b = 0
        return b
    }

    /** `(code - base*256) / (base == 15 ? 255 : 256)`。 */
    private fun cubeFrac(v: Float, base: Int): Float {
        val code = v.coerceIn(0f, 1.5f) * 4095f
        val denom = if (base == 15) 255f else 256f
        return (code - base * 256f) / denom
    }

    private fun encode(v: FloatArray, space: OutSpace, out: FloatArray) {
        val upper = if (preserveHighlightHeadroom && space != OutSpace.ADOBE) {
            maxOf(1f, maxOf(v[0], v[1], v[2]))
        } else 1f
        var r = v[0].coerceIn(0f, upper)
        var g = v[1].coerceIn(0f, upper)
        var b = v[2].coerceIn(0f, upper)
        if (space == OutSpace.ADOBE) {
            out[0] = r; out[1] = g; out[2] = b
            return
        }
        r = FilmMath.pow(r, FilmMath.ADOBE_GAMMA)
        g = FilmMath.pow(g, FilmMath.ADOBE_GAMMA)
        b = FilmMath.pow(b, FilmMath.ADOBE_GAMMA)
        val m = if (space == OutSpace.P3) FilmMath.ADOBE_TO_P3 else FilmMath.ADOBE_TO_SRGB
        FilmMath.mul(m, r, g, b, out)
        if (preserveHighlightHeadroom) fitHighlightGamut(out, knee = 0.96f, ceiling = 0.998f)
        for (c in 0..2) out[c] = FilmMath.srgbEncode(out[c].coerceIn(0f, 1f))
    }

    private fun applyCce(rgb: FloatArray) {
        // ycc = (rgb @ CCE_YCC.T) * 255
        val y0 = (CCE_YCC[0] * rgb[0] + CCE_YCC[1] * rgb[1] + CCE_YCC[2] * rgb[2]) * 255f
        val y1 = (CCE_YCC[3] * rgb[0] + CCE_YCC[4] * rgb[1] + CCE_YCC[5] * rgb[2]) * 255f
        val y2 = (CCE_YCC[6] * rgb[0] + CCE_YCC[7] * rgb[1] + CCE_YCC[8] * rgb[2]) * 255f
        var mn = rgb[0]
        if (rgb[1] < mn) mn = rgb[1]
        if (rgb[2] < mn) mn = rgb[2]
        mn *= 255f
        val c = hypot(y1, y2)
        val x = CCE_A_Y * y0 + (1f - CCE_A_Y) * mn - CCE_C_CH * c
        val h = FilmMath.rem(
            Math.toDegrees(atan2(-y1, y2).toDouble()).toFloat() + 720f - CCE_HUE_OFFSET,
            360f,
        )

        var q = 0f
        if (modeD) {
            val zone = FloatArray(6) { MODE_D_A[ef] }
            for (k in 0 until 3) zone[k] = MODE_D_R[ef]
            val qe = evalSector(CCE_EDGES_E, CCE_VECS_E, CCE_X_E[0], CCE_X_E[1], zone, h, x, y1, y2)
            val qb = evalSector(CCE_EDGES_B, CCE_VECS_B, CCE_X_B[0], CCE_X_B[1], null, h, x, y1, y2)
            val fe = ((CCE_A[2] - x) / CCE_A[3]).coerceIn(0f, 1f)
            val qeA = (CCE_A[0] * y1 + CCE_A[1] * y2) * fe *
                ((CCE_A[4] - h) / CCE_A[5]).coerceIn(0f, 1f)
            val inA = h >= 134f && h <= 194.2f
            val we = if (h < 134f) 1f else if (h < 273.9f) 0f else ((h - 273.9f) / (307.6f - 273.9f)).coerceIn(0f, 1f)
            val wb = if (h < 134f) 0f else if (h <= 278.5f) 1f else ((318.9f - h) / (318.9f - 278.5f)).coerceIn(0f, 1f)
            q = (if (inA) MODE_D_A[ef] * qeA else we * qe) + MODE_D_B[bf] * wb * qb
        } else {
            val qe = if (ef > 0) evalSector(CCE_EDGES_E, CCE_VECS_E, CCE_X_E[0], CCE_X_E[1], null, h, x, y1, y2) else 0f
            val qb = if (bf > 0) evalSector(CCE_EDGES_B, CCE_VECS_B, CCE_X_B[0], CCE_X_B[1], null, h, x, y1, y2) else 0f
            q = when {
                bf == 0 -> (ef * 0.5f) * qe
                ef == 0 -> (bf * 0.5f) * qb
                else -> {
                    val fe = ((CCE_A[2] - x) / CCE_A[3]).coerceIn(0f, 1f)
                    val qeA = (CCE_A[0] * y1 + CCE_A[1] * y2) * fe *
                        ((CCE_A[4] - h) / CCE_A[5]).coerceIn(0f, 1f)
                    val inA = h >= 134f && h <= 194.2f
                    val we = if (h < 134f) 1f else if (h < 273.9f) 0f else ((h - 273.9f) / (307.6f - 273.9f)).coerceIn(0f, 1f)
                    val wb = if (h < 134f) 0f else if (h <= 278.5f) 1f else ((318.9f - h) / (318.9f - 278.5f)).coerceIn(0f, 1f)
                    (ef * 0.5f) * (if (inA) qeA else we * qe) + (bf * 0.5f) * wb * qb
                }
            }
        }
        val qc = if (q < 0f) 0f else q
        for (k in 0 until 3) {
            val v = rgb[k] - qc / 255f
            rgb[k] = v.coerceIn(0f, 1f)
        }
    }

    private fun evalSector(
        edges: FloatArray,
        vecs: FloatArray,
        xMin: Float,
        xMax: Float,
        scale: FloatArray?,
        h: Float,
        x: Float,
        cb: Float,
        cr: Float,
    ): Float {
        var i0 = -1
        for (k in edges.indices) if (edges[k] <= h) i0 = k
        if (i0 < 0) i0 = edges.size - 1
        val i1 = (i0 + 1) % edges.size
        val span = FilmMath.rem(edges[i1] - edges[i0], 360f)
        val t = if (span != 0f) FilmMath.rem(h - edges[i0], 360f) / span else 0f
        val f = ((xMax - x) / (xMax - xMin)).coerceIn(0f, 1f)
        val s0 = scale?.get(i0) ?: 1f
        val s1 = scale?.get(i1) ?: 1f
        val v0 = vecs[i0 * 2] * cb + vecs[i0 * 2 + 1] * cr
        val v1 = vecs[i1 * 2] * cb + vecs[i1 * 2 + 1] * cr
        return ((1f - t) * s0 * v0 + t * s1 * v1) * f
    }

    companion object {
        // ---- 与 gpu_engine 逐位一致的常量 ----
        private const val FRONT_GAIN = 0.996683f
        private const val FRONT_PEDESTAL = 0.000123f
        private val FRONT_M = floatArrayOf(
            1.175569f, -0.086910f, -0.088659f,
            -0.026913f, 0.990242f, 0.036671f,
            -0.132675f, 0.143012f, 0.989663f,
        )
        private val COLOR_GAIN = floatArrayOf(
            102f, 109f, 115f, 122f, 128f, 134f, 141f, 147f, 154f,
        ).map { it / 128f }.toFloatArray()
        private val WB_SHIFT_R = floatArrayOf(
            554f, 641f, 735f, 782f, 834f, 892f, 913f, 945f, 977f, 1024f,
            1050f, 1088f, 1124f, 1159f, 1242f, 1315f, 1417f, 1612f, 1896f,
        ).map { it / 1024f }.toFloatArray()
        private val WB_SHIFT_B = floatArrayOf(
            587f, 665f, 755f, 800f, 852f, 904f, 932f, 953f, 990f, 1024f,
            1041f, 1064f, 1095f, 1120f, 1169f, 1225f, 1278f, 1398f, 1534f,
        ).map { it / 1024f }.toFloatArray()

        /**
         * tone40 的**分段边表**（14 点 → 13 段），与 `gpu_engine.TONE_EDGES` 一致。
         * 注意别和 `look.edges`（11 点，给 3×31 编码曲线用）搞混——用错会让整图系统性偏 1/255。
         */
        private val TONE_EDGES = floatArrayOf(
            0f, 16f, 32f, 64f, 128f, 256f, 512f, 1024f,
            2048f, 4096f, 6144f, 8192f, 12288f, 16384f,
        )

        private val HUERES_YK = floatArrayOf(0.10f, 0.25f, 0.35f, 0.45f, 0.55f, 0.70f)
        private val HUERES_CK = floatArrayOf(0.0f, 0.08f, 0.14f, 0.20f, 0.24f, 0.27f, 0.30f, 0.34f)
        private const val HUEGAIN_HUES = 36
        private const val HUEGAIN_YS = 5
        private const val HUERES_YKN = 6
        private const val HUERES_CKN = 8
        private const val HUEGAIN_Y0 = 0.075f
        private const val HUEGAIN_DY = 0.18125f

        private val CCE_YCC = floatArrayOf(
            0.2988f, 0.5869f, 0.1143f,
            -0.1689f, -0.3311f, 0.5000f,
            0.5000f, -0.4189f, -0.0811f,
        )
        private const val CCE_A_Y = 0.8452f
        private const val CCE_C_CH = 0.3693f
        private val CCE_X_E = floatArrayOf(159.0924f - 162.7657f, 159.0924f)
        private val CCE_X_B = floatArrayOf(215.0538f - 50.2728f, 215.0538f)
        private val CCE_A = floatArrayOf(-0.3167f, -0.4593f, 155.2244f, 147.0820f, 550.9013f, 518.9044f)
        private const val CCE_HUE_OFFSET = 1.5509f
        private val CCE_EDGES_E = floatArrayOf(47f, 83f, 156f, 174f, 286f, 347f)
        private val CCE_VECS_E = floatArrayOf(
            -0.4909f, 0.1811f, -0.8408f, 0.5362f, -1.0484f, 0.1238f,
            0.0000f, 0.0000f, 0.2013f, 0.4390f, -0.3056f, 0.7095f,
        )
        private val CCE_EDGES_B = floatArrayOf(47f, 83f, 168f, 189f, 260f, 295f, 355f)
        private val CCE_VECS_B = floatArrayOf(
            0.0000f, 0.0000f, 0.0000f, 0.0000f, 0.0000f, 0.0000f,
            1.3373f, -0.2973f, 0.6737f, 0.0068f, 0.2588f, -0.0512f, 0.0000f, 0.0000f,
        )
        private val MODE_D_A = floatArrayOf(96f / 256f, 176f / 256f, 1.0f)
        private val MODE_D_R = floatArrayOf(32f / 256f, 144f / 256f, 1.0f)
        private val MODE_D_B = floatArrayOf(96f / 256f, 176f / 256f, 1.0f)

        /** `_resolve_tone_np`：DR + Highlight + Shadow → 40 点表。 */
        fun resolveTone(look: X100Look, highlight: Float, shadow: Float, dr: Int): FloatArray {
            val rowBase = (if (dr == 200) 1 else 0) * 7 * 40
            fun interpC40(v0: Float): FloatArray {
                val v = v0.coerceIn(-2f, 4f) + 2f
                var i0 = floor(v).toInt()
                if (i0 > 5) i0 = 5
                if (i0 < 0) i0 = 0
                val frac = v - i0
                val out = FloatArray(40)
                val a = rowBase + i0 * 40
                val b = rowBase + (i0 + 1) * 40
                for (k in 0 until 40) {
                    out[k] = look.shadows[a + k] * (1f - frac) + look.shadows[b + k] * frac
                }
                return out
            }
            val sh = interpC40(shadow)
            if (highlight == shadow) return sh
            val hi = interpC40(highlight)
            val out = FloatArray(40)
            System.arraycopy(sh, 0, out, 0, 24)
            System.arraycopy(hi, 24, out, 24, 16)
            return out
        }
    }
}
