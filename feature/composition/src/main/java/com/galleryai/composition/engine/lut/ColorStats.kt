package com.galleryai.composition.engine.lut

import kotlin.math.abs

/**
 * 一张图的色彩统计。**纯函数、零 Android 依赖、输入是 0..1 的 sRGB 编码值。**
 *
 * 它是 LUT 推荐的全部输入依据：题材之外的"这张照片现在是什么样"。
 * 与引擎既有的 SceneStats 同源同图（都跑在题材判定用的那张低分辨率图上），
 * 这样两者永远一致，也不额外增加一趟全图遍历——构图链路已经证明瓶颈是
 * 内存带宽与分配，多扫一遍图的代价比看起来大得多。
 */
data class ColorStats(
    // 影调
    override val p05Lum: Float,
    val p50Lum: Float,
    val p95Lum: Float,
    /** 亮度低于 2% 的像素占比（死黑）。 */
    val clipShadow: Float,
    /** 亮度高于 98% 的像素占比（死白）。 */
    override val clipHighlight: Float,
    /** 全局亮度标准差。 */
    val contrastGlobal: Float,
    /** 局部对比：相邻像素亮度差的均值。 */
    val contrastLocal: Float,
    // 色彩
    /** 平均 R − 平均 B，正 = 偏暖。 */
    val warmth: Float,
    /** 平均 G − (R+B)/2，正 = 偏绿（荧光灯 / 浓植被环境）。 */
    val castGreen: Float,
    val satP50: Float,
    val satP90: Float,
    /** 12 档色相直方图，按 chroma 加权、已归一。 */
    val hueHist: FloatArray,
    /** 主色相角（度，0..360）。 */
    val dominantHue: Float,
    // 语义相关
    /** 肤色像素占比。 */
    override val skinRatio: Float,
    /** 肤色区色相相对 30° 的偏移（归一化到 [-1,1]，正 = 偏黄）。 */
    override val skinWarmth: Float,
    /** 近灰像素（chroma < 0.045）占比；> 0.9 基本可判为黑白照。 */
    val monoRatio: Float,
    /** 高频能量代理（拉普拉斯幅值均值）：夜景 / 高 ISO 倾向。 */
    val noiseProxy: Float,
) : VetoMetrics {
    val isMonochrome: Boolean get() = monoRatio > 0.90f

    /** 是否已接近溢出：再加对比或加饱和就会切掉细节。 */
    val isNearClipping: Boolean
        get() = clipHighlight > 0.15f || clipShadow > 0.20f || satP90 > 0.85f

    /** 是否低光/高噪：强增艳的 LUT 会把噪声一起放大。 */
    val isLowLightNoisy: Boolean get() = p50Lum < 0.28f && noiseProxy > 0.055f

    // ---------------------------------------------------------------- 影调意图
    //
    // 为什么需要这三项:现有 toneFit 的隐含前提是"暗了就该抬"(liftNeed ∝ 0.22-p05),
    // 对故意压暗的伦勃朗光/剪影/夜景会把暗部洗成发灰糖水片。区分"刻意低调"与
    // "欠曝平光"不能只看 p50,还要看**高光有没有锚点**——暗部深邃 + 高光通透是
    // 光影比,暗部塌陷 + 高光发闷才是废片。
    //
    // 常数取证(tools/lut/tone_intent_probe.py,24 张基准集,端上 1024 口径):
    //   方案原稿的"noiseProxy < 0.045"闸门在本仓库实测触发率 **0/24**
    //   (noiseProxy 实测 0.037~0.192,中位 0.105)——这不是阈值偏严,是口径错位:
    //   noiseProxy 是拉普拉斯幅值均值,细密纹理(树叶/织物)同样把它顶高,拿它当
    //   "死黑噪点"会把有质感的低调片全部误杀。改用 clipShadow(近黑像素占比,
    //   同图实测 0.000~0.072)表达"未出现大面积死黑",触发率 4/24,符合真实分布。

    /**
     * 高光锚点强度 0..1:(p95−p50)/0.45。越大 = 高光越"有神"。
     *
     * 只描述"亮部离中位有多远",不判断好坏——平光片和高对比片都会给出中间值,
     * 真正的判据是它和 [lowKeyIntent] 的组合。
     */
    val highlightAnchor: Float
        get() = ((p95Lum - p50Lum) / 0.45f).coerceIn(0f, 1f)

    /**
     * 低调意图 0..1(连续的"保护强度",不是开关)。
     *
     * 触发条件:中位偏暗(p50 < 0.30)、高光仍通透(p95 > 0.70)、没有大面积死黑
     * (clipShadow < 0.15)。满足后按"多暗 × 高光多高"双线性放大。
     *
     * 为什么用连续值而不是 `> 0.5` 的布尔:实测基准集上 I_lowKey 的分布是
     * 0 / 0.06 / 0.22 / 0.48 / 0.54,硬阈值 0.5 会让同一张图在相邻亮度上
     * 反复横跳(liftNeed 突然从满值掉到 0),推荐结果在连拍里不稳定。
     */
    val lowKeyIntent: Float
        get() {
            if (p50Lum >= 0.30f || p95Lum <= 0.70f || clipShadow >= 0.15f) return 0f
            val darkness = ((0.32f - p50Lum) / 0.18f).coerceIn(0f, 1f)
            val anchor = ((p95Lum - 0.62f) / 0.22f).coerceIn(0f, 1f)
            return (darkness * anchor).coerceIn(0f, 1f)
        }

    /**
     * 高调意图 0..1:整体明亮(p50 > 0.68)且高光未爆(clipHighlight < 0.08)。
     *
     * 雪景、日系逆光人像、白底静物都落在这里。白底商品图(p50≈1.0)会被
     * clipHighlight ≈ 0.62~0.66 自动排除——那不是"高调审美",是背景过曝。
     */
    val highKeyIntent: Float
        get() {
            if (p50Lum <= 0.68f || clipHighlight >= 0.08f) return 0f
            val brightness = ((p50Lum - 0.62f) / 0.20f).coerceIn(0f, 1f)
            val headroom = 1f - (clipHighlight / 0.12f).coerceIn(0f, 1f)
            return (brightness * headroom).coerceIn(0f, 1f)
        }
}

