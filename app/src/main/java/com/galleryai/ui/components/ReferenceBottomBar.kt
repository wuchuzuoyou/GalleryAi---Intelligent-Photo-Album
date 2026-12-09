// Adapted from Lyrico (https://github.com/Replica0110/Lyrico, Apache-2.0) —
// ui/components/library/ReferenceFloatingBar.kt, which is a port of Kifranei/Ella's
// floating reference bar. Ported onto GalleryAI's Kyant0 Backdrop pipeline with
// Material3 color mapping and GalleryAI's tab model (normal / multi-select modes).
package com.galleryai.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.galleryai.ui.components.liquid.DampedDragAnimation
import com.kyant.backdrop.Backdrop
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

private val ReferenceBarPadding = 4.dp
private val NavigationSlotHeight = NavigationControlSize - ReferenceBarPadding * 2
private val ReferenceBarTabMinWidth = 80.dp

internal fun navigationBarWidth(itemCount: Int): Dp =
    ReferenceBarTabMinWidth * itemCount + ReferenceBarPadding * 2

@Composable
internal fun ReferenceBottomBar(
    tabs: List<GlassTab>,
    selectedIndex: Int?,
    onSelect: (Int) -> Unit,
    backdrop: Backdrop?,
    glass: NavigationGlass,
    barWidth: Dp,
    scrolling: Boolean,
    morphing: Boolean,
    contentAlpha: Float,
) {
    val itemCount = tabs.size
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val refract = !scrolling && !morphing
    val animationScope = rememberCoroutineScope()
    var tabWidthPx by remember { mutableFloatStateOf(0f) }
    var totalWidthPx by remember { mutableFloatStateOf(0f) }
    val offsetAnimation = remember { Animatable(0f) }
    val rubberBandPx = with(density) { 4.dp.toPx() }
    val panelOffset by remember(rubberBandPx) {
        androidx.compose.runtime.derivedStateOf {
            if (totalWidthPx == 0f) 0f else {
                val fraction = (offsetAnimation.value / totalWidthPx).fastCoerceIn(-1f, 1f)
                rubberBandPx * fraction.sign * EaseOut.transform(abs(fraction))
            }
        }
    }
    val currentOnSelect by rememberUpdatedState(onSelect)
    class DragHolder { var instance: DampedDragAnimation? = null }
    val holder = remember { DragHolder() }
    val drag = remember(animationScope, itemCount, density, isLtr) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = (selectedIndex ?: 0).coerceIn(0, itemCount - 1).toFloat(),
            valueRange = 0f..(itemCount - 1).toFloat(),
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = 78f / 56f,
            canDrag = { offset ->
                val animation = holder.instance ?: return@DampedDragAnimation true
                if (tabWidthPx == 0f) return@DampedDragAnimation false
                val indicatorX = animation.value * tabWidthPx
                val padding = with(density) { 4.dp.toPx() }
                val globalX = if (isLtr) {
                    padding + indicatorX + offset.x
                } else {
                    totalWidthPx - padding - tabWidthPx - indicatorX + offset.x
                }
                globalX in 0f..totalWidthPx
            },
            onDragStarted = {},
            onDragStopped = {
                val targetIndex = targetValue.fastRoundToInt().fastCoerceIn(0, itemCount - 1)
                val targetValue = targetIndex.toFloat()
                if (this.targetValue != targetValue) animateToValue(targetValue)
                currentOnSelect(targetIndex)
                animationScope.launch {
                    offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
                }
            },
            onDrag = { _, dragAmount ->
                if (tabWidthPx > 0f) {
                    updateValue(
                        (targetValue + dragAmount.x / tabWidthPx * if (isLtr) 1f else -1f)
                            .fastCoerceIn(0f, (itemCount - 1).toFloat()),
                    )
                    animationScope.launch { offsetAnimation.snapTo(offsetAnimation.value + dragAmount.x) }
                }
            },
        ).also { holder.instance = it }
    }

    LaunchedEffect(selectedIndex) {
        selectedIndex ?: return@LaunchedEffect
        val targetValue = selectedIndex.coerceIn(0, itemCount - 1).toFloat()
        if (drag.targetValue != targetValue) drag.animateToValue(targetValue)
    }

    val selectIndex: (Int) -> Unit = remember(drag, itemCount) {
        { index ->
            val targetIndex = index.coerceIn(0, itemCount - 1)
            val targetValue = targetIndex.toFloat()
            if (drag.targetValue != targetValue) drag.animateToValue(targetValue)
            currentOnSelect(targetIndex)
        }
    }

    val interactiveHighlight = remember(animationScope, isLtr) {
        InteractiveHighlight(
            animationScope = animationScope,
            position = { size, _ ->
                Offset(
                    if (isLtr) (drag.value + 0.5f) * tabWidthPx + panelOffset
                    else size.width - (drag.value + 0.5f) * tabWidthPx + panelOffset,
                    size.height / 2f,
                )
            },
        )
    }
    val hasSelection = selectedIndex != null
    val showPressHighlight = glass.liquid && backdrop != null && hasSelection
    Box(
        modifier = Modifier
            .width(barWidth)
            .height(NavigationControlSize)
            .onGloballyPositioned { coordinates ->
                totalWidthPx = coordinates.size.width.toFloat()
                val paddingPx = with(density) { (ReferenceBarPadding * 2).toPx() }
                tabWidthPx = ((totalWidthPx - paddingPx) / itemCount).coerceAtLeast(0f)
            }
            .graphicsLayer { translationX = panelOffset }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .then(
                glass.surface(backdrop, refract, layerBlock = {
                    val width = size.width.coerceAtLeast(1f)
                    val amount = if (glass.liquid) 16.dp else 6.dp
                    val scale = lerp(1f, 1f + amount.toPx() / width, drag.pressProgress)
                    scaleX = scale
                    scaleY = scale
                }),
            )
            .then(if (showPressHighlight) interactiveHighlight.modifier else Modifier)
            .padding(ReferenceBarPadding),
        contentAlignment = Alignment.CenterStart,
    ) {
        val indicator = Modifier
            .graphicsLayer {
                val offset = drag.value * tabWidthPx
                translationX = if (isLtr) offset else -offset
            }
            .height(NavigationSlotHeight)
            .width(with(density) { tabWidthPx.toDp() })

        if (hasSelection && tabWidthPx > 0f) {
            // 图标和标签单独绘制；透镜只采样照片背景。
            Box(
                indicator
                    .alpha(contentAlpha)
                    .then(
                        glass.selection(
                            backdrop, refract, press = { drag.pressProgress },
                            layerBlock = {
                                scaleX = drag.scaleX
                                scaleY = drag.scaleY
                                val velocity = drag.velocity / 10f
                                scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                                scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                            },
                        ),
                    ),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().fillMaxHeight().selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEachIndexed { index, tab ->
                ReferenceBarItem(
                    tab = tab,
                    selected = index == selectedIndex,
                    contentAlpha = contentAlpha,
                    onSelect = { selectIndex(index) },
                )
            }
        }

        if (hasSelection && tabWidthPx > 0f && backdrop != null && !morphing) {
            // 命中区仍随选中背景移动，图标层不参加光学采样。
            Box(
                indicator
                    .then(if (showPressHighlight) interactiveHighlight.gestureModifier else Modifier)
                    .then(drag.modifier),
            )
        }
    }
}

@Composable
private fun RowScope.ReferenceBarItem(
    tab: GlassTab,
    selected: Boolean,
    contentAlpha: Float,
    onSelect: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp)
            .fillMaxHeight()
            .weight(1f)
            .clip(CircleShape)
            .selectable(
                selected = selected,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Tab,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onSelect()
                },
            )
            .semantics { contentDescription = tab.label },
        contentAlignment = Alignment.Center,
    ) {
        NavigationTabContent(tab, selected, contentAlpha)
    }
}

@Composable
internal fun NavigationTabContent(
    tab: GlassTab,
    selected: Boolean,
    contentAlpha: Float,
) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    Column(
        modifier = Modifier.alpha(contentAlpha).clearAndSetSemantics {},
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(20.dp).offset(y = 0.5.dp),
            contentAlignment = Alignment.Center,
        ) { tab.icon(selected) }
        Text(
            text = tab.label,
            color = if (selected) {
                onSurface
            } else {
                onSurface.copy(alpha = 0.60f)
            },
            style = TextStyle(
                fontSize = 10.5.sp,
                lineHeight = 11.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            maxLines = 1,
            modifier = Modifier.offset(y = (-0.5).dp),
        )
    }
}
