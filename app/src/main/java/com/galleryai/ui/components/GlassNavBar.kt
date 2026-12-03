package com.galleryai.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp
import com.galleryai.ui.settings.BottomBarPrefs
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 底栏握姿位置:居中(默认)或吸附到某侧竖向胶囊。 */
enum class BarGrip { CENTER, LEFT, RIGHT }

/** 玻璃底栏的单个条目。图标为 composable 槽:可渲染矢量 Icon 或位图 Image。 */
data class GlassTab(
    val route: String,
    val label: String,
    val icon: @Composable (selected: Boolean) -> Unit,
)

/**
 * 悬浮玻璃底栏(自由定位版):
 * - 常态:底部居中悬浮胶囊(悬空、大圆角、细高光描边、柔和投影);
 * - 握姿(自适应握持开启时):手指在哪半边滑动,底栏动画收缩成圆球滑向该侧、
 *   再向上延伸成竖向胶囊(Flowmix 式),图标纵排;
 * - 风格(基于 Kyant0 Backdrop 统一管线,内容层经 layerBackdrop 采集):
 *   模糊 = vibrancy + blur + 表面着色;液态玻璃 = lens 边缘折射 + 色散 + 高光;
 * - 选中条目:主色药丸高亮 + 图标变主色(竖排为圆形高亮)。
 */
