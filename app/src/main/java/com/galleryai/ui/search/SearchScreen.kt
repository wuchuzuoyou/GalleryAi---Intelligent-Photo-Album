package com.galleryai.ui.search

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.galleryai.data.MediaType
import com.galleryai.data.db.LabelCount
import com.galleryai.ui.components.AppleIconBadge
import com.galleryai.ui.components.AppleSegmentedControl
import com.galleryai.ui.components.EmptyState
import com.galleryai.ui.components.MediaThumbnail
import com.galleryai.ui.theme.AppleTheme
import com.galleryai.ui.theme.MotionSpec
import com.galleryai.ui.theme.PageInsets
import com.galleryai.ui.theme.Radius
import com.galleryai.viewmodel.SearchHit
import com.galleryai.viewmodel.SearchSection
import com.galleryai.viewmodel.SearchViewModel
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import java.time.LocalDate

/** 无结果时的建议关键词。 */
private val SEARCH_SUGGESTIONS = listOf("UltraRAW", "23mm", "美食", "日落", "截图", "近7天", "收藏")

/**
 * 搜索页（Apple Spotlight 风格重构版）：
 * - 统一大标题 + 高透 Spotlight 搜索胶囊 + 滚动结果毛玻璃顶部护栏；
 * - 引导态分层：2×2 快捷类型探索（RAW/视频/今年/上个月）+ 最近搜索 + 动态灵感 + 智能标签 + 双轨索引覆盖卡；
 * - 结果态复用全幅贴边极窄缝（1.5dp）照片墙，OCR 命中片段置顶展示，避免遮挡左下角 RAW/LEICA 角标。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    onOpenViewer: (uri: String, bucketId: Long) -> Unit,
    extraBottomPadding: Dp = 0.dp,
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val query = viewModel.query
    val sections = viewModel.sections
    val searching = viewModel.searching
    val topLabels by viewModel.topLabels.collectAsState()
    val labeling by viewModel.labelingStatus.collectAsState()
    val ocr by viewModel.ocrStatus.collectAsState()
    val recentSearches by viewModel.recentSearches.collectAsState()
    val guideWords by viewModel.guideWords.collectAsState()
    val focusManager = LocalFocusManager.current
    val horizontalInset = PageInsets.H + PageInsets.Cell
    val apple = AppleTheme.colors
    val resultsBackdrop = rememberLayerBackdrop()
    val gridState = rememberLazyGridState()
    val resultsScrolled by remember {
        derivedStateOf { gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 6 }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(apple.background)
            .statusBarsPadding(),
    ) {
        // 顶部标题 + 搜索栏区（滚动结果时自动叠出毛玻璃分隔底）
        val headerBgMod = if (query.isNotBlank() && resultsScrolled) {
            Modifier.drawBackdrop(
                backdrop = resultsBackdrop,
                shape = { RectangleShape },
                effects = { blur(18.dp.toPx()) },
                highlight = null,
                shadow = null,
                innerShadow = null,
                onDrawSurface = {
                    drawRect(apple.background.copy(alpha = 0.86f))
                },
            )
        } else {
            Modifier.background(apple.background)
        }

        Column(modifier = Modifier.fillMaxWidth().then(headerBgMod)) {
            Row(
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .padding(horizontal = horizontalInset),
            ) {
                Text(
                    text = "搜索",
                    fontSize = 33.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                    color = apple.label,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (viewModel.totalCount > 0) {
                    val ready = viewModel.indexedCount >= viewModel.totalCount
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .padding(bottom = 8.dp)
                            .background(
                                color = if (ready) apple.green.copy(alpha = 0.12f) else apple.fill,
                                shape = CircleShape,
                            )
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .background(
                                    color = if (ready) apple.green else apple.orange,
                                    shape = CircleShape,
                                ),
                        )
                        Text(
                            text = "${viewModel.indexedCount}/${viewModel.totalCount} 已识图",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (ready) apple.green else apple.secondaryLabel,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalInset)
                    .padding(top = 2.dp, bottom = 10.dp),
            ) {
                SpotlightSearchBar(
                    query = query,
                    onQueryChange = viewModel::onQueryChange,
                    onSearchSubmit = { focusManager.clearFocus() },
                    modifier = Modifier.weight(1f),
                )
                AnimatedVisibility(visible = query.isNotEmpty()) {
                    Text(
                        text = "取消",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = apple.blue,
                        modifier = Modifier
                            .padding(start = 10.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                viewModel.onQueryChange("")
                                focusManager.clearFocus()
                            }
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                    )
                }
            }

            if (query.isNotBlank() && viewModel.suggestions.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = horizontalInset)
                        .padding(bottom = 8.dp),
                ) {
                    viewModel.suggestions.forEach { sugg ->
                        TactileTagChip(
                            label = sugg,
                            onClick = { viewModel.onSuggestionClick(sugg) },
                        )
                    }
                }
            }

            if (labeling.running || ocr.running) {
                IndexingStatusBanner(
                    title = if (labeling.running) {
                        "正在后台识别画面 ${labeling.done}/${labeling.total}"
                    } else {
                        "正在后台识别文字 ${ocr.done}/${ocr.total}"
                    },
                    progress = if (labeling.running) {
                        if (labeling.total > 0) labeling.done.toFloat() / labeling.total else 0f
                    } else {
                        if (ocr.total > 0) ocr.done.toFloat() / ocr.total else 0f
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = horizontalInset)
                        .padding(bottom = 10.dp),
                )
            }
        }

        val viewMode = when {
            query.isBlank() -> "guide"
            searching && sections.isEmpty() -> "loading"
            sections.isEmpty() -> "empty"
            else -> "results"
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .layerBackdrop(resultsBackdrop),
        ) {
            AnimatedContent(
                targetState = viewMode,
                transitionSpec = {
                    fadeIn(MotionSpec.content()) togetherWith fadeOut(MotionSpec.quick())
                },
                label = "searchBody",
                modifier = Modifier.fillMaxSize(),
            ) { mode ->
                when (mode) {
                    "guide" -> GuideContent(
                        recentSearches = recentSearches,
                        guideWords = guideWords,
                        topLabels = topLabels,
                        indexedCount = viewModel.indexedCount,
                        totalCount = viewModel.totalCount,
                        ocrCount = viewModel.ocrCount,
                        exifCount = viewModel.exifCount,
                        isIndexing = labeling.running || ocr.running,
                        extraBottomPadding = extraBottomPadding,
                        horizontalInset = horizontalInset,
                        onQuery = viewModel::onQueryChange,
                        onDeleteHistory = viewModel::deleteHistory,
                        onClearHistory = viewModel::clearHistory,
                        onLabelChip = { chip ->
                            viewModel.onQueryChange(if (chip.labelZh.isNotBlank()) chip.labelZh else chip.label)
                        },
                        onTriggerImmediateIndex = viewModel::triggerImmediateIndex,
                    )

                    "loading" -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = apple.blue)
                    }

                    "empty" -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        val pendingHint = if (viewModel.indexedCount < viewModel.totalCount && viewModel.totalCount > 0) {
                            "后台仍在补充 AI 识图（${viewModel.indexedCount}/${viewModel.totalCount}），也可试试下面关键词或时间词"
                        } else {
                            "试试下方推荐词，或搜索图片中的文字、相册名与时间（如「去年 3月」）"
                        }
                        EmptyState(
                            title = "未找到匹配「$query」的结果",
                            subtitle = pendingHint,
                            action = {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(top = 14.dp, start = 24.dp, end = 24.dp),
                                ) {
                                    SEARCH_SUGGESTIONS.forEach { suggestion ->
                                        TactileTagChip(
                                            label = suggestion,
                                            onClick = { viewModel.onQueryChange(suggestion) },
                                        )
                                    }
                                }
                            },
                        )
                    }

                    else -> {
                        val filter = viewModel.resultFilter
                        val shown = remember(sections, filter) {
                            sections.map { sec ->
                                sec.copy(
                                    hits = if (filter == null) sec.hits
                                    else sec.hits.filter { it.item.mediaType == filter },
                                )
                            }.filter { it.hits.isNotEmpty() }
                        }
                        val all = sections.sumOf { it.hits.size }
                        val images = sections.sumOf { s -> s.hits.count { it.item.mediaType == MediaType.IMAGE } }
                        val videos = sections.sumOf { s -> s.hits.count { it.item.mediaType == MediaType.VIDEO } }

                        Column(Modifier.fillMaxSize()) {
                            val filterItems = remember(all, images, videos) {
                                listOf(
                                    null to "全部 $all",
                                    MediaType.IMAGE to "照片 $images",
                                    MediaType.VIDEO to "视频 $videos",
                                )
                            }
                            AppleSegmentedControl(
                                items = filterItems,
                                selected = filter,
                                onSelect = { viewModel.setFilter(it) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = horizontalInset, vertical = 6.dp),
                            )
                            SectionedGrid(
                                gridState = gridState,
                                sections = shown,
                                horizontalInset = horizontalInset,
                                extraBottomPadding = extraBottomPadding,
                                onOpenViewer = onOpenViewer,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpotlightSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val apple = AppleTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val borderColor by animateColorAsState(
        targetValue = if (focused) apple.blue.copy(alpha = 0.65f) else apple.separator.copy(alpha = 0.16f),
        animationSpec = MotionSpec.quick(),
        label = "searchPillBorder",
    )
    val bgColor by animateColorAsState(
        targetValue = if (focused) apple.secondaryGrouped else apple.fill,
        animationSpec = MotionSpec.quick(),
        label = "searchPillBg",
    )
    val pillShape = RoundedCornerShape(15.dp)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(44.dp)
            .then(
                if (focused) {
                    Modifier.dropShadow(
                        pillShape,
                        Shadow(radius = 8.dp, color = apple.blue, alpha = 0.10f),
                    )
                } else Modifier
            )
            .background(bgColor, pillShape)
            .border(width = if (focused) 1.dp else 0.5.dp, color = borderColor, shape = pillShape)
            .padding(horizontal = 13.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = null,
            tint = if (focused) apple.blue else apple.secondaryLabel,
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(9.dp))
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier.weight(1f),
        ) {
            if (query.isEmpty()) {
                Text(
                    text = "画面、文字、焦段/RAW、时间（如 去年 海边）",
                    color = apple.tertiaryLabel,
                    fontSize = 14.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                interactionSource = interaction,
                textStyle = TextStyle(
                    color = apple.label,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                ),
                cursorBrush = SolidColor(apple.blue),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearchSubmit() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        AnimatedVisibility(
            visible = query.isNotEmpty(),
            enter = fadeIn(MotionSpec.quick()) + scaleIn(initialScale = 0.75f, animationSpec = MotionSpec.quick()),
            exit = fadeOut(MotionSpec.quick()) + scaleOut(targetScale = 0.75f, animationSpec = MotionSpec.quick()),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(apple.tertiaryLabel, CircleShape)
                    .clickable { onQueryChange("") },
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "清空",
                    tint = Color.White,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}

@Composable
private fun IndexingStatusBanner(
    title: String,
    progress: Float,
    modifier: Modifier = Modifier,
) {
    val apple = AppleTheme.colors
    val shape = RoundedCornerShape(Radius.row)
    Column(
        modifier = modifier
            .background(apple.groupedBackground, shape)
            .border(0.6.dp, apple.separator.copy(alpha = 0.16f), shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(
            text = title,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = apple.secondaryLabel,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            color = apple.blue,
            trackColor = apple.fill,
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(CircleShape),
        )
    }
}

/** 分区结果网格：与图库首页/相册详情统一，0dp 左右贴边 + 1.5dp 极细白缝。 */
@Composable
private fun SectionedGrid(
    gridState: LazyGridState,
    sections: List<SearchSection>,
    horizontalInset: Dp,
    extraBottomPadding: Dp,
    onOpenViewer: (String, Long) -> Unit,
) {
    val apple = AppleTheme.colors
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(PageInsets.GridGap),
        verticalArrangement = Arrangement.spacedBy(PageInsets.GridGap),
        contentPadding = PaddingValues(
            start = PageInsets.GridEdge,
            end = PageInsets.GridEdge,
            top = 4.dp,
            bottom = 16.dp + extraBottomPadding,
        ),
    ) {
        sections.forEach { sec ->
            item(
                key = "header_${sec.id}",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = horizontalInset, end = horizontalInset, top = 14.dp, bottom = 6.dp),
                ) {
                    Text(
                        text = sec.title,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.2).sp,
                        color = apple.label,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${sec.hits.size} 项",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = apple.secondaryLabel,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
            }
            items(sec.hits, key = { "${sec.id}_${it.item.uri}" }) { hit ->
                HitCell(hit = hit, onOpenViewer = onOpenViewer)
            }
        }
    }
}

