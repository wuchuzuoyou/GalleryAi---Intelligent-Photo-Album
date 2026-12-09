package com.galleryai.ui.photos

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.RectangleShape
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import com.galleryai.composition.ui.icons.miPhotos
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import coil.imageLoader
import coil.request.ImageRequest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galleryai.data.MediaStoreScanner
import com.galleryai.data.MediaStoreScanner.MediaItem
import com.galleryai.data.itemAspect
import com.galleryai.data.MOSAIC_TAIL_MIN_ASPECT
import com.galleryai.data.packMosaicRows
import com.galleryai.data.sliceRowsBySizes
import com.galleryai.data.ScanState
import com.galleryai.ui.components.EmptyState
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.galleryai.ui.components.MediaThumbnail
import com.galleryai.ui.components.LocalSelectionRects
import com.galleryai.ui.components.SelectionTopBar
import com.galleryai.ui.components.selectionDragSelect
import com.galleryai.ui.animation.OppoInterpolators
import com.galleryai.ui.animation.SharedKeys
import com.galleryai.viewmodel.LibraryViewModel
import com.galleryai.viewmodel.MediaChunk
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

/** 照片页布局挡位:0 = 自适应拼贴(谷歌相册式 justified,照片**完整显示不裁切**);
 *  1/2 = 每行 3/4 张的规整方格(正方形裁切)。双指张开降挡(更大),捏合升挡(更密),
 *  每次手势只动一挡。
 *
 * v4.7.0(用户:主页照片"适当放大"):原 4/5 列 → 3/4 列。411dp 宽机器上
 * 单格从 ~101dp 涨到 ~126dp(+25%),一屏从 4 列缩到 3 列;5 列档彻底下线
 * (4 列已是"最快扫览"的合理下限,再密就只剩色块)。拼贴挡的 3.4 目标行宽
 * 本就把 4:3 打成 3 张/行,与 3 列方格视觉密度对齐,切换不再有"突然变大"的落差。
 */
val PHOTO_LAYOUT_LADDER = com.galleryai.data.PHOTO_LAYOUT_COLUMNS
const val DEFAULT_LAYOUT_IDX = 0  // 默认 0 = 自适应拼贴（照片完整显示不裁切）

/**
 * 照片墙贴边与格间细缝：左右 0dp 贴屏幕边缘（取消两侧白边），照片间 1.5dp 细缝；
 * 日期文字头保持 12dp 左内边距，与顶栏大标题左缘对齐。
 */
private val PAGE_INSET = com.galleryai.ui.theme.PageInsets.GridEdge
private val GRID_GAP = com.galleryai.ui.theme.PageInsets.GridGap

/** 入场动画"已播过"的进程级记忆(照片 uri)。用普通集合 + 同步包装:
 *  只做 membership 查询,不需要 Compose 状态语义,也避免观察者遍地开花。 */
private object EntranceIntro {
    val seen: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
}

/** 日期文字与骨架条的左缘留白：照片贴边后日期标题仍与顶栏标题保持视觉对齐。 */
private val CHUNK_EDGE_PAD = com.galleryai.ui.theme.PageInsets.H + com.galleryai.ui.theme.PageInsets.Cell

/** 日期头(2026-11-08 重构为格式塔亲密性间距):
 *  上距 20dp(切断与上一组图组的关联)/ 文字行 22dp / 下距 6dp(紧贴当天照片),
 *  合计 48dp。**渲染高度与 computeChunkHeightsPx 必须共用这个值** ——
 *  两处不一致会让快滚条"指哪打哪"漂移(旧版踩过)。 */
/** 日期文字改为贴顶悬浮实时变化,行内不再插入大段留白隔离带,与 computeChunkHeightsPx 共用 0.dp 口径。 */
private val DATE_HEADER_HEIGHT = 0.dp

/** 低清预热尺寸(px)。快滚兜底用:解码成本 ~1-2ms/张,可广范围铺设,
 *  快滚时命中它即出模糊缩略图,而非空白占位块。独立于网格解码尺寸存在,
 *  两者在 Coil 内存缓存里是两个 key,互不覆盖。 */
const val LOW_RES_PREFETCH_PX = 96

// 拼贴挡行打包的常量与实现移至 com.galleryai.data.MediaPacking(v3.6.1):
// 密度 1.8(≈每行 2 张大图)时代两张 4:3 即成行,整屏几乎全是
// "两张就换行"的超大行 → 3.4(谷歌相册观感:横图普遍 3 张/行,宽幅 2 张/行);
// 分块与渲染共用同一实现,保证快滚条几何与真实布局逐像素一致。

/** 方格挡打包:每 cols 张一行(规整正方形)。 */
private fun packUniform(items: List<MediaItem>, cols: Int): List<List<MediaItem>> =
    if (cols <= 0) listOf(items) else items.chunked(cols)

/**
 * 时间线几何:每块的近似像素高(小米 TimelineCluster.computeScrollRange 同思路)。
 * 拖动条"指哪打哪"的核心——若按块数等分,照片多的天与 1 张的天权重相同,
 * 拇指位置/拖动落点会与内容错位;必须按"日期头 + 行数×行高"的真实高度加权。
 * 与 ChunkSection 的真实布局逐项对应:
 * - 日期头(仅 label != null):固定 42dp(top4+文本36+bottom6);
 * - 拼贴挡行高 = 行宽 ÷ 行内宽高比和(packRows 同式打包);
 * - 方格挡行高 = 单元格边长(行间无垂直间距)。
 */
private fun computeChunkHeightsPx(
    chunks: List<MediaChunk>,
    mosaic: Boolean,
    gridColumns: Int,
    rowWidthPx: Float,
    dateHeaderPx: Float,
): FloatArray {
    val out = FloatArray(chunks.size)
    for ((i, chunk) in chunks.withIndex()) {
        var h = 0f
        if (chunk.label != null) h += dateHeaderPx
        if (mosaic) {
            val rows = sliceRowsBySizes(chunk.items, chunk.rowSizes)
                .ifEmpty { packMosaicRows(chunk.items) }
            rows.forEachIndexed { ri, row ->
                val aspectSum = row.sumOf { itemAspect(it).toDouble() }.toFloat()
                    .coerceAtLeast(0.1f)
                // 天尾行与渲染层同样封高(ChunkSection 尾行 MOSAIC_TAIL_MIN_ASPECT),
                // 两处不一致会让快滚条"指哪打哪"漂移
                val capped = if (chunk.isDayEnd && ri == rows.lastIndex) {
                    aspectSum.coerceAtLeast(MOSAIC_TAIL_MIN_ASPECT)
                } else aspectSum
                h += rowWidthPx / capped
            }
        } else {
            val rows = (chunk.items.size + gridColumns - 1) / gridColumns
            h += rows * rowWidthPx
        }
        out[i] = h
    }
    return out
}

/**
 * 分页条目 = 一"天块"(≤6 张,块边界与拼贴行对齐):日期胶囊(仅每天首块)+ 该块的所有行。
 * 行打包在组合时进行且 remember 在块粒度——只有可见块参与打包/组合,
 * 这是大库性能改造的核心;切挡只影响块内部的行划分,条目数不变,
 * 滚动位置天然保持(无需锚定回跳)。
 *
 * 性能要点:
 * - 块内**不再使用 BoxWithConstraints**:它基于 SubcomposeLayout,滑动中
 *   每进入一个新块都要做一次子组合测量,是滚动路径上的纯开销。方格挡的
 *   单元格宽度由照片页在外层统一算好传入([uniformCellWidth]);
 * - 块上限 6 张(且与拼贴行对齐):LazyGrid 滑入一个条目时要一次性组合块内全部缩略图,
 *   块太大(原 60)会形成明显的单帧组合尖刺(真机实测滑动掉帧)。
 */
/**
 * 选中态的逐格派生读取:state read 限定在单格的 derivedStateOf 内——
 * 切换一张照片的选中态只重组那一格,而不是全部可见格(此前在块组合里
 * 直接读 selection Set,任何一次勾选都会让整屏格子重组一遍)。
 * remember(key) 使派生状态随格子缓存,离开组合即释放。
 */
@Composable
private fun chunkIsSelected(key: String, viewModel: LibraryViewModel): Boolean {
    val derived = remember(key) {
        androidx.compose.runtime.derivedStateOf { key in viewModel.selection }
    }
    return derived.value
}

