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
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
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
import com.galleryai.ui.components.EmptyState
import com.galleryai.ui.components.MediaThumbnail
import com.galleryai.ui.theme.Ink
import com.galleryai.ui.theme.MotionSpec
import com.galleryai.ui.theme.PageInsets
import com.galleryai.ui.theme.Radius
import com.galleryai.viewmodel.SearchHit
import com.galleryai.viewmodel.SearchSection
import com.galleryai.viewmodel.SearchViewModel

/** 无结果时的建议关键词。 */
private val SEARCH_SUGGESTIONS = listOf("自拍", "风景", "美食", "猫", "日落", "截图", "视频")

/**
 * 搜索页(多源搜索框架):
 * - 统一大标题 + 悬浮立体搜索胶囊(阴影 + 聚焦边光 + 弹性清空按钮);
 * - 空态引导采用分组浮雕卡片(最近搜索 / 试试搜索 / 智能标签 + 索引状态胶囊);
 * - 结果区带弹性筛选药丸与缩略图 OCR 命中条。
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

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        // 顶部统一大标题(与照片/相册页同基线)
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = horizontalInset),
        ) {
            Text(
                text = "搜索",
                fontSize = 32.sp,
                fontWeight = FontWeight.SemiBold,
                color = Ink.primary,
                maxLines = 1,
            )
        }

        // 悬浮立体搜索胶囊
        FloatingSearchPill(
            query = query,
            onQueryChange = viewModel::onQueryChange,
            onSearchSubmit = { focusManager.clearFocus() },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalInset)
                .padding(top = 2.dp, bottom = 10.dp),
        )

        // 索引进度状态卡片
        if (labeling.running || ocr.running) {
            IndexingStatusBanner(
                title = if (labeling.running) {
                    "正在后台索引照片 ${labeling.done}/${labeling.total}"
                } else {
                    "正在索引照片文字 ${ocr.done}/${ocr.total}"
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

        val viewMode = when {
            query.isBlank() -> "guide"
            searching && sections.isEmpty() -> "loading"
            sections.isEmpty() -> "empty"
            else -> "results"
        }

        AnimatedContent(
            targetState = viewMode,
            transitionSpec = {
                fadeIn(MotionSpec.content()) togetherWith fadeOut(MotionSpec.quick())
            },
            label = "searchBody",
            modifier = Modifier.weight(1f),
        ) { mode ->
            when (mode) {
                "guide" -> GuideContent(
                    recentSearches = recentSearches,
                    guideWords = guideWords,
                    topLabels = topLabels,
                    indexedCount = viewModel.indexedCount,
                    totalCount = viewModel.totalCount,
                    ocrCount = viewModel.ocrCount,
                    extraBottomPadding = extraBottomPadding,
                    horizontalInset = horizontalInset,
                    onQuery = viewModel::onQueryChange,
                    onDeleteHistory = viewModel::deleteHistory,
                    onClearHistory = viewModel::clearHistory,
                    onLabelChip = { chip ->
                        viewModel.onQueryChange(if (chip.labelZh.isNotBlank()) chip.labelZh else chip.label)
                    },
                )

                "loading" -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }

                "empty" -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    EmptyState(
                        title = "没有匹配「$query」的照片",
                        subtitle = "试试这些关键词，或搜索照片里的文字与时间(如「去年 3月」)",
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = horizontalInset, vertical = 4.dp),
                        ) {
                            ResultFilterPill(
                                label = "全部 $all",
                                selected = filter == null,
                                onClick = { viewModel.setFilter(null) },
                            )
                            ResultFilterPill(
                                label = "照片 $images",
                                selected = filter == MediaType.IMAGE,
                                onClick = { viewModel.setFilter(MediaType.IMAGE) },
                            )
                            ResultFilterPill(
                                label = "视频 $videos",
                                selected = filter == MediaType.VIDEO,
                                onClick = { viewModel.setFilter(MediaType.VIDEO) },
                            )
                        }
                        SectionedGrid(
                            sections = shown,
                            extraBottomPadding = extraBottomPadding,
                            onOpenViewer = onOpenViewer,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingSearchPill(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scheme = MaterialTheme.colorScheme
    val borderColor by animateColorAsState(
        targetValue = if (focused) scheme.primary.copy(alpha = 0.55f) else scheme.onSurface.copy(alpha = 0.08f),
        animationSpec = MotionSpec.quick(),
        label = "searchPillBorder",
    )
    val pillShape = RoundedCornerShape(50)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(50.dp)
            .dropShadow(
                shape = pillShape,
                shadow = Shadow(
                    radius = if (focused) 14.dp else 10.dp,
                    color = Color.Black,
                    alpha = if (focused) 0.10f else 0.06f,
                ),
            )
            .background(scheme.surfaceContainerHigh, pillShape)
            .border(width = if (focused) 1.2.dp else 0.7.dp, color = borderColor, shape = pillShape)
            .padding(horizontal = 16.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = null,
            tint = if (focused) scheme.primary else Ink.secondary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier.weight(1f),
        ) {
            if (query.isEmpty()) {
                Text(
                    text = "搜索内容、文字、相册、时间",
                    color = Ink.muted,
                    fontSize = 14.sp,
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
                    color = scheme.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Normal,
                ),
                cursorBrush = SolidColor(scheme.primary),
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
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(scheme.onSurface.copy(alpha = 0.08f), CircleShape)
                    .clickable { onQueryChange("") },
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "清空",
                    tint = scheme.onSurface.copy(alpha = 0.75f),
                    modifier = Modifier.size(15.dp),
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
    val shape = RoundedCornerShape(Radius.row)
    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceContainerLow, shape)
            .border(0.6.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f), shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(CircleShape),
        )
    }
}

/** 分区结果网格:每区一个标题行(跨列)+ 该区命中项。 */
@Composable
private fun SectionedGrid(
    sections: List<SearchSection>,
    extraBottomPadding: Dp,
    onOpenViewer: (String, Long) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = PageInsets.H, top = 4.dp, end = PageInsets.H,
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
                        .padding(start = PageInsets.Cell, end = PageInsets.Cell, top = 12.dp, bottom = 6.dp),
                ) {
                    Text(
                        text = sec.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink.primary,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "· ${sec.hits.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Ink.muted,
                    )
                }
            }
            items(sec.hits, key = { "${sec.id}_${it.item.uri}" }) { hit ->
                HitCell(hit = hit, onOpenViewer = onOpenViewer)
            }
        }
    }
}

