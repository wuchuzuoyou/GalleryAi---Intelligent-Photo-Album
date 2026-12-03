package com.galleryai.viewmodel

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galleryai.data.MediaRepository
import com.galleryai.data.MediaType
import com.galleryai.data.MediaStoreScanner.MediaItem
import com.galleryai.data.db.LabelCount
import com.galleryai.data.db.LabelDao
import com.galleryai.data.db.OcrDao
import com.galleryai.data.db.SearchHistoryDao
import com.galleryai.data.db.SearchHistoryEntity
import com.galleryai.data.ocr.OcrIndexer
import com.galleryai.data.ocr.OcrStatus
import com.galleryai.data.tagging.LabelingProgress
import com.galleryai.data.tagging.LabelingStatus
import com.galleryai.ui.search.TimeQuery
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import javax.inject.Inject

/** 单条命中([note] 为 OCR 命中片段等附加说明)。 */
data class SearchHit(val item: MediaItem, val note: String? = null)

/** 分区结果(对齐小米 SectionedResultProcessor 的"按源分区"展示)。 */
data class SearchSection(val id: String, val title: String, val hits: List<SearchHit>)

/**
 * 本地搜索——小米相册"多源搜索框架"的等价简化实现:
 * 一次查询**并发发往多个检索源**,各源独立出结果,再按分区合并展示。
 *
 * 源(按展示优先级):
 * 1. 照片里的文字(OCR 全文,端侧识别 + Room 检索)   ← 小米 Lucene+OCR 方案的等价物
 * 2. 时间(自然语言时间表达:去年/上个月/3月/2024年,含"08-12"这类日期串)
 * 3. 相册名 · 4. 文件名 · 5. 照片内容(ML Kit 语义标签) · 6. 类型(视频/照片)
 *
 * 时间表达可与其它词组合("去年 海边"):时间词剥离后,剩余词继续走其它源。
 */
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repository: MediaRepository,
    private val labelDao: LabelDao,
    private val historyDao: SearchHistoryDao,
    private val ocrDao: OcrDao,
    labelingProgress: LabelingProgress,
    private val ocrIndexer: OcrIndexer,
) : ViewModel() {

    var query by mutableStateOf("")
        private set
    var sections by mutableStateOf<List<SearchSection>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set

    /** 结果类型过滤:null = 全部,否则仅显示照片/视频(叠加在各分区内)。 */
    var resultFilter by mutableStateOf<MediaType?>(null)
        private set

    fun setFilter(type: MediaType?) {
        resultFilter = type
    }

    /** 命中总数(所有分区,应用类型过滤后)。 */
    val resultCount: Int
        get() = sections.sumOf { sec ->
            if (resultFilter == null) sec.hits.size
            else sec.hits.count { it.item.mediaType == resultFilter }
        }

    /** 高频标签 chips(中英文+数量),按使用量排序。 */
    val topLabels: StateFlow<List<LabelCount>> = labelDao.topLabels(40)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 最近搜索(搜索日志),按时间倒序。 */
    val recentSearches: StateFlow<List<String>> = historyDao.recent(12)
        .map { list -> list.map { it.query } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 后台打标进度(索引未完成时提示搜索结果不完整)。 */
    val labelingStatus: StateFlow<LabelingStatus> = labelingProgress.status

    /** OCR 文字索引进度("照片里的文字"可搜范围)。 */
    val ocrStatus: StateFlow<OcrStatus> = ocrIndexer.status

    /** 语义索引覆盖:已打标 / 已 OCR / 总数。 */
    var indexedCount by mutableIntStateOf(0)
        private set
    var ocrCount by mutableIntStateOf(0)
        private set
    var totalCount by mutableIntStateOf(0)
        private set

    /** 引导词(小米 GuideWord 思路):按当前时间动态生成 + 相册名 + 高频标签。 */
    val guideWords: StateFlow<List<String>> =
        combine(topLabels, repository.media) { labels, media ->
            val now = LocalDate.now()
            val timeWords = buildList {
                add("${now.year}年")
                add("${now.year - 1}年")
                add("上个月")
                add("${now.monthValue}月")
            }
            val albumWords = media.map { it.bucketName }
                .filter { it.isNotBlank() }
                .distinct()
                .take(6)
            val labelWords = labels.take(8).map { if (it.labelZh.isNotBlank()) it.labelZh else it.label }
            (timeWords + albumWords + labelWords).distinct().take(16)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var searchJob: Job? = null

    init {
        // 打标批次结束后刷新索引计数
        viewModelScope.launch {
            labelingStatus.collect { if (!it.running) refreshCounts() }
        }
        viewModelScope.launch {
            ocrStatus.collect { refreshOcrCount() }
        }
        // OCR 索引:媒体就绪即增量启动(跳过已索引;新照片自动补)
        viewModelScope.launch {
            repository.media.collect { media ->
                if (media.isNotEmpty()) {
                    ocrIndexer.start(viewModelScope, media.map { it.uri.toString() })
                }
            }
        }
    }

    fun onQueryChange(newQuery: String) {
        query = newQuery
        searchJob?.cancel()
        resultFilter = null
        if (newQuery.isBlank()) {
            sections = emptyList()
            searching = false
            refreshCounts()
            return
        }
        searchJob = viewModelScope.launch {
            searching = true
            delay(DEBOUNCE_MS)
            sections = runSearch(newQuery.trim())
            searching = false
            recordSearch(newQuery.trim())
        }
    }

    fun onLabelChipClick(chip: LabelCount) {
        val keyword = if (chip.labelZh != chip.label) chip.labelZh else chip.label
        onQueryChange(keyword)
    }

    fun onHistoryClick(historyQuery: String) = onQueryChange(historyQuery)

    fun deleteHistory(historyQuery: String) {
        viewModelScope.launch(Dispatchers.IO) { historyDao.deleteQuery(historyQuery) }
    }

    fun clearHistory() {
        viewModelScope.launch(Dispatchers.IO) { historyDao.clearAll() }
    }

    /** 写入搜索日志:同词先删再插(置顶),保留最近 30 条。 */
    private fun recordSearch(q: String) {
        if (q.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            historyDao.deleteQuery(q)
            historyDao.insert(SearchHistoryEntity(query = q, searchedAt = System.currentTimeMillis()))
            historyDao.trim()
        }
    }

    private fun refreshCounts() {
        viewModelScope.launch(Dispatchers.IO) {
            val labeled = labelDao.distinctLabeledCount()
            val total = repository.media.value.count { it.mediaType == MediaType.IMAGE }
            indexedCount = labeled
            totalCount = total
        }
    }

    private fun refreshOcrCount() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { ocrCount = ocrDao.indexedCount() }
        }
    }

    // ───────────────────────── 多源并发检索 ─────────────────────────

    private suspend fun runSearch(rawQ: String): List<SearchSection> {
        val media = repository.media.value
        if (media.isEmpty()) return emptyList()
        // 中文输入法常输出全角符号,归一化为半角后再匹配
        val q = rawQ.replace('－', '-').replace('．', '.').replace('／', '/')
        val time = TimeQuery.parse(q)
        // 时间词剥离后的剩余查询词("去年 海边" → "海边");纯时间查询则其它源不参与
        val textQ = time?.rest?.takeIf { it.isNotBlank() }

        return coroutineScope {
            val jobs = buildList {
                add(async { ocrSection(media, textQ) })
                add(async { timeSection(media, q, time) })
                if (textQ != null) {
                    add(async { albumSection(media, textQ) })
                    add(async { fileNameSection(media, textQ) })
                    add(async { labelSection(media, textQ) })
                    add(async { typeSection(media, textQ) })
                }
            }
            jobs.awaitAll().filter { it.hits.isNotEmpty() }
        }
    }

    /** 源 1:OCR 全文(命中数排序,附命中片段)。 */
    private suspend fun ocrSection(media: List<MediaItem>, textQ: String?): SearchSection {
        val id = "ocr"
        if (textQ == null) return SearchSection(id, "照片里的文字", emptyList())
        val hits = withContext(Dispatchers.IO) { ocrDao.search(textQ) }
        if (hits.isEmpty()) return SearchSection(id, "照片里的文字", emptyList())
        val byUri = media.associateBy { it.uri.toString() }
        val scored = hits.mapNotNull { row ->
            val item = byUri[row.mediaUri] ?: return@mapNotNull null
            val count = countOccurrences(row.text, textQ)
            Triple(item, snippet(row.text, textQ), count)
        }.sortedByDescending { it.third }
        return SearchSection(id, "照片里的文字", scored.map { SearchHit(it.first, it.second) })
    }

    /** 源 2:时间——自然语言时间表达优先,其次"08-12"这类日期串匹配。 */
    private suspend fun timeSection(
        media: List<MediaItem>,
        q: String,
        time: TimeQuery.TimeRange?,
    ): SearchSection {
        val id = "time"
        val hits = if (time != null) {
            media.filter { it.sortTs * 1000 >= time.startMs && it.sortTs * 1000 < time.endMs }
                .map { SearchHit(it) }
        } else {
            val dateKeys = dateKeysFor(media)
            media.filter { dateKeys[it.uri]?.any { k -> k.contains(q) } == true }
                .map { SearchHit(it) }
        }
        val title = time?.label ?: "日期"
        return SearchSection(id, title, hits)
    }

    /** 源 3:相册名。 */
    private suspend fun albumSection(media: List<MediaItem>, q: String): SearchSection {
        val hits = media.filter { it.bucketName.contains(q, ignoreCase = true) }.map { SearchHit(it) }
        return SearchSection("album", "相册 · $q", hits)
    }

    /** 源 4:文件名。 */
    private suspend fun fileNameSection(media: List<MediaItem>, q: String): SearchSection {
        val hits = media.filter { it.displayName.contains(q, ignoreCase = true) }.map { SearchHit(it) }
        return SearchSection("file", "文件名 · $q", hits)
    }

    /** 源 5:ML Kit 语义标签(中英文)。 */
    private suspend fun labelSection(media: List<MediaItem>, q: String): SearchSection {
        val uris = withContext(Dispatchers.IO) { labelDao.searchUris(q).toSet() }
        if (uris.isEmpty()) return SearchSection("label", "照片内容", emptyList())
        val hits = media.filter { it.uri.toString() in uris }.map { SearchHit(it) }
        return SearchSection("label", "照片内容 · $q", hits)
    }

    /** 源 6:类型词(视频/照片)。 */
    private suspend fun typeSection(media: List<MediaItem>, q: String): SearchSection {
        val qLower = q.lowercase()
        val hits = when {
            qLower == "视频" || qLower == "video" ->
                media.filter { it.mediaType == MediaType.VIDEO }.map { SearchHit(it) }
            qLower == "照片" || qLower == "图片" || qLower == "photo" ->
                media.filter { it.mediaType == MediaType.IMAGE }.map { SearchHit(it) }
            else -> emptyList()
        }
        return SearchSection("type", "类型 · $q", hits)
    }

    // ───────────────────────── 工具 ─────────────────────────

    private fun countOccurrences(text: String, q: String): Int {
        if (q.isEmpty()) return 0
        var count = 0
        var idx = text.indexOf(q)
        while (idx >= 0) {
            count++
            idx = text.indexOf(q, idx + q.length)
        }
        return count
    }

    /** OCR 命中片段:关键词前后各取若干字,两端加省略号。 */
    private fun snippet(text: String, q: String, radius: Int = 14): String {
        val idx = text.indexOf(q)
        if (idx < 0) return text.take(radius * 2)
        val start = (idx - radius).coerceAtLeast(0)
        val end = (idx + q.length + radius).coerceAtMost(text.length)
        return (if (start > 0) "…" else "") + text.substring(start, end) +
            (if (end < text.length) "…" else "")
    }

    /**
     * 每张照片的拍摄日期候选关键词(多种常见输入格式,查询按子串包含匹配)。
     * media 引用未变时直接复用缓存,避免每次查询全量重算。
     */
    private fun dateKeysFor(media: List<MediaItem>): Map<Uri, List<String>> {
        dateKeysCache?.let { (m, cache) -> if (m === media) return cache }
        val cal = java.util.Calendar.getInstance()
        val out = HashMap<Uri, List<String>>(media.size)
        for (item in media) {
            cal.timeInMillis = item.sortTs * 1000
            val y = cal.get(java.util.Calendar.YEAR)
            val m = cal.get(java.util.Calendar.MONTH) + 1
            val d = cal.get(java.util.Calendar.DAY_OF_MONTH)
            out[item.uri] = listOf(
                "$y",
                "${y}年${m}月", "${y}年${m}月${d}日",
                "%04d年%02d月".format(y, m), "%04d年%02d月%02d日".format(y, m, d),
                "${m}月", "${m}月${d}日", "%02d月%02d日".format(m, d),
                "%04d-%02d-%02d".format(y, m, d),
                "%04d/%02d/%02d".format(y, m, d),
                "%04d.%02d.%02d".format(y, m, d),
            )
        }
        val cache = out.toMap()
        dateKeysCache = media to cache
        return cache
    }

    private var dateKeysCache: Pair<List<MediaItem>, Map<Uri, List<String>>>? = null

    companion object {
        private const val DEBOUNCE_MS = 250L
    }
}
