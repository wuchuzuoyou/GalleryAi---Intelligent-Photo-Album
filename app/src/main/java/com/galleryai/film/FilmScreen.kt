package com.galleryai.film

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import java.text.DecimalFormat
import kotlin.math.roundToInt
import com.galleryai.ui.components.AppleSwitchRow
import com.galleryai.ui.theme.AppleTheme

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun FilmScreen(
    vm: FilmViewModel,
    onClose: () -> Unit,
    onOpenJtl: (() -> Unit)? = null,
) {
    val state by vm.state.collectAsState()
    val body = state.engine.body
    val fuji = body == FilmEngines.Body.X100VI
    // ARRI 的对比度/饱和度/黑白由 3D LUT 决定，面板上不提供（与电脑端一致）。
    val leicaControls = when (body) {
        FilmEngines.Body.M10R, FilmEngines.Body.M9 -> true
        FilmEngines.Body.TYP240 -> state.look.asset == "standard"
        else -> false
    }
    val leicaLimit = if (body == FilmEngines.Body.M10R) 1f else 2f
    val export by FilmExportController.state.collectAsState()
    val accent = MaterialTheme.colorScheme.primary
    val isFotu = body == FilmEngines.Body.FOTUFILM
    var panel by rememberSaveable { mutableStateOf(FilmPanel.TONE) }
    var fotuTab by rememberSaveable { mutableStateOf(FotuTab.BASIC) }
    val sourceUri = vm.sourceUri
    var baseline by remember(sourceUri) { mutableStateOf<Bitmap?>(null) }
    var comparing by remember(sourceUri) { mutableStateOf(false) }
    var showCameraStyles by rememberSaveable { mutableStateOf(false) }

    var showDcpLibrary by rememberSaveable { mutableStateOf(false) }
    var showStyleGrid by rememberSaveable { mutableStateOf(false) }
    val libraryRevision by FilmDcpStore.revision.collectAsState()
    var handledRevision by remember { mutableStateOf(libraryRevision) }
    LaunchedEffect(showDcpLibrary, libraryRevision) {
        if (!showDcpLibrary && handledRevision != libraryRevision) {
            handledRevision = libraryRevision
            vm.refreshDcp()
        }
    }

    LaunchedEffect(sourceUri) {
        sourceUri?.let { baseline = vm.loadBaseline(it) }
    }

    if (showDcpLibrary) {
        Dialog(
            onDismissRequest = { showDcpLibrary = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            FilmDcpLibraryScreen(
                onBack = { showDcpLibrary = false },
                photoCamera = state.source?.cameraName.orEmpty(),
                currentDcpId = state.dcpItemId,
            )
        }
    }

    if (showCameraStyles) {
        FilmCameraStyleSheet(
            engine = state.engine,
            onSelect = {
                showCameraStyles = false
                if (it == FilmEngines.JTL.id) onOpenJtl?.invoke() else vm.selectEngine(it)
            },
            onDismiss = { showCameraStyles = false },
            includeJtl = onOpenJtl != null,
        )
    }

    FilmEditorLayout(
        engine = state.engine,
        panel = panel,
        onPanelChange = { panel = it },
        onClose = onClose,
        onChooseEngine = { showCameraStyles = true },
        hint = state.look.hint.ifBlank { state.engine.tagline },
        tabs = if (isFotu) fotuEditorTabs(state.params) else null,
        selectedTabId = if (isFotu) fotuTab.id else null,
        onSelectTabId = if (isFotu) {
            { id -> fotuTab = FotuTab.entries.firstOrNull { it.id == id } ?: FotuTab.BASIC }
        } else null,
        headerActions = run {
            val dirty = if (isFotu) {
                state.params.fotu != FotuOptions(film = state.look.asset) || state.params.ev != 0f
            } else {
                state.params.ev != 0f || state.params.highlight != 0f || state.params.shadow != 0f ||
                    state.params.contrast != 0 || state.params.saturation != 0 || state.params.color != 0 ||
                    state.params.monochrome || state.params.dr != 100 ||
                    state.params.colorChrome != 0 || state.params.colorChromeBlue != 0 ||
                    state.params.enhance != "off" || state.params.oppoLmt != -1 ||
                    state.params.oppoTone != 0f || state.params.oppoSaturation != 0f ||
                    state.params.oppoWarmth != 0f || state.params.oppoTint != 0f ||
                    state.params.oppoLux != 200f || state.params.wbTemp != 0f || state.params.wbTint != 0f
            }
            if (dirty) {
                {
                    TextButton(onClick = {
                        vm.updateParams(
                            FilmEngineParams(
                                engineId = state.engine.id,
                                lookId = state.look.asset,
                                fast = state.params.fast,
                                mark = state.params.mark,
                                wb = if (state.engine.body == FilmEngines.Body.M9) "auto" else "camera",
                                fotu = FotuOptions(film = state.look.asset),
                            ),
                        )
                    }) { Text("还原") }
                }
            } else null
        },
        styleEntry = {
            if (state.engine.looks.size > 6) StyleEntryButton { showStyleGrid = true }
        },
        preview = { modifier ->
            PreviewArea(
                state = state,
                baseline = baseline,
                comparing = comparing,
                onCompareChange = { comparing = it },
                accent = accent,
                onRetry = vm::retry,
                onOpenDcp = { showDcpLibrary = true },
                modifier = modifier,
            )
        },
        looks = {
            if (state.engine.looks.size > 1) {
                key(sourceUri, state.engine.id) { FilmLookStrip(state, vm) { showStyleGrid = true } }
            }
        },
        footer = {
            BackgroundFilmSaveFooter(
                enabled = state.phase == FilmViewModel.Phase.READY &&
                    state.clean != null && !state.saving && !export.running,
                exporting = export.running,
                exportText = export.progressText,
                progress = export.progress,
                onStartExport = { vm.save { } },
            )
        },
    ) {
        if (isFotu) {
            FotuFilmPanelContent(
                tab = fotuTab,
                state = state,
                vm = vm,
                onOpenDcpLibrary = { showDcpLibrary = true },
            )
        } else when (panel) {
            FilmPanel.TONE -> {
                FilmSlider(
                    title = "曝光",
                    value = state.params.ev,
                    valueRange = -2f..2f,
                    valueText = fmtSigned(state.params.ev) + " EV", resetValue = 0f,
                    onValueChange = { vm.updateParams(state.params.copy(ev = snap(it, 0.25f))) },
                )
                if (fuji) {
                    FilmSlider(
                        title = "高光",
                        value = state.params.highlight,
                        valueRange = -2f..4f,
                        valueText = fmtSigned(state.params.highlight), resetValue = 0f,
                        onValueChange = { vm.updateParams(state.params.copy(highlight = snap(it, 0.5f))) },
                    )
                    FilmSlider(
                        title = "阴影",
                        value = state.params.shadow,
                        valueRange = -2f..4f,
                        valueText = fmtSigned(state.params.shadow), resetValue = 0f,
                        onValueChange = { vm.updateParams(state.params.copy(shadow = snap(it, 0.5f))) },
                    )
                    SegmentedRow(
                        label = "动态范围",
                        options = listOf("DR100", "DR200"),
                        selectedIndex = if (state.params.dr == 200) 1 else 0,
                        onSelect = { vm.updateParams(state.params.copy(dr = if (it == 1) 200 else 100)) },
                        summary = "DR100=标准动态范围；DR200=扩展高光宽容度，保留更多高光细节",
                    )
                } else if (leicaControls) {
                    FilmSlider(
                        title = "对比度", value = state.params.contrast.toFloat(),
                        valueRange = -leicaLimit..leicaLimit,
                        valueText = fmtSigned(state.params.contrast.toFloat()), resetValue = 0f,
                        onValueChange = { vm.updateParams(state.params.copy(contrast = it.roundToInt())) },
                    )
                }
                if (body == FilmEngines.Body.TYP240 || body == FilmEngines.Body.M9) {
                    val modes = if (body == FilmEngines.Body.TYP240) {
                        listOf("off" to "关", "soft" to "柔和高光", "gamut" to "广色域")
                    } else {
                        listOf("off" to "关", "soft" to "柔和高光", "range" to "高光延展")
                    }
                    SegmentedRow(
                        label = "增强",
                        options = modes.map { it.second },
                        selectedIndex = modes.indexOfFirst { it.first == state.params.enhance }.coerceAtLeast(0),
                        onSelect = { vm.updateParams(state.params.copy(enhance = modes[it].first)) },
                        summary = if (body == FilmEngines.Body.TYP240) {
                            "柔和高光=高光肩部与饱和度软限；广色域=饱和色在 Display P3 内保留"
                        } else {
                            "柔和高光=高光肩部；高光延展=导出 Ultra HDR 时保留肩部以上的高光"
                        },
                    )
                }
                if (body == FilmEngines.Body.OPPO) {
                    OppoSlider("影调", state.params.oppoTone) { vm.updateParams(state.params.copy(oppoTone = it)) }
                    SegmentedRow(
                        label = "LMT",
                        options = listOf("自动", "1", "2", "3", "4", "5", "6"),
                        selectedIndex = state.params.oppoLmt + 1,
                        onSelect = { vm.updateParams(state.params.copy(oppoLmt = it - 1)) },
                        summary = "自动=按画面亮度与明暗比选槽（TriggerBIN）；1–6=固定一个槽",
                    )
                    FilmSlider(
                        title = "场景照度", value = state.params.oppoLux, valueRange = 0f..600f,
                        valueText = state.params.oppoLux.roundToInt().toString(), resetValue = 200f,
                        onValueChange = { vm.updateParams(state.params.copy(oppoLux = snap(it, 10f))) },
                    )
                }
            }
            FilmPanel.COLOR -> {
                if (fuji) {
                    FilmSlider(
                        title = "饱和度",
                        value = state.params.color.toFloat(),
                        valueRange = -4f..4f,
                        valueText = fmtSigned(state.params.color.toFloat()), resetValue = 0f,
                        onValueChange = { vm.updateParams(state.params.copy(color = it.roundToInt())) },
                    )
                    SegmentedRow(
                        label = "Color Chrome (色彩效果)",
                        options = listOf("关", "弱", "强"),
                        selectedIndex = state.params.colorChrome,
                        onSelect = { vm.updateParams(state.params.copy(colorChrome = it)) },
                        summary = "加深高饱和色彩（红/绿/黄等）的影调层次与质感",
                    )
                    SegmentedRow(
                        label = "FX Blue (彩色蓝)",
                        options = listOf("关", "弱", "强"),
                        selectedIndex = state.params.colorChromeBlue,
                        onSelect = { vm.updateParams(state.params.copy(colorChromeBlue = it)) },
                        summary = "增强天空、水面等蓝色的色彩深度与高光层次",
                    )
                } else {
                    if (leicaControls && !state.params.monochrome) {
                        FilmSlider(
                            title = "饱和度", value = state.params.saturation.toFloat(),
                            valueRange = -leicaLimit..leicaLimit,
                            valueText = fmtSigned(state.params.saturation.toFloat()), resetValue = 0f,
                            onValueChange = { vm.updateParams(state.params.copy(saturation = it.roundToInt())) },
                        )
                    }
                    if (body == FilmEngines.Body.OPPO) {
                        OppoSlider("饱和", state.params.oppoSaturation) { vm.updateParams(state.params.copy(oppoSaturation = it)) }
                        OppoSlider("冷暖", state.params.oppoWarmth) { vm.updateParams(state.params.copy(oppoWarmth = it)) }
                        OppoSlider("色调", state.params.oppoTint) { vm.updateParams(state.params.copy(oppoTint = it)) }
                    } else if (body == FilmEngines.Body.M10R || body == FilmEngines.Body.M9 || body == FilmEngines.Body.TYP240) {
                        AppleSwitchRow(
                            title = "黑白", checked = state.params.monochrome,
                            onCheckedChange = { vm.updateParams(state.params.copy(monochrome = it)) },
                        )
                    } else if (!leicaControls) {
                        Text(
                            "该机型的色彩风格由预设科学曲线决定，无需手动调整对比度或饱和度。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }
            FilmPanel.CAMERA -> {
                if (!fuji && body != FilmEngines.Body.ARRI && body != FilmEngines.Body.LLOG && body != FilmEngines.Body.OPPO) {
                    LeicaWhiteBalancePanel(body, state.params.wb) {
                        vm.updateParams(state.params.copy(wb = it))
                    }
                }
                if (body == FilmEngines.Body.X2D) {
                    FilmSlider(
                        title = "色温微调", value = state.params.wbTemp, valueRange = -800f..800f,
                        valueText = fmtSigned(state.params.wbTemp.roundToInt().toFloat()) + " K", resetValue = 0f,
                        onValueChange = { vm.updateParams(state.params.copy(wbTemp = snap(it, 50f))) },
                    )
                    FilmSlider(
                        title = "色调微调", value = state.params.wbTint, valueRange = -50f..50f,
                        valueText = fmtSigned(state.params.wbTint.roundToInt().toFloat()), resetValue = 0f,
                        onValueChange = { vm.updateParams(state.params.copy(wbTint = snap(it, 1f))) },
                    )
                }
                DcpRow(
                    label = "配置文件",
                    value = state.dcpLabel.ifBlank { "—" },
                    value2 = state.dcpFileName,
                    badge = if (state.dcpImported) "已导入" else "内置",
                    chevron = true,
                    onClick = { showDcpLibrary = true },
                )
                if (!state.dcpImported && state.dcpLibraryCount > 0) {
                    Text(
                        "配置库有 ${state.dcpLibraryCount} 份未匹配到这台机；点「配置文件」可改绑定机型。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                    )
                }
                DcpRow(
                    label = "对应镜头",
                    value = state.source?.lensTitle ?: "—",
                    value2 = state.source?.focal35?.let { "${it.roundToInt()} mm" }.orEmpty(),
                )
                AppleSwitchRow(
                    title = "镜头暗角校正",
                    subtitle = "关闭时与电脑端一致",
                    checked = state.lensCorrection,
                    onCheckedChange = { vm.setLensCorrection(it) },
                )
                DcpRow(
                    label = "DCP 配置库",
                    value = "",
                    chevron = true,
                    onClick = { showDcpLibrary = true },
                )
            }
            FilmPanel.OUTPUT -> {
                SegmentedRow(
                    label = "预览清晰度",
                    options = listOf("极速 512", "双阶 1440"),
                    selectedIndex = if (state.hiRes) 1 else 0,
                    onSelect = { vm.setHiRes(it == 1) },
                    summary = "拖动时 512 极速响应，停手自动精修至 1440 高清（支持双指放大查细节）",
                )
                FilmSlider(
                    title = "色度降噪",
                    value = state.chromaDenoise.toFloat(),
                    valueRange = 0f..3f,
                    steps = 2,
                    valueText = when (state.chromaDenoise.coerceIn(0, 3)) {
                        0 -> "关"
                        1 -> "1 · 3×3"
                        2 -> "2 · 5×5"
                        else -> "3 · 7×7"
                    },
                    resetValue = FilmChromaDenoise.DEFAULT_LEVEL.toFloat(),
                    onValueChange = { vm.setChromaDenoise(it.roundToInt()) },
                )
                if (state.chromaDenoise > 0) SegmentedRow(
                    label = "降噪核形",
                    options = listOf("矩形窗", "高斯"),
                    selectedIndex = if (state.chromaKernel == FilmChromaDenoise.KERNEL_BOX) 0 else 1,
                    onSelect = {
                        vm.setChromaKernel(
                            if (it == 0) FilmChromaDenoise.KERNEL_BOX else FilmChromaDenoise.KERNEL_GAUSSIAN,
                        )
                    },
                    summary = "高斯=二项式级联，噪声与彩边平衡更好；矩形窗=方框平均，压噪更狠",
                )
                if (state.engine.body == FilmEngines.Body.OPPO) SegmentedRow(
                    label = "引导滤波核",
                    options = listOf("矩形窗", "高斯"),
                    selectedIndex = if (state.oppoKernel == OppoKernel.KERNEL_GAUSSIAN) 1 else 0,
                    onSelect = {
                        vm.setOppoKernel(
                            if (it == 1) OppoKernel.KERNEL_GAUSSIAN else OppoKernel.KERNEL_BOX,
                        )
                    },
                    summary = "高斯=二项式级联，过渡更柔；矩形窗与电脑端一致",
                )
                if (FilmEngines.supportsUltraHdr(state.engine, state.params)) AppleSwitchRow(
                    title = "导出 Ultra HDR",
                    subtitle = "主图 + 增益图，支持的屏幕上高光更亮",
                    checked = state.ultraHdr,
                    onCheckedChange = { vm.setUltraHdr(it) },
                )
                if (fuji) AppleSwitchRow(
                    title = "快速显影",
                    checked = state.params.fast,
                    onCheckedChange = { vm.setFast(it) },
                )
                AppleSwitchRow(
                    title = "写入显影参数",
                    subtitle = "保存在照片元数据中",
                    checked = state.params.mark,
                    onCheckedChange = { vm.updateParams(state.params.copy(mark = it)) },
                )
                FilmProjectLink(FilmProject.ANYCAM)
            }
        }
    }

    if (showStyleGrid) {
        val engine = state.engine
        FilmStyleSheet(
            engine = engine,
            selectedAsset = state.look.asset,
            // 直接传状态 map：格子读到自己那张时自动重组，不用外层再算一次快照
            thumbnails = vm.lookThumbnails,
            onSelect = { look ->
                vm.selectLook(look)
                showStyleGrid = false
            },
            onDismiss = { showStyleGrid = false },
        )
    }
}

@Composable
private fun OppoSlider(title: String, value: Float, onChange: (Float) -> Unit) {
    FilmSlider(
        title = title, value = value, valueRange = -100f..100f,
        valueText = fmtSigned(value.roundToInt().toFloat()), resetValue = 0f,
        onValueChange = { onChange(snap(it, 5f)) },
    )
}

/** 「全部风格」入口：白底圆角胶囊 + 向下箭头，与风格提示行文字平齐。 */
@Composable
internal fun StyleEntryButton(onOpenAll: () -> Unit) {
    Surface(
        onClick = onOpenAll,
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
        shadowElevation = 2.dp,
        modifier = Modifier.size(width = 44.dp, height = 30.dp),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                Icons.Filled.KeyboardArrowDown,
                contentDescription = "全部风格",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun FilmLookStrip(
    state: FilmViewModel.State,
    vm: FilmViewModel,
    onOpenAll: () -> Unit = {},
) {
    val looks = state.engine.looks
    val canRenderThumbs = state.clean != null
    // key 必须带 canRender：主预览渲染完成后 clean 才非空，这时缩略图才有会话可用
    LaunchedEffect(state.engine.id, state.source, canRenderThumbs) {
        if (canRenderThumbs) vm.ensureLookThumbnails(state.engine, state.look)
    }
    // 与「全部风格」网格共用缓存：key = engineId:asset
    val thumbnails = remember(state.engine.id, vm.lookThumbnails.size) {
        looks.mapNotNull { look ->
            vm.lookThumbnails["${state.engine.id}:${look.asset}"]?.let { look.asset to it }
        }.toMap()
    }
    FilmLookCards(
        looks = looks.map { FilmLookOption(it.asset, it.label) },
        selectedId = state.look.asset,
        thumbnails = thumbnails,
        onSelect = { id -> vm.selectLook(looks.first { it.asset == id }) },
    )
}

@Composable
private fun LeicaWhiteBalancePanel(body: FilmEngines.Body, spec: String, onChange: (String) -> Unit) {
    val isM9 = body == FilmEngines.Body.M9
    val isLeicaAwb = isM9 || body == FilmEngines.Body.TYP240 || body == FilmEngines.Body.M10R
    val kelvin = spec.substringBefore(',').removeSuffix("K").toFloatOrNull()
    val duvMilli = ((spec.substringAfter(',', "0").toFloatOrNull() ?: 0f) * 1000f).roundToInt()
    val manual = kelvin != null
    if (isLeicaAwb) {
        val autoLabel = when (body) {
            FilmEngines.Body.M9 -> "M9 自动"
            FilmEngines.Body.TYP240 -> "Typ 240 自动"
            FilmEngines.Body.M10R -> "M10-R 自动"
        }
        val modes = if (isM9) {
            listOf(
                "auto" to autoLabel, "camera" to "原片", "5500K" to "色温", "daylight" to "日光", "cloudy" to "阴天",
                "shade" to "阴影", "tungsten" to "钨丝灯", "fluorescent" to "荧光灯", "flash" to "闪光灯",
            )
        } else {
            listOf(
                "auto" to autoLabel, "camera" to "原片", "5500K" to "色温", "daylight" to "日光", "cloudy" to "阴天",
                "shade" to "阴影", "tungsten" to "钨丝灯", "fluoro_warm" to "暖荧光", "fluoro_cool" to "冷荧光",
                "flash" to "闪光灯",
            )
        }
        Text("白平衡", modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = AppleTheme.colors.label)
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(modes, key = { it.first }) { (id, label) ->
                AppleStudioPillChip(
                    label = label,
                    selected = if (id == "5500K") manual else id == spec,
                    onClick = { if (id != "5500K" || !manual) onChange(id) },
                )
            }
        }
    } else {
        SegmentedRow("白平衡", listOf("原片", "手动"), if (manual) 1 else 0, onSelect = {
            if (it == 0) onChange("camera") else if (!manual) onChange("5500K")
        })
    }
    if (kelvin != null) {
        val range = if (isLeicaAwb) 2000f..13100f else 1667f..25000f
        FilmSlider(
            title = "色温", value = kelvin.coerceIn(range), valueRange = range, valueText = "${kelvin.roundToInt()} K",
            onValueChange = {
                val k = snap(it, 100f).coerceIn(range).roundToInt()
                onChange(if (isM9 || duvMilli == 0) "${k}K" else "${k}K,${duvMilli / 1000f}")
            },
        )
        if (!isM9) FilmSlider(
            title = "色偏（Duv）", value = duvMilli.toFloat(), valueRange = -20f..20f,
            valueText = String.format(java.util.Locale.ROOT, "%+.3f", duvMilli / 1000f), resetValue = 0f,
            onValueChange = { onChange("${kelvin.roundToInt()}K,${it.roundToInt() / 1000f}") },
        )
    }
}

// ------------------------------------------------------------------ 预览

@Composable
private fun PreviewArea(
    state: FilmViewModel.State,
    baseline: Bitmap?,
    comparing: Boolean,
    onCompareChange: (Boolean) -> Unit,
    accent: Color,
    onRetry: () -> Unit,
    onOpenDcp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        FilmPreviewFrame(
            preview = state.preview,
            baseline = baseline,
            comparing = comparing,
            onCompareChange = onCompareChange,
            placeholder = when (state.phase) {
                FilmViewModel.Phase.PREPARING -> "读取 RAW…"
                FilmViewModel.Phase.RENDERING -> "显影中…"
                FilmViewModel.Phase.FAILED -> state.error ?: "失败"
                else -> ""
            },
            modifier = Modifier.weight(1f),
        )

        if (state.phase == FilmViewModel.Phase.FAILED) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onRetry) { Text("重试") }
                TextButton(onClick = onOpenDcp) { Text("打开配置库") }
            }
        }

        val src = state.source
        val previewRes = state.preview?.let { "${it.width}×${it.height}" }
        FilmPreviewDetails(
            label = buildString {
                append(src?.bodyLabel ?: if (src == null) "识别中…" else "未识别机型")
                src?.let {
                    append(" · ").append(it.lensTitle)
                    it.focal35?.let { focal -> append(" ").append(focal.roundToInt()).append("mm") }
                }
            },
            description = src?.let { "${previewRes ?: "${it.width}×${it.height}"} · ${it.cct.roundToInt()}K · ${it.dcpName}" },
            status = when {
                state.phase == FilmViewModel.Phase.RENDERING -> "显影 ${(state.progress * 100).roundToInt()}%"
                state.refining -> "高清精修 ${(state.progress * 100).roundToInt()}%"
                state.phase == FilmViewModel.Phase.READY && state.renderMs > 0 ->
                    "${if (state.isDraft) "草稿" else "高清"} ${state.renderMs}ms"
                else -> ""
            },
        )
        if (state.phase == FilmViewModel.Phase.RENDERING || state.refining) {
            LinearProgressIndicator(
                progress = { state.progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(1.5.dp),
                color = accent,
                trackColor = accent.copy(alpha = 0.15f),
            )
        } else {
            Spacer(Modifier.fillMaxWidth().height(1.5.dp))
        }
    }
}

// ------------------------------------------------------------------ 小组件

@Composable
internal fun BackgroundFilmSaveFooter(
    enabled: Boolean,
    exporting: Boolean,
    exportText: String?,
    progress: Float,
    onStartExport: () -> Unit,
) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { onStartExport() }
    FilmSaveFooter(enabled, exporting, exportText, progress) {
        val needPerm = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        // 通知权限只影响"能不能看到进度"，拒绝也照常导出
        if (needPerm) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            ensureBatteryExempt(context)
            onStartExport()
        }
    }
}

/** 校准卡片里的一行：左标签、右值（可带小徽标/箭头），可点击。 */
@Composable
internal fun DcpRow(
    label: String,
    value: String,
    value2: String = "",
    badge: String = "",
    chevron: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = AppleTheme.colors.label, fontSize = 14.sp)
        Spacer(Modifier.weight(1f))
        if (value.isNotBlank()) {
            Text(
                value,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(2f, fill = false),
            )
        }
        if (value2.isNotBlank()) {
            Text(
                " · $value2",
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                fontSize = 11.sp,
            )
        }
        if (badge.isNotBlank()) {
            Text(
                badge,
                color = MaterialTheme.colorScheme.primary,
                fontSize = 10.sp,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        if (chevron) {
            Text(
                "›",
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                fontSize = 16.sp,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

// ------------------------------------------------------------------ 工具

/** 滑杆连续取值，胶片参数按 0.5 / 0.25 档位取整。 */
private fun snap(v: Float, step: Float): Float = (v / step).roundToInt() * step

private fun fmtSigned(v: Float): String {
    if (v == 0f) return "0"
    val text = DecimalFormat("0.##").format(v)
    return if (v > 0f) "+$text" else text
}

/** 灭屏续跑的前提：电池不优化白名单（见 v4.16.0 实测）。 */
private fun ensureBatteryExempt(context: android.content.Context) {
    runCatching {
        val pm = context.getSystemService(PowerManager::class.java)
        if (pm?.isIgnoringBatteryOptimizations(context.packageName) == true) return
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        )
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }.onFailure { android.util.Log.w("Film", "battery exempt prompt failed", it) }
}
