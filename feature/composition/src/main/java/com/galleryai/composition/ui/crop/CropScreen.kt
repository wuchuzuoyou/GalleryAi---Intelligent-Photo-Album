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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.galleryai.composition.engine.RotationMath
import com.galleryai.composition.ui.icons.MiBack
import com.galleryai.composition.ui.icons.MiCheck
import com.galleryai.composition.ui.icons.MiGrid
import com.galleryai.composition.ui.icons.MiReplay
import com.galleryai.composition.ui.icons.MiReset
import com.galleryai.composition.ui.icons.MiRotate90
import com.galleryai.composition.ui.theme.ScoreGreen
import com.galleryai.composition.ui.theme.ScoreRed
import com.galleryai.composition.ui.theme.ScoreYellow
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

private val CropInkLight = Color(0xFF111827)
private val CropInkDark = Color(0xFFF4F4F5)
private val CropCanvasBg = Color(0xFF121215)
private val CropAmber = Color(0xFFFFB700)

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

private enum class DragMode { NONE, MOVE, TL, TR, BL, BR, TOP, BOTTOM, LEFT, RIGHT }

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
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val ink = if (isDark) CropInkDark else CropInkLight
    val onInk = if (isDark) CropInkLight else Color.White
    val sheetBg = if (isDark) Color(0xFF1A1A1E) else Color(0xFFF3F4F7)
    val pillBg = if (isDark) Color(0xFF27272C) else Color.White
    val pillBorder = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isDark) 0.12f else 0.08f)

    var fineAngle by remember { mutableFloatStateOf(0f) }
    var quarterTurns by remember { mutableIntStateOf(0) }
    val totalAngle = quarterTurns * 90f + fineAngle
    val displayAngle = run {
        var a = totalAngle % 360f
        if (a > 180f) a -= 360f
        if (a < -180f) a += 360f
        a
    }
    val motorTick = rememberMotorTick()

    LaunchedEffect(imageUri) {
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

    var showAllLuts by remember { mutableStateOf(false) }
    var showOriginalByPress by remember { mutableStateOf(false) }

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

    var showHeatmap by remember { mutableStateOf(false) }
    val heatmap = viewModel.heatmap

    LaunchedEffect(cropLeft, cropTop, cropRight, cropBottom, fineAngle, quarterTurns) {
        kotlinx.coroutines.delay(100)
        val total = quarterTurns * 90f + fineAngle
        viewModel.setRotation(total)
        viewModel.updateScore(cropLeft, cropTop, cropRight, cropBottom, subjectX, subjectY, total)
    }

    Scaffold(
        containerColor = if (isDark) Color(0xFF0E0E10) else Color(0xFFFAFAFC),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "裁剪编辑",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(MiBack, contentDescription = "返回")
                    }
                },
                actions = {
                    // 热力图开关改为清晰语义胶囊，不再与下方参考线混淆
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (showHeatmap) CropAmber.copy(alpha = 0.16f) else Color.Transparent)
                            .border(
                                width = 0.6.dp,
                                color = if (showHeatmap) CropAmber else pillBorder,
                                shape = CircleShape,
                            )
                            .clickable { showHeatmap = !showHeatmap }
                            .padding(horizontal = 9.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            MiGrid,
                            contentDescription = if (showHeatmap) "隐藏热力图" else "热力图",
                            tint = if (showHeatmap) Color(0xFFD97706) else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "热力图",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (showHeatmap) Color(0xFFD97706) else MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    IconButton(onClick = {
                        cropLeft = initialCrop[0]; cropTop = initialCrop[1]
                        cropRight = initialCrop[2]; cropBottom = initialCrop[3]
                    }) {
                        Icon(MiReset, contentDescription = "重置裁切框")
                    }

                    Box(
                        modifier = Modifier
                            .padding(start = 2.dp, end = 10.dp)
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(ink, CircleShape)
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
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = onInk,
                            )
                        } else {
                            Icon(
                                MiCheck,
                                contentDescription = "确认",
                                tint = onInk,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = if (isDark) Color(0xFF0E0E10) else Color(0xFFFAFAFC),
                ),
            )
        },
        bottomBar = {
            Surface(
                color = sheetBg,
                shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding(),
            ) {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    // 1) 工具操作栏：归零（角度）、旋转、比例、参考线
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ActionPill(
                            icon = MiReplay,
                            label = "归零",
                            emphasized = displayAngle != 0f,
                            ink = ink,
                            pillBg = pillBg,
                            borderColor = pillBorder,
                            onClick = {
                                motorTick()
                                quarterTurns = 0
                                fineAngle = 0f
                            },
                        )
                        ActionPill(
                            icon = MiRotate90,
                            label = "旋转",
                            value = if (displayAngle != 0f) {
                                "${String.format("%+.1f", displayAngle)}°"
                            } else {
                                "0.0°"
                            },
                            emphasized = displayAngle != 0f,
                            ink = ink,
                            pillBg = pillBg,
                            borderColor = pillBorder,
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
                            ink = ink,
                            pillBg = pillBg,
                            borderColor = pillBorder,
                            onSelect = { idx ->
                                val lock = AspectLock.entries[idx]
                                aspectLock = lock
                                selectedRec = -2
                                lock.ratio?.let { r ->
                                    val bmp = viewModel.bitmap
                                    val imgAspect =
                                        if (bmp != null) bmp.width.toFloat() / bmp.height else 1f
                                    val (nl, nt, nr, nb) = snapAspect(
                                        cropLeft, cropTop, cropRight, cropBottom, r, imgAspect,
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
                            ink = ink,
                            pillBg = pillBg,
                            borderColor = pillBorder,
                            onSelect = { idx -> guideType = GuideType.entries[idx] },
                        )
                    }

                    // 2) 推荐构图
                    val recs = viewModel.suggestionsFor(imageUri.toString())
                    if (recs.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        SectionLabel("推荐构图")
                        Spacer(modifier = Modifier.height(5.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RecChip(
                                title = "原图",
                                score = null,
                                selected = selectedRec == -1,
                                ink = ink,
                                onInk = onInk,
                                pillBg = pillBg,
                                borderColor = pillBorder,
                                onClick = {
                                    motorTick()
                                    selectedRec = -1
                                    aspectLock = AspectLock.FREE
                                    cropLeft = 0f; cropTop = 0f
                                    cropRight = 1f; cropBottom = 1f
                                },
                            )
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
                                    ink = ink,
                                    onInk = onInk,
                                    pillBg = pillBg,
                                    borderColor = pillBorder,
                                    onClick = {
                                        motorTick()
                                        selectedRec = i
                                        val q = round(s.rotationDegrees / 90f).toInt()
                                        quarterTurns = q
                                        fineAngle = (s.rotationDegrees - q * 90f).coerceIn(-30f, 30f)
                                        cropLeft = s.cropRect.left.coerceIn(0f, 0.9f)
                                        cropTop = s.cropRect.top.coerceIn(0f, 0.9f)
                                        cropRight = s.cropRect.right.coerceIn(cropLeft + 0.1f, 1f)
                                        cropBottom = s.cropRect.bottom.coerceIn(cropTop + 0.1f, 1f)
                                        aspectLock = AspectLock.entries
                                            .firstOrNull { it.label == s.aspectLabel } ?: AspectLock.FREE
                                    },
                                )
                            }
                        }
                    }

                    // 3) 影调 + 精细滑杆 + 按住对比
                    if (viewModel.allLutPool.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            SectionLabel("影调", modifier = Modifier.weight(1f))
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (showOriginalByPress) ink else pillBg)
                                    .border(0.6.dp, pillBorder, CircleShape)
                                    .pointerInput(Unit) {
                                        detectTapGestures(
                                            onPress = {
                                                showOriginalByPress = true
                                                try { awaitRelease() } finally { showOriginalByPress = false }
                                            },
                                        )
                                    }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = if (showOriginalByPress) "原貌中" else "按住对比",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (showOriginalByPress) onInk else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(5.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TonePill(
                                text = "关闭",
                                selected = viewModel.selectedLutId == null,
                                ink = ink,
                                onInk = onInk,
                                pillBg = pillBg,
                                borderColor = pillBorder,
                                onClick = { viewModel.selectLut(null) },
                            )
                            viewModel.lutRecommendations.forEach { rec ->
                                LutToneChip(
                                    profile = rec.profile,
                                    selected = viewModel.selectedLutId == rec.profile.id,
                                    onClick = { viewModel.selectLut(rec.profile, rec.strength) },
                                )
                            }
                            TonePill(
                                text = "全部影调 ⌃",
                                selected = false,
                                ink = ink,
                                onInk = onInk,
                                pillBg = pillBg,
                                borderColor = pillBorder,
                                onClick = { showAllLuts = true },
                            )
                        }

                        if (viewModel.selectedLutId != null) {
                            val maxStr = viewModel.selectedProfile?.maxStrength ?: 1f
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "强度",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.width(10.dp))
                                CropPrecisionSlider(
                                    value = viewModel.lutStrength,
                                    valueRange = 0f..maxStr,
                                    accentColor = ink,
                                    trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
                                    onValueChange = { viewModel.updateLutStrength(it) },
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = "${((viewModel.lutStrength / maxStr.coerceAtLeast(1e-4f)) * 100f).roundToInt()}%",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                )
                            }
                        }

                        if (showAllLuts) {
                            val recommendedIds = remember(viewModel.lutRecommendations) {
                                viewModel.lutRecommendations.map { it.profile.id }.toSet()
                            }
                            com.galleryai.composition.ui.lut.LutAllStylesSheet(
                                pool = viewModel.allLutPool,
                                selectedId = viewModel.selectedLutId,
                                recommendedIds = recommendedIds,
                                strengthFor = { p ->
                                    viewModel.lutRecommendations.firstOrNull { it.profile.id == p.id }?.strength
                                        ?: p.defaultStrength
                                },
                                loadThumbnail = viewModel::loadLutThumbnail,
                                onSelect = { p, s -> viewModel.selectLut(p, s) },
                                onDismiss = { showAllLuts = false },
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // 实时评分条固定悬于画布上方，彻底告别遮挡照片上部主体的旧半透浮条
            LiveScoreStrip(
                ready = viewModel.scoreReady && viewModel.currentScore.composite > 0f,
                overall = if (viewModel.scoreReady) viewModel.liveOverall() else 0,
                score = viewModel.currentScore,
                isDark = isDark,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .padding(top = 2.dp, bottom = 4.dp),
            )

            // 主画布区：深炭灰相框卡片
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
                    .background(CropCanvasBg, RoundedCornerShape(16.dp))
                    .clip(RoundedCornerShape(16.dp))
                    .onSizeChanged { containerSize = it },
                contentAlignment = Alignment.Center,
            ) {
                val bitmap = if (showOriginalByPress) {
                    viewModel.originalBase ?: viewModel.displayBitmap ?: viewModel.bitmap
                } else {
                    viewModel.displayBitmap ?: viewModel.bitmap
                }
                if (bitmap != null) {
                    val imageRect = remember(bitmap, containerSize) {
                        computeFitRect(bitmap, containerSize)
                    }
                    Box(modifier = Modifier.fillMaxSize()) {
                        val coverScale = remember(bitmap, fineAngle, quarterTurns) {
                            RotationMath.coverScale(
                                bitmap.width.toFloat(),
                                bitmap.height.toFloat(),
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
                                },
                        ) {
                            val w = size.width
                            val h = size.height
                            val cl = imageRect.left + cropLeft * imageRect.width
                            val ct = imageRect.top + cropTop * imageRect.height
                            val cr = imageRect.left + cropRight * imageRect.width
                            val cb = imageRect.top + cropBottom * imageRect.height

                            drawRect(Color.Black.copy(alpha = 0.56f), Offset(0f, 0f), Size(w, ct))
                            drawRect(Color.Black.copy(alpha = 0.56f), Offset(0f, cb), Size(w, h - cb))
                            drawRect(Color.Black.copy(alpha = 0.56f), Offset(0f, ct), Size(cl, cb - ct))
                            drawRect(Color.Black.copy(alpha = 0.56f), Offset(cr, ct), Size(w - cr, cb - ct))

                            drawRect(
                                Color.White.copy(alpha = 0.90f),
                                Offset(cl, ct),
                                Size(cr - cl, cb - ct),
                                style = Stroke(1.2.dp.toPx()),
                            )

                            val handleLen = 20.dp.toPx()
                            val sw = 3.dp.toPx()
                            val cap = StrokeCap.Round
                            drawLine(CropAmber, Offset(cl, ct), Offset(cl + handleLen, ct), sw, cap)
                            drawLine(CropAmber, Offset(cl, ct), Offset(cl, ct + handleLen), sw, cap)
                            drawLine(CropAmber, Offset(cr, ct), Offset(cr - handleLen, ct), sw, cap)
                            drawLine(CropAmber, Offset(cr, ct), Offset(cr, ct + handleLen), sw, cap)
                            drawLine(CropAmber, Offset(cl, cb), Offset(cl + handleLen, cb), sw, cap)
                            drawLine(CropAmber, Offset(cl, cb), Offset(cl, cb - handleLen), sw, cap)
                            drawLine(CropAmber, Offset(cr, cb), Offset(cr - handleLen, cb), sw, cap)
                            drawLine(CropAmber, Offset(cr, cb), Offset(cr, cb - handleLen), sw, cap)

                            val grip = 10.dp.toPx()
                            val midX = (cl + cr) / 2f
                            val midY = (ct + cb) / 2f
                            drawLine(Color.White.copy(alpha = 0.9f), Offset(midX - grip, ct), Offset(midX + grip, ct), sw, cap)
                            drawLine(Color.White.copy(alpha = 0.9f), Offset(midX - grip, cb), Offset(midX + grip, cb), sw, cap)
                            drawLine(Color.White.copy(alpha = 0.9f), Offset(cl, midY - grip), Offset(cl, midY + grip), sw, cap)
                            drawLine(Color.White.copy(alpha = 0.9f), Offset(cr, midY - grip), Offset(cr, midY + grip), sw, cap)

                            val cropW = cr - cl
                            val cropH = cb - ct
                            val effGuide =
                                if (totalAngle % 360f != 0f && guideType == GuideType.NONE) GuideType.THIRDS
                                else guideType

                            when (effGuide) {
                                GuideType.THIRDS -> {
                                    val lineColor = Color.White.copy(alpha = 0.36f)
                                    for (i in 1..2) {
                                        val x = cl + cropW * i / 3
                                        drawLine(lineColor, Offset(x, ct), Offset(x, cb), 0.9.dp.toPx())
                                        val y = ct + cropH * i / 3
                                        drawLine(lineColor, Offset(cl, y), Offset(cr, y), 0.9.dp.toPx())
                                    }
                                }

                                GuideType.GOLDEN -> {
                                    val lineColor = CropAmber.copy(alpha = 0.42f)
                                    for (p in listOf(0.382f, 0.618f)) {
                                        drawLine(lineColor, Offset(cl + cropW * p, ct), Offset(cl + cropW * p, cb), 0.9.dp.toPx())
                                        drawLine(lineColor, Offset(cl, ct + cropH * p), Offset(cr, ct + cropH * p), 0.9.dp.toPx())
                                    }
                                }

                                GuideType.DIAGONAL -> {
                                    val lineColor = Color.White.copy(alpha = 0.30f)
                                    drawLine(lineColor, Offset(cl, ct), Offset(cr, cb), 0.9.dp.toPx())
                                    drawLine(lineColor, Offset(cr, ct), Offset(cl, cb), 0.9.dp.toPx())
                                }

                                GuideType.SPIRAL -> {
                                    val spiralColor = CropAmber.copy(alpha = 0.42f)
                                    val cx = cl + cropW * 0.618f
                                    val cy = ct + cropH * 0.618f
                                    val spiralPath = Path().apply {
                                        moveTo(cr, cy)
                                        arcTo(Rect(cx, cy - cropH * 0.382f, cr, cy + cropH * 0.618f), 0f, -90f, false)
                                        arcTo(Rect(cx - cropW * 0.382f, cy, cx + cropW * 0.618f, cy + cropH * 0.618f), -90f, -90f, false)
                                    }
                                    drawPath(spiralPath, spiralColor, style = Stroke(1.3.dp.toPx()))
                                }

                                GuideType.NONE -> {}
                            }
                        }
                    }
                } else {
                    CircularProgressIndicator(color = Color.White)
                }

                if (showOriginalByPress) {
                    Text(
                        text = "原貌对比中",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 10.dp)
                            .background(Color.Black.copy(alpha = 0.62f), CircleShape)
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }

            // 水平微调刻度尺
            StraightenSlider(
                angle = fineAngle,
                onAngleChange = { newA ->
                    if (floor(newA) != floor(fineAngle)) motorTick()
                    fineAngle = newA
                },
                onAngleFinished = { fineAngle = round(fineAngle) },
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun LiveScoreStrip(
    ready: Boolean,
    overall: Int,
    score: com.galleryai.composition.model.CompositionScore,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val bg = if (isDark) Color(0xFF1A1A1E) else Color(0xFFF1F2F6)
    val border = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isDark) 0.10f else 0.06f)
    val scoreColor = when {
        overall >= 70 -> ScoreGreen
        overall >= 50 -> ScoreYellow
        else -> ScoreRed
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .height(32.dp)
            .clip(CircleShape)
            .background(bg)
            .border(0.6.dp, border, CircleShape)
            .padding(horizontal = 14.dp),
    ) {
        if (!ready) {
            Text(
                text = "构图实时评分就绪中…",
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(scoreColor, CircleShape),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "综合 $overall",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier
                    .width(1.dp)
                    .height(11.dp)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)),
            )
            listOf(
                "三分" to maxOf(score.ruleOfThirds, score.goldenRatio),
                "平衡" to score.visualBalance,
                "色彩" to score.colorHarmony,
                "技术" to score.technicalQuality,
            ).forEach { (name, v) ->
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "$name ${(v * 100).roundToInt()}",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }
    }
}

@Composable
private fun CropPrecisionSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    accentColor: Color,
    trackColor: Color,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-5f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    fun dispatchX(x: Float) {
        val f = (x / widthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
        onValueChange(valueRange.start + f * span)
    }

    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .height(28.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(valueRange) {
                detectTapGestures { offset -> dispatchX(offset.x) }
            }
            .pointerInput(valueRange) {
                detectHorizontalDragGestures(
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        dispatchX(change.position.x)
                    },
                )
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(CircleShape)
                .background(trackColor),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .background(accentColor, CircleShape),
            )
        }
        val density = LocalDensity.current
        val thumbSize = 18.dp
        val maxOffsetPx = (widthPx - with(density) { thumbSize.toPx() }).coerceAtLeast(0f)
        Box(
            modifier = Modifier
                .offset { IntOffset((fraction * maxOffsetPx).roundToInt(), 0) }
                .size(thumbSize)
                .shadow(3.dp, CircleShape)
                .clip(CircleShape)
                .background(Color.White)
                .border(0.6.dp, Color.Black.copy(alpha = 0.14f), CircleShape),
        )
    }
}

