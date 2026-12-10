package com.galleryai.film

import androidx.compose.ui.graphics.Color

/**
 * 渲染引擎注册表。
 *
 * 目前只有一套（[FUJI_X100VI]），但结构按"以后会加更多"设计：
 *  - 引擎 = 品牌 + 机型 + 角标文案 + 一组 look + 参数能力；
 *  - UI（入口胶囊、页面标题、成片角标）全部只读这里，不写死任何字符串；
 *  - 新增引擎 = 加一个 [FilmEngine] 条目 + 一组 `.bin` 资产（kind-13 解码器已通用），
 *    不需要改页面。
 */
object FilmEngines {
    enum class Body { X100VI, TYP240, M10R, M9, X2D, FOTUFILM, ARRI, LLOG, OPPO }

    interface Choice {
        val id: String
        val displayName: String
        val tagline: String
    }

    object JTL : Choice {
        override val id = "jtl"
        override val displayName = "JTL · 徕卡显影"
        override val tagline = "生动与经典 · 16 位无损 TIFF"
        internal val accent = Color(0xFFC93142)
        internal val looks = listOf(FilmLookOption("vivid", "生动"), FilmLookOption("classic", "经典"))
    }

    /** 一套引擎的静态定义。 */
    data class FilmEngine(
        override val id: String,
        /** 品牌（角标第一行前半，如 FUJI）。 */
        val brand: String,
        /** 机型（角标第一行后半，如 X100VI）。 */
        val model: String,
        /** 页面副标题 / 说明用。 */
        override val tagline: String,
        /** 角标第二行的引擎线（如 "FILM SIMULATION"）。 */
        val badgeLine: String,
        /** 强调色（选中态、角标竖条）。 */
        val accent: Color,
        val looks: List<FilmLook>,
        /** 是否支持 DR200（X100VI 有，未来别的引擎未必）。 */
        val supportsDr200: Boolean = true,
        /** 是否支持 Color Chrome Effect / FX Blue。 */
        val supportsColorChrome: Boolean = true,
        val body: Body = Body.X100VI,
    ) : Choice {
        override val displayName: String get() = "$brand ${model}显影"
        /** 角标第一行（全大写，宽字距）。 */
        val badgeTitle: String get() = "${brand.uppercase()} ${model.uppercase()}"
    }

    /** 一套胶片模拟。`asset` 对应 assets/film/x100vi_<asset>.bin。 */
    data class FilmLook(
        val asset: String,
        val label: String,
        /** 归组：彩色 / 黑白 / 正片 / 负片，UI 用来分段。 */
        val group: LookGroup,
        /** 一句话说明：这条胶片"是什么味道、什么时候用"。页面上直接显示，降低试错成本。 */
        val hint: String = "",
    )

    enum class LookGroup(val label: String) {
        STANDARD("标准"),
        POSITIVE("正片"),
        NEGATIVE("负片"),
        MONO("黑白"),
        SPECIAL("特殊"),
    }

