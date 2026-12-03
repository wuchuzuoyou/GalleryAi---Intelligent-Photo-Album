package com.galleryai.composition.engine.lut

import com.galleryai.composition.engine.SceneType

/**
 * 一个内置 LUT 的元数据。
 *
 * 除 id/名称/来源外，所有"它长什么样"的字段都来自 tools/lut/scan_luts.py 的
 * **探针实测**（把 LUT 套到一组灰阶与彩色探针上量出来的），不是人工估算。
 * 这些字段同时被两处消费：
 *  - 推荐打分（硬过滤 + 规则打分）；
 *  - 强度上限（改动越猛的 LUT，允许的上限越低）。
 *
 * 强度上限为什么必要：这批 LUT 是**基于松下机内"标准"格调**制作的风格模拟，
 * 套到手机直出的照片上普遍比在相机里更"浓"，满强度直接给用户容易翻车。
 */
data class LutProfile(
    val id: String,
    val displayName: String,
    /** 主题材。仅用于打分加权，不匹配的候选走降权而非剔除（题材判定本身有误判率）。 */
    val scene: SceneType,
    /** 给用户看的一句话定位。 */
    val intent: String,
    /** 给 AI 通道用的描述（AI 只做白名单内的选择与解释）。 */
    val note: String,
    /** assets/luts 下的拼图文件名。 */
    val asset: String,
    /** 拼图内容的指纹：换库时用它确认 assets 与 Kotlin 目录是同一批产物。 */
    val assetSha1: String,
    /** 母 .cube 的内容指纹：拼图必须与它同批产出，否则会静默不一致。 */
    val sourceSha1: String,
    /** 母 .cube 在 LUT 库中的相对路径（溯源用，不进 APK 逻辑）。 */
    val source: String,
    /**
     * HNCS 变体标记（2026-09-28）：非 null 时该影调不走 [Lut3D] 拼图采样，
     * 而走 assets/hncs_pipeline/{hncsLook}.json 的 1D LUT + CLAHE 管线
     * （HncsPipeline.apply）。实测依据：HNCS look 含 CLAHE（内容自适应），
     * 33³ 拼图在真实照片上 ΔE00 p95 ≈ 12–19 不可接受——拼图仅作资产在场。
     * 内置 HNCS 影调专用，用户导入恒为 null。
     */
    val hncsLook: String? = null,

    // ---- 实测画像（非线性 sRGB 域、探针口径）----
    /** 彩色探针上的暖偏变化，正 = 更暖。 */
    val warmthShift: Float,
    /** 绿/品红偏移，正 = 偏绿。 */
    val castGreen: Float,
    /** 相对饱和度增益，正 = 增艳。 */
    val saturationGain: Float,
    /** 对比增益（0.15~0.85 区间斜率的变化率）。 */
    val contrastGain: Float,
    /** 暗部抬升量。 */
    val liftShadow: Float,
    /** 高光滚降，正 = 抬亮高光，负 = 压高光。 */
    val rollHighlight: Float,
    /** 肤色探针上的平均 ΔE00：越小越安全。 */
    val skinDe: Float,
    /** 肤色安全度 0..1，由 skinDe 折算。 */
    val skinSafe: Float,
    /** 输出饱和度 / 输入饱和度，0 = 完全单色。 */
    val monoIndex: Float,
    /** 能否作用于黑白源。 */
    val monoSafe: Boolean,
    /**
     * P1-2 色相亲和:该 LUT "动作最大"的纯色探针色相(度, 0..360)——
     * 照片主导色相落在它附近时该 LUT 最能发挥。探针实测(scan_luts.py /
     * LutProfiler 同口径),非人工标注。
     */
    val hueAffinity: Float = 0f,
    /** 色相动作量归一 0..1:低的 LUT 色相轴中性(hueMatch 向 0.5 收敛)。 */
    val hueAffinityGain: Float = 0f,
    /** 攻击性:各维度偏移相对"温和基准"的最大倍数。用于推强度上限。 */
    val aggressiveness: Float,
    /** 允许的最大强度。 */
    val maxStrength: Float,
    /** 默认强度（推荐卡上给的初始值）。 */
    val defaultStrength: Float,
    val version: Int,
    /** 用户导入的 LUT:私有目录拼图路径;内置为 null(走 assets/)。 */
    val sourcePath: String? = null,
    /**
     * **用户显式**推荐权重倍率(影调库滑杆 0.5x~3.0x,默认 1.0)——只表"我的设置"。
     * 算法侧的采纳率反馈/最近采纳降权走 [feedbackMultiplier],两者在打分时相乘,
     * 语义不混(P3-1 之前一个字段装两种来源,管理页显示与生效值对不上)。
     */
    val weightMultiplier: Float = 1f,
    /**
     * **算法隐式**权重乘子(会话内由 LutLibraryManager.recommendPool 计算,不持久化):
     * 采纳率反馈 (0.6+0.4×rate) × 最近采纳降权 0.9,实际范围 0.54~1.0。
     * 默认 1.0 = 无反馈数据或未参与折叠。
     */
    val feedbackMultiplier: Float = 1f,
) {
    val isMono: Boolean get() = monoIndex < 0.2f
}

