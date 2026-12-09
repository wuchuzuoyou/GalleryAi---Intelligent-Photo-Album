package com.galleryai.ui.albums

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.galleryai.data.AlbumBucket
import com.galleryai.data.MediaStoreScanner.MediaItem
import com.galleryai.data.MediaType
import com.galleryai.data.VirtualBuckets
import com.galleryai.ui.components.AppleGlassCircleButton
import com.galleryai.ui.components.AppleGroupedCard
import com.galleryai.ui.components.AppleHairlineDivider
import com.galleryai.ui.components.AppleIconBadge
import com.galleryai.ui.components.AppleLargeTitleBar
import com.galleryai.ui.components.AppleSectionHeader
import com.galleryai.ui.components.EmptyState
import com.galleryai.ui.components.appleGlassModifier
import com.galleryai.ui.theme.AppleTheme
import com.galleryai.ui.theme.MotionSpec
import com.galleryai.ui.theme.PageInsets
import com.galleryai.ui.theme.Radius
import com.galleryai.viewmodel.LibraryViewModel
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import kotlinx.coroutines.delay

/** 进程级记忆：首屏相册卡片首次入场已播过的 key，切回时不重播。 */
private object AlbumEntranceSeen {
    val keys = java.util.Collections.synchronizedSet(HashSet<String>())
}

private enum class CollectionsSortMode(val label: String) {
    RECENT("最新"),
    COUNT("数量"),
}

private data class CollectionsSummary(
    val favoriteCover: MediaItem?,
    val rawCount: Int,
    val latestRaw: MediaItem?,
    val videoCount: Int,
    val latestVideo: MediaItem?,
    val rawBucketIds: Set<Long>,
)

