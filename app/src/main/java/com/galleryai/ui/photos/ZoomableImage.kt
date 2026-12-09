package com.galleryai.ui.photos

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import coil.imageLoader
import coil.request.ImageRequest
import com.galleryai.data.MediaStoreThumbFetcher
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import coil.compose.AsyncImage
import com.galleryai.ui.animation.OppoInterpolators
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/** 双击缩放动画时长(ms,xv40.onDoubleTapEvent:translate/scale 均 300ms) */
private const val DOUBLE_TAP_MS = 300

/** snapback 回弹时长(ms,vs0 默认 250ms,双击/缩放才覆盖为 300ms) */
private const val SNAPBACK_MS = 250

/**
 * OPPO 过缩阻尼(qji.m21952y / OverScrollParameters):
 * 捏合超出上限的部分 ×0.5(overZoomOutScale),低于 1x 的部分 ×0.3(overZoomInScale);
 * 平移出界部分同用 0.3 阻尼(逐轴阻尼跟随手指)。
 */
private const val OVERZOOM_OUT = 0.5f
private const val OVERZOOM_IN = 0.3f
private const val OVERPAN = 0.3f

/**
 * OPPO 按图片分辨率分级的绝对最大缩放(iox.m15153b):
 * <1MP:1x、1-9MP:5.5x、9-36MP:15x、36-64MP:30x、>64MP:50x,下限 3x。
 * 分辨率未知时保守取 5x(旧版行为)。
 */
private fun maxZoomFor(megapixels: Float): Float {
    val table = when {
        megapixels <= 0f -> 5f
        megapixels < 1f -> 1f
        megapixels < 9f -> 5.5f
        megapixels < 36f -> 15f
        megapixels < 64f -> 30f
        else -> 50f
    }
    return table.coerceAtLeast(3f)
}

/** 单轴出界阻尼:界内自由,出界部分按 [factor] 打折(橡胶带手感) */
private fun dampAxis(v: Float, bound: Float, factor: Float): Float = when {
    bound <= 0f -> 0f
    v > bound -> bound + (v - bound) * factor
    v < -bound -> -bound + (v + bound) * factor
    else -> v
}

/**
 * 查看器内的可缩放图片(手势参数对齐 OPPO 相册)。
 *
 * 手势策略(与 HorizontalPager 共存的关键):
 * - 未放大(scale == 1)时单指拖动**不消费**——Pager 正常左右翻页;
 * - 双指捏合、或已放大后拖动——本组件消费手势,进行缩放/平移;
 * - 双击在 1x 与 2.5x(不超过分辨率上限)之间 300ms 动画切换,双击点锚定;
 * - 松手时越界量走 snapback 回弹(1-(1-t)^2.5,250ms);
 * - **下拉关闭**(xv40.onScroll → qji.mo6738g,报告 2.6):未放大时纵向优势下拉
 *   (纵向位移 > 2×touchSlop 且 > 1.5×横向)接管手势,照片跟手下移+轻微缩小,
 *   进度经 [onDragCloseProgress] 上报(驱动 chrome 淡出);松手进度 >0.25 触发
 *   [onDragCloseConfirm] 关闭,否则回弹。
 *
 * [sourceMegapixels] 传入媒体库里的原始像素数(百万像素),驱动最大缩放分级;
 * [onLoaded] 在解码成功后回报图片是否带 gainmap(Ultra HDR),供超动态显示使用。
 */
