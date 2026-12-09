package com.galleryai.film

import com.galleryai.dcp.DcpProfile
import kotlin.math.abs
import kotlin.math.hypot

/** Frame-level calibration shared by the source and target Adobe Standard profiles. */
internal class LeicaDcpBridge private constructor(
    private val sourceToProPhoto: FloatArray,
    private val proPhotoToBalancedTarget: FloatArray,
    private val sourceHueSat: LeicaHueSat2d?,
    private val sourceHueSatEncoded: Boolean,
    private val targetHueSat: LeicaHueSat2d?,
    private val targetHueSatEncoded: Boolean,
    private val inverseTable: LeicaHueSat2d?,
    private val inverseRounds: Int,
    val sceneKelvin: Float,
) {
    private val pixel = FloatArray(3)
    private val hsv = FloatArray(3)
    private val coefficients = FloatArray(3)

    /** Converts interleaved linear source camera RGB in place to Typ 240 12-bit camera codes. */
    fun toTyp240Camera12(rgb: FloatArray, count: Int, exposureGain: Float) =
        toCameraCodes(rgb, count, exposureGain, 3750f)

    fun toCameraCodes(
        rgb: FloatArray, count: Int, exposureGain: Float, whiteLevel: Float, clampOutput: Boolean = true,
    ) {
        require(count in 0..rgb.size / 3)
        for (i in 0 until count * 3 step 3) {
            FilmMath.mul(sourceToProPhoto, rgb[i], rgb[i + 1], rgb[i + 2], pixel)
            for (c in pixel.indices) pixel[c] = pixel[c].coerceAtLeast(0f)
            sourceHueSat?.let { applySource(it) }
            targetHueSat?.let { invertTarget(it) }
            FilmMath.mulVec(proPhotoToBalancedTarget, pixel, hsv)
            for (c in 0..2) {
                val code = if (clampOutput) hsv[c].coerceAtLeast(0f) else hsv[c]
                rgb[i + c] = code * exposureGain * whiteLevel
            }
        }
    }

    private fun applySource(table: LeicaHueSat2d) {
        if (sourceHueSatEncoded) for (c in pixel.indices) pixel[c] = FilmMath.pow(pixel[c], 1f / 2.2f)
        FilmMath.rgbToHsv(pixel[0], pixel[1], pixel[2], hsv)
        table.sample(hsv[0], hsv[1], hsv[2], coefficients)
        FilmMath.hsvToRgb(
            hsv[0] + coefficients[0] / 60f,
            (hsv[1] * coefficients[1]).coerceIn(0f, 1f),
            (hsv[2] * coefficients[2]).coerceAtLeast(0f),
            pixel,
        )
        if (sourceHueSatEncoded) for (c in pixel.indices) pixel[c] = FilmMath.pow(pixel[c], 2.2f)
    }

    private fun invertTarget(table: LeicaHueSat2d) {
        var pr = pixel[0].coerceAtLeast(0f)
        var pg = pixel[1].coerceAtLeast(0f)
        var pb = pixel[2].coerceAtLeast(0f)
        if (targetHueSatEncoded) {
            pr = FilmMath.srgbEncode(pr)
            pg = FilmMath.srgbEncode(pg)
            pb = FilmMath.srgbEncode(pb)
        }
        FilmMath.rgbToHsv(pr, pg, pb, hsv)
        val targetHue = hsv[0]
        val targetSat = hsv[1]
        var hue = targetHue
        var sat = targetSat
        inverseTable?.let {
            it.sample(hue, sat, coefficients)
            hue = FilmMath.rem6(hue + coefficients[0] / 60f)
            sat = (sat * coefficients[1]).coerceIn(0f, 1f)
        }
        repeat(inverseRounds) {
            table.sample(hue, sat, coefficients)
            hue = FilmMath.rem6(targetHue - coefficients[0] / 60f)
            sat = (targetSat / coefficients[1].coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
        }
        table.sample(hue, sat, coefficients)
        FilmMath.hsvToRgb(hue, sat, hsv[2] / coefficients[2].coerceAtLeast(1e-4f), pixel)
        if (targetHueSatEncoded) {
            pixel[0] = FilmMath.srgbDecode(pixel[0])
            pixel[1] = FilmMath.srgbDecode(pixel[1])
            pixel[2] = FilmMath.srgbDecode(pixel[2])
        }
    }

    companion object {
        private val proPhotoToXyz = floatArrayOf(
            0.7976749f, 0.1351917f, 0.0313534f,
            0.2880402f, 0.7118741f, 0.0000857f,
            0f, 0f, 0.8252100f,
        )
        private val xyzToProPhoto = FilmMath.inv3(proPhotoToXyz)
        private val illuminants = mapOf(
            17 to 2856f, 18 to 4874f, 19 to 6774f, 20 to 5503f,
            21 to 6504f, 22 to 7504f, 23 to 5003f, 24 to 3200f,
        )

        /** 目标端 Adobe Standard 配置 → 桥接用的 FM/HSM 映射（照明体按 DNG 标准光源码）。 */
        fun mappingOf(profile: DcpProfile): LeicaM240Look.AdobeMapping {
            val fm1 = requireNotNull(profile.forwardMatrix1) { "目标 DCP 缺 ForwardMatrix1" }
            val hs1 = requireNotNull(profile.hueSat1) { "目标 DCP 缺 HueSatMap1" }
            return LeicaM240Look.AdobeMapping(
                fm1, profile.forwardMatrix2 ?: fm1, profile.hueSatDims[0], profile.hueSatDims[1],
                illuminants[profile.illuminant1] ?: 2856f, illuminants[profile.illuminant2] ?: 6504f,
                hs1, profile.hueSat2 ?: hs1,
            )
        }

        fun typ240(
            source: DcpProfile,
            look: LeicaM240Look,
            camMul: FloatArray,
            useHueSat: Boolean = true,
            white: FloatArray = cameraWhite(source, camMul),
        ): LeicaDcpBridge = create(source, look.adobe, white, useHueSat)

        fun cameraWhite(source: DcpProfile, camMul: FloatArray): FloatArray {
            require(camMul.size >= 3 && (0..2).all { camMul[it].isFinite() && camMul[it] > 0f }) {
                "Invalid source camera white balance"
            }
            val cm1 = requireNotNull(source.colorMatrix1) { "Source DCP lacks ColorMatrix1" }
            return sceneWhite(
                FloatArray(3) { camMul[1] / camMul[it] }, cm1, source.colorMatrix2 ?: cm1,
                illuminants[source.illuminant1] ?: 2856f, illuminants[source.illuminant2] ?: 6504f,
            )
        }

        fun create(
            source: DcpProfile,
            dst: LeicaM240Look.AdobeMapping,
            white: FloatArray,
            useHueSat: Boolean = true,
            targetScale: FloatArray? = null,
            iterativeInverseRounds: Int? = null,
        ): LeicaDcpBridge {
            val sourceCm1 = requireNotNull(source.colorMatrix1) { "Source DCP lacks ColorMatrix1" }
            val sourceCm2 = source.colorMatrix2 ?: sourceCm1
            val sourceFm1 = source.forwardMatrix1
            val sourceT1 = illuminants[source.illuminant1] ?: 2856f
            val sourceT2 = illuminants[source.illuminant2] ?: 6504f
            val cct = LeicaColorTemperature.nearestKelvin(white)
            val sourceWeight = DcpCalibration.weight(cct, sourceT1, sourceT2)
            val sourceCm = mix(sourceCm1, sourceCm2, sourceWeight)
            val sourceMatrix = if (sourceFm1 == null) {
                val xyz = FilmMath.matMul(adapt(white, D50), FilmMath.inv3(sourceCm))
                val green = sourceCm[3] * white[0] + sourceCm[4] * white[1] + sourceCm[5] * white[2]
                FilmMath.matMul(xyzToProPhoto, xyz).also { matrix ->
                    for (i in matrix.indices) matrix[i] *= green
                }
            } else {
                val neutral = neutralOfWhite(white, sourceCm1, sourceCm2, sourceT1, sourceT2)
                FilmMath.matMul(xyzToProPhoto, mix(sourceFm1, source.forwardMatrix2 ?: sourceFm1, sourceWeight))
                    .also { matrix -> for (i in matrix.indices) matrix[i] /= neutral[i % 3] }
            }

            val targetWeight = DcpCalibration.weight(cct, dst.illuminant1Kelvin, dst.illuminant2Kelvin)
            val targetFm = mix(dst.forwardMatrix1, dst.forwardMatrix2, targetWeight)
            // The target neutral and target white-balance gain cancel in the linear matrix.
            val targetMatrix = FilmMath.matMul(FilmMath.inv3(targetFm), proPhotoToXyz)
            if (targetScale != null) for (i in targetMatrix.indices) targetMatrix[i] *= targetScale[i / 3]
            val sourceTable = if (useHueSat && source.hueSat1 != null) {
                require(source.hueSatDims.size >= 3 && source.hueSatDims[0] > 0 && source.hueSatDims[1] >= 1 && source.hueSatDims[2] >= 1) {
                    "徕卡显影的源 DCP HueSatMap 维度无效"
                }
                LeicaHueSat2d(
                    source.hueSatDims[0],
                    source.hueSatDims[1],
                    mix(source.hueSat1, source.hueSat2 ?: source.hueSat1, sourceWeight),
                    source.hueSatDims[2],
                )
            } else null
            val targetTable = if (useHueSat) {
                LeicaHueSat2d(dst.hueDivisions, dst.satDivisions, mix(dst.hueSat1, dst.hueSat2, targetWeight))
            } else null
            return LeicaDcpBridge(
                sourceMatrix, targetMatrix, sourceTable, source.hueSatEncoding == 1,
                targetTable, false, if (iterativeInverseRounds == null) targetTable?.inverseTable() else null,
                iterativeInverseRounds ?: 2, cct,
            )
        }

        fun sceneWhite(neutral: FloatArray, cm1: FloatArray, cm2: FloatArray, t1: Float, t2: Float): FloatArray {
            var cct = 5000f
            val white = FloatArray(3)
            repeat(30) {
                val cm = mix(cm1, cm2, DcpCalibration.weight(cct, t1, t2))
                FilmMath.mulVec(FilmMath.inv3(cm), neutral, white)
                val y = white[1]
                require(y.isFinite() && abs(y) > 1e-9f) { "Invalid scene white from source DCP" }
                for (c in white.indices) white[c] /= y
                val next = LeicaColorTemperature.nearestKelvin(white)
                if (abs(1.0 / next - 1.0 / cct) < 1e-9) return white
                cct = next
            }
            return white
        }

        fun neutralOfWhite(white: FloatArray, cm1: FloatArray, cm2: FloatArray, t1: Float, t2: Float): FloatArray {
            val neutral = FloatArray(3)
            val cm = mix(cm1, cm2, DcpCalibration.weight(LeicaColorTemperature.nearestKelvin(white), t1, t2))
            FilmMath.mulVec(cm, white, neutral)
            val green = neutral[1]
            return FloatArray(3) { neutral[it] / green }
        }

        val D50 = floatArrayOf(0.9642f, 1f, 0.8249f)
        private val bradford = floatArrayOf(
            0.8951f, 0.2664f, -0.1614f, -0.7502f, 1.7135f, 0.0367f, 0.0389f, -0.0685f, 1.0296f,
        )
        private val bradfordInv = FilmMath.inv3(bradford)

        fun adapt(from: FloatArray, to: FloatArray): FloatArray {
            val s = FloatArray(3)
            val d = FloatArray(3)
            FilmMath.mulVec(bradford, from, s)
            FilmMath.mulVec(bradford, to, d)
            val scaled = FloatArray(9) { i -> bradford[i] * (d[i / 3] / s[i / 3]) }
            return FilmMath.matMul(bradfordInv, scaled)
        }

        fun mix(first: FloatArray, second: FloatArray, weight: Float): FloatArray {
            require(first.size == second.size) { "Mismatched DCP illuminant arrays" }
            return FloatArray(first.size) { first[it] * (1f - weight) + second[it] * weight }
        }
    }
}

internal object LeicaColorTemperature {
    private const val LAST = 20_000
    private val temperature = DoubleArray(LAST + 1) { i ->
        1e6 / (1e6 / 25000.0 + (1e6 / 1667.0 - 1e6 / 25000.0) * (i.toDouble() / LAST))
    }
    private val u = DoubleArray(temperature.size) { i ->
        val t = temperature[i]
        (0.860117757 + 1.54118254e-4 * t + 1.28641212e-7 * t * t) /
            (1.0 + 8.42420235e-4 * t + 7.08145163e-7 * t * t)
    }
    private val v = DoubleArray(temperature.size) { i ->
        val t = temperature[i]
        (0.317398726 + 4.22806245e-5 * t + 4.20481691e-8 * t * t) /
            (1.0 - 2.89741816e-5 * t + 1.61456053e-7 * t * t)
    }

    fun nearestKelvin(xyz: FloatArray): Float {
        val denominator = (xyz[0] + 15.0 * xyz[1] + 3.0 * xyz[2]).coerceAtLeast(1e-12)
        val whiteU = 4.0 * xyz[0] / denominator
        val whiteV = 6.0 * xyz[1] / denominator
        var best = 0
        var distance = Double.POSITIVE_INFINITY
        for (i in temperature.indices) {
            val du = u[i] - whiteU
            val dv = v[i] - whiteV
            val d = du * du + dv * dv
            if (d < distance) {
                distance = d
                best = i
            }
        }
        return temperature[best].toFloat()
    }

    /** 白点在 CIE 1960 uv 上相对普朗克轨迹的偏移（正 = 轨迹上方/偏绿，负 = 下方/偏品红）。 */
    fun duvOf(white: FloatArray): Float {
        val denominator = (white[0] + 15.0 * white[1] + 3.0 * white[2]).coerceAtLeast(1e-12)
        val wu = 4.0 * white[0] / denominator
        val wv = 6.0 * white[1] / denominator
        var best = 0
        var distance = Double.POSITIVE_INFINITY
        for (i in temperature.indices) {
            val du = u[i] - wu
            val dv = v[i] - wv
            val d = du * du + dv * dv
            if (d < distance) {
                distance = d
                best = i
            }
        }
        val lo = (best - 1).coerceAtLeast(0)
        val hi = (best + 1).coerceAtMost(LAST)
        val tu = u[hi] - u[lo]
        val tv = v[hi] - v[lo]
        val direction = if (tu < 0.0) -1.0 else 1.0
        val length = hypot(tu, tv).coerceAtLeast(1e-12)
        val nu = -tv * direction / length
        val nv = tu * direction / length
        return ((wu - u[best]) * nu + (wv - v[best]) * nv).toFloat()
    }

    fun white(kelvin: Float, duv: Float = 0f): FloatArray {
        val i = temperature.indices.minBy { abs(temperature[it] - kelvin) }
        val lo = (i - 1).coerceAtLeast(0)
        val hi = (i + 1).coerceAtMost(LAST)
        val tu = u[hi] - u[lo]
        val tv = v[hi] - v[lo]
        val direction = if (tu < 0.0) -1.0 else 1.0
        val length = hypot(tu, tv)
        val uu = u[i] - duv * tv * direction / length
        val vv = v[i] + duv * tu * direction / length
        val denominator = 2 * uu - 8 * vv + 4
        val x = 3 * uu / denominator
        val y = 2 * vv / denominator
        return floatArrayOf((x / y).toFloat(), 1f, ((1 - x - y) / y).toFloat())
    }

    /**
     * 手动色温。
     *
     * @param asShotDuv 原片的 tint（相对普朗克轨迹的偏移）。用户只给色温时**保留**原片 tint——
     *   这是 Lightroom / 相机的语义；以前这里恒为 0，等于把 tint 归零（17U 实测 GM +2.9 → +40）。
     *   显式写了 `"5200K,-0.008"` 时以用户偏移为准，不再叠加。
     */
    fun manualWhite(spec: String, asShotDuv: Float = 0f): FloatArray? {
        if (spec == "camera") return null
        val tokens = spec.split(',')
        require(tokens.size <= 2) { "白平衡格式应为色温和可选偏移" }
        // 非 K 串（M9 预设名 daylight/cloudy/…）返回 null，让调用方走 AWB 原表路径。
        // 这里必须用 toFloatOrNull：toFloat 会直接抛 NumberFormatException，
        // vc272 及之前 M9 的预设白平衡因此全部渲染失败（phase=FAILED）。
        val kelvin = tokens[0].trim().removeSuffix("K").toFloatOrNull() ?: return null
        val explicit = tokens.getOrNull(1)?.trim()?.toFloat()
        val duv = explicit ?: asShotDuv.coerceIn(-0.05f, 0.05f)
        require(kelvin.isFinite() && kelvin in 1667f..25000f && duv.isFinite() && abs(duv) <= 0.05f)
        return white(kelvin, duv)
    }
}

internal class LeicaHueSat2d(
    private val hues: Int,
    private val sats: Int,
    private val data: FloatArray,
    private val vals: Int = 1,
) {
    init {
        require(hues > 0 && sats >= 1 && vals >= 1 && hues.toLong() * sats * vals * 3 == data.size.toLong())
    }

    fun sample(hue: Float, sat: Float, out: FloatArray) = sample(hue, sat, 0.5f, out)

    fun sample(hue: Float, sat: Float, value: Float, out: FloatArray) {
        if (vals == 1 && sats >= 2 && hue >= 0f && hue < 6f) {
            val h = hue * hues / 6f
            val s = sat * (sats - 1)
            val hIndex = h.toInt()
            val h0 = hIndex % hues
            val h1 = (h0 + 1) % hues
            val hf = h - hIndex
            val s0 = s.toInt().coerceIn(0, sats - 2)
            val sf = s - s0
            val a = (h0 * sats + s0) * 3
            val b = (h1 * sats + s0) * 3
            for (c in 0..2) {
                val low = data[a + c] * (1f - hf) + data[b + c] * hf
                val high = data[a + 3 + c] * (1f - hf) + data[b + 3 + c] * hf
                out[c] = low * (1f - sf) + high * sf
            }
            return
        }
        val wrapped = ((hue % 6f) + 6f) % 6f
        val h = wrapped * hues / 6f
        val hf0 = kotlin.math.floor(h)
        var h0 = hf0.toInt() % hues
        if (h0 < 0) h0 += hues
        val h1 = (h0 + 1) % hues
        val hf = h - hf0

        val s0: Int
        val s1: Int
        val sf: Float
        if (sats >= 2) {
            val s = sat.coerceIn(0f, 1f) * (sats - 1)
            s0 = kotlin.math.floor(s).toInt().coerceIn(0, sats - 2)
            s1 = s0 + 1
            sf = s - s0
        } else {
            s0 = 0; s1 = 0; sf = 0f
        }

        val v0: Int
        val v1: Int
        val vf: Float
        if (vals >= 2) {
            val v = value.coerceIn(0f, 1f) * (vals - 1)
            v0 = kotlin.math.floor(v).toInt().coerceIn(0, vals - 2)
            v1 = v0 + 1
            vf = v - v0
        } else {
            v0 = 0; v1 = 0; vf = 0f
        }

        val base00 = ((v0 * hues + h0) * sats + s0) * 3
        val base01 = ((v0 * hues + h0) * sats + s1) * 3
        val base10 = ((v0 * hues + h1) * sats + s0) * 3
        val base11 = ((v0 * hues + h1) * sats + s1) * 3
        val up00 = ((v1 * hues + h0) * sats + s0) * 3
        val up01 = ((v1 * hues + h0) * sats + s1) * 3
        val up10 = ((v1 * hues + h1) * sats + s0) * 3
        val up11 = ((v1 * hues + h1) * sats + s1) * 3
        for (c in 0..2) {
            val lo = (data[base00 + c] * (1f - hf) + data[base10 + c] * hf) * (1f - sf) +
                (data[base01 + c] * (1f - hf) + data[base11 + c] * hf) * sf
            if (vals == 1) {
                out[c] = lo
            } else {
                val hi = (data[up00 + c] * (1f - hf) + data[up10 + c] * hf) * (1f - sf) +
                    (data[up01 + c] * (1f - hf) + data[up11 + c] * hf) * sf
                out[c] = lo * (1f - vf) + hi * vf
            }
        }
    }

    fun inverseTable(): LeicaHueSat2d {
        val inverseHues = 360
        val inverseSats = 101
        val data = FloatArray(inverseHues * inverseSats * 3)
        val map = FloatArray(3)
        for (h in 0 until inverseHues) {
            val hTarget = h * (6f / inverseHues)
            for (s in 0 until inverseSats) {
                val sTarget = s.toFloat() / (inverseSats - 1)
                var hue = hTarget
                var sat = sTarget
                repeat(80) {
                    sample(hue, sat, map)
                    hue = FilmMath.rem6(hTarget - map[0] / 60f)
                    sat = (sTarget / map[1].coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
                }
                sample(hue, sat, map)
                val at = (h * inverseSats + s) * 3
                data[at] = (FilmMath.rem6(hue - hTarget + 3f) - 3f) * 60f
                data[at + 1] = if (sTarget > 1e-6f) sat / sTarget else 1f / map[1].coerceAtLeast(1e-4f)
                data[at + 2] = 1f / map[2].coerceAtLeast(1e-4f)
            }
        }
        return LeicaHueSat2d(inverseHues, inverseSats, data)
    }
}
