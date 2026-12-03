package com.galleryai.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 玻璃效果调校(二级页,设置页「导航与底栏 → 玻璃效果调校」进入):
 * 模糊风格(半径/浓度)、液态玻璃栏体边缘(折射/边缘宽度/高光/色散)、
 * 选中药丸(染色/折射/描边)、通用(投影/色彩增强)。
 * 状态由 AppNavHost 持有、经设置页实时下发;本页只读写 [BottomBarPrefs.Tweaks]。
 */
@Composable
fun GlassSettingsScreen(
    barStyle: String,
    barTweaks: BottomBarPrefs.Tweaks,
    onBarTweaksChanged: (BottomBarPrefs.Tweaks) -> Unit,
    onBack: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface)
    ) {
        TopAppBar(
            title = "玻璃效果调校",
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
            // 边缘到边后导航栏 insets 不会自动消费:固定 24dp 会让最后一项
            // 压在手势条/三键导航下方,滚到底也露不出来
            modifier = Modifier.navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "card_blur") {
                SmallTitle(text = "玻璃表面")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    SliderPreference(
                        title = "模糊半径",
                        summary = "玻璃雾度：数值越大磨砂感越强",
                        value = barTweaks.blurRadiusDp,
                        valueRange = 8f..28f,
                        valueText = "${barTweaks.blurRadiusDp.roundToInt()} dp",
                        onValueChange = { onBarTweaksChanged(barTweaks.copy(blurRadiusDp = it)) },
                    )
                    SliderPreference(
                        title = "玻璃浓度",
                        summary = "材质的着色强度",
                        value = barTweaks.tintAlpha,
                        valueRange = 0.2f..0.85f,
                        valueText = "${(barTweaks.tintAlpha * 100).roundToInt()}%",
                        onValueChange = { onBarTweaksChanged(barTweaks.copy(tintAlpha = it)) },
                    )
                }
            }

            if (barStyle == BottomBarPrefs.STYLE_LIQUID) {
                item(key = "card_liquid_edge") {
                    SmallTitle(text = "液态玻璃(栏体边缘)")
                    Card(Modifier.padding(horizontal = 16.dp)) {
                        SliderPreference(
                            title = "折射深度",
                            summary = "底栏外缘的透镜位移强度",
                            value = barTweaks.refractionDp,
                            valueRange = 4f..26f,
                            valueText = "${barTweaks.refractionDp.roundToInt()} dp",
                            onValueChange = { onBarTweaksChanged(barTweaks.copy(refractionDp = it)) },
                        )
                        SliderPreference(
                            title = "边缘宽度",
                            summary = "底栏外缘折射/高光带的相对宽度",
                            value = barTweaks.edgeFraction,
                            valueRange = 0.06f..0.32f,
                            valueText = "${(barTweaks.edgeFraction * 100).roundToInt()}%",
                            onValueChange = { onBarTweaksChanged(barTweaks.copy(edgeFraction = it)) },
                        )
                        SliderPreference(
                            title = "高光强度",
                            summary = "玻璃表面定向高光亮度",
                            value = barTweaks.highlight,
                            valueRange = 0f..1.5f,
                            valueText = "%.1f".format(barTweaks.highlight),
                            onValueChange = { onBarTweaksChanged(barTweaks.copy(highlight = it)) },
                        )
                        SwitchPreference(
                            title = "边缘色散",
                            summary = "折射边缘的红蓝光谱分离(色差效果)；关闭后折射更纯净",
                            checked = barTweaks.dispersion,
                            onCheckedChange = { onBarTweaksChanged(barTweaks.copy(dispersion = it)) },
                        )
                    }
                }

                item(key = "card_pill") {
                    SmallTitle(text = "选中药丸(蓝色玻璃按钮)")
                    Card(Modifier.padding(horizontal = 16.dp)) {
                        SliderPreference(
                            title = "染色浓度",
                            summary = "药丸主色染色深浅：越高蓝色玻璃越明显",
                            value = barTweaks.pillTintAlpha,
                            valueRange = 0.02f..0.6f,
                            valueText = "${(barTweaks.pillTintAlpha * 100).roundToInt()}%",
                            onValueChange = { onBarTweaksChanged(barTweaks.copy(pillTintAlpha = it)) },
                        )
                        SliderPreference(
                            title = "折射强度",
                            summary = "药丸透镜折射倍率：0 为纯磨砂，2 为强烈折射",
                            value = barTweaks.pillLensScale,
                            valueRange = 0f..2f,
                            valueText = "%.1f×".format(barTweaks.pillLensScale),
                            onValueChange = { onBarTweaksChanged(barTweaks.copy(pillLensScale = it)) },
                        )
                        SliderPreference(
                            title = "描边强度",
                            summary = "药丸白色轮廓勾边：0 为无描边",
                            value = barTweaks.pillBorderAlpha,
                            valueRange = 0f..1f,
                            valueText = "${(barTweaks.pillBorderAlpha * 100).roundToInt()}%",
                            onValueChange = { onBarTweaksChanged(barTweaks.copy(pillBorderAlpha = it)) },
                        )
                    }
                }
            }

            item(key = "card_common") {
                SmallTitle(text = "通用")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    SliderPreference(
                        title = "投影强度",
                        summary = "底栏悬浮投影的深浅；0 为无影贴地感",
                        value = barTweaks.shadowStrength,
                        valueRange = 0f..1.5f,
                        valueText = "%.1f×".format(barTweaks.shadowStrength),
                        onValueChange = { onBarTweaksChanged(barTweaks.copy(shadowStrength = it)) },
                    )
                    if (barStyle == BottomBarPrefs.STYLE_LIQUID) {
                        SwitchPreference(
                            title = "色彩增强",
                            summary = "提升玻璃后内容的饱和度和对比",
                            checked = barTweaks.vibrancy,
                            onCheckedChange = { onBarTweaksChanged(barTweaks.copy(vibrancy = it)) },
                        )
                    }
                }
            }

            item(key = "tip") {
                Text(
                    text = "提示：玻璃效果由底栏背后内容实时采样，在色彩丰富的照片上最明显；" +
                        "纯色背景(白底/黑底)下玻璃感天然较弱。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
        }
    }
}
