package com.galleryai.leica

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ColorMatrixColorFilter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.pow
import kotlin.math.roundToInt

private val M3_BG = Color(0xFF0C0C0C)
private val LEICA_RED = Color(0xFFE20612)

/**
 * M3 确认页（点「徕卡一瞬」胶囊后、处理前的预览页，仿小米相册 M3 页）：
 * 黑底 + ✕ + LEICA M3 logo 行 + **清晰照片预览** + 底部「开始处理」+ ⓘ。
 *
 * **手动曝光**：在照片上横向拖动——向右拉增亮、向左拉减暗，范围 ±2EV，
 * 松手保持；拖动中预览用 ColorMatrix 近似（gamma 域乘 2^ev，GPU 零延迟），
 * 成片由引擎用 linear 光域 LUT 精确执行（见 [M3Engine.exposureLut]）。
 */
@Composable
fun M3PreviewScreen(
    vm: M3ViewerViewModel,
    state: M3ViewerViewModel.State,
    onDismiss: () -> Unit,
) {
    var showInfo by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }

    Box(
        Modifier
            .fillMaxSize()
            .background(M3_BG),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            // ✕ 关闭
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

            // 中部：清晰照片预览（横向拖动调曝光）
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = state.preview
                if (bmp == null) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(Color(0xFF161616)),
                    )
                } else {
                    val gain = 2.0.pow(state.ev.toDouble()).toFloat()
                    // Compose ColorMatrix 无 setScale,直接构造 4x5 矩阵(gamma 域近似)
                    val matrix = remember(gain) {
                        ColorMatrix(
                            floatArrayOf(
                                gain, 0f, 0f, 0f, 0f,
                                0f, gain, 0f, 0f, 0f,
                                0f, 0f, gain, 0f, 0f,
                                0f, 0f, 0f, 1f, 0f,
                            ),
                        )
                    }
                    // pointerInput(Unit) 只启动一次,内部不能直接读 state.ev(会捕获
                    // 首帧旧值)——用 rememberUpdatedState 镜像最新值
                    val currentEv by rememberUpdatedState(state.ev)
                    androidx.compose.foundation.Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "M3 预览（左右拖动调整曝光）",
                        contentScale = ContentScale.Fit,
                        colorFilter = ColorMatrixColorFilter(matrix),
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                var startEv = 0f
                                var dragTotal = 0f // 累计拖动量（amount 是单步增量,必须自己累计）
                                detectDragGestures(
                                    onDragStart = {
                                        startEv = currentEv
                                        dragTotal = 0f
                                        dragging = true
                                    },
                                    onDragEnd = { dragging = false },
                                    onDragCancel = { dragging = false },
                                ) { change, amount ->
                                    change.consume()
                                    dragTotal += amount.x
                                    // 600px = 1EV：全屏宽约 2.4EV 行程，手感适中
                                    vm.setEv(startEv + dragTotal / 600f)
                                }
                            },
                    )
                    // EV 指示（拖动时显示）
                    if (dragging || state.ev != 0f) {
                        Text(
                            text = (if (state.ev > 0) "+" else "") +
                                "%.1f EV".format(state.ev),
                            color = if (state.ev == 0f) Color.White.copy(alpha = 0.4f)
                            else LEICA_RED,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 14.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.Black.copy(alpha = 0.55f))
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            // 老版本 / 无底图变体提示（2026-11-08）：这类照片没有尾附的干净底图，
            // M3 只能以原图（已是显影过的成片）为底 → 影调会叠一层，必须提前讲清楚，
            // 否则用户会觉得"处理完更脏了"。
            val info = state.info
            if (state.phase == M3ViewerViewModel.Phase.PREVIEW && info != null &&
                info.detected && !info.hasCleanBase
            ) {
                Text(
                    text = if (info.source == LeicaTagSource.LEGACY_EXPORT) {
                        "旧版工具导出的成片 · 以原图为底显影（影调会再叠一层）"
                    } else {
                        "老版本照片未附带干净底图 · 以原图为底显影（保留原有影调）"
                    },
                    color = Color.White.copy(alpha = 0.5f),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 12.dp),
                )
            }

            // 底部：「开始处理」+ ⓘ
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 24.dp, bottom = 28.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .weight(1f)
                        .height(52.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(Color(0xFF2A2A2A))
                        .clickable { vm.beginProcess() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "开始处理",
                        color = Color.White,
                        fontSize = 16.sp,
                    )
                }
                Spacer(Modifier.width(16.dp))
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF2A2A2A))
                        .clickable { showInfo = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "ⓘ",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 16.sp,
                        fontStyle = FontStyle.Italic,
                    )
                }
            }
        }
    }

    if (showInfo) {
        AlertDialog(
            onDismissRequest = { showInfo = false },
            containerColor = Color(0xFF1C1C1C),
            titleContentColor = Color.White,
            textContentColor = Color.White.copy(alpha = 0.85f),
            title = { Text("LEICA M3 · 徕卡一瞬") },
            text = {
                Text(
                    "对徕卡一瞬照片进行 M3（Monopan 50 黑白胶片）二次处理，" +
                        "使用原厂 LegendRefine 影调与颗粒管线。\n\n" +
                        "在照片上左右拖动可调整曝光（±2 EV），" +
                        "处理时会以此曝光重新计算影调与颗粒。\n\n" +
                        "处理在设备端 GPU 上完成，通常 1-3 秒。",
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = { showInfo = false }) {
                    Text("知道了", color = Color.White)
                }
            },
        )
    }
}
