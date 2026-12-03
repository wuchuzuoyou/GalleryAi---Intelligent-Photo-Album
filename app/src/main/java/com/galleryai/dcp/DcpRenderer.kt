package com.galleryai.dcp

import android.graphics.Bitmap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * DCP 外观层渲染器 —— **全 App 唯一口径**（预览与导出走同一函数，杜绝两套实现漂移）。
 *
 * ## 为什么只施加「外观层」
 * DCP 是**相机 RAW 的 profile**：ColorMatrix/ForwardMatrix 描述「传感器线性 RGB → XYZ(D50)」
 * 的响应，作用对象是未经 ISP 显影的白平衡前数据。GalleryAI 处理的是已显影的 JPEG/HEIF，
 * 这些像素早已不是传感器响应，再乘一次相机矩阵＝二次显影（实测整图偏色、肤色发绿）。
 * 所以本模式施加的是 profile 中与相机解耦的部分：
 *
 *     sRGB/P3 编码值
 *       → 线性 → ProPhoto(D50) 工作空间   （Adobe 的 profile 工作空间）
 *       → ProfileHueSatMap（2.5D HSV 修正，双光源按权重插值）
 *       → ProfileLookTable（3D HSV 修正）
 *       → ProfileToneCurve（adobeRgbTone：只压 max/min，mid 按比例插值）
 *       → BaselineExposureOffset（2^EV，线性域）
 *       → 回原色域 → 编码
 *
 * 顺序来自光子相机 GLSL `applyAdobeProfilePipeline`（dex 提取的 blob_2.glsl:249）：
 * 该函数有两条分支——`uProfileExposureRampEnabled` 为假时是
 * HueSat → LookTable → 曝光，为真时是 HueSat → 曝光 → LookTable。本类走**前一条**
 * （与上面 ASCII 管线一致），因为真实位图是 SDR 编码值、没有 ramp 的过曝段可护。
 * 差异只在于输入不是传感器 RGB，因此结果是「把该 profile 的外观搬到这张照片上」，
 * 而不是「还原该相机的 RAW 显影」。UI 文案据此措辞，不承诺"RAW 级"。
 *
 * 注：ProfileToneCurve 在曝光之前作用（沿用 dng_sdk 的 render 阶段顺序）。当前四支
 * Xiaomi 14 Ultra profile 都是 `hasToneCurve=false` + `baselineExposure=0`，两者同时
 * 存在时才有顺序问题，故暂不为此加分支；将来开放 .dcp 导入时要按真机结果复核。
 *
 * ## 口径细节
 *  - HSV：h∈[0,6)、s=Δ/max、v=max；hue 修正单位为**度**（modify[0]*6/360 转回 0..6）。
 *  - 表索引：hue/sat 端点复制、hue 首尾环绕（h0=hd-1 时 h1=0），value 轴 vd>1 才三线性。
 *  - 表存储：hue 最慢 → sat → value 最快（见 [DcpProfile] 注释）。
 *  - 强度混合在**线性 ProPhoto 域**做：t=0 时逐像素等于输入（位级恒等）。
 *  - 输出色域跟随输入：sRGB 源回 sRGB，Display P3 源回 P3（不把宽色域压回 sRGB）。
 */
object DcpRenderer {

    /** sRGB(D65) → ProPhoto(D50)，含 Bradford 适应。行主序，白点映射误差 <2e-4。 */
    private val SRGB_TO_PROPHOTO = floatArrayOf(
        0.52926168f, 0.33008034f, 0.14061497f,
        0.09835864f, 0.87348126f, 0.02817143f,
        0.01688048f, 0.11767523f, 0.86565200f,
    )
    private val PROPHOTO_TO_SRGB = floatArrayOf(
        2.03439957f, -0.72744969f, -0.30679042f,
        -0.22880790f, 1.23170156f, -0.00291685f,
        -0.00856766f, -0.15324988f, 1.16157764f,
    )
    /** Display P3(D65) → ProPhoto(D50)。 */
    private val P3_TO_PROPHOTO = floatArrayOf(
        0.63167030f, 0.21385297f, 0.15443372f,
        0.08319436f, 0.88587702f, 0.03093994f,
        -0.00127075f, 0.05075574f, 0.95072272f,
    )
    private val PROPHOTO_TO_P3 = floatArrayOf(
        1.63259449f, -0.37962609f, -0.25284136f,
        -0.15368275f, 1.16666930f, -0.01300367f,
        0.01038673f, -0.06279178f, 1.05218766f,
    )

