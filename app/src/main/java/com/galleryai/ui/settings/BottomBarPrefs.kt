package com.galleryai.ui.settings

import android.content.Context

/**
 * 悬浮底栏偏好:开关、风格(模糊/液态玻璃)、各风格自由调节参数、自适应握持。
 * 所有值落 SharedPreferences(ui_prefs),由 AppNavHost 持有 Compose 状态实时下发。
 */
object BottomBarPrefs {
    private const val PREF = "ui_prefs"
    private const val KEY_GLASS = "glass_nav"
    private const val KEY_STYLE = "bar_style"
    private const val KEY_BLUR_RADIUS = "bar_blur_radius"
    private const val KEY_TINT_ALPHA = "bar_tint_alpha"
    private const val KEY_REFRACTION = "bar_liq_refraction"
    private const val KEY_EDGE = "bar_liq_edge"
    private const val KEY_HIGHLIGHT = "bar_liq_highlight"
    private const val KEY_DISPERSION = "bar_dispersion"
    private const val KEY_VIBRANCY = "bar_vibrancy"
    private const val KEY_SHADOW = "bar_shadow"
    private const val KEY_GRIP = "bar_adaptive_grip"
    private const val KEY_BOTTOM_FADE = "photo_bottom_fade"
    private const val KEY_HDR_XDR = "hdr_xdr"
    private const val KEY_AI_LUT = "ai_lut_advice"
    private const val KEY_ALBUM_COVERS = "album_covers"

    const val STYLE_BLUR = "blur"
    const val STYLE_LIQUID = "liquid_intense"

    /** 各风格共享的自由参数(设置页「自由设置」区;部分参数只对特定风格生效)。
     *  v3.8.2 强化玻璃默认观感:模糊半径 16→19dp、高光 0.55→0.68。
     *  v3.8.7 开放选中药丸三参数(横竖排共用):染色/折射倍率/描边。 */
    data class Tweaks(
        val blurRadiusDp: Float = 19f,
        val tintAlpha: Float = 0.58f,
        val refractionDp: Float = 13f,
        val edgeFraction: Float = 0.16f,
        val highlight: Float = 0.68f,
        /** 边缘折射色散(RGB 分离),仅液态玻璃生效。 */
        val dispersion: Boolean = true,
        /** vibrancy 色彩增强(饱和度/对比提升),模糊与液态通用。 */
        val vibrancy: Boolean = true,
        /** 悬浮投影强度 0~1.5,1.0 为默认观感,0 = 无影。 */
        val shadowStrength: Float = 1f,
        /** 选中药丸主色染色浓度(横竖排共用),0.26 为默认观感。 */
        val pillTintAlpha: Float = 0.26f,
        /** 选中药丸 lens 折射倍率(乘在 14/18dp 基准上),1.0=默认,0=关。 */
        val pillLensScale: Float = 1f,
        /** 选中药丸白描边强度,0=无描边。 */
        val pillBorderAlpha: Float = 0.55f,
    )

    private fun sp(context: Context) =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun isGlass(context: Context): Boolean = sp(context).getBoolean(KEY_GLASS, false)

