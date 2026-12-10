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
    val fotu: FotuOptions = FotuOptions(),
    /** 徕卡增强（AnyCam `--enhance`）：M240 off/soft/gamut，M9 off/soft/range；默认关闭。 */
    val enhance: String = "off",
    /** OPPO 大师：-1 = TriggerBIN 自动，0..5 = 固定 LMT 槽。 */
    val oppoLmt: Int = -1,
    /** OPPO 大师 BasicTone：影调 / 饱和 / 冷暖 / 色调，-100..100。 */
    val oppoTone: Float = 0f,
    val oppoSaturation: Float = 0f,
    val oppoWarmth: Float = 0f,
    val oppoTint: Float = 0f,
    /** OPPO 大师：场景照度 luxIndex（选 CCM 触发区，超过阈值走色度混合）。 */
    val oppoLux: Float = 200f,
    /** X2D 白平衡微调：色温 ±800 K、色调 ±50（AnyCam `--wb-temp/--wb-tint`）。 */
    val wbTemp: Float = 0f,
    val wbTint: Float = 0f,
) {
    fun oppoControls() = OppoEngine.Controls(
        lmt = oppoLmt, tone = oppoTone, saturation = oppoSaturation,
        warmth = oppoWarmth, tint = oppoTint, lux = oppoLux,
    )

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
    fun encode(): String {
        val base = "dr=$dr;hl=$highlight;sh=$shadow;c=$color;cce=$colorChrome;fxb=$colorChromeBlue;ev=$ev" +
            ";wbr=$wbR;wbb=$wbB;contrast=$contrast;saturation=$saturation;mono=$monochrome;wb=$wb" +
            ";enh=$enhance;o_lmt=$oppoLmt;o_tone=$oppoTone;o_sat=$oppoSaturation;o_warm=$oppoWarmth" +
            ";o_tint=$oppoTint;o_lux=$oppoLux;wbt=$wbTemp;wbn=$wbTint"
        if (engineId != "fotufilm" && fotu.isDefaultForFilm()) return base
        val f = fotu
        return base +
            ";f_med=${f.medium};f_ps=${f.printStock};f_sty=${f.style};f_grd=${f.grade}" +
            ";f_push=${f.push};f_exp=${f.expiredYears};f_flt=${f.filterId};f_shu=${f.shutterSeconds}" +
            ";f_dir=${f.dirStrength};f_blc=${f.bleach};f_vk=${f.viewingKelvin};f_ppf=${f.printerPreflash}" +
            ";f_cpf=${f.cameraPreflash};f_pf=${f.printerFilter};f_mg=${f.magenta};f_yl=${f.yellow}" +
            ";f_plr=${f.printerLightR};f_plg=${f.printerLightG};f_plb=${f.printerLightB}" +
            ";f_scn=${f.negativeScanner};f_shd=${f.shadowDetail};f_hid=${f.highlightDetail}" +
            ";f_grn=${f.grain};f_hal=${f.halation};f_frm=${f.frameSize};f_lb=${f.lightBoost};f_gs=${f.grainSeed}"
    }

    /** 是否有任何非默认项（UI 用来显示"已调整"小点）。 */
    val isDefault: Boolean
        get() = dr == 100 && highlight == 0f && shadow == 0f && color == 0 &&
            wbR == 0 && wbB == 0 && colorChrome == 0 && colorChromeBlue == 0 && ev == 0f &&
            contrast == 0 && saturation == 0 && !monochrome && wb == "camera" && fotu.isDefaultForFilm() &&
            enhance == "off" && oppoLmt == -1 && oppoTone == 0f && oppoSaturation == 0f && oppoWarmth == 0f &&
            oppoTint == 0f && oppoLux == 200f && wbTemp == 0f && wbTint == 0f

    companion object {
        val ENHANCES = setOf("off", "soft", "gamut", "range")

        /** 解析 [encode] 产物；未知键忽略、坏值回落默认。 */
        fun decode(text: String, lookId: String = "provia", fast: Boolean = true,
                   engineId: String = "fuji_x100vi"): FilmEngineParams {
            var p = FilmEngineParams(lookId = lookId, fast = fast, engineId = engineId,
                fotu = FotuOptions(film = if (engineId == "fotufilm") lookId else "portra400"))
            text.split(";").forEach { seg ->
                val i = seg.indexOf('=')
                if (i <= 0) return@forEach
                val k = seg.substring(0, i)
                val v = seg.substring(i + 1)
                p = when (k) {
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
                    "enh" -> p.copy(enhance = v.takeIf { it in ENHANCES } ?: p.enhance)
                    "o_lmt" -> p.copy(oppoLmt = v.toIntOrNull()?.coerceIn(-1, 5) ?: p.oppoLmt)
                    "o_tone" -> p.copy(oppoTone = v.toFloatOrNull()?.coerceIn(-100f, 100f) ?: p.oppoTone)
                    "o_sat" -> p.copy(oppoSaturation = v.toFloatOrNull()?.coerceIn(-100f, 100f) ?: p.oppoSaturation)
                    "o_warm" -> p.copy(oppoWarmth = v.toFloatOrNull()?.coerceIn(-100f, 100f) ?: p.oppoWarmth)
                    "o_tint" -> p.copy(oppoTint = v.toFloatOrNull()?.coerceIn(-100f, 100f) ?: p.oppoTint)
                    "o_lux" -> p.copy(oppoLux = v.toFloatOrNull()?.coerceIn(0f, 1000f) ?: p.oppoLux)
                    "wbt" -> p.copy(wbTemp = v.toFloatOrNull()?.coerceIn(-800f, 800f) ?: p.wbTemp)
                    "wbn" -> p.copy(wbTint = v.toFloatOrNull()?.coerceIn(-50f, 50f) ?: p.wbTint)
                    "f_med" -> p.copy(fotu = p.fotu.copy(medium = v.ifBlank { p.fotu.medium }))
                    "f_ps" -> p.copy(fotu = p.fotu.copy(printStock = v))
                    "f_sty" -> p.copy(fotu = p.fotu.copy(style = v.toIntOrNull() ?: p.fotu.style))
                    "f_grd" -> p.copy(fotu = p.fotu.copy(grade = v.toFloatOrNull() ?: p.fotu.grade))
                    "f_push" -> p.copy(fotu = p.fotu.copy(push = v.toFloatOrNull() ?: p.fotu.push))
                    "f_exp" -> p.copy(fotu = p.fotu.copy(expiredYears = v.toFloatOrNull() ?: p.fotu.expiredYears))
                    "f_flt" -> p.copy(fotu = p.fotu.copy(filterId = v))
                    "f_shu" -> p.copy(fotu = p.fotu.copy(shutterSeconds = v.toFloatOrNull() ?: p.fotu.shutterSeconds))
                    "f_dir" -> p.copy(fotu = p.fotu.copy(dirStrength = v.toFloatOrNull() ?: p.fotu.dirStrength))
                    "f_blc" -> p.copy(fotu = p.fotu.copy(bleach = v.toFloatOrNull() ?: p.fotu.bleach))
                    "f_vk" -> p.copy(fotu = p.fotu.copy(viewingKelvin = v.toFloatOrNull() ?: p.fotu.viewingKelvin))
                    "f_ppf" -> p.copy(fotu = p.fotu.copy(printerPreflash = v.toFloatOrNull() ?: p.fotu.printerPreflash))
                    "f_cpf" -> p.copy(fotu = p.fotu.copy(cameraPreflash = v.toFloatOrNull() ?: p.fotu.cameraPreflash))
                    "f_pf" -> p.copy(fotu = p.fotu.copy(printerFilter = v.toBooleanStrictOrNull() ?: p.fotu.printerFilter))
                    "f_mg" -> p.copy(fotu = p.fotu.copy(magenta = v.toFloatOrNull() ?: p.fotu.magenta))
                    "f_yl" -> p.copy(fotu = p.fotu.copy(yellow = v.toFloatOrNull() ?: p.fotu.yellow))
                    "f_plr" -> p.copy(fotu = p.fotu.copy(printerLightR = v.toFloatOrNull() ?: p.fotu.printerLightR))
                    "f_plg" -> p.copy(fotu = p.fotu.copy(printerLightG = v.toFloatOrNull() ?: p.fotu.printerLightG))
                    "f_plb" -> p.copy(fotu = p.fotu.copy(printerLightB = v.toFloatOrNull() ?: p.fotu.printerLightB))
                    "f_scn" -> p.copy(fotu = p.fotu.copy(negativeScanner = v.toBooleanStrictOrNull() ?: p.fotu.negativeScanner))
                    "f_shd" -> p.copy(fotu = p.fotu.copy(shadowDetail = v.toFloatOrNull() ?: p.fotu.shadowDetail))
                    "f_hid" -> p.copy(fotu = p.fotu.copy(highlightDetail = v.toFloatOrNull() ?: p.fotu.highlightDetail))
                    "f_grn" -> p.copy(fotu = p.fotu.copy(grain = v.toBooleanStrictOrNull() ?: p.fotu.grain))
                    "f_hal" -> p.copy(fotu = p.fotu.copy(halation = v.toBooleanStrictOrNull() ?: p.fotu.halation))
                    "f_frm" -> p.copy(fotu = p.fotu.copy(frameSize = v.ifBlank { p.fotu.frameSize }))
                    "f_lb" -> p.copy(fotu = p.fotu.copy(lightBoost = v.ifBlank { p.fotu.lightBoost }))
                    "f_gs" -> p.copy(fotu = p.fotu.copy(grainSeed = v.toIntOrNull() ?: p.fotu.grainSeed))
                    else -> p
                }
            }
            return p
        }
    }
}
