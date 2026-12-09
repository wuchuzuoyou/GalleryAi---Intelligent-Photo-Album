package com.galleryai.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** 轻薄胶囊底栏高 54dp，与 iOS 26 分离式悬浮底座及侧边握持栏统一尺寸。 */
internal val NavigationControlSize = 54.dp
private val RailWidth = NavigationControlSize
private val RailSlot = 56.dp
private val RailMargin = 12.dp
private val DockGap = 10.dp
private const val RAIL_CENTER_FRACTION = 0.67f
private val TravelArc = 14.dp

/**
 * 自适应悬浮玻璃底栏宿主：
 * - 常规水平形态（`grip = CENTER`）：支持主胶囊 + 右侧分离式圆形功能键（如搜索 `🔍`）的 iOS 26 双岛排布；
 * - 多选形态（`detachedTab = null`）：单胶囊居中承载批量动作；
 * - 自适应侧边握持（`grip = LEFT / RIGHT`）：流畅收缩成圆球沿弧线滑至侧边展开为竖栏，并入全部入口。
 */
@Composable
internal fun AdaptiveBottomBar(
    tabs: List<GlassTab>,
    selectedIndex: Int?,
    onSelect: (Int) -> Unit,
    grip: BarGrip,
    backdrop: Backdrop?,
    glass: NavigationGlass,
    scrolling: Boolean,
    showScrollTop: Boolean,
    onScrollTop: () -> Unit,
    modifier: Modifier = Modifier,
    detachedTab: GlassTab? = null,
    detachedSelected: Boolean = false,
    onSelectDetached: () -> Unit = {},
) {
    if (tabs.isEmpty()) return
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val insets = WindowInsets.safeDrawing.asPaddingValues()
        val direction = LocalLayoutDirection.current
        val leftInset = insets.calculateLeftPadding(direction)
        val rightInset = insets.calculateRightPadding(direction)
        val bottomInset = insets.calculateBottomPadding()
        val bottomMargin = 12.dp
        val barHeight = NavigationControlSize
        val safeWidth = (maxWidth - leftInset - rightInset).coerceAtLeast(0.dp)
        val hasDetached = detachedTab != null
        val detachedWidth = if (hasDetached) barHeight + DockGap else 0.dp
        val barWidthDp = navigationBarWidth(tabs.size).coerceAtMost((safeWidth - detachedWidth).coerceAtLeast(0.dp))
        val totalDockWidthDp = barWidthDp + detachedWidth
        if (barWidthDp <= 0.dp) return@BoxWithConstraints

        val railTabs = remember(tabs, detachedTab) {
            if (detachedTab != null) tabs + detachedTab else tabs
        }
        val railSelectedIndex = when {
            detachedTab != null && detachedSelected -> tabs.size
            else -> selectedIndex
        }

        val railTop = insets.calculateTopPadding() + RailMargin
        val railBottom = maxHeight - bottomInset - bottomMargin - NavigationControlSize - RailMargin
        val railSpace = (railBottom - railTop).coerceAtLeast(0.dp)
        val vertical = grip != BarGrip.CENTER && railSpace >= 46.dp * railTabs.size + 8.dp &&
            safeWidth >= RailWidth + RailMargin * 2
        val railHeightDp = (RailSlot * railTabs.size + 8.dp).coerceAtMost(railSpace).coerceAtLeast(barHeight)
        val topButtonMargin = if (!vertical &&
            (safeWidth - totalDockWidthDp) / 2 < NavigationControlSize + RailMargin + 8.dp
        ) bottomMargin + barHeight + 8.dp else bottomMargin

        val dockWpx = with(density) { totalDockWidthDp.toPx() }
        val barHpx = with(density) { barHeight.toPx() }
        val railWpx = with(density) { RailWidth.toPx() }
        val arcPx = with(density) { TravelArc.toPx() }

        val centerX = with(density) { (leftInset + safeWidth / 2).toPx() }
        val centerY = with(density) { (maxHeight - bottomInset - bottomMargin - barHeight / 2).toPx() }
        val leftCx = with(density) { (leftInset + RailMargin + RailWidth / 2).toPx() }
        val rightCx = with(density) { (maxWidth - rightInset - RailMargin - RailWidth / 2).toPx() }
        val minRailCenter = railTop + railHeightDp / 2
        val maxRailCenter = (railBottom - railHeightDp / 2).coerceAtLeast(minRailCenter)
        val railCy = with(density) {
            (maxHeight * RAIL_CENTER_FRACTION).coerceIn(minRailCenter, maxRailCenter).toPx()
        }

        val collapse = remember { Animatable(0f) }
        val travel = remember { Animatable(0f) }
        val expand = remember { Animatable(0f) }
        val sideFrac = remember { Animatable(if (grip == BarGrip.RIGHT) 1f else 0f) }

        LaunchedEffect(grip) {
            when (grip) {
                BarGrip.RIGHT -> sideFrac.animateTo(1f, spring(0.85f, 380f))
                BarGrip.LEFT -> sideFrac.animateTo(0f, spring(0.85f, 380f))
                BarGrip.CENTER -> Unit
            }
        }

        LaunchedEffect(vertical) {
            if (vertical) {
                collapse.animateTo(1f, tween(180, easing = FastOutSlowInEasing))
                travel.animateTo(1f, tween(320, easing = FastOutSlowInEasing))
                expand.animateTo(1f, tween(260, easing = FastOutSlowInEasing))
            } else {
                expand.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
                travel.animateTo(0f, tween(280, easing = FastOutSlowInEasing))
                collapse.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
            }
        }

        val c = collapse.value
        val t = travel.value
        val e = expand.value

        val cx = centerX + (lerp(leftCx, rightCx, sideFrac.value) - centerX) * t
        val cy = lerp(centerY, railCy, t) - arcPx * sin(PI.toFloat() * t)
        val railHeightNow = barHeight + (railHeightDp - barHeight) * e
        val railHpx = with(density) { railHeightNow.toPx() }

        if (t <= 0f) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DockGap),
                modifier = Modifier
                    .absoluteOffset {
                        IntOffset(
                            (cx - dockWpx / 2f).roundToInt(),
                            (cy - barHpx / 2f).roundToInt(),
                        )
                    }
                    .graphicsLayer {
                        transformOrigin = TransformOrigin.Center
                        scaleX = (dockWpx + (railWpx - dockWpx) * c) / dockWpx
                        scaleY = 1f
                    },
            ) {
                ReferenceBottomBar(
                    tabs = tabs,
                    selectedIndex = selectedIndex,
                    onSelect = onSelect,
                    backdrop = backdrop,
                    glass = glass,
                    barWidth = barWidthDp,
                    scrolling = scrolling,
                    morphing = c > 0.001f,
                    contentAlpha = (1f - c / 0.55f).coerceIn(0f, 1f),
                )
                if (detachedTab != null) {
                    DetachedCircleTabButton(
                        tab = detachedTab,
                        selected = detachedSelected,
                        onSelect = onSelectDetached,
                        backdrop = backdrop,
                        glass = glass,
                        scrolling = scrolling,
                        morphing = c > 0.001f,
                        contentAlpha = (1f - c / 0.55f).coerceIn(0f, 1f),
                    )
                }
            }
        }

        if (t > 0f) {
            VerticalGlassBar(
                tabs = railTabs,
                selectedIndex = railSelectedIndex,
                onSelect = { idx ->
                    if (detachedTab != null && idx == tabs.size) onSelectDetached() else onSelect(idx)
                },
                backdrop = backdrop,
                glass = glass,
                scrolling = scrolling,
                width = RailWidth,
                height = railHeightNow,
                contentAlpha = ((e - 0.5f) / 0.5f).coerceIn(0f, 1f),
                morphing = e < 0.999f,
                modifier = Modifier.absoluteOffset {
                    IntOffset(
                        (cx - railWpx / 2f).roundToInt(),
                        (cy - railHpx / 2f).roundToInt(),
                    )
                },
            )
        }

        val endInset = if (direction == LayoutDirection.Ltr) rightInset else leftInset
        GlassScrollTopButton(
            visible = showScrollTop,
            onClick = onScrollTop,
            backdrop = backdrop,
            glass = glass,
            scrolling = scrolling,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = endInset + RailMargin, bottom = bottomInset + topButtonMargin),
        )
    }
}

