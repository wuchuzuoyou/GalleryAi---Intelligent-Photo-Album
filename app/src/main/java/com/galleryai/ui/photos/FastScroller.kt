package com.galleryai.ui.photos

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.galleryai.util.Dates
import kotlin.math.abs
import kotlin.math.roundToInt

/** MIUI 拖动条拇指内的三角色(深灰近黑,白底上一眼可辨)。 */
private val thumbArrowColor = Color(0xFF3A3A3C)

/**
 * 实心三角(MIUI 拖动条拇指内的上下箭头)。
 * 参考图用的是**实心等腰三角**而非 chevron(V 形细线),自绘避免图标形态偏差。
 *
 * @param up true 画上三角(▲),false 画下三角(▼)
 */
@Composable
private fun SolidTriangle(up: Boolean, tint: Color) {
    Canvas(
        modifier = Modifier.size(width = 9.dp, height = 6.dp),
    ) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            if (up) {
                moveTo(w / 2f, 0f)
                lineTo(w, h)
                lineTo(0f, h)
            } else {
                moveTo(0f, 0f)
                lineTo(w, 0f)
                lineTo(w / 2f, h)
            }
            close()
        }
        drawPath(path, tint)
    }
}

/**
 * 侧边快滚拖动条(MIUI 时间轴式,v8·极简紧凑版)。
 *
 * 相对 v7 的三处调整(按用户反馈的参考图红框):
 * 1. **拇指缩小约 1/3** —— 30×78dp → **20×42dp**,三角同步 13×9 → 9×6dp;
 * 2. **隐藏灰色导轨** —— 只保留拇指本身,不再画贯穿全高的轨道(轨道几何仍
 *    参与 thumbTopPx 计算,拖到顶/底的映射关系不变);
 * 3. **更贴近屏幕右缘** —— 轴线 38dp → **16dp**(拇指右缘距屏约 6dp),手势
 *    带 58dp → 40dp。
 *
 * 历史修正(仍有效):`align(TopEnd)` 对齐元素**右缘**,而 `Modifier.offset` 是
 * 相对该位置的位移,所以"中心距屏幕右缘 = edgeInset"对应
 * `offset.x = -(edgeInset - w/2)`(写成 `+` 会让拇指与轨道不共轴)。
 *
 * 几何换算沿用小米 TimelineCluster 的等价移植(双向互逆):
 * - 拇指位置 = 已滚像素 ÷ 总可滚像素,与内容同步;
 * - 拖动 = ratio → 目标像素 → 累积高度二分定位(块下标,块内偏移) → onScrollTo。
 *
 * @param visible       照片流正在滚动时为 true(滚动停止由调用方延迟隐藏);拖动中内部自保持
 * @param heightsPx     每块的真实近似像素高(调用方按挡位预计算)
 * @param gridState     网格状态:内部逐帧派生 firstIndex/firstOffsetPx——**不要**由调用方
 *                      把这两个值作为参数传入,那会让包含 LazyVerticalGrid 的父级组合
 *                      作用域随滚动每帧重组(P-波次根治配套)
 * @param viewportPx    网格视口高度
 * @param epochAt       块下标 → 该块日期秒(气泡文案用)
 * @param onScrollTo    拖动中实时回调目标(块下标,块内像素偏移)
 */
