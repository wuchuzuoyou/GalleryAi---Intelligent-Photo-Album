package com.galleryai.composition.engine

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 旋转拉直(M5)纯数学模块:与 Android `Matrix.postRotate` / Compose
 * `graphicsLayer.rotationZ` 同约定——**正角度 = 顺时针**,y 轴向下。
 *
 * 旋转模型与小米相册拉直一致:**画面框固定,内容绕中心旋转并整体放大
 * coverScale 倍,保证四角无空**。所有坐标口径均为"框归一化坐标",
 * 内容变换后的主体位置/裁剪评分都走这里,单测可覆盖。
 */
object RotationMath {

    /**
     * 内容旋转 [degrees] 后仍完全覆盖 w×h 框所需的最小放大倍数。
     * 旋转后包围盒为 (w·|cos|+h·|sin|) × (w·|sin|+h·|cos|),
     * 两维分别除以 w、h 取较大者。0°/90° 精确无损覆盖。
     */
    fun coverScale(w: Float, h: Float, degrees: Float): Float {
        val rad = Math.toRadians(degrees.toDouble())
        val c = abs(cos(rad)).toFloat()
        val s = abs(sin(rad)).toFloat()
        val sx = (w * c + h * s) / w
        val sy = (w * s + h * c) / h
        return maxOf(sx, sy)
    }

    /**
     * 框内归一化点 (x,y) 经"绕中心旋转 [degrees] + 放大 coverScale"后的新归一化坐标。
     * 纯前向变换,主体中心/主体框四角都用它。
     */
    fun rotatePointNorm(
        x: Float, y: Float, degrees: Float, w: Float, h: Float,
    ): Pair<Float, Float> {
        if (abs(degrees) < 1e-3f) return x to y
        val s = coverScale(w, h, degrees)
        val rad = Math.toRadians(degrees.toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val px = (x * w) - cx
        val py = (y * h) - cy
        val rx = px * cosA - py * sinA
        val ry = px * sinA + py * cosA
        return ((cx + rx * s) / w).coerceIn(0f, 1f) to ((cy + ry * s) / h).coerceIn(0f, 1f)
    }

    /**
     * 归一化框四角经旋转后的外接框(归一化)。主体框变换用:
     * 旋转后取 corners 的 min/max,保证新框仍完整包住主体。
     * 返回 [left, top, right, bottom]。
     */
    fun rotateRectNorm(
        left: Float, top: Float, right: Float, bottom: Float,
        degrees: Float, w: Float, h: Float,
    ): FloatArray {
        val corners = sequenceOf(
            rotatePointNorm(left, top, degrees, w, h),
            rotatePointNorm(right, top, degrees, w, h),
            rotatePointNorm(left, bottom, degrees, w, h),
            rotatePointNorm(right, bottom, degrees, w, h),
        )
        var l = 1f; var t = 1f; var r = 0f; var b = 0f
        for ((x, y) in corners) {
            l = minOf(l, x); t = minOf(t, y)
            r = maxOf(r, x); b = maxOf(b, y)
        }
        return floatArrayOf(l, t, r, b)
    }

    /**
     * size×size 置信掩码随画面旋转:对每个输出格心做**逆变换**采样源掩码
     * (最近邻)。mask 与画面同比例缩放,方阵下归一化坐标即像素坐标。
     */
    fun rotateMask(mask: FloatArray, size: Int, degrees: Float): FloatArray {
        if (abs(degrees) < 1e-3f || size <= 0) return mask
        val out = FloatArray(mask.size)
        val s = coverScale(size.toFloat(), size.toFloat(), degrees)
        val invScale = 1f / s
        val rad = Math.toRadians(-degrees.toDouble())   // 逆变换用 -θ
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        val c = size / 2f
        for (j in 0 until size) {
            val qy = j + 0.5f - c
            for (i in 0 until size) {
                val qx = i + 0.5f - c
                val px = qx * cosA - qy * sinA
                val py = qx * sinA + qy * cosA
                val sx = ((px * invScale + c).toInt()).coerceIn(0, size - 1)
                val sy = ((py * invScale + c).toInt()).coerceIn(0, size - 1)
                out[j * size + i] = mask[sy * size + sx]
            }
        }
        return out
    }
}