private data class SmartCollectionItem(
    val key: String,
    val title: String,
    val count: Int,
    val cover: MediaItem?,
    val accentColor: Color,
    val secondaryAccent: Color,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

private fun summarizeLibrary(
    media: List<MediaItem>,
    favoriteIds: Set<String>,
): CollectionsSummary {
    var favoriteCover: MediaItem? = null
    var rawCount = 0
    var latestRaw: MediaItem? = null
    var videoCount = 0
    var latestVideo: MediaItem? = null
    val rawBuckets = HashSet<Long>()

    for (item in media) {
        if (favoriteCover == null && item.uri.toString() in favoriteIds) {
            favoriteCover = item
        }
        if (item.displayName.endsWith(".dng", ignoreCase = true)) {
            rawCount++
            if (latestRaw == null) latestRaw = item
            rawBuckets.add(item.bucketId)
        }
        if (item.mediaType == MediaType.VIDEO) {
            videoCount++
            if (latestVideo == null) latestVideo = item
        }
    }
    return CollectionsSummary(
        favoriteCover = favoriteCover,
        rawCount = rawCount,
        latestRaw = latestRaw,
        videoCount = videoCount,
        latestVideo = latestVideo,
        rawBucketIds = rawBuckets,
    )
}

/**
 * 「相册」页：Apple iOS / Leica 编辑感分区排布 + 智能精选快访（收藏 / RAW / 视频）
 * + 实体相纸堆叠相册封面（标题与计数沉底留白，照片本体零遮挡）+ 列表视图。
 */
@Composable
fun CollectionsScreen(
    onOpenAlbum: (bucketId: Long, name: String) -> Unit,
    onOpenFavorites: () -> Unit,
    viewModel: LibraryViewModel,
    extraBottomPadding: Dp = 0.dp,
    showCovers: Boolean = true,
    animSpeed: Float = 1f,
) {
    val albums by viewModel.albums.collectAsState()
    val media by viewModel.media.collectAsState()
    val favoriteIds by viewModel.favoriteIds.collectAsState()
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()
    val contentBackdrop = rememberLayerBackdrop()
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    var coversVisible by remember(showCovers) { mutableStateOf(showCovers) }
    var sortMode by rememberSaveable { mutableStateOf(CollectionsSortMode.RECENT) }
    val apple = AppleTheme.colors

    val summary = remember(media, favoriteIds) { summarizeLibrary(media, favoriteIds) }
    val displayedAlbums = remember(albums, sortMode) {
        when (sortMode) {
            CollectionsSortMode.RECENT -> albums
            CollectionsSortMode.COUNT -> albums.sortedByDescending { it.count }
        }
    }

    val isScrolled by remember(coversVisible) {
        derivedStateOf {
            if (coversVisible) {
                gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 6
            } else {
                listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 6
            }
        }
    }
    val titleProgress: () -> Float = remember(coversVisible) {
        {
            val idx = if (coversVisible) gridState.firstVisibleItemIndex else listState.firstVisibleItemIndex
            val off = if (coversVisible) gridState.firstVisibleItemScrollOffset else listState.firstVisibleItemScrollOffset
            if (idx > 0) 1f else (off / 140f).coerceIn(0f, 1f)
        }
    }

    val smartItems = remember(summary, favoriteIds.size) {
        buildList {
            add(
                SmartCollectionItem(
                    key = "smart_favorites",
                    title = "个人收藏",
                    count = favoriteIds.size,
                    cover = summary.favoriteCover,
                    accentColor = Color(0xFFFF375F),
                    secondaryAccent = Color(0xFFBE123C),
                    icon = Icons.Filled.Favorite,
                    onClick = onOpenFavorites,
                ),
            )
            if (summary.rawCount > 0) {
                add(
                    SmartCollectionItem(
                        key = "smart_raw",
                        title = "RAW 底片",
                        count = summary.rawCount,
                        cover = summary.latestRaw,
                        accentColor = Color(0xFFFF9F0A),
                        secondaryAccent = Color(0xFFB45309),
                        icon = Icons.Filled.Camera,
                        onClick = { onOpenAlbum(VirtualBuckets.RAW, "RAW 底片") },
                    ),
                )
            }
            if (summary.videoCount > 0) {
                add(
                    SmartCollectionItem(
                        key = "smart_videos",
                        title = "视频",
                        count = summary.videoCount,
                        cover = summary.latestVideo,
                        accentColor = Color(0xFF0A84FF),
                        secondaryAccent = Color(0xFF1D4ED8),
                        icon = Icons.Filled.Videocam,
                        onClick = { onOpenAlbum(VirtualBuckets.VIDEOS, "视频") },
                    ),
                )
            }
        }
    }

    val subtitleText = when {
        displayedAlbums.isNotEmpty() && media.isNotEmpty() -> "${displayedAlbums.size} 个相册 · ${media.size} 项"
        displayedAlbums.isNotEmpty() -> "${displayedAlbums.size} 个相册"
        else -> null
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(if (coversVisible) apple.background else apple.groupedBackground),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .layerBackdrop(contentBackdrop),
        ) {
            if (!coversVisible) {
                CollectionsFolderList(
                    listState = listState,
                    albums = displayedAlbums,
                    smartItems = smartItems,
                    rawBucketIds = summary.rawBucketIds,
                    statusBarTop = statusBarTop,
                    extraBottomPadding = extraBottomPadding,
                    onOpenAlbum = onOpenAlbum,
                )
            } else {
                CollectionsCoverGrid(
                    gridState = gridState,
                    albums = displayedAlbums,
                    smartItems = smartItems,
                    rawBucketIds = summary.rawBucketIds,
                    sortMode = sortMode,
                    statusBarTop = statusBarTop,
                    extraBottomPadding = extraBottomPadding,
                    animSpeed = animSpeed,
                    onOpenAlbum = onOpenAlbum,
                )
            }
        }

        AppleLargeTitleBar(
            title = "相册",
            subtitle = subtitleText,
            statusBarTop = statusBarTop,
            titleProgress = titleProgress,
            scrolled = isScrolled,
            backdrop = contentBackdrop,
            barTint = if (coversVisible) apple.background else apple.groupedBackground,
            trailingActions = {
                if (displayedAlbums.size > 1) {
                    GlassSortPill(
                        label = sortMode.label,
                        backdrop = contentBackdrop,
                        onClick = {
                            sortMode = if (sortMode == CollectionsSortMode.RECENT) {
                                CollectionsSortMode.COUNT
                            } else {
                                CollectionsSortMode.RECENT
                            }
                        },
                    )
                }
                AppleGlassCircleButton(
                    onClick = { coversVisible = !coversVisible },
                    backdrop = contentBackdrop,
                ) {
                    Icon(
                        imageVector = if (coversVisible) {
                            Icons.AutoMirrored.Filled.FormatListBulleted
                        } else {
                            Icons.Filled.GridView
                        },
                        contentDescription = if (coversVisible) "切到列表视图" else "切到封面视图",
                        tint = apple.label,
                        modifier = Modifier.size(19.dp),
                    )
                }
            },
        )
    }
}

