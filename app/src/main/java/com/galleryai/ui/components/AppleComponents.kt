package com.galleryai.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galleryai.ui.theme.AppleTheme
import com.galleryai.ui.theme.MotionSpec
import com.galleryai.ui.theme.PageInsets
import com.galleryai.ui.theme.Radius
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.shapes.Capsule
import kotlin.math.roundToInt

/**
 * Apple Liquid Glass 功能层容器：
 * 遵循 Apple HIG `liquid-glass.md`，仅用于浮在内容之上的导航与操作控件（胶囊/圆形按钮/工具栏）。
 */
@Composable
fun appleGlassModifier(
    backdrop: Backdrop?,
    shape: Shape = Capsule(),
    tintAlpha: Float? = null,
    blurDp: Dp = 16.dp,
    shadowRadius: Dp = 10.dp,
): Modifier {
    val apple = AppleTheme.colors
    val baseColor = if (apple.isDark) Color(0xFF141418) else Color(0xFFF6F8FC)
    val effectiveTint = baseColor.copy(
        alpha = tintAlpha ?: if (apple.isDark) 0.42f else 0.38f,
    )
    val borderBrush = if (apple.isDark) {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.28f),
            0.5f to Color.White.copy(alpha = 0.08f),
            1f to Color.White.copy(alpha = 0.04f),
        )
    } else {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.88f),
            0.45f to Color.Black.copy(alpha = 0.06f),
            1f to Color.Black.copy(alpha = 0.10f),
        )
    }
    val shadowMod = Modifier.dropShadow(
        shape = shape,
        shadow = Shadow(
            radius = shadowRadius,
            color = Color.Black,
            alpha = if (apple.isDark) 0.34f else 0.12f,
        ),
    )
    return if (backdrop != null) {
        shadowMod
            .drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(blurDp.toPx())
                    lens(
                        13.dp.toPx(),
                        12.dp.toPx(),
                        chromaticAberration = true,
                    )
                },
                highlight = { Highlight.Default.copy(alpha = if (apple.isDark) 0.32f else 0.70f) },
                shadow = null,
                innerShadow = {
                    InnerShadow(
                        radius = 3.dp,
                        color = Color.White.copy(alpha = if (apple.isDark) 0.22f else 0.66f),
                        alpha = 1f,
                    )
                },
                onDrawSurface = {
                    drawRect(effectiveTint)
                    drawRect(
                        Brush.verticalGradient(
                            0f to Color.White.copy(alpha = if (apple.isDark) 0.14f else 0.44f),
                            0.34f to Color.White.copy(alpha = if (apple.isDark) 0.03f else 0.06f),
                            0.80f to Color.Transparent,
                            1f to Color.White.copy(alpha = if (apple.isDark) 0.06f else 0.18f),
                        ),
                    )
                },
            )
            .border(width = 0.8.dp, brush = borderBrush, shape = shape)
    } else {
        shadowMod
            .clip(shape)
            .background(baseColor.copy(alpha = 0.86f), shape)
            .border(width = 0.8.dp, brush = borderBrush, shape = shape)
    }
}

/**
 * Apple Liquid Glass 圆形功能按钮（例如顶栏设置/返回/收藏胶囊按钮）。
 * 视觉圆直径 [visualSize] (默认 38dp)，配合外层留白保障 ≥44dp 可靠触达区。
 */
@Composable
fun AppleGlassCircleButton(
    onClick: () -> Unit,
    backdrop: Backdrop? = null,
    visualSize: Dp = 38.dp,
    tint: Color? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val apple = AppleTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.88f else 1f,
        animationSpec = MotionSpec.springSnappy(),
        label = "appleGlassCircleScale",
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(visualSize)
                .then(
                    if (tint != null) {
                        Modifier
                            .clip(CircleShape)
                            .background(tint)
                    } else {
                        appleGlassModifier(backdrop = backdrop, shape = CircleShape, shadowRadius = 8.dp)
                    }
                ),
        ) {
            content()
        }
    }
}

/**
 * Apple Liquid Glass 胶囊功能按钮组或单胶囊。
 */
@Composable
fun AppleGlassPillContainer(
    backdrop: Backdrop? = null,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(38.dp)
            .then(appleGlassModifier(backdrop = backdrop, shape = Capsule(), shadowRadius = 8.dp))
            .padding(horizontal = 4.dp),
        content = content,
    )
}

