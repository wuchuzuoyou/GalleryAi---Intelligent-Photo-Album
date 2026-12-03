package com.galleryai.ui.photos

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galleryai.composition.ui.lut.CompareIcon
import com.galleryai.dcp.DcpCatalog
import com.galleryai.dcp.DcpLens
import com.galleryai.viewmodel.DcpViewModel

/**
 * 查看器「DCP 相机外观」底部面板。
 *
 * 与 LUT 影调面板同一套观感与交互（浅色磨砂、限高滚动、按住对比、保存成片），
 * 但参数量级不同：DCP 只有「哪支镜头 profile / 光源 / 强度」三项，因此用
 * 横向镜头卡 + 光源分段 + 强度滑杆三行，一屏放得下，不做内部滚动依赖。
 *
 * ⚠️ 所在页面在导航采集层内：禁止 drawBackdrop/真背景模糊（native 递归崩溃），
 * 高不透明 + 细描边模拟毛玻璃，与 ViewerLutPanel 一致。
 */
private val PanelBg = Color(0xFB, 0xFB, 0xFD, 0xF5)
private val OnPanel = Color(0x1A, 0x1C, 0x20, 0xE6)
private val OnPanelSub = Color(0x5F, 0x66, 0x73, 0x99)
private val PanelStroke = Color(0x00, 0x00, 0x00, 0x14)
private val ChipBg = Color(0x00, 0x00, 0x00, 0x0A)
private val ChipBgSelected = Color(0x00, 0x00, 0x00, 0x14)
private val CardBgSelected = Color(0x10, 0x66, 0xF0, 0x1E)
private val CardStrokeSelected = Color(0x10, 0x66, 0xF0, 0x88)
private val Accent = Color(0xFF, 0x10, 0x66, 0xF0)

/** 面板最高占屏幕高的比例；照片让位量在宿主按此联动。 */
const val DCP_PANEL_MAX_FRACTION = 0.36f

