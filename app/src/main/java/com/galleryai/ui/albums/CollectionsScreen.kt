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
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.galleryai.ui.animation.SharedKeys
import com.galleryai.ui.animation.gallerySharedElement
import com.galleryai.ui.theme.Ink
import com.galleryai.ui.theme.MotionSpec
import com.galleryai.ui.theme.PageInsets
import com.galleryai.ui.theme.Radius
import com.galleryai.viewmodel.LibraryViewModel
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import kotlinx.coroutines.delay

/** 进程级记忆:相册卡片首次入场已播过的 key,返回不重播。 */
private object AlbumEntranceSeen {
    val keys = java.util.Collections.synchronizedSet(HashSet<String>())
}

/**
 * "相册"页:统一大标题栏 + 立体景深相册卡片(双层投影 + 顶光内描边 + 视差按压)
 * + 特制立体「收藏」入口卡。
 *
 * [showCovers] = false 时进入简洁模式:圆角分组卡片列表,不加载封面。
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
    val favoriteIds by viewModel.favoriteIds.collectAsState()
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()
    val contentBackdrop = rememberLayerBackdrop()
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    val isScrolled by remember(showCovers) {
        derivedStateOf {
            if (showCovers) {
                gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 6
            } else {
                listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 6
            }
        }
    }
    val titleProgress: () -> Float = remember(showCovers) {
        {
            val idx = if (showCovers) gridState.firstVisibleItemIndex else listState.firstVisibleItemIndex
            val off = if (showCovers) gridState.firstVisibleItemScrollOffset else listState.firstVisibleItemScrollOffset
            if (idx > 0) 1f else (off / 140f).coerceIn(0f, 1f)
        }
    }

    val totalCollections = albums.size + if (favoriteIds.isNotEmpty()) 1 else 0

    Box(Modifier.fillMaxSize()) {
        // 内容层:挂在 contentBackdrop 之内,与顶栏同级隔离
        Box(
            Modifier
                .fillMaxSize()
                .layerBackdrop(contentBackdrop),
        ) {
            if (!showCovers) {
                CollectionsFolderList(
                    listState = listState,
                    albums = albums,
                    favoriteCount = favoriteIds.size,
                    statusBarTop = statusBarTop,
                    extraBottomPadding = extraBottomPadding,
                    onOpenFavorites = onOpenFavorites,
                    onOpenAlbum = onOpenAlbum,
                )
            } else {
                CollectionsCoverGrid(
                    gridState = gridState,
                    albums = albums,
                    favoriteCount = favoriteIds.size,
                    statusBarTop = statusBarTop,
                    extraBottomPadding = extraBottomPadding,
                    animSpeed = animSpeed,
                    onOpenFavorites = onOpenFavorites,
                    onOpenAlbum = onOpenAlbum,
                )
            }
        }

        // 统一毛玻璃大标题栏(位于 contentBackdrop 之外,覆盖至状态栏顶部)
        CollectionsTitleBar(
            count = totalCollections,
            statusBarTop = statusBarTop,
            titleProgress = titleProgress,
            scrolled = isScrolled,
            backdrop = contentBackdrop,
        )
    }
}

@Composable
private fun CollectionsCoverGrid(
    gridState: LazyGridState,
    albums: List<com.galleryai.data.AlbumBucket>,
    favoriteCount: Int,
    statusBarTop: Dp,
    extraBottomPadding: Dp,
    animSpeed: Float,
    onOpenFavorites: () -> Unit,
    onOpenAlbum: (Long, String) -> Unit,
) {
    val hasFav = favoriteCount > 0
    val cardShape = RoundedCornerShape(Radius.card)
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = PageInsets.H + PageInsets.Cell,
            top = statusBarTop + 74.dp,
            end = PageInsets.H + PageInsets.Cell,
            bottom = 24.dp + extraBottomPadding,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (hasFav) {
            item(key = "favorites") {
                AlbumCard(
                    cardKey = "favorites",
                    enterIndex = 0,
                    title = "收藏",
                    count = favoriteCount,
                    coverModel = null,
                    isFavoritesCard = true,
                    shape = cardShape,
                    sharedKey = SharedKeys.FAV_CARD,
                    sharedDurations = (380 * animSpeed).toInt() to (320 * animSpeed).toInt(),
                    onClick = onOpenFavorites,
                )
            }
        }
        itemsIndexed(albums, key = { _, it -> it.bucketId }) { index, album ->
            AlbumCard(
                cardKey = "album_${album.bucketId}",
                enterIndex = index + if (hasFav) 1 else 0,
                title = album.name,
                count = album.count,
                coverModel = album.cover.uri,
                isFavoritesCard = false,
                shape = cardShape,
                sharedKey = SharedKeys.albumCard(album.bucketId),
                sharedDurations = (380 * animSpeed).toInt() to (320 * animSpeed).toInt(),
                onClick = { onOpenAlbum(album.bucketId, album.name) },
            )
        }
    }
}

@Composable
private fun CollectionsFolderList(
    listState: LazyListState,
    albums: List<com.galleryai.data.AlbumBucket>,
    favoriteCount: Int,
    statusBarTop: Dp,
    extraBottomPadding: Dp,
    onOpenFavorites: () -> Unit,
    onOpenAlbum: (Long, String) -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = PageInsets.H + PageInsets.Cell,
            end = PageInsets.H + PageInsets.Cell,
            top = statusBarTop + 74.dp,
            bottom = 24.dp + extraBottomPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (favoriteCount > 0) {
            item(key = "favorites") {
                FolderRow(
                    name = "收藏",
                    count = favoriteCount,
                    isFavorites = true,
                    onClick = onOpenFavorites,
                )
            }
        }
        items(count = albums.size, key = { albums[it].bucketId }) { i ->
            val album = albums[i]
            FolderRow(
                name = album.name,
                count = album.count,
                isFavorites = false,
                onClick = { onOpenAlbum(album.bucketId, album.name) },
            )
        }
    }
}

@Composable
private fun CollectionsTitleBar(
    count: Int,
    statusBarTop: Dp,
    titleProgress: () -> Float,
    scrolled: Boolean,
    backdrop: Backdrop,
) {
    val barTint = MaterialTheme.colorScheme.background
    val onSurface = MaterialTheme.colorScheme.onSurface
    val barH = 66.dp
    val headerTotalH = statusBarTop + barH
    Box(
        Modifier
            .fillMaxWidth()
            .height(headerTotalH + 16.dp),
    ) {
        if (scrolled) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(headerTotalH)
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { RectangleShape },
                        effects = { blur(16.dp.toPx()) },
                        highlight = null,
                        shadow = null,
                        innerShadow = null,
                        onDrawSurface = {
                            drawRect(
                                Brush.verticalGradient(
                                    0f to barTint.copy(alpha = 0.94f),
                                    0.45f to barTint.copy(alpha = 0.89f),
                                    1f to barTint.copy(alpha = 0.84f),
                                ),
                            )
                        },
                    ),
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = headerTotalH - 0.5.dp)
                    .height(0.5.dp)
                    .background(onSurface.copy(alpha = 0.05f)),
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = headerTotalH)
                    .height(16.dp)
                    .background(
                        Brush.verticalGradient(
                            0f to barTint.copy(alpha = 0.22f),
                            1f to Color.Transparent,
                        ),
                    ),
            )
        } else {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(headerTotalH)
                    .background(barTint),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = statusBarTop, start = PageInsets.H + PageInsets.Cell, end = PageInsets.H + PageInsets.Cell)
                .height(barH),
        ) {
            Row(
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.graphicsLayer {
                    val s = 1f - 0.35f * titleProgress().coerceIn(0f, 1f)
                    scaleX = s
                    scaleY = s
                    transformOrigin = TransformOrigin(0f, 0.5f)
                },
            ) {
                Text(
                    "相册",
                    fontSize = 32.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Ink.primary,
                    maxLines = 1,
                )
                if (count > 0) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "$count",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = Ink.muted,
                        modifier = Modifier.padding(bottom = 5.dp),
                    )
                }
            }
        }
    }
}

/** Windows 文件夹黄色(经典资源管理器文件夹配色)。 */
private val WIN_FOLDER_YELLOW = Color(0xFFF6C243)

