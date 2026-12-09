package com.galleryai.composition.ui.lut

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galleryai.composition.engine.SceneType
import com.galleryai.composition.engine.lut.LutProfile

private data class LutCategoryGroup(
    val label: String,
    val predicate: (LutProfile) -> Boolean,
)

private fun buildLutCategoryGroups(
    pool: List<LutProfile>,
    recommendedIds: Set<String>,
): List<LutCategoryGroup> {
    val raw = buildList {
        add(LutCategoryGroup("全部") { true })
        if (recommendedIds.isNotEmpty()) {
            add(LutCategoryGroup("推荐") { it.id in recommendedIds })
        }
        add(LutCategoryGroup("黑白") { it.isMono })
        add(LutCategoryGroup("人像") { !it.isMono && it.scene == SceneType.PORTRAIT })
        add(LutCategoryGroup("风光") { !it.isMono && it.scene == SceneType.LANDSCAPE })
        add(LutCategoryGroup("街拍") { !it.isMono && it.scene == SceneType.STREET })
        add(LutCategoryGroup("建筑") { !it.isMono && it.scene == SceneType.ARCHITECTURE })
        add(LutCategoryGroup("极简") { !it.isMono && it.scene == SceneType.MINIMAL })
        add(LutCategoryGroup("日常") { !it.isMono && it.scene == SceneType.GENERAL })
        add(LutCategoryGroup("我的导入") { it.sourcePath != null })
    }
    return raw.filterIndexed { index, group ->
        index == 0 || pool.any(group.predicate)
    }
}

/**
 * 全部影调页面上拉胶囊按钮（点击或上滑展开完整 3 列网格抽屉）。
 */
@Composable
fun LutExpandCapsuleButton(
    count: Int,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = if (count > 0) "上拉查看更多影调 ($count)" else "查看更多影调",
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val pillBg = if (isDark) Color(0xFF2C2C2E) else Color.White
    val borderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isDark) 0.14f else 0.08f)
    var dragAccumulator by remember { mutableFloatStateOf(0f) }

    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(50),
        color = pillBg,
        shadowElevation = 2.dp,
        modifier = modifier
            .border(0.6.dp, borderColor, RoundedCornerShape(50))
            .pointerInput(onOpen) {
                detectVerticalDragGestures(
                    onDragStart = { dragAccumulator = 0f },
                    onVerticalDrag = { _, dragAmount ->
                        dragAccumulator += dragAmount
                        if (dragAccumulator < -36f) {
                            dragAccumulator = 0f
                            onOpen()
                        }
                    },
                )
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowUp,
                contentDescription = label,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
    }
}

/**
 * 参考 ARRI「ALEXA LogC3 风格」页面设计的全部影调 3 列网格弹窗：
 * 顶部拖拽胶囊 + 标题/总套数 + 分类过滤胶囊 + 3 列实时高清缩略图预览。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LutAllStylesSheet(
    pool: List<LutProfile>,
    selectedId: String?,
    recommendedIds: Set<String> = emptySet(),
    aiPickedIds: Set<String> = emptySet(),
    strengthFor: (LutProfile) -> Float = { it.defaultStrength },
    loadThumbnail: suspend (LutProfile, Float) -> Bitmap?,
    onSelect: (LutProfile, Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val sheetBg = if (isDark) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)
    val cellBg = if (isDark) Color(0xFF2C2C2E) else Color.White
    val palette = MaterialTheme.colorScheme
    val groups = remember(pool, recommendedIds) { buildLutCategoryGroups(pool, recommendedIds) }
    var activeGroupLabel by rememberSaveable { mutableStateOf(groups.first().label) }
    val activeGroup = groups.firstOrNull { it.label == activeGroupLabel } ?: groups.first()
    val shown = remember(pool, activeGroupLabel, recommendedIds) {
        pool.filter(activeGroup.predicate)
            .sortedByDescending { it.id in recommendedIds }
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val blockUpwardSheetBounce = rememberSheetUpwardOverscrollBlocker()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = sheetBg,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(Modifier.fillMaxHeight(0.88f)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "全部影调",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.onSurface,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${pool.size} 套",
                    fontSize = 12.sp,
                    color = palette.onSurfaceVariant,
                )
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(groups, key = { it.label }) { group ->
                    val selected = group.label == activeGroup.label
                    FilterChip(
                        selected = selected,
                        onClick = { activeGroupLabel = group.label },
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
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .nestedScroll(blockUpwardSheetBounce),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(shown, key = { it.id }) { profile ->
                    val targetStrength = strengthFor(profile)
                    val thumbnail by produceState<Bitmap?>(null, profile.id, targetStrength) {
                        value = loadThumbnail(profile, targetStrength)
                    }
                    LutStyleGridCell(
                        profile = profile,
                        thumbnail = thumbnail,
                        cellBg = cellBg,
                        selected = profile.id == selectedId,
                        isRecommended = profile.id in recommendedIds,
                        aiPicked = profile.id in aiPickedIds,
                        onClick = {
                            onSelect(profile, targetStrength)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun LutStyleGridCell(
    profile: LutProfile,
    thumbnail: Bitmap?,
    cellBg: Color,
    selected: Boolean,
    isRecommended: Boolean,
    aiPicked: Boolean,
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
                .background(cellBg),
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail.asImageBitmap(),
                    contentDescription = profile.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Row(Modifier.fillMaxSize()) {
                    repeat(4) { idx ->
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .background(lutProbeColor(profile, idx, 4)),
                        )
                    }
                }
            }
            if (aiPicked || isRecommended) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.56f))
                        .padding(horizontal = 5.dp, vertical = 3.dp),
                ) {
                    if (aiPicked) AiSparkIcon(size = 10.dp)
                    if (isRecommended) LocalMatchIcon(color = Color.White, size = 10.dp)
                }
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
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = palette.onPrimary,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = profile.displayName,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) palette.primary else palette.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            text = profile.intent,
            fontSize = 10.sp,
            color = palette.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * 拦截 BottomSheet 内容在已达底端（或无需滚动）时继续上滑产生的剩余负向位移/速度，
 * 防止上滑触发 ModalBottomSheet 锚点回弹导致整张抽屉画面抽搐；同时完全放行向下拖拽关闭手势。
 */
@Composable
fun rememberSheetUpwardOverscrollBlocker(): NestedScrollConnection = remember {
    object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset = if (available.y < 0f) Offset(0f, available.y) else Offset.Zero

        override suspend fun onPostFling(
            consumed: Velocity,
            available: Velocity,
        ): Velocity = if (available.y < 0f) available else Velocity.Zero
    }
}
