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
import androidx.compose.material.icons.filled.Close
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
import com.galleryai.R
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.menu.OverlayDropdownMenu
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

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
    adaptiveGrip: Boolean = true,
    onAdaptiveGripChanged: (Boolean) -> Unit = {},
    hdrXdr: Boolean = true,
    onHdrXdrChanged: (Boolean) -> Unit = {},
    albumCovers: Boolean = true,
    onAlbumCoversChanged: (Boolean) -> Unit = {},
    defaultLayout: Int = 1,
    onDefaultLayoutChanged: (Int) -> Unit = {},
    onOpenAnimationSettings: () -> Unit = {},
    onOpenLutLibrary: () -> Unit = {},
    onOpenDcpLibrary: () -> Unit = {},
    onOpenColorSettings: () -> Unit = {},
    onOpenBadgeSettings: () -> Unit = {},
    onOpenSupport: () -> Unit,
    onOpenReferences: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    // 0 跟随系统 / 1 浅色 / 2 深色
    val mode = when (currentMode) {
        ColorSchemeMode.Dark -> 2
        ColorSchemeMode.System, ColorSchemeMode.MonetSystem -> 0
        else -> 1
    }

    // 独立路由必须自绘背景:透明底会导致"文字先出、背景后到"和深色模式不生效
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        TopAppBar(
            title = "设置",
            // miuix TopAppBar 自带状态栏 insets(defaultWindowInsetsPadding),不再叠加
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurface,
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
            item(key = "card_appearance") {
                SmallTitle(text = "外观")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    SwitchPreference(
                        title = "跟随系统深浅色",
                        summary = "关闭后手动选择",
                        checked = mode == 0,
                        onCheckedChange = { follow ->
                            onModeChanged(
                                if (follow) ColorSchemeMode.System else ColorSchemeMode.Light
                            )
                        },
                    )
                    SwitchPreference(
                        title = "深色模式",
                        summary = "仅关闭「跟随系统」时可用",
                        checked = mode == 2,
                        enabled = mode != 0,
                        onCheckedChange = { dark ->
                            onModeChanged(
                                if (dark) ColorSchemeMode.Dark else ColorSchemeMode.Light
                            )
                        },
                    )
                    ArrowPreference(
                        title = "动画设置",
                        summary = "转场速度、下拉关闭、景深与补位",
                        onClick = onOpenAnimationSettings,
                    )
                }
            }

            item(key = "card_nav") {
                SmallTitle(text = "导航与底栏")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    SwitchPreference(
                        title = "悬浮底栏",
                        summary = "关闭后改用系统标准底栏",
                        checked = glassNav,
                        onCheckedChange = onGlassNavChanged,
                    )
                    if (glassNav) {
                        OverlayDropdownMenu(
                            title = "悬浮导航样式",
                            summary = if (barStyle == BottomBarPrefs.STYLE_LIQUID) "强液态玻璃" else "轻玻璃",
                            entry = DropdownEntry(
                                items = listOf(
                                    DropdownItem(
                                        text = "轻玻璃",
                                        summary = "柔和模糊、低反光",
                                        selected = barStyle == BottomBarPrefs.STYLE_BLUR,
                                        onClick = { onBarStyleChanged(BottomBarPrefs.STYLE_BLUR) },
                                    ),
                                    DropdownItem(
                                        text = "强液态玻璃",
                                        summary = "通透折射、立体高光",
                                        selected = barStyle == BottomBarPrefs.STYLE_LIQUID,
                                        onClick = { onBarStyleChanged(BottomBarPrefs.STYLE_LIQUID) },
                                    ),
                                ),
                            ),
                        )
                        ArrowPreference(
                            title = "玻璃效果调校",
                            summary = "横栏、侧栏和回顶按钮共用材质参数",
                            onClick = onOpenGlassSettings,
                        )
                        SwitchPreference(
                            title = "自适应握持",
                            summary = "底栏移到手指所在一侧",
                            checked = adaptiveGrip,
                            onCheckedChange = onAdaptiveGripChanged,
                        )
                    }
                }
            }


            item(key = "card_viewer") {
                SmallTitle(text = "照片与媒体库")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    // 照片主页布局:miuix OverlayDropdownMenu(HyperOS 式下拉),
                    // 收拢原先 3 行 RadioButton,选中项 summary 回显当前布局
                    // v4.7.0:整体放大一档(原 4/5 列 → 3/4 列),见 PHOTO_LAYOUT_LADDER
                    val layouts = listOf(
                        "自适应拼贴" to "按照片原始比例打包行，谷歌相册观感",
                        "3 列方格" to "大图浏览，单张更清楚(默认)",
                        "4 列方格" to "更紧凑，一屏看到更多照片",
                    )
                    OverlayDropdownMenu(
                        title = "照片主页布局",
                        summary = layouts[defaultLayout.coerceIn(0, layouts.lastIndex)].first,
                        entry = DropdownEntry(
                            items = layouts.mapIndexed { index, (name, desc) ->
                                DropdownItem(
                                    text = name,
                                    summary = desc,
                                    selected = defaultLayout == index,
                                    onClick = { onDefaultLayoutChanged(index) },
                                )
                            },
                        ),
                    )
                    // 角标样式(2026-11-08 vc181 二级页):RAW / U·RAW / LEICA 三级角标的
                    // 形态、框线、暗舱、品牌色点都收在子页里,主卡只留入口。
                    ArrowPreference(
                        title = "角标样式",
                        summary = "RAW / U·RAW / LEICA 的框线、暗舱与色点",
                        onClick = onOpenBadgeSettings,
                    )
                    SwitchPreference(
                        title = "超动态显示",
                        summary = "查看 Ultra HDR 时自动调暗周边",
                        checked = hdrXdr,
                        onCheckedChange = onHdrXdrChanged,
                    )
                    SwitchPreference(
                        title = "相册封面预览",
                        summary = "关闭后改用纯色底与首字",
                        checked = albumCovers,
                        onCheckedChange = onAlbumCoversChanged,
                    )
                    ArrowPreference(
                        title = "重新扫描媒体库",
                        summary = "检测新增与删除的照片",
                        onClick = { onRescan() },
                    )
                    ArrowPreference(
                        title = "LUT 影调库",
                        summary = "导入 .cube，管理候选与优先级",
                        onClick = onOpenLutLibrary,
                    )
                    ArrowPreference(
                        title = "DCP 配置库",
                        summary = "导入相机配置，显影时按机型和镜头自动匹配",
                        onClick = onOpenDcpLibrary,
                    )
                    // 色彩处理(2026-09-30 二级页):HNCS 影调开关/处理模式/浮点画质收拢到子页,
                    // 主卡只留入口(条目合并,HyperOS 分层惯例);v4.6.0 起胶片模拟已移除。
                    ArrowPreference(
                        title = "色彩处理",
                        summary = "影调开关、处理模式与画质",
                        onClick = onOpenColorSettings,
                    )
                }
            }

            item(key = "card_vision") {
                SmallTitle(text = "AI 增强（云端，可选）")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    val cfg = com.galleryai.composition.ai.VisionConfig
                    var cloudMode by remember { mutableStateOf(cfg.cloudMode(context)) }
                    var wifiOnly by remember { mutableStateOf(cfg.wifiOnly(context)) }
                    var groundingExp by remember { mutableStateOf(cfg.groundingExperimental(context)) }
                    Text(
                        text = "构图推理与隐私模式（上传前缩至 ≤1024px 并彻底剥离 EXIF 元数据）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    com.galleryai.composition.api.CompositionCloudMode.entries.forEach { mode ->
                        RadioButtonPreference(
                            title = mode.displayName,
                            summary = mode.description,
                            selected = cloudMode == mode,
                            onClick = {
                                cfg.setCloudMode(context, mode)
                                cloudMode = mode
                            },
                        )
                    }
                    SwitchPreference(
                        title = "仅 Wi-Fi 下自动云端增强",
                        summary = "移动网络下暂停自动上传；手动点击「云端大师复核」仍可用",
                        checked = wifiOnly,
                        enabled = cloudMode == com.galleryai.composition.api.CompositionCloudMode.AUTO_CLOUD_ENHANCE,
                        onCheckedChange = {
                            cfg.setWifiOnly(context, it)
                            wifiOnly = it
                        },
                    )
                    SwitchPreference(
                        title = "深度语义重构 Grounding-First（实验性）",
                        summary = "云端识别核心主体与边缘干扰物坐标后，交由本地引擎做标准画幅与像素保底精炼",
                        checked = groundingExp,
                        enabled = cloudMode != com.galleryai.composition.api.CompositionCloudMode.OFFLINE_ONLY,
                        onCheckedChange = {
                            cfg.setGroundingExperimental(context, it)
                            groundingExp = it
                        },
                    )
                    // AI 影调建议(方案 §5):与评议同一次请求,默认关灰度
                    var aiLut by remember {
                        mutableStateOf(BottomBarPrefs.aiLutAdvice(context))
                    }
                    SwitchPreference(
                        title = "AI 影调建议",
                        summary = "从内置影调中挑出契合的几个，参与排序；依赖上方云端模式",
                        checked = aiLut,
                        enabled = cloudMode != com.galleryai.composition.api.CompositionCloudMode.OFFLINE_ONLY,
                        onCheckedChange = {
                            BottomBarPrefs.setAiLutAdvice(context, it)
                            aiLut = it
                        },
                    )
                    // 选择使用哪个模型(v3.9.0):显式二选一 + 各自状态与操作,
                    // 取代原先"填了 Key 就自动切自定义"的隐式行为
                    var sourceSeq by remember { mutableIntStateOf(0) }
                    val effectiveModel = remember(sourceSeq) { cfg.model(context) }
                    val useCustomRaw = remember(sourceSeq) { cfg.useCustom(context) }
                    val customReady = remember(sourceSeq) { cfg.isCustomReady(context) }
                    var showConfig by remember { mutableStateOf(false) }
                    Text(
                        text = "使用哪个模型",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                    RadioButtonPreference(
                        title = if (cfg.hasBuiltInKey()) "系统内置模型（开箱即用）" else "系统内置模型（未内置 Key）",
                        summary = if (cfg.hasBuiltInKey()) {
                            // 必须显示**内置模型名**,不能用 effectiveModel——
                            // 后者是模型 prefs 的当前值,用户切到自定义后这行会
                            // 显示成人家的模型名(mimo 等),让人误以为内置模型变了
                            "无需任何配置，直接用内置服务；内置模型：${com.galleryai.composition.ai.VisionConfig.DEFAULT_MODEL}"
                        } else {
                            "此构建未注入内置 Key，选择它无法发起分析——请改用下方「自定义 API」填写 Key"
                        },
                        selected = !useCustomRaw,
                        onClick = {
                            cfg.setUseCustom(context, false)
                            sourceSeq++
                        },
                    )
                    RadioButtonPreference(
                        title = "自定义 API（使用自己的 Key）",
                        summary = if (customReady) {
                            "已配置：$effectiveModel · ${cfg.baseUrl(context)}"
                        } else {
                            "尚未配置——选择后将打开配置页（接口地址 / Key / 模型名）"
                        },
                        selected = useCustomRaw,
                        onClick = {
                            if (customReady) {
                                cfg.setUseCustom(context, true)
                                sourceSeq++
                            } else {
                                // 未配置直接引导到配置对话框:填完保存自动切到自定义
                                showConfig = true
                            }
                        },
                    )
                    ArrowPreference(
                        title = "API 配置",
                        summary = "接口地址、Key 与模型名",
                        onClick = { showConfig = true },
                    )
                    if (showConfig) {
                        VisionApiConfigDialog(onDismiss = {
                            // 用户刚在对话框里填了 Key → 视为想用自定义,直接切入(显式意图)
                            if (cfg.isCustomReady(context)) cfg.setUseCustom(context, true)
                            sourceSeq++   // 配置可能已改变:刷新来源显示
                            showConfig = false
                        })
                    }
                }
            }

            item(key = "card_composition") {
                SmallTitle(text = "智能构图")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    val statsVm: CompositionStatsViewModel =
                        androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
                    androidx.compose.runtime.LaunchedEffect(Unit) { statsVm.refresh() }
                    val stats = statsVm.stats
                    ArrowPreference(
                        title = "使用数据(仅保存在本机)",
                        summary = if (stats == null) "统计中…"
                        else "已分析 ${stats.analyses} 次 · 采纳建议 ${stats.adopted} 次 · 手动裁剪 ${stats.manual} 次",
                        onClick = null,
                    )
                    val pairCount = stats?.preferencePairs ?: 0
                    val coldTarget = com.galleryai.composition.ranking.BradleyTerryModel.COLD_START_MIN_PAIRS
                    ArrowPreference(
                        title = "重置个人构图习惯",
                        summary = if (pairCount >= coldTarget) {
                            "端侧偏好已激活（已学习 $pairCount 组对比，幅值限幅 ±0.15）；点击清空重学"
                        } else {
                            "学习中：$pairCount / $coldTarget 组对比样本（满 $coldTarget 组后生效，纯本机不上传）"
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
                    // P1-1 影调榜单:埋点消费闭环(采纳次数/平均强度)
                    val board = stats?.lutBoard.orEmpty()
                    if (board.isNotEmpty()) {
                        board.forEach { row ->
                            ArrowPreference(
                                title = "★ ${row.displayName} · ${row.count} 次",
                                summary = "平均强度 ${(row.avgStrength * 100).roundToInt()}%",
                                onClick = null,
                            )
                        }
                    }
                }
            }

            item(key = "card_about") {
                SmallTitle(text = "关于")
                Card(Modifier.padding(horizontal = 16.dp)) {
                    val version = remember {
                        runCatching {
                            context.packageManager.getPackageInfo(context.packageName, 0).versionName
                        }.getOrDefault("?")
                    }
                    ArrowPreference(
                        title = "版本",
                        summary = "GalleryAI V$version",
                        onClick = null,
                    )
                    ArrowPreference(
                        title = "作者主页",
                        summary = "酷安 · 12687480",
                        startAction = {
                            Image(
                                painter = painterResource(R.drawable.galleryai_author_avatar),
                                contentDescription = "作者头像",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(44.dp).clip(CircleShape),
                            )
                        },
                        onClick = { uriHandler.openUri("https://www.coolapk.com/u/12687480") },
                    )
                    ArrowPreference(
                        title = "项目 GitHub",
                        onClick = { uriHandler.openUri("https://github.com/wuchuzuoyou/GalleryAi---Intelligent-Photo-Album") },
                    )
                    ArrowPreference(
                        title = "引用",
                        onClick = onOpenReferences,
                    )
                    ArrowPreference(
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