    /** 20 套 X100VI 胶片模拟（与 assets/film 的 20 个 bin 一一对应）。 */
    private val X100VI_LOOKS = listOf(
        FilmLook("provia", "PROVIA", LookGroup.STANDARD, "标准正片：色彩中性、对比克制，最保险的默认"),
        FilmLook("velvia", "VELVIA", LookGroup.POSITIVE, "高饱和高反差：风光浓艳，肤色慎用"),
        FilmLook("astia", "ASTIA", LookGroup.POSITIVE, "柔和正片：肤色友好、过渡细腻，人像首选"),
        FilmLook("classic_chrome", "CLASSIC CHROME", LookGroup.POSITIVE, "冷调低饱和 + 硬阴影：都市街拍味"),
        FilmLook("reala_ace", "REALA ACE", LookGroup.STANDARD, "富士最新标准：肤色自然、层次平滑"),
        FilmLook("pro_neg_hi", "PRO Neg. Hi", LookGroup.NEGATIVE, "专业负片高反差：棚拍、产品"),
        FilmLook("pro_neg_std", "PRO Neg. Std", LookGroup.NEGATIVE, "专业负片标准：中性、宽容度高"),
        FilmLook("classic_neg", "CLASSIC NEG", LookGroup.NEGATIVE, "经典负片：青绿阴影 + 暖高光"),
        FilmLook("nostalgic_neg", "NOSTALGIC Neg", LookGroup.NEGATIVE, "怀旧负片：偏琥珀，老照片感"),
        FilmLook("eterna", "ETERNA", LookGroup.NEGATIVE, "电影负片：低饱和低对比，视频感"),
        FilmLook("bleach_bypass", "BLEACH BYPASS", LookGroup.SPECIAL, "漂白旁路：高对比低饱和，硬朗"),
        FilmLook("acros", "ACROS", LookGroup.MONO, "细颗粒黑白：中灰层次最丰富"),
        FilmLook("acros_ye", "ACROS+Ye", LookGroup.MONO, "黑白 + 黄滤镜：压暗天空、云更立体"),
        FilmLook("acros_r", "ACROS+R", LookGroup.MONO, "黑白 + 红滤镜：天空最深、肤色最白"),
        FilmLook("acros_g", "ACROS+G", LookGroup.MONO, "黑白 + 绿滤镜：植被更亮"),
        FilmLook("monochrome", "MONOCHROME", LookGroup.MONO, "标准黑白：对比中性"),
        FilmLook("monochrome_ye", "MONO+Ye", LookGroup.MONO, "黑白 + 黄滤镜"),
        FilmLook("monochrome_r", "MONO+R", LookGroup.MONO, "黑白 + 红滤镜"),
        FilmLook("monochrome_g", "MONO+G", LookGroup.MONO, "黑白 + 绿滤镜"),
        FilmLook("sepia", "SEPIA", LookGroup.SPECIAL, "棕调复古"),
    )

    /** 徕卡 Looks 的 L-Log 版；asset 即 assets/film/llog/<asset>.bin。 */
    private val LLOG_LOOKS: List<FilmLook> = listOf(
        FilmLook("pure", "PURE", LookGroup.STANDARD, "官方 L-Log 显示变换"),
        FilmLook("cine", "CINE", LookGroup.STANDARD, "官方电影风格"),
        FilmLook("classic", "CLASSIC", LookGroup.NEGATIVE),
        FilmLook("contemporary", "CONTEMPORARY", LookGroup.NEGATIVE),
        FilmLook("eternal", "ETERNAL", LookGroup.NEGATIVE),
        FilmLook("brass", "BRASS", LookGroup.NEGATIVE),
        FilmLook("teal", "TEAL", LookGroup.NEGATIVE),
        FilmLook("bleach", "BLEACH", LookGroup.SPECIAL),
        FilmLook("blue", "BLUE", LookGroup.SPECIAL),
        FilmLook("formulaone", "FORMULA ONE", LookGroup.SPECIAL),
        FilmLook("stevemccurry", "STEVE MCCURRY", LookGroup.SPECIAL),
        FilmLook("gregwilliams", "GREG WILLIAMS", LookGroup.SPECIAL),
        FilmLook("chrome", "CHROME", LookGroup.NEGATIVE),
        FilmLook("silver", "SILVER", LookGroup.MONO),
        FilmLook("selenium", "SELENIUM", LookGroup.MONO),
        FilmLook("sepia", "SEPIA", LookGroup.MONO),
    )

