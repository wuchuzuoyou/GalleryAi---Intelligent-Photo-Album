package com.galleryai.composition.engine.lut

import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 端上 LUT 探针画像(用户导入流水线的"处理"步骤)。
 *
 * 与 tools/lut/scan_luts.py 同一口径的端上复刻:把一组已知 RGB 探针逐点过 LUT
 * (直接 [Lut3D.sample],与运行时逐像素口径一致),由"输出 vs 输入"的差值反推
 * [LutProfile] 的全部画像字段。探针在**非线性 sRGB 编码域**取值——与内置画像
 * 的口径一致,推荐器因此可以用同一套阈值消费两类画像。
 *
 * 强度定标(2026-09-23 P0-3 口径统一,方案附录 C-1 选①):
 *  - skinSafe = (1 - skinDe / 20).coerceIn(0, 1)      (skinDe=1.72→0.914, 8.01→0.600)
 *  - aggressiveness / maxStrength / defaultStrength 由 [strengthCalibration] 统一给出,
 *    与 tools/lut/make_shortlist.py 严格同一公式,并由 lut_strength_parity.json fixture 对拍钉死。
 *  旧实现的两套口径(0.565/aggr vs 0.9/(0.5+aggr)、分母各异)已在两个"校准点"上
 *  巧合一致、中间区域分歧明显——即方案 H3 记录的"两点拟合声称全域偏差<1%"错误,已废。
 *
 * 输入域判别:对数域(V-Log 等)LUT 作用在 sRGB 探针上会呈现极端灰阶映射
 * (中低段斜率爆炸/严重死黑或高光溢出),以 contrastGain/liftShadow/高光钳制
 * 三条经验阈值联合判定,判为对数域则该 LUT 不可用(failed)。
 */
object LutProfiler {

    /** 画像结果(不含 id/名称等元数据)。 */
    data class Probe(
        val warmthShift: Float,
        val castGreen: Float,
        val saturationGain: Float,
        val contrastGain: Float,
        val liftShadow: Float,
        val rollHighlight: Float,
        val skinDe: Float,
        val monoIndex: Float,
        val monoSafe: Boolean,
        /** P1-2 色相亲和:动作最大的纯色探针输入色相(度 0..360)。 */
        val hueAffinity: Float,
        /** 色相动作量归一 0..1(|Δsat|+|Δlum| 峰值 / 0.30)。 */
        val hueAffinityGain: Float,
        val aggressiveness: Float,
        val maxStrength: Float,
        val defaultStrength: Float,
    )

    /** 判定结果:可推荐画像,或拒收原因。 */
    sealed class Result {
        data class Ready(val probe: Probe) : Result()
        data class Rejected(val reason: String) : Result()
    }

    // ---- 探针集合(sRGB 编码域) ----

    // 灰阶 17 点(灰阶映射曲线:对比/暗部/高光)
    private val GRAYS: List<Float> = (0..16).map { it / 16f }

    // 肤色探针(东亚肤色域 4 点)
    private val SKINS = listOf(
        floatArrayOf(0.90f, 0.55f, 0.35f),
        floatArrayOf(0.86f, 0.62f, 0.48f),
        floatArrayOf(0.80f, 0.52f, 0.42f),
        floatArrayOf(0.94f, 0.72f, 0.60f),
    )

    // 彩色探针:基色 6 色 × 两档饱和度 + 常见场景色(植被/天空/日落/湖水)
    private val COLORS: List<FloatArray> = buildList {
        listOf(
            floatArrayOf(0.85f, 0.20f, 0.10f),   // 红
            floatArrayOf(0.10f, 0.80f, 0.20f),   // 绿
            floatArrayOf(0.20f, 0.25f, 0.85f),   // 蓝
            floatArrayOf(0.85f, 0.80f, 0.15f),   // 黄
            floatArrayOf(0.80f, 0.15f, 0.70f),   // 品
            floatArrayOf(0.15f, 0.75f, 0.80f),   // 青
        ).forEach { c ->
            add(c)
            add(floatArrayOf(c[0] * 0.55f + 0.22f, c[1] * 0.55f + 0.22f, c[2] * 0.55f + 0.22f))
        }
        add(floatArrayOf(0.30f, 0.50f, 0.22f)) // 植被
        add(floatArrayOf(0.45f, 0.62f, 0.85f)) // 天空
        add(floatArrayOf(0.92f, 0.45f, 0.20f)) // 日落
        add(floatArrayOf(0.20f, 0.45f, 0.55f)) // 湖水
        add(floatArrayOf(0.76f, 0.58f, 0.48f)) // 暖中性
        add(floatArrayOf(0.55f, 0.55f, 0.52f)) // 中灰彩
    }

