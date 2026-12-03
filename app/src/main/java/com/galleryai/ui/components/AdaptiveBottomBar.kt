package com.galleryai.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/** 横栏高 64dp(与 ReferenceBottomBar 内部一致)。 */
internal val NavigationControlSize = 64.dp
/** 竖栏宽 64dp = 横栏高,形变时"宽度"这一维不需变化,视觉上就是同一个胶囊转了个方向。 */
private val RailWidth = NavigationControlSize
/** 竖栏的理想槽高，空间不足时收至 48dp。 */
private val RailSlot = 64.dp
/** 贴边留白:与横栏握持版一致。 */
private val RailMargin = 12.dp
/** 竖栏中心落在屏高的这一比例处。
 *  vc187 首版取 0.62,真机看下来偏上(手要往上够),vc187.1 下调到 0.67:
 *  竖栏中心 612dp、底边约在屏高 78%,仍在拇指自然覆盖区内,
 *  且与固定在屏底 16dp 的「回到顶部」按钮保持 ~160dp 间距,不重叠。 */
private const val RAIL_CENTER_FRACTION = 0.67f
/** 球体横移时的上抛弧高。纯直线平移像滑轨,给一点抬升才有"被甩过去"的重量。 */
private val TravelArc = 14.dp

/**
 * 自适应握持底栏宿主(vc187)。
 *
 * 横栏与竖栏是两套内容布局,但共用同一块玻璃:形变按
 * **缩成圆球 → 沿弧线横移到侧边 → 向上展开成竖栏** 三段进行,反向则倒序。
 * 圆球是两种形态的公共中间态 —— 横栏缩到 64dp 时与竖栏的初始高度完全一致,
 * 所以交接帧上像素重合,不会出现"跳一下"。
 *
 * 为什么横栏缩小时用 `graphicsLayer` 缩放、竖栏展开时用**真实高度**:
 * 前者在缩到 1/4 宽时内容已淡出,缩放不会露出破绽且省一次逐帧重排;
 * 后者内容是在展开过程中淡入的,真实高度能让每一格的间距长出来而不是被压扁。
 * 缩放期间 lens 折射会被非等比压扁,故形态变化时与滚动同理暂时跳过 lens([morphing])。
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
) {
    if (tabs.isEmpty()) return
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val insets = WindowInsets.safeDrawing.asPaddingValues()
        val direction = LocalLayoutDirection.current
        val leftInset = insets.calculateLeftPadding(direction)
        val rightInset = insets.calculateRightPadding(direction)
        val bottomInset = insets.calculateBottomPadding()
        val bottomMargin = 16.dp
        val barHeight = NavigationControlSize
        val safeWidth = (maxWidth - leftInset - rightInset).coerceAtLeast(0.dp)
        val barWidthDp = navigationBarWidth(tabs.size).coerceAtMost(safeWidth)
        if (barWidthDp <= 0.dp) return@BoxWithConstraints

        val railTop = insets.calculateTopPadding() + RailMargin
        val railBottom = maxHeight - bottomInset - bottomMargin - NavigationControlSize - RailMargin
        val railSpace = (railBottom - railTop).coerceAtLeast(0.dp)
        val vertical = grip != BarGrip.CENTER && railSpace >= 48.dp * tabs.size + 8.dp &&
            safeWidth >= RailWidth + RailMargin * 2
        val railHeightDp = (RailSlot * tabs.size + 8.dp).coerceAtMost(railSpace).coerceAtLeast(barHeight)
        val topButtonMargin = if (!vertical &&
            (safeWidth - barWidthDp) / 2 < NavigationControlSize + RailMargin + 8.dp
        ) bottomMargin + barHeight + 8.dp else bottomMargin
        val barWpx = with(density) { barWidthDp.toPx() }
        val barHpx = with(density) { barHeight.toPx() }
        val railWpx = with(density) { RailWidth.toPx() }
        val arcPx = with(density) { TravelArc.toPx() }

        // 横栏:底边距 = 16dp + 导航条 inset(与 ReferenceBottomBar 的悬浮高度同源)
        val centerX = with(density) { (leftInset + safeWidth / 2).toPx() }
        val centerY = with(density) { (maxHeight - bottomInset - bottomMargin - barHeight / 2).toPx() }
        val leftCx = with(density) { (leftInset + RailMargin + RailWidth / 2).toPx() }
        val rightCx = with(density) { (maxWidth - rightInset - RailMargin - RailWidth / 2).toPx() }
        val minRailCenter = railTop + railHeightDp / 2
        val maxRailCenter = (railBottom - railHeightDp / 2).coerceAtLeast(minRailCenter)
        val railCy = with(density) {
            (maxHeight * RAIL_CENTER_FRACTION).coerceIn(minRailCenter, maxRailCenter).toPx()
        }

        // 三段形变各自一个 Animatable,串行播放才能保证顺序;被打断时状态停在中间,
        // 下一段动画从当前位置继续,不会跳回起点。
        val collapse = remember { Animatable(0f) }   // 横栏宽度 → 64dp
        val travel = remember { Animatable(0f) }     // 居中 → 侧边
        val expand = remember { Animatable(0f) }     // 高度 64dp → 竖栏全高
        val sideFrac = remember { Animatable(if (grip == BarGrip.RIGHT) 1f else 0f) }

        // 左右换边:同层横移即可,用弹簧让它"滑过去"而不是瞬移
        LaunchedEffect(grip) {
            when (grip) {
                BarGrip.RIGHT -> sideFrac.animateTo(1f, spring(0.85f, 380f))
                BarGrip.LEFT -> sideFrac.animateTo(0f, spring(0.85f, 380f))
                BarGrip.CENTER -> Unit
            }
        }

        LaunchedEffect(vertical) {
            if (vertical) {
                collapse.animateTo(1f, tween(190, easing = FastOutSlowInEasing))
                travel.animateTo(1f, tween(340, easing = FastOutSlowInEasing))
                expand.animateTo(1f, tween(280, easing = FastOutSlowInEasing))
            } else {
                expand.animateTo(0f, tween(200, easing = FastOutSlowInEasing))
                travel.animateTo(0f, tween(300, easing = FastOutSlowInEasing))
                collapse.animateTo(0f, tween(190, easing = FastOutSlowInEasing))
            }
        }

        val c = collapse.value
        val t = travel.value
        val e = expand.value

        val cx = centerX + (lerp(leftCx, rightCx, sideFrac.value) - centerX) * t
        val cy = lerp(centerY, railCy, t) - arcPx * sin(PI.toFloat() * t)
        val railHeightNow = barHeight + (railHeightDp - barHeight) * e
        val railHpx = with(density) { railHeightNow.toPx() }

        // 横栏只在"还没开始移动"时存在:collapse 期间它是居中的球,
        // travel 一开始就交给竖栏 —— 两者在交接帧上是同一个 64dp 圆球。
        if (t <= 0f) {
            Box(
                modifier = Modifier
                    .absoluteOffset {
                        IntOffset(
                            (cx - barWpx / 2f).roundToInt(),
                            (cy - barHpx / 2f).roundToInt(),
                        )
                    }
                    .graphicsLayer {
                        transformOrigin = TransformOrigin.Center
                        scaleX = (barWpx + (railWpx - barWpx) * c) / barWpx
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
                    // 图标文字在缩成球之前就淡完,否则会被横向压扁成一条
                    contentAlpha = (1f - c / 0.55f).coerceIn(0f, 1f),
                )
            }
        }

        if (t > 0f) {
            VerticalGlassBar(
                tabs = tabs,
                selectedIndex = selectedIndex,
                onSelect = onSelect,
                backdrop = backdrop,
                glass = glass,
                scrolling = scrolling,
                width = RailWidth,
                height = railHeightNow,
                // 内容在展开的后半段才淡入:此时每一格已经长到接近 64dp,
                // 图标不会挤在一条缝里
                contentAlpha = ((e - 0.5f) / 0.5f).coerceIn(0f, 1f),
                // 展开未走完前不折射:交接帧上横栏(缩球中)也已关掉 lens,
                // 两侧光学表现一致,才不会在换手那一下「闪」出一圈边缘折射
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
            modifier = Modifier.align(Alignment.BottomEnd)
                .padding(end = endInset + RailMargin, bottom = bottomInset + topButtonMargin),
        )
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
    // 按压时小球轻微鼓起来:幅度只有 1.10,竖栏窄,再大就会顶到胶囊边缘
    val bubbleScale by animateFloatAsState(
        targetValue = if (pressed) 1.10f else 1f,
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
                    .size(48.dp)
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
