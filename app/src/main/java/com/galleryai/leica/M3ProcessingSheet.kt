package com.galleryai.leica

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ColorMatrixColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

private val M3_BG = Color(0xFF0C0C0C)
private val LEICA_RED = Color(0xFFE20612)

/**
 * 徕卡一瞬 M3 处理页（全屏 overlay），按 [M3ViewerViewModel.Phase] 分发：
 *
 * - PREVIEW    → [M3PreviewScreen]（确认页：清晰预览 + 拖动曝光 + 开始处理）；
 * - DEVELOPING → **显影动画（参考光子相机 CaptureDevelopLook 反相显影）**：
 *                点击「开始处理」立即播放——原始照片先呈黑白负片（灰度反相），
 *                随显影液扫过渐显为正片；处理完成（result 就绪）后真成片交叉
 *                淡入 + 定影闪，动画结束即显示成片（[M3ViewerViewModel.finishDevelop]）；
 * - DONE       → 定格成片 + 放弃/保存成片；
 * - FAILED     → 错误文案 + 关闭。
 */
@Composable
fun M3ProcessingSheet(
    vm: M3ViewerViewModel,
    state: M3ViewerViewModel.State,
    onDismiss: () -> Unit,
    onSave: (Boolean) -> Unit,
) {
    when (state.phase) {
        M3ViewerViewModel.Phase.PREVIEW -> M3PreviewScreen(vm, state, onDismiss)
        else -> DevelopingSheet(vm, state, onDismiss, onSave)
    }
}

@Composable
private fun DevelopingSheet(
    vm: M3ViewerViewModel,
    state: M3ViewerViewModel.State,
    onDismiss: () -> Unit,
    onSave: (Boolean) -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .zIndex(100f)
            .background(M3_BG),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            // ✕ 关闭（处理中 = 后台等待,任务不中断；完成 = 收起,结果保留可再开）
            Text(
                text = "✕",
                color = Color.White,
                fontSize = 20.sp,
                modifier = Modifier
                    .padding(start = 24.dp, top = 14.dp)
                    .clickable(onClick = onDismiss),
            )

            // logo 行：LEICA M3（左） + Leica 红圆（右）
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        "LEICA",
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.sp,
                    )
                    Text(
                        "M3",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 4.sp,
                    )
                }
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(LEICA_RED),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "Leica",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontStyle = FontStyle.Italic,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            // 中部：DEVELOPING=显影动画（负片→正片→成片交叉）；DONE=定格成片
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    state.phase == M3ViewerViewModel.Phase.DEVELOPING ->
                        DevelopAnimation(
                            preview = state.preview,
                            source = vm.sourceBitmap,
                            result = state.result,
                            onEnd = { vm.finishDevelop() },
                        )
                    state.phase == M3ViewerViewModel.Phase.DONE -> state.result?.let {
                        Image(
                            bitmap = it.asImageBitmap(),
                            contentDescription = "M3 成片",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    else -> PreviewBlurred(state) // FAILED：暗底模糊
                }
            }

            Spacer(Modifier.height(4.dp))

            // 状态文案
            val msg = when (state.phase) {
                M3ViewerViewModel.Phase.DEVELOPING ->
                    if (state.result == null) "正在显影 · M3 Monopan" else "定影中…"
                M3ViewerViewModel.Phase.DONE ->
                    "显影完成 · ${(state.elapsedMs / 100) / 10.0}s · 保存后进入相册"
                M3ViewerViewModel.Phase.FAILED -> "处理失败：${state.error}"
                else -> ""
            }
            Text(
                text = msg,
                color = if (state.phase == M3ViewerViewModel.Phase.FAILED) LEICA_RED
                else Color.White.copy(alpha = 0.85f),
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp),
            )

            // 底部按钮
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val shape = RoundedCornerShape(24.dp)
                val bg = Color(0xFF2A2A2A)
                when {
                    state.phase == M3ViewerViewModel.Phase.DEVELOPING -> {
                        ActionButton("后台等待", shape, bg, Modifier.weight(1f)) { onDismiss() }
                        ActionButton("取消处理", shape, bg, Modifier.weight(1f)) {
                            vm.cancel()
                            onDismiss()
                        }
                    }
                    state.phase == M3ViewerViewModel.Phase.DONE -> {
                        ActionButton("放弃", shape, bg, Modifier.weight(1f)) {
                            vm.dismissResult()
                            onDismiss()
                        }
                        ActionButton("保存成片", shape, Color(0xFF3D3D3D), Modifier.weight(1f)) {
                            vm.save(onSave)
                            onDismiss()
                        }
                    }
                    else -> {
                        ActionButton("关闭", shape, bg, Modifier.weight(1f)) {
                            vm.dismissResult()
                            onDismiss()
                        }
                    }
                }
            }
        }
    }
}