    /** 87 套 ARRI Look Library（assets/film/arri/look_<code>.bin，log→log 3D LUT）。 */
    private val ARRI_LOOKS: List<FilmLook> = listOf(
        // 「标准」= 不加 Look，只走 ARRI 官方显示变换（电脑端不带 --look 的口径）
        FilmLook("standard", "标准", LookGroup.STANDARD, "ARRI 原生显示：LogC3 直出，不加风格"),
        // label 前置 4 位编号；名称为官方 Look Library 的中文对应，Film A 排第二作默认彩色
        FilmLook("3110", "3110 电影 A", LookGroup.NEGATIVE),
        FilmLook("1110", "1110 黑白", LookGroup.MONO),
        FilmLook("1111", "1111 黑白", LookGroup.MONO),
        FilmLook("1120", "1120 黑白·夜空", LookGroup.MONO),
        FilmLook("2110", "2110 商业", LookGroup.STANDARD),
        FilmLook("2111", "2111 商业", LookGroup.STANDARD),
        FilmLook("2120", "2120 时尚", LookGroup.STANDARD),
        FilmLook("2121", "2121 时尚", LookGroup.STANDARD),
        FilmLook("2130", "2130 美妆", LookGroup.STANDARD),
        FilmLook("2131", "2131 美妆", LookGroup.STANDARD),
        FilmLook("3111", "3111 电影 B", LookGroup.NEGATIVE),
        FilmLook("3112", "3112 电影 C", LookGroup.NEGATIVE),
        FilmLook("3113", "3113 电影 D", LookGroup.NEGATIVE),
        FilmLook("3114", "3114 电影 E", LookGroup.NEGATIVE),
        FilmLook("3150", "3150 漂白旁路", LookGroup.NEGATIVE),
        FilmLook("3151", "3151 漂白旁路", LookGroup.NEGATIVE),
        FilmLook("3210", "3210 复古", LookGroup.NEGATIVE),
        FilmLook("3211", "3211 复古", LookGroup.NEGATIVE),
        FilmLook("3220", "3220 模拟胶片", LookGroup.NEGATIVE),
        FilmLook("3221", "3221 模拟胶片", LookGroup.NEGATIVE),
        FilmLook("3230", "3230 怀旧", LookGroup.NEGATIVE),
        FilmLook("3231", "3231 怀旧", LookGroup.NEGATIVE),
        FilmLook("3240", "3240 褪色", LookGroup.NEGATIVE),
        FilmLook("3241", "3241 褪色", LookGroup.NEGATIVE),
        FilmLook("3250", "3250 交叉冲印", LookGroup.NEGATIVE),
        FilmLook("3410", "3410 橙青电影", LookGroup.NEGATIVE),
        FilmLook("3411", "3411 橙青电影", LookGroup.NEGATIVE),
        FilmLook("3420", "3420 橙青视频", LookGroup.NEGATIVE),
        FilmLook("4110", "4110 色调·沙漠", LookGroup.SPECIAL),
        FilmLook("4120", "4120 色调·深褐", LookGroup.SPECIAL),
        FilmLook("4130", "4130 色调·橙", LookGroup.SPECIAL),
        FilmLook("4131", "4131 色调·橙", LookGroup.SPECIAL),
        FilmLook("4140", "4140 色调·大地", LookGroup.SPECIAL),
        FilmLook("4150", "4150 色调·纯白", LookGroup.SPECIAL),
        FilmLook("4160", "4160 色调·蓝绿", LookGroup.SPECIAL),
        FilmLook("4170", "4170 色调·蓝天", LookGroup.SPECIAL),
        FilmLook("4180", "4180 色调·海洋", LookGroup.SPECIAL),
        FilmLook("4190", "4190 色调·水青", LookGroup.SPECIAL),
        FilmLook("4210", "4210 色调·翠绿", LookGroup.SPECIAL),
        FilmLook("4220", "4220 色调·品红", LookGroup.SPECIAL),
        FilmLook("4230", "4230 色调·黄", LookGroup.SPECIAL),
        FilmLook("4240", "4240 色调·火焰", LookGroup.SPECIAL),
        FilmLook("5110", "5110 自然", LookGroup.POSITIVE),
        FilmLook("5111", "5111 自然", LookGroup.POSITIVE),
        FilmLook("5120", "5120 都市", LookGroup.POSITIVE),
        FilmLook("5121", "5121 都市", LookGroup.POSITIVE),
        FilmLook("5122", "5122 都市", LookGroup.POSITIVE),
        FilmLook("5130", "5130 郊野", LookGroup.POSITIVE),
        FilmLook("5131", "5131 郊野", LookGroup.POSITIVE),
        FilmLook("5210", "5210 明快", LookGroup.POSITIVE),
        FilmLook("5220", "5220 低饱和", LookGroup.POSITIVE),
        FilmLook("5230", "5230 高饱和", LookGroup.POSITIVE),
        FilmLook("6110", "6110 暖调", LookGroup.SPECIAL),
        FilmLook("6111", "6111 暖调", LookGroup.SPECIAL),
        FilmLook("6112", "6112 暖调", LookGroup.SPECIAL),
        FilmLook("6120", "6120 冷调", LookGroup.SPECIAL),
        FilmLook("6121", "6121 冷调", LookGroup.SPECIAL),
        FilmLook("6210", "6210 春日", LookGroup.SPECIAL),
        FilmLook("6220", "6220 夏日", LookGroup.SPECIAL),
        FilmLook("6230", "6230 秋日", LookGroup.SPECIAL),
        FilmLook("6240", "6240 冬日", LookGroup.SPECIAL),
        FilmLook("6310", "6310 淡彩", LookGroup.SPECIAL),
        FilmLook("6311", "6311 淡彩", LookGroup.SPECIAL),
        FilmLook("6410", "6410 日落", LookGroup.SPECIAL),
        FilmLook("6420", "6420 清晨", LookGroup.SPECIAL),
        FilmLook("6610", "6610 沙漠", LookGroup.SPECIAL),
        FilmLook("6620", "6620 雪景", LookGroup.SPECIAL),
        FilmLook("7110", "7110 低对比", LookGroup.SPECIAL),
        FilmLook("7111", "7111 低对比", LookGroup.SPECIAL),
        FilmLook("7120", "7120 高对比", LookGroup.SPECIAL),
        FilmLook("7121", "7121 高对比", LookGroup.SPECIAL),
        FilmLook("7130", "7130 高影调", LookGroup.SPECIAL),
        FilmLook("7131", "7131 高影调", LookGroup.SPECIAL),
        FilmLook("7140", "7140 低影调", LookGroup.SPECIAL),
        FilmLook("8120", "8120 20 年代", LookGroup.NEGATIVE),
        FilmLook("8130", "8130 30 年代", LookGroup.NEGATIVE),
        FilmLook("8140", "8140 40 年代", LookGroup.NEGATIVE),
        FilmLook("8150", "8150 50 年代", LookGroup.NEGATIVE),
        FilmLook("8160", "8160 60 年代", LookGroup.NEGATIVE),
        FilmLook("8170", "8170 70 年代", LookGroup.NEGATIVE),
        FilmLook("8180", "8180 80 年代", LookGroup.NEGATIVE),
        FilmLook("8190", "8190 90 年代", LookGroup.NEGATIVE),
        FilmLook("9110", "9110 梦境", LookGroup.SPECIAL),
        FilmLook("9111", "9111 梦境", LookGroup.SPECIAL),
        FilmLook("9120", "9120 回忆", LookGroup.SPECIAL),
        FilmLook("9210", "9210 夜景模拟", LookGroup.SPECIAL),
        FilmLook("9211", "9211 夜景模拟", LookGroup.SPECIAL),
    )