@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

@Composable
private fun RecChip(
    title: String,
    score: Int?,
    selected: Boolean,
    ink: Color,
    onInk: Color,
    pillBg: Color,
    borderColor: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) ink else pillBg)
            .then(if (!selected) Modifier.border(0.6.dp, borderColor, RoundedCornerShape(10.dp)) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = if (selected) onInk else MaterialTheme.colorScheme.onSurface,
        )
        if (score != null) {
            Spacer(Modifier.width(5.dp))
            Text(
                text = "$score",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = "tnum"),
                color = if (selected) onInk.copy(alpha = 0.80f) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ActionPill(
    icon: ImageVector,
    label: String,
    value: String? = null,
    emphasized: Boolean = false,
    ink: Color,
    pillBg: Color,
    borderColor: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(CircleShape)
            .background(pillBg)
            .border(0.6.dp, if (emphasized) ink.copy(alpha = 0.45f) else borderColor, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = if (emphasized) ink else MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (value != null) {
            Spacer(Modifier.width(5.dp))
            Text(
                text = value,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                style = TextStyle(fontFeatureSettings = "tnum"),
                color = if (emphasized) ink else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun OptionMenu(
    label: String,
    value: String,
    options: List<String>,
    selectedIndex: Int,
    ink: Color,
    pillBg: Color,
    borderColor: Color,
    onSelect: (Int) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(CircleShape)
                .background(pillBg)
                .border(0.6.dp, borderColor, CircleShape)
                .clickable { open = true }
                .padding(start = 11.dp, end = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = value,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.width(3.dp))
            Text(
                text = "⌄",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEachIndexed { i, option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            option,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (i == selectedIndex) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (i == selectedIndex) ink else MaterialTheme.colorScheme.onSurface,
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
        modifier = Modifier.padding(vertical = 2.dp),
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
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

private fun computeFitRect(bitmap: Bitmap, container: IntSize): Rect {
    val cw = container.width.toFloat().coerceAtLeast(1f)
    val ch = container.height.toFloat().coerceAtLeast(1f)
    val scale = min(cw / bitmap.width, ch / bitmap.height)
    val dw = bitmap.width * scale
    val dh = bitmap.height * scale
    return Rect((cw - dw) / 2f, (ch - dh) / 2f, (cw + dw) / 2f, (ch + dh) / 2f)
}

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

private const val STRAIGHTEN_MAX = 30f

@Composable
private fun StraightenSlider(
    angle: Float,
    onAngleChange: (Float) -> Unit,
    onAngleFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val pxPerDegree = with(density) { 10.dp.toPx() }
    val tickBase = MaterialTheme.colorScheme.onSurface
    val currentAngle by rememberUpdatedState(angle)
    Column(modifier) {
        Box(
            modifier = Modifier.fillMaxWidth().height(20.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (angle != 0f) {
                Text(
                    String.format("%d°", round(angle).toInt()),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.72f), CircleShape)
                        .padding(horizontal = 10.dp, vertical = 2.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragEnd = { onAngleFinished() },
                        onDragCancel = { onAngleFinished() },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            onAngleChange(
                                (currentAngle + dragAmount / pxPerDegree).coerceIn(-STRAIGHTEN_MAX, STRAIGHTEN_MAX),
                            )
                        },
                    )
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val base = size.height
                val swMinor = 1.4.dp.toPx()
                val cap = StrokeCap.Round
                val halfVisible = ceil(cx / pxPerDegree).toInt() + 1
                for (d in -halfVisible..halfVisible) {
                    if (abs(d) > STRAIGHTEN_MAX) continue
                    val x = cx + (d - angle) * pxPerDegree
                    if (x < 0f || x > size.width) continue
                    val major = d % 5 == 0
                    val tickH = when {
                        d == 0 -> 20.dp.toPx()
                        d % 10 == 0 -> 17.dp.toPx()
                        d % 5 == 0 -> 11.dp.toPx()
                        else -> 7.dp.toPx()
                    }
                    val fade = (1f - (abs(d - angle) / (STRAIGHTEN_MAX * 2f)).coerceIn(0f, 1f) * 0.55f)
                    val tickColor = tickBase.copy(
                        alpha = if (major) (0.90f * fade).coerceAtLeast(0.35f)
                        else (0.50f * fade).coerceAtLeast(0.18f),
                    )
                    drawLine(
                        tickColor,
                        Offset(x, base - tickH),
                        Offset(x, base),
                        if (major) swMinor * 1.25f else swMinor,
                        cap,
                    )
                }
                drawLine(
                    CropAmber,
                    Offset(cx, base - 22.dp.toPx()),
                    Offset(cx, base - 2.dp.toPx()),
                    2.8.dp.toPx(),
                    cap,
                )
                val triH = 5.dp.toPx()
                val triW = 4.dp.toPx()
                val tri = Path().apply {
                    moveTo(cx, base - 22.dp.toPx() + triH * 0.4f)
                    lineTo(cx - triW, base - 22.dp.toPx() - triH)
                    lineTo(cx + triW, base - 22.dp.toPx() - triH)
                    close()
                }
                drawPath(tri, CropAmber)
            }
        }
    }
}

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
                }
            }
        }
    }
}

@Composable
private fun TonePill(
    text: String,
    selected: Boolean,
    ink: Color,
    onInk: Color,
    pillBg: Color,
    borderColor: Color,
    swatch: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .height(31.dp)
            .clip(CircleShape)
            .background(if (selected) ink else pillBg)
            .then(if (!selected) Modifier.border(0.6.dp, borderColor, CircleShape) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        swatch?.invoke()
        Text(
            text = text,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) onInk else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun LutSwatch(profile: com.galleryai.composition.engine.lut.LutProfile) {
    Column(
        modifier = Modifier
            .size(width = 10.dp, height = 14.dp)
            .clip(RoundedCornerShape(2.5.dp)),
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

@Composable
fun LutToneChip(
    profile: com.galleryai.composition.engine.lut.LutProfile,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val ink = if (isDark) CropInkDark else CropInkLight
    val onInk = if (isDark) CropInkLight else Color.White
    val pillBg = if (isDark) Color(0xFF27272C) else Color.White
    val border = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isDark) 0.12f else 0.08f)
    TonePill(
        text = profile.displayName,
        selected = selected,
        ink = ink,
        onInk = onInk,
        pillBg = pillBg,
        borderColor = border,
        swatch = { LutSwatch(profile) },
        onClick = onClick,
    )
}
