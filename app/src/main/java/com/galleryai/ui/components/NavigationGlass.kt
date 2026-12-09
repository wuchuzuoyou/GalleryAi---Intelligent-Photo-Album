package com.galleryai.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.dp
import com.galleryai.ui.settings.BottomBarPrefs
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.shapes.Capsule

/**
 * 导航外壳、搜索圆键、侧栏与回顶按钮共用的一套光学材质管线。
 *
 * - 轻玻璃（`liquid = false`）：高透亮磨砂高斯模糊，零透镜形变、零内阴影灰边，
 *   配合高对比实体白/深灰选中药丸；
 * - 强液态玻璃（`liquid = true`）：iOS 26 式高透珠光液体胶囊，顶部镜面高光与洁净亮色内边缘，
 *   静止时不糊字、按压/拖动时呈现立体边缘折射。
 */
internal data class NavigationGlass(
    val colors: ColorScheme,
    val liquid: Boolean,
    val tweaks: BottomBarPrefs.Tweaks,
) {
    private val dark: Boolean = colors.surface.luminance() < 0.5f

    private fun rimBrush(strength: Float = 1f): Brush = if (dark) {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.24f * strength),
            0.5f to Color.White.copy(alpha = 0.08f * strength),
            1f to Color.White.copy(alpha = 0.04f * strength),
        )
    } else {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.85f * strength),
            0.45f to Color.Black.copy(alpha = 0.05f * strength),
            1f to Color.Black.copy(alpha = 0.09f * strength),
        )
    }

    fun surface(
        backdrop: Backdrop?,
        refract: Boolean,
        lensGain: () -> Float = { 1f },
        layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    ): Modifier {
        val shape = Capsule()
        val baseTint = if (dark) Color(0xFF141418) else Color(0xFFF6F8FC)
        val opacity = if (liquid) {
            if (dark) {
                (tweaks.tintAlpha * 0.68f).coerceIn(0.32f, 0.54f)
            } else {
                // 保持高透光学玻璃感,让下方照片色彩自然折射进胶囊(避免泛白不透)
                (tweaks.tintAlpha * 0.66f).coerceIn(0.32f, 0.52f)
            }
        } else {
            if (dark) {
                (0.62f + (tweaks.tintAlpha - 0.58f) * 0.35f).coerceIn(0.48f, 0.78f)
            } else {
                (0.66f + (tweaks.tintAlpha - 0.58f) * 0.35f).coerceIn(0.50f, 0.82f)
            }
        }
        val shadow = if (tweaks.shadowStrength > 0f) {
            Modifier.dropShadow(
                shape,
                Shadow(
                    radius = if (liquid) 18.dp else 14.dp,
                    color = Color.Black,
                    alpha = (if (dark) 0.34f else if (liquid) 0.14f else 0.10f) * tweaks.shadowStrength,
                ),
            )
        } else Modifier

        if (backdrop == null) {
            return shadow
                .background(baseTint.copy(alpha = 0.88f), shape)
                .border(0.75.dp, rimBrush(), shape)
        }

        val hl = tweaks.highlight.coerceIn(0f, 1.35f)
        return shadow
            .drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                layerBlock = layerBlock,
                effects = {
                    if (tweaks.vibrancy) vibrancy()
                    val blurRadius = if (liquid) tweaks.blurRadiusDp * 0.78f else tweaks.blurRadiusDp * 1.05f
                    blur(blurRadius.dp.toPx())
                    if (liquid && refract) {
                        val gain = lensGain()
                        lens(
                            (46f * tweaks.edgeFraction * 2.2f).dp.toPx() * gain,
                            (tweaks.refractionDp * 1.40f).dp.toPx() * gain,
                            chromaticAberration = tweaks.dispersion,
                        )
                    }
                },
                highlight = {
                    Highlight.Default.copy(
                        alpha = if (liquid) (0.72f * hl).coerceIn(0f, 1f) else if (dark) 0.24f else 0.45f,
                    )
                },
                shadow = null,
                innerShadow = if (liquid) {
                    {
                        InnerShadow(
                            radius = 4.dp,
                            color = Color.White.copy(alpha = if (dark) 0.22f else 0.68f),
                            alpha = 1f,
                        )
                    }
                } else null,
                onDrawSurface = {
                    drawRect(baseTint.copy(alpha = opacity))
                    if (liquid) {
                        drawRect(
                            Brush.verticalGradient(
                                0f to Color.White.copy(alpha = (if (dark) 0.16f else 0.48f) * hl),
                                0.32f to Color.White.copy(alpha = if (dark) 0.03f else 0.08f),
                                0.78f to Color.Transparent,
                                1f to Color.White.copy(alpha = (if (dark) 0.07f else 0.22f) * hl),
                            ),
                        )
                    }
                },
            )
            .border(0.85.dp, rimBrush(if (liquid) 1.15f else 0.85f), shape)
    }

    fun selection(
        backdrop: Backdrop?,
        refract: Boolean,
        press: () -> Float,
        contentAlpha: Float = 1f,
        layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    ): Modifier {
        val shape = Capsule()
        val pillTint = if (dark) {
            Color.White.copy(alpha = (if (liquid) 0.17f else 0.15f) * contentAlpha)
        } else {
            // 中性高透玻璃内胶囊:摒弃大面积实心蓝色底块,用晶莹微暗/高光玻璃片突出选中项
            Color.White.copy(alpha = (if (liquid) 0.46f else 0.72f) * contentAlpha)
        }
        val pillDepth = if (dark) {
            Color.White.copy(alpha = 0.04f * contentAlpha)
        } else {
            Color.Black.copy(alpha = (if (liquid) 0.065f else 0.055f) * contentAlpha)
        }
        val pillBorderBrush = if (dark) {
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.34f * contentAlpha),
                1f to Color.White.copy(alpha = 0.08f * contentAlpha),
            )
        } else {
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.86f * contentAlpha),
                0.6f to Color.Black.copy(alpha = 0.06f * contentAlpha),
                1f to Color.Black.copy(alpha = 0.10f * contentAlpha),
            )
        }
        val pillLift = Modifier.dropShadow(
            shape,
            Shadow(
                radius = if (liquid) 7.dp else 5.dp,
                color = Color.Black,
                alpha = (if (dark) 0.28f else 0.08f) * contentAlpha,
            ),
        )

        if (!liquid || backdrop == null) {
            return pillLift
                .background(pillTint, shape)
                .background(pillDepth, shape)
                .border(0.65.dp, pillBorderBrush, shape)
        }

        return pillLift
            .drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                layerBlock = layerBlock,
                effects = {
                    val p = press()
                    if (tweaks.vibrancy) vibrancy()
                    blur(8.dp.toPx())
                    // 静止保持轻量边缘光学折射(0.35),按压/拖拽放大至 1.0,始终呈现立体液体透镜感
                    if (refract && tweaks.pillLensScale > 0f) {
                        val gain = (0.35f + 0.65f * p) * tweaks.pillLensScale
                        lens(
                            11.dp.toPx() * gain,
                            15.dp.toPx() * gain,
                            chromaticAberration = tweaks.dispersion,
                        )
                    }
                },
                highlight = {
                    Highlight.Default.copy(
                        alpha = (0.48f + 0.42f * press()) * contentAlpha * tweaks.highlight.coerceIn(0f, 1.2f),
                    )
                },
                shadow = null,
                innerShadow = {
                    InnerShadow(
                        radius = 2.5.dp,
                        color = Color.White.copy(alpha = (if (dark) 0.24f else 0.72f) * contentAlpha),
                        alpha = 1f,
                    )
                },
                onDrawSurface = {
                    drawRect(pillTint)
                    drawRect(pillDepth)
                    drawRect(
                        Brush.verticalGradient(
                            0f to Color.White.copy(alpha = (if (dark) 0.14f else 0.42f) * contentAlpha),
                            0.45f to Color.Transparent,
                            1f to Color.White.copy(alpha = (if (dark) 0.04f else 0.10f) * contentAlpha),
                        ),
                    )
                },
            )
            .border(0.75.dp, pillBorderBrush, shape)
    }
}
