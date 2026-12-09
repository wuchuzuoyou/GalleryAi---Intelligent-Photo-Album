package com.galleryai.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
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
import com.galleryai.ui.components.AppleChoiceRow
import com.galleryai.ui.components.AppleDetailTopBar
import com.galleryai.ui.components.AppleGroupedCard
import com.galleryai.ui.components.AppleHairlineDivider
import com.galleryai.ui.components.AppleSectionHeader
import com.galleryai.ui.components.AppleSwitchRow
import com.galleryai.ui.theme.AppleTheme

@Composable
fun AnimationSettingsScreen(
    animEnabled: Boolean,
    onAnimEnabledChanged: (Boolean) -> Unit,
    animSpeed: Float,
    onAnimSpeedChanged: (Float) -> Unit,
    dragCloseEnabled: Boolean,
    onDragCloseChanged: (Boolean) -> Unit,
    pageDepthEnabled: Boolean,
    onPageDepthChanged: (Boolean) -> Unit,
    gridPlacementEnabled: Boolean,
    onGridPlacementChanged: (Boolean) -> Unit,
    titleBlurEnabled: Boolean,
    onTitleBlurChanged: (Boolean) -> Unit,
    springCascadeEnabled: Boolean,
    onSpringCascadeChanged: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val apple = AppleTheme.colors
    val speedLabel = when {
        animSpeed <= AnimationPrefs.SPEED_FAST -> "快"
        animSpeed <= AnimationPrefs.SPEED_STANDARD -> "标准"
        else -> "慢"
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(apple.groupedBackground),
    ) {
        AppleDetailTopBar(title = "动画与动效", onBack = onBack)

        LazyColumn(
            modifier = Modifier.navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item(key = "card_transition") {
                AppleSectionHeader("转场")
                AppleGroupedCard {
                    AppleSwitchRow(
                        title = "转场动画",
                        subtitle = "照片开合与页面间的无缝缩放过渡；关闭后即时完成",
                        checked = animEnabled,
                        onCheckedChange = onAnimEnabledChanged,
                    )
                    if (animEnabled) {
                        AppleHairlineDivider()
                        AppleSectionHeader("动画速度（当前：$speedLabel）", Modifier.padding(top = 0.dp))
                        AppleChoiceRow(
                            title = "快",
                            subtitle = "节奏明快（0.6×），适合高频快速操作",
                            selected = animSpeed == AnimationPrefs.SPEED_FAST,
                            onClick = { onAnimSpeedChanged(AnimationPrefs.SPEED_FAST) },
                        )
                        AppleHairlineDivider()
                        AppleChoiceRow(
                            title = "标准",
                            subtitle = "流畅自然（1.0×，推荐）",
                            selected = animSpeed == AnimationPrefs.SPEED_STANDARD,
                            onClick = { onAnimSpeedChanged(AnimationPrefs.SPEED_STANDARD) },
                        )
                        AppleHairlineDivider()
                        AppleChoiceRow(
                            title = "慢",
                            subtitle = "从容优雅（1.5×），过渡细节更易察觉",
                            selected = animSpeed == AnimationPrefs.SPEED_SLOW,
                            onClick = { onAnimSpeedChanged(AnimationPrefs.SPEED_SLOW) },
                        )
                    }
                }
            }

            item(key = "card_viewer") {
                AppleSectionHeader("照片查看器")
                AppleGroupedCard {
                    AppleSwitchRow(
                        title = "下拉关闭",
                        subtitle = "未放大时向下轻拖照片即可回到图库",
                        checked = dragCloseEnabled,
                        onCheckedChange = onDragCloseChanged,
                    )
                    AppleHairlineDivider()
                    AppleSwitchRow(
                        title = "翻页景深",
                        subtitle = "左右翻页时非当前照片轻微缩退并柔暗",
                        checked = pageDepthEnabled,
                        onCheckedChange = onPageDepthChanged,
                    )
                }
            }

            item(key = "card_grid") {
                AppleSectionHeader("照片网格")
                AppleGroupedCard {
                    AppleSwitchRow(
                        title = "删除补位动画",
                        subtitle = "删除照片后其余照片平滑滑动补位",
                        checked = gridPlacementEnabled,
                        onCheckedChange = onGridPlacementChanged,
                    )
                    AppleHairlineDivider()
                    AppleSwitchRow(
                        title = "滚动入场交错",
                        subtitle = "滑动时新进入视口的照片轻弹入场",
                        checked = springCascadeEnabled,
                        onCheckedChange = onSpringCascadeChanged,
                    )
                    AppleHairlineDivider()
                    AppleSwitchRow(
                        title = "标题栏渐变模糊",
                        subtitle = "内容滚入大标题区时触发高斯模糊与渐隐",
                        checked = titleBlurEnabled,
                        onCheckedChange = onTitleBlurChanged,
                    )
                }
            }

            item(key = "card_note") {
                Box(Modifier.padding(horizontal = 24.dp, vertical = 14.dp)) {
                    Text(
                        text = "速度档位按倍率缩放全局动画时长（0.6× / 1.0× / 1.5×）。系统开发者选项中的「动画时长缩放」会与之叠加。",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = apple.secondaryLabel,
                    )
                }
            }
        }
    }
}
