package com.galleryai.film

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DecimalFormat
import kotlin.math.abs
import kotlin.math.roundToInt
import com.galleryai.composition.ui.lut.rememberSheetUpwardOverscrollBlocker
import com.galleryai.ui.components.AppleSwitchRow

internal val FOTU_LIGHT_BOOST_OPTIONS: List<Pair<String, String>> = listOf(
    "off" to "关",
    "gentle" to "轻",
    "moderate" to "中",
    "bold" to "强",
)

internal fun resolveFotuLightBoostIndex(lightBoost: String): Int {
    val idx = FOTU_LIGHT_BOOST_OPTIONS.indexOfFirst { it.first == lightBoost }
    return if (idx >= 0) idx else 2
}

internal enum class FotuTab(val id: String, val title: String) {
    BASIC("fotu_basic", "曝光"),
    PROCESS("fotu_process", "工艺"),
    DARKROOM("fotu_darkroom", "暗房"),
    SPATIAL("fotu_spatial", "质感"),
    CALIB("fotu_calib", "输出"),
}

internal fun fotuEditorTabs(params: FilmEngineParams): List<EditorTab> {
    val f = params.fotu
    return listOf(
        EditorTab(
            id = FotuTab.BASIC.id,
            title = FotuTab.BASIC.title,
            modified = params.ev != 0f || f.push != 0f || f.filterId.isNotEmpty() || f.medium != "print",
        ),
        EditorTab(
            id = FotuTab.PROCESS.id,
            title = FotuTab.PROCESS.title,
            modified = f.expiredYears > 0f || f.dirStrength != 1f || f.bleach > 0f ||
                f.cameraPreflash > 0f || f.shutterSeconds > 0f,
        ),
        EditorTab(
            id = FotuTab.DARKROOM.id,
            title = FotuTab.DARKROOM.title,
            modified = f.printStock.isNotEmpty() || f.viewingKelvin != 0f || f.printerPreflash > 0f ||
                f.printerFilter || f.printerLightR != 25f || f.printerLightG != 25f || f.printerLightB != 25f ||
                f.shadowDetail > 0f || f.highlightDetail > 0f || f.negativeScanner ||
                (f.medium == "digital-reference" && f.style != 0),
        ),
        EditorTab(
            id = FotuTab.SPATIAL.id,
            title = FotuTab.SPATIAL.title,
            modified = !f.halation || !f.grain || f.frameSize != "135" || f.lightBoost != "moderate" || f.grainSeed != 0,
        ),
        EditorTab(
            id = FotuTab.CALIB.id,
            title = FotuTab.CALIB.title,
            modified = false,
        ),
    )
}

