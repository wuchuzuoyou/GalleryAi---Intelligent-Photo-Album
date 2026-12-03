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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.galleryai.ui.components.BadgeChipCore
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/**
 * 角标样式（二级页，设置页「缩略图 → 角标样式」进入）。
 *
 * 三档预设 + 常用 / 高级开关，任何手动改动都会把预设变成「自定义」。
 * 预览区用明暗两条渐变同时给出：暗舱与半透明框线在亮底最弱、在暗底最"隐形"，
 * 一屏能同时看到两个极端。
 */
@Composable
fun BadgeSettingsScreen(
    style: BadgeStyle,
    onStyleChanged: (BadgeStyle) -> Unit,
    onBack: () -> Unit,
) {
    /** 手动改动一律转为自定义档，避免"预设名对不上参数"。 */
    fun edit(block: BadgeStyle.() -> BadgeStyle) {
        onStyleChanged(style.block().copy(preset = PRESET_CUSTOM))
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface)
    ) {
        TopAppBar(
            title = "角标样式",
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = MiuixTheme.colorScheme.onSurface,
                    )
                }
            },
        )

        LazyColumn(
            modifier = Modifier.navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            // ---------- 预览 ----------
            item(key = "preview") {
                SmallTitle(text = "实时预览")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    Column(Modifier.padding(12.dp)) {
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
                            text = "上：浅色照片 ｜ 下：夜景。三级角标同屏对比，高度与宽度必须一致。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 10.dp, start = 2.dp),
                        )
                    }
                }
            }

            // ---------- 预设 ----------
            item(key = "preset") {
                SmallTitle(text = "预设")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    RadioButtonPreference(
                        title = "经典（v4.8.25，默认）",
                        summary = "透明底 · 100% 白框 · 圆头 · 文字软阴影 —— 与 vc180 逐像素一致",
                        selected = style.preset == PRESET_CLASSIC,
                        onClick = { onStyleChanged(BadgeStyle.CLASSIC) },
                    )
                    RadioButtonPreference(
                        title = "固件微雕",
                        summary = "1.15dp 平头细框 · 半透明白框 · 24% 微暗柔光舱 · 琥珀金中点 · 徕卡红点",
                        selected = style.preset == PRESET_FIRMWARE,
                        onClick = { onStyleChanged(BadgeStyle.FIRMWARE) },
                    )
                    RadioButtonPreference(
                        title = "自定义",
                        summary = if (style.preset == PRESET_CUSTOM) {
                            "当前为手动组合"
                        } else {
                            "改动下面任意一项即切换到自定义"
                        },
                        selected = style.preset == PRESET_CUSTOM,
                        onClick = { },
                    )
                }
            }

            // ---------- 常用 ----------
            item(key = "common") {
                SmallTitle(text = "常用")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    RadioButtonPreference(
                        title = "U·RAW 中点：琥珀金",
                        summary = "#F59E0B，2dp 实心圆",
                        selected = style.dot == DotMode.AMBER,
                        onClick = { edit { copy(dot = DotMode.AMBER) } },
                    )
                    RadioButtonPreference(
                        title = "U·RAW 中点：纯白",
                        summary = "与文字同色，最克制",
                        selected = style.dot == DotMode.WHITE,
                        onClick = { edit { copy(dot = DotMode.WHITE) } },
                    )
                    RadioButtonPreference(
                        title = "U·RAW 中点：随字体",
                        summary = "整串一个文本，中点来自字形（旧做法，两侧空白偏大）",
                        selected = style.dot == DotMode.FONT,
                        onClick = { edit { copy(dot = DotMode.FONT) } },
                    )
                    SwitchPreference(
                        title = "徕卡红点",
                        summary = "LEICA 前挂 2.2dp #E11D48 圆点",
                        checked = style.redDot,
                        onCheckedChange = { v -> edit { copy(redDot = v) } },
                    )
                    RadioButtonPreference(
                        title = "框内暗舱：24%",
                        summary = "亮底可读性最好，代价是变成一块淡灰圆角",
                        selected = style.scrimAlpha >= 0.2f,
                        onClick = { edit { copy(scrimAlpha = 0.24f, scrimRadiusDp = 3f) } },
                    )
                    RadioButtonPreference(
                        title = "框内暗舱：12%",
                        summary = "折中档，几乎察觉不到，只在纯白照片上起作用",
                        selected = style.scrimAlpha > 0f && style.scrimAlpha < 0.2f,
                        onClick = { edit { copy(scrimAlpha = 0.12f, scrimRadiusDp = 3f) } },
                    )
                    RadioButtonPreference(
                        title = "框内暗舱：透明",
                        summary = "不要底衬；可读性全靠框线与文字本身的亮度",
                        selected = style.scrimAlpha <= 0f,
                        onClick = { edit { copy(scrimAlpha = 0f) } },
                    )
                }
            }

            // ---------- 高级 ----------
            item(key = "advanced") {
                SmallTitle(text = "高级")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    SwitchPreference(
                        title = "RAW 对角双折框",
                        summary = "开启后普通 RAW 只画左上 / 右下两个角，与 U·RAW 拉开等级；关闭为四角（推荐）",
                        checked = !style.fourCorners,
                        onCheckedChange = { v -> edit { copy(fourCorners = !v) } },
                    )
                    SwitchPreference(
                        title = "框线圆头",
                        summary = "关闭为平切（相机蚀刻感，推荐）；开启是旧版圆头括号",
                        checked = style.capRound,
                        onCheckedChange = { v -> edit { copy(capRound = v) } },
                    )
                    SliderPreference(
                        title = "框线白度",
                        summary = "越低越退居其次。RAW 会比这个值再低一档",
                        value = style.frameAlpha,
                        valueRange = 0.3f..1f,
                        valueText = "${(style.frameAlpha * 100).roundToInt()}%",
                        onValueChange = { v ->
                            edit { copy(frameAlpha = v, rawFrameAlpha = (v - 0.1f).coerceAtLeast(0.3f)) }
                        },
                    )
                    SliderPreference(
                        title = "框线内收",
                        summary = "0 = 贴边（半线宽会溢出）；1.6dp 时框线整根落在暗舱内",
                        value = style.insetDp,
                        valueRange = 0f..3f,
                        valueText = "%.1f dp".format(style.insetDp),
                        onValueChange = { v -> edit { copy(insetDp = v) } },
                    )
                    SwitchPreference(
                        title = "文字 / 框线软阴影",
                        summary = "有暗舱时不需要；暗舱设为透明后建议打开，否则亮照片上会糊",
                        checked = style.shadow,
                        onCheckedChange = { v -> edit { copy(shadow = v) } },
                    )
                    SliderPreference(
                        title = "LEICA 字距",
                        summary = "0.9sp 为德系铭牌宽字距；0.3sp 是旧版紧凑排法",
                        value = style.leicaTrackingSp,
                        valueRange = 0f..1.6f,
                        valueText = "%.1f sp".format(style.leicaTrackingSp),
                        onValueChange = { v -> edit { copy(leicaTrackingSp = v) } },
                    )
                }
            }

            item(key = "tip") {
                Text(
                    text = "提示：三级角标的高度与字号是固定的（14dp / 9sp），不开放调整 —— " +
                        "同一屏里 DNG 与 JPEG 会混排，只要有哪一级高一点，一眼就能看出参差。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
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