@Composable
fun DcpProfilePanel(
    vm: DcpViewModel,
    show: Boolean,
    panelMaxHeight: Dp,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    AnimatedVisibility(
        visible = show,
        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = panelMaxHeight)
                .background(PanelBg, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .border(0.5.dp, PanelStroke, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            // 手柄条
            Box(
                Modifier
                    .padding(top = 8.dp, bottom = 6.dp)
                    .align(Alignment.CenterHorizontally)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0x1A, 0x1C, 0x20, 0x33)),
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "DCP 相机外观",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = OnPanel,
                    )
                    Text(
                        buildString {
                            append(vm.selectedProfile()?.name ?: "Adobe Standard")
                            append(" · 色相/饱和/影调层")
                        },
                        fontSize = 10.sp,
                        color = OnPanelSub,
                    )
                }
                Text(
                    "完成",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onDismiss() }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }

            if (vm.loading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(vertical = 14.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.width(16.dp).height(16.dp),
                        strokeWidth = 2.dp,
                        color = Accent,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("读取照片与 profile…", fontSize = 12.sp, color = OnPanelSub)
                }
                return@Column
            }

            vm.error?.let {
                Text(it, fontSize = 12.sp, color = Color(0xFF, 0xB3, 0x26, 0x1E))
                Spacer(Modifier.height(8.dp))
            }

            // 镜头卡：四支内置 profile（14 Ultra 四摄），自动匹配的那支带「自动」标记
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DcpCatalog.ENTRIES.forEach { entry ->
                    val selected = vm.selectedId == entry.id
                    // 手动切换后，只标出当前选中的配置。
                    val auto = selected && vm.guess?.lens == entry.lens
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (selected) CardBgSelected else ChipBg)
                            .border(
                                0.5.dp,
                                if (selected) CardStrokeSelected else Color.Transparent,
                                RoundedCornerShape(14.dp),
                            )
                            .clickable { vm.select(entry.id) }
                            .padding(vertical = 9.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                entry.title,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) Accent else OnPanel,
                                maxLines = 1,
                            )
                            if (auto) {
                                Spacer(Modifier.width(2.dp))
                                Text(
                                    "自动",
                                    fontSize = 8.sp,
                                    color = Color.White,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Accent)
                                        .padding(horizontal = 3.dp, vertical = 1.dp),
                                )
                            }
                        }
                        // 4 卡并排时 subtitle 不能写全 "Adobe Standard"，会挤成两行
                        Text(
                            "Adobe Std.",
                            fontSize = 8.sp,
                            color = OnPanelSub,
                            maxLines = 1,
                        )
                    }
                }
            }

            // 匹配信息：只做说明，不做门禁（外观层与机身无关，四支是 14U 的标定）
            Spacer(Modifier.height(8.dp))
            val guess = vm.guess
            val selectedLens = DcpCatalog.ENTRIES.firstOrNull { it.id == vm.selectedId }?.title
            Text(
                if (guess == null) {
                    "四支配置均为 14 Ultra 标定"
                } else {
                    buildString {
                        guess.bodyLabel?.let { append("$it · ") }
                        if (guess.lens == DcpLens.UNKNOWN) {
                            append("镜头未识别")
                        } else {
                            append("拍摄镜头 ${DcpCatalog.entryFor(guess.lens).title}")
                            guess.focal35?.let { append(" · 等效 ${it.toInt()} mm") }
                        }
                        selectedLens?.let { append(" · 当前校准 $it") }
                    }
                },
                fontSize = 10.sp,
                color = OnPanelSub,
            )

            // 光源：双光源 profile 的两张 HueSatMap，按色温权重插值
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("光源", fontSize = 12.sp, color = OnPanel)
                Spacer(Modifier.width(8.dp))
                LightChip("日光 D65", vm.illuminantWeight >= 0.5f) { vm.setIlluminant(1f) }
                Spacer(Modifier.width(6.dp))
                LightChip("暖光 StdA", vm.illuminantWeight < 0.5f) { vm.setIlluminant(0f) }
            }

            // 强度
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "强度 ${(vm.strength * 100).toInt()}%",
                    fontSize = 13.sp,
                    color = OnPanel,
                )
                Spacer(Modifier.weight(1f))
                // 按住对比原图（松手恢复）：覆盖层置 null → 原图，零重载
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (vm.comparing) ChipBgSelected else ChipBg)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onPress = {
                                    vm.updateComparing(true)
                                    tryAwaitRelease()
                                    vm.updateComparing(false)
                                },
                            )
                        }
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                ) {
                    CompareIcon(color = Accent, size = 13.dp)
                    Spacer(Modifier.width(5.dp))
                    Text(
                        if (vm.comparing) "原图" else "按住对比",
                        fontSize = 12.sp,
                        color = OnPanel,
                    )
                }
            }
            Slider(
                value = vm.strength,
                onValueChange = { vm.updateStrength(it) },
                valueRange = 0f..1f,
            )

            Spacer(Modifier.height(10.dp))
            val canSave = vm.selectedId != null && !vm.saving && vm.strength > 0f &&
                vm.preview != null
            Row(modifier = Modifier.fillMaxWidth()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (canSave) MaterialTheme.colorScheme.primary else ChipBg)
                        .clickable(enabled = canSave) {
                            vm.save { ok ->
                                if (ok) {
                                    onDismiss()
                                    onSaved()
                                }
                            }
                        }
                        .padding(vertical = 12.dp),
                ) {
                    Text(
                        if (vm.saving) "保存中…" else "保存成片",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (canSave) Color.White else OnPanelSub,
                    )
                }
            }
            Text(
                "只施加 profile 的外观层（色相/饱和/明度修正）；相机矩阵针对 RAW 传感器，" +
                    "对已显影照片不施加。四支为 14 Ultra 标定，14 Ultra 拍的片子最贴。" +
                    "渲染 ${vm.lastRenderMs}ms",
                fontSize = 9.sp,
                color = OnPanelSub,
                modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
            )
        }
    }
}

@Composable
private fun LightChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 11.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = if (selected) Accent else OnPanelSub,
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) CardBgSelected else ChipBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}