@Composable
fun ZoomableImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    sourceMegapixels: Float = 0f,
    /** LUT 实时预览覆盖层(1024px sRGB,随本组件缩放/平移变换一起动)。
     *  非 null 时淡入盖在原图上;null 时淡出回原图。恒 [model] 不再切换——
     *  消除「Uri↔Bitmap」model 交替触发 Coil 重载导致的闪烁。 */
    previewBitmap: Bitmap? = null,
    /** 高清显示层数据源(小米相册「高清显示」同构):非 null 且缩放 ≥1.1× 时,
     *  叠加原图分辨率区域解码层——放大即真像素而非位图插值。 */
    hdSource: HdSource? = null,
    onTap: (() -> Unit)? = null,
    onLoaded: ((hasGainmap: Boolean) -> Unit)? = null,
    /** 双击缩放/回弹动画时长倍率(设置页「动画速度」,1.0=标准)。 */
    speedScale: Float = 1f,
    onDragCloseProgress: ((Float) -> Unit)? = null,
    onDragCloseConfirm: (() -> Unit)? = null,
    photoAspectRatio: Float = 0f,
    photoModifier: Modifier = Modifier,
    onZoomChanged: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val scale = remember { Animatable(1f) }
    val offset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val maxScale = remember(sourceMegapixels) { maxZoomFor(sourceMegapixels) }
    val tap by rememberUpdatedState(onTap)
    val dragCloseProgress by rememberUpdatedState(onDragCloseProgress)
    val dragCloseConfirm by rememberUpdatedState(onDragCloseConfirm)
    val zoomChanged by rememberUpdatedState(onZoomChanged)
    LaunchedEffect(scale) {
        snapshotFlow { scale.value > 1.001f }.collect { zoomChanged(it) }
    }
    // 双击/回弹时长按设置页速度倍率缩放
    val doubleTapMs = (DOUBLE_TAP_MS * speedScale).toInt()
    val snapbackMs = (SNAPBACK_MS * speedScale).toInt()
    // 一批动画(双击/回弹)共用一个 Job:新手势按下时整批打断,避免 scale 停了 offset 还在飞
    var animJob by remember { mutableStateOf<Job?>(null) }

    // 预览覆盖层的"已显示"帧:非空时跟随 previewBitmap;退出淡出期间保持旧帧,
    // 避免 AnimatedVisibility 内容在退出动画中读到 null
    var shownPreview by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(previewBitmap) {
        if (previewBitmap != null) shownPreview = previewBitmap
    }

    // 容器尺寸(未变换):高清层据此做屏幕↔底图坐标换算
    var viewport by remember { mutableStateOf(IntSize.Zero) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { viewport = it }
            .pointerInput(speedScale, photoAspectRatio, maxScale) {
                detectTapGestures(
                    // 单击切换顶/底栏(沉浸式),双击缩放
                    onTap = { tap?.invoke() },
                    onDoubleTap = { pos ->
                        animJob?.cancel()
                        animJob = scope.launch {
                            val specScale = tween<Float>(doubleTapMs, easing = OppoInterpolators.DoubleTapZoom)
                            val specOffset = tween<Offset>(doubleTapMs, easing = OppoInterpolators.DoubleTapZoom)
                            val s = scale.value
                            if (s > 1.001f) {
                                // 已放大 → 双击缩回 1x 并归位
                                launch { scale.animateTo(1f, specScale) }
                                offset.animateTo(Offset.Zero, specOffset)
                            } else {
                                // 缩到 2.5x(不超过该图的分辨率上限),双击点锚定
                                val target = 2.5f.coerceAtMost(maxScale)
                                val c = Offset(size.width / 2f, size.height / 2f)
                                val raw = pos - c - ((pos - c - offset.value) * (target / s))
                                val bounds = photoPanBounds(size, photoAspectRatio, target)
                                val clamped = Offset(
                                    raw.x.coerceIn(-bounds.x, bounds.x),
                                    raw.y.coerceIn(-bounds.y, bounds.y),
                                )
                                launch { scale.animateTo(target, specScale) }
                                offset.animateTo(clamped, specOffset)
                            }
                        }
                    },
                )
            }
            .pointerInput(maxScale, speedScale, photoAspectRatio) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    animJob?.cancel()
                    var dragging = scale.value > 1.001f
                    // 下拉关闭状态(未放大 + 纵向优势拖动才进入)
                    var closeDragging = false
                    var accX = 0f
                    var accY = 0f
                    val slop = viewConfiguration.touchSlop * 2f
                    val dragRange = (size.height * 0.85f).coerceAtLeast(1f)
                    fun closeProgress(): Float =
                        if (closeDragging) (accY / dragRange).coerceIn(0f, 1f) else 0f
                    do {
                        val event = awaitPointerEvent()
                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()
                        // 出现捏合、多指、或已放大时接管手势;否则放行给 Pager 翻页
                        if (zoomChange != 1f || event.changes.size > 1) dragging = true
                        // 下拉关闭判定(报告 2.6):仅未放大且无捏合时,纵向位移超过
                        // 2×touchSlop 且纵向优势(>1.5×横向)、方向向下才接管——
                        // 斜拖/横拖仍交给 Pager 翻页
                        if (!dragging && !closeDragging &&
                            dragCloseProgress != null && dragCloseConfirm != null
                        ) {
                            accX += panChange.x
                            accY += panChange.y
                            if (accY > slop && accY > abs(accX) * 1.5f) {
                                closeDragging = true
                                dragging = true
                            }
                        } else if (closeDragging) {
                            // 接管后只累计纵向跟手量
                            accY += panChange.y
                        }
                        if (dragging) {
                            event.changes.forEach { change ->
                                if (change.positionChanged()) change.consume()
                            }
                            if (closeDragging) {
                                // 照片跟手下移(1:1)+ 轻微缩小(拖到底 0.88),
                                // 进度逐帧上报驱动 chrome 淡出——全部走 snapTo,
                                // 无重组,只有 graphicsLayer 重绘
                                val progress = closeProgress()
                                dragCloseProgress?.invoke(progress)
                                scope.launch {
                                    scale.snapTo(1f - 0.12f * progress)
                                    offset.snapTo(Offset(0f, accY))
                                }
                            } else {
                                val s0 = scale.value
                                var target = s0 * zoomChange
                                // 过缩阻尼:超上限 ×0.5,低于 1x ×0.3
                                target = when {
                                    target > maxScale -> maxScale + (target - maxScale) * OVERZOOM_OUT
                                    target < 1f -> 1f - (1f - target) * OVERZOOM_IN
                                    else -> target
                                }
                                // 受限协程(PointerInputScope)内不能直接调 suspend snapTo,
                                // 调度到外部 scope;同 dispatcher FIFO,顺序与同步版一致
                                scope.launch { scale.snapTo(target) }
                                if (target <= 1f) {
                                    scope.launch { offset.snapTo(Offset.Zero) }
                                } else {
                                    // 平移:界内自由跟随,出界部分 ×0.3
                                    val bounds = photoPanBounds(size, photoAspectRatio, target)
                                    val o0 = offset.value
                                    val centroid = event.calculateCentroid(useCurrent = false)
                                    val center = Offset(size.width / 2f, size.height / 2f)
                                    val focus = if (centroid == Offset.Unspecified) center else centroid
                                    val shift = (o0 - (focus - center)) * (target / s0 - 1f)
                                    val nx = dampAxis(o0.x + shift.x + panChange.x, bounds.x, OVERPAN)
                                    val ny = dampAxis(o0.y + shift.y + panChange.y, bounds.y, OVERPAN)
                                    scope.launch { offset.snapTo(Offset(nx, ny)) }
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    // 松手
                    if (closeDragging) {
                        val progress = closeProgress()
                        if (progress > 0.25f) {
                            // 超阈值:确认关闭。照片保持下拉位置,由查看器
                            // popExit fadeOut(300ms) 收尾——无跳变
                            dragCloseConfirm?.invoke()
                        } else {
                            // 未达阈值:回弹(OPPO snapback 曲线),进度即归零让
                            // chrome 淡回与照片回位(250ms)同步
                            animJob = scope.launch {
                                launch {
                                    scale.animateTo(
                                        1f, tween(snapbackMs, easing = OppoInterpolators.Snapback)
                                    )
                                }
                                offset.animateTo(
                                    Offset.Zero,
                                    tween(snapbackMs, easing = OppoInterpolators.Snapback),
                                )
                            }
                            dragCloseProgress?.invoke(0f)
                        }
                    } else if (dragging) {
                        // 越界 snapback(OPPO 缓出 1-(1-t)^2.5)
                        val s1 = scale.value
                        val targetScale = s1.coerceIn(1f, maxScale)
                        // 越界收缩时 offset 按缩放比例同步收回,再夹回边界内
                        val k = if (s1 > 1f) (targetScale - 1f) / (s1 - 1f) else 1f
                        val bounds = photoPanBounds(size, photoAspectRatio, targetScale)
                        val o1 = offset.value
                        val tx = (o1.x * k).coerceIn(-bounds.x, bounds.x)
                        val ty = (o1.y * k).coerceIn(-bounds.y, bounds.y)
                        if (targetScale != s1 || tx != o1.x || ty != o1.y) {
                            animJob = scope.launch {
                                launch {
                                    scale.animateTo(
                                        targetScale,
                                        tween(snapbackMs, easing = OppoInterpolators.Snapback),
                                    )
                                }
                                offset.animateTo(
                                    Offset(tx, ty),
                                    tween(snapbackMs, easing = OppoInterpolators.Snapback),
                                )
                            }
                        }
                    }
                }
            },
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                translationX = offset.value.x
                translationY = offset.value.y
            },
            contentAlignment = Alignment.Center,
        ) {
            val fitted = if (photoAspectRatio > 0f) Modifier.aspectRatio(photoAspectRatio)
                else Modifier.fillMaxSize()
            val context = LocalContext.current
            val viewerModel = remember(context, model) {
                if (model is Uri) {
                    val uriKey = model.toString()
                    val cache = context.imageLoader.memoryCache
                    val cachedThumb = cache?.keys
                        ?.asSequence()
                        ?.filter { it.key == uriKey }
                        ?.mapNotNull { k -> cache[k]?.bitmap }
                        ?.maxByOrNull { it.width * it.height }
                        ?.let { BitmapDrawable(context.resources, it) }
                    ImageRequest.Builder(context)
                        .data(model)
                        .crossfade(false)
                        .apply { if (cachedThumb != null) placeholder(cachedThumb) }
                        .setParameter(MediaStoreThumbFetcher.FULL_PREVIEW_PARAM, true, memoryCacheKey = "viewer")
                        .build()
                } else {
                    model
                }
            }
            // v5.1.5：撤掉 v5.1.4 的「1024 低清层 + 原尺寸淡入」。
            // 低清请求会命中 MediaStoreThumbFetcher，拿到的 RAW 缩略图偏暗，
            // 而原尺寸层没成功时用户就一直看到那张暗图 —— 比短暂白屏更糟。
            // 回到 v5.1.2 的单层原图解码（与 vc247 一致）；DNG 大图通过 DngPreviewLoader
            // 直接解码内嵌全分辨率 JPEG，避免 100% 查看时落在系统低清缩略图上模糊。
            AsyncImage(
                model = viewerModel,
                contentDescription = contentDescription,
                onSuccess = { state ->
                    val bitmap = (state.result.drawable as? BitmapDrawable)?.bitmap
                    onLoaded?.invoke(bitmap?.hasGainmap() == true)
                },
                modifier = fitted.then(photoModifier),
                contentScale = contentScale,
            )
            // 原图瓦片和预览共用底图的缩放和平移。
            HdTileLayer(
                source = hdSource,
                scaleProvider = { scale.value },
                offsetProvider = { offset.value },
                viewport = viewport,
                suppressed = previewBitmap != null,
                modifier = Modifier.fillMaxSize(),
            )
            // LUT 实时预览覆盖层:进入/退出 120ms 淡入淡出;换 LUT/拖强度时 preview
            // 直接替换像素(同节点原地更新,无 Coil 重载)——闪烁根治点
            AnimatedVisibility(
                visible = previewBitmap != null,
                enter = fadeIn(tween(120)),
                exit = fadeOut(tween(120)),
                modifier = Modifier.matchParentSize(),
            ) {
                shownPreview?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = contentScale,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}