/**
 * Apple iOS UISegmentedControl 风格分段控件：
 * 连续滑块胶囊 + 弹簧位移动画 + 等距分割，不混用 Material Chip。
 */
@Composable
fun <T> AppleSegmentedControl(
    items: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    trackColor: Color = AppleTheme.colors.fill,
    thumbColor: Color = if (AppleTheme.colors.isDark) Color(0xFF3A3A3C) else Color.White,
    selectedTextColor: Color = AppleTheme.colors.label,
    unselectedTextColor: Color = AppleTheme.colors.secondaryLabel,
) {
    if (items.isEmpty()) return
    val selectedIdx = items.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val haptic = LocalHapticFeedback.current
    val thumbFrac by animateFloatAsState(
        targetValue = selectedIdx.toFloat(),
        animationSpec = MotionSpec.springSnappy(),
        label = "segmentedThumb",
    )

    BoxWithConstraints(
        modifier = modifier
            .height(34.dp)
            .clip(Capsule())
            .background(trackColor)
            .padding(3.dp),
    ) {
        val segWidth = maxWidth / items.size
        Box(
            modifier = Modifier
                .offset(x = segWidth * thumbFrac)
                .width(segWidth)
                .fillMaxHeight()
                .dropShadow(
                    shape = Capsule(),
                    shadow = Shadow(
                        radius = 4.dp,
                        color = Color.Black,
                        alpha = if (AppleTheme.colors.isDark) 0.35f else 0.10f,
                    ),
                )
                .clip(Capsule())
                .background(thumbColor),
        )
        Row(Modifier.fillMaxSize()) {
            items.forEach { (value, label) ->
                val isSelected = value == selected
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(Capsule())
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                        ) {
                            if (!isSelected) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(value)
                            }
                        },
                ) {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) selectedTextColor else unselectedTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Apple iOS UISwitch：51×31dp 胶囊开关 + iOS System Green (#34C759 / #30D158) + 弹簧拇指。
 */
@Composable
fun AppleSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val apple = AppleTheme.colors
    val haptic = LocalHapticFeedback.current
    val trackColor by animateColorAsState(
        targetValue = when {
            checked -> apple.green
            apple.isDark -> Color(0xFF39393D)
            else -> Color(0xFFE9E9EA)
        },
        animationSpec = MotionSpec.quick(),
        label = "appleSwitchTrack",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 22.dp else 2.dp,
        animationSpec = MotionSpec.springSnappy(),
        label = "appleSwitchThumb",
    )

    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .size(width = 51.dp, height = 31.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(Capsule())
            .background(trackColor)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Switch,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            },
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(27.dp)
                .dropShadow(
                    shape = CircleShape,
                    shadow = Shadow(radius = 3.dp, color = Color.Black, alpha = 0.16f),
                )
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

/**
 * Apple 精密滑杆：纤细胶囊轨道 + 实时填充 + 实体白色圆点拇指（无 Material 巨型光环）。
 */
@Composable
fun ApplePrecisionSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    enabled: Boolean = true,
    accentColor: Color = AppleTheme.colors.blue,
    modifier: Modifier = Modifier,
) {
    val apple = AppleTheme.colors
    var widthPx by remember { mutableFloatStateOf(1f) }
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-5f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    var dragging by remember { mutableStateOf(false) }
    val thumbScale by animateFloatAsState(
        targetValue = if (dragging) 1.16f else 1f,
        animationSpec = MotionSpec.springSnappy(),
        label = "appleSliderThumbScale",
    )

    fun dispatchX(x: Float) {
        val f = (x / widthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
        onValueChange(valueRange.start + f * span)
    }

    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(enabled, valueRange) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset -> dispatchX(offset.x) }
            }
            .pointerInput(enabled, valueRange) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        dispatchX(change.position.x)
                    },
                )
            },
    ) {
        // 底轨
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(Capsule())
                .background(apple.fill),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .background(accentColor),
            )
        }
        // 拇指
        val density = LocalDensity.current
        val thumbSize = 22.dp
        val maxOffsetPx = (widthPx - with(density) { thumbSize.toPx() }).coerceAtLeast(0f)
        Box(
            modifier = Modifier
                .offset { IntOffset((fraction * maxOffsetPx).roundToInt(), 0) }
                .size(thumbSize)
                .graphicsLayer {
                    scaleX = thumbScale
                    scaleY = thumbScale
                }
                .dropShadow(
                    shape = CircleShape,
                    shadow = Shadow(radius = 4.dp, color = Color.Black, alpha = 0.20f),
                )
                .clip(CircleShape)
                .background(Color.White)
                .border(0.5.dp, Color.Black.copy(alpha = 0.08f), CircleShape),
        )
    }
}

