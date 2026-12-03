package com.galleryai.ui.animation

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import kotlin.math.pow

/**
 * OPPO 相册(com.coloros.gallery3d 16.50.8)动画插值器合集,参数取自反编译源码。
 *
 * Polynomial10(npy.java):getInterpolation(t) = clamp(Σ coeff[i]·t^(i+1) / Σcoeff, 0, 1)
 * OPPO 为"打开/关闭照片"各定制了一组 10 次多项式系数,形成精细的快-慢-快曲线,
 * 是其转场"质感"的关键(分析报告 §2.2/§4)。
 */
object OppoInterpolators {

    /** npy.java 进入(打开)系数 */
    private val ENTER_COEFFS = doubleArrayOf(
        -1.398, 41.388, -237.747, 840.233, -2010.859,
        3245.998, -3446.339, 2294.411, -865.54, 140.822,
    )

    /** npy.java 退出(关闭)系数 */
    private val EXIT_COEFFS = doubleArrayOf(
        0.298, 16.093, -38.414, -91.937, 725.368,
        -1923.402, 2826.048, -2424.209, 1136.005, -224.856,
    )

    private fun poly10(coeffs: DoubleArray): Easing = Easing { fraction ->
        val t = fraction.coerceIn(0f, 1f)
        var sum = 0.0
        var denom = 0.0
        var tp = 1.0
        for (c in coeffs) {
            tp *= t
            sum += c * tp
            denom += c
        }
        if (denom == 0.0) t.toFloat() else (sum / denom).coerceIn(0.0, 1.0).toFloat()
    }

    /** 打开照片(网格→全屏),配 288ms */
    val Open: Easing = poly10(ENTER_COEFFS)

    /** 关闭照片(全屏→网格),配 210ms */
    val Close: Easing = poly10(EXIT_COEFFS)

    /** snapback 回弹缓出(qji.mo6735d):1-(1-t)^2.5 */
    val Snapback: Easing = Easing { t ->
        val x = t.coerceIn(0f, 1f)
        1f - (1f - x).pow(2.5f)
    }

    /** 双击缩放(xv40.onDoubleTapEvent):PathInterpolator(0.33, 0, 0.67, 1) 缓入缓出 */
    val DoubleTapZoom: Easing = CubicBezierEasing(0.33f, 0f, 0.67f, 1f)
}
