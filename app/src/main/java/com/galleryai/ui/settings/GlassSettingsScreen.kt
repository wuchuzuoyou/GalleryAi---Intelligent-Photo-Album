package com.galleryai.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galleryai.ui.components.AppleDetailTopBar
import com.galleryai.ui.components.AppleGroupedCard
import com.galleryai.ui.components.AppleHairlineDivider
import com.galleryai.ui.components.AppleSectionHeader
import com.galleryai.ui.components.AppleSliderRow
import com.galleryai.ui.components.AppleSwitchRow
import com.galleryai.ui.theme.AppleTheme
import kotlin.math.roundToInt

/**
 * Liquid Glass 效果调校（Apple HIG 分组卡片样式）。
 */
@Composable
fun GlassSettingsScreen(
    barStyle: String,
    barTweaks: BottomBarPrefs.Tweaks,
    onBarTweaksChanged: (BottomBarPrefs.Tweaks) -> Unit,
    onBack: () -> Unit,
) {
    val apple = AppleTheme.colors
    Column(
        Modifier
            .fillMaxSize()
            .background(apple.groupedBackground),
    ) {
        AppleDetailTopBar(title = "Liquid Glass 调校", onBack = onBack)

        LazyColumn(
            modifier = Modifier.navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item(key = "card_blur") {
                AppleSectionHeader("玻璃表面")
                AppleGroupedCard {
                    AppleSliderRow(
                        title = "模糊半径",
                        subtitle = "玻璃雾度：数值越大磨砂感越强",
                        value = barTweaks.blurRadiusDp,
                        valueRange = 8f..28f,
                        valueText = "${barTweaks.blurRadiusDp.roundToInt()} dp",
                        onValueChange = { onBarTweaksChanged(barTweaks.copy(blurRadiusDp = it)) },
                    )
                    AppleHairlineDivider()
                    AppleSliderRow(
                        title = "玻璃浓度",
                        subtitle = "材质的着色遮蔽强度",
                        value = barTweaks.tintAlpha,
                        valueRange = 0.2f..0.85f,
                        valueText = "${(barTweaks.tintAlpha * 100).roundToInt()}%",
                        onValueChange = { onBarTweaksChanged(barTweaks.copy(tintAlpha = it)) },
                    )
                }
            }

            if (barStyle == BottomBarPrefs.STYLE_LIQUID) {
                item(key = "card_liquid_edge") {
                    AppleSectionHeader("液态玻璃边缘透镜")
                    AppleGroupedCard {
                        AppleSliderRow(
                            title = "折射深度",
                            subtitle = "底栏外缘的透镜位移强度",
                            value = barTweaks.refractionDp,
                            valueRange = 4f..26f,
                            valueText = "${barTweaks.refractionDp.roundToInt()} dp",
                            onValueChange = { onBarTweaksChanged(barTweaks.copy(refractionDp = it)) },
                        )
                        AppleHairlineDivider()
                        AppleSliderRow(
                            title = "边缘宽度",
                            subtitle = "底栏外缘折射/高光带的相对宽度",
                            value = barTweaks.edgeFraction,
                            valueRange = 0.06f..0.32f,
                            valueText = "${(barTweaks.edgeFraction * 100).roundToInt()}%",
                            onValueChange = { onBarTweaksChanged(barTweaks.copy(edgeFraction = it)) },
                        )
                        AppleHairlineDivider()
                        AppleSliderRow(
                            title = "高光强度",
                            subtitle = "玻璃表面定向高光亮度",
                            value = barTweaks.highlight,
                            valueRange = 0f..1.5f,
                            valueText = "%.1f".format(barTweaks.highlight),
                            onValueChange = { onBarTweaksChanged(barTweaks.copy(highlight = it)) },
                        )
                        AppleHairlineDivider()
                        AppleSwitchRow(
                            title = "边缘色散",
                            subtitle = "折射边缘的红蓝光谱分离；关闭后更纯净",
                            checked = barTweaks.dispersion,
                            onCheckedChange = { onBarTweaksChanged(barTweaks.copy(dispersion = it)) },
                        )
                    }
                }

                item(key = "card_pill") {
                    AppleSectionHeader("选中胶囊")
                    AppleGroupedCard {
                        AppleSliderRow(
                            title = "染色浓度",
                            subtitle = "药丸主色染色深浅",
                            value = barTweaks.pillTintAlpha,
                            valueRange = 0.02f..0.6f,
                            valueText = "${(barTweaks.pillTintAlpha * 100).roundToInt()}%",
                            onValueChange = { onBarTweaksChanged(barTweaks.copy(pillTintAlpha = it)) },
                        )
                        AppleHairlineDivider()
                        AppleSliderRow(
                            title = "折射强度",
                            subtitle = "药丸透镜折射倍率（0 为纯磨砂）",
                            value = barTweaks.pillLensScale,
                            valueRange = 0f..2f,
                            valueText = "%.1f×".format(barTweaks.pillLensScale),
                            onValueChange = { onBarTweaksChanged(barTweaks.copy(pillLensScale = it)) },
                        )
                        AppleHairlineDivider()
                        AppleSliderRow(
                            title = "描边强度",
                            subtitle = "药丸高光轮廓勾边",
                            value = barTweaks.pillBorderAlpha,
                            valueRange = 0f..1f,
                            valueText = "${(barTweaks.pillBorderAlpha * 100).roundToInt()}%",
                            onValueChange = { onBarTweaksChanged(barTweaks.copy(pillBorderAlpha = it)) },
                        )
                    }
                }
            }

            item(key = "card_common") {
                AppleSectionHeader("通用光学")
                AppleGroupedCard {
                    AppleSliderRow(
                        title = "投影强度",
                        subtitle = "底栏悬浮投影的深浅；0 为无影",
                        value = barTweaks.shadowStrength,
                        valueRange = 0f..1.5f,
                        valueText = "%.1f×".format(barTweaks.shadowStrength),
                        onValueChange = { onBarTweaksChanged(barTweaks.copy(shadowStrength = it)) },
                    )
                    if (barStyle == BottomBarPrefs.STYLE_LIQUID) {
                        AppleHairlineDivider()
                        AppleSwitchRow(
                            title = "色彩增强",
                            subtitle = "提升玻璃后内容的饱和度和对比",
                            checked = barTweaks.vibrancy,
                            onCheckedChange = { onBarTweaksChanged(barTweaks.copy(vibrancy = it)) },
                        )
                    }
                }
            }

            item(key = "tip") {
                Text(
                    text = "提示：Liquid Glass 由背后照片内容实时采样折射，在色彩丰富的图库上最明显。",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = apple.secondaryLabel,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp),
                )
            }
        }
    }
}
