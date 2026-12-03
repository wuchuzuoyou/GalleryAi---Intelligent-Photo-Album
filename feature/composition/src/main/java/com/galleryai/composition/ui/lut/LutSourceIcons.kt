package com.galleryai.composition.ui.lut

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 推荐来源图标(方案 §6):本地 / AI 两种来源各有一枚形状与配色都独立的矢量小图标,
 * 供影调面板与构图分析页共用——同一套视觉语言,用户在哪里看到都认得。
 *
 * - 本地匹配 = 光圈(六边形线框 + 中心实心点),语义「画像 × 规则锁定」;
 * - AI 视角 = 星芒(四尖 sparkle),语义「模型读图后的判断」。
 */
val AI_ACCENT = Color(0xFF3FBF9F)

/** 本地推荐图标:相机光圈(六边形线框 + 中心实心点)。 */
@Composable
fun LocalMatchIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 12.dp,
) {
    Canvas(modifier.size(size)) {
        val c = this.size.minDimension / 2f
        val r = c * 0.86f
        val path = Path()
        for (i in 0 until 6) {
            val a = Math.toRadians((-90 + i * 60).toDouble())
            val x = c + (r * kotlin.math.cos(a)).toFloat()
            val y = c + (r * kotlin.math.sin(a)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        drawPath(path, color, style = Stroke(width = this.size.minDimension * 0.12f))
        drawCircle(color, radius = c * 0.24f)
    }
}

/** AI 推荐图标:四尖星芒(经典 sparkle)。 */
@Composable
fun AiSparkIcon(
    color: Color = AI_ACCENT,
    modifier: Modifier = Modifier,
    size: Dp = 12.dp,
) {
    Canvas(modifier.size(size)) {
        val c = this.size.minDimension / 2f
        val r = c * 0.95f
        val inR = r * 0.30f
        val path = Path().apply {
            moveTo(c, c - r)
            quadraticBezierTo(c + inR, c - inR, c + r, c)
            quadraticBezierTo(c + inR, c + inR, c, c + r)
            quadraticBezierTo(c - inR, c + inR, c - r, c)
            quadraticBezierTo(c - inR, c - inR, c, c - r)
            close()
        }
        drawPath(path, color)
    }
}

/**
 * MIUI 风格 AI 功能图标(MIUI/HyperOS 的 AI 入口视觉语言):
 * 彩色圆角方形底 + 居中白色四尖星芒——与系统里「AI 魔法消除 / AI 写真」一类
 * 功能图标同构,用户一眼认出"这是 AI 功能",而不是普通装饰。
 * 用于影调推荐卡片上的「AI 分析」按钮。
 */
@Composable
fun MiuiAiIcon(
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    color: Color = AI_ACCENT,
) {
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension
        val corner = s * 0.30f
        drawRoundRect(
            color = color,
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner, corner),
        )
        val c = s / 2f
        val sr = s * 0.27f
        val inR = sr * 0.30f
        val path = Path().apply {
            moveTo(c, c - sr)
            quadraticBezierTo(c + inR, c - inR, c + sr, c)
            quadraticBezierTo(c + inR, c + inR, c, c + sr)
            quadraticBezierTo(c - inR, c + inR, c - sr, c)
            quadraticBezierTo(c - inR, c - inR, c, c - sr)
            close()
        }
        drawPath(path, Color.White)
    }
}

/**
 * 对比图标(左半实心 + 整圆描边):before/after 对照的标准符号。
 * 用于影调面板的「按住对比原图」按钮。
 */
@Composable
fun CompareIcon(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 12.dp,
) {
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension
        val c = s / 2f
        val r = c * 0.86f
        val topLeft = androidx.compose.ui.geometry.Offset(c - r, c - r)
        val box = androidx.compose.ui.geometry.Size(r * 2f, r * 2f)
        drawArc(
            color = color,
            startAngle = 90f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = topLeft,
            size = box,
        )
        drawCircle(color, radius = r, style = Stroke(width = s * 0.12f))
    }
}