@Composable
private fun ChunkSection(
    chunk: MediaChunk,
    ladderIdx: Int,
    uniformCellWidth: Dp,
    mosaicRowWidth: Dp,
    // 滚动相位 provider(0=正常 1=快滚 2=拖动铺底):易变状态的读取已内化到
    // MediaThumbnail 内部(逐格 derivedStateOf),父级不再读 fastScroll/settleWave,
    // 快滚/停稳翻转不再触发整屏格重组(P-波次根治)。
    fastPhaseAt: (Int, android.net.Uri) -> Int,
    /** 本块在网格中的条目下标(供 provider 计算距离项)。 */
    chunkIndex: Int,
    /** 正在被打开(转场中)的照片 uri:该格临时改用 Fit 显示。 */
    openingUri: String? = null,
    /**
     * 本进程内已播过入场动画的照片 uri 集合(块级 remember 会随滚动销毁重建,
     * 必须上提到照片页)。只为"第一次出现在屏幕上"的格子播入场:
     * 滚出再滚回、切挡重建、翻页回来都不重播——否则每次滑动都在闪。
     * 普通 HashSet:只查询不观察,不需要 Compose 状态语义。
     */
    entranceSeen: MutableSet<String> = java.util.Collections.emptySet(),
    /**
     * 入场许可(组合期调用一次,决定本格/本块播不播):
     * 0 = 不播;1 = 全幅(静止时首次出现);2 = 轻量(滚动中滑入,Spring Cascade)。
     * 只读判断,不做状态订阅(实现见 PhotosScreen 里的 AtomicBoolean 镜像)。
     */
    entranceAllowed: () -> Int = { 1 },
    /**
     * 本块是否已进入视口(**组合期不可读**,只在协程里轮询)。
     * 存在的理由:LazyGrid 会**预取**下一块并提前组合它,而预取块既没在视口里、
     * 也不会被绘制。若在组合时就起入场时钟,动画会在画面外跑掉一大段——
     * vc159 滚动档"几乎不可见"的主因之一就是它,而不是幅度不够。
     */
    chunkVisible: (Int) -> Boolean = { true },
    viewModel: LibraryViewModel,
    onOpenViewer: (uri: String, bucketId: Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val mosaicMode = ladderIdx == 0
    val gridColumns = PHOTO_LAYOUT_LADDER[ladderIdx]
    // 入场动画主时钟(2026-11-01):每块一个 Animatable 0→1,单格在绘制期按
    // enterIndex 取自己的相位。整块只驱动一个动画对象、零重组——
    // 若逐格各持 Animatable,一屏 30 格就是 30 个动画器,正是文档里
    // "不做逐格动画"要避免的开销。
    val entrance = remember { Animatable(0f) }
    LaunchedEffect(chunk.items.firstOrNull()?.uri) {
        // 先问模式再起钟:不播的块不要空转时钟(vc159 起滚动也参与,
        // 空转从"偶发"变成"每块都有",必须省)
        val mode = entranceAllowed()
        if (mode == 0) {
            // 不播:直接落终态。绝不能让时钟停在 0——万一有格子拿到了相位
            // provider,会永远停在透明 + 下移位移的状态
            entrance.snapTo(1f)
            return@LaunchedEffect
        }
        entrance.snapTo(0f)
        if (mode == 2) {
            // 滚动档:等这一块真正进视口再起钟。LazyGrid 的预取会提前组合下一块
            // (既不显示也不绘制),组合即起钟等于让动画在画面外空跑——vc159 那版
            // 14dp/460ms 被吃掉大半,真机反馈"几乎不可见"。
            // 已可见时 first{} 立即返回,不会白等。
            snapshotFlow { chunkVisible(chunkIndex) }.first { it }
        }
        // 记入"已播"必须等到这一刻(vc160):若在格子组合期就记,预取块即使
        // 从未进过画面也会把整块照片标成已播,这些照片之后永远不播。
        chunk.items.forEach { entranceSeen.add(it.uri.toString()) }
        entrance.animateTo(
            1f,
            // 滚动档时钟(vc165):620 → **820ms**。原来"滚动档比全幅档短"的出发点
            // 是怕拖太久读成"追不上手指",但真机反馈恰恰相反——时钟短 + 起跑点贴在
            // 屏幕下边缘,动画在视线之外就跑完了。现在拉长到 820ms,让块在升入
            // 视线中部的过程中仍在位移。快甩/拖滚条仍被门控挡在档外,不会叠抖动。
            tween(durationMillis = if (mode == 2) 820 else 720, easing = LinearEasing),
        )
    }
    val entrancePhase: () -> Float = remember(entrance) { { entrance.value } }
    Column(modifier = modifier.fillMaxWidth()) {
        // 时间已在顶部悬浮胶囊随当前视口实时变化,图库流改为无缝连续贴边铺排,不再插入 48dp 白条隔断。
        val rows = remember(chunk.items, chunk.rowSizes, ladderIdx) {
            if (mosaicMode) {
                sliceRowsBySizes(chunk.items, chunk.rowSizes)
                    .ifEmpty { packMosaicRows(chunk.items) }
            } else {
                packUniform(chunk.items, gridColumns)
            }
        }
        rows.forEachIndexed { rowIdx, row ->
            if (mosaicMode) {
                // 自适应挡(拼贴):行内按真实比例分配宽度,照片完整显示。
                // 解码保持默认 512:尺寸贴合(按格 96~720)会让拼贴挡与查看器/
                // 搜索页等 512 场景的内存缓存互不命中,切页/切挡全量重解码,
                // 实测体感比"窄格省的那点解码"更伤
                //
                // 天尾行(每天最后一行)按自然宽度渲染、右侧留空,且高度封顶
                // (MOSAIC_TAIL_MIN_ASPECT):否则单张竖图/长截图的天尾 =
                // 满宽 × 多屏高(真机截图实测),是"两张就换行"观感的最后一环。
                // 谷歌相册同款:尾行与普通行同高,不足右侧留空。
                val isDayTail = chunk.isDayEnd && rowIdx == rows.lastIndex
                if (isDayTail) {
                    val aspectSum = row.sumOf { itemAspect(it).toDouble() }.toFloat()
                    // 尾行高 = 行宽 ÷ max(比例和, 4.0):永不超过 行宽/4 高。
                    // 单张竖图/长截图的自然宽度 = 钳制比例 × 行高,封高后才收敛
                    // (首版误写 coerceAtMost,只压宽行、管不住窄行,真机复测抓出)
                    val flooredSum = aspectSum.coerceAtLeast(0.1f)
                        .coerceAtLeast(MOSAIC_TAIL_MIN_ASPECT)
                    val netWidth = (mosaicRowWidth - GRID_GAP * (row.size - 1)).coerceAtLeast(1.dp)
                    val rowHeight = netWidth / flooredSum
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(GRID_GAP),
                        modifier = Modifier.padding(bottom = GRID_GAP),
                    ) {
                        row.forEachIndexed { colIdx, m ->
                            val r = itemAspect(m)
                            val key = m.uri.toString()
                            // 只给"首次出现"的格子播入场:滚回/重组/再次滑入都不重播。
                            // 模式由父级决定:0 不播 / 1 全幅(静止)/ 2 轻量(滚动中,
                            // Spring Cascade 开关打开时才有)
                            val entranceMode = remember(key) {
                                // 已播过(滚回/重组/再次滑入)一律不播。
                                // "何时算已播"由块级时钟在真正起跑时统一记录 ——
                                // 不能在这里记(预取块即使从未进入画面也会被标成已播)
                                if (entranceSeen.contains(key)) 0 else entranceAllowed()
                            }
                            MediaThumbnail(
                                item = m,
                                ratio = r,
                                modifier = Modifier.width(rowHeight * r),
                                isSelected = chunkIsSelected(key, viewModel),
                                selectionMode = viewModel.selectionMode,
                                // 相位门控已内化到格子(见 MediaThumbnail.phaseState)
                                sharedKey = SharedKeys.photos(key),
                                // 转场期该格切 Fit + 去灰底:与查看器取景一致,且不露灰框
                                openingFit = key == openingUri,
                                // 入场交错：块内序号决定延迟，只有"第一次出现"的格子参与
                                enterPhase = if (entranceMode != 0) entrancePhase else null,
                                enterIndex = (rowIdx * 4 + colIdx).coerceAtMost(9),
                                enterSubtle = entranceMode == 2,
                                cellPadding = 0.dp,
                                cornerRadius = 0.dp,
                                // 点击 lambda remember(key) 稳定化:否则每次组合都是新实例,
                                // MediaThumbnail 的 combinedClickable 参数永远不稳定,
                                // 滚动中每格都重挂手势;lambda 内读 selectionMode 是
                                // Compose state(运行时取最新值),捕获的 m 只被取 uri
                                onLongClick = remember(key) {
                                    { viewModel.enterSelection(m) }
                                },
                                onClick = remember(key) {
                                    {
                                        if (viewModel.selectionMode) {
                                            viewModel.toggleSelection(m)
                                        } else {
                                            onOpenViewer(key, -1L)
                                        }
                                    }
                                },
                            )
                        }
                    }
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(GRID_GAP),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = GRID_GAP),
                    ) {
                        row.forEachIndexed { colIdx, m ->
                            val r = itemAspect(m)
                            // uri→String 每次重组都要做,块内 20 张×3 处调用;提前算一次
                            val key = m.uri.toString()
                            // 只给"首次出现"的格子播入场:滚回/重组/再次滑入都不重播。
                            // 模式由父级决定:0 不播 / 1 全幅(静止)/ 2 轻量(滚动中,
                            // Spring Cascade 开关打开时才有)
                            val entranceMode = remember(key) {
                                // 已播过(滚回/重组/再次滑入)一律不播。
                                // "何时算已播"由块级时钟在真正起跑时统一记录 ——
                                // 不能在这里记(预取块即使从未进入画面也会被标成已播)
                                if (entranceSeen.contains(key)) 0 else entranceAllowed()
                            }
                            MediaThumbnail(
                                item = m,
                                ratio = r,
                                modifier = Modifier.weight(r),
                                isSelected = chunkIsSelected(key, viewModel),
                                selectionMode = viewModel.selectionMode,
                                // 相位门控已内化到格子(见 MediaThumbnail.phaseState)
                                sharedKey = SharedKeys.photos(key),
                                // 转场期该格切 Fit + 去灰底:与查看器取景一致,且不露灰框
                                openingFit = key == openingUri,
                                // 入场交错：块内序号决定延迟，只有"第一次出现"的格子参与
                                enterPhase = if (entranceMode != 0) entrancePhase else null,
                                enterIndex = (rowIdx * 4 + colIdx).coerceAtMost(9),
                                enterSubtle = entranceMode == 2,
                                cellPadding = 0.dp,
                                cornerRadius = 0.dp,
                                // 点击 lambda remember(key) 稳定化:否则每次组合都是新实例,
                                // MediaThumbnail 的 combinedClickable 参数永远不稳定,
                                // 滚动中每格都重挂手势;lambda 内读 selectionMode 是
                                // Compose state(运行时取最新值),捕获的 m 只被取 uri
                                onLongClick = remember(key) {
                                    { viewModel.enterSelection(m) }
                                },
                                onClick = remember(key) {
                                    {
                                        if (viewModel.selectionMode) {
                                            viewModel.toggleSelection(m)
                                        } else {
                                            onOpenViewer(key, -1L)
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            } else {
                // 规整方格挡(4/5 列):固定等大正方形单元格,行尾不满不拉伸、
                // 右侧自然留空——彻底解决块尾短行被 weight 撑大导致的忽大忽小
                val cell = uniformCellWidth
                // 解码尺寸对齐实际单元格像素:方格挡一格只有 ~330px,
                // 按 512 解码是双倍的解码耗时与内存(滑动尖刺来源之一)
                val cellPx = with(LocalDensity.current) { cell.toPx() }.toInt()
                    .coerceAtLeast(64)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(GRID_GAP),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = GRID_GAP),
                ) {
                    row.forEachIndexed { colIdx, m ->
                        val key = m.uri.toString()
                        // 同拼贴挡:已播过不播;"何时算已播"由块级时钟在起跑时记录
                        val entranceMode = remember(key) {
                            if (entranceSeen.contains(key)) 0 else entranceAllowed()
                        }
                            MediaThumbnail(
                            item = m,
                            ratio = 1f,
                            modifier = Modifier.width(cell),
                            isSelected = chunkIsSelected(key, viewModel),
                            selectionMode = viewModel.selectionMode,
                            // 相位门控已内化到格子(见 MediaThumbnail.phaseState)
                                sharedKey = SharedKeys.photos(key),
                            targetSizePx = cellPx,
                            // 转场期该格切 Fit + 去灰底(与查看器取景一致,不露灰框)
                            openingFit = key == openingUri,
                            enterPhase = if (entranceMode != 0) entrancePhase else null,
                            enterIndex = (rowIdx * gridColumns + colIdx).coerceAtMost(9),
                            enterSubtle = entranceMode == 2,
                            cellPadding = 0.dp,
                            cornerRadius = 0.dp,
                            onLongClick = remember(key) {
                                { viewModel.enterSelection(m) }
                            },
                            onClick = remember(key) {
                                {
                                    if (viewModel.selectionMode) {
                                        viewModel.toggleSelection(m)
                                    } else {
                                        onOpenViewer(key, -1L)
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(
    ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)
@Composable
fun PhotosScreen(
    onOpenViewer: (uri: String, bucketId: Long) -> Unit,
    onOpenSettings: () -> Unit = {},
    viewModel: LibraryViewModel,
    extraBottomPadding: Dp = 0.dp,
    backdrop: com.kyant.backdrop.Backdrop? = null,
    titleBlur: Boolean = true,
    defaultLayout: Int = DEFAULT_LAYOUT_IDX,
    /** 自适应握持开启时底栏会移到侧边，底部渐进模糊不再对位，直接关掉。 */
    adaptiveGrip: Boolean = false,
    /** 底部渐进模糊独立开关（设置页「底部渐进模糊」）。 */
    bottomFade: Boolean = true,
    gridPlacement: Boolean = true,
    /** 双指切挡/挡位变化上报:宿主写 prefs 并同步设置页 state,
     *  使"用户切过的布局"成为跨会话默认(此前仅内存态,打开照片返回会被
     *  LaunchedEffect(defaultLayout) 强拉回旧默认)。 */
    onLadderChanged: (Int) -> Unit = {},
    /** 网格滚动状态上报(宿主用于底栏滚动降级,P5):离开本页强制回 false。 */
    onScrollingChange: ((Boolean) -> Unit)? = null,
    /**
     * 滚动入场交错(Spring Cascade):滚动**中**新滑入的格子也播入场,
     * 而不是只在首屏/停稳时播。默认关(setting: 设置 → 动画 → 网格)。
     */
    springCascade: Boolean = false,
    /**
     * 「回到顶部」悬浮玻璃按钮的跨组件状态(2026-11-09,vc185)。
     * 按钮画在 MainScreen 的采集层之外,本页只往里写"是否出现"、并接它的滚动请求。
     */
    scrollTop: ScrollTopControl = remember { ScrollTopControl() },
) {
    val media by viewModel.media.collectAsState()
    val scanState by viewModel.scanState.collectAsState()

    val permissionGate = rememberMediaPermissionGate()
    val hasAccess = permissionGate.hasAccess
    val context = LocalContext.current

    // 多选模式:系统返回键退出多选而不是退出页面;离开照片页自动清空选择
    if (viewModel.selectionMode) {
        BackHandler { viewModel.clearSelection() }
    }
    DisposableEffect(Unit) {
        onDispose {
            viewModel.clearSelection()
            // 切页时若仍处"滚动中",底栏不得停在降级态
            onScrollingChange?.invoke(false)
        }
    }

    when {
        !hasAccess -> PermissionPrompt(permissionGate)
        scanState == ScanState.LOADING && media.isEmpty() -> CenterHint { Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
            Text("正在扫描照片...")
        } }
        media.isEmpty() -> {
            Column(Modifier.fillMaxSize()) {
                if (permissionGate.partialOnly) {
                    PartialAccessBanner(permissionGate)
                }
                CenterHint {
                    EmptyState(
                        title = "没有找到照片或视频",
                        subtitle = if (permissionGate.partialOnly)
                            "当前仅授权了部分照片，点击「允许全部」后重新进入"
                        else null,
                    )
                }
            }
        }
        else -> {
            // 分页数据流:每个条目 = 一"天块"(≤60 张)。仓库列表变化(删除/扫描)自动重建。
            val lazyDays = viewModel.pagedDays.collectAsLazyPagingItems()
            val dayMeta by viewModel.dayGroups.collectAsState()
    // 滑动选中命中表:多选模式下缩略图注册屏幕矩形,拖选手势按指针位置命中
    val selectionRects = remember { mutableMapOf<String, Rect>() }
    CompositionLocalProvider(LocalSelectionRects provides selectionRects) {
    // 顶栏相关动效状态(作用于内容与顶栏 overlay 两处)。
    // (大标题收缩已改为 graphicsLayer 缩放——原 Animatable+fontSize 方案
    //  滚动中每帧重启动画且触发文本重测量,是全程滚动的固定每帧税,见 P2)
    // 2026-11-06:滚动细分割线(topDivider)整块删除,见 TitleBarOverlay 注释。
    // 大标题收缩进度提供者:gridState 只在网格分支作用域内,由该分支通过
    // SideEffect 注入 lambda;overlay 的 graphicsLayer 内逐帧调用它(读
    // LazyGridState 快照,零重组/零文本重测量)。非网格分支保持常 0(标题不收缩)
    var scrolledFn by remember { mutableStateOf<() -> Boolean>({ false }) }
    var headerCollapseFraction by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var currentDateLabel by remember { mutableStateOf("") }
    var jumpTopAction by remember { mutableStateOf<() -> Unit>({}) }
    val gridBackdrop = rememberLayerBackdrop()
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val isGridScrolled by remember {
        androidx.compose.runtime.derivedStateOf { scrolledFn() }
    }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().layerBackdrop(gridBackdrop)) {
        // 顶栏改为 overlay(见本 Column 之后的 TitleBarOverlay):
        // 内容延伸到顶栏下方,滚入即被"模糊 + 垂直渐变"渐隐(iOS 式)
        if (viewModel.selectionMode) {
                    SelectionTopBar(
                        count = viewModel.selection.size,
                        onCancel = { viewModel.clearSelection() },
                        onSelectAll = { viewModel.selectAll(media) },
                    )
                } else if (permissionGate.partialOnly) {
                    PartialAccessBanner(permissionGate)
                }
                // 布局挡位:初始值来自设置页「照片主页布局」(进程内切换挡位仍被
                // rememberSaveable 保留;冷启动按设置值起)。双指张开 → 更大更少;
                // 双指捏合 → 更小更多;每次手势只动一档
                // 正在打开(转场中)的照片 uri:方格挡用它把该格临时切成 Fit 显示
                var openingUri by remember { mutableStateOf<String?>(null) }
                // 入场动画"已播过"记忆:进程级(切 Tab / 重进照片页都不重播)
                val entranceSeen = EntranceIntro.seen
                // 滚动中默认不播入场(快甩时新组合出来的格子若各自动画,整屏都在淡入);
                // 用 AtomicBoolean 而不是 snapshot 状态——读它不能产生组合依赖,
                // 否则每次快甩都让整屏块重组,与"相位内化"的纪律相反
                val scrollingNow = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
                // 快甩 / 拖动快滚条的"不可观察"镜像(vc159 Spring Cascade 新增):
                // 入场的滚动分支要判断"这次滚动算不算快",但在组合作用域直接读
                // fastScroll / barDragging 会让每个块都订阅它们 —— 一翻转就是整屏块
                // 重组,正是上面那条纪律要避免的。镜像写在这里,读方只读 AtomicBoolean。
                val flingNow = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
                val barDragNow = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
                // 打开照片时的背景推离(2026-11-01 容器转场):卡片飞出的同时网格
                // 轻微缩小 + 压暗,落地/返回时再抬回来——"背景与卡片连续缩放"的观感
                // 来源。幅度压得很克制(0.97),因为网格缩放在共享元素飞行期间是
                // 纯绘制变换,与飞行矩形的几何换算不同步,幅度大了会看出错位。
                val openZoom = remember { Animatable(1f) }
                val openDim = remember { Animatable(1f) }
                var ladderIdx by rememberSaveable {
                    mutableIntStateOf(
                        runCatching {
                            com.galleryai.ui.settings.BottomBarPrefs.defaultLayout(context)
                        }.getOrDefault(DEFAULT_LAYOUT_IDX),
                    )
                }
                val mosaicMode = ladderIdx == 0
                val gridColumns = PHOTO_LAYOUT_LADDER[ladderIdx]
                // 分块粒度跟随挡位:方格挡一行一块(块边界=行边界,"两张就换行"的
                // 分块成因),拼贴挡行对齐 ≤6。VM 据此重建 dayGroups → 分页条目。
                // 挡位同步双向:设置页改默认布局即时下发;双指切挡写回 VM
                LaunchedEffect(defaultLayout) {
                    viewModel.setPhotoLadder(defaultLayout)
                    if (ladderIdx != defaultLayout) ladderIdx = defaultLayout
                }
                LaunchedEffect(ladderIdx) {
                    viewModel.setPhotoLadder(ladderIdx)
                }
                // 切挡锚定:分块随挡位重建、条目索引漂移;记录第一可见块的首图 uri,
                // 新分块就绪后跳回同一张,浏览位置不丢
                var pendingAnchor by remember { mutableStateOf<String?>(null) }
                val scope = rememberCoroutineScope()
                val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                        if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                            // 从查看器返回:背景先抬回原位(与飞回动画同时段)
                            scope.launch {
                                launch { openZoom.animateTo(1f, tween(220, easing = OppoInterpolators.Close)) }
                                launch { openDim.animateTo(1f, tween(220, easing = OppoInterpolators.Close)) }
                            }
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                // 挡位切换动画:反向缩放脉冲 + 淡入,幅度加大保证可感知(谷歌相册式)
                val gridZoom = remember { Animatable(1f) }
                val gridAlpha = remember { Animatable(1f) }
                // 切挡冷却:捏合中手指轻微抬落会被系统拆成两次手势,
                // 450ms 内只允许一次切挡,保证"一个完整动作只切一挡"
                var lastSwitchElapsed by remember { mutableLongStateOf(0L) }

                val gridState = rememberLazyGridState()
                val headerCollapseRangePx = with(LocalDensity.current) { 82.dp.toPx() }
                val headerCollapsePx by remember {
                    androidx.compose.runtime.derivedStateOf {
                        if (gridState.firstVisibleItemIndex > 0) headerCollapseRangePx
                        else gridState.firstVisibleItemScrollOffset.toFloat().coerceAtMost(headerCollapseRangePx)
                    }
                }
                val collapseFraction by remember {
                    androidx.compose.runtime.derivedStateOf {
                        (headerCollapsePx / headerCollapseRangePx).coerceIn(0f, 1f)
                    }
                }
                LaunchedEffect(collapseFraction) {
                    headerCollapseFraction = collapseFraction
                }
                val activeEpochSec by remember(dayMeta) {
                    androidx.compose.runtime.derivedStateOf {
                        if (dayMeta.isEmpty()) 0L
                        else dayMeta[gridState.firstVisibleItemIndex.coerceIn(0, dayMeta.lastIndex)].firstEpochSec
                    }
                }
                val liveDateText by remember {
                    androidx.compose.runtime.derivedStateOf {
                        if (activeEpochSec > 0L) com.galleryai.util.Dates.dayLabel(activeEpochSec) else ""
                    }
                }
                LaunchedEffect(liveDateText) {
                    currentDateLabel = liveDateText
                }
                androidx.compose.runtime.SideEffect {
                    scrolledFn = {
                        gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 8
                    }
                    jumpTopAction = {
                        scope.launch {
                            if (gridState.firstVisibleItemIndex > 60) {
                                gridState.scrollToItem(0)
                            } else {
                                gridState.animateScrollToItem(0)
                            }
                        }
                    }
                }
                // 滚动状态上报(底栏 P5 降级依据):仅边沿变化触发(进入/退出滚动)
                if (onScrollingChange != null) {
                    val reportScrolling = onScrollingChange
                    LaunchedEffect(gridState) {
                        snapshotFlow { gridState.isScrollInProgress }.collect { reportScrolling(it) }
                    }
                }
                // 2026-11-06:「滚动时顶栏下方淡入细分割线」整块移除。
                // 它只在"关闭顶栏模糊"时绘制,且画在 barH+fadeH 处,而实色条只有
                // barH 高 —— 结果是一条悬在空白里的线(用户截图 RGB 234 = 白底叠
                // 8% 黑,与本函数规格完全吻合)。顶栏与内容之间不需要分割线。
                // (大标题收缩改由 titleProgress lambda 在 graphicsLayer 内逐帧读取
                // LazyGridState 快照,不再走 Animatable——零重组/零文本重测量)
                // 切挡锚定落地:dayGroups 重建完成后跳回锚点照片所在的新块
                LaunchedEffect(viewModel.dayGroups) {
                    viewModel.dayGroups.collect { chunks ->
                        val anchor = pendingAnchor ?: return@collect
                        pendingAnchor = null
                        val target = chunks.indexOfFirst { c ->
                            c.items.any { it.uri.toString() == anchor }
                        }
                        if (target >= 0) gridState.scrollToItem(target)
                    }
                }
                // 快速滑动感知(小米相册方案):120ms 内连续两次跨过 ≥2 个 item
                // 判定为快滚——新滑入格子暂缓解码只贴缓存,停稳补齐。
                // 注意:不要"滚动中一律暂缓"(实测更差):model null↔request 翻转会让
                // 整块重组,间歇滑动频繁翻转直接放大成重组风暴(真机 p50 53→109ms);
                // 只有真正连续快甩才值得付翻转成本
                val fastScroll = remember { mutableStateOf(false) }
                var settleWave by remember { mutableStateOf(0) }  // 0=仅近处 1=全部
                // 快滚条拖动状态(白屏优化):拖动中格子发低清请求而非占位,
                // 松手立即补齐(跳过 300ms debounce)——拖动是明确结束信号,无抖动风险
                var barDragging by remember { mutableStateOf(false) }
                // 把两个易变状态镜像进 AtomicBoolean(见顶部 flingNow/barDragNow 注释)
                LaunchedEffect(gridState) {
                    snapshotFlow { fastScroll.value to barDragging }
                        .collect { (fling, drag) ->
                            flingNow.set(fling)
                            barDragNow.set(drag)
                        }
                }
                LaunchedEffect(gridState) {
                    var lastIdx = gridState.firstVisibleItemIndex
                    var lastMs = 0L
                    var strikes = 0
                    snapshotFlow { gridState.firstVisibleItemIndex }.collect { idx ->
                        val now = SystemClock.elapsedRealtime()
                        if (idx != lastIdx) {
                            val dt = now - lastMs
                            strikes = if (dt in 1..120 && abs(idx - lastIdx) >= 2) strikes + 1 else 0
                            if (strikes >= 2) fastScroll.value = true
                            lastIdx = idx
                            lastMs = now
                        }
                    }
                }
                // 交互节拍上报(2026-11-01):构图模型的 ONNX 预热会等"用户停手"再跑
                // (见 CompositionWarmup/InteractionGate)。这里只在滚动开始/结束时打点
                // ——两次打点之间是"手指在动",预热侧就不该抢 CPU。
                LaunchedEffect(gridState) {
                    snapshotFlow { gridState.isScrollInProgress }.collect { scrolling ->
                        // 交互节拍(构图预热让位)+ 入场动画门控(滚动中不播)
                        scrollingNow.set(scrolling)
                        com.galleryai.composition.engine.InteractionGate.markInteraction()
                    }
                }
                // 滚动一开始就取消未完成的预热请求:预热无法被 collectLatest 取消
                // (enqueue 已入 Coil 队列),不主动 dispose 会继续占住解码线程,
                // 让滑动中新格子的解码排队——这是二期预热伤一期手感的根因
                val pendingPrefetch = remember { mutableListOf<coil.request.Disposable>() }
                // 拖动中的低清铺底请求独立成列:上面的"滚动即清"只针对全尺寸预热,
                // 若混装会把拖动中正要用的低清一起清掉(P0-B 的必要配套);
                // 松手时统一 dispose(让位停稳后的全尺寸补齐)
                val pendingLivePrefetch = remember { mutableListOf<coil.request.Disposable>() }
                LaunchedEffect(gridState) {
                    snapshotFlow { gridState.isScrollInProgress }.collect { scrolling ->
                        if (scrolling && pendingPrefetch.isNotEmpty()) {
                            pendingPrefetch.forEach { it.dispose() }
                            pendingPrefetch.clear()
                        }
                    }
                }
                // 退出快滚 300ms debounce + 分两波补齐:近处块(±3)先恢复、
                // 远处块 120ms 后跟进——单帧全量翻转的请求风暴摊平成两个小峰
                LaunchedEffect(gridState) {
                    snapshotFlow { gridState.isScrollInProgress }.collectLatest { scrolling ->
                        if (scrolling) {
                            settleWave = 0
                        } else {
                            delay(300)
                            if (!gridState.isScrollInProgress) {
                                settleWave = 0
                                delay(120)
                                settleWave = 1
                                fastScroll.value = false
                            }
                        }
                    }
                }
                // P1(v3.8.9):快滚条拖动松手 → 跳过 300ms debounce 立即补齐。
                // 独立边沿入口(不掺进上面的 debounce 流,避免"松手后滚动惯性还在"
                // 的中间态把分流标记冲掉);settleWave 写入与上述路径同值幂等。
                // 依据:拖动是明确结束信号,"盲滑间歇停"的翻转风险不存在,
                // 300ms 纯属浪费(《快滚拖动白屏优化方案》P1,尾部白屏 -300ms)
                var everBarDragged = false
                LaunchedEffect(gridState) {
                    snapshotFlow { barDragging }.collect { dragging ->
                        if (dragging) {
                            everBarDragged = true
                        } else if (everBarDragged && !gridState.isScrollInProgress) {
                            everBarDragged = false
                            // 拖动残留的低清请求让位:停稳后全尺寸补齐优先
                            pendingLivePrefetch.forEach { it.dispose() }
                            pendingLivePrefetch.clear()
                            settleWave = 0
                            delay(120)
                            settleWave = 1
                            fastScroll.value = false
                        }
                    }
                }
                // 快滚条可见性:滚动中出现,停止 3s 后隐藏(MIUI hideScrollerBar(3000)
                // 同值);拖动中组件内部自保持
                //
                // ⚠️ 2026-11-06 修"拖动条停留后界面滑不动",两处必须一起改:
                //   ① 删掉原来的「兜底」`LaunchedEffect(scrollerVisible) { if
                //      (!scrollerVisible) barDragging = false }` —— 它会在**手指还按着**
                //      的时候抹掉拖动标记,不是兜底而是肇事者;
                //   ② 自动隐藏延时里跳过拖动中(`if (!barDragging)`)。按住拇指停留
                //      超过 3s 时,旧逻辑照样把 scrollerVisible 置 false,再由①连锁
                //      把 barDragging 抹掉。
                // 真正的手势中断由 FastScroller 的 finally + onDispose 负责复位。
                var scrollerVisible by remember { mutableStateOf(false) }
                LaunchedEffect(gridState.isScrollInProgress) {
                    if (gridState.isScrollInProgress) {
                        scrollerVisible = true
                    } else {
                        delay(3000)
                        if (!barDragging) scrollerVisible = false
                    }
                }
                // 锚定回跳不再需要:条目 = 天,切挡不改变条目数与顺序,
                // gridState 的 firstVisibleItemIndex 天然保持浏览位置

                // 外层唯一一次量宽:方格挡(4/5 列)的固定单元格宽度在这里算好,
                // 各天块直接复用——原先每块一个 BoxWithConstraints(SubcomposeLayout),
                // 滚动中每个新块都触发一次子组合,是照片页滑动掉帧的主因之一
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    val uniformCell =
                        if (gridColumns > 0) (maxWidth - GRID_GAP * (gridColumns - 1)) / gridColumns else 0.dp

                    // 当前可见块下标/块内偏移:拖动条几何换算与补齐分波共用
                    val firstDayIndex by remember {
                        androidx.compose.runtime.derivedStateOf {
                            gridState.firstVisibleItemIndex
                        }
                    }
                    // "某块是否已在视口内"provider(vc160):**只在协程里调用**,不在组合期
                    // 调用——组合期读 layoutInfo 会让每个块订阅布局信息,滚动中每帧重组。
                    // 用途:入场时钟等块真正可见再起跑(预取块既不显示也不绘制)。
                    val chunkVisible = remember(gridState) {
                        { idx: Int ->
                            gridState.layoutInfo.visibleItemsInfo.any { it.index == idx }
                        }
                    }
                    val firstDayOffsetPx by remember {
                        androidx.compose.runtime.derivedStateOf {
                            gridState.firstVisibleItemScrollOffset
                        }
                    }

                    // 滚动相位 provider(remember 一次,identity 恒定 → 格子可跳过):
                    // 0=正常 1=快滚暂缓 2=拖动快滚条低清铺底。语义与旧 fastScrolling/
                    // livePreview 逐字一致;易变状态的读取发生在格子内部的逐格
                    // derivedStateOf 中(见 MediaThumbnail.phaseState),父级组合
                    // 不再因这些翻转而整屏重组。
                    val fastPhaseAt = remember {
                        { idx: Int, _: android.net.Uri ->
                            when {
                                barDragging -> 2
                                fastScroll.value ||
                                    (settleWave == 0 && abs(idx - firstDayIndex) > 12) -> 1
                                else -> 0
                            }
                        }
                    }

                    // 停稳预热 next screen(小米 preloadCellCache 移植)+ 双分辨率分级预热。
                    //
                    // 分级理由(快滚白屏根治):快滚时 MediaThumbnail 对"未命中内存缓存"的
                    // 格子 model=null 只出占位块——快甩 1s 可跨 6~10 个块,单层全尺寸
                    // 预热(±4 块)根本盖不住,越过即白。改为两级:
                    //   ① 低清层(LOW_RES=96px,成本 ~1-2ms/张):覆盖极广(±16 块),
                    //      快滚时命中低清缓存 → 出模糊图而非空白;解码极廉价,可放心多铺。
                    //   ② 全尺寸层:与网格解码尺寸严格一致,只覆盖近处,停稳后精确补齐。
                    // 命中优先级:全尺寸 miss → 退低清(MediaThumbnail 内实现)。
                    //
                    // 时机:250ms(原 600ms)。600ms 是为"让路可见格补齐"设的,但代价是
                    // 停稳后前 0.6s 内再滑动必然白屏。250ms 仍晚于 300ms 停稳 debounce
                    // 启动前的可见格首帧,重叠可接受;分帧 enqueue(8条/16ms)本身也让路。
                    val prefetchSize = if (gridColumns > 0) {
                        with(LocalDensity.current) { uniformCell.toPx() }.toInt().coerceAtLeast(64)
                    } else 512
                    val imageLoader = context.imageLoader
                    LaunchedEffect(gridState, media, dayMeta, prefetchSize) {
                        snapshotFlow { gridState.firstVisibleItemIndex }
                            .collectLatest { idx ->
                                if (dayMeta.isEmpty()) return@collectLatest
                                // 拖动快滚条中(P0-B):不跳过预热,而是只铺"当前视口
                                // ±2 块"的低清——给即将滑入的格子铺底,配合格子侧
                                // livePreview 低清请求形成双保险。范围小(拖动中视口
                                // 每帧在跳,铺多了浪费);节流 120ms(collectLatest 天然
                                // 取消上一批)。盲甩仍走原"跳过→停稳补齐"路径
                                if (barDragging) {
                                    delay(120)
                                    if (!barDragging) return@collectLatest
                                    val dFrom = (idx - 2).coerceAtLeast(0)
                                    val dTo = (idx + 2).coerceAtMost(dayMeta.lastIndex)
                                    for (c in dFrom..dTo) {
                                        dayMeta[c].items.forEach { itm ->
                                            if (!barDragging) return@collectLatest
                                            pendingLivePrefetch += imageLoader.enqueue(
                                                ImageRequest.Builder(context)
                                                    // 必须传 Uri 而非 String:Fetcher 注册的是
                                                    // Factory<Uri>,String 数据会绕过系统缩略图
                                                    // fetcher,落到 Coil 默认链路整原图解码
                                                    // (ImageDecoder ~36ms/张,GC 风暴 = 卡顿根源)
                                                    .data(itm.uri)
                                                    .size(LOW_RES_PREFETCH_PX)
                                                    .crossfade(false)
                                                    .build()
                                            )
                                        }
                                    }
                                    return@collectLatest
                                }
                                if (fastScroll.value) return@collectLatest
                                delay(250)
                                // ① 低清层:远范围铺底(±16 块),成本极低
                                val loFrom = (idx - 16).coerceAtLeast(0)
                                val loTo = (idx + 16).coerceAtMost(dayMeta.lastIndex)
                                // 收集 Uri 对象(不是 toString):见下方 data() 注释
                                val loUris = ArrayList<android.net.Uri>((loTo - loFrom + 1) * 10)
                                for (c in loFrom..loTo) {
                                    dayMeta[c].items.forEach { loUris += it.uri }
                                }
                                loUris.chunked(12).forEach { batch ->
                                    batch.forEach { uri ->
                                        if (gridState.isScrollInProgress) return@collectLatest
                                        pendingPrefetch += imageLoader.enqueue(
                                            ImageRequest.Builder(context)
                                                .data(uri)
                                                .size(LOW_RES_PREFETCH_PX)
                                                .crossfade(false)
                                                // prefetch 参数 → fetcher 走单并发预热队列
                                                .setParameter("prefetch", true, memoryCacheKey = null)
                                                .build()
                                        )
                                    }
                                    delay(16)
                                }
                                // ② 全尺寸层:近范围精确补齐(+1~+12 / -6~0)
                                val start = (idx + 1).coerceAtMost(dayMeta.lastIndex)
                                val end = (idx + 12).coerceAtMost(dayMeta.lastIndex)
                                val back = (idx - 6).coerceAtLeast(0)
                                val uris = ArrayList<android.net.Uri>((end - start + 1 + idx - back) * 10)
                                for (c in start..end) dayMeta[c].items.forEach { uris += it.uri }
                                for (c in back until idx) dayMeta[c].items.forEach { uris += it.uri }
                                // 分帧 enqueue:50+ 请求一次装配是 15ms 级主线程尖刺
                                uris.chunked(8).forEach { batch ->
                                    batch.forEach { uri ->
                                        if (gridState.isScrollInProgress) return@collectLatest
                                        pendingPrefetch += imageLoader.enqueue(
                                            ImageRequest.Builder(context)
                                                .data(uri)
                                                .size(prefetchSize)
                                                .crossfade(false)
                                                .setParameter("prefetch", true, memoryCacheKey = null)
                                                .build()
                                        )
                                    }
                                    delay(16)
                                }
                                pendingPrefetch.removeAll { it.isDisposed }
                            }
                    }
                    // 双指捏合/张开切挡:Initial 阶段消费双指事件,列表滚动不受单指影响。
                    // 每次手势(按下到全部抬指)只切一档;切换带缩放脉冲动画 + 位置锚定。
                    fun onPinch(denser: Boolean) {
                        lastSwitchElapsed = SystemClock.elapsedRealtime()
                        // 锚点先取:分块随挡位重建,条目索引会漂移
                        pendingAnchor = viewModel.dayGroups.value
                            .getOrNull(gridState.firstVisibleItemIndex)
                            ?.items?.firstOrNull()?.uri?.toString()
                        scope.launch {
                            gridAlpha.animateTo(0.06f, tween(70, easing = LinearEasing))
                            ladderIdx = (ladderIdx + if (denser) 1 else -1)
                                .coerceIn(0, PHOTO_LAYOUT_LADDER.lastIndex)
                            com.galleryai.ui.settings.BottomBarPrefs.setDefaultLayout(
                                context, ladderIdx,
                            )
                            onLadderChanged(ladderIdx)
                            if (pendingAnchor != null) {
                                kotlinx.coroutines.withTimeoutOrNull(320) {
                                    androidx.compose.runtime.snapshotFlow { pendingAnchor }
                                        .first { it == null }
                                }
                            }
                            androidx.compose.runtime.withFrameNanos { }
                            gridZoom.snapTo(if (denser) 0.96f else 1.04f)
                            launch {
                                gridZoom.animateTo(1f, tween(240, easing = FastOutSlowInEasing))
                            }
                            gridAlpha.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
                        }
                    }
                        // 【等高占位】分页条目 = 一"天块"(≤6 张,行对齐)。
                        //
                        // 关键:占位高度必须与加载后的真实高度一致。原实现占位只画
                        // 一个 30dp 骨架,而实体块高数百 dp——Paging 翻页时 item 高度
                        // 从 30dp 突变到数百 dp,LazyGrid 需重测量并修正滚动位置,
                        // 期间整个可见区落在"未组合"空档 → **整屏空白**(真机连拍
                        // 实测:快甩 2/8 帧、纯静止 1/6 帧出现 96%+ 空白)。
                        // 该现象与预加载无关,加多少预热都救不了。
                        //
                        // 修复:复用 computeChunkHeightsPx(本就在为快滚条算真实高度),
                        // 占位直接按该块的真实像素高渲染 → 加载前后高度不变,
                        // LazyGrid 无需重测量,整屏空白消失。
                        val gridDensity = LocalDensity.current
                        val dateHeaderPx = with(gridDensity) { DATE_HEADER_HEIGHT.toPx() }  // 与 ChunkSection 的日期头同源
                        val chunkHeightsPx = remember(dayMeta, ladderIdx, maxWidth, dateHeaderPx) {
                            val rowWidthPx = if (gridColumns > 0) {
                                with(gridDensity) { uniformCell.toPx() }
                            } else {
                                with(gridDensity) { maxWidth.toPx() }
                            }
                            computeChunkHeightsPx(
                                chunks = dayMeta,
                                mosaic = gridColumns <= 0,
                                gridColumns = gridColumns,
                                rowWidthPx = rowWidthPx,
                                dateHeaderPx = dateHeaderPx,
                            )
                        }
                        LazyVerticalGrid(
                            state = gridState,
                            columns = GridCells.Fixed(1),
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = gridZoom.value * openZoom.value
                                    scaleY = gridZoom.value * openZoom.value
                                    alpha = gridAlpha.value * openDim.value
                                }
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    awaitFirstDown(
                                        pass = PointerEventPass.Initial,
                                        requireUnconsumed = false,
                                    )
                                    var accum = 1f
                                    var switched = false
                                    do {
                                        val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                        if (event.changes.size >= 2) {
                                            val zoom = event.calculateZoom()
                                            if (zoom != 1f) {
                                                accum *= zoom
                                                // 双指事件在 Initial 消费,子列表不滚动
                                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                                                if (!switched &&
                                                    SystemClock.elapsedRealtime() - lastSwitchElapsed > 450
                                                ) {
                                                    if (accum > 1.35f) { onPinch(false); switched = true }   // 张开 → 更大更少
                                                    else if (accum < 0.74f) { onPinch(true); switched = true } // 捏合 → 更小更多
                                                }
                                            }
                                        }
                                    } while (event.changes.any { it.pressed })
                                }
                            }
                            // 多选滑动选中:长按不抬手继续拖动,划过的格子批量选中;
                            // 贴上/下边缘自动滚动。仅多选模式挂载,平时不参与手势
                            .then(
                                if (viewModel.selectionMode) {
                                    Modifier.selectionDragSelect(
                                        gridState = gridState,
                                        rects = selectionRects,
                                        onHit = { uri -> viewModel.addToSelection(uri) },
                                    )
                                } else {
                                    Modifier
                                }
                            ),
                        // 顶部留出参考图式大标题 + 副标题高度;下划后标题上移隐藏,左侧浮现时间胶囊
                        contentPadding = PaddingValues(
                            start = PAGE_INSET,
                            end = PAGE_INSET,
                            top = if (viewModel.selectionMode) 0.dp else statusBarTop + 114.dp,
                            bottom = 24.dp + extraBottomPadding,
                        ),
                    ) {
                        // 分页条目 = 一"天块"(≤6 张,行对齐):未加载的块渲染轻量骨架占位,
                        // 加载后由 ChunkSection 在组合时逐块打包行——大库不再整表构建。
                        // 占位计数精确(块数首扫即知),快滚条/年份刻度无需等内容。
                        items(
                            count = lazyDays.itemCount,
                            // 稳定 key(天首秒+块首图 uri):删除/增量刷新时未受影响的块
                            // 不换身份,只重组合受影响块(索引 key "d_$it" 会整体漂移,
                            // 删一张照片导致全屏格重组 + animateItem 误判移动)。
                            // 同一天可拆多块(≤6 张行对齐),首图 uri 保证互异。
                            key = { idx ->
                                val c = dayMeta.getOrNull(idx)
                                if (c != null) "d_${c.firstEpochSec}_${c.items.firstOrNull()?.uri}"
                                else "d_i$idx"
                            },
                            // 全部条目同类型:复用组合槽,滑动中免去类型失配的重组
                            contentType = { "chunk" },
                        ) { idx ->
                            // (曾尝试把 fastScrolling 表达式收进逐格 derivedStateOf:
                            //  热态三轮实测 p50 121-150ms 反而差于直读口径的 77ms,
                            //  已回退——per-cell 派生的依赖记录开销超过收益,见
                            //  2026-09-19 晚间测量记录)
                            // 拖动快滚条中(P0 真正的瓶颈):数据源从 Paging 窗口切到
                            // dayMeta 全量内存数据——分页窗口在远距离拖动时必然未覆盖
                            // 目标区域(lazyDays[idx]==null → 空占位 → 白屏 75~100%,
                            // 松手后 Paging 才加载),渲染层任何优化都救不了;
                            // dayMeta 是扫描时构建的全量天分组(高度表 chunkHeightsPx
                            // 本就用它算、索引与 Paging 对齐),拖动中内容即时渲染。
                            //
                            // paged 无条件求值:lazyDays[idx] 的索引访问是 Paging 3 的
                            // 预取信号,拖动中也要持续驱动,否则松手瞬间切回 Paging 时
                            // 目标区域仍未加载(实测残留 ~150ms 空白);两分支都以
                            // dayMeta 兜底,任何时刻都不再出现"数据未到"的空占位。
                            val paged = lazyDays[idx]
                            val chunk = if (barDragging) {
                                dayMeta.getOrNull(idx) ?: paged
                            } else {
                                paged ?: dayMeta.getOrNull(idx)
                            }
                            if (chunk == null) {
                                val hPx = chunkHeightsPx.getOrElse(idx) { 0f }
                                val hDp = with(gridDensity) { hPx.toDp() }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(if (hDp > 0.dp) hDp else 60.dp),
                                )
                            } else {
                                ChunkSection(
                                    chunk = chunk,
                                    ladderIdx = ladderIdx,
                                    uniformCellWidth = uniformCell,
                                    // 网格补位动画(OPPO BaseListItemAnimator,设置页可关):
                                    // 删除后块位移补位 500ms、移除淡出 167ms;fadeInSpec=null
                                    // ——快滚时 Paging 插入的新块必须直出(实测淡入使
                                    // 快滚 janky 0.12%→5.6%,与"网格内直出"原则冲突)
                                    modifier = if (gridPlacement) Modifier.animateItem(
                                        fadeInSpec = null,
                                        placementSpec = tween(500),
                                        fadeOutSpec = tween(167),
                                    ) else Modifier,
                                    // 拼贴行宽 = 网格内容宽(与 computeChunkHeightsPx 的
                                    // rowWidthPx 同源),天尾行按自然宽度渲染时用
                                    mosaicRowWidth = maxWidth,
                                    // 暂缓判定已内化到格子(provider + 逐格派生):
                                    // 距离阈值语义不变——与预热覆盖对齐(+12/-6 与 ±16),
                                    // 超出范围(快甩越过预热边界)才进入暂缓+低清兜底。
                                    fastPhaseAt = fastPhaseAt,
                                    chunkIndex = idx,
                                    chunkVisible = chunkVisible,
                                    openingUri = openingUri,
                                    viewModel = viewModel,
                                    // 打开前记录 uri(该格转场期间切 Fit,与查看器取景一致),
                                    // 转场结束后清除;仅方格挡(4/5 列)受影响,拼贴挡本就原比例
                                    entranceSeen = entranceSeen,
                                    // 入场模式(组合期抖一次,不订阅状态):
                                    //  0 = 不播 · 1 = 全幅(静止时首次出现)· 2 = 轻量(滚动中滑入)
                                    // 快甩/拖动快滚条一律不播:格子正在被高速替换,位移叠加
                                    // 会读成"整屏在抖",也是唯一的必付性能风险点。
                                    // 慢速滚动 + 开关打开时才走轻量档(Spring Cascade)。
                                    entranceAllowed = {
                                        when {
                                            barDragNow.get() || flingNow.get() -> 0
                                            !scrollingNow.get() -> 1
                                            springCascade -> 2
                                            else -> 0
                                        }
                                    },
                                    onOpenViewer = { u, b ->
                                        onOpenViewer(u, b)
                                    },
                                )
                            }
                        }
                        if (media.size >= MediaStoreScanner.HARD_CAP) {
                            item(key = "cap_hint", span = { GridItemSpan(maxLineSpan) }) {
                                Text(
                                    "已加载最近 ${media.size} 项，更早的照片/视频可能未显示",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                )
                            }
                        }
                    }

                    // 顶部未下滑时呈现「照片 + 今日/数量」大标题区(随首段滚动平滑上移淡出)
                    if (!viewModel.selectionMode && collapseFraction < 0.99f) {
                        val apple = com.galleryai.ui.theme.AppleTheme.colors
                        val ladderLabels = remember { listOf("自适应拼贴", "3 列网格", "4 列网格") }
                        Column(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .fillMaxWidth()
                                .graphicsLayer {
                                    translationY = -headerCollapsePx
                                    alpha = (1f - collapseFraction * 1.45f).coerceIn(0f, 1f)
                                }
                                .padding(
                                    top = statusBarTop + 44.dp,
                                    start = CHUNK_EDGE_PAD,
                                    end = CHUNK_EDGE_PAD,
                                ),
                        ) {
                            Text(
                                text = "照片",
                                fontSize = 32.sp,
                                lineHeight = 36.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.6).sp,
                                color = apple.label,
                                maxLines = 1,
                            )
                            Spacer(Modifier.height(5.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                val datePart = currentDateLabel.ifBlank { "全部照片" }
                                val countPart = if (media.isNotEmpty()) "${media.size} 张影像" else "本地图库"
                                Text(
                                    text = "$datePart  |  $countPart",
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = apple.secondaryLabel,
                                    maxLines = 1,
                                    style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                                )
                                Text(
                                    text = "· ${ladderLabels[ladderIdx.coerceIn(0, 2)]}",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = apple.tertiaryLabel,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            val nextDenser = ladderIdx < PHOTO_LAYOUT_LADDER.lastIndex
                                            if (nextDenser) {
                                                onPinch(true)
                                            } else {
                                                lastSwitchElapsed = SystemClock.elapsedRealtime()
                                                pendingAnchor = viewModel.dayGroups.value
                                                    .getOrNull(gridState.firstVisibleItemIndex)
                                                    ?.items?.firstOrNull()?.uri?.toString()
                                                scope.launch {
                                                    gridAlpha.animateTo(0.06f, tween(70, easing = LinearEasing))
                                                    ladderIdx = 0
                                                    com.galleryai.ui.settings.BottomBarPrefs.setDefaultLayout(context, 0)
                                                    onLadderChanged(0)
                                                    if (pendingAnchor != null) {
                                                        kotlinx.coroutines.withTimeoutOrNull(320) {
                                                            androidx.compose.runtime.snapshotFlow { pendingAnchor }
                                                                .first { it == null }
                                                        }
                                                    }
                                                    androidx.compose.runtime.withFrameNanos { }
                                                    gridZoom.snapTo(1.04f)
                                                    launch { gridZoom.animateTo(1f, tween(240, easing = FastOutSlowInEasing)) }
                                                    gridAlpha.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
                                                }
                                            }
                                        }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }

                    // 侧边快滚拖动条(静止隐藏,滚动/按压出现)。
                    // 时间线几何换算(小米 TimelineCluster 移植):每块按真实像素高
                    // (日期头+行数×行高)加权,拇指位置与拖动落点双向换算,拖哪指哪。
                    // chunkHeightsPx / gridDensity / dateHeaderPx 已上移至网格
                    // 前方定义(等高占位与本条共用同一份计算,避免重复求值)。
                    // 拖动条的滚动请求用"单飞"协程:拖动中每帧都会请求跳转,
                    // 若每次都 scope.launch,大量 scrollToItem 互相抢占会让拖动
                    // "跟丢"(实测拖到底只到 37%)。改为新请求先取消旧任务,
                    // 保证永远只有最新一次滚动在执行。
                    var scrollerJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
                    // 拖动中节流调度(P0 关键修正):原实现每块变化都调 scrollToItem,
                    // 而 scrollToItem 是**挂起函数**(内部 awaitLayoutComplete)——
                    // 高频调用时每次请求都被下一次打断、布局永不完成,表现为拖动
                    // 全程整屏空白(实测 75~100%,松手瞬间内容才出现)。
                    // 改用 requestScrollToItem(非挂起,只请求不等待布局,Compose 官方
                    // 为高频滚动场景提供):40ms 节奏下发最新目标,布局自然跟进。
                    // 跟手感:25Hz 位置更新;松手 flush 最终目标保证落点准确。
                    var scrollTarget by remember { mutableStateOf<Pair<Int, Int>?>(null) }
                    LaunchedEffect(Unit) {
                        // 幂等闸:记住上次真正下发过的目标,值没变就不再请求。
                        // 这是"界面滑不动"的**最后一道保险**——即使未来又出现某个
                        // 把 barDragging 卡在 true 的新路径,泵也只会把网格推到目标
                        // 一次,之后用户仍能正常滚动,而不是被每 40ms 拽回原地。
                        var lastPushed: Pair<Int, Int>? = null
                        while (true) {
                            delay(40)
                            // 只在**真正拖动中**泵(2026-11-06)。旧版无条件泵:一旦
                            // scrollTarget 因异常路径残留,就会每 40ms 把网格拽回同一
                            // 位置,表现为"整个界面滑不动、越滑越弹回",只能杀进程。
                            if (!barDragging) {
                                lastPushed = null
                                continue
                            }
                            val target = scrollTarget ?: continue
                            if (target == lastPushed) continue
                            lastPushed = target
                            gridState.requestScrollToItem(target.first, target.second)
                        }
                    }
                    // 松手:立即下发最终目标(拖动结束的落点必须精确)
                    //
                    // ⚠️ 顺序很重要(2026-11-06):**先清 latch 再滚**。scrollToItem 是
                    // MutatorMutex 上的挂起调用,用户一碰网格就会被更高优先级的
                    // UserInput 抢占并抛 CancellationException;旧写法把
                    // `scrollTarget = null` 放在它**之后**,取消即跳过清理 →
                    // latch 永久残留 → 配合上面的 40ms 泵把界面钉死。
                    LaunchedEffect(barDragging) {
                        if (!barDragging) {
                            val target = scrollTarget ?: return@LaunchedEffect
                            scrollTarget = null
                            gridState.scrollToItem(target.first, target.second)
                        }
                    }
                    FastScroller(
                        visible = scrollerVisible,
                        heightsPx = chunkHeightsPx,
                        // 首块下标/偏移由 FastScroller 内部逐帧派生(本作用域不再
                        // 每帧重组,P-波次根治配套)
                        gridState = gridState,
                        viewportPx = constraints.maxHeight.toFloat(),
                        epochAt = { dayMeta[it.coerceIn(0, dayMeta.lastIndex)].firstEpochSec },
                        onScrollTo = { index, offset ->
                            scrollTarget = index to offset
                        },
                        // P0:拖动状态上报(格子侧走低清请求而非占位)
                        onDraggingChange = { barDragging = it },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            // 严格错开顶部 48dp 设置圆钮区域及底部玻璃栏,杜绝重合抢触
                            .padding(top = statusBarTop + 62.dp, bottom = extraBottomPadding + 14.dp),
                    )

                    // 上滑(向回翻)时出现的"回到顶部":按钮本体已搬到 MainScreen 的
                    // 采集层之外(液态玻璃需要 drawBackdrop,不能在本层内自采自),
                    // 这里只做两件事——决定"要不要出现"、接到请求时滚回顶部。
                    var showTopButton by remember { mutableStateOf(false) }
                    var lastFirstIndex by remember { androidx.compose.runtime.mutableIntStateOf(0) }
                    LaunchedEffect(gridState) {
                        androidx.compose.runtime.snapshotFlow { gridState.firstVisibleItemIndex }
                            .collect { idx ->
                                showTopButton = idx > 0 && idx < lastFirstIndex
                                lastFirstIndex = idx
                            }
                    }
                    LaunchedEffect(showTopButton, viewModel.selectionMode) {
                        // 多选模式下底栏换成批量操作,不给"回到顶部"抢位
                        scrollTop.visible = showTopButton && !viewModel.selectionMode
                    }
                    DisposableEffect(Unit) {
                        onDispose { scrollTop.visible = false }
                    }
                    LaunchedEffect(scrollTop.request) {
                        if (scrollTop.request > 0) {
                            showTopButton = false
                            // 远距离一键到顶必须瞬移:animateScrollToItem 会沿途径
                            // 逐项组合上千个条目,主线程秒级卡顿(真机验证);
                            // 近距离(≤60 项)保留平滑动画。
                            if (gridState.firstVisibleItemIndex > 60) {
                                gridState.scrollToItem(0)
                            } else {
                                gridState.animateScrollToItem(0)
                            }
                        }
                    }
                }
                // 多选操作(分享/收藏/删除)已上移到底栏:标准底栏槽位与
                // 悬浮玻璃底栏由 MainScreen 统一承载,带切换动画
            }
        // 顶栏 overlay(最后绘制=最上层,且位于 gridBackdrop 之外):
        // 静止时零色差纯白,内容滚入顶栏下方时开启真高斯模糊毛玻璃 + 细光边
        if (!viewModel.selectionMode) {
            StickyPhotoTopBar(
                dateLabel = currentDateLabel,
                showDateCapsule = headerCollapseFraction >= 0.52f,
                statusBarTop = statusBarTop,
                scrolled = headerCollapseFraction >= 0.35f || isGridScrolled,
                backdrop = gridBackdrop,
                blurEnabled = titleBlur,
                onJumpTop = jumpTopAction,
                onOpenSettings = onOpenSettings,
            )
        }
        // 底部渐进模糊:内容沉到悬浮底栏下方时逐级加糊,避免底栏上沿出现硬切线。
        // 与顶栏同一套 gridBackdrop 采样,不加额外采集层。
        // 自适应握持开着时底栏可能滑到侧边,底部这一条模糊带就对不上了,所以关掉。
        if (!viewModel.selectionMode && !adaptiveGrip && bottomFade) {
            BottomProgressiveBlur(
                backdrop = gridBackdrop,
                tint = MaterialTheme.colorScheme.background,
            )
        }
        }
        }
        }
    }
}

@Composable
private fun CenterHint(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun PartialAccessBanner(gate: MediaPermissionGate) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Text(
                "仅显示已授权的部分照片和视频",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { gate.requestFullAccess() }) {
                Text("允许全部", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun PermissionPrompt(gate: MediaPermissionGate) {
    val context = LocalContext.current
    // 首次未询问时 shouldShowRationale 也是 false,与"永久拒绝"无法区分;
    // 用"至少点过一次授权"来消除误判,避免一进来就劝用户去系统设置
    var askedOnce by rememberSaveable { mutableStateOf(false) }
    CenterHint {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                miPhotos(false),
                contentDescription = null,
                modifier = Modifier.size(64.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(16.dp))
            Text("需要相册访问权限来浏览照片和视频")
            Spacer(Modifier.height(16.dp))
            Button(onClick = {
                askedOnce = true
                gate.requestFullAccess()
            }) {
                Text("授予权限")
            }
            if (askedOnce && gate.permanentlyDenied) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "授权弹窗已被系统禁用，请到系统设置中手动开启",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.fromParts("package", context.packageName, null))
                    )
                }) {
                    Text("去系统设置")
                }
            }
        }
    }
}


/**
 * 贴顶悬浮控制栏：
 * - 处于页面顶部时左侧保持空白（让位于下方展开的「照片 + 今日/数量」大标题），仅右上角显示「设置」按钮；
 * - 向下滑动越过标题区后，左侧平滑浮现液态玻璃时间胶囊（实时随当前照片日期变化，点击返回顶部）；
 * - 内容滚入顶部下方时叠加轻柔状态栏保护渐变，右上「设置」始终与右侧拖动条错开。
 */
@Composable
private fun StickyPhotoTopBar(
    dateLabel: String,
    showDateCapsule: Boolean,
    statusBarTop: Dp,
    scrolled: Boolean,
    backdrop: com.kyant.backdrop.Backdrop?,
    blurEnabled: Boolean,
    onJumpTop: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val apple = com.galleryai.ui.theme.AppleTheme.colors
    val glassBackdrop = if (blurEnabled) backdrop else null
    val scrimAlpha by animateFloatAsState(
        targetValue = if (scrolled) 1f else 0f,
        animationSpec = tween(220),
        label = "photoTopScrimAlpha",
    )

    Box(modifier = Modifier.fillMaxWidth()) {
        if (scrimAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(statusBarTop + 56.dp)
                    .background(
                        Brush.verticalGradient(
                            0.0f to apple.background.copy(alpha = 0.78f * scrimAlpha),
                            0.55f to apple.background.copy(alpha = 0.34f * scrimAlpha),
                            1.0f to Color.Transparent,
                        ),
                    ),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = statusBarTop + 4.dp, start = 14.dp, end = 14.dp)
                .height(44.dp),
        ) {
            AnimatedVisibility(
                visible = showDateCapsule && dateLabel.isNotBlank(),
                enter = fadeIn(tween(200)) + scaleIn(initialScale = 0.88f, animationSpec = tween(220)) +
                    slideInVertically(tween(200)) { -it / 3 },
                exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.90f, animationSpec = tween(140)),
                modifier = Modifier.align(Alignment.CenterStart),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(36.dp)
                        .then(
                            com.galleryai.ui.components.appleGlassModifier(
                                backdrop = glassBackdrop,
                                shape = com.kyant.shapes.Capsule(),
                                shadowRadius = 10.dp,
                            ),
                        )
                        .clip(com.kyant.shapes.Capsule())
                        .clickable(onClick = onJumpTop)
                        .padding(horizontal = 15.dp),
                ) {
                    AnimatedContent(
                        targetState = dateLabel,
                        transitionSpec = {
                            (fadeIn(tween(180)) + slideInVertically(tween(180)) { it / 3 }) togetherWith
                                (fadeOut(tween(120)) + slideOutVertically(tween(120)) { -it / 3 })
                        },
                        label = "stickyPhotoDateLabel",
                    ) { label ->
                        Text(
                            text = label,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.2).sp,
                            color = apple.label,
                            maxLines = 1,
                            style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                }
            }

            com.galleryai.ui.components.AppleGlassCircleButton(
                onClick = onOpenSettings,
                backdrop = glassBackdrop,
                visualSize = 36.dp,
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "设置",
                    tint = apple.label,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

/**
 * 底部渐进模糊（progressive blur）。
 *
 * ## 做法
 * 不用「多片不同半径叠加」——那样每片的糊度是常数，片与片的交界必然是台阶（真机实测 5 片时
 * 能数出 4 条横线）。改成：**每层只采样一次，用 DstIn 渐变遮罩把这一层从透明抹到不透明**，
 * 于是同一层内部糊度连续变化（透明度连续 → 与下方的清晰内容连续混合），没有任何接缝。
 * 叠两层不同半径（轻糊盖大半段、重糊只盖底部）来逼近「越往下越糊」的曲线。
 *
 * ## 成本
 * 每层一次 backdrop 采样，共 2 次；采样区域就是该层高度。
 *
 * 采样层与顶栏共用 [gridBackdrop]，不额外引入 RenderNode 采集，避免自我递归。
 */
@Composable
private fun BottomProgressiveBlur(
    backdrop: com.kyant.backdrop.Backdrop?,
    tint: Color,
    modifier: Modifier = Modifier,
    height: Dp = 88.dp,
) {
    if (backdrop == null) return
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        // 轻糊层：覆盖悬浮底栏上方一小段，保留照片主体与色彩透出，支撑真玻璃折射质感
        BlurBand(
            backdrop = backdrop,
            tint = tint,
            tintAlpha = 0.02f,
            radius = 6.dp,
            modifier = Modifier.fillMaxWidth().height(height),
        )
        // 重糊层：仅贴底部 52%，低泛白遮蔽，让底栏背后照片色彩可自然折射透光
        BlurBand(
            backdrop = backdrop,
            tint = tint,
            tintAlpha = 0.06f,
            radius = 16.dp,
            modifier = Modifier.fillMaxWidth().height(height * 0.52f),
        )
    }
}

/**
 * 单层模糊带：[radius] 固定，通过 [BlendMode.DstIn] 的竖直渐变把这一层从透明抹到不透明，
 * 层内过渡连续，因此没有台阶。
 */
@Composable
private fun BlurBand(
    backdrop: com.kyant.backdrop.Backdrop,
    tint: Color,
    tintAlpha: Float,
    radius: Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawBackdrop(
                backdrop = backdrop,
                shape = { RectangleShape },
                effects = { blur(radius.toPx()) },
                highlight = null,
                shadow = null,
                innerShadow = null,
                onDrawSurface = {
                    if (tintAlpha > 0f) drawRect(tint.copy(alpha = tintAlpha))
                },
            )
            .drawWithContent {
                drawContent()
                // 顶部全透明、底部全不透明：与下层清晰内容连续混合
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.45f to Color.Black.copy(alpha = 0.25f),
                        1f to Color.Black,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
    )
}
