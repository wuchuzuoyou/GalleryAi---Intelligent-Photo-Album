package com.galleryai.film

/**
 * 一套可序列化的胶片参数（UI 状态 / 角标文案 / 引擎入参 三者的唯一契约）。
 *
 * 与 [FilmEngine.Params] 分开：后者是引擎内部入参（含 `OutSpace` 等实现细节），
 * 前者是"用户可调的那几项"，将来加引擎时只要扩这里，UI 不用动。
 */
data class FilmEngineParams(
    /** 对应 [FilmEngines.FilmLook.asset]。 */
    val lookId: String = "provia",
    /** 100 / 200 */
    val dr: Int = 100,
    /** -2..+4 */
    val highlight: Float = 0f,
    /** -2..+4 */
    val shadow: Float = 0f,
    /** -4..+4 */
    val color: Int = 0,
    /** -9..+9 */
    val wbR: Int = 0,
    /** -9..+9 */
    val wbB: Int = 0,
    /** 0 关 / 1 弱 / 2 强 */
    val colorChrome: Int = 0,
    /** 0 关 / 1 弱 / 2 强 */
    val colorChromeBlue: Int = 0,
    /** 曝光补偿（EV），在线性域乘 2^ev。 */
    val ev: Float = 0f,
    /** 成片是否写入识别标记（元数据，不烧像素）。 */
    val mark: Boolean = true,
    /**
     * 快速显影：伪逆 16 → 8 轮（ΔE00 p95 +0.2，肉眼不可见），耗时约 -40%。
     * 用户开关，默认开；关掉即回到 16 轮的原始效果。**不写入识别标记**（不是成片属性）。
     */
    val fast: Boolean = true,
    val engineId: String = "fuji_x100vi",
    val contrast: Int = 0,
    val saturation: Int = 0,
    val monochrome: Boolean = false,
    val wb: String = "camera",
) {
    fun toEngine(): FilmEngine.Params = FilmEngine.Params(
        useHsm = true,
        dr = dr,
        highlight = highlight,
        shadow = shadow,
        colorStep = color,
        wbR = wbR,
        wbB = wbB,
        colorChrome = colorChrome,
        colorChromeBlue = colorChromeBlue,
        outSpace = FilmEngine.OutSpace.SRGB,
    )

    /** `k=v;k=v` 序列化（Intent 传参 / 照片元数据共用）。不含 lookId 以外的 UI 状态。 */
    fun encode(): String =
        "dr=$dr;hl=$highlight;sh=$shadow;c=$color;cce=$colorChrome;fxb=$colorChromeBlue;ev=$ev" +
            ";wbr=$wbR;wbb=$wbB;contrast=$contrast;saturation=$saturation;mono=$monochrome;wb=$wb"

    /** 是否有任何非默认项（UI 用来显示"已调整"小点）。 */
    val isDefault: Boolean
        get() = dr == 100 && highlight == 0f && shadow == 0f && color == 0 &&
            wbR == 0 && wbB == 0 && colorChrome == 0 && colorChromeBlue == 0 && ev == 0f &&
            contrast == 0 && saturation == 0 && !monochrome && wb == "camera"

    companion object {
        /** 解析 [encode] 产物；未知键忽略、坏值回落默认。 */
        fun decode(text: String, lookId: String = "provia", fast: Boolean = true,
                   engineId: String = "fuji_x100vi"): FilmEngineParams {
            var p = FilmEngineParams(lookId = lookId, fast = fast, engineId = engineId)
            text.split(";").forEach { seg ->
                val i = seg.indexOf('=')
                if (i <= 0) return@forEach
                val v = seg.substring(i + 1)
                p = when (seg.substring(0, i)) {
                    "dr" -> p.copy(dr = v.toIntOrNull() ?: p.dr)
                    "hl" -> p.copy(highlight = v.toFloatOrNull() ?: p.highlight)
                    "sh" -> p.copy(shadow = v.toFloatOrNull() ?: p.shadow)
                    "c" -> p.copy(color = v.toIntOrNull() ?: p.color)
                    "cce" -> p.copy(colorChrome = v.toIntOrNull() ?: p.colorChrome)
                    "fxb" -> p.copy(colorChromeBlue = v.toIntOrNull() ?: p.colorChromeBlue)
                    "ev" -> p.copy(ev = v.toFloatOrNull() ?: p.ev)
                    "wbr" -> p.copy(wbR = v.toIntOrNull() ?: p.wbR)
                    "wbb" -> p.copy(wbB = v.toIntOrNull() ?: p.wbB)
                    "contrast" -> p.copy(contrast = v.toIntOrNull()?.coerceIn(-2, 2) ?: p.contrast)
                    "saturation" -> p.copy(saturation = v.toIntOrNull()?.coerceIn(-2, 2) ?: p.saturation)
                    "mono" -> p.copy(monochrome = v.toBooleanStrictOrNull() ?: p.monochrome)
                    "wb" -> p.copy(wb = v.ifBlank { p.wb })
                    else -> p
                }
            }
            return p
        }
    }
}