@Composable
fun GlassNavBar(
    tabs: List<GlassTab>,
    selectedRoute: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
    style: String = BottomBarPrefs.STYLE_BLUR,
    tweaks: BottomBarPrefs.Tweaks = BottomBarPrefs.Tweaks(),
    grip: BarGrip = BarGrip.CENTER,
    onPillDrag: (Boolean) -> Unit = {},
) {
    val surface = MaterialTheme.colorScheme.surface
    val primary = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val dark = surface.luminanceApprox() < 0.5f
    // 轮廓描边:深色用白高光勾边;浅色(白底)白描边会让轮廓"融化"进背景,改用低透黑
    val borderColor = if (dark) {
        Color.White.copy(alpha = 0.14f)
    } else {
        Color.Black.copy(alpha = 0.10f)
    }
    val isLiquid = style == BottomBarPrefs.STYLE_LIQUID
    // 投影浓度基准:深色/模糊全量,浅色液态减淡(防白底灰带);强度滑杆只放大/缩小,
    // alpha 封顶不超基准(更强靠 elevation 增大),0 = 完全无影
    val shadowAlpha = (if (dark || !isLiquid) 1f else 0.4f) * min(tweaks.shadowStrength, 1f)

    // 按压交互高光(官方 InteractiveHighlight):按下面板时白色光晕随手指
    // 渐显/移动/回弹消失;观察手势不消费,与子元素点击零冲突
    val panelScope = rememberCoroutineScope()
    val pressGlow = remember(panelScope) { InteractiveHighlight(panelScope) }

    // 形变动画:expand 0=底部胶囊 1=侧边竖排;sideFrac 0=左侧 1=右侧
    val expand = remember { Animatable(0f) }
    val sideFrac = remember { Animatable(if (grip == BarGrip.RIGHT) 1f else 0f) }
    LaunchedEffect(grip) {
        val targetExpand = if (grip == BarGrip.CENTER) 0f else 1f
        val targetSide = if (grip == BarGrip.RIGHT) 1f else 0f
        if (expand.targetValue != targetExpand || sideFrac.targetValue != targetSide) {
            // 同步并行:侧移与收缩/展开同时进行,球感由几何曲线(两阶段)给出
            launch { expand.animateTo(targetExpand, tween(520, easing = FastOutSlowInEasing)) }
            launch { sideFrac.animateTo(targetSide, tween(520, easing = FastOutSlowInEasing)) }
        }
    }

    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        val geo = with(density) {
            val maxW = constraints.maxWidth.toFloat()
            val maxH = constraints.maxHeight.toFloat()
            val navBottom = WindowInsets.navigationBars.getBottom(density).toFloat()
            // 横排尺寸回老版本(用户要求:v3.8.2 的 64dp 偏大);竖排保持 64/52dp
            val dockedW = min(maxW - 36.dp.toPx(), 460.dp.toPx())
            val dockedH = 58.dp.toPx()
            val pillW = 58.dp.toPx()
            val pillH = min(280.dp.toPx(), min(maxH * 0.36f, maxH - navBottom - 130.dp.toPx()))
            GlassGeometry(
                maxW = maxW,
                dockedW = dockedW,
                dockedH = dockedH,
                dockedLeft = (maxW - dockedW) / 2f,
                dockedTop = maxH - navBottom - 10.dp.toPx() - dockedH,
                pillW = pillW,
                pillH = pillH,
                pillLeftLeft = 12.dp.toPx(),
                pillLeftRight = maxW - 12.dp.toPx() - pillW,
                pillTop = maxH - navBottom - pillH - 110.dp.toPx(),
            )
        }

        val ep = expand.value
        val phase1 = min(ep * 2f, 1f) // 阶段一:宽度收拢成球
        val phase2 = max(0f, ep * 2f - 1f) // 阶段二:向上延伸成竖排
        val curLeft = lerp(geo.dockedLeft, lerp(geo.pillLeftLeft, geo.pillLeftRight, sideFrac.value), ep)
        val curTop = lerp(geo.dockedTop, geo.pillTop, ep)

        // ---- 液态风格选中药丸(官方 DampedDrag 式):独立 overlay,跟手拖拽跨
        //      Tab、拖拽速度挤压形变、松手弹簧回位;模糊风格/竖排形态保持逐格绘制。
        //      药丸位置全部在 offset/layout/graphicsLayer lambda 里读 Animatable,零重组 ----
        val slotRects = remember { mutableStateMapOf<String, Rect>() } // 各 Tab 槽位(面板坐标系)
        val routes = remember(tabs) { tabs.map { it.route } }
        var visualRoute by remember { mutableStateOf(selectedRoute) } // 视觉选中:拖拽时跟随药丸最近槽位
        LaunchedEffect(selectedRoute) { visualRoute = selectedRoute }
        val pillAnim = remember { Animatable(Rect.Zero, Rect.VectorConverter) }
        val squash = remember { Animatable(0f, visibilityThreshold = 0.001f) }
        // 扩散弹出:药丸每次到达新目标槽位(点击切换/拖拽松手提交)时从 0.72
        // 弹性放大到 1(参考酷安选中高亮的"呈现"感);graphicsLayer 乘算,零重组
        val popScale = remember { Animatable(1f) }
        // 药丸折射强度(0=静止 1=按压/拖拽):lens+色散按此驱动,静止归零——
        // 嵌套 drawBackdrop 的 lens 是 RT 大头,滚动中每帧全量跑会把 120Hz
        // 帧预算(8.3ms)顶满,是滑动掉帧主因之一;官方 LiquidBottomTabs 同式
        // lens 按压基线(v3.8.4 用户反馈横排静止药丸"几乎透明"):静止常驻 0.45——
        // lens 半强度常开,折射纹理持续可见(与竖排选中圆观感对齐);
        // 按下/拖拽升到 1(全量折射),松手回落基线。RT 成本约为全量 lens 的 45%,
        // 滚动内容场景需 gfxinfo 复测(对照 vc41 基线 janky 0.72%)
        val pillPress = remember { Animatable(0f) }
        LaunchedEffect(Unit) { pillPress.animateTo(0.45f, tween(400)) }
        val velocityTracker = remember { VelocityTracker() }
        var dragging by remember { mutableStateOf(false) }
        var dragCenterX by remember { mutableStateOf(0f) }
        val targetRect = slotRects[selectedRoute]
        LaunchedEffect(selectedRoute, targetRect, dragging) {
            if (!dragging) {
                when {
                    // 无匹配槽位(如多选操作模式):药丸归零隐藏,恢复 tab 后自动弹回
                    targetRect == null -> pillAnim.snapTo(Rect.Zero)
                    pillAnim.value.width < 1f -> pillAnim.snapTo(targetRect)
                    else -> {
                        // 扩散弹出与滑移并行:药丸滑向新槽位的同时从 0.72 弹性放大
                        // (参考酷安选中高亮的"呈现"感);连续点击时重启即重弹
                        launch { pillAnim.animateTo(targetRect, spring(0.85f, 500f, Rect.VisibilityThreshold)) }
                        popScale.snapTo(0.72f)
                        popScale.animateTo(1f, spring(0.55f, 420f, 0.001f))
                    }
                }
            }
        }
        // 视觉选中:液态横排 = 药丸最近槽位(拖拽时实时跟随);其余 = 实际选中
        val visualSel = if (isLiquid) visualRoute else selectedRoute

        // 背景绘制:Kyant0 drawBackdrop——从内容采集层(LayerBackdrop)采样,
        // 按形状裁剪 + RenderEffect 链(色彩→模糊→透镜折射) + 表面着色。
        // effects 顺序有讲究:colorFilter ⇒ blur ⇒ lens(官方要求,勿调整换序)
        val bgModifier = when {
            backdrop != null -> {
                val glassTint = if (dark) {
                    Color.Black.copy(alpha = tweaks.tintAlpha * (if (isLiquid) 0.7f else 0.75f))
                } else {
                    if (isLiquid) {
                        // 白底修复:页面背景在采样层之外(Scaffold 色不被 layerBackdrop 记录),
                        // 采样内容接近透明;雾面太透会让底栏后的页面内容与自投影直接透出,
                        // 呈"中央白色空白带+两侧灰带"。液态风格提高雾面不透明度(官方 demo
                        // 内容层不透明所以 40% 够用,我们需要更高遮蔽)
                        Color.White.copy(alpha = (tweaks.tintAlpha * 1.24f).coerceIn(0.55f, 0.92f))
                    } else {
                        Color.White.copy(alpha = tweaks.tintAlpha)
                    }
                }
                Modifier.drawBackdrop(
                    backdrop = backdrop,
                    shape = { BAR_SHAPE },
                    effects = {
                        // 色彩增强可关:部分内容下 vibrancy 饱和度偏移明显,深色下尤甚
                        if (tweaks.vibrancy) vibrancy()
                        // 液态 0.55x(≈8.8dp,官方 LiquidBottomTabs 同量级):blur 每帧跑在
                        // RT+GPU 上,过半径会把 120Hz 帧预算(8.3ms)吃满导致连锁掉帧;
                        // 内容遮蔽主力是 72% 雾面,blur 只需把纹理糊成色块
                        blur(tweaks.blurRadiusDp.dp.toPx() * (if (isLiquid) 0.55f else 1f))
                        if (isLiquid) {
                            lens(
                                refractionHeight = geo.dockedH * tweaks.edgeFraction,
                                refractionAmount = tweaks.refractionDp.dp.toPx(),
                                chromaticAberration = tweaks.dispersion,
                            )
                        }
                    },
                    highlight = if (isLiquid) {
                        { Highlight.Default.copy(alpha = tweaks.highlight.coerceIn(0f, 1f)) }
                    } else {
                        null
                    },
                    shadow = null,
                    onDrawSurface = {
                        drawRect(glassTint)
                        // 握持竖向胶囊直接浮在照片内容上:雾面浓度不足时,亮部内容
                        // 透过玻璃呈竖向"白条"(用户反馈,暗色内容上同样可见)。
                        // 竖向化进度渐入一层额外同色遮蔽,横排态观感不变。
                        val ep = expand.value
                        if (ep > 0.5f) {
                            val extra = ((ep - 0.5f) * 2f).coerceIn(0f, 1f)
                            drawRect(
                                (if (dark) Color.Black else Color.White)
                                    .copy(alpha = 0.35f * extra)
                            )
                        }
                    },
                )
            }
            // 回退:半透明底近似玻璃
            else ->
                Modifier
                    .clip(BAR_SHAPE)
                    .background(surface.copy(alpha = if (dark) 0.80f else 0.90f))
        }

        Box(
            Modifier
                .align(Alignment.TopStart)
                .offset { IntOffset(curLeft.roundToInt(), curTop.roundToInt()) }
                .layout { measurable, _ ->
                    val w = lerp(geo.dockedW, geo.pillW, phase1).roundToInt()
                    val h = lerp(geo.dockedH, geo.pillH, phase2).roundToInt()
                    val placeable = measurable.measure(Constraints.fixed(w, h))
                    layout(w, h) { placeable.place(0, 0) }
                }
                // 白底修复:液态 lens 边缘折射会把形状外紧贴的自投影浓灰采进玻璃两侧
                // (白底上呈灰带硬边),浅色液态时投影减淡;深色/模糊风格不变。
                // 投影强度可调(设置页「投影强度」):0~1.5 倍默认观感
                .shadow(
                    elevation = 14.dp * tweaks.shadowStrength,
                    shape = BAR_SHAPE,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = shadowAlpha),
                    spotColor = Color.Black.copy(alpha = shadowAlpha),
                )
                .then(bgModifier)
                // 高光画在玻璃表面上、图标之下;边框压在高光上保持描边清晰
                .then(pressGlow.modifier)
                .border(width = 1.dp, color = borderColor, shape = BAR_SHAPE)
                .then(pressGlow.gestureModifier),
        ) {
            // 常态横排透明度:收缩动画前段快速淡出(药丸 overlay 与 Row 共用)
            val dockedAlpha = 1f - min(ep * 2.5f, 1f)
            // 液态风格选中药丸 overlay:画在图标之下(先于 Row 声明),随拖拽/选中弹簧移动
            if (isLiquid && backdrop != null && dockedAlpha > 0.01f) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .graphicsLayer {
                            val r = pillAnim.value
                            alpha = if (r.width < 1f) 0f else dockedAlpha
                            val s = squash.value
                            val p = popScale.value
                            scaleX = (1f + s) * p
                            scaleY = (1f - s * 0.6f) * p
                        }
                        .offset {
                            val r = pillAnim.value
                            IntOffset(r.left.roundToInt(), r.top.roundToInt())
                        }
                        .layout { measurable, _ ->
                            val r = pillAnim.value
                            val w = r.width.roundToInt().coerceAtLeast(1)
                            val h = r.height.roundToInt().coerceAtLeast(1)
                            val placeable = measurable.measure(Constraints.fixed(w, h))
                            layout(w, h) { placeable.place(0, 0) }
                        }
                        .drawBackdrop(
                            backdrop = backdrop,
                            shape = { Capsule() },
                            effects = {
                                // 按压力驱动:p=0 时完全跳过 lens(零成本),
                                // 按住/拖拽时折射随压力淡入;峰值 = 14/18dp 基准 ×
                                // pillLensScale 倍率(设置页可调,与竖排选中圆一致);
                                // 静止半压基线 0.45(折射纹理常显,v3.8.5)
                                val p = pillPress.value
                                if (p > 0.01f) {
                                    lens(
                                        refractionHeight = 14.dp.toPx() * tweaks.pillLensScale * p,
                                        refractionAmount = 18.dp.toPx() * tweaks.pillLensScale * p,
                                        chromaticAberration = tweaks.dispersion,
                                    )
                                }
                            },
                            highlight = {
                                Highlight.Default.copy(alpha = tweaks.highlight.coerceIn(0f, 1f))
                            },
                            shadow = { Shadow(alpha = 0.4f) },
                            innerShadow = { InnerShadow(radius = 6.dp, alpha = 0.7f) },
                            onDrawSurface = {
                                drawRect(primary.copy(alpha = tweaks.pillTintAlpha))
                            },
                        )
                        // 与竖排选中圆同款细白描边(强度设置页可调,0=无)
                        .then(
                            if (tweaks.pillBorderAlpha > 0.01f) {
                                Modifier.border(
                                    1.dp,
                                    Color.White.copy(alpha = tweaks.pillBorderAlpha),
                                    Capsule(),
                                )
                            } else {
                                Modifier
                            }
                        )
                        // 轻点药丸(非拖拽)同样点亮折射:观察按下抬起,不消费事件
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                panelScope.launch { pillPress.animateTo(1f, tween(110)) }
                                waitForUpOrCancellation()
                                panelScope.launch { pillPress.animateTo(0.45f, tween(240)) }
                            }
                        }
                        .pointerInput(routes, slotRects.size) {
                            detectDragGestures(
                                onDragStart = { off ->
                                    dragging = true
                                    dragCenterX = pillAnim.value.center.x
                                    velocityTracker.resetTracking()
                                    velocityTracker.addPosition(System.currentTimeMillis(), off)
                                    panelScope.launch { pillPress.animateTo(1f, tween(110)) }
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    val w = pillAnim.value.width
                                    // 面板宽度内钳制;速度挤压随拖拽实时更新
                                    dragCenterX = (dragCenterX + amount.x)
                                        .coerceIn(w / 2 + 2, geo.dockedW - w / 2 - 2)
                                    val v = velocityTracker.calculateVelocity().x
                                    panelScope.launch {
                                        squash.snapTo((v / 4000f).coerceIn(-0.18f, 0.18f))
                                    }
                                    // 视觉选中跟随药丸最近槽位
                                    slotRects.minByOrNull {
                                        abs(it.value.center.x - dragCenterX)
                                    }?.let { visualRoute = it.key }
                                    val h = pillAnim.value.height
                                    val nx = dragCenterX - w / 2
                                    val ny = (geo.dockedH - h) / 2
                                    panelScope.launch {
                                        pillAnim.snapTo(Rect(nx, ny, nx + w, ny + h))
                                    }
                                },
                                onDragEnd = {
                                    dragging = false
                                    val v = velocityTracker.calculateVelocity().x
                                    panelScope.launch {
                                        squash.snapTo((v / 4000f).coerceIn(-0.18f, 0.18f))
                                        squash.animateTo(0f, spring(0.6f, 300f, 0.001f))
                                    }
                                    panelScope.launch { pillPress.animateTo(0.45f, tween(240)) }
                                    // 提交最近槽位;回弹动画由 LaunchedEffect(dragging=false) 接管
                                    slotRects.minByOrNull {
                                        abs(it.value.center.x - pillAnim.value.center.x)
                                    }?.let {
                                        if (it.key != selectedRoute) onSelect(it.key)
                                    }
                                },
                                onDragCancel = {
                                    dragging = false
                                    panelScope.launch { pillPress.animateTo(0.45f, tween(240)) }
                                },
                            )
                        },
                )
            }
            // 常态横排(带选中标签):图标/标签绘制在药丸 overlay 之上
            if (dockedAlpha > 0.01f) {
                Row(
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer { alpha = dockedAlpha }
                        .padding(horizontal = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEach { tab ->
                        DockedItem(
                            tab = tab,
                            visualSelected = tab.route == visualSel,
                            primary = primary,
                            onSurface = onSurface,
                            onClick = { onSelect(tab.route) },
                            drawTintPill = !isLiquid,
                            onPlaced = {
                                slotRects[tab.route] = it
                            },
                        )
                    }
                }
            }
            // 侧边竖排(仅图标、圆形高亮):展开后段淡入
            val sideAlpha = ((ep - 0.55f) / 0.45f).coerceIn(0f, 1f)
            if (sideAlpha > 0.01f) {
                Column(
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer { alpha = sideAlpha }
                        .padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceEvenly,
                ) {
                    tabs.forEach { tab ->
                        SideItem(
                            tab = tab,
                            selected = tab.route == selectedRoute,
                            primary = primary,
                            onClick = { onSelect(tab.route) },
                            backdrop = backdrop,
                            glassPill = isLiquid,
                            tweaks = tweaks,
                        )
                    }
                }
            }
        }
    }
}

