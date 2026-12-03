package com.galleryai.composition.ui.analyze

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil.compose.rememberAsyncImagePainter
import com.galleryai.composition.api.CompositionIntent
import com.galleryai.composition.api.ProposalSource
import com.galleryai.composition.model.CompositionScore
import com.galleryai.composition.model.CropSuggestion
import com.galleryai.composition.ui.theme.ScoreGreen
import com.galleryai.composition.ui.theme.ScoreRed
import com.galleryai.composition.ui.theme.ScoreYellow
import com.galleryai.composition.util.ImageUtils
import com.galleryai.composition.viewmodel.AnalyzeState
import com.galleryai.composition.viewmodel.AnalyzeViewModel
// miuix 组件: HyperOS 观感。alias import 避免与 material3 通配 import 冲突
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.SmallTopAppBar as MiuixTopAppBar
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
    // AI 评议详情页:分析页内全屏覆盖(不走路由),系统返回键优先关详情
    var showVisionDetail by remember { mutableStateOf(false) }
    var showOriginalDetails by rememberSaveable(imageUri.toString()) { mutableStateOf(false) }
    val resultsScroll = rememberScrollState()
    val successState = viewModel.state as? AnalyzeState.Success
    androidx.activity.compose.BackHandler(enabled = showVisionDetail) { showVisionDetail = false }
    // 必须放在详情页 early-return 之前:否则开合详情页会把本 Effect 移出/移回
    // 组合,触发 LaunchedEffect 重跑 → 同一张照片整个分析 + AI 评议重来一遍
    LaunchedEffect(imageUri) {
        val meta = withContext(Dispatchers.IO) { ImageUtils.readSourceMeta(context, imageUri) }
        // A3 入口降采样:分析链路最大消费 1024(评分源)/512(旋转)/768(AI 评议),
        // 真实传感器像素与 RAW 状态通过 sourceMeta 传给动态像素余量门控。
        bitmap = ImageUtils.loadBitmap(context, imageUri, 1536)
        bitmap?.let {
            viewModel.analyze(it, imageUri, meta)
            // VM 已持引用:UI 立刻放手,分析全程少占一份 1536px 位图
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
        topBar = {
            // miuix SmallTopAppBar: HyperOS 式顶栏(自带状态栏 insets,主题色随 MiuixTheme 桥接)
            MiuixTopAppBar(
                title = "构图分析",
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        }
    ) { padding ->
        when (val state = viewModel.state) {
            is AnalyzeState.Loading -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(16.dp))
                        Text("正在分析构图...")
                    }
                }
            }

            is AnalyzeState.Error -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    Text("分析失败：${state.message}", color = ScoreRed)
                }
            }

            is AnalyzeState.Success -> {
                val result = state.result
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .verticalScroll(resultsScroll)
                ) {
                    Image(
                        painter = rememberAsyncImagePainter(imageUri),
                        contentDescription = "原图",
                        modifier = Modifier
                            .padding(horizontal = 16.dp)
                            .fillMaxWidth()
                            .heightIn(max = 210.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f)),
                        contentScale = ContentScale.Fit,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                            Text("原图 ${result.overallScore} 分", style = MaterialTheme.typography.titleMedium)
                            if (result.nimaAvailable) {
                                Text(
                                    "美学评分 ${String.format("%.1f", result.originalNimaScore)}/10",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        TextButton(onClick = onManualCrop) {
                            Icon(Icons.Default.Crop, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("手动裁剪")
                        }
                    }
                    Spacer(Modifier.height(16.dp))

                    // Suggestions section (v2.0 正交三槽位 + 弃权门控 + 云端 2x2 接触表按需复核)
                    val v2 = result.v2Result
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "推荐构图方案",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (v2 != null) {
                            Text(
                                if (v2.cloudEnhanced) "云端复核" else "本地引擎",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (v2.cloudEnhanced) Color(0xFFE08A3C) else MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        (if (v2.cloudEnhanced) Color(0xFFE08A3C) else MaterialTheme.colorScheme.primary)
                                            .copy(alpha = 0.12f)
                                    )
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))

                    // 弃权门控展示（仅拉直 / 保留原图 + 可展开备选抽屉）
                    val abstained = v2 != null && (v2.shouldKeepOriginal || v2.straightenOnlyDegrees != null)
                    var showAlternatives by remember(imageUri, abstained) { mutableStateOf(!abstained) }
                    if (v2 != null && abstained) {
                        val deg = v2.straightenOnlyDegrees
                        MiuixCard(
                            insideMargin = PaddingValues(0.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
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
                                            else "查看备选创意裁切 (${result.suggestions.size}) ›"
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
                                modifier = Modifier.padding(horizontal = 16.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else if (showAlternatives) {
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
                                    onClick = {
                                        onCropSelected(
                                            suggestion.cropRect.left,
                                            suggestion.cropRect.top,
                                            suggestion.cropRect.right,
                                            suggestion.cropRect.bottom,
                                            result.subjectCenter.first,
                                            result.subjectCenter.second,
                                            suggestion.rotationDegrees,   // M5:带角度的推荐方案
                                            suggestion.suggestedLutId,
                                        )
                                    }
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    // 按需/自动 2x2 接触表复核条
                    if (state.cloudReviewing) {
                        MiuixCard(
                            insideMargin = PaddingValues(0.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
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
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                        ) {
                            Text("✨ 云端大师复核（2x2 对比优选）")
                        }
                    }

                    v2?.cloudSummary?.takeIf { it.isNotBlank() }?.let { summary ->
                        MiuixCard(
                            insideMargin = PaddingValues(0.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Column(Modifier.padding(12.dp)) {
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
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                        )
                    }

                    // LUT 色彩通道(lut-stable 移植):影调建议。本版为只读展示,
                    // 点击应用与强度调节属 S6/S7(裁剪页/结果页)范围。
                    if (result.lutRecommendations.isNotEmpty()) {
                        Text(
                            "影调建议",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        // AI 氛围条(与影调面板同一视觉语言):AI 影调建议到达后显示
                        state.aiLutMood?.let { mood ->
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            ) {
                                com.galleryai.composition.ui.lut.AiSparkIcon(size = 12.dp)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "AI 视角 $mood",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        result.lutRecommendations.forEachIndexed { index, rec ->
                            val aiWhy = state.aiLutWhy[rec.profile.id]
                            MiuixCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        // 来源图标:AI 星芒(命中)/ 本地光圈(引擎推荐)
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
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        // AI 理由优先(它是这张照片专属的),无则回落引擎文案
                                        aiWhy ?: rec.reason,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = if (showOriginalDetails) "收起原图分析详情" else "展开原图分析详情",
                                ) { showOriginalDetails = !showOriginalDetails }
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 2.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "原图分析详情",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Icon(
                                if (showOriginalDetails) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (showOriginalDetails) {
                        if (!result.nimaAvailable) {
                            Text(
                                "美学模型不可用，方案按构图分排序",
                                modifier = Modifier.padding(horizontal = 16.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        result.critique?.let { critique ->
                            Spacer(modifier = Modifier.height(10.dp))
                            CritiqueCard(critique = critique)
                        }

                        // 云端深度点评、生成进度与失败状态随原图详情显示。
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
                                // 零输出影响优化 B:SSE 流式草稿——增量原文实时预览
                                // (最终渲染仍以解析后的 VisionEnhancement 为准,结果逐字一致)
                                state.enhancementPartial?.takeIf { it.isNotBlank() }?.let { partial ->
                                    Text(
                                        partial,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 8,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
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
                        // AI 评议失败不再"静默缺席":给出可读原因(稳定性 = 失败可见)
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

                    Spacer(modifier = Modifier.height(24.dp))
                }
            }

            is AnalyzeState.Idle -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    Text("选择照片以开始分析")
                }
            }
        }
    }
}

/**
 * AI 照片评议块(三栏):评议得分 / 最成立之处 / 最值得的调整。
 * 分析页只显示这三栏,点击任意处进入全屏详情页查看五维分项评议。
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
        // —— 三栏之一:评议得分 ——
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
                        // 模型没给分时显示"未评分",不伪装成 0 分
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
                    // 评语标签(耐人寻味/尚欠火候…)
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
                            .background(MaterialTheme.colorScheme.outlineVariant)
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

        // —— 三栏之二:最成立之处 ——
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

        // —— 三栏之三:最值得的调整 ——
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

/** 细进度条(评议总分/分项得分共用) */
@Composable
private fun ScoreBar(fraction: Float, accent: Color) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(MaterialTheme.colorScheme.outlineVariant)
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(accent)
        )
    }
}

/** AI 照片评议全屏详情页:三栏完整内容 + 五维分项评议 */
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
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        }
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
            // 复用三栏块(此处 onOpenDetail 为空操作)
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

            // —— 五维分项评议 ——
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
                .background(accent)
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
        label = "score"
    )

    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size.dp)) {
        Canvas(modifier = Modifier.size(size.dp)) {
            // Background arc
            drawArc(
                color = Color.LightGray.copy(alpha = 0.3f),
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round)
            )
            // Score arc
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = animatedProgress * 360f,
                useCenter = false,
                style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round)
            )
        }
        Text(
            text = textOverride ?: String.format("%.1f", score),
            fontWeight = FontWeight.Bold,
            fontSize = (size * 0.3).sp,
            color = color,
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
            .padding(horizontal = 32.dp)
    ) {
        val cx = size.width / 2
        val cy = size.height / 2
        val radius = minOf(cx, cy) * 0.7f
        val n = labels.size

        // Draw grid circles
        for (i in 1..4) {
            val r = radius * i / 4
            drawCircle(Color.LightGray.copy(alpha = 0.3f), r, Offset(cx, cy), style = Stroke(1.dp.toPx()))
        }

        // Draw grid lines
        for (i in 0 until n) {
            val angle = Math.toRadians((360.0 / n * i - 90)).toFloat()
            drawLine(
                Color.LightGray.copy(alpha = 0.3f),
                Offset(cx, cy),
                Offset(cx + radius * kotlin.math.cos(angle), cy + radius * kotlin.math.sin(angle)),
                strokeWidth = 1.dp.toPx()
            )
        }

        // Draw data polygon
        val points = values.mapIndexed { i, v ->
            val angle = Math.toRadians((360.0 / n * i - 90)).toFloat()
            Offset(
                cx + radius * v * kotlin.math.cos(angle),
                cy + radius * v * kotlin.math.sin(angle)
            )
        }
        for (i in points.indices) {
            drawLine(
                primaryColor.copy(alpha = 0.6f),
                points[i],
                points[(i + 1) % points.size],
                strokeWidth = 2.dp.toPx()
            )
        }

        // Draw data points
        for (p in points) {
            drawCircle(primaryColor, 4.dp.toPx(), p)
        }

        // Draw labels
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
    onClick: () -> Unit,
) {
    // miuix Card 带 onClick 重载: HyperOS 式 Sink 按压下沉反馈,替代 material 涟漪
    MiuixCard(
        modifier = Modifier.width(200.dp),
        onClick = onClick,
        pressFeedbackType = PressFeedbackType.Sink,
    ) {
        Column {
            // 缩略图在后台线程从小尺寸预览图生成,主线程零位图拷贝;
            // 固定预览高度，保留不同裁幅的完整画面，加载前后卡片位置一致。
            // M5:带旋转的方案先做"旋转+铺满"等效图再裁,与裁剪页所见即所得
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
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(144.dp)
                    .background(Color(0xFF181818)),
                contentAlignment = Alignment.Center,
            ) {
                croppedBitmap?.let {
                    Image(
                        bitmap = it.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                }
            }

            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        suggestion.intent?.displayName ?: "方案 $index",
                        modifier = Modifier.weight(1f).padding(end = 4.dp),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val delta = suggestion.overallScore - originalOverall
                    Text(
                        "${suggestion.overallScore} 分",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (delta != 0) Text(
                        "%+d".format(delta),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (delta > 0) ScoreGreen else ScoreRed,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        if (suggestion.nimaAvailable)
                            "${suggestion.aspectLabel} · NIMA ${String.format("%.1f", suggestion.nimaScore)}"
                        else
                            "${suggestion.aspectLabel} · 构图分",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (suggestion.proposalSource != ProposalSource.LOCAL_ENGINE) {
                        Text(
                            suggestion.proposalSource.displayName,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFE08A3C),
                        )
                    }
                }
                // M5:旋转方案显式标注角度(与小米相册"旋转 X°"一致)
                if (kotlin.math.abs(suggestion.rotationDegrees) >= 0.05f) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        "旋转 ${String.format("%+d", suggestion.rotationDegrees.roundToInt())}°",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (suggestion.advice.isNotEmpty()) {
                    val synergy = suggestion.advice.firstOrNull { it.startsWith("协同影调") }
                    val bullets = suggestion.advice.filterNot { it.startsWith("协同影调") }.take(3)
                    Spacer(modifier = Modifier.height(6.dp))
                    bullets.forEach { line ->
                        Text(
                            "• $line",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 1.dp),
                        )
                    }
                    if (synergy != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "🎨 $synergy",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFE08A3C),
                        )
                    }
                }
            }
        }
    }
}
