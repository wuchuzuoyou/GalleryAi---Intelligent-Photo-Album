package com.galleryai.viewmodel

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.cachedIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galleryai.data.AlbumBucket
import com.galleryai.data.MOSAIC_ROW_TARGET
import com.galleryai.data.MediaRepository
import com.galleryai.data.MediaStoreScanner.MediaItem
import com.galleryai.data.ScanState
import com.galleryai.data.packMosaicRows
import com.galleryai.data.PHOTO_LAYOUT_COLUMNS
import com.galleryai.util.Dates
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 照片页按天分页的一个分页条目:某"天"的一个块(≤ [CHUNK_SIZE] 张,
 *  且块边界与拼贴行对齐——绝不把一行拆到两个块,见 groupToChunks)。
 *  只有每天的第一块带日期标签(label != null);每天最后一块 isDayEnd=true
 *  (天尾行按自然宽度渲染,不拉伸铺满,同谷歌相册)。
 *  为什么按块而不是按天:最老的一天可能有上千张照片,按天分页时
 *  DaySection 会一次性组合整天全部缩略图,拖到列表底部即卡死(真机实测)。 */
data class MediaChunk(
    val label: String?,
    val firstEpochSec: Long,
    val items: List<MediaItem>,
    val isDayEnd: Boolean = false,
    /**
     * **当天**总张数(2026-11-08 日期头附注用)。只有每天第一块(带 label 的那块)
     * 有值,其余块为 0 —— 块是按行对齐切的,单块最多 6 张,块内数量不是用户
     * 关心的量级;标签只在首块出现,所以取值口径天然一致。
     */
    val dayCount: Int = 0,
    /** 拼贴模式下预计算的每行张数(按天 DP + 错缝重排后的真实行边界,供渲染与快滚条共用)。 */
    val rowSizes: List<Int> = emptyList(),
)

/** 每个分页条目最多包含的照片数。
 *  块越大,滑动进入视口时 LazyGrid 一次性组合的缩略图越多,单帧组合尖刺
 *  越明显(60→20→10 的历史调整均因此);vc48 真机诊断确认"冷启动首轮
 *  卡顿=新块组合"后,再降到 6:单帧组合量再 -40%,代价只是分页条目变多
 *  (条数仍是 thousands 级,分页开销可忽略)。拼贴行最多 3 张,
 *  行对齐分块下块大小为 3~6 张。 */
private const val CHUNK_SIZE = 6