    // P1-2 色相亲和探针:与 tools/lut/scan_luts.py 的 COLOR_PROBES 纯色六色
    // **同值同序**(red/green/blue/cyan/magenta/yellow),公式同款——
    // 动作 = |Δhsv_sat| + |ΔRec709亮度|,取峰值探针的输入色相为 hueAffinity。
    private val PURE_PROBES: List<FloatArray> = listOf(
        floatArrayOf(0.80f, 0.10f, 0.10f),   // red
        floatArrayOf(0.10f, 0.80f, 0.10f),   // green
        floatArrayOf(0.10f, 0.10f, 0.80f),   // blue
        floatArrayOf(0.10f, 0.80f, 0.80f),   // cyan
        floatArrayOf(0.80f, 0.10f, 0.80f),   // magenta
        floatArrayOf(0.80f, 0.80f, 0.10f),   // yellow
    )

    fun probe(lut: Lut3D): Result {
        val src = FloatArray(3)
        val dst = FloatArray(3)

        // ---- 灰阶映射曲线 ----
        val grayIn = GRAYS.toFloatArray()
        val grayOut = FloatArray(GRAYS.size)
        var grayChroma = 0f
        GRAYS.forEachIndexed { i, v ->
            src[0] = v; src[1] = v; src[2] = v
            lut.sample(src, dst)
            grayOut[i] = (dst[0] + dst[1] + dst[2]) / 3f
            grayChroma += chroma(dst)
        }
        grayChroma /= GRAYS.size

        fun mapAt(v: Float): Float {
            // 线性插值灰阶曲线
            val x = (v * 16f)
            val i = x.toInt().coerceIn(0, 15)
            val f = x - i
            return grayOut[i] + (grayOut[i + 1] - grayOut[i]) * f
        }

        // 对比增益:0.15~0.85 线性段斜率(输入斜率恒 1)
        val contrastGain = ((mapAt(0.85f) - mapAt(0.15f)) / 0.70f)
        // 暗部抬升:输入 0.05~0.20 段输出的平均偏移
        val liftShadow = ((mapAt(0.05f) - 0.05f) + (mapAt(0.125f) - 0.125f) + (mapAt(0.20f) - 0.20f)) / 3f
        // 高光滚降:0.85~0.95 段平均偏移(正=抬亮,负=压高光)
        val rollHighlight = ((mapAt(0.85f) - 0.85f) + (mapAt(0.95f) - 0.95f)) / 2f
        // 高光钳制:0.95 输入仍溢出到 >0.995(增艳 LUT 常见,但对数域表现为持续满格)
        val clipHigh = mapAt(0.95f) > 0.995f && mapAt(0.85f) > 0.985f

        // ---- 彩色探针统计 ----
        var warmSum = 0f; var greenSum = 0f
        var satRatioSum = 0f; var satRatioN = 0
        var outChromaSum = 0f; var inChromaSum = 0f
        for (c in COLORS) {
            src[0] = c[0]; src[1] = c[1]; src[2] = c[2]
            lut.sample(src, dst)
            warmSum += (dst[0] - dst[2]) - (c[0] - c[2])
            greenSum += (dst[1] - (dst[0] + dst[2]) / 2f) - (c[1] - (c[0] + c[2]) / 2f)
            val ci = chroma(c); val co = chroma(dst)
            outChromaSum += co; inChromaSum += ci
            if (ci > 0.08f) { satRatioSum += co / ci; satRatioN++ }
        }
        val warmthShift = warmSum / COLORS.size
        val castGreen = greenSum / COLORS.size
        val saturationGain = if (satRatioN > 0) satRatioSum / satRatioN - 1f else 0f
        val monoIndex = if (inChromaSum > 0f) outChromaSum / inChromaSum else 1f

        // ---- 肤色 ΔE00(均值) ----
        var skinDeSum = 0f
        for (c in SKINS) {
            src[0] = c[0]; src[1] = c[1]; src[2] = c[2]
            lut.sample(src, dst)
            skinDeSum += de00(c[0], c[1], c[2], dst[0], dst[1], dst[2])
        }
        val skinDe = skinDeSum / SKINS.size

        // ---- 输入域判别(对数域 LUT 套 sRGB 探针的典型畸变) ----
        if (contrastGain > 2.2f) {
            return Result.Rejected("疑似对数域输入(中低段斜率异常 ×${"%.2f".format(contrastGain)})，请改用 sRGB 域 LUT")
        }
        if (liftShadow < -0.28f) {
            return Result.Rejected("疑似对数域输入(暗部严重压死)")
        }
        if (clipHigh) {
            return Result.Rejected("疑似对数域输入(高光持续满格溢出)")
        }

        val monoSafe = grayChroma < 0.02f

        // ---- P1-2 色相亲和(与 scan_luts.py 严格同口径,见 PURE_PROBES 注释) ----
        var bestAction = -1f
        var hueAffinity = 0f
        for (c in PURE_PROBES) {
            src[0] = c[0]; src[1] = c[1]; src[2] = c[2]
            lut.sample(src, dst)
            fun hsvSat(v: FloatArray): Float {
                val mx = max(v[0], max(v[1], v[2]))
                val mn = min(v[0], min(v[1], v[2]))
                return if (mx > 1e-6f) (mx - mn) / mx else 0f
            }
            fun luma(v: FloatArray): Float = 0.2126f * v[0] + 0.7152f * v[1] + 0.0722f * v[2]
            val action = abs(hsvSat(dst) - hsvSat(c)) + abs(luma(dst) - luma(c))
            if (action > bestAction) {
                bestAction = action
                hueAffinity = ColorStatsCalculator.hueOf(c[0], c[1], c[2],
                    max(c[0], max(c[1], c[2])), chroma(c))
            }
        }
        val hueAffinityGain = (bestAction / 0.30f).coerceIn(0f, 1f)

        // ---- 攻击性与强度定标(与 tools/lut/make_shortlist.py 同一公式,见类注释) ----
        val (aggressiveness, maxStrength, defaultStrength) = strengthCalibration(
            warmthShift = warmthShift,
            castGreen = castGreen,
            saturationGain = saturationGain,
            contrastGain = contrastGain,
            skinDe = skinDe,
            liftShadow = liftShadow,
            rollHighlight = rollHighlight,
        )

        return Result.Ready(
            Probe(
                warmthShift = warmthShift,
                castGreen = castGreen,
                saturationGain = saturationGain,
                contrastGain = contrastGain,
                liftShadow = liftShadow,
                rollHighlight = rollHighlight,
                skinDe = skinDe,
                monoIndex = monoIndex,
                monoSafe = monoSafe,
                hueAffinity = hueAffinity,
                hueAffinityGain = hueAffinityGain,
                aggressiveness = aggressiveness,
                maxStrength = maxStrength,
                defaultStrength = defaultStrength,
            )
        )
    }

