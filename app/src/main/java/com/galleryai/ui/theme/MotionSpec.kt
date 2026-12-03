package com.galleryai.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween

/**
 * 全局动效规格(设计语言统一)。
 *
 * 高级感的很大一部分来自**动效一致性**:此前各处散落 tween(200/220/280/300/320)、
 * spring(0.55,420)/(0.85,500)、LinearOut/无曲线 等混用,同一界面里节奏不齐。
 * 此处把"时长档位 + 曲线"集中定义,新代码一律取此处;已有代码逐步收敛。
 *
 * 曲线选择:
 * - [emphasized] = Material 3 强调减速曲线(起步快、收尾极缓)——空间位移类(转场/滑移)
 *   用它最"贵";快速反馈用 [standard](FastOutSlowIn);
 * - [springSnappy] / [springGentle] = 选中/弹性类统一两档。
 */
object MotionSpec {
    /** M3 强调减速:空间位移主力曲线。 */
    val emphasized: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** M3 标准:速度与位移通用反馈。 */
    val standard: Easing = FastOutSlowInEasing

    /** 快速反馈(按压/图标缩放/涟漪感)。 */
    const val DUR_QUICK = 150

    /** 内容切换(交叉淡化/标签切换)。 */
    const val DUR_CONTENT = 240

    /** 页面推进(全屏转场)。 */
    const val DUR_PAGE = 340

    /** 页面级大范围转场(共享元素/飞行)。 */
    const val DUR_PAGE_LONG = 420

    /** 快速反馈规格。 */
    fun <T> quick(easing: Easing = standard): TweenSpec<T> =
        tween(DUR_QUICK, easing = easing)

    /** 内容切换规格。 */
    fun <T> content(easing: Easing = emphasized): TweenSpec<T> =
        tween(DUR_CONTENT, easing = easing)

    /** 页面转场规格([speed] 为设置页动画速度倍率)。 */
    fun <T> page(speed: Float = 1f, easing: Easing = emphasized): TweenSpec<T> =
        tween((DUR_PAGE * speed).toInt().coerceAtLeast(60), easing = easing)

    /** 页面长转场规格。 */
    fun <T> pageLong(speed: Float = 1f, easing: Easing = emphasized): TweenSpec<T> =
        tween((DUR_PAGE_LONG * speed).toInt().coerceAtLeast(80), easing = easing)

    /** 选中/弹性(干脆、无明显回弹):底栏药丸、选中标记。 */
    fun <T> springSnappy(): SpringSpec<T> =
        spring(dampingRatio = 0.85f, stiffness = 500f)

    /** 呈现/扩散(略有回弹):弹出式高亮、扩散选中。 */
    fun <T> springGentle(): SpringSpec<T> =
        spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = 420f)
}