private fun groupToChunks(items: List<MediaItem>, ladder: Int): List<MediaChunk> {
    if (items.isEmpty()) return emptyList()
    val out = mutableListOf<MediaChunk>()
    var dayBuf = mutableListOf<MediaItem>()
    var dayStart = Long.MIN_VALUE
    var dayLabel: String? = null

    fun flushDay() {
        if (dayBuf.isEmpty()) return
        // 行对齐分块(v3.6.1/v3.6.2):块边界绝不切在行中间——行跨 LazyGrid
        // 条目在结构上不可能,块尾短行 = "很多只有两张就换行"的分块成因。
        // 方格挡:一行 = cols 张,一块 = 恰好一行(块尾短行归零);
        // 拼贴挡:按目标行宽打包,块 ≤6。
        //
        // ⚠️ 列数必须取自 [PHOTO_LAYOUT_COLUMNS],**不能**再硬编码:
        // 这里曾写 `chunked(if (ladder == 1) 4 else 5)`,而 v4.7.0 之后
        // PHOTO_LAYOUT_LADDER = [-1, 3, 4](1=3 列、2=4 列)。分块按 4/5、
        // 渲染按 3/4 → 每块尾部多一行"1 张 + 大片空白"(2026-11-06 截图反馈)。
        val cols = PHOTO_LAYOUT_COLUMNS.getOrElse(ladder) { PHOTO_LAYOUT_COLUMNS.last() }
        val isMosaic = cols <= 0
        val rows: List<List<MediaItem>> = if (isMosaic) {
            packMosaicRows(dayBuf, MOSAIC_ROW_TARGET)
        } else {
            dayBuf.chunked(cols)
        }
        // 方格挡的块上限 = 列数(即"一块恰好一行");用 rows.maxOf 会在天尾短行
        // 变小时把块上限也压低,反而拆出不必要的小块。
        val maxChunk = if (isMosaic) CHUNK_SIZE else cols
        val dayChunks = mutableListOf<MediaChunk>()
        var buf = mutableListOf<MediaItem>()
        var rowSizesBuf = mutableListOf<Int>()
        for (row in rows) {
            if (buf.isNotEmpty() && buf.size + row.size > maxChunk) {
                dayChunks += MediaChunk(
                    label = dayLabel,
                    firstEpochSec = buf.first().sortTs,
                    items = buf.toList(),
                    dayCount = if (dayLabel != null) dayBuf.size else 0,
                    rowSizes = if (isMosaic) rowSizesBuf.toList() else emptyList(),
                )
                buf = mutableListOf()
                rowSizesBuf = mutableListOf()
                dayLabel = null   // 日期标签只挂每天第一块
            }
            buf += row
            rowSizesBuf += row.size
        }
        if (buf.isNotEmpty()) {
            dayChunks += MediaChunk(
                label = dayLabel,
                firstEpochSec = buf.first().sortTs,
                items = buf.toList(),
                dayCount = if (dayLabel != null) dayBuf.size else 0,
                rowSizes = if (isMosaic) rowSizesBuf.toList() else emptyList(),
            )
        }
        dayChunks.lastOrNull()?.let { last ->
            dayChunks[dayChunks.lastIndex] = last.copy(isDayEnd = true)
        }
        out += dayChunks
        dayBuf = mutableListOf()
        dayLabel = null
    }

    for (item in items) {
        // 天边界检查:新一天先收尾上一天(行对齐分块按天进行)
        if (dayStart == Long.MIN_VALUE || !Dates.sameDay(dayStart, item.sortTs)) {
            flushDay()
            dayStart = item.sortTs
            dayLabel = Dates.dayLabel(item.sortTs)
        }
        dayBuf += item
    }
    flushDay()
    return out
}

/**
 * 天切片分页源:一个分页条目 = 一"天"。天数在首扫后即固定,
 * 配合 Page.itemsBefore/itemsAfter 提供精确占位计数——
 * 照片页条目总数一开始就等于天数,快滚条/年份刻度无需等内容加载。
 */
private class DaySliceSource(private val chunks: List<MediaChunk>) : PagingSource<Int, MediaChunk>() {
    // 快滚条远跳依赖 jumpThreshold,PagingSource 必须显式声明支持跳跃
    override val jumpingSupported: Boolean get() = true

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, MediaChunk> {
        val from = (params.key ?: 0).coerceIn(0, chunks.size)
        val to = (from + params.loadSize).coerceAtMost(chunks.size)
        return LoadResult.Page(
            data = chunks.subList(from, to),
            prevKey = if (from > 0) maxOf(0, from - params.loadSize) else null,
            nextKey = if (to < chunks.size) to else null,
            itemsBefore = from,
            itemsAfter = chunks.size - to,
        )
    }

    override fun getRefreshKey(state: PagingState<Int, MediaChunk>): Int? =
        state.anchorPosition?.let { anchor -> (anchor - 8).coerceAtLeast(0) }
}

