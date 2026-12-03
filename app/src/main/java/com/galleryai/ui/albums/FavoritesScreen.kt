package com.galleryai.ui.albums

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.galleryai.ui.components.EmptyState
import com.galleryai.ui.components.MediaThumbnail
import com.galleryai.ui.animation.SharedKeys
import com.galleryai.ui.animation.gallerySharedElement
import com.galleryai.ui.theme.PageInsets
import com.galleryai.viewmodel.LibraryViewModel
import top.yukonga.miuix.kmp.basic.TopAppBar

/** 收藏页:所有被标记收藏的照片/视频。miuix TopAppBar(HyperOS 风格)。 */
@Composable
fun FavoritesScreen(
    onBack: () -> Unit,
    onOpenViewer: (uri: String, bucketId: Long) -> Unit,
    animSpeed: Float = 1f,
    gridPlacement: Boolean = true,
    viewModel: LibraryViewModel,
) {
    val media by viewModel.media.collectAsState()
    val favoriteIds by viewModel.favoriteIds.collectAsState()
    val items = remember(media, favoriteIds) {
        media.filter { it.uri.toString() in favoriteIds }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            // OPPO seamless 页面转场:收藏卡 → 收藏页无缝放大(随速度倍率)
            .gallerySharedElement(SharedKeys.FAV_CARD, durations = (380 * animSpeed).toInt() to (320 * animSpeed).toInt())
    ) {
        TopAppBar(
            title = "收藏(${items.size})",
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
            },
        )

        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (items.isEmpty()) {
                EmptyState(
                    title = "还没有收藏",
                    subtitle = "在照片上点「收藏」，这里会集中展示",
                    modifier = Modifier.align(Alignment.Center),
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxSize(),
                    // 视觉基线:与主页网格同一版心(原 2dp 会让照片墙贴到屏幕边缘,
                    // 从主页进收藏时整面墙"外扩"一跳)
                    contentPadding = PaddingValues(
                        start = PageInsets.H,
                        end = PageInsets.H,
                        top = PageInsets.GridVertical,
                        bottom = PageInsets.GridVertical,
                    ),
                ) {
                    items(items, key = { it.uri.toString() }) { item ->
                        MediaThumbnail(
                            item = item,
                            modifier = if (gridPlacement) Modifier.animateItem(
                                fadeInSpec = null,
                                placementSpec = tween(500),
                                fadeOutSpec = tween(167),
                            ) else Modifier,
                            sharedKey = SharedKeys.favorites(item.uri.toString()),
                            onClick = { onOpenViewer(item.uri.toString(), -2L) },
                        )
                    }
                }
            }
        }
    }
}