/** 单个命中:缩略图 + (OCR 命中片段)说明条。 */
@Composable
private fun HitCell(hit: SearchHit, onOpenViewer: (String, Long) -> Unit) {
    Box {
        MediaThumbnail(
            item = hit.item,
            onClick = { onOpenViewer(hit.item.uri.toString(), -1L) },
        )
        hit.note?.takeIf { it.isNotBlank() }?.let { note ->
            Text(
                text = note,
                color = Color.White,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(4.dp)
                    .clip(RoundedCornerShape(Radius.micro))
                    .background(Color.Black.copy(alpha = 0.56f))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
    }
}

/** 空态内容:分组浮雕卡片承载最近搜索 + 动态引导词 + 高频标签 + 索引覆盖胶囊。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GuideContent(
    recentSearches: List<String>,
    guideWords: List<String>,
    topLabels: List<com.galleryai.data.db.LabelCount>,
    indexedCount: Int,
    totalCount: Int,
    ocrCount: Int,
    extraBottomPadding: Dp,
    horizontalInset: Dp,
    onQuery: (String) -> Unit,
    onDeleteHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    onLabelChip: (com.galleryai.data.db.LabelCount) -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = horizontalInset)
            .padding(top = 4.dp, bottom = 24.dp + extraBottomPadding),
    ) {
        if (recentSearches.isNotEmpty()) {
            SearchGuideCard(
                title = "最近搜索",
                trailing = {
                    Text(
                        "清空",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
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
                                    tint = Ink.muted,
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
                                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                    modifier = Modifier.size(13.dp),
                                )
                            },
                            onClick = { onQuery(word) },
                        )
                    }
                }
            }
        }

        if (topLabels.isNotEmpty()) {
            SearchGuideCard(title = "按内容快速筛选") {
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

        // 索引覆盖状态胶囊
        val statusShape = RoundedCornerShape(Radius.row)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.7f), statusShape)
                .border(0.6.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f), statusShape)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(
                text = buildString {
                    append("内容索引 ")
                    append(
                        if (indexedCount >= totalCount && totalCount > 0) "已就绪($indexedCount 张)"
                        else "$indexedCount/$totalCount 张，新照片自动补齐"
                    )
                    append(" · 文字索引 ")
                    append(if (ocrCount > 0) "$ocrCount 张" else "准备中")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    val cardShape = RoundedCornerShape(Radius.card)
    Surface(
        shape = cardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .dropShadow(
                shape = cardShape,
                shadow = Shadow(radius = 8.dp, color = Color.Black, alpha = 0.04f),
            )
            .border(
                width = 0.6.dp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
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
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Ink.primary,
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
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = MotionSpec.springSnappy(),
        label = "tagChipPress",
    )
    val shape = CircleShape
    val scheme = MaterialTheme.colorScheme

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .background(scheme.surface, shape)
            .border(0.7.dp, scheme.onSurface.copy(alpha = 0.09f), shape)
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
            color = scheme.onSurface,
            maxLines = 1,
        )
        if (badge != null) {
            Spacer(Modifier.width(5.dp))
            Text(
                text = badge,
                fontSize = 11.sp,
                color = Ink.muted,
                maxLines = 1,
            )
        }
        if (onClose != null) {
            Spacer(Modifier.width(5.dp))
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "删除「$label」",
                tint = Ink.muted,
                modifier = Modifier
                    .size(14.dp)
                    .clickable { onClose() },
            )
        }
    }
}

@Composable
private fun ResultFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = MotionSpec.springSnappy(),
        label = "filterPillPress",
    )
    val scheme = MaterialTheme.colorScheme
    val bg by animateColorAsState(
        targetValue = if (selected) Ink.primary else scheme.surfaceContainerLow,
        animationSpec = MotionSpec.quick(),
        label = "filterPillBg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) Color.White else scheme.onSurface,
        animationSpec = MotionSpec.quick(),
        label = "filterPillFg",
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .background(bg, CircleShape)
            .then(
                if (!selected) Modifier.border(0.7.dp, scheme.onSurface.copy(alpha = 0.08f), CircleShape)
                else Modifier
            )
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 13.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
        )
    }
}