/**
 * LutProfile ↔ JSON(用户导入 LUT 的画像持久化,org.json 平台内置零依赖)。
 * 只序列化"重建一个可用的 LutProfile"所需的字段;asset/sha1 等溯源字段由
 * user_luts 表的其他列承载,不进 JSON。
 */
object LutProfileJson {
    private val KEYS = listOf(
        "id", "displayName", "scene", "intent", "note", "asset",
        "assetSha1", "sourceSha1", "source",
        "warmthShift", "castGreen", "saturationGain", "contrastGain",
        "liftShadow", "rollHighlight", "skinDe", "skinSafe",
        "monoIndex", "monoSafe", "hueAffinity", "hueAffinityGain",
        "aggressiveness", "maxStrength",
        "defaultStrength", "version", "sourcePath", "weightMultiplier", "hncsLook",
    )

    fun toJson(p: LutProfile): String {
        val o = org.json.JSONObject()
        o.put("id", p.id)
        o.put("displayName", p.displayName)
        o.put("scene", p.scene.name)
        o.put("intent", p.intent)
        o.put("note", p.note)
        o.put("asset", p.asset)
        o.put("assetSha1", p.assetSha1)
        o.put("sourceSha1", p.sourceSha1)
        o.put("source", p.source)
        o.put("warmthShift", p.warmthShift.toDouble())
        o.put("castGreen", p.castGreen.toDouble())
        o.put("saturationGain", p.saturationGain.toDouble())
        o.put("contrastGain", p.contrastGain.toDouble())
        o.put("liftShadow", p.liftShadow.toDouble())
        o.put("rollHighlight", p.rollHighlight.toDouble())
        o.put("skinDe", p.skinDe.toDouble())
        o.put("skinSafe", p.skinSafe.toDouble())
        o.put("monoIndex", p.monoIndex.toDouble())
        o.put("monoSafe", p.monoSafe)
        o.put("hueAffinity", p.hueAffinity.toDouble())
        o.put("hueAffinityGain", p.hueAffinityGain.toDouble())
        o.put("aggressiveness", p.aggressiveness.toDouble())
        o.put("maxStrength", p.maxStrength.toDouble())
        o.put("defaultStrength", p.defaultStrength.toDouble())
        o.put("version", p.version)
        o.put("sourcePath", p.sourcePath ?: "")
        o.put("weightMultiplier", p.weightMultiplier.toDouble())
        o.put("hncsLook", p.hncsLook ?: "")
        return o.toString()
    }

    fun fromJson(json: String): LutProfile? = try {
        val o = org.json.JSONObject(json)
        LutProfile(
            id = o.getString("id"),
            displayName = o.getString("displayName"),
            scene = SceneType.valueOf(o.getString("scene")),
            intent = o.getString("intent"),
            note = o.getString("note"),
            asset = o.getString("asset"),
            assetSha1 = o.getString("assetSha1"),
            sourceSha1 = o.getString("sourceSha1"),
            source = o.getString("source"),
            warmthShift = o.getDouble("warmthShift").toFloat(),
            castGreen = o.getDouble("castGreen").toFloat(),
            saturationGain = o.getDouble("saturationGain").toFloat(),
            contrastGain = o.getDouble("contrastGain").toFloat(),
            liftShadow = o.getDouble("liftShadow").toFloat(),
            rollHighlight = o.getDouble("rollHighlight").toFloat(),
            skinDe = o.getDouble("skinDe").toFloat(),
            skinSafe = o.getDouble("skinSafe").toFloat(),
            monoIndex = o.getDouble("monoIndex").toFloat(),
            monoSafe = o.getBoolean("monoSafe"),
            hueAffinity = o.optDouble("hueAffinity", 0.0).toFloat(),
            hueAffinityGain = o.optDouble("hueAffinityGain", 0.0).toFloat(),
            aggressiveness = o.getDouble("aggressiveness").toFloat(),
            maxStrength = o.getDouble("maxStrength").toFloat(),
            defaultStrength = o.getDouble("defaultStrength").toFloat(),
            version = o.getInt("version"),
            sourcePath = o.optString("sourcePath").ifEmpty { null },
            weightMultiplier = o.optDouble("weightMultiplier", 1.0).toFloat(),
            hncsLook = o.optString("hncsLook").ifEmpty { null },
        )
    } catch (t: Throwable) {
        android.util.Log.w("LutProfileJson", "parse failed: ${t.message}")
        null
    }
}
