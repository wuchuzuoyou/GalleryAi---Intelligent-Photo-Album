package com.galleryai.ui.photos

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galleryai.ui.animation.LeicaMomentInterpolators
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 取景辅助 overlay —— 3D 构图候选卡片堆。
 *
 * 动效体系移植自《传奇一瞬》(xyz.shuncongci.leica 2.5.0)的智能构图预览
 * (a.Q4 + a.l5 + a.e5,REA 逆向,2026-10),并在此之上做了四项本地优化:
 *
 * 原版复刻部分:
 * - **候选磁吸**:候选裁剪矩形边吸附到 22×22 归一化格点(E1.x 原法:长边 22 格、
 *   短边按宽高比缩格)。原版候选由 GAIC 裁剪模型(gaic-mobilenetv2)产出,本版为
 *   启发式(全幅/中心 2/3/三分锚定/黄金偏置);接候选模型时把
 *   [suggestCompositionCandidates] 换成模型 proposals 即可,姿态/渲染零改动。
 * - **拖拽即姿态**:单指拖动直接累积候选堆绕 Y/X 轴的旋转角(横向增益 1.7、
 *   纵向 1.1,限位 ±0.85 / ±0.55 rad,l5.c 原参数)。
 * - **针孔透视**:四角经双旋转后按 3.8/(3.8−z) 透视除法投影(Q4.onDraw 原焦距),
 *   按平均深度排序画家算法绘制。
 * - **抬起阴影**:越凸向观察者的卡片投影越深越大(alpha 42/255 系、
 *   位移 2dp/4dp·深度,Q4 阴影原参数)。
 * - **纹理贴图**:android Matrix.setPolyToPoly(整图平面四角→投影四角) 仿射贴图,
 *   clipPath 露出卡片区域(Q4 原法,仿射近似而非真实网格扭曲)。
 * - **状态机 smootherstep**(l5.f):进入 700ms、退出 650ms、提卡 650ms;
 *   1450ms 候选切换大形变留待候选模型接入后启用
 *   ([LeicaMomentInterpolators.COMPOSITION_MORPH_MS])。
 *
 * 本地优化(相对原版的差异化):
 * - **静止卡片堆展开**:每张候选卡带递进 z 轴后撤 + 右上平面错位,
 *   静止时就是一摞可读的"照片堆",拖动前也能看出还有其他构图可选;
 * - **点选提卡**:点后面的卡片以 650ms smootherstep 抬到最前(带阴影生长),
 *   再点一张则旧卡落回——构图对比的核心交互;
 * - **甩动惯性**:拖拽速度按帧积分、指数衰减(τ=0.16s),松手后卡片堆带惯性滑行,
 *   比原版"松手即僵"更有物理感;限位处速度归零不顶墙;
 * - **零分配绘制**:Paint/Path/顶点缓冲全部 remember 复用,拖拽全程无 GC 抖动。
 */