    /**
     * 强度定标 —— **与 tools/lut/make_shortlist.py 严格同口径的唯一实现**(P0-3)。
     *
     * 独立成纯函数的原因:parity 测试喂的是**固定画像值**(Python 侧
     * gen_fixtures.py --strength 生成的期望输出),不是探针结果——把公式从
     * probe() 里抽出来,两端才能在"同一组输入"上对拍(方案 H3 的教训:
     * 公式藏在流程中间时,连"同一个 aggr"都无法保证)。
     *
     * 口径(C-1 选①,以 Python 内置资产来源为准 + Kotlin 已有项取并集):
     *  - aggr = max(|contrast|/0.15, |sat|/0.35, |warmth|/0.10, |green|/0.10,
     *               skinDe/10, |lift|/0.18, |roll|/0.25)
     *  - maxStrength = clip(0.9/(0.5+aggr), 0.5, 1.0)     (下限 0.5,更保守)
     *  - defaultStrength = min(maxStrength, 0.7)          (默认不给满,防"套手机直出偏浓")
     *
     * @return Triple(aggressiveness, maxStrength, defaultStrength)
     */
    internal fun strengthCalibration(
        warmthShift: Float,
        castGreen: Float,
        saturationGain: Float,
        contrastGain: Float,
        skinDe: Float,
        liftShadow: Float,
        rollHighlight: Float,
    ): Triple<Float, Float, Float> {
        val aggr = maxOf(
            abs(contrastGain) / 0.15f,
            abs(saturationGain) / 0.35f,
            abs(warmthShift) / 0.10f,
            abs(castGreen) / 0.10f,
            skinDe / 10f,
            abs(liftShadow) / 0.18f,
            abs(rollHighlight) / 0.25f,
        )
        val maxStrength = (0.9f / (0.5f + aggr)).coerceIn(0.5f, 1.0f)
        val defaultStrength = minOf(maxStrength, 0.7f)
        return Triple(aggr, maxStrength, defaultStrength)
    }

    private fun chroma(v: FloatArray): Float =
        max(v[0], max(v[1], v[2])) - min(v[0], min(v[1], v[2]))

    // ---- CIEDE2000(sRGB D65 → Lab → ΔE00) ----

