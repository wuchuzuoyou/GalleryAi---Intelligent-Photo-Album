package com.galleryai.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.galleryai.composition.ui.icons.MiChevronUp
import com.kyant.backdrop.Backdrop

/** 回到顶部使用与照片导航相同的材质，并由导航宿主安排位置。 */
@Composable
internal fun GlassScrollTopButton(
    visible: Boolean,
    onClick: () -> Unit,
    backdrop: Backdrop?,
    glass: NavigationGlass,
    scrolling: Boolean,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 700f),
        label = "topButtonPress",
    )

    // bloom:0 = 刚进场(折射尚未长出来),1 = 完全在场
    val transition = updateTransition(visible, label = "topButtonPresence")
    val bloom by transition.animateFloat(
        transitionSpec = { tween(durationMillis = 420, easing = FastOutSlowInEasing) },
        label = "topButtonBloom",
    ) { if (it) 1f else 0f }
    val lensGain = (bloom * (1f + 0.6f * press)).coerceIn(0f, 1.6f)
    val iconRisePx = with(density) { 6.dp.toPx() }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(150, easing = FastOutSlowInEasing)) +
            scaleIn(
                initialScale = 0.62f,
                animationSpec = spring(dampingRatio = 0.55f, stiffness = 520f),
            ) +
            slideInVertically(
                animationSpec = spring(dampingRatio = 0.62f, stiffness = 460f),
                initialOffsetY = { it / 2 },
            ),
        exit = fadeOut(tween(120, easing = FastOutLinearInEasing)) +
            scaleOut(
                targetScale = 0.78f,
                animationSpec = tween(150, easing = FastOutLinearInEasing),
            ) +
            slideOutVertically(
                animationSpec = tween(150, easing = FastOutLinearInEasing),
                targetOffsetY = { it / 3 },
            ),
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .size(NavigationControlSize)
                .graphicsLayer {
                    // 按压缩放:0.92 而不是常见的 0.96 —— 玻璃有厚度,压得动才像实物
                    val s = 1f - 0.08f * press
                    scaleX = s
                    scaleY = s
                }
                .then(glass.surface(backdrop, !scrolling, lensGain = { lensGain }))
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    MiChevronUp,
                    contentDescription = "回到顶部",
                    tint = glass.colors.onSurface.copy(alpha = 0.9f),
                    modifier = Modifier
                        .size(24.dp)
                        .graphicsLayer {
                            // 图标随着 bloom 从下方 6dp 升到位:玻璃凝出来、箭头浮上来
                            translationY = (1f - bloom) * iconRisePx
                        },
                )
            }
        }
    }
}