/**
 * M3 显影动画（参考光子相机 CaptureDevelopLook 的反相显影,自适应时长）——
 * **raw → jpg 的转变**，符合 Monopan 50 黑白胶片特性：
 *
 * 1. **负片显影段**（0→1.4s）：原始照片呈黑白负片（灰度反相 + blur 10dp）,
 *    显影液亮带自上而下扫过,银盐颗粒翻涌,负片渐显为灰度正片（反相系数
 *    -1→+1 插值,显影即"反转"的物理直觉）；
 * 2. **成片交叉段**（result 就绪触发,0.7s）：M3 引擎输出的真成片（影调+颗粒）
 *    交叉淡入覆盖,末段定影白闪,定格——动画结束即显示处理好的照片。
 *
 * 处理（~1s）快于负片段,通常交叉在负片近满时开始,全程无等待感。
 */
@Composable
private fun DevelopAnimation(
    preview: Bitmap?,
    source: Bitmap?,
    result: Bitmap?,
    onEnd: () -> Unit,
) {
    // 段 1：反相显影（负片→灰度正片）
    val invert = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        invert.animateTo(1f, tween(1400, easing = LinearEasing))
    }
    // 段 2：成片交叉（result 就绪触发）
    val cross = remember { Animatable(0f) }
    LaunchedEffect(result) {
        if (result != null) {
            cross.animateTo(1f, tween(700, easing = LinearEasing))
            onEnd()
        }
    }
    val t = invert.value // 0=负片 1=灰度正片
    val c = cross.value  // 0=未交叉 1=全成片
    val flash = if (c > 0.75f) {
        (sin(((c - 0.75f) / 0.25f) * PI).toFloat() * 0.28f)
    } else 0f

    // raw 层：优先全尺寸原图,退化到确认页预览小图
    val raw = source ?: preview
    // 银盐颗粒(固定种子)
    val grains = remember { List(360) { Offset(Random.nextFloat(), Random.nextFloat()) } }

    Box(Modifier.fillMaxSize()) {
        // 负片→正片层（灰度反相插值：inv=2t-1,offset 255×(1-t)）
        // ⚠️ inv 符号即"负→正"的方向:t=0 → -luma+255=255-luma(真负片),
        // t=1 → +luma(灰度正片)。曾误写成 1-2t:t=0 全白 blowout、t=1 全黑
        // ——显影动画收尾变成"白爆闪→黑谷→成片从黑里浮出"(2026-10-07 真机视频实锤)。
        if (raw != null && c < 1f) {
            val inv = 2f * t - 1f
            val matrix = remember(Math.round(t * 100)) {
                ColorMatrix(
                    floatArrayOf(
                        inv * 0.3086f, inv * 0.6094f, inv * 0.0820f, 0f, 255f * (1f - t),
                        inv * 0.3086f, inv * 0.6094f, inv * 0.0820f, 0f, 255f * (1f - t),
                        inv * 0.3086f, inv * 0.6094f, inv * 0.0820f, 0f, 255f * (1f - t),
                        0f, 0f, 0f, 1f, 0f,
                    ),
                )
            }
            val blurDp = 10.dp * (1f - t)
            Image(
                bitmap = raw.asImageBitmap(),
                contentDescription = "负片显影",
                contentScale = ContentScale.Fit,
                colorFilter = ColorMatrixColorFilter(matrix),
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (blurDp > 0.5.dp) {
                            Modifier.blur(blurDp, edgeTreatment = BlurredEdgeTreatment.Unbounded)
                        } else {
                            Modifier
                        },
                    ),
            )
        }

        // 成片交叉层（M3 引擎输出,影调+颗粒的真 JPG）
        if (result != null && c > 0f) {
            Image(
                bitmap = result.asImageBitmap(),
                contentDescription = "M3 显影",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(c),
            )
        }

        // 显影液亮带（跟随反相进度）+ 银盐颗粒（负片段活跃,交叉后消退）
        Canvas(Modifier.fillMaxSize()) {
            if (c < 1f) {
                val y = t * (size.height * 1.2f)
                val band = size.height * 0.10f
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.55f to Color.White.copy(alpha = 0.15f),
                        1f to Color.Transparent,
                        startY = y - band,
                        endY = y + band * 0.5f,
                    ),
                    topLeft = Offset(0f, y - band),
                    size = Size(size.width, band * 1.5f),
                )
                val grainA = 0.22f * (1f - c)
                grains.forEach { g ->
                    val jx = g.x + 0.004f * sin(t * 12.56f + g.y * 40f)
                    drawCircle(
                        color = if ((g.x * 7919).toInt() % 2 == 0) Color.Black else Color.White,
                        radius = size.minDimension * 0.0022f,
                        center = Offset(jx * size.width, g.y * size.height),
                        alpha = grainA,
                    )
                }
            }
        }

        // 定影闪
        if (flash > 0.005f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.White.copy(alpha = flash)),
            )
        }
    }
}

@Composable
private fun PreviewBlurred(state: M3ViewerViewModel.State) {
    val preview = state.preview
    if (preview == null) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xFF161616)),
        )
        return
    }
    Box(Modifier.fillMaxSize()) {
        Image(
            bitmap = preview.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .blur(22.dp, edgeTreatment = BlurredEdgeTreatment.Unbounded),
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.35f)),
        )
    }
}

@Composable
private fun ActionButton(
    text: String,
    shape: RoundedCornerShape,
    bg: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .height(48.dp)
            .clip(shape)
            .background(bg)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Color.White, fontSize = 15.sp)
    }
}