    val FUJI_X100VI = FilmEngine(
        id = "fuji_x100vi",
        brand = "FUJI",
        model = "X100VI",
        tagline = "胶片模拟 · 20 套",
        badgeLine = "FILM SIMULATION",
        accent = Color(0xFF2E7D5B),
        looks = X100VI_LOOKS,
    )

    val LEICA_M240 = FilmEngine(
        id = "leica_m240p", brand = "Leica", model = "M (Typ 240)",
        tagline = "标准 / 鲜艳 / 自然 · 黑白", badgeLine = "CAMERA STYLE",
        accent = Color(0xFFA23834),
        looks = listOf(
            FilmLook("standard", "标准", LookGroup.STANDARD),
            FilmLook("vivid", "鲜艳", LookGroup.POSITIVE),
            FilmLook("natural", "自然", LookGroup.STANDARD),
        ),
        supportsDr200 = false, supportsColorChrome = false, body = Body.TYP240,
    )

    val LEICA_M10R = FilmEngine(
        id = "leica_m10r", brand = "Leica", model = "M10-R",
        tagline = "三档对比度与饱和度 · 黑白", badgeLine = "CAMERA STYLE",
        accent = Color(0xFFA23834), looks = listOf(FilmLook("standard", "标准", LookGroup.STANDARD)),
        supportsDr200 = false, supportsColorChrome = false, body = Body.M10R,
    )

