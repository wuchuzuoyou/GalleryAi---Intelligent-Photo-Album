package com.galleryai.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 「胶片」入口图标：一卷胶片的齿孔。
 *
 * 为什么不用 Material 图标：App 里没有现成的胶片图标，`Icons.Filled.Movie` 是"场记板/影片"
 * 语义（偏视频），而这里要表达的是**胶片模拟显影**。自绘 12 行更准：外框 + 上下两排齿孔 +
 * 中间一条感光带，任何尺寸下都清楚，也不受图标库版本影响。
 */
@Composable
fun FilmStripIcon(
    tint: Color,
    size: Dp = 17.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.085f).coerceAtLeast(1f)
        val radius = w * 0.16f
        // 外框
        drawRoundRect(
            color = tint,
            topLeft = Offset(stroke / 2f, stroke / 2f),
            size = Size(w - stroke, h - stroke),
            cornerRadius = CornerRadius(radius, radius),
            style = Stroke(width = stroke),
        )
        // 上下齿孔：各 3 个
        val holeW = w * 0.13f
        val holeH = h * 0.13f
        val gap = (w - holeW * 3f) / 4f
        val topY = h * 0.14f
        val botY = h - h * 0.14f - holeH
        for (i in 0 until 3) {
            val x = gap + i * (holeW + gap)
            drawRect(color = tint, topLeft = Offset(x, topY), size = Size(holeW, holeH))
            drawRect(color = tint, topLeft = Offset(x, botY), size = Size(holeW, holeH))
        }
        // 感光带：中间一条
        drawRoundRect(
            color = tint.copy(alpha = 0.55f),
            topLeft = Offset(w * 0.22f, h * 0.36f),
            size = Size(w * 0.56f, h * 0.28f),
            cornerRadius = CornerRadius(holeH * 0.4f, holeH * 0.4f),
        )
    }
}