/** 单个命中：全幅零圆角缩略图 + 顶部不遮挡 RAW/LEICA 角标的 OCR 命中片段条。 */
@Composable
private fun HitCell(hit: SearchHit, onOpenViewer: (String, Long) -> Unit) {
    Box {
        MediaThumbnail(
            item = hit.item,
            cellPadding = 0.dp,
            cornerRadius = 0.dp,
            onClick = { onOpenViewer(hit.item.uri.toString(), -1L) },
        )
        hit.note?.takeIf { it.isNotBlank() }?.let { note ->
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.62f),
                            1f to Color.Transparent,
                        ),
                    )
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            ) {
                Text(
                    text = note,
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private data class QuickExploreSpec(
    val title: String,
    val subtitle: String,
    val query: String,
    val icon: ImageVector,
    val tint: Color,
)

/** 引导态：2×2 快捷类型探索 + 最近搜索 + 灵感推荐 + 高频 AI 标签 + 双轨索引覆盖仪表卡。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GuideContent(
    recentSearches: List<String>,
    guideWords: List<String>,
    topLabels: List<LabelCount>,
    indexedCount: Int,
    totalCount: Int,
    ocrCount: Int,
    exifCount: Int,
    isIndexing: Boolean,
    extraBottomPadding: Dp,
    horizontalInset: Dp,
    onQuery: (String) -> Unit,
    onDeleteHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    onLabelChip: (LabelCount) -> Unit,
    onTriggerImmediateIndex: () -> Unit,
) {
    val apple = AppleTheme.colors
    val currentYear = remember { LocalDate.now().year }
    val quickScopes = remember(currentYear, apple) {
        listOf(
            QuickExploreSpec("RAW 底片", "DNG 原片文件", ".dng", Icons.Filled.Camera, apple.orange),
            QuickExploreSpec("视频影像", "全部视频片段", "视频", Icons.Filled.Videocam, apple.blue),
            QuickExploreSpec("${currentYear}年", "今年拍摄记录", "${currentYear}年", Icons.Filled.PhotoLibrary, apple.green),
            QuickExploreSpec("上个月", "近期回顾", "上个月", Icons.Filled.History, apple.purple),
        )
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = horizontalInset)
            .padding(top = 6.dp, bottom = 24.dp + extraBottomPadding),
    ) {
        // 1) 2×2 快捷类型探索 Bento 区（不依赖模型冷启动即可秒搜）
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "快速筛选",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = apple.secondaryLabel,
            )
            quickScopes.chunked(2).forEach { rowItems ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    rowItems.forEach { scope ->
                        QuickExploreTile(
                            spec = scope,
                            onClick = { onQuery(scope.query) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // 2) 最近搜索
        if (recentSearches.isNotEmpty()) {
            SearchGuideCard(
                title = "最近搜索",
                trailing = {
                    Text(
                        text = "清空",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = apple.blue,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { onClearHistory() }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                },
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    recentSearches.forEach { historyQuery ->
                        TactileTagChip(
                            label = historyQuery,
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.History,
                                    contentDescription = null,
                                    tint = apple.secondaryLabel,
                                    modifier = Modifier.size(14.dp),
                                )
                            },
                            onClose = { onDeleteHistory(historyQuery) },
                            onClick = { onQuery(historyQuery) },
                        )
                    }
                }
            }
        }

        // 3) 灵感推荐
        if (guideWords.isNotEmpty()) {
            SearchGuideCard(title = "试试搜索") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    guideWords.forEach { word ->
                        TactileTagChip(
                            label = word,
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = apple.blue,
                                    modifier = Modifier.size(13.dp),
                                )
                            },
                            onClick = { onQuery(word) },
                        )
                    }
                }
            }
        }

        // 4) AI 语义识别高频标签
        if (topLabels.isNotEmpty()) {
            SearchGuideCard(title = "画面内容标签") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    topLabels.forEach { chip ->
                        val title = if (chip.labelZh.isNotBlank()) chip.labelZh else chip.label
                        TactileTagChip(
                            label = title,
                            badge = "${chip.count}",
                            onClick = { onLabelChip(chip) },
                        )
                    }
                }
            }
        }

        // 5) 三轨离线索引仪表盘卡
        IndexTelemetryCard(
            indexedCount = indexedCount,
            totalCount = totalCount,
            ocrCount = ocrCount,
            exifCount = exifCount,
            isIndexing = isIndexing,
            onTriggerImmediateIndex = onTriggerImmediateIndex,
        )
    }
}

@Composable
private fun QuickExploreTile(
    spec: QuickExploreSpec,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val apple = AppleTheme.colors
    val shape = RoundedCornerShape(15.dp)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.965f else 1f,
        animationSpec = MotionSpec.springSnappy(),
        label = "quickExploreScale",
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(58.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .background(
                color = if (apple.isDark) apple.secondaryGrouped else apple.groupedBackground,
                shape = shape,
            )
            .border(
                width = 0.5.dp,
                color = apple.separator.copy(alpha = if (apple.isDark) 0.25f else 0.14f),
                shape = shape,
            )
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
    ) {
        AppleIconBadge(icon = spec.icon, containerColor = spec.tint)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = spec.title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = apple.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = spec.subtitle,
                fontSize = 11.sp,
                color = apple.secondaryLabel,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = apple.tertiaryLabel,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun IndexTelemetryCard(
    indexedCount: Int,
    totalCount: Int,
    ocrCount: Int,
    exifCount: Int,
    isIndexing: Boolean,
    onTriggerImmediateIndex: () -> Unit,
) {
    val apple = AppleTheme.colors
    val cardShape = RoundedCornerShape(Radius.card)
    val denom = totalCount.coerceAtLeast(1).toFloat()
    val aiFrac = (indexedCount / denom).coerceIn(0f, 1f)
    val ocrFrac = (ocrCount / denom).coerceIn(0f, 1f)
    val exifFrac = (exifCount / denom).coerceIn(0f, 1f)
    val needCatchUp = totalCount > 0 && (indexedCount < totalCount || ocrCount < totalCount || exifCount < totalCount)

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = if (apple.isDark) apple.secondaryGrouped else apple.groupedBackground,
                shape = cardShape,
            )
            .border(
                width = 0.5.dp,
                color = apple.separator.copy(alpha = if (apple.isDark) 0.25f else 0.14f),
                shape = cardShape,
            )
            .padding(14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "端侧离线索引状态",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = apple.secondaryLabel,
                modifier = Modifier.weight(1f),
            )
            if (needCatchUp && !isIndexing) {
                Text(
                    text = "立即补全",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = apple.blue,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(apple.blue.copy(alpha = 0.12f), CircleShape)
                        .clickable { onTriggerImmediateIndex() }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
        IndexProgressRow(
            label = "画面语义识别",
            countText = if (totalCount > 0 && indexedCount >= totalCount) "已全量就绪 ($indexedCount)" else "$indexedCount / $totalCount",
            fraction = aiFrac,
            tint = apple.blue,
            done = totalCount > 0 && indexedCount >= totalCount,
        )
        IndexProgressRow(
            label = "照片文字（OCR）",
            countText = if (totalCount > 0 && ocrCount >= totalCount) "已全量就绪 ($ocrCount)" else if (ocrCount > 0) "$ocrCount / $totalCount" else "准备中",
            fraction = ocrFrac,
            tint = apple.green,
            done = totalCount > 0 && ocrCount >= totalCount,
        )
        IndexProgressRow(
            label = "拍摄参数（EXIF）",
            countText = if (totalCount > 0 && exifCount >= totalCount) "已全量就绪 ($exifCount)" else "$exifCount / $totalCount",
            fraction = exifFrac,
            tint = apple.orange,
            done = totalCount > 0 && exifCount >= totalCount,
        )
    }
}

@Composable
private fun IndexProgressRow(
    label: String,
    countText: String,
    fraction: Float,
    tint: Color,
    done: Boolean,
) {
    val apple = AppleTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = label,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                color = apple.label,
                modifier = Modifier.weight(1f),
            )
            if (done) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = countText,
                fontSize = 12.sp,
                color = apple.secondaryLabel,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(CircleShape)
                .background(apple.fill),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(4.dp)
                    .background(tint, CircleShape),
            )
        }
    }
}

@Composable
private fun SearchGuideCard(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val apple = AppleTheme.colors
    val cardShape = RoundedCornerShape(Radius.card)
    Surface(
        shape = cardShape,
        color = if (apple.isDark) apple.secondaryGrouped else apple.groupedBackground,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 0.5.dp,
                color = apple.separator.copy(alpha = if (apple.isDark) 0.25f else 0.14f),
                shape = cardShape,
            ),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = apple.label,
                    modifier = Modifier.weight(1f),
                )
                trailing?.invoke()
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun TactileTagChip(
    label: String,
    badge: String? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val apple = AppleTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = MotionSpec.springSnappy(),
        label = "tagChipPress",
    )
    val shape = CircleShape
    val chipBg = if (apple.isDark) apple.tertiaryGrouped else apple.secondaryGrouped

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .background(chipBg, shape)
            .border(0.6.dp, apple.separator.copy(alpha = if (apple.isDark) 0.28f else 0.16f), shape)
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        if (leadingIcon != null) {
            leadingIcon()
            Spacer(Modifier.width(5.dp))
        }
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = apple.label,
            maxLines = 1,
        )
        if (badge != null) {
            Spacer(Modifier.width(5.dp))
            Text(
                text = badge,
                fontSize = 11.sp,
                color = apple.secondaryLabel,
                maxLines = 1,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }
        if (onClose != null) {
            Spacer(Modifier.width(5.dp))
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "删除「$label」",
                tint = apple.secondaryLabel,
                modifier = Modifier
                    .size(14.dp)
                    .clickable { onClose() },
            )
        }
    }
}
