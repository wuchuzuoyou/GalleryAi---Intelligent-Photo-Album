package com.galleryai.composition.geometry

import com.galleryai.composition.api.NormalizedRect
import com.galleryai.composition.engine.RotationMath
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 旋转后最大无黑边内接矩形（Inscribed Safe Rect）求解器（Phase 3 §3.1）：
 * 1. 定义自动水平拉直的安全区间 |θ| ∈ [0.6°, 6.0°]（小于 0.6° 人眼不敏感，大于 6.0° 尊重刻意“荷兰角”斜拍）；
 * 2. 计算整图旋转后不露黑边的最大归一化安全框，供裁切候选边界校验与回夹使用。
 */
object InscribedRectSolver {

    const val SAFE_MIN_ABS_DEG = 0.6f
    const val SAFE_MAX_ABS_DEG = 6.0f

    /** 判断检出倾角是否应激活自动水平拉直。 */
    fun shouldAutoStraighten(tiltDegrees: Float, confidence: Float = 1f, minConfidence: Float = 0.12f): Boolean {
        if (confidence < minConfidence) return false
        val a = abs(tiltDegrees)
        return a in SAFE_MIN_ABS_DEG..SAFE_MAX_ABS_DEG
    }

    /**
     * 给出原图在 [degrees] 旋转下“未做放大补边时的中心最大无黑边轴对齐内接框”归一化尺寸比例（相对旋转后画布）。
     * 采用经典解析解：对 w×h 矩形旋转 α 后内部最大同比例无黑边缩进与中心对齐轴向安全域。
     */
    fun maxInscribedScaleInOriginal(width: Float, height: Float, degrees: Float): Float {
        if (width <= 0f || height <= 0f) return 1f
        val rad = Math.toRadians(abs(degrees).toDouble())
        val c = abs(cos(rad)).toFloat()
        val s = abs(sin(rad)).toFloat()
        if (s < 1e-4f) return 1f

        val longSide = maxOf(width, height)
        val shortSide = minOf(width, height)
        // 若长边在 ±45° 内且满足 sin(2α) 阈值，使用经典精确公式，否则用双约束安全缩进
        val cos2 = abs(cos(2.0 * rad)).toFloat()
        return if (shortSide >= longSide * 2f * s * c && cos2 > 1e-3f) {
            val x = (width * c - height * s) / cos2
            val y = (height * c - width * s) / cos2
            minOf(x / width, y / height).coerceIn(0.2f, 1f)
        } else {
            val inv = 1f / RotationMath.coverScale(width, height, degrees)
            inv.coerceIn(0.2f, 1f)
        }
    }

    /**
     * 旋转后“拉直放大(coverScale)”等效框中的最大安全中心内接框，确保边缘不过度拉伸裁失。
     */
    fun safeRectInRotatedCanvas(aspectRatio: Float, degrees: Float): NormalizedRect {
        val safeScale = maxInscribedScaleInOriginal(aspectRatio.coerceAtLeast(0.2f), 1f, degrees)
        val cover = RotationMath.coverScale(aspectRatio.coerceAtLeast(0.2f), 1f, degrees)
        // 当使用 coverScale 渲染时，全图 [0,1] 已经保证无黑边，仅返回受最小保留边长保护的推荐安全域
        val retain = (safeScale * cover).coerceIn(0.75f, 1f)
        val margin = (1f - retain) / 2f
        return NormalizedRect(margin, margin, 1f - margin, 1f - margin)
    }

    /** 将任意候选框夹紧进指定安全内接矩形 [safe]，保证旋转/裁切后不越界、无黑边。 */
    fun clampToSafeRect(candidate: NormalizedRect, safe: NormalizedRect): NormalizedRect {
        val l = candidate.left.coerceIn(safe.left, (safe.right - 0.1f).coerceAtLeast(safe.left))
        val t = candidate.top.coerceIn(safe.top, (safe.bottom - 0.1f).coerceAtLeast(safe.top))
        val r = candidate.right.coerceIn((l + 0.1f).coerceAtMost(safe.right), safe.right)
        val b = candidate.bottom.coerceIn((t + 0.1f).coerceAtMost(safe.bottom), safe.bottom)
        return NormalizedRect(l, t, r, b)
    }
}