object ColorStatsCalculator {

    const val HUE_BINS = 12

    /** 肤色判定：色相 10°~50°、有一定彩度、亮度不过暗不过曝。 */
    private const val SKIN_HUE_LO = 10f
    private const val SKIN_HUE_HI = 50f
    private const val SKIN_CHROMA_LO = 0.10f
    private const val SKIN_CHROMA_HI = 0.60f
    private const val SKIN_LUM_LO = 0.20f
    private const val SKIN_LUM_HI = 0.95f

    private const val MONO_CHROMA = 0.045f
    private const val CLIP_LO = 0.02f
    private const val CLIP_HI = 0.98f

    /**
     * @param rgb  长度 w*h*3，0..1 的 sRGB 编码值
     * @param width / [height] 用于局部对比与高频能量两项空间统计
     */
    fun compute(rgb: FloatArray, width: Int, height: Int): ColorStats {
        val n = width * height
        require(n > 0 && rgb.size >= n * 3) { "像素数组长度 ${rgb.size} 与 $width×$height 不符" }

        // 亮度直方图代替排序：分位数直接从 256 档累积，零分配、够精确
        val lumHist = IntArray(256)
        var sumR = 0f; var sumG = 0f; var sumB = 0f
        var sumLum = 0f; var sumLum2 = 0f
        var clipLo = 0; var clipHi = 0
        var chromaSum = 0f
        var monoCount = 0
        var skinCount = 0
        var skinHueSum = 0f
        val hueHist = FloatArray(HUE_BINS)
        var hueWeightSum = 0f
        val satHist = IntArray(256)

        val lum = FloatArray(n)
        for (i in 0 until n) {
            val r = rgb[i * 3]; val g = rgb[i * 3 + 1]; val b = rgb[i * 3 + 2]
            sumR += r; sumG += g; sumB += b
            val y = 0.2126f * r + 0.7152f * g + 0.0722f * b
            lum[i] = y
            sumLum += y; sumLum2 += y * y
            lumHist[(y * 255f).toInt().coerceIn(0, 255)]++
            if (y < CLIP_LO) clipLo++
            if (y > CLIP_HI) clipHi++

            val mx = maxOf(r, g, b)
            val mn = minOf(r, g, b)
            val chroma = mx - mn
            chromaSum += chroma
            satHist[(chroma * 255f).toInt().coerceIn(0, 255)]++
            if (chroma < MONO_CHROMA) monoCount++

            if (chroma > 0.02f) {
                val h = hueOf(r, g, b, mx, chroma)
                // 色相直方图按彩度加权：灰像素不该参与"主色相"的判断
                val w = chroma
                val bin = ((h / 360f) * HUE_BINS).toInt().coerceIn(0, HUE_BINS - 1)
                hueHist[bin] += w
                hueWeightSum += w

                if (h >= SKIN_HUE_LO && h <= SKIN_HUE_HI &&
                    chroma >= SKIN_CHROMA_LO && chroma <= SKIN_CHROMA_HI &&
                    y >= SKIN_LUM_LO && y <= SKIN_LUM_HI
                ) {
                    skinCount++
                    skinHueSum += h
                }
            }
        }

        // 局部对比与高频能量：一趟邻域差分
        var gradSum = 0f
        var lapSum = 0f
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                val c = lum[i]
                var lap = 0f
                var cnt = 0
                if (x + 1 < width) { gradSum += abs(lum[i + 1] - c); lap += lum[i + 1]; cnt++ }
                if (y + 1 < height) { gradSum += abs(lum[i + width] - c); lap += lum[i + width]; cnt++ }
                if (x > 0 && y > 0) { lap += lum[i - width - 1]; cnt++ }
                if (y > 0) { lap += lum[i - width]; cnt++ }
                if (cnt > 0) lapSum += abs(c - lap / cnt)
            }
        }
        val gradCount = ((width - 1).coerceAtLeast(1) * height +
            (height - 1).coerceAtLeast(1) * width).toFloat()

        val invN = 1f / n
        val meanLum = sumLum * invN
        val variance = (sumLum2 * invN - meanLum * meanLum).coerceAtLeast(0f)

        var dominant = 0
        for (i in 1 until HUE_BINS) if (hueHist[i] > hueHist[dominant]) dominant = i

        return ColorStats(
            p05Lum = percentileFromHist(lumHist, n, 5.0),
            p50Lum = percentileFromHist(lumHist, n, 50.0),
            p95Lum = percentileFromHist(lumHist, n, 95.0),
            clipShadow = clipLo * invN,
            clipHighlight = clipHi * invN,
            contrastGlobal = kotlin.math.sqrt(variance),
            contrastLocal = gradSum / gradCount,
            warmth = (sumR - sumB) * invN,
            castGreen = (sumG - (sumR + sumB) * 0.5f) * invN,
            satP50 = percentileFromHist(satHist, n, 50.0),
            satP90 = percentileFromHist(satHist, n, 90.0),
            hueHist = if (hueWeightSum > 0f) {
                FloatArray(HUE_BINS) { hueHist[it] / hueWeightSum }
            } else {
                FloatArray(HUE_BINS)
            },
            dominantHue = (dominant + 0.5f) / HUE_BINS * 360f,
            skinRatio = skinCount * invN,
            skinWarmth = if (skinCount > 0) {
                ((skinHueSum / skinCount) - 30f) / 30f
            } else {
                0f
            },
            monoRatio = monoCount * invN,
            noiseProxy = lapSum * invN,
        )
    }

    /** ARGB_8888 → 统计。Android Bitmap 的 getPixels 结果可直接传入。 */
    fun computeFromArgb(pixels: IntArray, width: Int, height: Int): ColorStats {
        val rgb = FloatArray(width * height * 3)
        for (i in pixels.indices) {
            val p = pixels[i]
            rgb[i * 3] = ((p shr 16) and 0xFF) / 255f
            rgb[i * 3 + 1] = ((p shr 8) and 0xFF) / 255f
            rgb[i * 3 + 2] = (p and 0xFF) / 255f
        }
        return compute(rgb, width, height)
    }

    /**
     * 由 256 档直方图求分位数（nearest-rank，与 CompositionMetrics.percentile 同口径：
     * 排名 = ceil(p/100 × n)，累加到该排名所在档，返回档中心）。
     *
     * 档中心是无偏估计，但最高档的中心是 255.5/255 > 1——超出定义域。
     * 这里对 1.0 做上钳位，保证"0..1 的输入不会算出大于 1 的分位数"。
     */
    internal fun percentileFromHist(hist: IntArray, total: Int, p: Double): Float {
        if (total <= 0) return 0f
        val rank = kotlin.math.ceil(p / 100.0 * total).toInt().coerceIn(1, total)
        var acc = 0
        for (i in hist.indices) {
            acc += hist[i]
            if (acc >= rank) return ((i + 0.5f) / 255f).coerceAtMost(1f)
        }
        return 1f
    }

    /** HSV 色相角（度，0..360）。mx/chroma 由调用方传入以避免重复计算。 */
    internal fun hueOf(r: Float, g: Float, b: Float, mx: Float, chroma: Float): Float {
        if (chroma <= 1e-6f) return 0f
        val h = when (mx) {
            r -> 60f * (((g - b) / chroma) % 6f)
            g -> 60f * (((b - r) / chroma) + 2f)
            else -> 60f * (((r - g) / chroma) + 4f)
        }
        return if (h < 0f) h + 360f else h
    }
}
