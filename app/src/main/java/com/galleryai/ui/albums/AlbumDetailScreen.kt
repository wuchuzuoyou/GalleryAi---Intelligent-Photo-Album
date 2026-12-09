package com.galleryai.ui.albums

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.galleryai.ui.animation.SharedKeys
import com.galleryai.ui.components.AppleDetailTopBar
import com.galleryai.ui.components.MediaThumbnail
import com.galleryai.ui.components.SelectionActionsRow
import com.galleryai.ui.components.SelectionTopBar
import com.galleryai.ui.theme.AppleTheme
import com.galleryai.ui.theme.PageInsets
import com.galleryai.ui.components.shareUris
import com.galleryai.viewmodel.LibraryViewModel

/**
 * 相册详情:该文件夹下所有照片/视频的 3 列网格。
 * 长按进入多选,支持批量分享/收藏/删除(与照片流共享选择状态)。
 * miuix TopAppBar(HyperOS 大标题风格)。
 */
@Composable
fun AlbumDetailScreen(
    bucketId: Long,
    albumName: String,
    onBack: () -> Unit,
    onOpenViewer: (uri: String, bucketId: Long) -> Unit,
    animSpeed: Float = 1f,
    gridPlacement: Boolean = true,
    viewModel: LibraryViewModel,
) {
    val context = LocalContext.current
    val media by viewModel.media.collectAsState()
    val items = remember(media, bucketId) { viewModel.itemsInBucket(bucketId) }
    val selectedItems = remember(items, viewModel.selection) {
        items.filter { it.uri.toString() in viewModel.selection }
    }

    if (viewModel.selectionMode) {
        BackHandler { viewModel.clearSelection() }
    }
    DisposableEffect(Unit) {
        onDispose { viewModel.clearSelection() }
    }
    // 系统回收站弹窗在途标志:重复发起会叠出第二个系统确认框
    var trashLaunching by remember { mutableStateOf(false) }
    val batchTrashLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        trashLaunching = false
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            viewModel.clearSelection()
            viewModel.refresh()
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(AppleTheme.colors.background)
    ) {
        if (viewModel.selectionMode) {
            SelectionTopBar(
                count = viewModel.selection.size,
                onCancel = { viewModel.clearSelection() },
                onSelectAll = { viewModel.selectAll(items) },
            )
        } else {
            AppleDetailTopBar(
                title = "$albumName · ${items.size}",
                onBack = onBack,
            )
        }

        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (items.isEmpty()) {
                Text("相册为空", modifier = Modifier.align(Alignment.Center))
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(PageInsets.GridGap),
                    verticalArrangement = Arrangement.spacedBy(PageInsets.GridGap),
                    contentPadding = PaddingValues(
                        start = PageInsets.GridEdge,
                        end = PageInsets.GridEdge,
                        top = PageInsets.GridVertical,
                        bottom = PageInsets.GridVertical,
                    ),
                ) {
                    items(items, key = { it.uri.toString() }) { item ->
                        MediaThumbnail(
                            item = item,
                            cellPadding = 0.dp,
                            cornerRadius = 0.dp,
                            // 网格补位动画(OPPO 参数,设置页可关):删除后补位平滑
                            modifier = if (gridPlacement) Modifier.animateItem(
                                fadeInSpec = null,
                                placementSpec = tween(500),
                                fadeOutSpec = tween(167),
                            ) else Modifier,
                            isSelected = item.uri.toString() in viewModel.selection,
                            selectionMode = viewModel.selectionMode,
                            sharedKey = SharedKeys.album(bucketId, item.uri.toString()),
                            onLongClick = { viewModel.enterSelection(item) },
                            onClick = {
                                if (viewModel.selectionMode) {
                                    viewModel.toggleSelection(item)
                                } else {
                                    onOpenViewer(item.uri.toString(), bucketId)
                                }
                            },
                        )
                    }
                }
            }
        }

        if (viewModel.selectionMode) {
            SelectionActionsRow(
                onShare = {
                    shareUris(context, selectedItems, "分享 ${selectedItems.size} 项")
                },
                onFavorite = {
                    viewModel.addFavorites(selectedItems)
                    Toast.makeText(context, "已收藏 ${selectedItems.size} 项", Toast.LENGTH_SHORT).show()
                },
                onDelete = {
                    if (trashLaunching) return@SelectionActionsRow
                    val request = viewModel.createTrashRequest(selectedItems)
                    if (request != null) {
                        trashLaunching = true
                        batchTrashLauncher.launch(
                            IntentSenderRequest.Builder(request.intentSender).build()
                        )
                    } else {
                        val n = selectedItems.size
                        viewModel.deleteDirect(selectedItems)
                        viewModel.clearSelection()
                        Toast.makeText(context, "已删除 $n 项", Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
    }
}
