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
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 动画设置(二级页,设置页「外观 → 动画设置」进入):
 * 转场动画总开关、速度倍率(快/标准/慢)、下拉关闭、翻页景深、网格补位。
 * 状态由 AppNavHost 持有并实时下发——本页只读写参数,改动即刻生效。
 */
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
    val speedLabel = when {
        animSpeed <= AnimationPrefs.SPEED_FAST -> "快"
        animSpeed <= AnimationPrefs.SPEED_STANDARD -> "标准"
        else -> "慢"
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface)
    ) {
        TopAppBar(
            title = "动画",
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
            item(key = "card_transition") {
                SmallTitle(text = "转场")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    SwitchPreference(
                        title = "转场动画",
                        summary = "照片开合与页面间的无缝缩放过渡；关闭后所有转场即时完成",
                        checked = animEnabled,
                        onCheckedChange = onAnimEnabledChanged,
                    )
                    if (animEnabled) {
                        Text(
                            text = "动画速度(当前：$speedLabel)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                        RadioButtonPreference(
                            title = "快",
                            summary = "节奏明快(0.6×)，适合习惯快速操作",
                            selected = animSpeed == AnimationPrefs.SPEED_FAST,
                            onClick = { onAnimSpeedChanged(AnimationPrefs.SPEED_FAST) },
                        )
                        RadioButtonPreference(
                            title = "标准",
                            summary = "OPPO 相册同款节奏(1.0×，推荐)",
                            selected = animSpeed == AnimationPrefs.SPEED_STANDARD,
                            onClick = { onAnimSpeedChanged(AnimationPrefs.SPEED_STANDARD) },
                        )
                        RadioButtonPreference(
                            title = "慢",
                            summary = "更从容的过渡(1.5×)，动画更明显",
                            selected = animSpeed == AnimationPrefs.SPEED_SLOW,
                            onClick = { onAnimSpeedChanged(AnimationPrefs.SPEED_SLOW) },
                        )
                    }
                }
            }

            item(key = "card_viewer") {
                SmallTitle(text = "照片查看器")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    SwitchPreference(
                        title = "下拉关闭",
                        summary = "未放大时向下拖动照片即可关闭查看器",
                        checked = dragCloseEnabled,
                        onCheckedChange = onDragCloseChanged,
                    )
                    SwitchPreference(
                        title = "翻页景深",
                        summary = "左右翻页时非当前照片轻微缩小并压暗",
                        checked = pageDepthEnabled,
                        onCheckedChange = onPageDepthChanged,
                    )
                }
            }

            item(key = "card_grid") {
                SmallTitle(text = "网格")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    SwitchPreference(
                        title = "删除补位动画",
                        summary = "删除照片后其余照片平滑滑动补位(OPPO 相册参数)",
                        checked = gridPlacementEnabled,
                        onCheckedChange = onGridPlacementChanged,
                    )
                    SwitchPreference(
                        title = "滚动入场交错",
                        summary = "滑动时新进入视口的照片逐格自下而上滑入并带轻微回弹" +
                            "(Spring Cascade)；快甩和拖动快滚条时不播放",
                        checked = springCascadeEnabled,
                        onCheckedChange = onSpringCascadeChanged,
                    )
                    SwitchPreference(
                        title = "标题栏渐变模糊",
                        summary = "照片页内容滚入大标题区时被模糊并渐隐(iOS 式)；关闭后退回不透明顶栏",
                        checked = titleBlurEnabled,
                        onCheckedChange = onTitleBlurChanged,
                    )
                }
            }

            item(key = "card_note") {
                SmallTitle(text = "说明")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    Text(
                        text = "转场曲线为 OPPO 相册同款十阶多项式插值器；速度档位按倍率" +
                            "缩放全部动画时长(快 0.6× / 标准 1.0× / 慢 1.5×)。" +
                            "系统开发者选项「动画时长缩放」会与本设置叠加。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}
