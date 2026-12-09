package com.galleryai.ui.settings

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.ColorLens
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.HdrOn
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galleryai.R
import com.galleryai.ui.components.AppleChoiceRow
import com.galleryai.ui.components.AppleDetailTopBar
import com.galleryai.ui.components.AppleGroupedCard
import com.galleryai.ui.components.AppleHairlineDivider
import com.galleryai.ui.components.AppleNavigationRow
import com.galleryai.ui.components.AppleSectionHeader
import com.galleryai.ui.components.AppleSegmentedControl
import com.galleryai.ui.components.AppleSwitchRow
import com.galleryai.ui.theme.AppleTheme
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.theme.ColorSchemeMode

/**
 * 设置页(miuix preference 组件,HyperOS 风格):
 * 每个分组的条目包进 miuix [Card] 圆角容器,SmallTitle 悬于卡片上方。
 * ThemeController.colorSchemeMode 是 val,切模式时通过 [onModeChanged]
 * 让宿主重建控制器(整个主题树随新实例重组生效)。
 */
@Composable
fun SettingsScreen(
    currentMode: ColorSchemeMode,
    onModeChanged: (ColorSchemeMode) -> Unit,
    onRescan: () -> Unit,
    glassNav: Boolean = false,
    onGlassNavChanged: (Boolean) -> Unit = {},
    onOpenGlassSettings: () -> Unit = {},
    barStyle: String = BottomBarPrefs.STYLE_BLUR,
    onBarStyleChanged: (String) -> Unit = {},
    adaptiveGrip: Boolean = false,
    onAdaptiveGripChanged: (Boolean) -> Unit = {},
    bottomFade: Boolean = true,
    onBottomFadeChanged: (Boolean) -> Unit = {},
    hdrXdr: Boolean = true,
    onHdrXdrChanged: (Boolean) -> Unit = {},
    albumCovers: Boolean = true,
    onAlbumCoversChanged: (Boolean) -> Unit = {},
    defaultLayout: Int = 0,
    onDefaultLayoutChanged: (Int) -> Unit = {},
    onOpenAnimationSettings: () -> Unit = {},
    onOpenLutLibrary: () -> Unit = {},
    onOpenDcpLibrary: () -> Unit = {},
    onOpenBadgeSettings: () -> Unit = {},
    onOpenSupport: () -> Unit,
    onOpenReferences: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val apple = AppleTheme.colors
    // 0 跟随系统 / 1 浅色 / 2 深色
    val mode = when (currentMode) {
        ColorSchemeMode.Dark -> 2
        ColorSchemeMode.System, ColorSchemeMode.MonetSystem -> 0
        else -> 1
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(apple.groupedBackground),
    ) {
        AppleDetailTopBar(title = "设置", onBack = onBack)

        LazyColumn(
            modifier = Modifier.navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item(key = "card_appearance") {
                AppleSectionHeader("外观与动效")
                AppleGroupedCard {
                    AppleSwitchRow(
                        title = "跟随系统外观",
                        subtitle = "自动匹配系统浅色或深色模式",
                        icon = Icons.Filled.Contrast,
                        iconTint = apple.blue,
                        checked = mode == 0,
                        onCheckedChange = { follow ->
                            onModeChanged(
                                if (follow) ColorSchemeMode.System else ColorSchemeMode.Light
                            )
                        },
                    )
                    AppleHairlineDivider(insetStart = 58.dp)
                    AppleSwitchRow(
                        title = "深色模式",
                        subtitle = "仅关闭「跟随系统外观」时可用",
                        icon = Icons.Filled.DarkMode,
                        iconTint = apple.indigo,
                        checked = mode == 2,
                        enabled = mode != 0,
                        onCheckedChange = { dark ->
                            onModeChanged(
                                if (dark) ColorSchemeMode.Dark else ColorSchemeMode.Light
                            )
                        },
                    )
                    AppleHairlineDivider(insetStart = 58.dp)
                    AppleNavigationRow(
                        title = "动画与动效",
                        subtitle = "转场速度、下拉关闭、景深与补位",
                        icon = Icons.Filled.Animation,
                        iconTint = apple.purple,
                        onClick = onOpenAnimationSettings,
                    )
                }
            }

            item(key = "card_nav") {
                AppleSectionHeader("Liquid Glass 与导航")
                AppleGroupedCard {
                    AppleSwitchRow(
                        title = "悬浮玻璃底栏",
                        subtitle = "关闭后退回标准底部栏",
                        icon = Icons.Filled.BlurOn,
                        iconTint = apple.teal,
                        checked = glassNav,
                        onCheckedChange = onGlassNavChanged,
                    )
                    if (glassNav) {
                        AppleHairlineDivider(insetStart = 58.dp)
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            Text(
                                text = "悬浮材质风格",
                                fontSize = 15.sp,
                                color = apple.label,
                            )
                            Spacer(Modifier.height(8.dp))
                            AppleSegmentedControl(
                                items = listOf(
                                    BottomBarPrefs.STYLE_BLUR to "轻玻璃",
                                    BottomBarPrefs.STYLE_LIQUID to "强液态玻璃",
                                ),
                                selected = barStyle,
                                onSelect = onBarStyleChanged,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        AppleHairlineDivider(insetStart = 58.dp)
                        AppleNavigationRow(
                            title = "Liquid Glass 参数调校",
                            subtitle = "折射深度、高光、边缘色散与胶囊浓度",
                            icon = Icons.Filled.Tune,
                            iconTint = apple.blue,
                            onClick = onOpenGlassSettings,
                        )
                        AppleHairlineDivider(insetStart = 58.dp)
                        AppleSwitchRow(
                            title = "自适应握持",
                            subtitle = "滑动时底栏自动收拢至手指所在一侧",
                            checked = adaptiveGrip,
                            onCheckedChange = onAdaptiveGripChanged,
                        )
                        AppleHairlineDivider()
                        AppleSwitchRow(
                            title = "底部渐进模糊",
                            subtitle = if (adaptiveGrip) "自适应握持开启时不可用" else "内容滑动到底栏下方时平滑羽化",
                            checked = bottomFade && !adaptiveGrip,
                            enabled = !adaptiveGrip,
                            onCheckedChange = onBottomFadeChanged,
                        )
                    }
                }
            }

            item(key = "card_viewer") {
                AppleSectionHeader("照片与媒体库")
                AppleGroupedCard {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text(
                            text = "图库默认布局",
                            fontSize = 15.sp,
                            color = apple.label,
                        )
                        Spacer(Modifier.height(8.dp))
                        AppleSegmentedControl(
                            items = listOf(
                                0 to "自适应拼贴",
                                1 to "3 列方格",
                                2 to "4 列方格",
                            ),
                            selected = defaultLayout.coerceIn(0, 2),
                            onSelect = onDefaultLayoutChanged,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    AppleHairlineDivider(insetStart = 58.dp)
                    AppleNavigationRow(
                        title = "角标样式",
                        subtitle = "RAW / U·RAW / LEICA 框线与色点",
                        icon = Icons.Filled.Layers,
                        iconTint = apple.orange,
                        onClick = onOpenBadgeSettings,
                    )
                    AppleHairlineDivider(insetStart = 58.dp)
                    AppleSwitchRow(
                        title = "超动态显示 (XDR)",
                        subtitle = "查看 Ultra HDR 照片时自动扩展亮部动态范围",
                        icon = Icons.Filled.HdrOn,
                        iconTint = apple.amber,
                        checked = hdrXdr,
                        onCheckedChange = onHdrXdrChanged,
                    )
                    AppleHairlineDivider(insetStart = 58.dp)
                    AppleSwitchRow(
                        title = "相册封面预览",
                        subtitle = "关闭后相册页面显示紧凑分组列表",
                        icon = Icons.Filled.PhotoLibrary,
                        iconTint = apple.green,
                        checked = albumCovers,
                        onCheckedChange = onAlbumCoversChanged,
                    )
                    AppleHairlineDivider(insetStart = 58.dp)
                    AppleNavigationRow(
                        title = "重新扫描媒体库",
                        subtitle = "检测设备新增与删除的照片",
                        icon = Icons.Filled.Refresh,
                        iconTint = apple.teal,
                        onClick = { onRescan() },
                    )
                    AppleHairlineDivider(insetStart = 58.dp)
                    AppleNavigationRow(
                        title = "LUT 影调库",
                        subtitle = "导入 .cube 并管理候选优先级",
                        icon = Icons.Filled.ColorLens,
                        iconTint = apple.pink,
                        onClick = onOpenLutLibrary,
                    )
                    if (com.galleryai.BuildConfig.ENABLE_FILM) {
                        AppleHairlineDivider(insetStart = 58.dp)
                        AppleNavigationRow(
                            title = "DCP 配置库",
                            subtitle = "导入相机配置，显影时按机身与镜头自动匹配",
                            icon = Icons.Filled.Camera,
                            iconTint = apple.indigo,
                            onClick = onOpenDcpLibrary,
                        )
                    }
                }
            }

            item(key = "card_vision") {
                AppleSectionHeader("AI 增强（云端，可选）")
                AppleGroupedCard {
                    val cfg = com.galleryai.composition.ai.VisionConfig
                    var cloudMode by remember { mutableStateOf(cfg.cloudMode(context)) }
                    var wifiOnly by remember { mutableStateOf(cfg.wifiOnly(context)) }
                    var groundingExp by remember { mutableStateOf(cfg.groundingExperimental(context)) }
                    Text(
                        text = "构图推理与隐私保护（上传前缩至 ≤1024px 并彻底剥离 EXIF）",
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = apple.secondaryLabel,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                    com.galleryai.composition.api.CompositionCloudMode.entries.forEach { entry ->
                        AppleHairlineDivider()
                        AppleChoiceRow(
                            title = entry.displayName,
                            subtitle = entry.description,
                            selected = cloudMode == entry,
                            onClick = {
                                cfg.setCloudMode(context, entry)
                                cloudMode = entry
                            },
                        )
                    }
                    AppleHairlineDivider()
                    AppleSwitchRow(
                        title = "仅 Wi-Fi 下自动云端增强",
                        subtitle = "移动网络暂停自动上传；手动云端复核仍可用",
                        checked = wifiOnly,
                        enabled = cloudMode == com.galleryai.composition.api.CompositionCloudMode.AUTO_CLOUD_ENHANCE,
                        onCheckedChange = {
                            cfg.setWifiOnly(context, it)
                            wifiOnly = it
                        },
                    )
                    AppleHairlineDivider()
                    AppleSwitchRow(
                        title = "深度语义重构 Grounding-First（实验）",
                        subtitle = "云端定位核心主体与边缘干扰物，由端侧精炼画幅",
                        checked = groundingExp,
                        enabled = cloudMode != com.galleryai.composition.api.CompositionCloudMode.OFFLINE_ONLY,
                        onCheckedChange = {
                            cfg.setGroundingExperimental(context, it)
                            groundingExp = it
                        },
                    )
                    AppleHairlineDivider()
                    var aiLut by remember { mutableStateOf(BottomBarPrefs.aiLutAdvice(context)) }
                    AppleSwitchRow(
                        title = "AI 影调建议",
                        subtitle = "从内置影调挑选契合风格并参与推荐排序",
                        checked = aiLut,
                        enabled = cloudMode != com.galleryai.composition.api.CompositionCloudMode.OFFLINE_ONLY,
                        onCheckedChange = {
                            BottomBarPrefs.setAiLutAdvice(context, it)
                            aiLut = it
                        },
                    )
                    var sourceSeq by remember { mutableIntStateOf(0) }
                    val effectiveModel = remember(sourceSeq) { cfg.model(context) }
                    val useCustomRaw = remember(sourceSeq) { cfg.useCustom(context) }
                    val customReady = remember(sourceSeq) { cfg.isCustomReady(context) }
                    var showConfig by remember { mutableStateOf(false) }
                    AppleHairlineDivider()
                    Text(
                        text = "模型来源",
                        fontSize = 12.sp,
                        color = apple.secondaryLabel,
                        modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 4.dp),
                    )
                    AppleChoiceRow(
                        title = if (cfg.hasBuiltInKey()) "系统内置模型（开箱即用）" else "系统内置模型（未内置 Key）",
                        subtitle = if (cfg.hasBuiltInKey()) {
                            "内置模型：${com.galleryai.composition.ai.VisionConfig.DEFAULT_MODEL}"
                        } else {
                            "此构建未注入内置 Key，请配置下方自定义 API"
                        },
                        selected = !useCustomRaw,
                        onClick = {
                            cfg.setUseCustom(context, false)
                            sourceSeq++
                        },
                    )
                    AppleHairlineDivider()
                    AppleChoiceRow(
                        title = "自定义 API（使用自己的 Key）",
                        subtitle = if (customReady) {
                            "已配置：$effectiveModel · ${cfg.baseUrl(context)}"
                        } else {
                            "点击配置接口地址、Key 与模型名"
                        },
                        selected = useCustomRaw,
                        onClick = {
                            if (customReady) {
                                cfg.setUseCustom(context, true)
                                sourceSeq++
                            } else {
                                showConfig = true
                            }
                        },
                    )
                    AppleHairlineDivider(insetStart = 58.dp)
                    AppleNavigationRow(
                        title = "API 配置",
                        subtitle = "接口地址、Key 与模型名",
                        icon = Icons.Filled.CloudQueue,
                        iconTint = apple.blue,
                        onClick = { showConfig = true },
                    )
                    if (showConfig) {
                        VisionApiConfigDialog(onDismiss = {
                            if (cfg.isCustomReady(context)) cfg.setUseCustom(context, true)
                            sourceSeq++
                            showConfig = false
                        })
                    }
                }
            }

            item(key = "card_composition") {
                AppleSectionHeader("智能构图统计（本机）")
                AppleGroupedCard {
                    val statsVm: CompositionStatsViewModel =
                        androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
                    androidx.compose.runtime.LaunchedEffect(Unit) { statsVm.refresh() }
                    val stats = statsVm.stats
                    AppleNavigationRow(
                        title = "端侧使用数据",
                        subtitle = if (stats == null) "统计中…"
                        else "已分析 ${stats.analyses} 次 · 采纳 ${stats.adopted} 次 · 手动 ${stats.manual} 次",
                        icon = Icons.Filled.AutoAwesome,
                        iconTint = apple.orange,
                        showChevron = false,
                        onClick = null,
                    )
                    val pairCount = stats?.preferencePairs ?: 0
                    val coldTarget = com.galleryai.composition.ranking.BradleyTerryModel.COLD_START_MIN_PAIRS
                    AppleHairlineDivider()
                    AppleNavigationRow(
                        title = "重置个人构图习惯",
                        subtitle = if (pairCount >= coldTarget) {
                            "端侧偏好已激活（已学习 $pairCount 组对比）；点击清空重学"
                        } else {
                            "学习中：$pairCount / $coldTarget 组对比样本（仅存本机）"
                        },
                        onClick = {
                            statsVm.resetPersonalPreferences()
                            android.widget.Toast.makeText(
                                context,
                                "已重置个人构图偏好习惯",
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        },
                    )
                    val board = stats?.lutBoard.orEmpty()
                    if (board.isNotEmpty()) {
                        board.forEach { row ->
                            AppleHairlineDivider()
                            AppleNavigationRow(
                                title = "★ ${row.displayName}",
                                value = "${row.count} 次 · ${(row.avgStrength * 100).roundToInt()}%",
                                showChevron = false,
                                onClick = null,
                            )
                        }
                    }
                }
            }

            item(key = "card_about") {
                AppleSectionHeader("关于")
                AppleGroupedCard {
                    val version = remember {
                        runCatching {
                            context.packageManager.getPackageInfo(context.packageName, 0).versionName
                        }.getOrDefault("?")
                    }
                    AppleNavigationRow(
                        title = "版本",
                        value = "V$version",
                        icon = Icons.Filled.Info,
                        iconTint = apple.blue,
                        showChevron = false,
                        onClick = null,
                    )
                    AppleHairlineDivider(insetStart = 58.dp)
                    AppleNavigationRow(
                        title = "作者主页",
                        subtitle = "酷安 · 12687480",
                        leadingContent = {
                            Image(
                                painter = painterResource(R.drawable.galleryai_author_avatar),
                                contentDescription = "作者头像",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(32.dp).clip(CircleShape),
                            )
                        },
                        onClick = { uriHandler.openUri("https://www.coolapk.com/u/12687480") },
                    )
                    AppleHairlineDivider()
                    AppleNavigationRow(
                        title = "项目 GitHub",
                        onClick = { uriHandler.openUri("https://github.com/wuchuzuoyou/GalleryAi---Intelligent-Photo-Album") },
                    )
                    AppleHairlineDivider()
                    AppleNavigationRow(
                        title = "引用与开源",
                        onClick = onOpenReferences,
                    )
                    AppleHairlineDivider()
                    AppleNavigationRow(
                        title = "请作者喝杯咖啡",
                        onClick = onOpenSupport,
                    )
                }
            }
        }
    }
}

/**
 * API 配置对话框:OpenAI 兼容三要素(地址/Key/模型),默认智谱 glm-4v-flash(免费)。
 * 增强(2026-09-20):
 * - 平台预设一键填充(智谱/通义/Kimi/硅基流动/OpenRouter/OpenAI/Ollama 本地);
 * - 待测模型列表(增删,上限 6)+ 批量测试(逐个连通性 + 延迟,点结果即采纳);
 * - 请求超时可调(10~60s,默认 20s);
 * - Key 输入支持显隐切换。
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun VisionApiConfigDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val cfg = com.galleryai.composition.ai.VisionConfig
    var baseUrl by remember { mutableStateOf(cfg.baseUrl(context)) }
    var apiKey by remember { mutableStateOf(cfg.apiKey(context)) }
    var model by remember { mutableStateOf(cfg.model(context)) }
    var showKey by remember { mutableStateOf(false) }
    var timeoutS by remember { mutableFloatStateOf(cfg.timeoutMs(context) / 1000f) }
    var candidates by remember {
        mutableStateOf(cfg.candidateModels(context).toMutableList())
    }
    var newCandidate by remember { mutableStateOf("") }
    // 批量测试状态:model → 结果文案(进行中/成功带延迟/失败带原因)
    var batchTesting by remember { mutableStateOf(false) }
    var batchResults by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    // 单次连接测试状态:null=未测 / true=进行中 / false=出结果
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val enhancer = remember { com.galleryai.composition.ai.VisionEnhancer(context) }
    // 结果出现时自动滚到对话框底部:结果文本追加在可滚动列末尾,
    // 不滚动的话用户看不到反馈(2026-09-20 反馈"点击测试后没有显示结果"的成因)
    val dialogScroll = rememberScrollState()
    androidx.compose.runtime.LaunchedEffect(testResult, batchResults, testing, batchTesting) {
        if (testing || batchTesting || testResult != null || batchResults.isNotEmpty()) {
            dialogScroll.animateScrollTo(dialogScroll.maxValue)
        }
    }

    AlertDialog(
        onDismissRequest = { if (!testing && !batchTesting) onDismiss() },
        title = { Text("AI 增强 API 配置") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(dialogScroll),
            ) {
                Text(
                    "任意 OpenAI 兼容多模态接口均可。上传内容仅为单张 768px 压缩缩略图。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(10.dp))
                Text("平台预设", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(6.dp))
                // 换行平铺(而非横滑):预设已扩到 12 个,横滑找起来费劲;
                // FlowRow 一屏内可见,点选行为不变(只填地址+模型,Key 仍需自填)
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(2.dp),
                ) {
                    com.galleryai.composition.ai.PLATFORM_PRESETS.forEach { p ->
                        androidx.compose.material3.FilterChip(
                            selected = baseUrl == p.baseUrl,
                            onClick = {
                                baseUrl = p.baseUrl
                                model = p.model
                            },
                            label = { Text(p.name, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }
                baseUrl.let { u ->
                    val preset = com.galleryai.composition.ai.PLATFORM_PRESETS
                        .firstOrNull { it.baseUrl == u }
                    if (preset != null) {
                        Text(
                            "${preset.note} · 模型建议 ${preset.model}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("接口地址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key（留空使用内置）") },
                    singleLine = true,
                    visualTransformation = if (showKey) androidx.compose.ui.text.input.VisualTransformation.None
                    else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                androidx.compose.material.icons.Icons.Filled.Visibility,
                                contentDescription = if (showKey) "隐藏" else "显示",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("模型名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "请求超时：${timeoutS.roundToInt()} 秒（慢模型建议 30~60）",
                    style = MaterialTheme.typography.labelMedium,
                )
                androidx.compose.material3.Slider(
                    value = timeoutS,
                    onValueChange = { timeoutS = it },
                    valueRange = 10f..60f,
                    steps = 9, // 5s 一档
                )
                Spacer(Modifier.height(4.dp))
                Text("待测模型（可选，最多 6 个）", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(4.dp))
                candidates.forEachIndexed { i, m ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            m,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        batchResults[m]?.let { r ->
                            Text(
                                r,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (r.startsWith("✓")) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.error,
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        if (m != model) {
                            TextButton(onClick = {
                                model = m
                            }) { Text("采用", style = MaterialTheme.typography.labelSmall) }
                        }
                        IconButton(onClick = {
                            candidates = candidates.toMutableList().apply { removeAt(i) }
                            cfg.setCandidateModels(context, candidates)
                        }, modifier = Modifier.size(28.dp)) {
                            Icon(
                                androidx.compose.material.icons.Icons.Filled.Close,
                                contentDescription = "删除",
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newCandidate,
                        onValueChange = { newCandidate = it },
                        label = { Text("添加模型名") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = !batchTesting && newCandidate.isNotBlank() && candidates.size < 6,
                        onClick = {
                            candidates = (candidates + newCandidate.trim()).distinct().take(6).toMutableList()
                            cfg.setCandidateModels(context, candidates)
                            newCandidate = ""
                        },
                    ) { Text("添加") }
                }
                Row {
                    TextButton(
                        enabled = !testing,
                        onClick = {
                            testing = true
                            testResult = null
                            scope.launch {
                                val r = enhancer.testConnection(baseUrl, apiKey, model)
                                testResult = when (r) {
                                    is com.galleryai.composition.ai.ConnectionTestResult.Success ->
                                        "✓ 连接成功 · ${r.latencyMs}ms · ${r.model}" +
                                            (r.note?.let { "\n⚠ $it" } ?: "")
                                    is com.galleryai.composition.ai.ConnectionTestResult.Failure ->
                                        "✗ ${r.message}"
                                }
                                testing = false
                            }
                        },
                    ) {
                        Text(if (testing) "测试中…" else "测试连接")
                    }
                    Spacer(Modifier.width(12.dp))
                    TextButton(
                        enabled = !batchTesting && !testing && candidates.isNotEmpty(),
                        onClick = {
                            batchTesting = true
                            batchResults = emptyMap()
                            scope.launch {
                                val results = mutableMapOf<String, String>()
                                for (m in candidates) {
                                    results[m] = "测试中…"
                                    batchResults = results.toMap()
                                    val r = enhancer.testConnection(baseUrl, apiKey, m)
                                    results[m] = when (r) {
                                        is com.galleryai.composition.ai.ConnectionTestResult.Success ->
                                            "✓ ${r.latencyMs}ms" + (r.note?.let { " ⚠" } ?: "")
                                        is com.galleryai.composition.ai.ConnectionTestResult.Failure ->
                                            "✗ ${r.message.take(24)}"
                                    }
                                    batchResults = results.toMap()
                                }
                                batchTesting = false
                            }
                        },
                    ) {
                        Text(if (batchTesting) "批量测试中…" else "批量测试(${candidates.size})")
                    }
                }
                if (testing || batchTesting) {
                    Spacer(Modifier.width(8.dp))
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                }
                testResult?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (msg.startsWith("✓")) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !testing && !batchTesting,
                onClick = {
                    cfg.setBaseUrl(context, baseUrl)
                    cfg.setApiKey(context, apiKey)
                    cfg.setModel(context, model)
                    cfg.setTimeoutMs(context, (timeoutS * 1000).toInt())
                    cfg.setCandidateModels(context, candidates)
                    onDismiss()
                },
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(enabled = !testing && !batchTesting, onClick = onDismiss) { Text("取消") }
        },
    )
}