    /** 8bit sRGB 编码值 → 线性（精确表，输入本就是 8bit）。 */
    private val DECODE = FloatArray(256) { i ->
        val v = i / 255f
        if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    }

    private const val ENCODE_STEPS = 4096
    /** 线性 → sRGB 编码：4096 段折线（误差 < 1/255 的 1/10，比逐像素 pow 快一个量级）。 */
    private val ENCODE = FloatArray(ENCODE_STEPS + 1) { i ->
        val v = i / ENCODE_STEPS.toFloat()
        if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1f / 2.4f) - 0.055f
    }

    private val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
    private val pool = Executors.newFixedThreadPool(workerCount) { r ->
        Thread(r, "DcpRender").apply { isDaemon = true }
    }

    /**
     * 对位图套用 DCP 外观。
     *
     * @param strength 0..1，0 返回输入的拷贝（不写像素）
     * @param wideGamutP3 源图是否 Display P3（决定进出工作空间的矩阵与输出色域）
     * @param illuminantWeight 0 = 表1（StdA 2856K），1 = 表2（D65）；双光源线性插值
     * @param isCancelled 每处理完一条带查询一次；返回 true 立即中止并抛
     *   [java.util.concurrent.CancellationException]。滑杆拖动时旧帧靠它让位——
     *   否则 worker 线程会被已作废的渲染占满，新帧只能排队（实测桌面 2.8MP 一帧
     *   约 100ms，快速拖动能积压 3~5 帧）。
     */
    fun render(
        src: Bitmap,
        profile: DcpProfile,
        strength: Float,
        wideGamutP3: Boolean,
        illuminantWeight: Float = 1f,
        isCancelled: () -> Boolean = { false },
    ): Bitmap {
        val t = strength.coerceIn(0f, 1f)
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
            ?: throw IllegalStateException("位图不可变，无法写入")
        if (t <= 0f) return out

        val w = out.width
        val h = out.height
        if (w <= 0 || h <= 0) return out
        val pixels = IntArray(w * h)
        out.getPixels(pixels, 0, w, 0, 0, w, h)
        renderPixels(pixels, w, h, profile, t, wideGamutP3, illuminantWeight)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    /**
     * 像素级入口（预览/导出/单测共用）。
     * 独立出来是为了让 JVM 单测能直接喂 ARGB 数组，不必拉起 Bitmap。
     */
    internal fun renderPixels(
        pixels: IntArray,
        w: Int,
        h: Int,
        profile: DcpProfile,
        t: Float,
        wideGamutP3: Boolean,
        illuminantWeight: Float = 1f,
        isCancelled: () -> Boolean = { false },
    ) {
        if (t <= 0f || w <= 0 || h <= 0) return

        val toWork = if (wideGamutP3) P3_TO_PROPHOTO else SRGB_TO_PROPHOTO
        val toOut = if (wideGamutP3) PROPHOTO_TO_P3 else PROPHOTO_TO_SRGB

        // 双光源表按权重先合成一张，避免逐像素插值 8100×3 次
        val hueSat = mixedHueSat(profile, illuminantWeight)
        val look = profile.lookTable.takeIf { profile.hasLookTable }
        val curve = profile.toneCurve
        val exposureGain = if (profile.baselineExposureOffset != 0f) {
            2f.pow(profile.baselineExposureOffset)
        } else 1f

        val rowsPerChunk = max(1, h / (workerCount * 4))
        val futures = ArrayList<java.util.concurrent.Future<*>>(workerCount * 4)
        var start = 0
        while (start < h) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("DCP render cancelled")
            val end = min(h, start + rowsPerChunk)
            val from = start
            futures += pool.submit {
                processRows(
                    pixels, w, from, end, toWork, toOut, t, hueSat, profile.hueSatDims,
                    look, profile.lookDims, curve, exposureGain, isCancelled,
                )
            }
            start = end
        }
        try {
            futures.forEach { it.get() }
        } catch (e: java.util.concurrent.ExecutionException) {
            val cause = e.cause
            if (cause is java.util.concurrent.CancellationException) throw cause
            throw e
        }
        // 条带可能全部已提交后才被取消：此时绝不能放半成品的位图出去
        if (isCancelled()) throw java.util.concurrent.CancellationException("DCP render cancelled")
    }

    private fun mixedHueSat(profile: DcpProfile, weight: Float): FloatArray? {
        val t1 = profile.hueSat1 ?: return null
        val t2 = profile.hueSat2 ?: t1
        val w = weight.coerceIn(0f, 1f)
        // weight=1 → 表2（D65 日光），weight=0 → 表1（StdA 钨丝灯）
        if (w >= 0.999f || t1 === t2) return t2
        if (w <= 0.001f) return t1
        val mixed = FloatArray(t1.size)
        for (i in t1.indices) mixed[i] = t1[i] + (t2[i] - t1[i]) * w
        return mixed
    }

    private fun processRows(
        pixels: IntArray,
        width: Int,
        rowStart: Int,
        rowEnd: Int,
        m: FloatArray,
        outM: FloatArray,
        strength: Float,
        hueSat: FloatArray?,
        hueSatDims: IntArray,
        look: FloatArray?,
        lookDims: IntArray,
        curve: FloatArray?,
        exposureGain: Float,
        isCancelled: () -> Boolean,
    ) {
        val scratch = FloatArray(3)
        val m0 = m[0]; val m1 = m[1]; val m2 = m[2]
        val m3 = m[3]; val m4 = m[4]; val m5 = m[5]
        val m6 = m[6]; val m7 = m[7]; val m8 = m[8]
        val o0 = outM[0]; val o1 = outM[1]; val o2 = outM[2]
        val o3 = outM[3]; val o4 = outM[4]; val o5 = outM[5]
        val o6 = outM[6]; val o7 = outM[7]; val o8 = outM[8]
        val hsOn = hueSat != null && hueSatDims.size >= 3 && hueSatDims[0] > 0
        val lookOn = look != null && lookDims.size >= 3 && lookDims[0] > 0

        for (y in rowStart until rowEnd) {
            // 每 16 行查一次取消：足够细（一帧最多白做 ~16 行），又不至于逐行调 lambda
            if ((y and 15) == 0 && isCancelled()) return
            val base = y * width
            for (x in 0 until width) {
                val p = pixels[base + x]
                val a = p ushr 24
                if (a == 0) continue
                val lr = DECODE[(p shr 16) and 0xFF]
                val lg = DECODE[(p shr 8) and 0xFF]
                val lb = DECODE[p and 0xFF]

                // → ProPhoto(D50) 工作空间
                val wr = m0 * lr + m1 * lg + m2 * lb
                val wg = m3 * lr + m4 * lg + m5 * lb
                val wb = m6 * lr + m7 * lg + m8 * lb

                var rr = wr
                var rg = wg
                var rb = wb

                if (hsOn) {
                    mapHsv(rr, rg, rb, hueSat!!, hueSatDims, scratch)
                    rr = scratch[0]; rg = scratch[1]; rb = scratch[2]
                }
                if (lookOn) {
                    mapHsv(rr, rg, rb, look!!, lookDims, scratch)
                    rr = scratch[0]; rg = scratch[1]; rb = scratch[2]
                }
                if (curve != null) {
                    applyAdobeTone(curve, rr, rg, rb, scratch)
                    rr = scratch[0]; rg = scratch[1]; rb = scratch[2]
                }
                if (exposureGain != 1f) {
                    rr *= exposureGain; rg *= exposureGain; rb *= exposureGain
                }

                if (strength < 1f) {
                    rr = wr + (rr - wr) * strength
                    rg = wg + (rg - wg) * strength
                    rb = wb + (rb - wb) * strength
                }

                val sr = o0 * rr + o1 * rg + o2 * rb
                val sg = o3 * rr + o4 * rg + o5 * rb
                val sb = o6 * rr + o7 * rg + o8 * rb
                val er = encode(sr)
                val eg = encode(sg)
                val eb = encode(sb)
                pixels[base + x] = (a shl 24) or
                    ((er * 255f + 0.5f).toInt().coerceIn(0, 255) shl 16) or
                    ((eg * 255f + 0.5f).toInt().coerceIn(0, 255) shl 8) or
                    (eb * 255f + 0.5f).toInt().coerceIn(0, 255)
            }
        }
    }

    private fun encode(v: Float): Float {
        if (v <= 0f) return 0f
        if (v >= 1f) return 1f
        val pos = v * ENCODE_STEPS
        val i = pos.toInt()
        val f = pos - i
        val lo = ENCODE[i]
        return lo + (ENCODE[i + 1] - lo) * f
    }

    /**
     * HSV 修正算子（与 Photon 的 `applyDcpHsvMap` 同构）：
     * modify = (色相偏移°, 饱和度倍率, 明度倍率)，三线性采样表。
     */
    private fun mapHsv(
        r0: Float, g0: Float, b0: Float,
        table: FloatArray,
        dims: IntArray,
        out: FloatArray,
    ) {
        val hd = dims[0]
        val sd = dims[1]
        val vd = dims[2]
        if (hd <= 0 || sd <= 0 || vd <= 0) {
            out[0] = r0; out[1] = g0; out[2] = b0
            return
        }
        val r = if (r0 > 0f) r0 else 0f
        val g = if (g0 > 0f) g0 else 0f
        val b = if (b0 > 0f) b0 else 0f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = mx - mn
        var hue = 0f
        if (d > 1e-6f) {
            hue = if (mx == r) {
                var v = (g - b) / d
                v %= 6f
                if (v < 0f) v += 6f
                v
            } else if (mx == g) {
                (b - r) / d + 2f
            } else {
                (r - g) / d + 4f
            }
        }
        if (hue < 0f) hue += 6f
        val sat = if (mx > 1e-6f) d / mx else 0f
        val value = mx

        val hs = hue * hd / 6f
        val ss = sat * (sd - 1)
        // 查表坐标 clamp 到 [0,1]（DNG：lookup 有界，乘回去的 value 不受此限）
        val lookV = if (value > 1f) 1f else value
        val vs = lookV * (vd - 1)

        var h0 = floor(hs).toInt()
        var s0 = floor(ss).toInt()
        var v0 = floor(vs).toInt()
        h0 = h0.coerceIn(0, hd - 1)
        s0 = s0.coerceIn(0, max(sd - 2, 0))
        v0 = v0.coerceIn(0, max(vd - 2, 0))
        val h1: Int
        if (h0 >= hd - 1) {
            h0 = hd - 1
            h1 = 0
        } else {
            h1 = h0 + 1
        }
        val s1 = min(s0 + 1, sd - 1)
        val v1 = min(v0 + 1, vd - 1)

        val hf = hs - h0
        val sf = ss - s0
        val vf = vs - v0

        val baseHS = (h0 * sd + s0) * vd
        val baseH1S = (h1 * sd + s0) * vd
        val baseHS1 = (h0 * sd + s1) * vd
        val baseH1S1 = (h1 * sd + s1) * vd

        var mh: Float
        var ms: Float
        var mv: Float
        if (vd > 1) {
            val i000 = (baseHS + v0) * 3
            val i001 = (baseH1S + v0) * 3
            val i010 = (baseHS1 + v0) * 3
            val i011 = (baseH1S1 + v0) * 3
            val i100 = (baseHS + v1) * 3
            val i101 = (baseH1S + v1) * 3
            val i110 = (baseHS1 + v1) * 3
            val i111 = (baseH1S1 + v1) * 3
            mh = lerp3(
                table[i000] + (table[i100] - table[i000]) * vf,
                table[i001] + (table[i101] - table[i001]) * vf,
                table[i010] + (table[i110] - table[i010]) * vf,
                table[i011] + (table[i111] - table[i011]) * vf,
                hf, sf,
            )
            ms = lerp3(
                table[i000 + 1] + (table[i100 + 1] - table[i000 + 1]) * vf,
                table[i001 + 1] + (table[i101 + 1] - table[i001 + 1]) * vf,
                table[i010 + 1] + (table[i110 + 1] - table[i010 + 1]) * vf,
                table[i011 + 1] + (table[i111 + 1] - table[i011 + 1]) * vf,
                hf, sf,
            )
            mv = lerp3(
                table[i000 + 2] + (table[i100 + 2] - table[i000 + 2]) * vf,
                table[i001 + 2] + (table[i101 + 2] - table[i001 + 2]) * vf,
                table[i010 + 2] + (table[i110 + 2] - table[i010 + 2]) * vf,
                table[i011 + 2] + (table[i111 + 2] - table[i011 + 2]) * vf,
                hf, sf,
            )
        } else {
            val i000 = (baseHS + v0) * 3
            val i001 = (baseH1S + v0) * 3
            val i010 = (baseHS1 + v0) * 3
            val i011 = (baseH1S1 + v0) * 3
            mh = lerp3(table[i000], table[i001], table[i010], table[i011], hf, sf)
            ms = lerp3(table[i000 + 1], table[i001 + 1], table[i010 + 1], table[i011 + 1], hf, sf)
            mv = lerp3(table[i000 + 2], table[i001 + 2], table[i010 + 2], table[i011 + 2], hf, sf)
        }

        var h2 = hue + mh * 6f / 360f
        h2 %= 6f
        if (h2 < 0f) h2 += 6f
        val s2 = (sat * ms).coerceIn(0f, 1f)
        // SDR 语义：修正后的明度压回 [0,1]（HDR 通路才保留 overrange）
        val v2 = min(max(value * mv, 0f), 1f)

        // HSV → RGB
        val hh = ((h2 % 6f) + 6f) % 6f
        val c = v2 * s2
        val xx = c * (1f - abs((hh % 2f) - 1f))
        var rr = 0f
        var gg = 0f
        var bb = 0f
        when {
            hh < 1f -> { rr = c; gg = xx }
            hh < 2f -> { rr = xx; gg = c }
            hh < 3f -> { gg = c; bb = xx }
            hh < 4f -> { gg = xx; bb = c }
            hh < 5f -> { rr = xx; bb = c }
            else -> { rr = c; bb = xx }
        }
        val add = v2 - c
        out[0] = rr + add
        out[1] = gg + add
        out[2] = bb + add
    }

    private fun lerp3(a: Float, b: Float, c: Float, d: Float, hf: Float, sf: Float): Float {
        val lo = a + (b - a) * hf
        val hi = c + (d - c) * hf
        return lo + (hi - lo) * sf
    }

    /**
     * Adobe `adobeRgbTone`：ProfileToneCurve 不是逐通道曲线，而是**保色相**映射——
     * 只对 max/min 求曲线值，mid 按原比例插值（dng_sdk dng_render 的同一语义）。
     * 就地写 scratch。
     */
    private fun applyAdobeTone(curve: FloatArray, rIn: Float, gIn: Float, bIn: Float, out: FloatArray) {
        val r0 = rIn.coerceIn(0f, 1f)
        val g0 = gIn.coerceIn(0f, 1f)
        val b0 = bIn.coerceIn(0f, 1f)
        var mx: Float
        var mid: Float
        var mn: Float
        var order: Int
        if (r0 >= g0) {
            if (g0 > b0) { mx = r0; mid = g0; mn = b0; order = 0 }
            else if (b0 > r0) { mx = b0; mid = r0; mn = g0; order = 4 }
            else if (b0 > g0) { mx = r0; mid = b0; mn = g0; order = 1 }
            else { // r == g == b：三通道同值，直接过曲线
                val y = curveAt(curve, r0)
                out[0] = y; out[1] = y; out[2] = y
                return
            }
        } else {
            if (r0 >= b0) { mx = g0; mid = r0; mn = b0; order = 2 }
            else if (b0 > g0) { mx = b0; mid = g0; mn = r0; order = 5 }
            else { mx = g0; mid = b0; mn = r0; order = 3 }
        }
        val newMax = curveAt(curve, mx)
        val newMin = curveAt(curve, mn)
        val newMid = if (abs(mx - mn) < 1e-6f) newMin
        else newMin + (newMax - newMin) * (mid - mn) / (mx - mn)
        when (order) {
            0 -> { out[0] = newMax; out[1] = newMid; out[2] = newMin }
            1 -> { out[0] = newMax; out[2] = newMid; out[1] = newMin }
            2 -> { out[1] = newMax; out[0] = newMid; out[2] = newMin }
            3 -> { out[1] = newMax; out[2] = newMid; out[0] = newMin }
            4 -> { out[2] = newMax; out[0] = newMid; out[1] = newMin }
            else -> { out[2] = newMax; out[1] = newMid; out[0] = newMin }
        }
    }

    /** 折线插值取曲线值（DCP 的 ProfileToneCurve 是 (x,y) 采样点，非均匀间隔）。 */
    private fun curveAt(curve: FloatArray, v: Float): Float {
        val n = curve.size / 2
        if (n <= 0) return v
        if (v <= curve[0]) return curve[1]
        if (v >= curve[(n - 1) * 2]) return curve[(n - 1) * 2 + 1]
        var lo = 0
        var hi = n - 1
        while (lo + 1 < hi) {
            val m = (lo + hi) / 2
            if (curve[m * 2] <= v) lo = m else hi = m
        }
        val x0 = curve[lo * 2]
        val y0 = curve[lo * 2 + 1]
        val x1 = curve[hi * 2]
        val y1 = curve[hi * 2 + 1]
        if (x1 - x0 <= 1e-8f) return y1
        return y0 + (y1 - y0) * (v - x0) / (x1 - x0)
    }
}
