package com.galleryai.film

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 风格选择网格（对齐小米相册「滤镜」页）：分类胶囊 + 三列缩略图。
 *
 * 缩略图来自 [FilmViewModel.lookThumbnails]（112px 长边，按当前照片渲染），
 * 与横向风格条共用同一份缓存，打开本页不会重渲染。
 */
internal data class StyleGroup(val label: String, val predicate: (FilmEngines.FilmLook) -> Boolean)

/** ARRI 的 Look Library 用 4 位编号分段；富士用 [FilmEngines.LookGroup]。 */
internal fun styleGroups(engine: FilmEngines.FilmEngine): List<StyleGroup> {
    val all = StyleGroup("全部") { true }
    if (engine.body == FilmEngines.Body.ARRI) {
        val sections = listOf(
            "1" to "黑白", "2" to "商业", "3" to "电影", "4" to "色调",
            "5" to "风格", "6" to "季节", "7" to "对比", "8" to "年代", "9" to "特效",
        )
        val standard = StyleGroup("标准") { it.asset == "standard" }
        val rest = sections
            .filter { (prefix, _) -> engine.looks.any { it.asset.startsWith(prefix) } }
            .map { (prefix, label) -> StyleGroup(label) { it.asset.startsWith(prefix) } }
        if (engine.looks.any { it.asset == "standard" }) return listOf(all, standard) + rest
        return listOf(all) + rest
    }
    return listOf(all) + FilmEngines.LookGroup.entries
        .filter { group -> engine.looks.any { it.group == group } }
        .map { group -> StyleGroup(group.label) { it.group == group } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilmStyleSheet(
    engine: FilmEngines.FilmEngine,
    selectedAsset: String,
    thumbnails: Map<String, Bitmap>,
    onSelect: (FilmEngines.FilmLook) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val groups = remember(engine.id) { styleGroups(engine) }
    var groupLabel by rememberSaveable(engine.id) { mutableStateOf(groups.first().label) }
    val current = groups.firstOrNull { it.label == groupLabel } ?: groups.first()
    val shown = remember(engine.id, groupLabel) { engine.looks.filter(current.predicate) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface,
    ) {
        Column(Modifier.fillMaxHeight(0.88f)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${engine.model} 风格",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.onSurface,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${engine.looks.size} 套",
                    fontSize = 12.sp,
                    color = palette.onSurfaceVariant,
                )
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(groups, key = { it.label }) { group ->
                    val selected = group.label == groupLabel
                    FilterChip(
                        selected = selected,
                        onClick = { groupLabel = group.label },
                        label = { Text(group.label, fontSize = 13.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = palette.primary,
                            selectedLabelColor = palette.onPrimary,
                        ),
                    )
                }
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(shown, key = { it.asset }) { look ->
                    StyleCell(
                        look = look,
                        thumbnail = thumbnails["${engine.id}:${look.asset}"],
                        selected = look.asset == selectedAsset,
                        onClick = { onSelect(look) },
                    )
                }
            }
        }
    }
}

@Composable
private fun StyleCell(
    look: FilmEngines.FilmLook,
    thumbnail: Bitmap?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(shape)
                .background(palette.surfaceVariant),
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail.asImageBitmap(),
                    contentDescription = look.label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (selected) {
                Box(Modifier.fillMaxSize().border(2.dp, palette.primary, shape))
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(18.dp)
                        .background(palette.primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = "已选择",
                        tint = palette.onPrimary,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = look.label,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            color = if (selected) palette.primary else palette.onSurfaceVariant,
        )
    }
}