@Composable
fun CompositionAssistOverlay(
    photoUri: Uri,
    animEnabled: Boolean,
    animSpeed: Float,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * 工作位图缓存(流畅度,2026-10-31):uri→2048px 位图,挂在查看器作用域——
     * 反复开关取景免重解码(2048px 解码 ~0.3-0.6s)。缓存的所有权在调用方
     * (随查看器销毁统一 recycle);null = 旧行为(自解码自回收)。
     */
    bitmapCache: MutableMap<String, android.graphics.Bitmap>? = null,
    /** 预留:应用最前候选时回调(归一化 LTRB);当前版本点按最前卡/空白仅退出。 */
    onSelect: ((left: Float, top: Float, right: Float, bottom: Float) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 解码 ~2048px 工作位图(档位对齐原版 SIZE_2048);有缓存命中即用,
    // 缓存模式下所有权在调用方(此处不 recycle)
    var bitmap by remember(photoUri) {
        mutableStateOf<android.graphics.Bitmap?>(bitmapCache?.get(photoUri.toString()))
    }
    var loadFailed by remember(photoUri) { mutableStateOf(false) }
    LaunchedEffect(photoUri) {
        val cached = bitmapCache?.get(photoUri.toString())
        if (cached != null) {
            bitmap = cached
            loadFailed = false
            return@LaunchedEffect
        }
        val bmp = withContext(Dispatchers.IO) { decodeForComposition(context, photoUri) }
        bitmap = bmp
        loadFailed = bmp == null
        if (bmp != null && bitmapCache != null) {
            bitmapCache[photoUri.toString()] = bmp
            while (bitmapCache.size > 2) {
                bitmapCache.remove(bitmapCache.keys.first())
            }
        }
    }
    DisposableEffect(photoUri) {
        onDispose {
            if (bitmapCache == null) {
                bitmap?.recycle()
            }
            bitmap = null
        }
    }

    val candidates = remember(bitmap) {
        bitmap?.let { suggestCompositionCandidates(it.width, it.height) } ?: emptyList()
    }

    // 姿态:拖拽直接累积(l5 HELD 态零插值);envelope = 进入/退出包络(0..1)
    var yaw by remember { mutableFloatStateOf(0f) }
    var pitch by remember { mutableFloatStateOf(0f) }
    // 甩动惯性速度(rad/s),拖拽中滑窗平滑,松手后按帧衰减
    var velYaw by remember { mutableFloatStateOf(0f) }
    var velPitch by remember { mutableFloatStateOf(0f) }
    val flingJob = remember { mutableStateOf<Job?>(null) }

    val envelope = remember { androidx.compose.animation.core.Animatable(0f) }
    var exiting by remember { mutableStateOf(false) }
    LaunchedEffect(photoUri, animEnabled, animSpeed) {
        if (animEnabled) {
            envelope.animateTo(
                1f,
                androidx.compose.animation.core.tween(
                    (LeicaMomentInterpolators.COMPOSITION_ENTER_MS * animSpeed).toInt(),
                    easing = LeicaMomentInterpolators.Smootherstep,
                ),
            )
        } else {
            envelope.snapTo(1f)
        }
    }
    fun exit() {
        if (exiting) return
        exiting = true
        flingJob.value?.cancel()
        scope.launch {
            if (animEnabled) {
                envelope.animateTo(
                    0f,
                    androidx.compose.animation.core.tween(
                        (LeicaMomentInterpolators.COMPOSITION_EXIT_MS * animSpeed).toInt(),
                        easing = LeicaMomentInterpolators.Smootherstep,
                    ),
                )
            } else {
                envelope.snapTo(0f)
            }
            onDismiss()
        }
    }
    BackHandler { exit() }

    // 提卡动画:每候选一个 0..1 抬升进度(同一时刻最多一张在最前)
    val lifts = remember(candidates) {
        Array(candidates.size) { androidx.compose.animation.core.Animatable(0f) }
    }
    var liftedIdx by remember(candidates.size) { mutableStateOf(-1) }
    fun liftTo(idx: Int) {
        scope.launch {
            val jobs = mutableListOf<Job>()
            val old = liftedIdx
            if (old in lifts.indices && old != idx) {
                jobs += launch { lifts[old].animateTo(0f, LIFT_SPEC) }
            }
            jobs += launch { lifts[idx].animateTo(1f, LIFT_SPEC) }
            jobs.forEach { it.join() }
            liftedIdx = idx
        }
    }
    fun dropLifted() {
        val old = liftedIdx
        if (old in lifts.indices) {
            scope.launch { lifts[old].animateTo(0f, LIFT_SPEC) }
        }
        liftedIdx = -1
    }

    // 绘制期产物给点击命中用(纯字段不进状态,写读都不触发重组);Paint 常驻复用
    val hit = remember(candidates) { HitState() }
    val paintCache = rememberPaints()

    Box(modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            val bmp = bitmap ?: return@Canvas
            if (candidates.isEmpty()) return@Canvas
            val s = envelope.value
            if (s <= 0.001f) return@Canvas

            // 暗幕(原版 drawColor #0D0E0F)
            drawRect(Color(0xFF0D0E0F), alpha = 0.98f * s)

            // 照片平面适配:全幅卡片静止时 = 视图内 letterbox(留 5% 呼吸边)
            val viewW = size.width
            val viewH = size.height
            val fit = min(viewW / bmp.width, viewH / bmp.height) * 0.95f
            // 透视单位:半长边 = 1(焦距 3.8 在该单位下是"轻微 3D",同 Q4 观感)
            val unit = max(bmp.width, bmp.height) / 2f
            // 进入散开:姿态缩放 0.12→1(l5 状态 0 的 pose.c 包络)
            val spread = 0.12f + 0.88f * LeicaMomentInterpolators.Smootherstep.transform(s)
            // 阴影位移的 px(DrawScope 作用域换算)
            val shadowDx = 2.dp.toPx()
            val shadowDy = 4.dp.toPx()
            val hairline = 1.dp.toPx()

            // 每候选的平面四角(px,原点=照片中心,z=0 平面)+ 静止堆叠偏移
            ensureBuffers(hit, candidates.size)
            val flat = hit.flat
            for (i in candidates.indices) {
                val r = candidates[i]
                val stackX = REST_DX * i * unit * spread
                val stackY = REST_DY * i * unit * spread
                val l = (r[0] * bmp.width - bmp.width / 2f) * fit + stackX
                val t = (r[1] * bmp.height - bmp.height / 2f) * fit + stackY
                val rr = (r[2] * bmp.width - bmp.width / 2f) * fit + stackX
                val b = (r[3] * bmp.height - bmp.height / 2f) * fit + stackY
                flat[i][0] = l; flat[i][1] = t; flat[i][2] = rr; flat[i][3] = t
                flat[i][4] = rr; flat[i][5] = b; flat[i][6] = l; flat[i][7] = b
            }

            // 3D 投影:先绕 Y(yaw) 再绕 X(pitch),透视 3.8/(3.8−z);
            // 静止堆叠 z 与提卡 z 在旋转后直接加到深度上(永远后撤/前凸,不随姿态翻转)
            val cy = cos(yaw)
            val sy = sin(yaw)
            val cx = cos(pitch)
            val sx = sin(pitch)
            val projected = hit.quads
            val depths = hit.depths
            for (i in flat.indices) {
                val c = flat[i]
                val out = projected[i]
                val zStack = -REST_Z * i + lifts[i].value * LIFT_Z
                val yLift = -lifts[i].value * LIFT_RISE
                var zSum = 0f
                for (k in 0 until 4) {
                    val x0 = c[k * 2] / unit * spread
                    val y0 = c[k * 2 + 1] / unit * spread + yLift
                    val x1 = x0 * cy
                    val z1 = -x0 * sy
                    val y2 = y0 * cx - z1 * sx
                    val z2 = y0 * sx + z1 * cx + zStack
                    val persp = FOCAL / (FOCAL - z2)
                    out[k * 2] = x1 * persp * unit + viewW / 2f
                    out[k * 2 + 1] = y2 * persp * unit + viewH / 2f
                    zSum += z2
                }
                depths[i] = zSum / 4f
            }

            // 画家算法:深度小(远,z 小)先画;深度相同时索引大的先画
            var maxDepth = Float.NEGATIVE_INFINITY
            var minDepth = Float.POSITIVE_INFINITY
            var front = 0
            for (i in flat.indices) {
                if (depths[i] > maxDepth) { maxDepth = depths[i]; front = i }
                if (depths[i] < minDepth) minDepth = depths[i]
            }
            val depthRange = (maxDepth - minDepth).coerceAtLeast(1e-6f)
            val order = hit.order
            for (i in flat.indices) order[i] = i
            for (a in 1 until flat.size) {  // 小数组插入排序,零分配
                val v = order[a]
                var b = a - 1
                while (b >= 0 && depths[order[b]] > depths[v]) { order[b + 1] = order[b]; b-- }
                order[b + 1] = v
            }
            hit.front = front

            // 纹理与描边走 nativeCanvas(setPolyToPoly 是 android Matrix 能力,Q4 原法)
            val native = drawContext.canvas.nativeCanvas
            val texPaint = paintCache.tex
            val outlinePaint = paintCache.outline
            val guidePaint = paintCache.guide
            outlinePaint.strokeWidth = hairline
            guidePaint.strokeWidth = hairline
            val src = hit.src
            src[0] = 0f; src[1] = 0f
            src[2] = bmp.width.toFloat(); src[3] = 0f
            src[4] = bmp.width.toFloat(); src[5] = bmp.height.toFloat()
            src[6] = 0f; src[7] = bmp.height.toFloat()

            for (pos in flat.indices) {
                val idx = order[pos]
                val p = projected[idx]
                val isFront = idx == front
                val behind = ((maxDepth - depths[idx]) / depthRange).coerceIn(0f, 1f)
                val lift = ((depths[idx] - minDepth) / depthRange).coerceIn(0f, 1f)
                val alpha = ((1f - 0.45f * behind) * s).coerceIn(0f, 1f)

                val path = hit.paths[idx]
                path.reset()
                path.moveTo(p[0], p[1])
                path.lineTo(p[2], p[3])
                path.lineTo(p[4], p[5])
                path.lineTo(p[6], p[7])
                path.close()

                // 抬起阴影(Q4:alpha 42/255 系,位移 2dp/4dp × 抬升量)
                if (lift > 0.02f) {
                    val sp = hit.shadowPath
                    sp.reset()
                    sp.moveTo(p[0] + shadowDx * lift, p[1] + shadowDy * lift)
                    sp.lineTo(p[2] + shadowDx * lift, p[3] + shadowDy * lift)
                    sp.lineTo(p[4] + shadowDx * lift, p[5] + shadowDy * lift)
                    sp.lineTo(p[6] + shadowDx * lift, p[7] + shadowDy * lift)
                    sp.close()
                    drawPath(sp, Color.Black, alpha = (42f / 255f) * lift * s)
                }

                // 卡片底色(未贴到纹理时的兜底,暗一档的相纸色;深卡加深成景深雾)
                drawPath(path, Color(0xFF1A1B1C), alpha = alpha * (1f - 0.25f * behind))

                // 纹理:setPolyToPoly(整图平面四角→投影四角) + native clipPath
                val m = hit.m
                m.reset()
                if (m.setPolyToPoly(src, 0, p, 0, 4)) {
                    val save = native.save()
                    native.clipPath(path.asAndroidPath())
                    native.concat(m)
                    texPaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
                    native.drawBitmap(bmp, 0f, 0f, texPaint)
                    if (isFront) {
                        // 最前卡片叠加三分构图参考线(沿投影四边线性插值)
                        for (f in listOf(1f / 3f, 2f / 3f)) {
                            native.drawLine(
                                p[0] + (p[2] - p[0]) * f, p[1] + (p[3] - p[1]) * f,
                                p[6] + (p[4] - p[6]) * f, p[7] + (p[5] - p[7]) * f,
                                guidePaint,
                            )
                            native.drawLine(
                                p[0] + (p[6] - p[0]) * f, p[1] + (p[7] - p[1]) * f,
                                p[2] + (p[4] - p[2]) * f, p[3] + (p[5] - p[3]) * f,
                                guidePaint,
                            )
                        }
                    }
                    native.restoreToCount(save)
                }
                // 最前卡片细描边(暖白,相纸观感)
                if (isFront) {
                    outlinePaint.alpha = (0.35f * s * 255f).toInt().coerceIn(0, 255)
                    native.drawPath(path.asAndroidPath(), outlinePaint)
                }
            }
        }

        // 手势:拖拽 = 姿态 + 甩动惯性;点按 = 提卡/退出(l5.c 参数 + 本地惯性优化)
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(candidates.size) {
                    detectDragGestures(
                        onDragStart = {
                            flingJob.value?.cancel()
                            velYaw = 0f
                            velPitch = 0f
                        },
                        onDrag = { change, amount ->
                            change.consume()
                            val instYaw = amount.x / size.width * DRAG_SENS_X
                            val instPitch = amount.y / size.height * DRAG_SENS_Y
                            yaw = (yaw + instYaw).coerceIn(-YAW_LIMIT, YAW_LIMIT)
                            pitch = (pitch + instPitch).coerceIn(-PITCH_LIMIT, PITCH_LIMIT)
                            // 速度滑窗平滑(按 ~16ms/帧 折算 rad/s)
                            velYaw = velYaw * 0.6f + (instYaw / 0.016f) * 0.4f
                            velPitch = velPitch * 0.6f + (instPitch / 0.016f) * 0.4f
                        },
                        onDragEnd = {
                            // 甩动惯性:按帧积分 + 指数衰减(τ=0.16s),限位处速度归零
                            flingJob.value = scope.launch {
                                var last = androidx.compose.runtime.withFrameNanos { it }
                                while (true) {
                                    val now = androidx.compose.runtime.withFrameNanos { it }
                                    val dt = ((now - last) / 1e9f).coerceIn(1e-4f, 0.05f)
                                    last = now
                                    if (abs(velYaw) < FLING_STOP && abs(velPitch) < FLING_STOP) break
                                    val nextYaw = yaw + velYaw * dt
                                    val nextPitch = pitch + velPitch * dt
                                    if (nextYaw <= -YAW_LIMIT || nextYaw >= YAW_LIMIT) velYaw = 0f
                                    if (nextPitch <= -PITCH_LIMIT || nextPitch >= PITCH_LIMIT) velPitch = 0f
                                    yaw = nextYaw.coerceIn(-YAW_LIMIT, YAW_LIMIT)
                                    pitch = nextPitch.coerceIn(-PITCH_LIMIT, PITCH_LIMIT)
                                    val damp = exp(-dt / FLING_TAU)
                                    velYaw *= damp
                                    velPitch *= damp
                                }
                            }
                        },
                    )
                }
                .pointerInput(candidates.size, lifts) {
                    detectTapGestures { offset ->
                        val quads = hit.quads
                        val order = hit.order
                        if (loadFailed || quads.isEmpty()) {
                            exit()
                            return@detectTapGestures
                        }
                        // 命中检测:从最前(绘制序末尾)往回找第一个包含点的卡片
                        var hitIdx = -1
                        for (pos in quads.indices.reversed()) {
                            val idx = order[pos]
                            if (pointInQuad(quads[idx], offset.x, offset.y)) {
                                hitIdx = idx
                                break
                            }
                        }
                        when {
                            hitIdx == -1 -> exit()                    // 空白处返回
                            hitIdx == hit.front -> exit()             // 最前卡确认返回
                            else -> liftTo(hitIdx)                    // 提卡到最前
                        }
                    }
                },
        )

        // 解码失败空态
        if (loadFailed) {
            Text(
                "暂时无法预览这张照片",
                color = Color(0xFFEDE6D8).copy(alpha = 0.72f),
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // 操作提示(随包络淡入,绘制期读值零重组)
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 48.dp)
                .graphicsLayer { alpha = envelope.value },
        ) {
            Text(
                "拖动旋转视角 · 点卡片置前 · 点空白返回",
                color = Color(0xFFEDE6D8).copy(alpha = 0.72f),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}

// ===== 几何常量(Q4/a.l5 原参数 + 本地堆叠/提卡参数) =====

/** 针孔投影焦距(Q4.onDraw 的 3.8f) */
private const val FOCAL = 3.8f

/** 姿态限位(l5.c):yaw ±0.85rad,pitch ±0.55rad */
private const val YAW_LIMIT = 0.85f
private const val PITCH_LIMIT = 0.55f

/** 拖拽增益(l5.c):横向 1.7、纵向 1.1(按视图宽高归一) */
private const val DRAG_SENS_X = 1.7f
private const val DRAG_SENS_Y = 1.1f

/** 磁吸格点数:长边 22 格(E1.x 原参数) */
private const val LATTICE_LONG = 22

/** 静止堆叠:第 i 张后撤 REST_Z·i(透视单位),右上错位(REST_DX,REST_DY)·i */
private const val REST_Z = 0.10f
private const val REST_DX = 0.055f
private const val REST_DY = -0.045f

/** 提卡:抬到最前时的 z 增量与上升量(透视单位) */
private const val LIFT_Z = 1.1f
private const val LIFT_RISE = 0.06f

/** 甩动惯性:衰减时间常数与停止阈值(rad/s) */
private const val FLING_TAU = 0.16f
private const val FLING_STOP = 0.03f

/** 提卡动画规格:650ms 五次 smootherstep(l5 状态 1 退出段同参) */
private val LIFT_SPEC = androidx.compose.animation.core.tween<Float>(
    LeicaMomentInterpolators.COMPOSITION_EXIT_MS,
    easing = LeicaMomentInterpolators.Smootherstep,
)

/** 绘制期命中/缓冲(纯可变字段,不进 Compose 状态:写读均不触发重组) */
private class HitState {
    var quads: Array<FloatArray> = emptyArray()
    var depths: FloatArray = FloatArray(0)
    var order: IntArray = IntArray(0)
    var paths: Array<Path> = emptyArray()
    var flat: Array<FloatArray> = emptyArray()
    var shadowPath: Path = Path()
    var m: android.graphics.Matrix = android.graphics.Matrix()
    var src: FloatArray = FloatArray(8)
    var front: Int = 0
}

private fun ensureBuffers(hit: HitState, size: Int) {
    if (hit.flat.size != size) {
        hit.flat = Array(size) { FloatArray(8) }
        hit.quads = Array(size) { FloatArray(8) }
        hit.depths = FloatArray(size)
        hit.order = IntArray(size)
        hit.paths = Array(size) { Path() }
        hit.src = FloatArray(8)
    }
}

/** 复用绘期 Paint(零分配);颜色固定,逐帧只改 alpha/线宽 */
private class OverlayPaints {
    val tex = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        isFilterBitmap = true
    }
    val outline = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        color = Color(0xFFEDE6D8).toArgb()
    }
    val guide = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        color = Color(0x80EDE6D8).toArgb()
    }
}