/**
 * iOS 设置页多彩圆角方块图标徽章。
 */
@Composable
fun AppleIconBadge(
    icon: ImageVector,
    containerColor: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(30.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(containerColor),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * Apple 风格分组小标题（iOS Grouped Section Header）。
 */
@Composable
fun AppleSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = AppleTheme.colors.secondaryLabel,
        modifier = modifier.padding(start = 32.dp, end = 24.dp, top = 20.dp, bottom = 8.dp),
    )
}

/**
 * Apple iOS 分组圆角白/暗灰卡片（Grouped Inset Card）。
 */
@Composable
fun AppleGroupedCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val apple = AppleTheme.colors
    val shape = RoundedCornerShape(Radius.row)
    Surface(
        shape = shape,
        color = apple.secondaryGrouped,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .border(
                width = 0.5.dp,
                color = apple.separator.copy(alpha = if (apple.isDark) 0.25f else 0.14f),
                shape = shape,
            ),
    ) {
        Column(content = content)
    }
}

/**
 * 分组内细分隔线：默认从内容左缘起（避开图标），与 Apple 设置列表一致。
 */
@Composable
fun AppleHairlineDivider(
    insetStart: Dp = 16.dp,
    modifier: Modifier = Modifier,
) {
    HorizontalDivider(
        thickness = 0.5.dp,
        color = AppleTheme.colors.separator.copy(alpha = 0.35f),
        modifier = modifier.padding(start = insetStart),
    )
}

/**
 * iOS 导航/箭头列表行。
 */
@Composable
fun AppleNavigationRow(
    title: String,
    subtitle: String? = null,
    value: String? = null,
    icon: ImageVector? = null,
    iconTint: Color = AppleTheme.colors.blue,
    leadingContent: (@Composable () -> Unit)? = null,
    showChevron: Boolean = true,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val apple = AppleTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .then(
                if (onClick != null && enabled) Modifier.clickable(onClick = onClick) else Modifier
            )
            .padding(horizontal = 16.dp, vertical = 11.dp),
    ) {
        if (leadingContent != null) {
            leadingContent()
            Spacer(Modifier.width(12.dp))
        } else if (icon != null) {
            AppleIconBadge(icon = icon, containerColor = iconTint)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
                color = apple.label,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    color = apple.secondaryLabel,
                )
            }
        }
        if (!value.isNullOrBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = value,
                fontSize = 15.sp,
                color = apple.secondaryLabel,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showChevron && onClick != null) {
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = apple.tertiaryLabel,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * iOS 开关列表行。
 */
@Composable
fun AppleSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: ImageVector? = null,
    iconTint: Color = AppleTheme.colors.blue,
    enabled: Boolean = true,
) {
    val apple = AppleTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 11.dp),
    ) {
        if (icon != null) {
            AppleIconBadge(icon = icon, containerColor = iconTint)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
                color = apple.label,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    color = apple.secondaryLabel,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        AppleSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

/**
 * iOS 单选列表行（右侧对勾，无沉重 Radio 圆圈）。
 */
@Composable
fun AppleChoiceRow(
    title: String,
    subtitle: String? = null,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val apple = AppleTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 50.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 16.sp,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = apple.label,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    color = apple.secondaryLabel,
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(10.dp))
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = "已选中",
                tint = apple.blue,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * iOS 滑杆列表行：标题 + 右侧等宽数值 + 精密滑轨。
 */
@Composable
fun AppleSliderRow(
    title: String,
    subtitle: String? = null,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueText: String,
    onValueChange: (Float) -> Unit,
    enabled: Boolean = true,
) {
    val apple = AppleTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 16.dp, vertical = 11.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = title,
                fontSize = 16.sp,
                color = apple.label,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueText,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = apple.blue,
                style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
            )
        }
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = apple.secondaryLabel,
            )
        }
        Spacer(Modifier.height(6.dp))
        ApplePrecisionSlider(
            value = value,
            valueRange = valueRange,
            onValueChange = onValueChange,
            enabled = enabled,
        )
    }
}