    fun setGlass(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_GLASS, value).apply()
    }

    private const val KEY_GLASS_RESTORED = "glass_restored_apple_v1"

    /**
     * 首次运行默认启用 Liquid Glass 悬浮胶囊底栏。
     */
    fun restoreOriginalGlassOnce(context: Context) {
        val p = sp(context)
        if (p.getBoolean(KEY_GLASS_RESTORED, false)) return
        p.edit()
            .putBoolean(KEY_GLASS, true)
            .putString(KEY_STYLE, STYLE_LIQUID)
            .remove(KEY_BLUR_RADIUS)
            .remove(KEY_TINT_ALPHA)
            .remove(KEY_REFRACTION)
            .remove(KEY_EDGE)
            .remove(KEY_HIGHLIGHT)
            .remove(KEY_DISPERSION)
            .remove(KEY_VIBRANCY)
            .remove(KEY_SHADOW)
            .remove("pill_tint")
            .remove("pill_lens")
            .remove("pill_border")
            .putBoolean(KEY_GLASS_RESTORED, true)
            .apply()
        android.util.Log.i("BottomBarPrefs", "restoreOriginalGlassOnce: 启用 Apple Liquid Glass 默认体验")
    }

    fun style(context: Context): String {
        val s = sp(context).getString(KEY_STYLE, null)
        return when (s) {
            STYLE_BLUR, STYLE_LIQUID -> s
            null -> STYLE_LIQUID
            else -> STYLE_LIQUID.also { setStyle(context, it) }
        }
    }

    fun setStyle(context: Context, value: String) {
        sp(context).edit().putString(KEY_STYLE, value).apply()
    }

    fun tweaks(context: Context): Tweaks {
        val p = sp(context)
        val d = Tweaks()
        return Tweaks(
            blurRadiusDp = p.getFloat(KEY_BLUR_RADIUS, d.blurRadiusDp).coerceIn(8f, 28f),
            tintAlpha = p.getFloat(KEY_TINT_ALPHA, d.tintAlpha).coerceIn(0.2f, 0.85f),
            refractionDp = p.getFloat(KEY_REFRACTION, d.refractionDp).coerceIn(4f, 26f),
            edgeFraction = p.getFloat(KEY_EDGE, d.edgeFraction).coerceIn(0.06f, 0.32f),
            highlight = p.getFloat(KEY_HIGHLIGHT, d.highlight).coerceIn(0f, 1.5f),
            dispersion = p.getBoolean(KEY_DISPERSION, d.dispersion),
            vibrancy = p.getBoolean(KEY_VIBRANCY, d.vibrancy),
            shadowStrength = p.getFloat(KEY_SHADOW, d.shadowStrength).coerceIn(0f, 1.5f),
            pillTintAlpha = p.getFloat("pill_tint", d.pillTintAlpha).coerceIn(0.02f, 0.6f),
            pillLensScale = p.getFloat("pill_lens", d.pillLensScale).coerceIn(0f, 2f),
            pillBorderAlpha = p.getFloat("pill_border", d.pillBorderAlpha).coerceIn(0f, 1f),
        )
    }

    fun setTweaks(context: Context, value: Tweaks) {
        sp(context).edit()
            .putFloat(KEY_BLUR_RADIUS, value.blurRadiusDp)
            .putFloat(KEY_TINT_ALPHA, value.tintAlpha)
            .putFloat(KEY_REFRACTION, value.refractionDp)
            .putFloat(KEY_EDGE, value.edgeFraction)
            .putFloat(KEY_HIGHLIGHT, value.highlight)
            .putBoolean(KEY_DISPERSION, value.dispersion)
            .putBoolean(KEY_VIBRANCY, value.vibrancy)
            .putFloat(KEY_SHADOW, value.shadowStrength)
            .putFloat("pill_tint", value.pillTintAlpha)
            .putFloat("pill_lens", value.pillLensScale)
            .putFloat("pill_border", value.pillBorderAlpha)
            .apply()
    }

    /**
     * 自适应握持:滑动开始的手指在哪半边,底栏就移到哪半边。
     *
     * 默认**关闭**(2026-12-03):底栏固定在底部居中,不再跟手左右跑;开启后照片页底部的
     * 渐进模糊会一并关掉——底栏可能移到侧边,底部整条模糊带就不再对得上它。
     */
    fun adaptiveGrip(context: Context): Boolean = sp(context).getBoolean(KEY_GRIP, false)

    fun setAdaptiveGrip(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_GRIP, value).apply()
    }

    /**
     * 照片页底部渐进模糊（独立开关）。
     *
     * 与自适应握持是「与」关系：握持开启时底栏会滑到侧边，底部整条模糊带对不上，强制不画。
     */
    fun bottomFade(context: Context): Boolean = sp(context).getBoolean(KEY_BOTTOM_FADE, true)

    fun setBottomFade(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_BOTTOM_FADE, value).apply()
    }

    /** 超动态显示(小米相册式 HDR/XDR):查看 Ultra HDR 照片时窗口切 HDR 色彩模式。 */
    fun hdrXdr(context: Context): Boolean = sp(context).getBoolean(KEY_HDR_XDR, true)

    /**
     * AI 影调建议(方案 §5):开启后 AI 评议同时为照片挑选契合的影调并参与推荐排序。
     * 默认**关**(灰度上线)——关闭时推荐与现版本逐位一致。
     * 依赖「AI 摄影评审」开启(未开则评议链路本身不跑,此项自然无效)。
     */
    fun aiLutAdvice(context: Context): Boolean = sp(context).getBoolean(KEY_AI_LUT, false)

    fun setAiLutAdvice(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_AI_LUT, value).apply()
    }

    fun setHdrXdr(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_HDR_XDR, value).apply()
    }

    /** 相册页封面预览:开启显示相册封面照片,关闭为简洁模式(纯色底 + 首字)。 */
    fun albumCovers(context: Context): Boolean = sp(context).getBoolean(KEY_ALBUM_COVERS, true)

    fun setAlbumCovers(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_ALBUM_COVERS, value).apply()
    }

    private const val KEY_DEFAULT_LAYOUT = "photo_default_layout"
    private const val KEY_FILM_CANVAS = "film_canvas_mode"
    const val FILM_CANVAS_SYSTEM = "system"
    const val FILM_CANVAS_WHITE = "white"
    const val FILM_CANVAS_DARK = "dark"

    /**
     * 照片主页默认布局挡位:0=拼贴(自适应) 1=3列方格 2=4列方格(v4.7.0 起整体放大一档)。
     * 默认**拼贴**(2026-12-03):照片按真实比例完整显示、不裁切。
     */
    fun defaultLayout(context: Context): Int = sp(context).getInt(KEY_DEFAULT_LAYOUT, 0)

    fun setDefaultLayout(context: Context, value: Int) {
        sp(context).edit().putInt(KEY_DEFAULT_LAYOUT, value.coerceIn(0, 2)).apply()
    }

    /** 显影工作台画布背景模式：system(跟随系统，默认) / white(纯白亮室) / dark(纯黑暗房)。 */
    fun filmCanvasMode(context: Context): String =
        sp(context).getString(KEY_FILM_CANVAS, FILM_CANVAS_SYSTEM) ?: FILM_CANVAS_SYSTEM

    fun setFilmCanvasMode(context: Context, mode: String) {
        sp(context).edit().putString(KEY_FILM_CANVAS, mode).apply()
    }
}
