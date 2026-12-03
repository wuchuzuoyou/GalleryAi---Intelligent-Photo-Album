package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * M5 旋转拉直纯数学模块测试。
 * 约定与 Android Matrix.postRotate / Compose graphicsLayer.rotationZ 一致:
 * 正角度 = 顺时针,y 轴向下。
 */
class RotationMathTest {

    @Test
    fun `coverScale at straight angles matches theory`() {
        val w = 400f; val h = 300f
        // 0°/180°/360° 无需放大
        for (deg in listOf(0f, 180f, 360f, -180f)) {
            assertEquals("deg=$deg", 1f, RotationMath.coverScale(w, h, deg), 1e-4f)
        }
        // 90°/270°:旋转后包围盒为 (h,w),需放大 max(w/h, h/w) 才能盖住框
        val quarter = maxOf(w / h, h / w)
        assertEquals(quarter, RotationMath.coverScale(w, h, 90f), 1e-4f)
        assertEquals(quarter, RotationMath.coverScale(w, h, 270f), 1e-4f)
        // 方图任意 90° 倍数都精确覆盖
        assertEquals(1f, RotationMath.coverScale(300f, 300f, 90f), 1e-4f)
    }

    @Test
    fun `coverScale grows with angle and is symmetric`() {
        val w = 400f; val h = 300f
        val s10 = RotationMath.coverScale(w, h, 10f)
        val s20 = RotationMath.coverScale(w, h, 20f)
        val sM10 = RotationMath.coverScale(w, h, -10f)
        assertTrue("scale should grow: $s10 vs $s20", s20 > s10)
        assertEquals("±角度对称", s10, sM10, 1e-4f)
        assertTrue("scale >= 1 for non-square", s10 >= 1f)
        // 理论值:10° → (w·cos+h·sin)/w 与 (w·sin+h·cos)/h 的较大者
        val rad = Math.toRadians(10.0)
        val c = kotlin.math.cos(rad).toFloat(); val s = kotlin.math.sin(rad).toFloat()
        val expected = maxOf((w * c + h * s) / w, (w * s + h * c) / h)
        assertEquals("10° 理论值", expected, s10, 1e-4f)
    }

    @Test
    fun `rotatePointNorm keeps center fixed`() {
        val w = 640f; val h = 480f
        for (deg in listOf(-8f, -2f, 0f, 2f, 8f, 30f)) {
            val (x, y) = RotationMath.rotatePointNorm(0.5f, 0.5f, deg, w, h)
            assertEquals("center x deg=$deg", 0.5f, x, 1e-4f)
            assertEquals("center y deg=$deg", 0.5f, y, 1e-4f)
        }
    }

    @Test
    fun `rotatePointNorm clockwise moves top point right for positive angle`() {
        // 正角度(顺时针):画面顶部中心的点应向右移动
        val w = 400f; val h = 400f
        val (x, _) = RotationMath.rotatePointNorm(0.5f, 0.25f, 10f, w, h)
        assertTrue("top point should move right: x=$x", x > 0.5f)
    }

    @Test
    fun `rotateRectNorm contains rotated subject center`() {
        val w = 640f; val h = 480f
        val l = 0.3f; val t = 0.25f; val r = 0.7f; val b = 0.75f
        val (cx, cy) = RotationMath.rotatePointNorm(0.5f, 0.5f, 6f, w, h)
        val box = RotationMath.rotateRectNorm(l, t, r, b, 6f, w, h)
        assertTrue("center inside rotated box: $box",
            cx >= box[0] && cx <= box[2] && cy >= box[1] && cy <= box[3])
        assertTrue("box stays in frame",
            box[0] >= 0f && box[1] >= 0f && box[2] <= 1f && box[3] <= 1f)
    }

    @Test
    fun `rotateRectNorm at zero angle is identity`() {
        val box = RotationMath.rotateRectNorm(0.1f, 0.2f, 0.9f, 0.8f, 0f, 640f, 480f)
        assertTrue(
            floatArrayOf(0.1f, 0.2f, 0.9f, 0.8f).contentEquals(box)
        )
    }

    @Test
    fun `rotateMask preserves uniform mask and total mass approximately`() {
        val size = 16
        val uniform = FloatArray(size * size) { 0.7f }
        val out = RotationMath.rotateMask(uniform, size, 8f)
        assertEquals(size * size, out.size)
        assertTrue("uniform mask unchanged", out.all { abs(it - 0.7f) < 1e-6f })

        // 非均匀 mask:质量(总和)在旋转前后近似守恒(边界裁剪误差除外)
        val m = FloatArray(size * size) { i ->
            val x = i % size; val y = i / size
            if (x in 4..11 && y in 4..11) 1f else 0f
        }
        val rotated = RotationMath.rotateMask(m, size, 4f)
        val massBefore = m.sum()
        val massAfter = rotated.sum()
        assertTrue("mass roughly conserved: $massBefore vs $massAfter",
            abs(massBefore - massAfter) <= massBefore * 0.2f)
    }

    @Test
    fun `rotateMask at zero returns same instance`() {
        val m = FloatArray(256) { it / 256f }
        assertTrue(RotationMath.rotateMask(m, 16, 0f) === m)
    }
}