@Composable
internal fun FotuFilmPanelContent(
    tab: FotuTab,
    state: FilmViewModel.State,
    vm: FilmViewModel,
    onOpenDcpLibrary: () -> Unit,
) {
    val context = LocalContext.current
    val data = remember(context) { runCatching { FilmAssets.loadFotuFilm(context) }.getOrNull() }
    val params = state.params
    val f = params.fotu
    val spec = FotuCatalog.find(state.look.asset)
    val stock = data?.stocks?.get(spec.id)

    var showFilterSheet by remember { mutableStateOf(false) }
    var showPrintSheet by remember { mutableStateOf(false) }

    fun updateFotu(transform: (FotuOptions) -> FotuOptions) {
        vm.updateParams(params.copy(fotu = transform(params.fotu)))
    }

    when (tab) {
        FotuTab.BASIC -> {
            FilmSlider(
                title = "曝光",
                value = params.ev,
                valueRange = -2f..2f,
                valueText = fmtSignedNum(params.ev) + " EV",
                resetValue = 0f,
                onValueChange = { vm.updateParams(params.copy(ev = snapNum(it, 0.25f))) },
            )
            if (spec.pushes.isNotEmpty()) {
                val options = remember(spec.id) {
                    (listOf(0f) + spec.pushes.toList()).distinct().sorted()
                }
                Text(
                    "迫冲 / 减冲 (Push / Pull)",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(options, key = { it }) { stops ->
                        val label = when {
                            stops == 0f -> "原速 0"
                            stops > 0f -> "+${fmtFloat(stops)} 档"
                            else -> "${fmtFloat(stops)} 档"
                        }
                        FilterChip(
                            selected = abs(f.push - stops) < 1e-3f,
                            onClick = { updateFotu { it.copy(push = stops) } },
                            label = { Text(label) },
                        )
                    }
                }
            }
            val filterName = remember(f.filterId, data) {
                if (f.filterId.isEmpty()) "无滤镜"
                else data?.filters?.firstOrNull { it.id == f.filterId }?.name ?: f.filterId
            }
            DcpRow(
                label = "镜头滤镜",
                value = filterName,
                badge = if (f.filterId.isNotEmpty()) "已启用" else "",
                chevron = true,
                onClick = { showFilterSheet = true },
            )

            val mediaOpts = if (spec.positive) {
                listOf("print" to "印放", "digital-reference" to "数字直扫")
            } else {
                listOf("print" to "印放", "digital-reference" to "数字直扫", "negative" to "底片观片")
            }
            val medIdx = mediaOpts.indexOfFirst { it.first == f.medium }.coerceAtLeast(0)
            SegmentedRow(
                label = "输出介质",
                options = mediaOpts.map { it.second },
                selectedIndex = medIdx,
                onSelect = { idx -> updateFotu { it.copy(medium = mediaOpts[idx].first) } },
            )
            if (f.medium == "print") {
                DcpRow(
                    label = "印放材质",
                    value = printLabel(f.printStock, stock, spec),
                    chevron = true,
                    onClick = { showPrintSheet = true },
                )
            }
        }

        FotuTab.PROCESS -> {
            FilmSlider(
                title = "过期老化",
                value = f.expiredYears,
                valueRange = 0f..40f,
                valueText = "${f.expiredYears.roundToInt()} 年",
                resetValue = 0f,
                onValueChange = { v -> updateFotu { o -> o.copy(expiredYears = snapNum(v, 1f)) } },
            )
            if (spec.hasDir) {
                FilmSlider(
                    title = "DIR 抑制耦合剂",
                    value = f.dirStrength,
                    valueRange = 0f..3f,
                    valueText = DecimalFormat("0.##").format(f.dirStrength) + "×",
                    resetValue = 1f,
                    onValueChange = { v -> updateFotu { o -> o.copy(dirStrength = snapNum(v, 0.1f)) } },
                )
            }
            if (!spec.positive && !spec.monochrome) {
                FilmSlider(
                    title = "留银冲洗 (Bleach Bypass)",
                    value = f.bleach,
                    valueRange = 0f..1f,
                    valueText = "${(f.bleach * 100f).roundToInt()}%",
                    resetValue = 0f,
                    onValueChange = { v -> updateFotu { o -> o.copy(bleach = snapNum(v, 0.05f)) } },
                )
            }
            FilmSlider(
                title = "机身暗部预曝",
                value = f.cameraPreflash,
                valueRange = 0f..0.25f,
                valueText = DecimalFormat("0.00").format(f.cameraPreflash),
                resetValue = 0f,
                onValueChange = { v -> updateFotu { o -> o.copy(cameraPreflash = snapNum(v, 0.01f)) } },
            )
            if (stock?.reciprocity != null) {
                val shutters = listOf(0f to "关闭", 1f to "1s", 4f to "4s", 15f to "15s", 30f to "30s", 60f to "60s", 120f to "120s")
                Text(
                    "长曝倒易律失效 (快门时长)",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(shutters, key = { it.first }) { (sec, label) ->
                        FilterChip(
                            selected = abs(f.shutterSeconds - sec) < 1e-3f,
                            onClick = { updateFotu { it.copy(shutterSeconds = sec) } },
                            label = { Text(label) },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }

        FotuTab.DARKROOM -> {
            when (f.medium) {
                "print" -> {
                    DcpRow(
                        label = "相纸 / 发行正片",
                        value = printLabel(f.printStock, stock, spec),
                        chevron = true,
                        onClick = { showPrintSheet = true },
                    )
                    val activePsKey = resolvePrintStockKey(f.printStock, stock, spec)
                    val activePs = activePsKey?.let { data?.prints?.get(it) }
                    val isReversalDirect = spec.positive && f.printStock.isEmpty()

                    if (!isReversalDirect) {
                        val lights = listOf(0f to "默认", 2856f to "2856K", 5003f to "5003K", 6504f to "6504K")
                        Text(
                            "观片灯源",
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(lights, key = { it.first }) { (kv, lbl) ->
                                AppleStudioPillChip(
                                    label = lbl,
                                    selected = abs(f.viewingKelvin - kv) < 1f,
                                    onClick = { updateFotu { it.copy(viewingKelvin = kv) } },
                                )
                            }
                        }

                        if (activePs?.projected == true) {
                            FilmSlider(
                                title = "Printer Light · 红 R",
                                value = f.printerLightR,
                                valueRange = 1f..50f,
                                valueText = "${f.printerLightR.roundToInt()}",
                                resetValue = 25f,
                                onValueChange = { v -> updateFotu { o -> o.copy(printerLightR = snapNum(v, 1f)) } },
                            )
                            FilmSlider(
                                title = "Printer Light · 绿 G",
                                value = f.printerLightG,
                                valueRange = 1f..50f,
                                valueText = "${f.printerLightG.roundToInt()}",
                                resetValue = 25f,
                                onValueChange = { v -> updateFotu { o -> o.copy(printerLightG = snapNum(v, 1f)) } },
                            )
                            FilmSlider(
                                title = "Printer Light · 蓝 B",
                                value = f.printerLightB,
                                valueRange = 1f..50f,
                                valueText = "${f.printerLightB.roundToInt()}",
                                resetValue = 25f,
                                onValueChange = { v -> updateFotu { o -> o.copy(printerLightB = snapNum(v, 1f)) } },
                            )
                        } else {
                            FilmSlider(
                                title = "相纸预曝 (Preflash)",
                                value = f.printerPreflash,
                                valueRange = 0f..0.20f,
                                valueText = DecimalFormat("0.00").format(f.printerPreflash),
                                resetValue = 0f,
                                onValueChange = { v -> updateFotu { o -> o.copy(printerPreflash = snapNum(v, 0.01f)) } },
                            )
                            AppleSwitchRow(
                                title = "放大机滤色头 (Y / M)",
                                checked = f.printerFilter,
                                onCheckedChange = { on -> updateFotu { o -> o.copy(printerFilter = on) } },
                            )
                            if (f.printerFilter) {
                                val headY = f.yellow - 0.5f
                                val headM = f.magenta - 0.4f
                                FilmSlider(
                                    title = "黄色滤片 Y",
                                    value = headY,
                                    valueRange = -0.30f..0.30f,
                                    valueText = fmtSignedNum(headY),
                                    resetValue = 0f,
                                    onValueChange = { v -> updateFotu { o -> o.copy(yellow = 0.5f + snapNum(v, 0.02f)) } },
                                )
                                FilmSlider(
                                    title = "品红滤片 M",
                                    value = headM,
                                    valueRange = -0.30f..0.30f,
                                    valueText = fmtSignedNum(headM),
                                    resetValue = 0f,
                                    onValueChange = { v -> updateFotu { o -> o.copy(magenta = 0.4f + snapNum(v, 0.02f)) } },
                                )
                            }
                        }
                    }

                    FilmSlider(
                        title = "暗部细节找回",
                        value = f.shadowDetail,
                        valueRange = 0f..1f,
                        valueText = "${(f.shadowDetail * 100f).roundToInt()}%",
                        resetValue = 0f,
                        onValueChange = { v -> updateFotu { o -> o.copy(shadowDetail = snapNum(v, 0.05f)) } },
                    )
                    FilmSlider(
                        title = "高光细节找回",
                        value = f.highlightDetail,
                        valueRange = 0f..1f,
                        valueText = "${(f.highlightDetail * 100f).roundToInt()}%",
                        resetValue = 0f,
                        onValueChange = { v -> updateFotu { o -> o.copy(highlightDetail = snapNum(v, 0.05f)) } },
                    )
                }

                "digital-reference" -> {
                    if (!spec.positive) {
                        SegmentedRow(
                            label = "直扫影调",
                            options = listOf("参考直扫", "分纸反差"),
                            selectedIndex = if (f.style == 1) 1 else 0,
                            onSelect = { idx -> updateFotu { o -> o.copy(style = idx) } },
                        )
                        if (f.style == 1) {
                            FilmSlider(
                                title = "相纸反差号数 (Grade)",
                                value = f.grade,
                                valueRange = 0f..5f,
                                valueText = DecimalFormat("0.#").format(f.grade),
                                resetValue = 2f,
                                onValueChange = { v -> updateFotu { o -> o.copy(grade = snapNum(v, 0.25f)) } },
                            )
                        }
                    }
                    FilmSlider(
                        title = "暗部细节找回",
                        value = f.shadowDetail,
                        valueRange = 0f..1f,
                        valueText = "${(f.shadowDetail * 100f).roundToInt()}%",
                        resetValue = 0f,
                        onValueChange = { v -> updateFotu { o -> o.copy(shadowDetail = snapNum(v, 0.05f)) } },
                    )
                    FilmSlider(
                        title = "高光细节找回",
                        value = f.highlightDetail,
                        valueRange = 0f..1f,
                        valueText = "${(f.highlightDetail * 100f).roundToInt()}%",
                        resetValue = 0f,
                        onValueChange = { v -> updateFotu { o -> o.copy(highlightDetail = snapNum(v, 0.05f)) } },
                    )
                }

                "negative" -> {
                    AppleSwitchRow(
                        title = "底片扫描模式",
                        subtitle = "开启按扫描仪校准去除片基橙罩；关闭保留灯箱透射底片质感",
                        checked = f.negativeScanner,
                        onCheckedChange = { on -> updateFotu { it.copy(negativeScanner = on) } },
                    )
                }
            }
        }

        FotuTab.SPATIAL -> {
            Text(
                "画幅规格 (影响光晕与颗粒比例)",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(FotuFilmSpatial.FRAME_LABELS.entries.toList(), key = { it.key }) { (key, lbl) ->
                    AppleStudioPillChip(
                        label = lbl,
                        selected = f.frameSize == key,
                        onClick = { updateFotu { it.copy(frameSize = key) } },
                    )
                }
            }
            val hasHalo = stock?.halation?.matrix?.any { it > 0.0 } ?: true
            AppleSwitchRow(
                title = "物理片基光晕 (Halation)",
                subtitle = if (hasHalo) "乙酸纤维片基三层高斯散射模拟" else "此胶卷结构无红层片基散射光晕",
                checked = f.halation,
                enabled = hasHalo,
                onCheckedChange = { on -> updateFotu { it.copy(halation = on) } },
            )
            if (f.halation && hasHalo) {
                val boostIdx = resolveFotuLightBoostIndex(f.lightBoost)
                SegmentedRow(
                    label = "强光光源增强",
                    options = FOTU_LIGHT_BOOST_OPTIONS.map { it.second },
                    selectedIndex = boostIdx,
                    onSelect = { idx -> updateFotu { it.copy(lightBoost = FOTU_LIGHT_BOOST_OPTIONS[idx].first) } },
                    summary = "针对传感器截断的过曝灯具补偿物理红晕",
                )
            }
            AppleSwitchRow(
                title = "泊松团簇物理颗粒 (Grain)",
                subtitle = "按密度自适应的实拍物理卤化银颗粒场",
                checked = f.grain,
                onCheckedChange = { on -> updateFotu { it.copy(grain = on) } },
            )
            if (f.grain) {
                DcpRow(
                    label = "颗粒随机种子",
                    value = if (f.grainSeed == 0) "默认 #0" else "种子 #${f.grainSeed}",
                    badge = "点按换一批",
                    onClick = { updateFotu { it.copy(grainSeed = (it.grainSeed + 1) % 997 + 1) } },
                )
            }
        }

        FotuTab.CALIB -> {
            DcpRow(
                label = "配置文件",
                value = state.dcpLabel.ifBlank { "—" },
                value2 = state.dcpFileName,
                badge = if (state.dcpImported) "已导入" else "内置",
                chevron = true,
                onClick = onOpenDcpLibrary,
            )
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
            SegmentedRow(
                label = "预览清晰度",
                options = listOf("极速 512", "双阶 1440"),
                selectedIndex = if (state.hiRes) 1 else 0,
                onSelect = { vm.setHiRes(it == 1) },
                summary = "拖动时 512 极速响应，停手自动精修至 1440 高清",
            )
            AppleSwitchRow(
                title = "写入显影参数",
                subtitle = "保存在照片元数据中",
                checked = params.mark,
                onCheckedChange = { vm.updateParams(params.copy(mark = it)) },
            )
            DcpRow(
                label = "恢复 FotuFilm 默认参数",
                value = "",
                badge = if (f == FotuOptions(film = spec.id) && params.ev == 0f) "已是默认" else "一键重置",
                onClick = {
                    vm.updateParams(params.copy(ev = 0f, fotu = FotuOptions(film = spec.id)))
                },
            )
            FilmProjectLink(FilmProject.ANYCAM)
        }
    }

    if (showFilterSheet && data != null) {
        FotuFilterPickerSheet(
            filters = data.filters,
            selectedId = f.filterId,
            onSelect = { id ->
                updateFotu { it.copy(filterId = id) }
                showFilterSheet = false
            },
            onDismiss = { showFilterSheet = false },
        )
    }
    if (showPrintSheet && data != null) {
        FotuPrintStockPickerSheet(
            spec = spec,
            stock = stock,
            selectedKey = f.printStock,
            onSelect = { key ->
                updateFotu { it.copy(printStock = key) }
                showPrintSheet = false
            },
            onDismiss = { showPrintSheet = false },
        )
    }
}

private fun resolvePrintStockKey(explicit: String, stock: FotuStock?, spec: FotuFilmSpec): String? {
    if (explicit.isNotEmpty()) return explicit
    if (spec.positive) return null
    val native = stock?.nativePrint.orEmpty()
    return if (native.isEmpty() || native == "screen") "ektacolor-edge" else native
}

private fun printLabel(explicit: String, stock: FotuStock?, spec: FotuFilmSpec): String {
    if (explicit.isEmpty()) {
        if (spec.positive) return "默认直出观片"
        val defKey = resolvePrintStockKey("", stock, spec) ?: "ektacolor-edge"
        return "自动配对 (${FotuData.PRINT_LABELS[defKey] ?: defKey})"
    }
    return FotuData.PRINT_LABELS[explicit] ?: explicit
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FotuFilterPickerSheet(
    filters: List<FotuLensFilter>,
    selectedId: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val studioDark = FilmCanvasTheme.isDark()
    MaterialTheme(colorScheme = FilmCanvasTheme.studioScheme(studioDark)) {
    val palette = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val categories = listOf(
        "all" to "全部",
        "conv" to "色温转换",
        "bw" to "黑白反差",
        "cc" to "CC 校色",
        "nd" to "ND·UV·特效",
    )
    var cat by remember { mutableStateOf("all") }

    fun catOf(f: FotuLensFilter): String = when {
        f.id.startsWith("w85") || f.id.startsWith("w80") || f.id.startsWith("w81") || f.id.startsWith("w82") -> "conv"
        f.id.startsWith("cc") -> "cc"
        f.id.startsWith("nd") || f.id == "w2b" || f.id == "w2e" || f.id == "didymium" -> "nd"
        else -> "bw"
    }

    val filtered = remember(cat, filters) {
        if (cat == "all") filters else filters.filter { catOf(it) == cat }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surfaceContainer,
    ) {
        Column(Modifier.fillMaxHeight(0.82f)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("光学镜头滤镜", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (selectedId.isNotEmpty()) {
                    TextButton(onClick = { onSelect("") }) { Text("卸下滤镜") }
                }
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(categories, key = { it.first }) { (id, lbl) ->
                    FilterChip(
                        selected = cat == id,
                        onClick = { cat = id },
                        label = { Text(lbl, fontSize = 13.sp) },
                    )
                }
            }
            val blockUpwardSheetBounce = rememberSheetUpwardOverscrollBlocker()
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f).nestedScroll(blockUpwardSheetBounce),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                item(key = "__none__") {
                    PickerOptionRow(
                        title = "无滤镜",
                        subtitle = "原始全光谱进光，不加载光学镜片吸收曲线",
                        selected = selectedId.isEmpty(),
                        onClick = { onSelect("") },
                    )
                }
                items(filtered, key = { it.id }) { filter ->
                    PickerOptionRow(
                        title = filter.name,
                        subtitle = filter.id.uppercase(),
                        selected = filter.id == selectedId,
                        onClick = { onSelect(filter.id) },
                    )
                }
            }
        }
    }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FotuPrintStockPickerSheet(
    spec: FotuFilmSpec,
    stock: FotuStock?,
    selectedKey: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val studioDark = FilmCanvasTheme.isDark()
    MaterialTheme(colorScheme = FilmCanvasTheme.studioScheme(studioDark)) {
    val palette = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val options = remember(spec.id) {
        FotuData.PRINT_LABELS.entries
            .filter { (key, _) ->
                val isPositivePaper = key.startsWith("ilfochrome")
                spec.positive == isPositivePaper
            }
            .map { it.key to it.value }
    }
    val defLabel = remember(spec.id, stock) {
        if (spec.positive) "反转直出观片（默认）" else {
            val dk = resolvePrintStockKey("", stock, spec) ?: "ektacolor-edge"
            "自动配对 (${FotuData.PRINT_LABELS[dk] ?: dk})"
        }
    }
    val blockUpwardSheetBounce = rememberSheetUpwardOverscrollBlocker()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surfaceContainer,
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = 560.dp).navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                if (spec.positive) "反转正片印放介质" else "负片相纸 / 电影发行正片",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            )
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .nestedScroll(blockUpwardSheetBounce),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                item(key = "__default__") {
                    PickerOptionRow(
                        title = defLabel,
                        subtitle = if (spec.positive) "胶片自身染料直投银幕 / 灯箱" else "随所选胶卷原厂特性自动匹配最佳印放纸",
                        selected = selectedKey.isEmpty(),
                        onClick = { onSelect("") },
                    )
                }
                items(options, key = { it.first }) { (key, title) ->
                    PickerOptionRow(
                        title = title,
                        subtitle = key,
                        selected = selectedKey == key,
                        onClick = { onSelect(key) },
                    )
                }
            }
        }
    }
    }
}

@Composable
private fun PickerOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(if (selected) palette.primary.copy(alpha = 0.08f) else palette.surface)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) palette.primary else palette.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    fontSize = 11.sp,
                    color = palette.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Icon(Icons.Filled.Check, contentDescription = "已选", tint = palette.primary)
        }
    }
}

private fun snapNum(v: Float, step: Float): Float = (v / step).roundToInt() * step

private fun fmtFloat(v: Float): String = DecimalFormat("0.##").format(v)

private fun fmtSignedNum(v: Float): String {
    if (abs(v) < 1e-4f) return "0"
    val text = DecimalFormat("0.##").format(v)
    return if (v > 0f) "+$text" else text
}