@Composable
private fun rememberPaints(): OverlayPaints = remember { OverlayPaints() }

/** 凸四边形命中:叉积同号判定 */
private fun pointInQuad(q: FloatArray, x: Float, y: Float): Boolean {
    var sign = 0
    for (k in 0 until 4) {
        val x1 = q[k * 2]
        val y1 = q[k * 2 + 1]
        val j = (k + 1) % 4
        val x2 = q[j * 2]
        val y2 = q[j * 2 + 1]
        val cross = (x2 - x1) * (y - y1) - (y2 - y1) * (x - x1)
        val s = if (cross > 0f) 1 else if (cross < 0f) -1 else 0
        if (s == 0) continue
        if (sign == 0) sign = s else if (s != sign) return false
    }
    return true
}

/**
 * 启发式构图候选(归一化 LTRB)。原版由 GAIC 裁剪模型给出 proposals 后
 * 统一磁吸格点(E1.x);本版用等价形状的启发式 proposals:全幅 +
 * 中心 2/3(同比例)+ 按宽高比的三分锚定/黄金偏置,再磁吸去重,≤4 个。
 */
internal fun suggestCompositionCandidates(w: Int, h: Int): List<FloatArray> {
    if (w <= 0 || h <= 0) return emptyList()
    val aspect = w.toFloat() / h
    val proposals = mutableListOf(
        floatArrayOf(0f, 0f, 1f, 1f),
        floatArrayOf(1f / 6f, 1f / 6f, 5f / 6f, 5f / 6f),
    )
    if (aspect >= 1.2f) {
        proposals.add(floatArrayOf(0f, 0f, 2f / 3f, 1f))
        proposals.add(floatArrayOf(1f / 3f, 0f, 1f, 1f))
    } else if (aspect <= 0.83f) {
        proposals.add(floatArrayOf(0f, 0f, 1f, 2f / 3f))
        proposals.add(floatArrayOf(0f, 1f / 3f, 1f, 1f))
    } else {
        proposals.add(floatArrayOf(0.08f, 0.08f, 0.75f, 0.75f))
        proposals.add(floatArrayOf(0.25f, 0.25f, 0.92f, 0.92f))
    }
    // 磁吸:长边 22 格、短边按比例(E1.x 原式)
    val shortCells = max(1, (LATTICE_LONG / max(aspect, 1f / aspect)).roundToInt())
    val cellsX = if (aspect >= 1f) LATTICE_LONG else shortCells
    val cellsY = if (aspect >= 1f) shortCells else LATTICE_LONG
    val xs = (0..cellsX).map { it.toFloat() / cellsX }.toMutableSet()
    val ys = (0..cellsY).map { it.toFloat() / cellsY }.toMutableSet()
    for (p in proposals) {
        xs.add(p[0]); xs.add(p[2])
        ys.add(p[1]); ys.add(p[3])
    }
    fun snap(set: Set<Float>, v: Float): Float = set.minByOrNull { abs(it - v) } ?: v
    return proposals.map { p ->
        floatArrayOf(snap(xs, p[0]), snap(ys, p[1]), snap(xs, p[2]), snap(ys, p[3]))
    }.distinctBy { it.toList() }.take(4)
}

/** 解码取景工作位图(最长边 ≤2048px,inSampleSize 下采样,对齐原版 SIZE_2048) */
private fun decodeForComposition(context: android.content.Context, uri: Uri): android.graphics.Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching {
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
    }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 2048) sample *= 2
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
    }
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        }
    }.getOrNull()
}