/**
 * 媒体库 ViewModel:数据全部来自 MediaRepository 的 StateFlow,
 * 自己不持有状态,只负责触发启动与收藏/删除动作。
 */
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val repository: MediaRepository,
) : ViewModel() {

    val media: StateFlow<List<MediaItem>> = repository.media
    val albums: StateFlow<List<AlbumBucket>> = repository.albums
    val favoriteIds: StateFlow<Set<String>> = repository.favoriteIds
    val scanState: StateFlow<ScanState> = repository.scanState

    /** 照片页布局挡位流(0=拼贴 1=3列 2=4列,v4.7.0 起整体放大一档):
     *  分块粒度随挡位变化。PhotosScreen 在挡位变化时调用 [setPhotoLadder],
     *  dayGroups 据此重建。 */
    private val photoLadder = MutableStateFlow(1)

    fun setPhotoLadder(idx: Int) {
        if (photoLadder.value != idx) photoLadder.value = idx
    }

    /** 全量按"天块"分组(删除/扫描/切挡后重算)。快滚条元数据同源于此。
     *  distinctUntilChanged:MediaChunk/MediaItem 均为 data class(深等值)——
     *  扫描器同内容重发时不再触发下游 Pager 重建/高度表重算(浏览中的 churn 源)。 */
    val dayGroups: StateFlow<List<MediaChunk>> =
        combine(repository.media, photoLadder) { list, ladder ->
            groupToChunks(list, ladder)
        }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * 照片页分页流:每个分页条目 = 一"天块"(≤20 张)。仓库列表变化
     * (删除/增量刷新)自动重建分页。尺寸参数以"块"为单位。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val pagedDays: Flow<PagingData<MediaChunk>> = dayGroups
        .flatMapLatest { chunks ->
            Pager(
                config = PagingConfig(
                    pageSize = 8,
                    // 快跳落地首载量:16 块一次组合的耗时是冷跳顿挫主因,
                    // 减半后落地更快出内容;后续翻页由 prefetch=8 平滑续上
                    initialLoadSize = 8,
                    prefetchDistance = 8,
                    enablePlaceholders = true,
                    jumpThreshold = 48,
                ),
                pagingSourceFactory = { DaySliceSource(chunks) },
            ).flow
        }
        .cachedIn(viewModelScope)

    init {
        repository.ensureStarted()
        repository.loadFavorites()
    }

    fun isFavorite(item: MediaItem): Boolean = repository.isFavorite(item)

    fun toggleFavorite(item: MediaItem) = repository.toggleFavorite(item)

    /** 相册页的"收藏"入口用:内存交集,无额外查询。 */
    fun favoriteItems(): List<MediaItem> = repository.favoriteItems()

    /** 指定相册的条目(bucket_id 是目录哈希,内存过滤即可)。 */
    fun itemsInBucket(bucketId: Long): List<MediaItem> = repository.itemsInBucket(bucketId)

    fun createTrashRequest(item: MediaItem) = repository.createTrashRequest(item)

    fun deleteDirect(item: MediaItem): Boolean = repository.deleteDirect(item)

    /** 删除回收站请求后调用,立即触发一次增量刷新。 */
    fun refresh() = repository.scheduleRefresh()

    // ---- 多选批量操作 ----

    /** 已选中的媒体 uri 集合;非空即处于多选模式。 */
    var selection by mutableStateOf<Set<String>>(emptySet())
        private set

    val selectionMode: Boolean get() = selection.isNotEmpty()

    fun enterSelection(item: MediaItem) {
        val key = item.uri.toString()
        // 已在多选中:长按只追加而非重置——此前 setOf(item) 会把已划选的
        // 整批清掉只剩这一张,多选页里长按起点再滑选等于"从零开始"
        selection = if (selection.isEmpty()) setOf(key) else selection + key
    }

    fun toggleSelection(item: MediaItem) {
        val key = item.uri.toString()
        selection = if (key in selection) selection - key else selection + key
    }

    /** 滑动选中:把 uri 追加进选择(重复调用幂等)。 */
    fun addToSelection(uri: String) {
        selection = selection + uri
    }

    fun selectAll(items: List<MediaItem>) {
        selection = items.mapTo(HashSet()) { it.uri.toString() }
    }

    fun clearSelection() {
        selection = emptySet()
    }

    fun createTrashRequest(items: List<MediaItem>) = repository.createTrashRequest(items)

    fun deleteDirect(items: List<MediaItem>) {
        repository.deleteDirect(items)
        refresh()
    }

    fun addFavorites(items: List<MediaItem>) = repository.addFavorites(items)
}