@Composable
private fun DetachedCircleTabButton(
    tab: GlassTab,
    selected: Boolean,
    onSelect: () -> Unit,
    backdrop: Backdrop?,
    glass: NavigationGlass,
    scrolling: Boolean,
    morphing: Boolean,
    contentAlpha: Float,
) {
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 700f),
        label = "detachedTabScale",
    )
    val refract = !scrolling && !morphing
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(NavigationControlSize)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .then(glass.surface(backdrop, refract))
            .clip(CircleShape)
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onSelect()
                },
            )
            .semantics { contentDescription = tab.label },
    ) {
        if (selected || pressed) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(4.dp)
                    .alpha(contentAlpha)
                    .then(glass.selection(backdrop, refract, { if (pressed) 1f else 0f }, contentAlpha)),
            )
        }
        Box(
            modifier = Modifier
                .size(22.dp)
                .alpha(contentAlpha),
            contentAlignment = Alignment.Center,
        ) {
            tab.icon(selected)
        }
    }
}

/** 侧边导航使用与横栏相同的玻璃外壳。 */
@Composable
private fun VerticalGlassBar(
    tabs: List<GlassTab>,
    selectedIndex: Int?,
    onSelect: (Int) -> Unit,
    backdrop: Backdrop?,
    glass: NavigationGlass,
    scrolling: Boolean,
    width: Dp,
    height: Dp,
    contentAlpha: Float,
    morphing: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(width, height)
            .then(glass.surface(backdrop, !scrolling && !morphing))
            .clip(CircleShape)
            .padding(4.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            tabs.forEachIndexed { index, tab ->
                RailItem(
                    index = index,
                    tab = tab,
                    selected = index == selectedIndex,
                    onSelect = onSelect,
                    contentAlpha = contentAlpha,
                    backdrop = backdrop,
                    glass = glass,
                    refracted = !scrolling && !morphing,
                )
            }
        }
    }
}

/** 竖栏与横栏共享图标和标签的层级。 */
@Composable
private fun ColumnScope.RailItem(
    index: Int,
    tab: GlassTab,
    selected: Boolean,
    onSelect: (Int) -> Unit,
    contentAlpha: Float,
    backdrop: Backdrop?,
    glass: NavigationGlass,
    refracted: Boolean,
) {
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bubbleScale by animateFloatAsState(
        targetValue = if (pressed) 1.08f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 900f),
        label = "railBubble",
    )
    val active = selected || pressed
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .clip(CircleShape)
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onSelect(index)
                },
            )
            .semantics { contentDescription = tab.label },
        contentAlignment = Alignment.Center,
    ) {
        if (active) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .graphicsLayer {
                        scaleX = bubbleScale
                        scaleY = bubbleScale
                    }
                    .then(glass.selection(backdrop, refracted, { if (pressed) 1f else 0f }, contentAlpha)),
            )
        }
        NavigationTabContent(tab, selected, contentAlpha)
    }
}