/**
 * Apple iOS 二级页面标准顶栏：居中标题 + 左侧返回胶囊按钮 + 毛玻璃底色。
 */
@Composable
fun AppleDetailTopBar(
    title: String,
    onBack: () -> Unit,
    backdrop: Backdrop? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val apple = AppleTheme.colors
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(apple.groupedBackground.copy(alpha = 0.94f)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = statusTop, start = 10.dp, end = 12.dp)
                .height(54.dp),
        ) {
            AppleGlassCircleButton(
                onClick = onBack,
                backdrop = backdrop,
                visualSize = 36.dp,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = "返回",
                    tint = apple.label,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                text = title,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = apple.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
            )
            trailing()
        }
        HorizontalDivider(
            thickness = 0.5.dp,
            color = apple.separator.copy(alpha = 0.25f),
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/**
 * Apple iOS 26 统一大型渐变标题栏：
 * 大标题（34sp Bold）随滚动平稳缩放收敛，底部柔和渐变羽化或真高斯模糊玻璃，
 * 右侧留槽放胶囊动作按钮组。
 */
@Composable
fun AppleLargeTitleBar(
    title: String,
    subtitle: String? = null,
    statusBarTop: Dp,
    titleProgress: () -> Float,
    scrolled: Boolean,
    backdrop: Backdrop?,
    blurEnabled: Boolean = true,
    barTint: Color = AppleTheme.colors.background,
    barHeight: Dp = 66.dp,
    trailingActions: @Composable RowScope.() -> Unit = {},
) {
    val apple = AppleTheme.colors
    val headerTotalH = statusBarTop + barHeight
    val fadeH = if (blurEnabled && !scrolled) 36.dp else if (blurEnabled) 16.dp else 0.dp

    Box(
        Modifier
            .fillMaxWidth()
            .height(headerTotalH + fadeH),
    ) {
        if (blurEnabled && scrolled && backdrop != null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(headerTotalH)
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { RectangleShape },
                        effects = { blur(18.dp.toPx()) },
                        highlight = null,
                        shadow = null,
                        innerShadow = null,
                        onDrawSurface = {
                            drawRect(
                                Brush.verticalGradient(
                                    0f to barTint.copy(alpha = 0.90f),
                                    0.5f to barTint.copy(alpha = 0.84f),
                                    1f to barTint.copy(alpha = 0.78f),
                                ),
                            )
                        },
                    ),
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = headerTotalH - 0.5.dp)
                    .height(0.5.dp)
                    .background(apple.separator.copy(alpha = 0.22f)),
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = headerTotalH)
                    .height(fadeH)
                    .background(
                        Brush.verticalGradient(
                            0f to barTint.copy(alpha = 0.22f),
                            1f to Color.Transparent,
                        ),
                    ),
            )
        } else if (blurEnabled) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.00f to barTint,
                                0.55f to barTint,
                                0.76f to barTint.copy(alpha = 0.88f),
                                1.00f to barTint.copy(alpha = 0f),
                            ),
                        ),
                    ),
            )
        } else {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(headerTotalH)
                    .background(barTint),
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    top = statusBarTop,
                    start = PageInsets.H + PageInsets.Cell,
                    end = PageInsets.H + PageInsets.Cell,
                )
                .height(barHeight),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .graphicsLayer {
                        val s = 1f - 0.32f * titleProgress().coerceIn(0f, 1f)
                        scaleX = s
                        scaleY = s
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    },
            ) {
                Text(
                    text = title,
                    fontSize = 33.sp,
                    lineHeight = 38.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                    color = apple.label,
                    maxLines = 1,
                )
                if (!subtitle.isNullOrBlank()) {
                    val subAlpha = (1f - titleProgress().coerceIn(0f, 1f) * 1.4f).coerceIn(0f, 1f)
                    if (subAlpha > 0.02f) {
                        Text(
                            text = subtitle,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = apple.secondaryLabel,
                            maxLines = 1,
                            style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                            modifier = Modifier.graphicsLayer { alpha = subAlpha },
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                content = trailingActions,
            )
        }
    }
}
