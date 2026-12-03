package com.galleryai.ui.settings

import android.content.Context

/**
 * HNCS 处理模式偏好（落 ui_prefs，与动画/底栏偏好同库同风格）。
 *
 * faithful —— HNCS 原始方案：纯静态 pipeline JSON（lutpack 烘焙产物），
 *             即 PC↔手机位级对拍闭环路径，无任何场景分支。
 * adaptive —— 调优方案（默认，vc136 现状）：buildAdaptiveStages 场景自适应
 *             （日间渐退 + 暗场提升 + ChromaComp 彩度补偿）。
 *
 * 消费纪律：HncsViewerViewModel 在每次处理开始时读取一次快照，不走 Compose
 * 状态——处理是分钟级低频操作，读 SharedPreferences 开销可忽略，且天然避免
 * 「设置已改、处理中状态未同步」的竞态；预览/导出各自取快照，同模式必同管线。
 */
object HncsPrefs {
    private const val PREF = "ui_prefs"
    private const val KEY_MODE = "hncs_process_mode"
    private const val KEY_HIFI = "hncs_hifi"
    private const val KEY_LOOK = "hncs_look"
    private const val KEY_HNCS_ENABLED = "hncs_enabled"

    const val MODE_FAITHFUL = "faithful"
    const val MODE_ADAPTIVE = "adaptive"

    /** 默认调优方案（2026-09-28 用户裁决）：保持 vc136 上线行为，忠实方案为可选项。 */
    const val DEFAULT_MODE = MODE_ADAPTIVE

    /** 默认风格：哈苏 HNCS（位级对拍锚点 + 唯一 L2 适配层校准 look）。 */
    const val DEFAULT_LOOK = "hasselblad_hncs"

    fun mode(context: Context): String =
        sp(context).getString(KEY_MODE, DEFAULT_MODE) ?: DEFAULT_MODE

    fun setMode(context: Context, value: String) {
        sp(context).edit().putString(KEY_MODE, value).apply()
    }

    /**
     * RAW HNCS 当前选中风格（2026-09-28 多品牌扩容）：处理时读快照（与 mode 同
     * 纪律）。adaptive 适配层仅对 hasselblad_hncs 校准过——其他 look 自动回退
     * 该 look 的静态 JSON（faithful 口径），日志注明。
     */
    fun look(context: Context): String =
        sp(context).getString(KEY_LOOK, DEFAULT_LOOK) ?: DEFAULT_LOOK

    fun setLook(context: Context, value: String) {
        sp(context).edit().putString(KEY_LOOK, value).apply()
    }

    /**
     * 浮点画质（消除色带环，2026-09-28）：L 通道改走浮点链（gamma float → 浮点
     * CLAHE → 16bit curve → 末级抖动量化），平滑渐变不再产生等亮度轮廓环
     * （PC 端已验证，见推进报告第八节）。
     * 对两种模式生效（2026-09-28 用户裁决）：adaptive 用幂函数模式、faithful 用
     * JSON 表折叠模式（参数语义均不变，仅执行精度不同）。
     * 注意：faithful + hifi 不再是位级对拍路径；默认关，population 对比后再默认切换。
     */
    fun hifi(context: Context): Boolean = sp(context).getBoolean(KEY_HIFI, false)

    fun setHifi(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_HIFI, value).apply()
    }

    /**
     * HNCS 功能开关（2026-10-04 起**默认关**，v4.0.0 用户裁决：色彩科学作为可选
     * 进阶功能，普通用户开箱即得原生观感）：关闭后隐藏查看器底部 HNCS 按钮
     * （RAW DNG）与影调面板的 HNCS 页签。消费点读快照，与 mode/hifi 同纪律。
     * 已显式开过开关的老用户保留其选择（仅未动过开关的走新默认）。
     */
    fun hncsEnabled(context: Context): Boolean = sp(context).getBoolean(KEY_HNCS_ENABLED, false)

    fun setHncsEnabled(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_HNCS_ENABLED, value).apply()
    }

    private fun sp(context: Context) =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
}