    val LEICA_M9 = FilmEngine(
        id = "leica_m9", brand = "Leica", model = "M9",
        tagline = "五档对比度与饱和度 · M9 自动白平衡", badgeLine = "CAMERA STYLE",
        accent = Color(0xFFA23834), looks = listOf(FilmLook("standard", "标准", LookGroup.STANDARD)),
        supportsDr200 = false, supportsColorChrome = false, body = Body.M9,
    )

    val ARRI = FilmEngine(
        id = "arri_logc3", brand = "ARRI", model = "ALEXA LogC3",
        tagline = "标准 + Look Library · 87 套", badgeLine = "LOG C3",
        accent = Color(0xFF3A6EA5), looks = ARRI_LOOKS,
        supportsDr200 = false, supportsColorChrome = false, body = Body.ARRI,
    )

    /**
     * 徕卡 L-Log（AnyCam `llog.py`）：BT.2020 / L-Log → 65³ L-Log→Rec.709 LUT。
     * 资产 assets/film/llog/<look>.bin 由 tools/llog/convert_luts.py 生成，不随仓库分发。
     */
    val LLOG = FilmEngine(
        id = "leica_llog", brand = "Leica", model = "L-Log",
        tagline = "L-Log + Leica Looks · 16 套", badgeLine = "L-LOG",
        accent = Color(0xFFB0302A), looks = LLOG_LOOKS,
        supportsDr200 = false, supportsColorChrome = false, body = Body.LLOG,
    )

    /**
     * OPPO Find X9 Ultra 大师模式（[OppoEngine]）。
     *
     * 三套风格只对应 look 资产里的 LMT 槽位（x9u / x8u / x7u），管线本身是同一套：
     * CCM 二维触发插值 → ProProc builtin gamma → BasicTone（LMT + SC + CWCM）→ HDR 变换。
     */
    private val OPPO_LOOKS = listOf(
        FilmLook("x9u", "大师 · X9U", LookGroup.STANDARD, "X9 Ultra 原生大师模式：肤色与高光的默认基准"),
        FilmLook("x8u", "大师 · X8U", LookGroup.NEGATIVE, "X8 Ultra 的 LMT：更重的暗部与暖高光"),
        FilmLook("x7u", "大师 · X7U", LookGroup.NEGATIVE, "X7 Ultra 的 LMT：低饱和、偏胶片的影调"),
    )

    private val X2D_LOOKS = listOf(
        FilmLook("standard", "标准 · Standard", LookGroup.STANDARD, "Hasselblad Natural Colour Solution：准确均衡的自然色"),
        FilmLook("saturated", "鲜艳 · Saturated", LookGroup.NEGATIVE, "适度提升色彩鲜艳度与通透感"),
        FilmLook("extra_contrast", "高对比 · Extra Contrast", LookGroup.STANDARD, "增强画面反差与暗部层次"),
        FilmLook("lighten", "柔和 · Lighten", LookGroup.NEGATIVE, "提亮暗部与中间调，高光过渡柔和"),
        FilmLook("old_standard", "经典标准 · Old Standard", LookGroup.STANDARD, "早期 Phocus HNCS 标准风格曲线"),
        FilmLook("reproduction", "真实还原 · Reproduction", LookGroup.STANDARD, "低对比线性基准风格，适合翻拍与精细后期"),
    )

    val HASSELBLAD_X2D = FilmEngine(
        id = "hasselblad_x2d", brand = "Hasselblad", model = "X2D II 100C",
        tagline = "HNCS 自然色彩解决方案 · 6 套风格", badgeLine = "HNCS",
        accent = Color(0xFF455A64), looks = X2D_LOOKS,
        supportsDr200 = false, supportsColorChrome = false, body = Body.X2D,
    )

    val OPPO_X9U = FilmEngine(
        id = "oppo_x9u_master", brand = "OPPO", model = "大师模式",
        tagline = "Find X9 Ultra · 3 套 LMT · 引导滤波高光压缩", badgeLine = "MASTER MODE",
        accent = Color(0xFF1F6F4A), looks = OPPO_LOOKS,
        supportsDr200 = false, supportsColorChrome = false, body = Body.OPPO,
    )