    private fun srgbToLab(r: Float, g: Float, b: Float): FloatArray {
        fun lin(c: Float): Float =
            if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
        val R = lin(r); val G = lin(g); val B = lin(b)
        // sRGB(D65) → XYZ
        val x = R * 0.4124564f + G * 0.3575761f + B * 0.1804375f
        val y = R * 0.2126729f + G * 0.7151522f + B * 0.0721750f
        val z = R * 0.0193339f + G * 0.1191920f + B * 0.9503041f
        // 归一 D65 白点
        val xn = x / 0.95047f; val yn = y / 1.00000f; val zn = z / 1.08883f
        fun f(t: Float): Float =
            if (t > 0.008856f) cbrt(t) else (7.787f * t + 16f / 116f)
        val fx = f(xn); val fy = f(yn); val fz = f(zn)
        return floatArrayOf(116f * fy - 16f, 500f * (fx - fy), 200f * (fy - fz))
    }

    /** CIEDE2000 色差(标准实现,精度足够画像定标)。 */
    fun de00(r1: Float, g1: Float, b1: Float, r2: Float, g2: Float, b2: Float): Float {
        val l1 = srgbToLab(r1, g1, b1); val l2 = srgbToLab(r2, g2, b2)
        val L1 = l1[0]; val a1 = l1[1]; val b1v = l1[2]
        val L2 = l2[0]; val a2 = l2[1]; val b2v = l2[2]

        val c1 = sqrt(a1 * a1 + b1v * b1v)
        val c2 = sqrt(a2 * a2 + b2v * b2v)
        val cBar = (c1 + c2) / 2f
        val cBar7 = cBar.pow(7f)
        val g = 0.5f * (1f - sqrt(cBar7 / (cBar7 + 6103515625f)))   // 25^7
        val a1p = a1 * (1f + g); val a2p = a2 * (1f + g)
        val c1p = sqrt(a1p * a1p + b1v * b1v)
        val c2p = sqrt(a2p * a2p + b2v * b2v)

        fun atan2Deg(y: Float, x: Float): Float {
            val deg = Math.toDegrees(kotlin.math.atan2(y.toDouble(), x.toDouble())).toFloat()
            return if (deg < 0) deg + 360f else deg
        }
        var h1p = if (a1p == 0f && b1v == 0f) 0f else atan2Deg(b1v, a1p)
        var h2p = if (a2p == 0f && b2v == 0f) 0f else atan2Deg(b2v, a2p)

        val dLp = L2 - L1
        val dCp = c2p - c1p
        var dhp = 0f
        if (c1p * c2p != 0f) {
            dhp = h2p - h1p
            if (dhp > 180f) dhp -= 360f
            else if (dhp < -180f) dhp += 360f
        }
        val dHp = 2f * sqrt(c1p * c2p) * Math.sin(Math.toRadians(dhp / 2.0)).toFloat()

        val lBarSq = (L1 + L2) * (L1 + L2)
        val lBar = (L1 + L2) / 2f
        val cBarP = (c1p + c2p) / 2f
        val cBarP7 = cBarP.pow(7f)

        var hBarP = h1p + h2p
        if (c1p * c2p != 0f) {
            val diff = abs(h1p - h2p)
            if (diff > 180f) {
                if (h1p + h2p < 360f) hBarP += 360f else hBarP -= 360f
            }
            hBarP /= 2f
        }
        val t = 1f - 0.17f * kotlin.math.cos(Math.toRadians((hBarP - 30f).toDouble())).toFloat() +
            0.24f * kotlin.math.cos(Math.toRadians((2f * hBarP).toDouble())).toFloat() +
            0.32f * kotlin.math.cos(Math.toRadians((3f * hBarP + 6f).toDouble())).toFloat() -
            0.20f * kotlin.math.cos(Math.toRadians((4f * hBarP - 63f).toDouble())).toFloat()

        val dTheta = 30f * kotlin.math.exp(-((hBarP - 275f) / 25f) * ((hBarP - 275f) / 25f))
        val rc = 2f * sqrt(cBarP7 / (cBarP7 + 6103515625f))
        val sl = 1f + 0.015f * (lBarSq - 50f) * (lBarSq - 50f) /
            sqrt(20f + (lBarSq - 50f) * (lBarSq - 50f))
        val sc = 1f + 0.045f * cBarP
        val sh = 1f + 0.015f * cBarP * t
        val rt = -kotlin.math.sin(Math.toRadians((2f * dTheta).toDouble())).toFloat() * rc

        val termL = dLp / sl
        val termC = dCp / sc
        val termH = dHp / sh
        return sqrt(termL * termL + termC * termC + termH * termH + rt * termC * termH)
    }
}
