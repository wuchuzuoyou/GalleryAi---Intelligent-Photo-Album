package com.galleryai.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.galleryai.ui.settings.BottomBarPrefs
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.shapes.Capsule

/** 导航外壳、侧栏和回顶按钮共用同一组光学参数。 */
internal data class NavigationGlass(
    val colors: ColorScheme,
    val liquid: Boolean,
    val tweaks: BottomBarPrefs.Tweaks,
) {
    private val rim = colors.onSurface.copy(alpha = if (liquid) 0.16f else 0.09f)

    fun surface(
        backdrop: Backdrop?,
        refract: Boolean,
        lensGain: () -> Float = { 1f },
        layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    ): Modifier {
        val shape = Capsule()
        val opacity = if (liquid) {
            (tweaks.tintAlpha * 0.62f).coerceIn(0.23f, 0.62f)
        } else {
            (0.72f + (tweaks.tintAlpha - 0.58f) * 0.55f).coerceIn(0.52f, 0.90f)
        }
        val shadow = if (tweaks.shadowStrength > 0f) {
            Modifier.dropShadow(
                shape,
                Shadow(
                    radius = if (liquid) 13.dp else 8.dp,
                    color = Color.Black,
                    alpha = (if (liquid) 0.18f else 0.08f) * tweaks.shadowStrength,
                ),
            )
        } else Modifier
        if (backdrop == null) {
            return shadow.background(colors.surface, shape).border(0.5.dp, rim, shape)
        }
        val highlight = if (liquid) tweaks.highlight.coerceIn(0f, 1f) else 0.24f
        return shadow.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            layerBlock = layerBlock,
            effects = {
                if (liquid && tweaks.vibrancy) vibrancy()
                val blurRadius = tweaks.blurRadiusDp * if (liquid) 0.35f else 0.53f
                blur(blurRadius.dp.toPx())
                if (refract) {
                    val gain = lensGain()
                    if (liquid) {
                        lens(
                            (64f * tweaks.edgeFraction * 2f).dp.toPx() * gain,
                            (tweaks.refractionDp * 1.8f).dp.toPx() * gain,
                            chromaticAberration = tweaks.dispersion,
                        )
                    } else {
                        lens(12.dp.toPx() * gain, 14.dp.toPx() * gain)
                    }
                }
            },
            highlight = { Highlight.Default.copy(alpha = highlight) },
            shadow = null,
            innerShadow = if (liquid) {
                { InnerShadow(radius = 7.dp, color = Color.Black.copy(alpha = 0.24f), alpha = 0.36f) }
            } else null,
            onDrawSurface = {
                drawRect(colors.surface.copy(alpha = opacity))
                if (liquid) {
                    drawCenterVeil()
                    drawRect(
                        Brush.verticalGradient(
                            0f to Color.White.copy(alpha = 0.35f * highlight),
                            0.38f to Color.Transparent,
                            0.78f to Color.Transparent,
                            1f to Color.White.copy(alpha = 0.11f * highlight),
                        ),
                    )
                }
            },
        )
    }

    fun selection(
        backdrop: Backdrop?,
        refract: Boolean,
        press: () -> Float,
        contentAlpha: Float = 1f,
        layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    ): Modifier {
        val shape = Capsule()
        if (!liquid || backdrop == null) {
            return Modifier.background(
                colors.primary.copy(alpha = (if (liquid) 0.15f else 0.10f) * contentAlpha), shape,
            )
        }
        return Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            layerBlock = layerBlock,
            effects = {
                if (refract && tweaks.pillLensScale > 0f) {
                    val gain = lerp(0.50f, 1f, press()) * tweaks.pillLensScale
                    lens(12.dp.toPx() * gain, 16.dp.toPx() * gain, chromaticAberration = tweaks.dispersion)
                }
            },
            highlight = {
                Highlight.Default.copy(
                    alpha = lerp(0.26f, 0.80f, press()) * contentAlpha * tweaks.highlight.coerceIn(0f, 1f),
                )
            },
            shadow = null,
            onDrawSurface = {
                drawRect(colors.surface.copy(alpha = 0.44f))
                drawCenterVeil(contentAlpha)
                drawRect(colors.primary.copy(alpha = tweaks.pillTintAlpha * 0.52f * contentAlpha))
            },
        ).border(0.75.dp, Color.White.copy(alpha = tweaks.pillBorderAlpha * 0.45f * contentAlpha), shape)
    }

    /** 提高控件中心的对比度，渐变沿短轴展开，保留边缘的现场折射。 */
    private fun DrawScope.drawCenterVeil(alpha: Float = 1f) {
        val tint = colors.surface.copy(alpha = 0.43f * alpha)
        val stops = arrayOf(
            0f to Color.Transparent,
            0.25f to tint,
            0.75f to tint,
            1f to Color.Transparent,
        )
        val brush = if (size.width < size.height) {
            Brush.horizontalGradient(*stops)
        } else {
            Brush.verticalGradient(*stops)
        }
        drawRect(brush)
    }
}