@Composable
fun FastScroller(
    visible: Boolean,
    heightsPx: FloatArray,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    viewportPx: Float,
    epochAt: (Int) -> Long,
    onScrollTo: (Int, Int) -> Unit,
    onDraggingChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val dayCount = heightsPx.size
    if (dayCount < 12) return  // 内容太少不需要快滚条

    // 首块下标/偏移在本组件内部派生:重组合范围只剩本组件(轻量),
    // 不再波及父级(父级每帧重组是滚动卡顿的常量成本来源之一)
    val firstIndex by remember {
        androidx.compose.runtime.derivedStateOf { gridState.firstVisibleItemIndex }
    }
    val firstOffsetPx by remember {
        androidx.compose.runtime.derivedStateOf { gridState.firstVisibleItemScrollOffset }
    }

    // 累积高度表:cum[i] = 第 i 块顶部的内容像素坐标
    val cum = remember(heightsPx) {
        FloatArray(dayCount + 1).also { c ->
            for (i in 0 until dayCount) c[i + 1] = c[i] + heightsPx[i]
        }
    }
    val totalScroll = (cum[dayCount] - viewportPx).coerceAtLeast(1f)

    var dragging by remember { mutableStateOf(false) }
    var dragPx by remember { mutableFloatStateOf(0f) }
    var dragIndex by remember { mutableIntStateOf(0) }
    var currentPx by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current

    // 组合销毁兜底(2026-11-06):切挡、内容变少(<12 块本组件整体提前返回)、
    // 离开照片页——这几种情况会直接拆掉本组件,finally 里的复位不会经过
    // "正常松手",宿主侧必须被显式通知一次,否则 barDragging 会停在 true。
    val latestOnDragging = rememberUpdatedState(onDraggingChange)
    DisposableEffect(Unit) {
        onDispose { latestOnDragging.value(false) }
    }

    // 结构尺寸(MIUI 观感)。**拇指与轨道必须共轴**:两者的"距右缘"用同一公式
    // 推出,不再各自 padding(旧版拇指 padding(end=11)+轨道 padding(end=20)
    // 在 offset 叠加后实际并不同轴,视觉上拇指偏左、轨道偏右)。
    val zoneWidth = 40.dp          // 手势命中带总宽(贴右缘,需覆盖拇指)
    val trackW = 4.dp              // 轨道宽(轨道已隐藏,仅保留共轴几何)
    val thumbW = 20.dp             // 拇指宽(参考图红框比例,较上一版缩小 1/3)
    val thumbH = 42.dp             // 拇指高(参考图红框比例,约 1:2.1)
    val trackTopPad = 12.dp        // 顶部内边距
    val trackBottomPad = 12.dp     // 底部内边距
    // 共同轴线:元素**中心**距屏幕右缘 edgeInset。
    // 参考图红框显示拇指**紧贴屏幕右缘**,故取 16dp(拇指右缘距屏约 6dp)。
    // ⚠️ offset 语义:`align(TopEnd)` 后元素**右缘**贴容器右缘,`offset.x` 是
    // 相对当前布局位置的位移 —— 所以右缘距屏幕右缘 = edgeInset - w/2,即
    // offset.x = -(edgeInset - w/2)。曾误写成 -(edgeInset + w/2),导致拇指
    // 整体偏左、与轨道不共轴(实测拇指右缘落在轨道左侧 15px)。
    val edgeInset = 16.dp
    val thumbInsetX = edgeInset - thumbW / 2      // 拇指右缘距屏幕右缘

    val idlePx = (cum[firstIndex.coerceIn(0, dayCount - 1)] + firstOffsetPx)
        .coerceIn(0f, totalScroll)
    val curPx = if (dragging) dragPx else idlePx
    currentPx = curPx
    val fraction = (curPx / totalScroll).coerceIn(0f, 1f)

    /** 像素 → (块下标, 块内偏移):累积高度二分(小米逐组累加的等价快路径)。 */
    fun pxToTarget(px: Float): Pair<Int, Int> {
        val p = px.coerceIn(0f, totalScroll)
        var lo = 0
        var hi = dayCount - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (cum[mid + 1] <= p) lo = mid + 1 else hi = mid
        }
        return lo to (p - cum[lo]).toInt()
    }

    // 年份比例标签(小米 ProportionTag 同源几何):每块归属年份 + 每年首块的内容像素坐标
    val chunkYears = remember(heightsPx) {
        Array(dayCount) { i ->
            java.time.Instant.ofEpochSecond(epochAt(i))
                .atZone(java.time.ZoneId.systemDefault()).year.toString()
        }
    }
    val yearTags = remember(heightsPx, chunkYears) {
        val out = mutableListOf<Pair<String, Float>>()
        var lastYear = ""
        for (i in 0 until dayCount) {
            val y = chunkYears[i]
            if (y != lastYear) {
                out += y to cum[i]
                lastYear = y
            }
        }
        out
    }
    // 年份标签只在**按住拖动**时浮现(2026-11-05,ui.md P0-4)。
    // 之前只要滚动就随拖动条一起出现,2022~2026 五个年份常年挂在右缘,
    // 与缩略图抢视线;而滚动本身已经能看清内容,年份是"拖动定位"时才需要的
    // 参照物。这里用 Animatable + graphicsLayer 驱动透明度,不走重组。
    val yearAlpha = remember { Animatable(0f) }
    LaunchedEffect(dragging) {
        yearAlpha.animateTo(
            if (dragging) 1f else 0f,
            tween(if (dragging) 140 else 220, easing = FastOutSlowInEasing),
        )
    }

    // 气泡展开动画(拖动开始 0.7→1,200ms;松手复位)
    val bubbleScale = remember { Animatable(0.7f) }
    LaunchedEffect(dragging) {
        if (dragging) {
            bubbleScale.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
        } else {
            bubbleScale.snapTo(0.7f)
        }
    }
    // 整条透明度过渡(替代 scaleIn:避免"从中心冒出"的观感)
    val barAlpha = remember { Animatable(0f) }
    LaunchedEffect(visible || dragging) {
        barAlpha.animateTo(
            if (visible || dragging) 1f else 0f,
            tween(180, easing = FastOutSlowInEasing),
        )
    }
    if (barAlpha.value <= 0.001f && !visible && !dragging) return

    BoxWithConstraints(
        modifier = modifier
            .width(zoneWidth)
            .fillMaxHeight()
            .graphicsLayer { alpha = barAlpha.value },
    ) {
        // 容器实测高度(修正 v5:hPx 取本容器约束,与轨道实际可用高度严格一致)
        val fullHPx = constraints.maxHeight.toFloat()
        val thumbHPx = with(density) { thumbH.toPx() }
        val topPadPx = with(density) { trackTopPad.toPx() }
        val bottomPadPx = with(density) { trackBottomPad.toPx() }
        // 轨道(含拇指)可移动区间
        val trackLenPx = (fullHPx - topPadPx - bottomPadPx).coerceAtLeast(thumbHPx)
        val travelPx = (trackLenPx - thumbHPx).coerceAtLeast(1f)
        // fraction=0 → 拇指顶=topPad;fraction=1 → 拇指底=容器底-bottomPad
        val thumbTopPx = topPadPx + fraction * travelPx
        val thumbCenterPx = thumbTopPx + thumbHPx / 2
        val haptic = LocalHapticFeedback.current

        // 年份标签绘制列表:内容像素 → 条上 Y,相邻 <24dp 丢弃(防重叠守卫)
        val drawnTags = buildList {
            var lastY = -9999f
            val minGapPx = with(density) { 26.dp.toPx() }
            for ((year, topContentPx) in yearTags) {
                val tagY = topPadPx + (topContentPx / totalScroll) * travelPx + thumbHPx / 2
                if (tagY < topPadPx || tagY > topPadPx + trackLenPx) continue
                if (tagY - lastY < minGapPx) continue
                lastY = tagY
                add(Triple(year, topContentPx, tagY))
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                // 只有按中拇指(±44dp)或落在轨道上才接管;其余位置穿透给照片
                .pointerInput(dayCount, fullHPx, trackLenPx, travelPx, topPadPx, totalScroll) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // 命中:容器本身只有 zoneWidth 宽(贴右缘),整块都是热区。
                        // 旧版用 size.width - zoneWidth/2 当门槛,把右半边的
                        // 命中区又切掉一半,导致"按在拖动条上也拖不动"(实测拖到底无反应)。
                        val onTrack = down.position.y in topPadPx..(topPadPx + trackLenPx)

                        // 年份标签的点按直达已移除:标签改为仅拖动时浮现(见 yearAlpha),
                        // 隐藏状态下不该存在看不见的热区。压缩到某一年的能力由
                        // "按轨道任意位置即跳转 + 拖动"覆盖。

                        // 命中判定:轨道区内即可(不必精准按中拇指——拇指只有 52dp 高,
                        // 要求按中会很难操作;MIUI 同样允许按轨道任意位置直接跳转)
                        if (!onTrack) return@awaitEachGesture

                        // 按下即接管:直接跳到按下位置对应的内容(小米同式,按下就有反馈)
                        // 拖动状态上报宿主:拖动中走"即时低清铺底"分支(白屏优化)
                        //
                        // ⚠️ 复位必须写在 finally 里(2026-11-06 修"停留后界面滑不动"):
                        // 旧版把 `dragging = false; onDraggingChange(false)` 写成 while
                        // 循环之后的两行,任何一次 CancellationException 都会跳过它们——
                        // pointerInput 的 key 变化(几何量重算)、组合销毁、系统打断手势,
                        // 都会让协程直接从 awaitPointerEvent() 抛出取消,于是 dragging
                        // 与宿主的 barDragging **永久停留在 true**。
                        try {
                            dragging = true
                            onDraggingChange(true)
                            val ratio0 = ((down.position.y - topPadPx - thumbHPx / 2) / travelPx)
                                .coerceIn(0f, 1f)
                            dragPx = ratio0 * totalScroll
                            val (idx0, off0) = pxToTarget(dragPx)
                            dragIndex = idx0
                            onScrollTo(idx0, off0)
                            var last = idx0
                            var lastOff = off0
                            var lastYear = chunkYears[idx0]

                            while (true) {
                                val event = awaitPointerEvent()
                                // 【关键】拖动全程无条件 consume:否则 LazyGrid 会把手势
                                // 抢去滚动内容,拖动条拖到一半就"跟丢"(实测拖到底只到 37%)
                                event.changes.forEach { c ->
                                    if (c.pressed) c.consume()
                                }
                                val change = event.changes.firstOrNull { it.pressed } ?: break

                                // 直接换算"拇指中心应处的位置",避免半拇指偏差逐次累积
                                val ratio = ((change.position.y - topPadPx - thumbHPx / 2) / travelPx)
                                    .coerceIn(0f, 1f)
                                dragPx = ratio * totalScroll

                                val (tIdx, tOff) = pxToTarget(dragPx)
                                // 节流:仅当块变化或块内偏移有明显变化(>8px)时回调,
                                // 避免每帧 launch 一个滚动协程互相抢占
                                if (tIdx != last || abs(tOff - lastOff) > 8) {
                                    if (tIdx != last) {
                                        // 跨越年份边界:线性马达轻振(小米拖动条同款反馈)
                                        if (chunkYears[tIdx] != lastYear) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            lastYear = chunkYears[tIdx]
                                        }
                                        last = tIdx
                                    }
                                    lastOff = tOff
                                    dragIndex = tIdx
                                    onScrollTo(tIdx, tOff)
                                }
                            }
                        } finally {
                            // 正常松手 / 手势被打断 / 本组件被取消,三条路径都复位
                            dragging = false
                            onDraggingChange(false)
                        }
                    }
                }
        ) {
            // ---- 导航轨道已隐藏 ----
            // 参考图红框只保留了拇指本身,不画贯穿导轨。轨道几何(trackTopPad/
            // trackBottomPad/trackW)仍参与 thumbTopPx 计算,保证拖到顶=第一张、
            // 拖到底=最后一张的映射不变。

            // ---- 拇指:白色实心胶囊 + 深灰实心上下三角(MIUI 参考图样式)----
            // 白胶囊在浅色照片/白底上会和背景糊在一起,因此描一圈极淡的灰边
            // (参考图背景是深色照片所以看不出,但本应用背景多变,必须补边)。
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.White,
                shadowElevation = if (dragging) 8.dp else 5.dp,
                border = androidx.compose.foundation.BorderStroke(
                    width = 0.5.dp,
                    color = Color(0x1A000000),
                ),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset {
                        IntOffset(
                            -with(density) { thumbInsetX.toPx() }.roundToInt(),
                            thumbTopPx.roundToInt(),
                        )
                    }
                    .width(thumbW)
                    .height(thumbH)
                    .graphicsLayer {
                        val s = if (dragging) 1.06f else 1f
                        scaleX = s
                        scaleY = s
                    },
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    // 上三角(实心,深灰)
                    SolidTriangle(up = true, tint = thumbArrowColor)
                    Spacer(Modifier.height(4.dp))
                    // 下三角
                    SolidTriangle(up = false, tint = thumbArrowColor)
                }
            }

            // ---- 年份标签:拖动时浮现参照,平时隐藏(alpha 由 yearAlpha 驱动)----
            drawnTags.forEach { (year, _, tagY) ->
                Text(
                    text = year,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .graphicsLayer {
                            // 透明度走绘制期读取:淡入淡出不触发重组
                            alpha = yearAlpha.value
                        }
                        .offset {
                            IntOffset(
                                -with(density) { (thumbInsetX + thumbW + 8.dp).toPx() }.roundToInt(),
                                (tagY - with(density) { 9.dp.toPx() }).roundToInt(),
                            )
                        },
                )
            }

            // ---- 拖动中:日期气泡(拇指左侧,右中为原点展开)----
            if (dragging) {
                val bubbleHalfPx = with(density) { 17.dp.toPx() }
                val bubbleTopPx = (thumbCenterPx - bubbleHalfPx)
                    .coerceIn(0f, fullHPx - with(density) { 34.dp.toPx() })
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
                    shadowElevation = 4.dp,
                    // requiredWidth 突破 zoneWidth 父约束:否则气泡被压窄、日期竖排
                    modifier = Modifier
                        .requiredWidth(IntrinsicSize.Min)
                        .align(Alignment.TopEnd)
                        .graphicsLayer {
                            scaleX = bubbleScale.value
                            scaleY = bubbleScale.value
                            transformOrigin = TransformOrigin(1f, 0.5f)
                        }
                        .offset {
                            IntOffset(
                                -with(density) { (thumbInsetX + 6.dp).toPx() }
                                    .roundToInt(),
                                bubbleTopPx.roundToInt(),
                            )
                        },
                ) {
                    Text(
                        text = Dates.tooltipLabel(epochAt(dragIndex)),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}