@Composable
private fun GlassSortPill(
    label: String,
    backdrop: Backdrop?,
    onClick: () -> Unit,
) {
    val apple = AppleTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = MotionSpec.springSnappy(),
        label = "glassSortScale",
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .defaultMinSize(minHeight = 44.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .height(38.dp)
                .then(appleGlassModifier(backdrop = backdrop, shape = Capsule(), shadowRadius = 8.dp))
                .padding(horizontal = 12.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.SwapVert,
                contentDescription = "切换相册排序",
                tint = apple.label,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = apple.label,
            )
        }
    }
}

@Composable
private fun CollectionsCoverGrid(
    gridState: LazyGridState,
    albums: List<AlbumBucket>,
    smartItems: List<SmartCollectionItem>,
    rawBucketIds: Set<Long>,
    sortMode: CollectionsSortMode,
    statusBarTop: Dp,
    extraBottomPadding: Dp,
    animSpeed: Float,
    onOpenAlbum: (Long, String) -> Unit,
) {
    val apple = AppleTheme.colors
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = PageInsets.H + PageInsets.Cell,
            top = statusBarTop + 76.dp,
            end = PageInsets.H + PageInsets.Cell,
            bottom = 24.dp + extraBottomPadding,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item(key = "smart_section", span = { GridItemSpan(2) }) {
            SmartCollectionsSection(items = smartItems)
        }

        if (albums.isNotEmpty()) {
            item(key = "albums_header", span = { GridItemSpan(2) }) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                ) {
                    Text(
                        text = "我的相册",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.2).sp,
                        color = apple.label,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${albums.size} 个合集 · 按${sortMode.label}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = apple.secondaryLabel,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
            }

            itemsIndexed(albums, key = { _, it -> it.bucketId }) { index, album ->
                EditorialAlbumCard(
                    cardKey = "album_${album.bucketId}",
                    enterIndex = index,
                    album = album,
                    hasRaw = album.bucketId in rawBucketIds,
                    animSpeed = animSpeed,
                    modifier = Modifier.animateItem(
                        fadeInSpec = null,
                        placementSpec = MotionSpec.page(animSpeed),
                        fadeOutSpec = null,
                    ),
                    onClick = { onOpenAlbum(album.bucketId, album.name) },
                )
            }
        } else {
            item(key = "albums_empty", span = { GridItemSpan(2) }) {
                EmptyState(
                    title = "暂无相册文件夹",
                    subtitle = "拍摄或导入照片后，文件夹合集会自动出现在这里",
                    modifier = Modifier.padding(top = 48.dp),
                )
            }
        }
    }
}

@Composable
private fun SmartCollectionsSection(items: List<SmartCollectionItem>) {
    val apple = AppleTheme.colors
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "快速访问",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = apple.secondaryLabel,
            modifier = Modifier.padding(bottom = 10.dp),
        )
        if (items.size == 1) {
            SmartCollectionBanner(spec = items.first())
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items.forEach { spec ->
                    SmartCollectionBentoCard(
                        spec = spec,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun SmartCollectionBanner(spec: SmartCollectionItem) {
    val apple = AppleTheme.colors
    val shape = RoundedCornerShape(Radius.card)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.975f else 1f,
        animationSpec = MotionSpec.springSnappy(),
        label = "smartBannerScale",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(84.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .dropShadow(
                shape = shape,
                shadow = Shadow(
                    radius = 12.dp,
                    color = Color.Black,
                    alpha = if (apple.isDark) 0.28f else 0.08f,
                ),
            )
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = spec.onClick,
            ),
    ) {
        if (spec.cover != null) {
            AsyncImage(
                model = spec.cover.uri,
                contentDescription = spec.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            0f to Color.Black.copy(alpha = 0.62f),
                            0.65f to Color.Black.copy(alpha = 0.36f),
                            1f to Color.Black.copy(alpha = 0.22f),
                        ),
                    ),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.linearGradient(
                            listOf(
                                spec.accentColor.copy(alpha = 0.88f),
                                spec.secondaryAccent,
                            ),
                        ),
                    ),
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .background(Color.White.copy(alpha = 0.20f), CircleShape)
                    .border(0.7.dp, Color.White.copy(alpha = 0.36f), CircleShape),
            ) {
                Icon(
                    imageVector = spec.icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = spec.title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
                Text(
                    text = if (spec.count > 0) "${spec.count} 项精选" else "在照片页点收藏即可收入",
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.84f),
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.85f),
                modifier = Modifier.size(20.dp),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(0.7.dp, Color.White.copy(alpha = 0.28f), shape),
        )
    }
}

