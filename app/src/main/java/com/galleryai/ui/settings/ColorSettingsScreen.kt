package com.galleryai.ui.settings

import android.content.Context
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.menu.OverlayDropdownMenu
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 色彩处理(二级页,设置页「照片与媒体库 → 色彩处理」进入):
 * HNCS 处理链的总开关与参数(v4.6.0 起胶片模拟 SpektraLab 已移除)。
 * 开关只控制查看器 HNCS 按钮 / HNCS 页签显隐,
 * 处理时读快照(HncsPrefs 消费纪律),不走跨页状态下发。
 */
@Composable
fun ColorSettingsScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current

    Column(
        Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface)
    ) {
        TopAppBar(
            title = "色彩处理",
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
            item(key = "card_hncs") {
                SmallTitle(text = "HNCS 影调")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    var hncsEnabled by remember { mutableStateOf(HncsPrefs.hncsEnabled(context)) }
                    SwitchPreference(
                        title = "HNCS 影调",
                        summary = "RAW 照片的哈苏/富士/徕卡等品牌影调处理；关闭后隐藏查看器底部的" +
                            "HNCS 按钮与影调面板的 HNCS 页签",
                        checked = hncsEnabled,
                        onCheckedChange = {
                            HncsPrefs.setHncsEnabled(context, it)
                            hncsEnabled = it
                        },
                    )
                    if (hncsEnabled) {
                        HncsModeAndHifi(context)
                    }
                }
            }

        }
    }
}

/**
 * HNCS 处理模式 + 浮点画质(原「照片与媒体库」主卡迁入):
 * 处理模式下拉与浮点画质开关只在 HNCS 影调开启时展示。
 */
@Composable
private fun HncsModeAndHifi(context: Context) {
    // HNCS 处理模式:原始方案=静态 JSON 位级对拍路径;调优方案=场景自适应(默认)。
    // 落 ui_prefs,处理时由 HncsViewerViewModel 每次读取快照,不走 Compose 状态。
    var hncsMode by remember { mutableStateOf(HncsPrefs.mode(context)) }
    val hncsModes = listOf(
        HncsPrefs.MODE_ADAPTIVE to (
            "调优方案（自适应）" to "日间渐退 / 暗场提升 / 彩度补偿，按画面自动调整"
            ),
        HncsPrefs.MODE_FAITHFUL to (
            "原始方案（忠实）" to "纯静态管线 JSON，与 PC 位级对拍一致，无场景分支"
            ),
    )
    OverlayDropdownMenu(
        title = "HNCS 处理模式",
        summary = hncsModes.firstOrNull { it.first == hncsMode }?.second?.first ?: hncsMode,
        entry = DropdownEntry(
            items = hncsModes.map { (value, label) ->
                DropdownItem(
                    text = label.first,
                    summary = label.second,
                    selected = hncsMode == value,
                    onClick = {
                        HncsPrefs.setMode(context, value)
                        hncsMode = value
                    },
                )
            },
        ),
    )
    // 浮点画质(2026-09-28 色带环修复):L 通道浮点链,平滑渐变无轮廓环。
    // 两种模式通用(adaptive 幂函数模式 / faithful JSON 表折叠)。
    // 默认关(population 对比裁决后再默认切换)。
    var hncsHifi by remember { mutableStateOf(HncsPrefs.hifi(context)) }
    SwitchPreference(
        title = "浮点画质（消除色带）",
        summary = "HNCS 处理的 L 通道改用浮点管线，天空/暗场等平滑渐变不再出现" +
            "等亮度轮廓环；调优与忠实方案均生效，忠实方案开启后不再是位级对拍路径" +
            "（关闭即恢复）",
        checked = hncsHifi,
        onCheckedChange = {
            HncsPrefs.setHifi(context, it)
            hncsHifi = it
        },
    )
}
