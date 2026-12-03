package com.galleryai.composition.ui.crop

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import top.yukonga.miuix.kmp.basic.Slider as MiuixSlider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil.compose.rememberAsyncImagePainter
import com.galleryai.composition.engine.RotationMath
import com.galleryai.composition.model.CompositionScore
import com.galleryai.composition.ui.analyze.CompositionRadar
import com.galleryai.composition.ui.icons.MiBack
import com.galleryai.composition.ui.icons.MiCheck
import com.galleryai.composition.ui.icons.MiGrid
import com.galleryai.composition.ui.icons.MiReset
import com.galleryai.composition.ui.icons.MiReplay
import com.galleryai.composition.ui.icons.MiRotate90
import com.galleryai.composition.viewmodel.CropViewModel
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

enum class GuideType(val label: String) {
    NONE("无"),
    THIRDS("九宫格"),
    GOLDEN("黄金比例"),
    DIAGONAL("对角线"),
    SPIRAL("黄金螺旋"),
}

// ---- 裁剪页专用视觉标记(vc167,2026-11-06 用户裁决)----
// 强调色只在本页改成深炭黑,**不扩散到全局**:其余页面仍跟随主题强调色。
// 代价是"同一个确认钮在不同页面两种颜色",这点已确认接受——裁剪页是
// "白底 + 炭黑焦点 + 单一高光色"的专业工具语境,琥珀金刻度尺是唯一的暖色。
private val CropInk = Color(0xFF111827)        // 交互焦点:确认钮 / 选中胶囊 / 高亮图标
private val CropOnInk = Color(0xFFFFFFFF)      // 炭黑底上的文字与图标
private val CropCanvasBg = Color(0xFF18181B)   // 画布卡片底色(深炭灰,非纯黑)

enum class AspectLock(val label: String, val ratio: Float?) {
    FREE("自由", null),
    R43("4:3", 4f / 3f),
    R32("3:2", 3f / 2f),
    R11("1:1", 1f),
    R34("3:4", 3f / 4f),
    R23("2:3", 2f / 3f),
    R169("16:9", 16f / 9f),
    R916("9:16", 9f / 16f),
}

/** 当前拖拽命中目标:四角 / 四边 / 整体平移 / 无 */
private enum class DragMode { NONE, MOVE, TL, TR, BL, BR, TOP, BOTTOM, LEFT, RIGHT }

/**
 * 命中测试(画布像素坐标):角优先于边,边优先于内部平移。
 * [slop] 为可拖动手柄的触摸半径。
 */