@Composable
private fun SmartCollectionBentoCard(
    spec: SmartCollectionItem,
    modifier: Modifier = Modifier,
) {
    val apple = AppleTheme.colors
    val shape = RoundedCornerShape(16.dp)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = MotionSpec.springSnappy(),
        label = "smartBentoScale",
    )

    Box(
        modifier = modifier
            .height(106.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .dropShadow(
                shape = shape,
                shadow = Shadow(
                    radius = 10.dp,
                    color = Color.Black,
                    alpha = if (apple.isDark) 0.28f else 0.08f,
                ),
            )
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = spec.onClick,
            ),
    ) {
        if (spec.cover != null) {
            AsyncImage(
                model = spec.cover.uri,
                contentDescription = spec.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Black.copy(alpha = 0.08f),
                            0.45f to Color.Black.copy(alpha = 0.14f),
                            1.0f to Color.Black.copy(alpha = 0.72f),
                        ),
                    ),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.linearGradient(
                            listOf(
                                spec.accentColor.copy(alpha = 0.88f),
                                spec.secondaryAccent,
                            ),
                        ),
                    ),
            )
        }

        // 左上角语义图标徽章
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(9.dp)
                .size(26.dp)
                .background(spec.accentColor.copy(alpha = 0.88f), CircleShape)
                .border(0.6.dp, Color.White.copy(alpha = 0.40f), CircleShape),
        ) {
            Icon(
                imageVector = spec.icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(14.dp),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 10.dp, vertical = 9.dp),
        ) {
            Text(
                text = spec.title,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${spec.count} 项",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White.copy(alpha = 0.84f),
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(
                    width = 0.7.dp,
                    brush = Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.36f),
                        0.5f to Color.White.copy(alpha = 0.10f),
                        1f to Color.Black.copy(alpha = 0.14f),
                    ),
                    shape = shape,
                ),
        )
    }
}

