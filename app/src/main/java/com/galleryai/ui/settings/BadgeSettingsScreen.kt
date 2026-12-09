package com.galleryai.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galleryai.ui.components.AppleChoiceRow
import com.galleryai.ui.components.AppleDetailTopBar
import com.galleryai.ui.components.AppleGroupedCard
import com.galleryai.ui.components.AppleHairlineDivider
import com.galleryai.ui.components.AppleSectionHeader
import com.galleryai.ui.components.AppleSliderRow
import com.galleryai.ui.components.AppleSwitchRow
import com.galleryai.ui.components.BadgeChipCore
import com.galleryai.ui.theme.AppleTheme
import kotlin.math.roundToInt

@Composable
fun BadgeSettingsScreen(
    style: BadgeStyle,
    onStyleChanged: (BadgeStyle) -> Unit,
    onBack: () -> Unit,
) {
    val apple = AppleTheme.colors
    fun edit(block: BadgeStyle.() -> BadgeStyle) {
        onStyleChanged(style.block().copy(preset = PRESET_CUSTOM))
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(apple.groupedBackground),
    ) {
        AppleDetailTopBar(title = "角标样式", onBack = onBack)

        LazyColumn(
            modifier = Modifier.navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item(key = "preview") {
                AppleSectionHeader("实时预览")
                AppleGroupedCard {
                    Column(Modifier.padding(14.dp)) {
                        CompositionLocalProvider(LocalBadgeStyle provides style) {
                            PreviewStrip(
                                bg = Brush.linearGradient(
                                    listOf(Color(0xFFF4F1E9), Color(0xFFD9D3C6)),
                                ),
                            )
                            Box(Modifier.height(8.dp))
                            PreviewStrip(
                                bg = Brush.linearGradient(
                                    listOf(Color(0xFF1B1D21), Color(0xFF07080A)),
                                ),
                            )
                        }
                        Text(
                            text = "上：浅色照片 ｜ 下：夜景。三级角标同屏对比，高度与字号统一锁定。",
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            color = apple.secondaryLabel,
                            modifier = Modifier.padding(top = 10.dp, start = 2.dp),
                        )
                    }
                }
            }

            item(key = "preset") {
                AppleSectionHeader("预设")
                AppleGroupedCard {
                    AppleChoiceRow(
                        title = "经典（默认）",
                        subtitle = "透明底 · 100% 白框 · 圆头 · 文字软阴影",
                        selected = style.preset == PRESET_CLASSIC,
                        onClick = { onStyleChanged(BadgeStyle.CLASSIC) },
                    )
                    AppleHairlineDivider()
                    AppleChoiceRow(
                        title = "固件微雕",
                        subtitle = "1.15dp 平头细框 · 24% 微暗柔光舱 · 琥珀金中点 · 徕卡红点",
                        selected = style.preset == PRESET_FIRMWARE,
                        onClick = { onStyleChanged(BadgeStyle.FIRMWARE) },
                    )
                    AppleHairlineDivider()
                    AppleChoiceRow(
                        title = "自定义",
                        subtitle = if (style.preset == PRESET_CUSTOM) {
                            "当前为手动组合"
                        } else {
                            "改动下方任意参数后自动切至自定义"
                        },
                        selected = style.preset == PRESET_CUSTOM,
                        onClick = { },
                    )
                }
            }

            item(key = "common") {
                AppleSectionHeader("常用")
                AppleGroupedCard {
                    AppleChoiceRow(
                        title = "U·RAW 中点：琥珀金",
                        subtitle = "#F59E0B，2dp 实心圆",
                        selected = style.dot == DotMode.AMBER,
                        onClick = { edit { copy(dot = DotMode.AMBER) } },
                    )
                    AppleHairlineDivider()
                    AppleChoiceRow(
                        title = "U·RAW 中点：纯白",
                        subtitle = "与文字同色，最克制",
                        selected = style.dot == DotMode.WHITE,
                        onClick = { edit { copy(dot = DotMode.WHITE) } },
                    )
                    AppleHairlineDivider()
                    AppleChoiceRow(
                        title = "U·RAW 中点：随字体",
                        subtitle = "整串单一文本中点",
                        selected = style.dot == DotMode.FONT,
                        onClick = { edit { copy(dot = DotMode.FONT) } },
                    )
                    AppleHairlineDivider()
                    AppleSwitchRow(
                        title = "徕卡红点",
                        subtitle = "LEICA 前挂 2.2dp #E11D48 圆点",
                        checked = style.redDot,
                        onCheckedChange = { v -> edit { copy(redDot = v) } },
                    )
                    AppleHairlineDivider()
                    AppleChoiceRow(
                        title = "框内暗舱：24%",
                        subtitle = "亮底可读性最佳",
                        selected = style.scrimAlpha >= 0.2f,
                        onClick = { edit { copy(scrimAlpha = 0.24f, scrimRadiusDp = 3f) } },
                    )
                    AppleHairlineDivider()
                    AppleChoiceRow(
                        title = "框内暗舱：12%",
                        subtitle = "折中档，通透与可读平衡",
                        selected = style.scrimAlpha > 0f && style.scrimAlpha < 0.2f,
                        onClick = { edit { copy(scrimAlpha = 0.12f, scrimRadiusDp = 3f) } },
                    )
                    AppleHairlineDivider()
                    AppleChoiceRow(
                        title = "框内暗舱：透明",
                        subtitle = "无底衬，全靠框线与文字亮度",
                        selected = style.scrimAlpha <= 0f,
                        onClick = { edit { copy(scrimAlpha = 0f) } },
                    )
                }
            }

            item(key = "advanced") {
                AppleSectionHeader("高级微调")
                AppleGroupedCard {
                    AppleSwitchRow(
                        title = "RAW 对角双折框",
                        subtitle = "普通 RAW 仅绘制左上 / 右下双角以区分等级",
                        checked = !style.fourCorners,
                        onCheckedChange = { v -> edit { copy(fourCorners = !v) } },
                    )
                    AppleHairlineDivider()
                    AppleSwitchRow(
                        title = "框线圆头",
                        subtitle = "关闭为平切相机蚀刻感（推荐）",
                        checked = style.capRound,
                        onCheckedChange = { v -> edit { copy(capRound = v) } },
                    )
                    AppleHairlineDivider()
                    AppleSliderRow(
                        title = "框线白度",
                        subtitle = "越低越退居其次",
                        value = style.frameAlpha,
                        valueRange = 0.3f..1f,
                        valueText = "${(style.frameAlpha * 100).roundToInt()}%",
                        onValueChange = { v ->
                            edit { copy(frameAlpha = v, rawFrameAlpha = (v - 0.1f).coerceAtLeast(0.3f)) }
                        },
                    )
                    AppleHairlineDivider()
                    AppleSliderRow(
                        title = "框线内收",
                        subtitle = "0 = 贴边；1.6dp 时框线完整落于暗舱内",
                        value = style.insetDp,
                        valueRange = 0f..3f,
                        valueText = "%.1f dp".format(style.insetDp),
                        onValueChange = { v -> edit { copy(insetDp = v) } },
                    )
                    AppleHairlineDivider()
                    AppleSwitchRow(
                        title = "文字 / 框线软阴影",
                        subtitle = "透明暗舱下建议开启以防亮面发糊",
                        checked = style.shadow,
                        onCheckedChange = { v -> edit { copy(shadow = v) } },
                    )
                    AppleHairlineDivider()
                    AppleSliderRow(
                        title = "LEICA 字距",
                        subtitle = "0.9sp 为德系铭牌宽字距",
                        value = style.leicaTrackingSp,
                        valueRange = 0f..1.6f,
                        valueText = "%.1f sp".format(style.leicaTrackingSp),
                        onValueChange = { v -> edit { copy(leicaTrackingSp = v) } },
                    )
                }
            }

            item(key = "tip") {
                Text(
                    text = "提示：三级角标高度与字号固定（14dp / 9sp），确保 RAW 与 JPEG 混排时严格齐平。",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = apple.secondaryLabel,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp),
                )
            }
        }
    }
}

/** 一条背景 + 三枚角标（RAW / U·RAW / LEICA），用于设置页实时预览。 */
@Composable
private fun PreviewStrip(bg: Brush) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(70.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg),
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BadgeChipCore(tier = BadgeTier.RAW)
            BadgeChipCore(tier = BadgeTier.ULTRA)
            BadgeChipCore(tier = BadgeTier.LEICA)
        }
    }
}
