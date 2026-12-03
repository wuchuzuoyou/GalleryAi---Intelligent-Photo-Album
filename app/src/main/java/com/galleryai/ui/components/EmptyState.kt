package com.galleryai.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.galleryai.ui.theme.Space

/**
 * 空态插画(几何简笔,零资源、随主题着色):
 * 三张"照片卡"叠放 + 顶卡内一组山峦与太阳——比堆砌图标更安静耐看,
 * 也不用引入位图/SVG 资源(体积为零、深浅色自动适配)。
 */
@Composable
fun EmptyStateIllustration(
    modifier: Modifier = Modifier,
    size: Dp = 136.dp,
) {
    val accent = MaterialTheme.colorScheme.primary
    val neutral = MaterialTheme.colorScheme.onSurfaceVariant

    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cardW = w * 0.50f
        val cardH = h * 0.58f
        val radius = CornerRadius(w * 0.045f, w * 0.045f)

        fun cardTopLeft(cx: Float, cy: Float) = Offset(cx - cardW / 2f, cy - cardH / 2f)

        // 后两张(左右错开、半透明描边)
        rotate(-14f, Offset(w * 0.34f, h * 0.52f)) {
            val tl = cardTopLeft(w * 0.34f, h * 0.52f)
            drawRoundRect(neutral.copy(alpha = 0.05f), tl, Size(cardW, cardH), radius)
            drawRoundRect(neutral.copy(alpha = 0.22f), tl, Size(cardW, cardH), radius, style = Stroke(w * 0.012f))
        }
        rotate(12f, Offset(w * 0.66f, h * 0.50f)) {
            val tl = cardTopLeft(w * 0.66f, h * 0.50f)
            drawRoundRect(neutral.copy(alpha = 0.05f), tl, Size(cardW, cardH), radius)
            drawRoundRect(neutral.copy(alpha = 0.22f), tl, Size(cardW, cardH), radius, style = Stroke(w * 0.012f))
        }

        // 前卡:淡色填充 + 主色描边,内含简笔风景(太阳 + 山峦)
        val cx = w * 0.50f
        val cy = h * 0.48f
        rotate(-2f, Offset(cx, cy)) {
            val tl = cardTopLeft(cx, cy)
            drawRoundRect(Color.Transparent, tl, Size(cardW, cardH), radius)
            drawRoundRect(accent.copy(alpha = 0.06f), tl, Size(cardW, cardH), radius)
            drawRoundRect(accent.copy(alpha = 0.45f), tl, Size(cardW, cardH), radius, style = Stroke(w * 0.014f))

            // 太阳
            drawCircle(
                accent.copy(alpha = 0.55f),
                radius = cardW * 0.09f,
                center = Offset(tl.x + cardW * 0.70f, tl.y + cardH * 0.26f),
            )
            // 山峦(折线)
            val mountains = Path().apply {
                moveTo(tl.x + cardW * 0.08f, tl.y + cardH * 0.86f)
                lineTo(tl.x + cardW * 0.36f, tl.y + cardH * 0.50f)
                lineTo(tl.x + cardW * 0.54f, tl.y + cardH * 0.74f)
                lineTo(tl.x + cardW * 0.68f, tl.y + cardH * 0.58f)
                lineTo(tl.x + cardW * 0.92f, tl.y + cardH * 0.86f)
            }
            drawPath(mountains, accent.copy(alpha = 0.42f), style = Stroke(w * 0.016f))
        }
    }
}

/**
 * 统一空态:插画 + 标题 + 说明 + 可选动作(如建议关键词 chips)。
 * 全应用空态共用一套版式,避免各处文案与间距各自为政。
 */
@Composable
fun EmptyState(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Space.section),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        EmptyStateIllustration()
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = Space.l),
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = Space.s),
            )
        }
        action?.invoke()
    }
}