    private val FOTUFILM_LOOKS: List<FilmLook> = FotuCatalog.SPECS.map { s ->
        val typeTag = when {
            s.reflection -> "一次成像"
            s.monochrome -> "黑白"
            s.positive -> "反转片"
            s.projected -> "电影负片"
            else -> "彩色负片"
        }
        val pushHint = if (s.pushes.isEmpty()) "无迫冲" else "可迫冲 " + s.pushes.joinToString("/") {
            fmt(it)
        }
        val prefix = if (s.group == typeTag || s.group.startsWith("$typeTag ")) s.group else "${s.group} · $typeTag"
        FilmLook(
            asset = s.id,
            label = s.label,
            group = when {
                s.monochrome -> LookGroup.MONO
                s.projected -> LookGroup.SPECIAL
                s.positive -> LookGroup.POSITIVE
                else -> LookGroup.NEGATIVE
            },
            hint = "$prefix · $pushHint",
        )
    }

    val FOTUFILM = FilmEngine(
        id = "fotufilm", brand = "FotuFilm", model = "物理胶片",
        tagline = "44 支光谱物理胶卷 · 暗房印放 · 光晕与颗粒", badgeLine = "FOTUFILM",
        accent = Color(0xFFD97706), looks = FOTUFILM_LOOKS,
        supportsDr200 = false, supportsColorChrome = false, body = Body.FOTUFILM,
    )

    val ALL: List<FilmEngine> =
        listOf(FUJI_X100VI, HASSELBLAD_X2D, FOTUFILM, ARRI, LLOG, OPPO_X9U, LEICA_M240, LEICA_M10R, LEICA_M9)

    /** 能出 Ultra HDR 增益图的组合：OPPO 大师、X2D HNCS、M9 高光延展。 */
    fun supportsUltraHdr(engine: FilmEngine, params: FilmEngineParams): Boolean = when (engine.body) {
        Body.OPPO, Body.X2D -> true
        Body.M9 -> params.enhance == "range"
        else -> false
    }

    fun find(id: String?): FilmEngine? = ALL.firstOrNull { it.id == id }

    fun byId(id: String?): FilmEngine = find(id) ?: FUJI_X100VI

    /** look 资产路径（assets 内）。 */
    fun lookAsset(engine: FilmEngine, look: FilmLook): String = "film/x100vi_${look.asset}.bin"

    /**
     * 角标第二行文案：look 名 + 关键参数。
     * 例：`CLASSIC NEG · DR200 · H-1 S+2`
     */
    fun badgeSubtitle(
        look: FilmLook,
        params: FilmEngineParams,
    ): String {
        val sb = StringBuilder(look.label.uppercase())
        val body = find(params.engineId)?.body
        if (body == Body.M10R || body == Body.M9 || body == Body.TYP240) {
            if (params.monochrome) sb.append(" · 黑白")
            if (params.contrast != 0) sb.append(" · C").append(fmt(params.contrast.toFloat()))
            if (params.saturation != 0 && !params.monochrome) sb.append(" · S").append(fmt(params.saturation.toFloat()))
            return sb.toString()
        }
        if (body == Body.FOTUFILM) {
            val f = params.fotu
            if (f.push != 0f) sb.append(" · ").append(if (f.push > 0f) "+${fmt(f.push)}" else fmt(f.push)).append("EV")
            if (f.bleach > 0f) sb.append(" · 留银")
            if (f.expiredYears > 0f) sb.append(" · 过期${f.expiredYears.toInt()}y")
            if (f.medium == "negative") sb.append(" · 底片")
            else if (f.medium == "digital-reference") sb.append(" · 数字直扫")
            return sb.toString()
        }
        if (body != Body.X100VI) return sb.toString()
        if (params.dr == 200) sb.append(" · DR200")
        if (params.highlight != 0f) sb.append(" · H").append(fmt(params.highlight))
        if (params.shadow != 0f) sb.append(" S").append(fmt(params.shadow))
        if (params.color != 0) sb.append(" · C").append(fmt(params.color.toFloat()))
        return sb.toString()
    }

    private fun fmt(v: Float): String {
        val s = if (v > 0) "+$v" else "$v"
        return s.removeSuffix(".0")
    }
}