/** 几何快照(像素):随窗口尺寸变化重建。 */
private data class GlassGeometry(
    val maxW: Float,
    val dockedW: Float,
    val dockedH: Float,
    val dockedLeft: Float,
    val dockedTop: Float,
    val pillW: Float,
    val pillH: Float,
    val pillLeftLeft: Float,
    val pillLeftRight: Float,
    val pillTop: Float,
)

/** 胶囊(SDF 形状,官方同款):58dp 高为横排胶囊,58×58 为圆球,竖排时端部自动全圆。
 *  相比固定 29dp 圆角,lens 折射在曲面端更顺滑,且形变中途任意尺寸都保持胶囊几何。 */
private val BAR_SHAPE = Capsule()

private fun Color.luminanceApprox(): Float =
    0.299f * red + 0.587f * green + 0.114f * blue

@Composable
private fun RowScope.DockedItem(
    tab: GlassTab,
    visualSelected: Boolean,
    primary: Color,
    onSurface: Color,
    onClick: () -> Unit,
    drawTintPill: Boolean,
    onPlaced: (Rect) -> Unit,
) {
    val itemShape = RoundedCornerShape(50)
    // indication = null:去掉默认矩形水波纹(玻璃面板上呈黑框),按压反馈交给图标缩放/选中药丸
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 1.12f else 1f,
        label = "tabPressScale",
    )
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .onGloballyPositioned { coords -> onPlaced(coords.boundsInParent()) }
            .clip(itemShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                    alpha = if (visualSelected) 1f else 0.92f
                }
                .then(
                    // 模糊风格:主色半透明药丸;液态风格:药丸由独立 overlay 绘制,
                    // 这里只出图标/标签(选中外观随药丸拖拽实时跟随最近槽位)
                    if (drawTintPill && visualSelected) {
                        Modifier
                            .clip(itemShape)
                            .background(primary.copy(alpha = 0.16f), itemShape)
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = 13.dp, vertical = 7.dp),
        ) {
            // 导航 tab ↔ 多选操作切换:内容交叉淡化(多选进入/退出时图标配变)
            Crossfade(
                targetState = tab,
                animationSpec = tween(220, easing = FastOutSlowInEasing),
                label = "dockedTabContent",
            ) { t ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    t.icon(visualSelected)
                    if (visualSelected) {
                        Text(
                            t.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.SideItem(
    tab: GlassTab,
    selected: Boolean,
    primary: Color,
    onClick: () -> Unit,
    backdrop: Backdrop? = null,
    glassPill: Boolean = false,
    tweaks: BottomBarPrefs.Tweaks = BottomBarPrefs.Tweaks(),
) {
    Box(
        modifier = Modifier
            .size(52.dp)
            .then(
                if (glassPill && selected && backdrop != null) {
                    // 液态玻璃选中圆:折射 + 高光 + 主色染色 + 描边。
                    // 三参数(染色/折射倍率/描边)设置页可调,与横排药丸完全一致;
                    // v3.8.3 教训:白底上纯折射无感,玻璃感靠染色+描边等主动元素
                    Modifier
                        .drawBackdrop(
                            backdrop = backdrop,
                            shape = { Capsule() },
                            effects = {
                                lens(
                                    refractionHeight = 14.dp.toPx() * tweaks.pillLensScale,
                                    refractionAmount = 18.dp.toPx() * tweaks.pillLensScale,
                                    chromaticAberration = tweaks.dispersion,
                                )
                            },
                            highlight = {
                                Highlight.Default.copy(alpha = tweaks.highlight.coerceIn(0f, 1f))
                            },
                            shadow = { Shadow(alpha = 0.4f) },
                            innerShadow = { InnerShadow(radius = 6.dp, alpha = 0.7f) },
                            onDrawSurface = { drawRect(primary.copy(alpha = tweaks.pillTintAlpha)) },
                        )
                        .then(
                            if (tweaks.pillBorderAlpha > 0.01f) {
                                Modifier.border(
                                    1.dp,
                                    Color.White.copy(alpha = tweaks.pillBorderAlpha),
                                    Capsule(),
                                )
                            } else {
                                Modifier
                            }
                        )
                } else {
                    Modifier
                        .clip(CircleShape)
                        .background(
                            if (selected) primary.copy(alpha = 0.18f) else Color.Transparent,
                            CircleShape,
                        )
                }
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(26.dp)) { tab.icon(selected) }
    }
}
