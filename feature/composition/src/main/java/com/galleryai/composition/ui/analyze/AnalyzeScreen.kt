package com.galleryai.composition.ui.analyze

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil.compose.rememberAsyncImagePainter
import com.galleryai.composition.api.ProposalSource
import com.galleryai.composition.engine.lut.LutProfile
import com.galleryai.composition.model.CropSuggestion
import com.galleryai.composition.ui.lut.lutProbeColor
import com.galleryai.composition.ui.theme.ScoreGreen
import com.galleryai.composition.ui.theme.ScoreRed
import com.galleryai.composition.ui.theme.ScoreYellow
import com.galleryai.composition.util.ImageUtils
import com.galleryai.composition.viewmodel.AnalyzeState
import com.galleryai.composition.viewmodel.AnalyzeViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.SmallTopAppBar as MiuixTopAppBar
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnalyzeScreen(
    imageUri: Uri,
    onNavigateBack: () -> Unit,
    onCropSelected: (left: Float, top: Float, right: Float, bottom: Float, subjectX: Float, subjectY: Float, rotation: Float, suggestedLutId: String?) -> Unit,
    onManualCrop: () -> Unit,
    viewModel: AnalyzeViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var showVisionDetail by remember { mutableStateOf(false) }
    var showOriginalDetails by rememberSaveable(imageUri.toString()) { mutableStateOf(false) }
    val resultsScroll = rememberScrollState()
    val successState = viewModel.state as? AnalyzeState.Success
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    androidx.activity.compose.BackHandler(enabled = showVisionDetail) { showVisionDetail = false }

    LaunchedEffect(imageUri) {
        val meta = withContext(Dispatchers.IO) { ImageUtils.readSourceMeta(context, imageUri) }
        bitmap = ImageUtils.loadBitmap(context, imageUri, 1536)
        bitmap?.let {
            viewModel.analyze(it, imageUri, meta)
            bitmap = null
        }
    }

    if (showVisionDetail && successState?.enhancement != null) {
        VisionDetailScreen(
            enhancement = successState.enhancement!!,
            onBack = { showVisionDetail = false },
        )
        return
    }

    Scaffold(
        containerColor = if (isDark) Color(0xFF0E0E10) else Color(0xFFF5F6F8),
        topBar = {
            MiuixTopAppBar(
                title = "构图分析",
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        when (val state = viewModel.state) {
            is AnalyzeState.Loading -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            "正在分析构图与影调…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            is AnalyzeState.Error -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("分析失败：${state.message}", color = ScoreRed)
                }
            }

            is AnalyzeState.Success -> {
                val result = state.result
                val cardBg = if (isDark) Color(0xFF1A1A1E) else Color.White
                val matBg = if (isDark) Color(0xFF111113) else Color(0xFFEDEFF3)
                val borderCol = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isDark) 0.10f else 0.06f)

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .verticalScroll(resultsScroll),
                ) {
                    // 1) 原图画框 + 评分仪表卡（自适应竖图左右分栏 / 横图全宽贴边，消除大面积灰边留白）
                    val previewRatio = remember(state.preview) {
                        (state.preview.width.toFloat() / state.preview.height.coerceAtLeast(1))
                            .coerceIn(0.45f, 2.2f)
                    }
                    val isPortraitSource = previewRatio < 1.05f
                    val ctaBg = if (isDark) Color.White else Color(0xFF111827)
                    val ctaFg = if (isDark) Color(0xFF111827) else Color.White

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(cardBg)
                            .border(0.6.dp, borderCol, RoundedCornerShape(20.dp))
                            .padding(10.dp),
                    ) {
                        if (isPortraitSource) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(128.dp)
                                        .aspectRatio(previewRatio.coerceIn(0.65f, 1.0f))
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(matBg),
                                ) {
                                    Image(
                                        painter = rememberAsyncImagePainter(imageUri),
                                        contentDescription = "原图",
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop,
                                    )
                                    Text(
                                        text = "原图",
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(8.dp)
                                            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                                            .padding(horizontal = 7.dp, vertical = 2.5.dp),
                                    )
                                }
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        ScoreRing(
                                            score = (result.overallScore / 10f).coerceIn(0f, 10f),
                                            size = 46f,
                                            textOverride = "${result.overallScore}",
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "原图综合评分",
                                                fontSize = 15.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            if (result.nimaAvailable) {
                                                Text(
                                                    text = "美学 NIMA ${String.format("%.1f", result.originalNimaScore)} / 10",
                                                    fontSize = 12.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                                )
                                            }
                                        }
                                    }
                                    result.critique?.verdict?.takeIf { it.isNotBlank() }?.let { verdict ->
                                        Text(
                                            text = verdict,
                                            fontSize = 12.sp,
                                            lineHeight = 16.5.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(CircleShape)
                                            .background(ctaBg)
                                            .clickable(onClick = onManualCrop)
                                            .padding(horizontal = 14.dp, vertical = 9.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Crop,
                                            contentDescription = null,
                                            tint = ctaFg,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "手动裁剪",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = ctaFg,
                                        )
                                    }
                                }
                            }
                        } else {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(previewRatio.coerceIn(1.22f, 2.0f))
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(matBg),
                            ) {
                                Image(
                                    painter = rememberAsyncImagePainter(imageUri),
                                    contentDescription = "原图",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                )
                                Text(
                                    text = "原图",
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(10.dp)
                                        .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }

                            Spacer(Modifier.height(10.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            ) {
                                ScoreRing(
                                    score = (result.overallScore / 10f).coerceIn(0f, 10f),
                                    size = 46f,
                                    textOverride = "${result.overallScore}",
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "原图综合评分",
                                        fontSize = 15.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    if (result.nimaAvailable) {
                                        Text(
                                            text = "美学 NIMA ${String.format("%.1f", result.originalNimaScore)} / 10",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            style = TextStyle(fontFeatureSettings = "tnum"),
                                        )
                                    }
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(ctaBg)
                                        .clickable(onClick = onManualCrop)
                                        .padding(horizontal = 14.dp, vertical = 9.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Crop,
                                        contentDescription = null,
                                        tint = ctaFg,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "手动裁剪",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = ctaFg,
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // 2) 推荐构图方案头
                    val v2 = result.v2Result
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "推荐构图方案",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (v2 != null) {
                            val badgeAccent = if (v2.cloudEnhanced) Color(0xFFE08A3C) else MaterialTheme.colorScheme.primary
                            Text(
                                text = if (v2.cloudEnhanced) "云端复核" else "本地引擎",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = badgeAccent,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(badgeAccent.copy(alpha = 0.12f))
                                    .padding(horizontal = 9.dp, vertical = 3.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    // 弃权门控展示
                    val abstained = v2 != null && (v2.shouldKeepOriginal || v2.straightenOnlyDegrees != null)
                    var showAlternatives by remember(imageUri, abstained) { mutableStateOf(!abstained) }
                    if (v2 != null && abstained) {
                        val deg = v2.straightenOnlyDegrees
                        MiuixCard(
                            insideMargin = PaddingValues(0.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Text(
                                    if (deg != null) {
                                        "原构图已很稳健，建议仅校正水平 ${String.format("%+.1f°", deg)}"
                                    } else {
                                        "原图构图已足够出色，无需裁切"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = ScoreGreen,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    if (deg != null) {
                                        "检测到轻微倾斜但裁切增益有限，直接拉直地平线即可获得最佳观感。"
                                    } else {
                                        "强行裁切无法带来显著构图提升，已为你触发弃权保护。"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (deg != null) {
                                    Spacer(Modifier.height(8.dp))
                                    OutlinedButton(
                                        onClick = {
                                            onCropSelected(
                                                0f, 0f, 1f, 1f,
                                                result.subjectCenter.first,
                                                result.subjectCenter.second,
                                                deg,
                                                null,
                                            )
                                        },
                                    ) {
                                        Text("应用水平拉直 (${String.format("%+.1f°", deg)})")
                                    }
                                }
                                if (result.suggestions.isNotEmpty()) {
                                    TextButton(onClick = { showAlternatives = !showAlternatives }) {
                                        Text(
                                            if (showAlternatives) "收起备选裁切方案"
                                            else "查看备选创意裁切 (${result.suggestions.size}) ›",
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (result.suggestions.isEmpty()) {
                        if (!abstained) {
                            Text(
                                "未找到更好的构图方案",
                                modifier = Modifier.padding(horizontal = 18.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else if (showAlternatives) {
                        val openSuggestion: (CropSuggestion) -> Unit = { suggestion ->
                            onCropSelected(
                                suggestion.cropRect.left,
                                suggestion.cropRect.top,
                                suggestion.cropRect.right,
                                suggestion.cropRect.bottom,
                                result.subjectCenter.first,
                                result.subjectCenter.second,
                                suggestion.rotationDegrees,
                                suggestion.suggestedLutId,
                            )
                        }
                        if (isPortraitSource) {
                            // 纵向照片：推荐方案改为纵向队列 + 左图右文，与顶部原图分栏卡片视觉一致
                            Column(
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp),
                            ) {
                                result.suggestions.forEachIndexed { index, suggestion ->
                                    SuggestionCard(
                                        index = index + 1,
                                        suggestion = suggestion,
                                        originalBitmap = state.preview,
                                        originalOverall = result.overallScore,
                                        horizontalSplit = true,
                                        onClick = { openSuggestion(suggestion) },
                                    )
                                }
                            }
                        } else {
                            // 横向照片维持横向对比滚动体验
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                itemsIndexed(result.suggestions) { index, suggestion ->
                                    SuggestionCard(
                                        index = index + 1,
                                        suggestion = suggestion,
                                        originalBitmap = state.preview,
                                        originalOverall = result.overallScore,
                                        horizontalSplit = false,
                                        onClick = { openSuggestion(suggestion) },
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    // 云端 2x2 接触表复核条
                    if (state.cloudReviewing) {
                        MiuixCard(
                            insideMargin = PaddingValues(0.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    "正在使用 2x2 接触表进行云端横向复核（已剥离 EXIF）…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else if (state.canTriggerCloudReview && result.suggestions.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { viewModel.reviewWithCloudContactSheet() },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                        ) {
                            Text("✦ 云端大师复核（2×2 对比优选）", fontWeight = FontWeight.Medium)
                        }
                    }

                    v2?.cloudSummary?.takeIf { it.isNotBlank() }?.let { summary ->
                        MiuixCard(
                            insideMargin = PaddingValues(0.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Text(
                                    "云端编辑对比结论",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color(0xFFE08A3C),
                                    fontWeight = FontWeight.Bold,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (v2.eliminatedReasons.isNotEmpty()) {
                                    Spacer(Modifier.height(6.dp))
                                    v2.eliminatedReasons.forEach { (id, why) ->
                                        Text(
                                            "• 淘汰方案 $id：$why",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    v2?.fallbackReason?.takeIf { it.isNotBlank() }?.let { fb ->
                        Text(
                            "⚠ $fb",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp),
                        )
                    }

                    // 3) 影调建议卡片（左侧带 3 段 LUT 色卡采样预览）
                    if (result.lutRecommendations.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp),
                        ) {
                            Text(
                                "影调建议",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            state.aiLutMood?.let { mood ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    com.galleryai.composition.ui.lut.AiSparkIcon(size = 12.dp)
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        mood,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        result.lutRecommendations.forEachIndexed { index, rec ->
                            val aiWhy = state.aiLutWhy[rec.profile.id]
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(cardBg)
                                    .border(0.6.dp, borderCol, RoundedCornerShape(16.dp))
                                    .padding(12.dp),
                            ) {
                                AnalyzeLutSwatch(profile = rec.profile)
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (aiWhy != null) {
                                            com.galleryai.composition.ui.lut.AiSparkIcon(size = 12.dp)
                                            Spacer(Modifier.width(5.dp))
                                        } else {
                                            com.galleryai.composition.ui.lut.LocalMatchIcon(
                                                size = 12.dp,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                            Spacer(Modifier.width(5.dp))
                                        }
                                        val cleanIntent = rec.profile.intent
                                            .removePrefix(rec.profile.displayName)
                                            .trimStart('，', '、', '·', ' ', ':')
                                            .ifBlank { rec.profile.intent }
                                        Text(
                                            "${index + 1}. ${rec.profile.displayName} · $cleanIntent",
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        aiWhy ?: rec.reason,
                                        fontSize = 12.5.sp,
                                        lineHeight = 17.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // 4) 原图分析详情折叠卡片
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(cardBg)
                            .border(0.6.dp, borderCol, RoundedCornerShape(16.dp)),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = if (showOriginalDetails) "收起原图分析详情" else "展开原图分析详情",
                                ) { showOriginalDetails = !showOriginalDetails }
                                .heightIn(min = 50.dp)
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "原图分析详情 & 八维雷达",
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                if (showOriginalDetails) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        AnimatedVisibility(visible = showOriginalDetails) {
                            Column(modifier = Modifier.padding(bottom = 14.dp)) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = borderCol,
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                                Spacer(Modifier.height(10.dp))
                                if (!result.nimaAvailable) {
                                    Text(
                                        "美学模型不可用，方案按构图分排序",
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                result.critique?.let { critique ->
                                    Spacer(modifier = Modifier.height(6.dp))
                                    CritiqueCard(critique = critique)
                                }

                                if (state.enhancing) {
                                    Spacer(modifier = Modifier.height(10.dp))
                                    MiuixCard(
                                        insideMargin = PaddingValues(0.dp),
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                strokeWidth = 2.dp,
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Text(
                                                "AI 深度点评生成中…",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        state.enhancementPartial?.takeIf { it.isNotBlank() }?.let { partial ->
                                            Text(
                                                partial,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 8,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier
                                                    .padding(horizontal = 14.dp)
                                                    .heightIn(max = 140.dp),
                                            )
                                        }
                                    }
                                }
                                state.enhancement?.let { ve ->
                                    Spacer(modifier = Modifier.height(10.dp))
                                    VisionReviewBlock(enhancement = ve, onOpenDetail = { showVisionDetail = true })
                                }
                                if (!state.enhancing && state.enhanceError != null) {
                                    Spacer(modifier = Modifier.height(10.dp))
                                    MiuixCard(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                    ) {
                                        Text(
                                            "⚠ ${state.enhanceError}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                CompositionRadar(values = result.calibratedAxes)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(28.dp))
                }
            }

            is AnalyzeState.Idle -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("选择照片以开始分析")
                }
            }
        }
    }
}

@Composable
private fun AnalyzeLutSwatch(profile: LutProfile) {
    Column(
        modifier = Modifier
            .size(width = 28.dp, height = 38.dp)
            .clip(RoundedCornerShape(6.dp))
            .border(0.5.dp, Color.Black.copy(alpha = 0.08f), RoundedCornerShape(6.dp)),
    ) {
        repeat(3) { i ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(lutProbeColor(profile, i)),
            )
        }
    }
}

/**
 * AI 照片评议块(三栏):评议得分 / 最成立之处 / 最值得的调整。
 */
@Composable
private fun VisionReviewBlock(
    enhancement: com.galleryai.composition.ai.VisionEnhancement,
    onOpenDetail: () -> Unit,
) {
    val accent = Color(0xFFE08A3C)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onOpenDetail),
    ) {
        MiuixCard(
            insideMargin = PaddingValues(0.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    "评议得分",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        enhancement.score?.toString() ?: "—",
                        style = MaterialTheme.typography.displayMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        if (enhancement.score != null) " /100" else "",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        enhancement.badge,
                        style = MaterialTheme.typography.labelMedium,
                        color = accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(accent.copy(alpha = 0.14f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                enhancement.score?.let { ScoreBar(it / 100f, accent) }
                if (enhancement.summary.isNotBlank()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        enhancement.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        if (enhancement.strength.isNotBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            MiuixCard(
                insideMargin = PaddingValues(0.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("✦", color = accent, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "最成立之处",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        enhancement.strength,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        if (enhancement.improvement.isNotBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            MiuixCard(
                insideMargin = PaddingValues(0.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("▶", color = Color(0xFF6FA090), fontSize = 12.sp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "最值得的调整",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF6FA090),
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        enhancement.improvement,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        Text(
            "查看五维分项评议 ›",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp, start = 4.dp),
        )
    }
}

@Composable
private fun ScoreBar(fraction: Float, accent: Color) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(MaterialTheme.colorScheme.outlineVariant),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(accent),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VisionDetailScreen(
    enhancement: com.galleryai.composition.ai.VisionEnhancement,
    onBack: () -> Unit,
) {
    val accent = Color(0xFFE08A3C)
    Scaffold(
        topBar = {
            MiuixTopAppBar(
                title = "AI 照片评议",
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(vertical = 10.dp),
        ) {
            Text(
                "作品评议 · ${enhancement.badge}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Spacer(modifier = Modifier.height(8.dp))
            VisionReviewBlock(enhancement = enhancement, onOpenDetail = {})
            if (enhancement.scene.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    "题材判定：${enhancement.scene}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }

            if (enhancement.dimensions.isNotEmpty()) {
                Spacer(modifier = Modifier.height(18.dp))
                Text(
                    "分项评议",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
                Text(
                    "五个维度各自独立打分与评议",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                )
                Spacer(modifier = Modifier.height(6.dp))
                enhancement.dimensions.forEachIndexed { idx, dim ->
                    MiuixCard(
                        insideMargin = PaddingValues(0.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 5.dp),
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "%02d".format(idx + 1),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    dim.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(modifier = Modifier.weight(1f))
                                Text(
                                    "${dim.score}",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = accent,
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            ScoreBar(dim.score / 100f, accent)
                            if (dim.comment.isNotBlank()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    dim.comment,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
fun CritiqueCard(critique: com.galleryai.composition.model.PhotoCritique) {
    MiuixCard(
        insideMargin = PaddingValues(0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                "原图点评",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                critique.verdict,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )

            critSection("成立之处", critique.strengths, ScoreGreen)
            critSection("失守之处", critique.weaknesses, ScoreRed)
            critSection("调整建议", critique.suggestions, ScoreYellow)
        }
    }
}

@Composable
private fun critSection(title: String, lines: List<String>, accent: Color) {
    if (lines.isEmpty()) return
    Spacer(modifier = Modifier.height(10.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(accent),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(title, style = MaterialTheme.typography.labelLarge, color = accent)
    }
    lines.forEach { line ->
        Text(
            "· $line",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(start = 14.dp, top = 2.dp),
        )
    }
}

@Composable
fun ScoreRing(score: Float, size: Float = 56f, textOverride: String? = null) {
    val color = when {
        score >= 7f -> ScoreGreen
        score >= 5f -> ScoreYellow
        else -> ScoreRed
    }
    val animatedProgress by animateFloatAsState(
        targetValue = score / 10f,
        label = "score",
    )

    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size.dp)) {
        Canvas(modifier = Modifier.size(size.dp)) {
            drawArc(
                color = Color.LightGray.copy(alpha = 0.28f),
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round),
            )
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = animatedProgress * 360f,
                useCenter = false,
                style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round),
            )
        }
        Text(
            text = textOverride ?: String.format("%.1f", score),
            fontWeight = FontWeight.Bold,
            fontSize = (size * 0.31).sp,
            color = color,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
fun CompositionRadar(values: List<Float>) {
    val labels = listOf(
        "三分法", "黄金比例", "视觉平衡", "主体隔离",
        "色彩和谐", "边界简洁", "技术质量", "水平对称",
    )
    val primaryColor = MaterialTheme.colorScheme.primary

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(200.dp)
            .padding(horizontal = 32.dp),
    ) {
        val cx = size.width / 2
        val cy = size.height / 2
        val radius = minOf(cx, cy) * 0.7f
        val n = labels.size

        for (i in 1..4) {
            val r = radius * i / 4
            drawCircle(Color.LightGray.copy(alpha = 0.3f), r, Offset(cx, cy), style = Stroke(1.dp.toPx()))
        }

        for (i in 0 until n) {
            val angle = Math.toRadians((360.0 / n * i - 90)).toFloat()
            drawLine(
                Color.LightGray.copy(alpha = 0.3f),
                Offset(cx, cy),
                Offset(cx + radius * kotlin.math.cos(angle), cy + radius * kotlin.math.sin(angle)),
                strokeWidth = 1.dp.toPx(),
            )
        }

        val points = values.mapIndexed { i, v ->
            val angle = Math.toRadians((360.0 / n * i - 90)).toFloat()
            Offset(
                cx + radius * v * kotlin.math.cos(angle),
                cy + radius * v * kotlin.math.sin(angle),
            )
        }
        for (i in points.indices) {
            drawLine(
                primaryColor.copy(alpha = 0.6f),
                points[i],
                points[(i + 1) % points.size],
                strokeWidth = 2.dp.toPx(),
            )
        }

        for (p in points) {
            drawCircle(primaryColor, 4.dp.toPx(), p)
        }

        drawContext.canvas.nativeCanvas.apply {
            val paint = android.graphics.Paint().apply {
                textSize = 24f; textAlign = android.graphics.Paint.Align.CENTER
                color = android.graphics.Color.GRAY; isAntiAlias = true
            }
            for (i in labels.indices) {
                val angle = Math.toRadians((360.0 / n * i - 90)).toFloat()
                val lx = cx + (radius + 20.dp.toPx()) * kotlin.math.cos(angle)
                val ly = cy + (radius + 20.dp.toPx()) * kotlin.math.sin(angle) + 8f
                drawText(labels[i], lx, ly, paint)
            }
        }
    }
}

@Composable
fun SuggestionCard(
    index: Int,
    suggestion: CropSuggestion,
    originalBitmap: Bitmap,
    originalOverall: Int,
    horizontalSplit: Boolean = false,
    onClick: () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val matBg = if (isDark) Color(0xFF111113) else Color(0xFFECEEF2)
    val cardBg = if (isDark) Color(0xFF1A1A1E) else Color.White
    val borderCol = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isDark) 0.10f else 0.06f)

    val croppedBitmap by produceState<Bitmap?>(null, suggestion, originalBitmap) {
        value = withContext(Dispatchers.Default) {
            val r = suggestion.cropRect
            if (kotlin.math.abs(suggestion.rotationDegrees) >= 0.05f) {
                val rotated = ImageUtils.rotateScaleFill(originalBitmap, suggestion.rotationDegrees)
                val out = ImageUtils.cropBitmap(rotated, r.left, r.top, r.right, r.bottom)
                if (rotated !== originalBitmap) rotated.recycle()
                out
            } else {
                ImageUtils.cropBitmap(originalBitmap, r.left, r.top, r.right, r.bottom)
            }
        }
    }

    MiuixCard(
        modifier = (if (horizontalSplit) Modifier.fillMaxWidth() else Modifier.width(248.dp))
            .border(0.6.dp, borderCol, RoundedCornerShape(18.dp)),
        onClick = onClick,
        pressFeedbackType = PressFeedbackType.Sink,
    ) {
        if (horizontalSplit) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(cardBg)
                    .padding(10.dp),
            ) {
                val cropRatio = croppedBitmap?.let {
                    (it.width.toFloat() / it.height.coerceAtLeast(1)).coerceIn(0.60f, 1.35f)
                } ?: 0.75f
                Box(
                    modifier = Modifier
                        .width(116.dp)
                        .aspectRatio(cropRatio)
                        .clip(RoundedCornerShape(12.dp))
                        .background(matBg),
                    contentAlignment = Alignment.Center,
                ) {
                    croppedBitmap?.let { bmp ->
                        val imgBitmap = remember(bmp) { bmp.asImageBitmap() }
                        Image(
                            bitmap = imgBitmap,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                    SuggestionOverlays(
                        aspectLabel = suggestion.aspectLabel,
                        delta = suggestion.overallScore - originalOverall,
                    )
                }
                SuggestionMetaColumn(
                    index = index,
                    suggestion = suggestion,
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            Column(modifier = Modifier.background(cardBg)) {
                // 氛围模糊兜底 + 按真实比例贴合铺排，彻底消除双层灰框错位与僵硬留白
                Box(
                    modifier = Modifier
                        .padding(start = 8.dp, end = 8.dp, top = 8.dp)
                        .fillMaxWidth()
                        .height(154.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(matBg),
                    contentAlignment = Alignment.Center,
                ) {
                    croppedBitmap?.let { bmp ->
                        val imgBitmap = remember(bmp) { bmp.asImageBitmap() }
                        val cropRatio = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1)).coerceIn(0.45f, 2.4f)
                        val containerRatio = 232f / 154f
                        Image(
                            bitmap = imgBitmap,
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxSize()
                                .blur(22.dp)
                                .alpha(if (isDark) 0.42f else 0.32f),
                            contentScale = ContentScale.Crop,
                        )
                        val innerMod = if (cropRatio >= containerRatio) {
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(cropRatio, matchHeightConstraintsFirst = false)
                        } else {
                            Modifier
                                .fillMaxHeight()
                                .padding(vertical = 6.dp)
                                .aspectRatio(cropRatio, matchHeightConstraintsFirst = true)
                        }
                        Image(
                            bitmap = imgBitmap,
                            contentDescription = null,
                            modifier = innerMod
                                .shadow(elevation = 6.dp, shape = RoundedCornerShape(7.dp))
                                .clip(RoundedCornerShape(7.dp)),
                            contentScale = ContentScale.Crop,
                        )
                    }
                    SuggestionOverlays(
                        aspectLabel = suggestion.aspectLabel,
                        delta = suggestion.overallScore - originalOverall,
                    )
                }

                SuggestionMetaColumn(
                    index = index,
                    suggestion = suggestion,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 128.dp)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun BoxScope.SuggestionOverlays(
    aspectLabel: String,
    delta: Int,
) {
    Text(
        text = aspectLabel,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        modifier = Modifier
            .align(Alignment.BottomStart)
            .padding(8.dp)
            .background(Color.Black.copy(alpha = 0.50f), CircleShape)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
    if (delta != 0) {
        val badgeColor = if (delta > 0) ScoreGreen else ScoreRed
        Text(
            text = "%+d".format(delta),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            style = TextStyle(fontFeatureSettings = "tnum"),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .background(badgeColor.copy(alpha = 0.90f), CircleShape)
                .padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun SuggestionMetaColumn(
    index: Int,
    suggestion: CropSuggestion,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = suggestion.intent?.displayName ?: "方案 $index",
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 6.dp),
            )
            Text(
                text = "${suggestion.overallScore} 分",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }

        Spacer(modifier = Modifier.height(3.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = if (suggestion.nimaAvailable) {
                    "美学 ${String.format("%.1f", suggestion.nimaScore)}"
                } else {
                    "构图分优先"
                },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
            if (suggestion.proposalSource != ProposalSource.LOCAL_ENGINE) {
                Text(
                    text = "· ${suggestion.proposalSource.displayName}",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFFE08A3C),
                )
            }
            if (kotlin.math.abs(suggestion.rotationDegrees) >= 0.05f) {
                Text(
                    text = "· 旋转 ${String.format("%+d", suggestion.rotationDegrees.roundToInt())}°",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        if (suggestion.advice.isNotEmpty()) {
            val synergy = suggestion.advice.firstOrNull { it.startsWith("协同影调") }
            val bullets = suggestion.advice.filterNot { it.startsWith("协同影调") }.take(3)
            Spacer(modifier = Modifier.height(7.dp))
            bullets.forEach { line ->
                Text(
                    text = "• $line",
                    fontSize = 12.sp,
                    lineHeight = 16.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(vertical = 1.dp),
                )
            }
            if (synergy != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = synergy,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFFD97706),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFFD97706).copy(alpha = 0.10f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}