@Composable
private fun FolderRow(
    name: String,
    count: Int,
    isFavorites: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.98f else 1f,
        animationSpec = MotionSpec.springSnappy(),
        label = "folderRowPress",
    )
    val rowShape = RoundedCornerShape(Radius.row)
    Surface(
        shape = rowShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .border(
                width = 0.6.dp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
                shape = rowShape,
            )
            .clip(rowShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        color = if (isFavorites) Color(0x1AE5484D) else Color(0x1AF6C243),
                        shape = RoundedCornerShape(10.dp),
                    ),
            ) {
                Icon(
                    imageVector = if (isFavorites) Icons.Filled.Favorite else Icons.Filled.Folder,
                    contentDescription = null,
                    tint = if (isFavorites) Color(0xFFE5484D) else WIN_FOLDER_YELLOW,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "$count 个项目",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = Ink.muted,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun AlbumCard(
    cardKey: String,
    enterIndex: Int,
    title: String,
    count: Int,
    coverModel: Any?,
    isFavoritesCard: Boolean,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
    sharedKey: String? = null,
    sharedDurations: Pair<Int, Int> = 380 to 320,
) {
    // 首次入场轻量级瀑布淡入+上浮(只播一次)
    val shouldAnimate = remember(cardKey) { AlbumEntranceSeen.keys.add(cardKey) }
    val enterAnim = remember(cardKey) { Animatable(if (shouldAnimate) 0f else 1f) }
    LaunchedEffect(cardKey) {
        if (shouldAnimate && enterAnim.value < 1f) {
            delay((enterIndex.coerceAtMost(7) * 38L))
            enterAnim.animateTo(1f, tween(340, easing = MotionSpec.emphasized))
        }
    }

    // 实体按压回弹 + 封面轻微视差放大
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val cardScale by animateFloatAsState(
        targetValue = if (pressed) 0.965f else 1f,
        animationSpec = MotionSpec.springSnappy(),
        label = "albumCardScale",
    )
    val coverScale by animateFloatAsState(
        targetValue = if (pressed) 1.05f else 1f,
        animationSpec = MotionSpec.springSnappy(),
        label = "albumCoverParallax",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1.42f)
            .graphicsLayer {
                val e = enterAnim.value
                alpha = e
                translationY = (1f - e) * 18.dp.toPx()
                val s = cardScale * (0.96f + 0.04f * e)
                scaleX = s
                scaleY = s
            }
            // 柔和环境投影:让卡片真正从纯白背景上浮起
            .dropShadow(
                shape = shape,
                shadow = Shadow(radius = 12.dp, color = Color.Black, alpha = 0.11f),
            )
            .then(
                if (sharedKey != null) {
                    Modifier.gallerySharedElement(sharedKey, durations = sharedDurations)
                } else Modifier
            )
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            ),
    ) {
        if (isFavoritesCard) {
            FavoritesCardBackground()
        } else if (coverModel != null) {
            AsyncImage(
                model = coverModel,
                contentDescription = title,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = coverScale
                        scaleY = coverScale
                    },
                contentScale = ContentScale.Crop,
            )
            // 非线性底部暗角:上半部分保留原片通透亮丽,仅下方衬托标题可读性
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.42f to Color.Transparent,
                            1.0f to Color.Black.copy(alpha = 0.68f),
                        ),
                    ),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = title.firstOrNull()?.toString() ?: " ",
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                )
            }
        }

        // 右上角磨砂数量胶囊
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .background(
                    color = Color.Black.copy(alpha = 0.36f),
                    shape = CircleShape,
                )
                .border(
                    width = 0.6.dp,
                    color = Color.White.copy(alpha = 0.25f),
                    shape = CircleShape,
                )
                .padding(horizontal = 8.dp, vertical = 2.dp),
        ) {
            Text(
                text = "$count",
                color = Color.White.copy(alpha = 0.95f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        // 左下角相册名
        Text(
            text = title,
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
        )

        // 顶光内描边:上沿亮、下沿微暗,形成实体玻璃/卡片厚度的边缘反射
        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(
                    width = 0.8.dp,
                    brush = Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.45f),
                        0.45f to Color.White.copy(alpha = 0.10f),
                        1f to Color.Black.copy(alpha = 0.12f),
                    ),
                    shape = shape,
                ),
        )
    }
}

/** 收藏卡片特制立体氛围背景:暖珊瑚渐变 + 柔光中心徽章 + 隐约斜卡叠影。 */
@Composable
private fun FavoritesCardBackground() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(0xFFFB7185),
                        Color(0xFFE11D48),
                        Color(0xFF9F1239),
                    ),
                ),
            ),
    ) {
        // 右上方柔光叠影:模拟相册背后的虚化卡片层叠感
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 12.dp, end = 22.dp)
                .size(width = 64.dp, height = 46.dp)
                .graphicsLayer {
                    rotationZ = 10f
                }
                .background(
                    Color.White.copy(alpha = 0.10f),
                    RoundedCornerShape(10.dp),
                )
                .border(0.6.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(10.dp)),
        )
        // 中心发光玻璃圆徽章 + 实心红心
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(bottom = 8.dp)
                .size(54.dp)
                .background(Color.White.copy(alpha = 0.18f), CircleShape)
                .border(0.8.dp, Color.White.copy(alpha = 0.42f), CircleShape),
        ) {
            Icon(
                imageVector = Icons.Filled.Favorite,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(26.dp),
            )
        }
    }
}