@Composable
private fun EditorialAlbumCard(
    cardKey: String,
    enterIndex: Int,
    album: AlbumBucket,
    hasRaw: Boolean,
    animSpeed: Float,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val apple = AppleTheme.colors
    // 仅对首屏前 8 项做轻量瀑布入场，列表长滚动后新露出的条目立即显示避免闪烁空白
    val shouldAnimate = remember(cardKey) {
        enterIndex < 8 && AlbumEntranceSeen.keys.add(cardKey)
    }
    val enterAnim = remember(cardKey) { Animatable(if (shouldAnimate) 0f else 1f) }
    LaunchedEffect(cardKey) {
        if (shouldAnimate && enterAnim.value < 1f) {
            delay(enterIndex * 26L)
            enterAnim.animateTo(
                1f,
                tween((300 * animSpeed).toInt().coerceAtLeast(100), easing = MotionSpec.emphasized),
            )
        }
    }

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val cardScale by animateFloatAsState(
        targetValue = if (pressed) 0.965f else 1f,
        animationSpec = MotionSpec.springSnappy(),
        label = "editorialCardScale",
    )
    val coverScale by animateFloatAsState(
        targetValue = if (pressed) 1.045f else 1f,
        animationSpec = MotionSpec.springSnappy(),
        label = "editorialCoverParallax",
    )

    val coverShape = RoundedCornerShape(16.dp)
    val stackShape = RoundedCornerShape(14.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                val e = enterAnim.value
                alpha = e
                translationY = (1f - e) * 14.dp.toPx()
                val s = cardScale * (0.97f + 0.03f * e)
                scaleX = s
                scaleY = s
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            ),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // 实体相片叠层边缘：多图相册上方露出一层细腻的相纸卡边
            if (album.count > 1) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 12.dp)
                        .fillMaxWidth()
                        .height(18.dp)
                        .background(
                            color = apple.tertiaryGrouped.copy(alpha = if (apple.isDark) 0.72f else 0.85f),
                            shape = stackShape,
                        )
                        .border(
                            width = 0.5.dp,
                            color = apple.separator.copy(alpha = if (apple.isDark) 0.30f else 0.18f),
                            shape = stackShape,
                        ),
                )
            }

            // 封面主体：纯净无遮挡照片 + 柔和环境投影 + 精细内描边（亮色截图不糊边）
            Box(
                modifier = Modifier
                    .padding(top = if (album.count > 1) 4.dp else 0.dp)
                    .fillMaxWidth()
                    .aspectRatio(1.16f)
                    .dropShadow(
                        shape = coverShape,
                        shadow = Shadow(
                            radius = 10.dp,
                            color = Color.Black,
                            alpha = if (apple.isDark) 0.30f else 0.08f,
                        ),
                    )
                    .clip(coverShape)
                    .background(apple.tertiaryGrouped),
            ) {
                AsyncImage(
                    model = album.cover.uri,
                    contentDescription = album.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = coverScale
                            scaleY = coverScale
                        },
                )

                // 仅在封面为视频或文件夹含 RAW 时在右下角呈现一枚极简材质角标
                if (album.cover.mediaType == MediaType.VIDEO) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(7.dp)
                            .size(22.dp)
                            .background(Color.Black.copy(alpha = 0.48f), CircleShape)
                            .border(0.5.dp, Color.White.copy(alpha = 0.28f), CircleShape),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = "视频",
                            tint = Color.White,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                } else if (hasRaw) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(7.dp)
                            .background(Color.Black.copy(alpha = 0.46f), RoundedCornerShape(5.dp))
                            .border(0.5.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(5.dp))
                            .padding(horizontal = 5.dp, vertical = 1.5.dp),
                    ) {
                        Text(
                            text = "RAW",
                            color = Color.White.copy(alpha = 0.94f),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.4.sp,
                        )
                    }
                }

                // 外框细边（高反差白底表情包/拼图不丢边界）
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .border(
                            width = 0.6.dp,
                            color = if (apple.isDark) {
                                Color.White.copy(alpha = 0.14f)
                            } else {
                                apple.separator.copy(alpha = 0.20f)
                            },
                            shape = coverShape,
                        ),
                )
            }
        }

        Spacer(Modifier.height(7.dp))
        Text(
            text = album.name,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = apple.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(1.dp))
        Text(
            text = if (hasRaw && !album.name.contains("RAW", ignoreCase = true)) {
                "${album.count} 项 · 含 RAW"
            } else {
                "${album.count} 项"
            },
            fontSize = 12.5.sp,
            color = apple.secondaryLabel,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun CollectionsFolderList(
    listState: LazyListState,
    albums: List<AlbumBucket>,
    smartItems: List<SmartCollectionItem>,
    rawBucketIds: Set<Long>,
    statusBarTop: Dp,
    extraBottomPadding: Dp,
    onOpenAlbum: (Long, String) -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = statusBarTop + 74.dp,
            bottom = 24.dp + extraBottomPadding,
        ),
    ) {
        if (smartItems.isNotEmpty()) {
            item(key = "smart_group") {
                AppleSectionHeader("快速访问", modifier = Modifier.padding(top = 6.dp))
                AppleGroupedCard {
                    smartItems.forEachIndexed { index, spec ->
                        if (index > 0) {
                            AppleHairlineDivider(insetStart = 58.dp)
                        }
                        SmartFolderRow(spec = spec)
                    }
                }
            }
        }

        if (albums.isNotEmpty()) {
            item(key = "albums_group") {
                AppleSectionHeader("我的相册 (${albums.size})")
                AppleGroupedCard {
                    albums.forEachIndexed { index, album ->
                        if (index > 0) {
                            AppleHairlineDivider(insetStart = 72.dp)
                        }
                        AlbumFolderRow(
                            album = album,
                            hasRaw = album.bucketId in rawBucketIds,
                            onClick = { onOpenAlbum(album.bucketId, album.name) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SmartFolderRow(spec: SmartCollectionItem) {
    val apple = AppleTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = spec.onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        AppleIconBadge(icon = spec.icon, containerColor = spec.accentColor)
        Spacer(Modifier.width(12.dp))
        Text(
            text = spec.title,
            fontSize = 16.sp,
            color = apple.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "${spec.count}",
            fontSize = 15.sp,
            color = apple.secondaryLabel,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = apple.tertiaryLabel,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun AlbumFolderRow(
    album: AlbumBucket,
    hasRaw: Boolean,
    onClick: () -> Unit,
) {
    val apple = AppleTheme.colors
    val thumbShape = RoundedCornerShape(10.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        AsyncImage(
            model = album.cover.uri,
            contentDescription = album.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(44.dp)
                .clip(thumbShape)
                .background(apple.tertiaryGrouped)
                .border(0.5.dp, apple.separator.copy(alpha = 0.22f), thumbShape),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = album.name,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = apple.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (hasRaw) {
                Spacer(Modifier.height(1.dp))
                Text(
                    text = "含 RAW 原片",
                    fontSize = 12.sp,
                    color = apple.secondaryLabel,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = "${album.count}",
            fontSize = 15.sp,
            color = apple.secondaryLabel,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
        Spacer(Modifier.width(4.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = apple.tertiaryLabel,
            modifier = Modifier.size(18.dp),
        )
    }
}