private fun hitTestMode(pos: Offset, cl: Float, ct: Float, cr: Float, cb: Float, slop: Float): DragMode {
    val corners = listOf(
        DragMode.TL to Offset(cl, ct),
        DragMode.TR to Offset(cr, ct),
        DragMode.BL to Offset(cl, cb),
        DragMode.BR to Offset(cr, cb),
    )
    for ((mode, p) in corners) {
        if ((pos - p).getDistance() <= slop) return mode
    }
    fun near(v: Float, target: Float) = abs(v - target) <= slop
    if (near(pos.x, cl) && pos.y in ct..cb) return DragMode.LEFT
    if (near(pos.x, cr) && pos.y in ct..cb) return DragMode.RIGHT
    if (near(pos.y, ct) && pos.x in cl..cr) return DragMode.TOP
    if (near(pos.y, cb) && pos.x in cl..cr) return DragMode.BOTTOM
    if (pos.x in cl..cr && pos.y in ct..cb) return DragMode.MOVE
    return DragMode.NONE
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CropScreen(
    imageUri: Uri,
    initialCrop: FloatArray,
    subjectX: Float = 0.5f,
    subjectY: Float = 0.5f,
    initialRotation: Float = 0f,
    initialLutId: String? = null,
    onNavigateBack: () -> Unit,
    onCropped: (originalUri: Uri, croppedUri: Uri) -> Unit,
    viewModel: CropViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    // M5 拉直旋转(小米相册式"框固定、画面转"):
    // quarterTurns = 90° 快捷键累加,fineAngle = 微调滑杆 ±30°
    var fineAngle by remember { mutableFloatStateOf(0f) }
    var quarterTurns by remember { mutableIntStateOf(0) }
    val totalAngle = quarterTurns * 90f + fineAngle
    // 综合角度以 [-180,180] 显示(352° 显示成 -8° 更直观)
    val displayAngle = run {
        var a = totalAngle % 360f
        if (a > 180f) a -= 360f
        if (a < -180f) a += 360f
        a
    }
    // 马达振动反馈(滑杆过刻度 / 按钮按下)
    val motorTick = rememberMotorTick()

    LaunchedEffect(imageUri) {
        // 从推荐方案带入初始角度:整 90° 归入快捷挡,余量归滑杆
        val q = round(initialRotation / 90f).toInt()
        val f = (initialRotation - q * 90f).coerceIn(-30f, 30f)
        quarterTurns = q
        fineAngle = f
        viewModel.setRotation(q * 90f + f)
        viewModel.loadBitmap(imageUri, initialLutId)
    }

    var cropLeft by remember { mutableFloatStateOf(initialCrop[0].coerceIn(0f, 0.9f)) }
    var cropTop by remember { mutableFloatStateOf(initialCrop[1].coerceIn(0f, 0.9f)) }
    var cropRight by remember { mutableFloatStateOf(initialCrop[2].coerceIn(cropLeft + 0.1f, 1f)) }
    var cropBottom by remember { mutableFloatStateOf(initialCrop[3].coerceIn(cropTop + 0.1f, 1f)) }
    var guideType by remember { mutableStateOf(GuideType.THIRDS) }
    var aspectLock by remember { mutableStateOf(AspectLock.FREE) }
    var containerSize by remember { mutableStateOf(IntSize(1, 1)) }
    var dragMode by remember { mutableStateOf(DragMode.NONE) }

    // P1-3:全量影调自选对话框 + 按住对比原貌
    var showAllLuts by remember { mutableStateOf(false) }
    var showOriginalByPress by remember { mutableStateOf(false) }

    // 推荐构图方案:当前选中的下标。-2 = 手动/未套用；-1 = 原图(整幅)基线；>=0 = 方案下标。
    // 用户一旦手动拖框就回到 -2,避免"选中态"与实际裁切框对不上。
    // 初值按入口参数反查:从「构图分析」点了某个方案进来时,推荐栏要直接高亮那一项,
    // 否则用户看不到"我现在站在哪个方案上"。
    var selectedRec by remember(imageUri) {
        val matched = viewModel.suggestionsFor(imageUri.toString()).indexOfFirst { s ->
            abs(s.cropRect.left - initialCrop[0]) < 0.02f &&
                abs(s.cropRect.top - initialCrop[1]) < 0.02f &&
                abs(s.cropRect.right - initialCrop[2]) < 0.02f &&
                abs(s.cropRect.bottom - initialCrop[3]) < 0.02f
        }
        val isFullFrame = initialCrop[0] < 0.01f && initialCrop[1] < 0.01f &&
            initialCrop[2] > 0.99f && initialCrop[3] > 0.99f
        mutableIntStateOf(
            if (matched >= 0) matched else if (isFullFrame) -1 else -2
        )
    }

    // M4:最佳裁剪热力图叠加层开关
    var showHeatmap by remember { mutableStateOf(false) }
    val heatmap = viewModel.heatmap

    // Debounced score update(VM 侧另有 120ms 合流,这里只做轻节流)
    // M5:旋转角度参与实时评分——评分与保存全部走"旋转等效图",所见即所得
    LaunchedEffect(cropLeft, cropTop, cropRight, cropBottom, fineAngle, quarterTurns) {
        kotlinx.coroutines.delay(100)
        val total = quarterTurns * 90f + fineAngle
        viewModel.setRotation(total)
        viewModel.updateScore(cropLeft, cropTop, cropRight, cropBottom, subjectX, subjectY, total)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("裁剪编辑") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(MiBack, contentDescription = "返回")
                    }
                },
                actions = {
                    // M4:最佳裁剪热力图开关(叠加层渲染"往哪裁分高")
                    // ⚠️ 这是**全代码唯一**入口。第三方评审把它当成"参考线的重复入口"
                    // 建议删掉——参考线其实在下方 OptionMenu 里,两码事。删这里=热力图功能死。
                    IconButton(onClick = { showHeatmap = !showHeatmap }) {
                        Icon(
                            MiGrid,
                            contentDescription = if (showHeatmap) "隐藏热力图" else "热力图",
                            tint = if (showHeatmap) CropInk
                            else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    // 恢复裁切框为**进入本页时的初始框**。与下方「还原」胶囊不是同一件事:
                    // 那个只清旋转角(quarterTurns/fineAngle),不动框。语义重名靠
                    // contentDescription 区分,不删功能。
                    IconButton(onClick = {
                        cropLeft = initialCrop[0]; cropTop = initialCrop[1]
                        cropRight = initialCrop[2]; cropBottom = initialCrop[3]
                    }) {
                        Icon(MiReset, contentDescription = "重置裁切框")
                    }
                    // 确认按钮:炭黑实心圆钮(vc167)。原来是主题强调色,与画布上的
                    // 琥珀金裁切框形成蓝黄冷暖撞色;改成深炭黑后全页只剩
                    // "白底 + 炭黑焦点 + 琥珀金标尺"三级,专业工具质感。
                    // 保存异步化(S7 补丁):区域解码 + LUT 全图像素变换可达数秒,
                    // 主线程直跑 = "对号没反应";现在转圈提示并防双击。
                    Box(
                        modifier = Modifier
                            .padding(start = 2.dp, end = 10.dp)
                            .size(38.dp)
                            .background(CropInk, CircleShape)
                            .clickable(enabled = !viewModel.saving) {
                                viewModel.saveCroppedAsync(
                                    cropLeft, cropTop, cropRight, cropBottom,
                                ) { croppedUri ->
                                    if (croppedUri != null) onCropped(imageUri, croppedUri)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (viewModel.saving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = CropOnInk,
                            )
                        } else {
                            Icon(
                                MiCheck,
                                contentDescription = "确认",
                                tint = CropOnInk,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            // 底部面板:顶部大圆角(miuix 式浮层面板),替代平直的 BottomAppBar
            // HyperOS 风格浮层面板:miuix 卡片观感(大圆角 + 主题表面色)
            //
            // 配色跟随主题(2026-11-06 用户确认「主题色仍为白色」,撤销 v4.8.1 里
            // 那层固定深色覆盖)。画布保持纯黑以突出照片,面板回归浅色——
            // 与系统相册的裁剪页一致,也让"比例/参考线"这类选项在浅底上更易读。
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            ) {
                Column(
                    modifier = Modifier
                        // 小屏/内容多时面板可竖向滚动,避免强度行等尾部内容被挤出屏幕
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    // ---- 旋转 / 比例 / 参考线:合并成单行工具条(2026-11-06)----
                    // 原先是两排:「图标行(还原 · 旋转 · 角度读数)」+「比例 · 参考线行」,
                    // 面板被吃掉两行高度,而这两组控件在一次编辑里点不了几次。
                    // 现在四项并成一条:两个图标按钮改成与「比例」同款的文字胶囊
                    // (图标 + 名称),角度读数收进「旋转」胶囊的值位——有角度才高亮,
                    // 不再常驻一句「未旋转」占地方。
                    // 窄屏(≤360dp)允许横向滚动,与「推荐构图」同一处理:只滚不裁。
                    // 位置:置顶(2026-11-06 用户裁决)——每次编辑都要碰的高频控件靠上,
                    // 拇指行程最短;风格/方案的横向选择放在它下面。
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ActionPill(
                            icon = MiReplay,
                            label = "还原",
                            onClick = {
                                motorTick()
                                quarterTurns = 0
                                fineAngle = 0f
                            },
                        )
                        ActionPill(
                            icon = MiRotate90,
                            label = "旋转",
                            // 值位恒显角度(vc167):旧版未旋转时写「未旋转」,渲染成
                            // 「旋转 未旋转」——同一语义说了两遍,五字还撑宽胶囊。
                            // 改成恒显 0.0°,胶囊宽度收敛成一档,四枚更容易均分。
                            value = if (displayAngle != 0f) {
                                "${String.format("%+.1f", displayAngle)}°"
                            } else {
                                "0.0°"
                            },
                            emphasized = displayAngle != 0f,
                            onClick = {
                                motorTick()
                                quarterTurns = (quarterTurns + 1) % 4
                            },
                        )
                        OptionMenu(
                            label = "比例",
                            value = aspectLock.label,
                            options = AspectLock.entries.map { it.label },
                            selectedIndex = aspectLock.ordinal,
                            onSelect = { idx ->
                                val lock = AspectLock.entries[idx]
                                aspectLock = lock
                                // 选中态与裁切框重新对齐:套用过推荐方案后改比例,从方案改起
                                selectedRec = -2
                                lock.ratio?.let { r ->
                                    // 用图片真实宽高比换算(不是容器比),否则锁定后框形不对
                                    val bmp = viewModel.bitmap
                                    val imgAspect =
                                        if (bmp != null) bmp.width.toFloat() / bmp.height else 1f
                                    val (nl, nt, nr, nb) = snapAspect(
                                        cropLeft, cropTop, cropRight, cropBottom, r, imgAspect
                                    )
                                    cropLeft = nl; cropTop = nt
                                    cropRight = nr; cropBottom = nb
                                }
                            },
                        )
                        OptionMenu(
                            label = "参考线",
                            value = guideType.label,
                            options = GuideType.entries.map { it.label },
                            selectedIndex = guideType.ordinal,
                            onSelect = { idx -> guideType = GuideType.entries[idx] },
                        )
                    }

                    // ---- 推荐构图方案(2026-11-06)----
                    // 数据来自本次分析发布的候选裁切(CompositionSession 快照),与「构图分析」
                    // 页展示的是同一批方案、同一个综合分——不是裁剪页另算一套。
                    // 位置:2026-11-06 用户裁决下移到工具条之后。工具条是每次编辑都要碰的
                    // 高频控件,推荐方案是"点一下就换"的低频操作,高频的应该更靠上、更靠近
                    // 画布,拇指行程更短。
                    val recs = viewModel.suggestionsFor(imageUri.toString())
                    if (recs.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        SectionLabel("推荐构图")
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // 基线:原图整幅不裁。没有方案时它就是"当前",有方案时它是比较基准。
                            RecChip(
                                title = "原图",
                                score = null,
                                selected = selectedRec == -1,
                                onClick = {
                                    motorTick()
                                    selectedRec = -1
                                    aspectLock = AspectLock.FREE
                                    cropLeft = 0f; cropTop = 0f
                                    cropRight = 1f; cropBottom = 1f
                                },
                            )
                            // 同比例候选会出现两三个一模一样的「16:9 68」,点之前无法区分
                            // (vc167)。这里只做**标示**区分(①②③),不动推荐池本身——
                            // 引擎侧按 IoU 去重会改变候选数量与既有回归断言,单独一版做。
                            val labelCounts = recs.groupingBy { it.aspectLabel }.eachCount()
                            val labelSeen = HashMap<String, Int>()
                            recs.forEachIndexed { i, s ->
                                val raw = s.aspectLabel.ifBlank { "方案 ${i + 1}" }
                                val title = if ((labelCounts[raw] ?: 0) > 1) {
                                    val n = (labelSeen[raw] ?: 0) + 1
                                    labelSeen[raw] = n
                                    "$raw ${"①②③④⑤".getOrNull(n - 1) ?: "$n"}"
                                } else {
                                    raw
                                }
                                RecChip(
                                    title = title,
                                    score = s.overallScore,
                                    selected = selectedRec == i,
                                    onClick = {
                                        motorTick()
                                        selectedRec = i
                                        // 旋转:整 90° 归快捷挡,余量给微调滑杆(与入口带入同口径)
                                        val q = round(s.rotationDegrees / 90f).toInt()
                                        quarterTurns = q
                                        fineAngle = (s.rotationDegrees - q * 90f).coerceIn(-30f, 30f)
                                        cropLeft = s.cropRect.left.coerceIn(0f, 0.9f)
                                        cropTop = s.cropRect.top.coerceIn(0f, 0.9f)
                                        cropRight = s.cropRect.right.coerceIn(cropLeft + 0.1f, 1f)
                                        cropBottom = s.cropRect.bottom.coerceIn(cropTop + 0.1f, 1f)
                                        // 比例锁跟随方案标注,否则下次拖框会按"自由"处理
                                        aspectLock = AspectLock.entries
                                            .firstOrNull { it.label == s.aspectLabel } ?: AspectLock.FREE
                                    },
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    // ---- 影调(LUT)选择条(S6):仅当本次分析有推荐时显示 ----
                    // ---- 影调(LUT)选择条(S6):仅当推荐池非空时显示 ----
                    if (viewModel.allLutPool.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        SectionLabel("影调")
                        Spacer(modifier = Modifier.height(4.dp))
                        // 统一成一种胶囊语言(vc167):旧版这一行有三套样式——
                        // FilterChip(关闭/全部,有描边)、LutToneChip(8dp 圆角 + 选中描边)、
                        // 上方工具胶囊(50 全圆无边框),同一面板三种按钮,割裂感明显。
                        // 现在全部走 TonePill:50 全圆、无边框、选中炭黑实心。
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TonePill(
                                text = "关闭",
                                selected = viewModel.selectedLutId == null,
                                onClick = { viewModel.selectLut(null) },
                            )
                            // P1-2:chips 来自裁剪区域重排后的推荐(随拖框即时重排)
                            viewModel.lutRecommendations.forEach { rec ->
                                LutToneChip(
                                    profile = rec.profile,
                                    selected = viewModel.selectedLutId == rec.profile.id,
                                    onClick = { viewModel.selectLut(rec.profile, rec.strength) },
                                )
                            }
                            // P1-3:全量自选入口
                            TonePill(
                                text = "全部 ⌄",
                                selected = false,
                                onClick = { showAllLuts = true },
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        // P1-3:按住对比——主画布临时显示无 LUT 原貌,松手恢复
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "按住「对比」查看原貌，松手恢复当前影调",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .pointerInput(Unit) {
                                        detectTapGestures(
                                            onPress = {
                                                showOriginalByPress = true
                                                try { awaitRelease() } finally { showOriginalByPress = false }
                                            },
                                        )
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    "对比",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        // 强度调节行:选中影调后显示,拖动经 updateLutStrength 钳到 maxStrength
                        // 并实时重渲染画布(与查看器面板同口径)
                        if (viewModel.selectedLutId != null) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "强度",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                MiuixSlider(
                                    value = viewModel.lutStrength,
                                    onValueChange = { viewModel.updateLutStrength(it) },
                                    valueRange = 0f..(viewModel.selectedProfile?.maxStrength ?: 1f),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        // P1-3:全量影调自选对话框
                        if (showAllLuts) {
                            AllLutsDialog(
                                pool = viewModel.allLutPool,
                                selectedId = viewModel.selectedLutId,
                                onSelect = { viewModel.selectLut(it, it.defaultStrength) },
                                onDismiss = { showAllLuts = false },
                            )
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Image + crop overlay
            // 画布容器(vc167 用户裁决「有界模式」):底色 纯黑 → 深炭灰 #18181B,
            // 并加 12dp 左右留白 + 16dp 圆角,让深色画布像一张内嵌的相框卡片,
            // 而不是通栏把白色界面切成"白—黑—白"三段。
            // 关键:`padding` 必须在 `onSizeChanged` 之前——containerSize 是
            // computeFitRect 的输入,报的必须是**减去留白后的实际绘制区**,否则
            // 裁切框与照片的贴合会整体偏移 12dp。
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .background(CropCanvasBg, RoundedCornerShape(16.dp))
                    .clip(RoundedCornerShape(16.dp))
                    .onSizeChanged { containerSize = it },
                contentAlignment = Alignment.Center
            ) {
                // 画布显示位图 = 基础图应用当前影调(切换/拖强度实时变色);
                // 1024px 预览与全分辨率导出同一条 LutApply 数学,所见即所得
                // P1-3:按住「对比」时显示无 LUT 原貌(displayBase),松手恢复
                val bitmap = if (showOriginalByPress) {
                    viewModel.originalBase ?: viewModel.displayBitmap ?: viewModel.bitmap
                } else {
                    viewModel.displayBitmap ?: viewModel.bitmap
                }
                if (bitmap != null) {
                    // ContentScale.Fit letterboxes the image inside the container; the crop
                    // is stored in image-normalized coordinates and must be mapped through
                    // this displayed rect so the frame never visually leaves the photo
                    val imageRect = remember(bitmap, containerSize) {
                        computeFitRect(bitmap, containerSize)
                    }
                    Box(modifier = Modifier.fillMaxSize()) {
                        // Image(M5:画面绕中心旋转+coverScale 放大铺满,
                        // 与评分/保存的"旋转等效图"完全同口径)
                        val coverScale = remember(bitmap, fineAngle, quarterTurns) {
                            RotationMath.coverScale(
                                bitmap.width.toFloat(), bitmap.height.toFloat(),
                                quarterTurns * 90f + fineAngle,
                            )
                        }
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    rotationZ = quarterTurns * 90f + fineAngle
                                    scaleX = coverScale
                                    scaleY = coverScale
                                },
                            contentScale = ContentScale.Fit,
                        )

                        // M4:最佳裁剪热力图叠加(16×16,绿=优 红=劣;点击顶栏开关)
                        if (showHeatmap && heatmap != null && heatmap.size == 256) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val cellW = size.width / 16f
                                val cellH = size.height / 16f
                                for (gy in 0 until 16) {
                                    for (gx in 0 until 16) {
                                        val v = heatmap[gy * 16 + gx]
                                        val color = when {
                                            v >= 0.75f -> Color(0xFF2E7D32)
                                            v >= 0.55f -> Color(0xFF9CCC65)
                                            v >= 0.45f -> Color(0xFFFFF59D)
                                            v >= 0.30f -> Color(0xFFFFB74D)
                                            else -> Color(0xFFE53935)
                                        }
                                        drawRect(
                                            color = color.copy(alpha = 0.40f),
                                            topLeft = Offset(gx * cellW, gy * cellH),
                                            size = Size(cellW, cellH),
                                        )
                                    }
                                }
                            }
                        }

                        // Crop overlay canvas
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(imageRect, aspectLock) {
                                    val touchSlop = 24.dp.toPx()
                                    val minS = 0.1f
                                    detectDragGestures(
                                        onDragStart = { start ->
                                            dragMode = hitTestMode(
                                                start,
                                                imageRect.left + cropLeft * imageRect.width,
                                                imageRect.top + cropTop * imageRect.height,
                                                imageRect.left + cropRight * imageRect.width,
                                                imageRect.top + cropBottom * imageRect.height,
                                                touchSlop,
                                            )
                                            // 手动动框就不再是"某个推荐方案"了:清掉选中态,
                                            // 否则推荐栏还高亮着上一个方案,与实际裁切框对不上
                                            if (dragMode != DragMode.NONE) selectedRec = -2
                                        },
                                        onDragEnd = { dragMode = DragMode.NONE },
                                        onDragCancel = { dragMode = DragMode.NONE },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            val dx = dragAmount.x / imageRect.width.coerceAtLeast(1f)
                                            val dy = dragAmount.y / imageRect.height.coerceAtLeast(1f)
                                            val aspect = aspectLock.ratio
                                            val imgAspect = bitmap.width.toFloat() / bitmap.height

                                            when (dragMode) {
                                                DragMode.MOVE -> {
                                                    // 整体平移(图内归一化单位)
                                                    val newLeft = (cropLeft + dx).coerceIn(0f, cropRight - 0.05f)
                                                    val newTop = (cropTop + dy).coerceIn(0f, cropBottom - 0.05f)
                                                    val shiftX = newLeft - cropLeft
                                                    val shiftY = newTop - cropTop
                                                    cropLeft = newLeft
                                                    cropTop = newTop
                                                    cropRight = (cropRight + shiftX).coerceIn(cropLeft + 0.05f, 1f)
                                                    cropBottom = (cropBottom + shiftY).coerceIn(cropTop + 0.05f, 1f)
                                                }

                                                DragMode.LEFT -> {
                                                    if (aspect == null) {
                                                        cropLeft = (cropLeft + dx).coerceIn(0f, cropRight - minS)
                                                    } else {
                                                        // 高度固定 → 宽度由比例决定,锚定右边
                                                        val h = cropBottom - cropTop
                                                        val w = (h * aspect / imgAspect).coerceIn(minS, cropRight)
                                                        cropLeft = cropRight - w
                                                    }
                                                }

                                                DragMode.RIGHT -> {
                                                    if (aspect == null) {
                                                        cropRight = (cropRight + dx).coerceIn(cropLeft + minS, 1f)
                                                    } else {
                                                        val h = cropBottom - cropTop
                                                        val w = (h * aspect / imgAspect).coerceIn(minS, 1f - cropLeft)
                                                        cropRight = cropLeft + w
                                                    }
                                                }

                                                DragMode.TOP -> {
                                                    if (aspect == null) {
                                                        cropTop = (cropTop + dy).coerceIn(0f, cropBottom - minS)
                                                    } else {
                                                        val w = cropRight - cropLeft
                                                        val h = (w * imgAspect / aspect).coerceIn(minS, cropBottom)
                                                        cropTop = cropBottom - h
                                                    }
                                                }

                                                DragMode.BOTTOM -> {
                                                    if (aspect == null) {
                                                        cropBottom = (cropBottom + dy).coerceIn(cropTop + minS, 1f)
                                                    } else {
                                                        val w = cropRight - cropLeft
                                                        val h = (w * imgAspect / aspect).coerceIn(minS, 1f - cropTop)
                                                        cropBottom = cropTop + h
                                                    }
                                                }

                                                DragMode.TL, DragMode.TR, DragMode.BL, DragMode.BR -> {
                                                    // 对角为锚点;锁定比例时取两轴候选的较大者再解另一轴
                                                    val anchorLeft =
                                                        if (dragMode == DragMode.TL || dragMode == DragMode.BL) cropRight else cropLeft
                                                    val anchorTop =
                                                        if (dragMode == DragMode.TL || dragMode == DragMode.TR) cropBottom else cropTop
                                                    val maxW =
                                                        if (dragMode == DragMode.TL || dragMode == DragMode.BL) anchorLeft else 1f - anchorLeft
                                                    val maxH =
                                                        if (dragMode == DragMode.TL || dragMode == DragMode.TR) anchorTop else 1f - anchorTop
                                                    val candW =
                                                        if (dragMode == DragMode.TL || dragMode == DragMode.BL) anchorLeft - (cropLeft + dx)
                                                        else (cropRight + dx) - anchorLeft
                                                    val candH =
                                                        if (dragMode == DragMode.TL || dragMode == DragMode.TR) anchorTop - (cropTop + dy)
                                                        else (cropBottom + dy) - anchorTop

                                                    var w = candW.coerceIn(minS, maxW)
                                                    var h = candH.coerceIn(minS, maxH)
                                                    if (aspect != null) {
                                                        w = max(w, h * aspect / imgAspect)
                                                        h = w * imgAspect / aspect
                                                        if (h > maxH) {
                                                            h = maxH
                                                            w = (h * aspect / imgAspect).coerceIn(minS, maxW)
                                                        }
                                                        if (w > maxW) {
                                                            w = maxW
                                                            h = (w * imgAspect / aspect).coerceIn(minS, maxH)
                                                        }
                                                    }
                                                    when (dragMode) {
                                                        DragMode.TL -> { cropLeft = anchorLeft - w; cropTop = anchorTop - h }
                                                        DragMode.TR -> { cropRight = anchorLeft + w; cropTop = anchorTop - h }
                                                        DragMode.BL -> { cropLeft = anchorLeft - w; cropBottom = anchorTop + h }
                                                        DragMode.BR -> { cropRight = anchorLeft + w; cropBottom = anchorTop + h }
                                                        else -> {}
                                                    }
                                                }

                                                DragMode.NONE -> {}
                                            }
                                        },
                                    )
                                }
                        ) {
                            val w = size.width
                            val h = size.height
                            val cl = imageRect.left + cropLeft * imageRect.width
                            val ct = imageRect.top + cropTop * imageRect.height
                            val cr = imageRect.left + cropRight * imageRect.width
                            val cb = imageRect.top + cropBottom * imageRect.height

                            // Dimmed overlay outside crop
                            drawRect(Color.Black.copy(alpha = 0.5f), Offset(0f, 0f), Size(w, ct))
                            drawRect(Color.Black.copy(alpha = 0.5f), Offset(0f, cb), Size(w, h - cb))
                            drawRect(Color.Black.copy(alpha = 0.5f), Offset(0f, ct), Size(cl, cb - ct))
                            drawRect(Color.Black.copy(alpha = 0.5f), Offset(cr, ct), Size(w - cr, cb - ct))

                            // Crop border
                            drawRect(Color.White, Offset(cl, ct), Size(cr - cl, cb - ct), style = Stroke(2.dp.toPx()))

                            // Corner handles(圆帽端点,更精致)
                            val handleLen = 20.dp.toPx()
                            val handleColor = Color(0xFFFFB700)
                            val sw = 3.dp.toPx()
                            val cap = StrokeCap.Round
                            // Top-left
                            drawLine(handleColor, Offset(cl, ct), Offset(cl + handleLen, ct), sw, cap)
                            drawLine(handleColor, Offset(cl, ct), Offset(cl, ct + handleLen), sw, cap)
                            // Top-right
                            drawLine(handleColor, Offset(cr, ct), Offset(cr - handleLen, ct), sw, cap)
                            drawLine(handleColor, Offset(cr, ct), Offset(cr, ct + handleLen), sw, cap)
                            // Bottom-left
                            drawLine(handleColor, Offset(cl, cb), Offset(cl + handleLen, cb), sw, cap)
                            drawLine(handleColor, Offset(cl, cb), Offset(cl, cb - handleLen), sw, cap)
                            // Bottom-right
                            drawLine(handleColor, Offset(cr, cb), Offset(cr - handleLen, cb), sw, cap)
                            drawLine(handleColor, Offset(cr, cb), Offset(cr, cb - handleLen), sw, cap)

                            // Edge mid grips:提示四条边也可拖拽
                            val grip = 10.dp.toPx()
                            val midX = (cl + cr) / 2f
                            val midY = (ct + cb) / 2f
                            drawLine(Color.White.copy(alpha = 0.9f), Offset(midX - grip, ct), Offset(midX + grip, ct), sw, cap)
                            drawLine(Color.White.copy(alpha = 0.9f), Offset(midX - grip, cb), Offset(midX + grip, cb), sw, cap)
                            drawLine(Color.White.copy(alpha = 0.9f), Offset(cl, midY - grip), Offset(cl, midY + grip), sw, cap)
                            drawLine(Color.White.copy(alpha = 0.9f), Offset(cr, midY - grip), Offset(cr, midY + grip), sw, cap)

                            // Composition guide lines(拉直时若无参考线则自动显示
                            // 三分网格,与小米相册"拉直显示网格"一致)
                            val cropW = cr - cl
                            val cropH = cb - ct
                            val effGuide =
                                if (totalAngle % 360f != 0f && guideType == GuideType.NONE) GuideType.THIRDS
                                else guideType

                            when (effGuide) {
                                GuideType.THIRDS -> {
                                    val lineColor = Color.White.copy(alpha = 0.4f)
                                    for (i in 1..2) {
                                        val x = cl + cropW * i / 3
                                        drawLine(lineColor, Offset(x, ct), Offset(x, cb), 1.dp.toPx())
                                        val y = ct + cropH * i / 3
                                        drawLine(lineColor, Offset(cl, y), Offset(cr, y), 1.dp.toPx())
                                    }
                                }
                                GuideType.GOLDEN -> {
                                    val lineColor = Color(0xFFFFB700).copy(alpha = 0.4f)
                                    val positions = listOf(0.382f, 0.618f)
                                    for (p in positions) {
                                        drawLine(lineColor, Offset(cl + cropW * p, ct), Offset(cl + cropW * p, cb), 1.dp.toPx())
                                        drawLine(lineColor, Offset(cl, ct + cropH * p), Offset(cr, ct + cropH * p), 1.dp.toPx())
                                    }
                                }
                                GuideType.DIAGONAL -> {
                                    val lineColor = Color.White.copy(alpha = 0.3f)
                                    drawLine(lineColor, Offset(cl, ct), Offset(cr, cb), 1.dp.toPx())
                                    drawLine(lineColor, Offset(cr, ct), Offset(cl, cb), 1.dp.toPx())
                                }
                                GuideType.SPIRAL -> {
                                    // Approximate golden spiral using quarter arcs
                                    val spiralColor = Color(0xFFFFB700).copy(alpha = 0.4f)
                                    val path = Path()
                                    val s = min(cropW, cropH)
                                    var ax = cl; var ay = ct
                                    path.moveTo(ax, ay)
                                    val segments = listOf(
                                        cropW to 0f, // right
                                        0f to cropH, // down
                                        -cropW to 0f, // left
                                        0f to -cropH, // up
                                    )
                                    // Simplified spiral: just draw the main curve
                                    val cx = cl + cropW * 0.618f
                                    val cy = ct + cropH * 0.618f
                                    val spiralPath = Path().apply {
                                        moveTo(cr, cy)
                                        // Quarter arcs approximating golden spiral
                                        arcTo(Rect(cx, cy - cropH * 0.382f, cr, cy + cropH * 0.618f), 0f, -90f, false)
                                        arcTo(Rect(cx - cropW * 0.382f, cy, cx + cropW * 0.618f, cy + cropH * 0.618f), -90f, -90f, false)
                                    }
                                    drawPath(spiralPath, spiralColor, style = Stroke(1.5.dp.toPx()))
                                }
                                GuideType.NONE -> {}
                            }
                        }
                    }
                } else {
                    CircularProgressIndicator(color = Color.White)
                }

                // ---- 评分微胶囊(2026-11-06)----
                // 原来是面板里的 40dp 圆环 + 4 条进度条,占掉约 60dp 面板高度;而调框时
                // 眼睛在画面上,评分放在画面顶部才能"边拖边看"。半透明黑底保证在亮照片
                // 上依然可读(HDR/雪景这类高亮画面下,纯白字不加底会糊成一片)。
                // scoreReady 之前 currentScore 只是占位值,展示出来就是假分数,故门控。
                if (viewModel.scoreReady && viewModel.currentScore.composite > 0f) {
                    val sc = viewModel.currentScore
                    // 综合分走 viewModel.liveOverall()(0-100,与推荐胶囊同口径)。
                    // 旧实现在这里自己算 `(0.5*live/10 + 0.5*composite) * 10` —— 量纲 0-10、
                    // 构图分未校准、NIMA 权重 50%,和旁边 68 分的胶囊根本不可比,
                    // 用户看到单个数字以为是"68 被截断"。见 CropViewModel.liveOverall 注释。
                    val overall = viewModel.liveOverall()
                    // 等宽数字:拖框时分数连续变化,比例字宽会让整条胶囊左右抖动
                    val tnum = MaterialTheme.typography.titleSmall
                        .copy(fontFeatureSettings = "tnum")
                    val tnumSm = MaterialTheme.typography.labelSmall
                        .copy(fontFeatureSettings = "tnum")
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 10.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.42f))
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 裸数字没有语义,补「综合」;后面用一道细分隔线把
                        // "总分"与"四个分项"分成两个信息组
                        Text(
                            "综合",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.62f),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("$overall", style = tnum, color = Color.White)
                        Spacer(Modifier.width(9.dp))
                        Box(
                            Modifier
                                .width(1.dp)
                                .height(11.dp)
                                .background(Color.White.copy(alpha = 0.22f)),
                        )
                        listOf(
                            "三分" to maxOf(sc.ruleOfThirds, sc.goldenRatio),
                            "平衡" to sc.visualBalance,
                            "色彩" to sc.colorHarmony,
                            "技术" to sc.technicalQuality,
                        ).forEach { (name, v) ->
                            Spacer(Modifier.width(9.dp))
                            Text(
                                name,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.62f),
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                "${(v * 100).roundToInt()}",
                                style = tnumSm,
                                color = Color.White.copy(alpha = 0.94f),
                            )
                        }
                    }
                }
            }

            // M5:拉直滑杆(小米相册式刻度尺:中央指针固定,刻度随角度滑动,
            // 过整刻度马达轻振,松手吸附到整数度)
            StraightenSlider(
                angle = fineAngle,
                onAngleChange = { newA ->
                    if (floor(newA) != floor(fineAngle)) motorTick()
                    fineAngle = newA
                },
                onAngleFinished = { fineAngle = round(fineAngle) },
                tick = motorTick,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

/**
 * 分区小标题(vc167 取代 miuix [SmallTitle])。
 *
 * 换成自绘的原因:`SmallTitle` 自带内部起始内边距,叠在外层 Column 的 12dp 之上,
 * 标题文字左缘与下方胶囊底色左缘天然错开一档(实测约 28dp vs 16dp),形成锯齿轴线。
 * 而那个内边距是库里的实现细节,换 miuix 版本就会变——靠"手调一个魔数去补偿"
 * 是脆弱结构。这里直接用无额外内边距的 Text,左缘与胶囊底色严格同线。
 */
@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * 推荐构图方案胶囊。
 *
 * 分数用 [CropSuggestion.overallScore](与「构图分析」页同口径的综合分),不是另算的
 * 构图规则分——两处口径一致才能拿来做取舍。选中态用主色实心,未选中的用表面色,
 * 保证一排里能一眼看出"现在用的是哪个"。
 */
@Composable
private fun RecChip(
    title: String,
    score: Int?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        // 选中态用炭黑(vc167):原来是主题强调色,与画布琥珀金裁切框冷暖撞色。
        // 炭黑实心 + 白字是本页唯一的"焦点"语言,与确认钮、影调选中胶囊一致。
        color = if (selected) CropInk
        else MaterialTheme.colorScheme.surface,
        contentColor = if (selected) CropOnInk
        else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.labelMedium)
            if (score != null) {
                Spacer(Modifier.width(6.dp))
                Text(
                    "$score",
                    style = MaterialTheme.typography.labelMedium
                        .copy(fontFeatureSettings = "tnum"),
                    color = if (selected) CropOnInk.copy(alpha = 0.78f)
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 单行工具条里的「动作胶囊」:图标 + 名称,外观与 [OptionMenu] 同一套
 * (RoundedCornerShape(50) + surface 底 + 7dp 纵向内边距 + labelMedium)。
 *
 * 与 [OptionMenu] 的区别只在语义:它执行动作而不是展开菜单,所以没有 `⌄`;
 * [value] 是可选的第二段文字(如旋转角),为空时胶囊只显示图标 + 名称。
 */
@Composable
private fun ActionPill(
    icon: ImageVector,
    label: String,
    value: String? = null,
    emphasized: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(start = 11.dp, end = 11.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = if (emphasized) CropInk
                else MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.width(5.dp))
            Text(label, style = MaterialTheme.typography.labelMedium)
            if (value != null) {
                Spacer(Modifier.width(6.dp))
                Text(
                    value,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (emphasized) CropInk
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 收纳式选项入口:「比例 · 4:3 ⌄」。点开是下拉菜单,选中项打勾。
 *
 * 之所以不用默认的 [FilterChip] 平铺,是因为比例 7 项 + 参考线 5 项会常驻占两行;
 * 收纳成两个入口后,面板首屏留给推荐方案和影调预览——那是每次编辑都要来回看的,
 * 比例和参考线通常只改一次。
 */
@Composable
private fun OptionMenu(
    label: String,
    value: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable { open = true },
        ) {
            Row(
                modifier = Modifier.padding(start = 12.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                Text(value, style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.width(3.dp))
                Text(
                    "⌄",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEachIndexed { i, option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            option,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (i == selectedIndex) CropInk
                            else MaterialTheme.colorScheme.onSurface,
                        )
                    },
                    onClick = {
                        open = false
                        onSelect(i)
                    },
                    trailingIcon = if (i == selectedIndex) {
                        { Icon(MiCheck, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else null,
                )
            }
        }
    }
}

@Composable
fun ScoreBar(label: String, value: Float) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(vertical = 2.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(40.dp))
        LinearProgressIndicator(
            progress = { value.coerceIn(0f, 1f) },
            modifier = Modifier
                .width(80.dp)
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = when {
                value >= 0.7f -> Color(0xFF4CAF50)
                value >= 0.4f -> Color(0xFFFFC107)
                else -> Color(0xFFF44336)
            },
            trackColor = Color.LightGray.copy(alpha = 0.3f),
        )
        Text(
            String.format("%.0f%%", value * 100),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(start = 4.dp)
        )
    }
}

/** Rect (in canvas pixels) where a ContentScale.Fit image is actually drawn inside the container. */
private fun computeFitRect(bitmap: Bitmap, container: IntSize): Rect {
    val cw = container.width.toFloat().coerceAtLeast(1f)
    val ch = container.height.toFloat().coerceAtLeast(1f)
    val scale = min(cw / bitmap.width, ch / bitmap.height)
    val dw = bitmap.width * scale
    val dh = bitmap.height * scale
    return Rect((cw - dw) / 2f, (ch - dh) / 2f, (cw + dw) / 2f, (ch + dh) / 2f)
}

/**
 * Re-fit a normalized crop [left, top, right, bottom] to an exact physical aspect ratio
 * (width/height = [ratio]) for an image with physical aspect [imgAspect], keeping the
 * crop center and staying inside [0, 1].
 */
private fun snapAspect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    ratio: Float,
    imgAspect: Float,
): FloatArray {
    val cx = (left + right) / 2f
    val cy = (top + bottom) / 2f
    var w = right - left
    var h = w * imgAspect / ratio
    if (h > 1f) {
        h = 1f
        w = h * ratio / imgAspect
    }
    if (w > 1f) {
        w = 1f
        h = w * imgAspect / ratio
    }
    val l = (cx - w / 2f).coerceIn(0f, 1f - w)
    val t = (cy - h / 2f).coerceIn(0f, 1f - h)
    return floatArrayOf(l, t, l + w, t + h)
}

/** 滑杆范围(小米相册同款 ±30°)。 */
private const val STRAIGHTEN_MAX = 30f

/**
 * M5 拉直滑杆(小米相册式刻度尺):
 * - 中央指针固定,刻度尺随角度横滑,每 1° 一格、5° 加高、10° 最高;
 * - 拖动时顶部气泡显示当前角度(小米 photo_editor_crop_rotation_format "%d°");
 * - [tick] 在过整刻度时触发马达振动;松手吸附到整数度。
 */
@Composable
private fun StraightenSlider(
    angle: Float,
    onAngleChange: (Float) -> Unit,
    onAngleFinished: () -> Unit,
    tick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val pxPerDegree = with(density) { 10.dp.toPx() }
    // 刻度颜色跟随主题:深色底白刻度,浅色底深刻度,两种主题都清晰
    val tickBase = MaterialTheme.colorScheme.onSurface
    // pointerInput(Unit) 只捕获首次 lambda,角度须走 state 读取最新值
    val currentAngle by rememberUpdatedState(angle)
    Column(modifier) {
        // 角度气泡(仅非零时显示,小米样式:圆角深底 + 粗体白字)
        Box(
            modifier = Modifier.fillMaxWidth().height(22.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (angle != 0f) {
                Text(
                    String.format("%d°", round(angle).toInt()),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragEnd = { onAngleFinished() },
                        onDragCancel = { onAngleFinished() },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            onAngleChange(
                                (currentAngle + dragAmount / pxPerDegree).coerceIn(-STRAIGHTEN_MAX, STRAIGHTEN_MAX)
                            )
                        },
                    )
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val base = size.height
                val swMinor = 1.5.dp.toPx()
                val cap = StrokeCap.Round
                // 可见范围内逐度画刻度(±30° 共 61 格);
                // 距指针越远越淡(miH:引导视线聚焦当前角度)
                val halfVisible = ceil(cx / pxPerDegree).toInt() + 1
                for (d in -halfVisible..halfVisible) {
                    if (abs(d) > STRAIGHTEN_MAX) continue
                    val x = cx + (d - angle) * pxPerDegree
                    if (x < 0f || x > size.width) continue
                    val major = d % 5 == 0
                    val tickH = when {
                        d == 0 -> 24.dp.toPx()
                        d % 10 == 0 -> 20.dp.toPx()
                        d % 5 == 0 -> 13.dp.toPx()
                        else -> 8.dp.toPx()
                    }
                    val fade = (1f - (abs(d - angle) / (STRAIGHTEN_MAX * 2f)).coerceIn(0f, 1f) * 0.55f)
                    val tickColor = tickBase.copy(
                        alpha = if (major) (0.92f * fade).coerceAtLeast(0.35f)
                        else (0.55f * fade).coerceAtLeast(0.18f)
                    )
                    drawLine(
                        tickColor,
                        Offset(x, base - tickH), Offset(x, base),
                        if (major) swMinor * 1.25f else swMinor,
                        cap,
                    )
                }
                // 中央指针:琥珀色圆帽竖线 + 顶部倒三角,小米相册式
                val amber = Color(0xFFFFB700)
                drawLine(
                    amber,
                    Offset(cx, base - 26.dp.toPx()),
                    Offset(cx, base - 2.dp.toPx()),
                    3.dp.toPx(),
                    cap,
                )
                val triH = 6.dp.toPx()
                val triW = 4.5.dp.toPx()
                val tri = Path().apply {
                    moveTo(cx, base - 26.dp.toPx() + triH * 0.4f)
                    lineTo(cx - triW, base - 26.dp.toPx() - triH)
                    lineTo(cx + triW, base - 26.dp.toPx() - triH)
                    close()
                }
                drawPath(tri, amber)
            }
        }
    }
}

/**
 * 马达振动反馈:短促 tick(15ms)。直接驱动 Vibrator 而非
 * performHapticFeedback——后者受系统"触摸时振动"开关影响,可能静默无效;
 * 走 VibratorManager 拿默认马达。
 */
@Composable
fun rememberMotorTick(): () -> Unit {
    val context = LocalContext.current
    return remember(context) {
        {
            val vb: Vibrator? =
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
                    ?.defaultVibrator
            if (vb?.hasVibrator() == true) {
                try {
                    vb.vibrate(VibrationEffect.createOneShot(15, 90))
                } catch (_: Exception) {
                    // 缺 VIBRATE 权限等场景静默降级,绝不能让振动反馈崩掉裁剪页
                }
            }
        }
    }
}


/**
 * 面板内的通用胶囊(vc167):50 全圆、**无边框**、默认 surface 底 / 选中炭黑实心。
 *
 * 抽出来是为了终结"同一面板里的三套按钮"。旧状态:「关闭/全部」用 Material3
 * [FilterChip](带 1dp 描边的方角胶囊),影调用 [LutToneChip](8dp 圆角 + 选中 1.2dp 描边),
 * 而上方「还原/旋转/比例」是可换 `ActionPill`(全圆无边框)——三种圆角三种描边规则。
 *
 * @param swatch 可选的色彩预览块(影调行用),文字前显示
 */
@Composable
private fun TonePill(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    swatch: (@Composable () -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(50))
            .background(if (selected) CropInk else MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        swatch?.invoke()
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) CropOnInk else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

/**
 * LUT 的三段取样色预览(10×14dp,上中下三段)。
 *
 * 刻意**保留三段取样**而不是换成装饰性双色圆点:这三块颜色是
 * [com.galleryai.composition.ui.lut.lutProbeColor] 按该 LUT 实际映射算出来的
 * 输出色,能预告"这条影调会把画面往哪个方向推"。换成装饰色就只剩装饰价值了。
 * 尺寸从 14×16 缩到 10×14 是为了让胶囊整体高度与文字行更贴合。
 */
@Composable
private fun LutSwatch(profile: com.galleryai.composition.engine.lut.LutProfile) {
    Column(
        modifier = Modifier
            .size(width = 10.dp, height = 14.dp)
            .clip(RoundedCornerShape(2.dp)),
    ) {
        repeat(3) { i ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(com.galleryai.composition.ui.lut.lutProbeColor(profile, i)),
            )
        }
    }
}

/**
 * P1-3:带色调条的影调词条(裁剪页 chips;与查看器面板同源的取色)。
 */
@Composable
fun LutToneChip(
    profile: com.galleryai.composition.engine.lut.LutProfile,
    selected: Boolean,
    onClick: () -> Unit,
) {
    TonePill(
        text = profile.displayName,
        selected = selected,
        onClick = onClick,
        swatch = { LutSwatch(profile) },
    )
}

/**
 * P1-3:全部影调自选对话框(miuix OverlayDialog;池来自影调库统一管理状态)。
 */
@Composable
private fun AllLutsDialog(
    pool: List<com.galleryai.composition.engine.lut.LutProfile>,
    selectedId: String?,
    onSelect: (com.galleryai.composition.engine.lut.LutProfile) -> Unit,
    onDismiss: () -> Unit,
) {
    top.yukonga.miuix.kmp.overlay.OverlayDialog(
        show = true,
        title = "全部影调",
        onDismissRequest = onDismiss,
        renderInRootScaffold = false,
    ) {
        androidx.compose.foundation.lazy.LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 380.dp),
        ) {
            items(pool.size) { i ->
                val p = pool[i]
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onSelect(p)
                            onDismiss()
                        }
                        .padding(vertical = 10.dp, horizontal = 4.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .size(width = 30.dp, height = 34.dp)
                            .clip(RoundedCornerShape(5.dp)),
                    ) {
                        repeat(4) { k ->
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .background(com.galleryai.composition.ui.lut.lutProbeColor(p, k)),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            p.displayName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (selectedId == p.id) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            p.intent,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    if (selectedId == p.id) {
                        Text("✓", color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}
