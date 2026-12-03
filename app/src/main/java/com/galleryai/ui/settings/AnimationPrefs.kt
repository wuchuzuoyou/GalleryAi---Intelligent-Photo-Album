package com.galleryai.ui.settings

import android.content.Context

/**
 * 动画偏好:转场总开关、速度倍率、下拉关闭、翻页景深、网格补位。
 * 所有值落 SharedPreferences(ui_prefs),由 AppNavHost 持有 Compose 状态实时下发。
 *
 * 速度倍率作用于:照片查看器开合(288/210ms)、相册 seamless(380/320ms)、
 * 查看器背景淡入淡出(300ms)、双击缩放/回弹(300/250ms)、网格补位(500ms)。
 */
object AnimationPrefs {
    private const val PREF = "ui_prefs"
    private const val KEY_ENABLED = "anim_enabled"
    private const val KEY_SPEED = "anim_speed"
    private const val KEY_DRAG_CLOSE = "anim_drag_close"
    private const val KEY_PAGE_DEPTH = "anim_page_depth"
    private const val KEY_GRID_PLACEMENT = "anim_grid_placement"
    private const val KEY_TITLE_BLUR = "anim_title_blur"
    private const val KEY_SPRING_CASCADE = "anim_spring_cascade"

    const val SPEED_FAST = 0.6f
    const val SPEED_STANDARD = 1.0f
    const val SPEED_SLOW = 1.5f

    private fun sp(context: Context) =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** 转场/手势动画总开关:关闭后所有导航转场即时完成(OPPO reducedMotion 的彻底版)。 */
    fun enabled(context: Context): Boolean = sp(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_ENABLED, value).apply()
    }

    /** 速度倍率:0.6=快 / 1.0=标准 / 1.5=慢。 */
    fun speedScale(context: Context): Float =
        sp(context).getFloat(KEY_SPEED, SPEED_STANDARD)

    fun setSpeedScale(context: Context, value: Float) {
        sp(context).edit()
            .putFloat(KEY_SPEED, if (value < 0.8f) SPEED_FAST else if (value < 1.2f) SPEED_STANDARD else SPEED_SLOW)
            .apply()
    }

    /** 下拉关闭查看器(未放大时纵向拖拽关闭)。 */
    fun dragClose(context: Context): Boolean = sp(context).getBoolean(KEY_DRAG_CLOSE, true)

    fun setDragClose(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_DRAG_CLOSE, value).apply()
    }

    /** 翻页景深:非当前页轻微缩小+压暗(谷歌相册式)。 */
    fun pageDepth(context: Context): Boolean = sp(context).getBoolean(KEY_PAGE_DEPTH, true)

    fun setPageDepth(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_PAGE_DEPTH, value).apply()
    }

    /** 网格删除补位动画(位移 500ms + 移除淡出 167ms)。 */
    fun gridPlacement(context: Context): Boolean =
        sp(context).getBoolean(KEY_GRID_PLACEMENT, true)

    fun setGridPlacement(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_GRID_PLACEMENT, value).apply()
    }

    /**
     * 顶栏渐变模糊(iOS 式):内容延伸到顶栏下方,滚入时被 backdrop 模糊 +
     * 垂直渐变渐隐;关闭后退回不透明实色顶栏。
     */
    fun titleBlur(context: Context): Boolean =
        sp(context).getBoolean(KEY_TITLE_BLUR, true)

    fun setTitleBlur(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_TITLE_BLUR, value).apply()
    }

    /**
     * 滚动入场交错(Spring Cascade):**滚动中**新滑入视口的格子也播
     * "自下而上 + 微弱过冲 + 逐格延迟"的入场,而不是只在停稳/首屏时播。
     * 默认**关**:滚动时画面本身在动,叠加位移容易读成抖动,也要多付一份
     * 绘制期动画开销——交给用户按机型自选。
     */
    fun springCascade(context: Context): Boolean =
        sp(context).getBoolean(KEY_SPRING_CASCADE, false)

    fun setSpringCascade(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_SPRING_CASCADE, value).apply()
    }
}
