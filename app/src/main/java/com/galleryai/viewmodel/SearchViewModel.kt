package com.galleryai.viewmodel

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galleryai.data.MediaRepository
import com.galleryai.data.MediaStoreScanner.MediaItem
import com.galleryai.data.MediaType
import com.galleryai.data.db.LabelCount
import com.galleryai.data.db.LabelDao
import com.galleryai.data.db.MediaIndexDao
import com.galleryai.data.db.OcrDao
import com.galleryai.data.db.OcrFtsDao
import com.galleryai.data.db.OcrTextEntity
import com.galleryai.data.db.SearchHistoryDao
import com.galleryai.data.db.SearchHistoryEntity
import com.galleryai.data.ocr.OcrIndexer
import com.galleryai.data.ocr.OcrStatus
import com.galleryai.data.search.SearchFacet
import com.galleryai.data.search.SearchQueryParser
import com.galleryai.data.search.SearchSynonyms
import com.galleryai.data.search.SearchTokenizer
import com.galleryai.data.tagging.LabelingProgress
import com.galleryai.data.tagging.LabelingStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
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

/** 单条命中([note] 为 OCR 命中片段 / EXIF 参数 / 语义标签等附加说明)。 */
data class SearchHit(val item: MediaItem, val note: String? = null)

/** 分区结果(多条件组合为统一排序分区;单词查询按最高置信度主源去重分区)。 */
data class SearchSection(val id: String, val title: String, val hits: List<SearchHit>)

/**
 * 深度重构后的端侧多维检索引擎：
 *
 * 1. **阶段式硬过滤**：优先剥离自然语言时间范围（去年/上个月/近7天/近30天/具体月份）与结构化分面
 *    （RAW / UltraRAW / 收藏 / 视频 / 照片），大幅缩小候选集合；
 * 2. **多词严格交集 (AND)**：剩余自由词逐词并发检索，各词必须同时命中至少一个源，解决旧版
 *    "多词只会各自独立出结果、无法交叉筛选" 的问题；
 * 3. **FTS4 中文分词 + 同义词扩展 + EXIF**：
 *    - OCR 走 `ocr_fts` CJK Unigram/Bigram 倒排索引 + 词频摘要；
 *    - 语义标签走中英文同义词扩展 (`SearchSynonyms`)；
 *    - 摄影参数支持焦段 (`23mm`/`35mm`/`85mm`)、光圈 (`f/1.8`)、机型、ISO、`RAW`/`UltraRAW`；
 * 4. **相关度打分 + 跨源去重**：每张照片仅在最高置信度主源出现一次，数量统计准确不重样。
 */
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repository: MediaRepository,
    private val labelDao: LabelDao,
    private val historyDao: SearchHistoryDao,
    private val ocrDao: OcrDao,
    private val ocrFtsDao: OcrFtsDao,
    private val mediaIndexDao: MediaIndexDao,
    labelingProgress: LabelingProgress,
    ocrIndexer: OcrIndexer,
) : ViewModel() {

    var query by mutableStateOf("")
        private set
    var sections by mutableStateOf<List<SearchSection>>(emptyList())
        private set
    var suggestions by mutableStateOf<List<String>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set

    /** 结果类型过滤:null = 全部,否则仅显示照片/视频。 */
    var resultFilter by mutableStateOf<MediaType?>(null)
        private set

    fun setFilter(type: MediaType?) {
        resultFilter = type
    }

    val resultCount: Int
        get() = sections.sumOf { sec ->
            if (resultFilter == null) sec.hits.size
            else sec.hits.count { it.item.mediaType == resultFilter }
        }

    val topLabels: StateFlow<List<LabelCount>> = labelDao.topLabels(40)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val recentSearches: StateFlow<List<String>> = historyDao.recent(12)
        .map { list -> list.map { it.query } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val labelingStatus: StateFlow<LabelingStatus> = labelingProgress.status
    val ocrStatus: StateFlow<OcrStatus> = ocrIndexer.status

    var indexedCount by mutableIntStateOf(0)
        private set
    var ocrCount by mutableIntStateOf(0)
        private set
    var exifCount by mutableIntStateOf(0)
        private set
    var totalCount by mutableIntStateOf(0)
        private set

    val guideWords: StateFlow<List<String>> =
        combine(topLabels, repository.media) { labels, media ->
            val now = LocalDate.now()
            val timeWords = listOf(
                "近7天",
                "近30天",
                "${now.year}年",
                "上个月",
                "UltraRAW",
            )
            val albumWords = media.map { it.bucketName }
                .filter { it.isNotBlank() }
                .distinct()
                .take(5)
            val labelWords = labels.take(6).map { if (it.labelZh.isNotBlank()) it.labelZh else it.label }
            (timeWords + albumWords + labelWords).distinct().take(16)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            labelingStatus.collect { refreshCounts() }
        }
        viewModelScope.launch {
            ocrStatus.collect { refreshCounts() }
        }
        viewModelScope.launch {
            repository.media.collect { media ->
                if (media.isNotEmpty()) refreshCounts()
            }
        }
    }

    fun onQueryChange(newQuery: String) {
        query = newQuery
        searchJob?.cancel()
        resultFilter = null
        updateSuggestions(newQuery)
        if (newQuery.isBlank()) {
            sections = emptyList()
            searching = false
            refreshCounts()
            return
        }
        searchJob = viewModelScope.launch {
            searching = true
            delay(DEBOUNCE_MS)
            val trimmed = newQuery.trim()
            sections = runSearch(trimmed)
            searching = false
            recordSearch(trimmed)
        }
    }

    fun onSuggestionClick(suggestion: String) = onQueryChange(suggestion)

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

    /** 立即唤醒后台增量补全（AI 识图 + EXIF + OCR），不再仅限夜间充电idle。 */
    fun triggerImmediateIndex() {
        repository.triggerImmediateIndexing()
    }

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
            runCatching {
                val total = repository.media.value.count { it.mediaType == MediaType.IMAGE }
                val labelDone = maxOf(mediaIndexDao.labelDoneCount(), labelDao.distinctLabeledCount())
                val ocrDone = maxOf(mediaIndexDao.ocrDoneCount(), ocrDao.indexedCount())
                val exifDone = mediaIndexDao.exifDoneCount()
                totalCount = total
                indexedCount = labelDone.coerceAtMost(total)
                ocrCount = ocrDone.coerceAtMost(total)
                exifCount = exifDone.coerceAtMost(total)
            }
        }
    }

    /** 实时输入联想：围绕末尾输入词推荐标签 / 相册 / 时间表达式 / 焦段 / 分面过滤词。 */
    private fun updateSuggestions(rawInput: String) {
        if (rawInput.isBlank()) {
            suggestions = emptyList()
            return
        }
        val trailingSpace = rawInput.last().isWhitespace()
        val trimmed = rawInput.trim()
        val parts = trimmed.split(Regex("\\s+"))
        val prefix = if (trailingSpace) "$trimmed " else if (parts.size > 1) parts.dropLast(1).joinToString(" ") + " " else ""
        val activeToken = if (trailingSpace) "" else parts.last()

        val albumNames = repository.media.value.asSequence().map { it.bucketName }.filter { it.isNotBlank() }.distinct().take(12).toList()
        val labelWords = topLabels.value.take(18).map { if (it.labelZh.isNotBlank()) it.labelZh else it.label }
        val basePool = (listOf(
            "近7天", "近30天", "上个月", "去年", "RAW", "UltraRAW", "收藏", "视频",
            "14mm", "23mm", "35mm", "50mm", "85mm",
        ) + labelWords + albumNames + recentSearches.value).distinct()

        val usedLower = parts.mapTo(HashSet()) { it.lowercase() }
        suggestions = basePool
            .asSequence()
            .filter { cand ->
                cand.lowercase() !in usedLower &&
                    (activeToken.isEmpty() || cand.contains(activeToken, ignoreCase = true))
            }
            .map { cand -> "$prefix$cand".trim() }
            .filter { !it.equals(trimmed, ignoreCase = true) }
            .distinct()
            .take(8)
            .toList()
    }

    // ───────────────────────── 检索引擎 ─────────────────────────

    private enum class MatchSource(val id: String, val sectionTitle: String, val priority: Int) {
        OCR("ocr", "照片里的文字", 0),
        EXIF("exif", "拍摄参数 (EXIF)", 1),
        ALBUM("album", "相册匹配", 2),
        LABEL("label", "画面内容", 3),
        DATE("time", "日期记录", 4),
        FILE("file", "文件名", 5),
    }

    private data class TermHit(
        val score: Float,
        val source: MatchSource,
        val note: String?,
    )

    private suspend fun runSearch(rawQ: String): List<SearchSection> = withContext(Dispatchers.IO) {
        val media = repository.media.value
        if (media.isEmpty()) return@withContext emptyList()

        val parsed = SearchQueryParser.parse(rawQ)
        val needExifStateMap = SearchFacet.RAW in parsed.facets || SearchFacet.ULTRA_RAW in parsed.facets
        val exifMap = if (needExifStateMap) {
            mediaIndexDao.allStates().associateBy { it.mediaUri }
        } else {
            emptyMap()
        }
        val favorites = if (SearchFacet.FAVORITES in parsed.facets) repository.favoriteIds.value else emptySet()

        // 1) 硬过滤阶段：时间窗 + 结构化分面
        val candidates = media.filter { item ->
            val tsMs = item.sortTs * 1000
            if (parsed.timeRange != null && (tsMs < parsed.timeRange.startMs || tsMs >= parsed.timeRange.endMs)) {
                return@filter false
            }
            val uriStr = item.uri.toString()
            for (facet in parsed.facets) {
                val ok = when (facet) {
                    SearchFacet.VIDEO -> item.mediaType == MediaType.VIDEO
                    SearchFacet.IMAGE -> item.mediaType == MediaType.IMAGE
                    SearchFacet.FAVORITES -> uriStr in favorites
                    SearchFacet.RAW -> (exifMap[uriStr]?.isRaw == 1) || item.displayName.endsWith(".dng", ignoreCase = true)
                    SearchFacet.ULTRA_RAW -> exifMap[uriStr]?.isUltraRaw == 1
                }
                if (!ok) return@filter false
            }
            true
        }

        if (candidates.isEmpty()) return@withContext emptyList()

        // 2) 纯时间/纯分面查询（无剩余自由词）
        if (parsed.freeTerms.isEmpty()) {
            val parts = buildList {
                parsed.timeRange?.let { add(it.label) }
                parsed.facets.forEach { f ->
                    add(
                        when (f) {
                            SearchFacet.RAW -> "RAW"
                            SearchFacet.ULTRA_RAW -> "UltraRAW"
                            SearchFacet.VIDEO -> "视频"
                            SearchFacet.IMAGE -> "照片"
                            SearchFacet.FAVORITES -> "我的收藏"
                        },
                    )
                }
            }
            if (parts.isEmpty()) return@withContext emptyList()
            val hits = candidates.map { item ->
                val state = exifMap[item.uri.toString()]
                val badge = if (state != null && state.focalLengthMm.isNotBlank()) {
                    listOf(state.cameraModel, state.focalLengthMm, state.aperture).filter { it.isNotBlank() }.take(2).joinToString(" · ")
                } else null
                SearchHit(item, note = badge)
            }
            return@withContext listOf(SearchSection("filtered", parts.joinToString(" · "), hits))
        }

        val candidateByUri = candidates.associateBy { it.uri.toString() }
        val dateKeys = dateKeysFor(candidates)

        // 3) 多词独立召回再严格交集 (AND)
        val perTermResults: List<Map<String, TermHit>> = parsed.freeTerms.map { term ->
            searchSingleTerm(term, candidates, candidateByUri, dateKeys)
        }

        val intersectedUris = perTermResults.first().keys.toMutableSet()
        for (i in 1 until perTermResults.size) {
            intersectedUris.retainAll(perTermResults[i].keys)
        }
        if (intersectedUris.isEmpty()) return@withContext emptyList()

        // 4) 综合评分与跨源去重展示
        val isCombo = parsed.freeTerms.size > 1 || parsed.timeRange != null || parsed.facets.isNotEmpty()
        data class RankedItem(val item: MediaItem, val score: Float, val bestSource: MatchSource, val note: String?)

        val ranked = intersectedUris.mapNotNull { uriStr ->
            val item = candidateByUri[uriStr] ?: return@mapNotNull null
            val termHits = perTermResults.mapNotNull { it[uriStr] }
            val totalScore = termHits.sumOf { it.score.toDouble() }.toFloat()
            val dominant = termHits.maxBy { it.score }
            val combinedNote = if (isCombo) {
                termHits.mapNotNull { it.note }.distinct().take(2).joinToString(" · ").ifBlank { null }
            } else {
                dominant.note
            }
            RankedItem(item, totalScore, dominant.source, combinedNote)
        }.sortedWith(compareByDescending<RankedItem> { it.score }.thenByDescending { it.item.sortTs })

        if (isCombo) {
            val titleParts = buildList {
                parsed.timeRange?.let { add(it.label) }
                parsed.facets.forEach {
                    add(
                        when (it) {
                            SearchFacet.RAW -> "RAW"
                            SearchFacet.ULTRA_RAW -> "UltraRAW"
                            SearchFacet.VIDEO -> "视频"
                            SearchFacet.IMAGE -> "照片"
                            SearchFacet.FAVORITES -> "收藏"
                        },
                    )
                }
                add(parsed.freeTerms.joinToString(" + "))
            }
            return@withContext listOf(
                SearchSection(
                    id = "combo",
                    title = "综合命中 · ${titleParts.joinToString(" · ")}",
                    hits = ranked.map { SearchHit(it.item, it.note) },
                ),
            )
        }

        // 单词检索：每个媒体条仅归入其最高得分的主源分区,彻底消除多区重复计数
        ranked.groupBy { it.bestSource }
            .entries
            .sortedBy { it.key.priority }
            .map { (src, group) ->
                val title = if (src == MatchSource.ALBUM || src == MatchSource.LABEL) {
                    "${src.sectionTitle} · ${parsed.freeTerms.first()}"
                } else {
                    src.sectionTitle
                }
                SearchSection(
                    id = src.id,
                    title = title,
                    hits = group.map { SearchHit(it.item, it.note) },
                )
            }
    }

    private suspend fun searchSingleTerm(
        term: String,
        candidates: List<MediaItem>,
        candidateByUri: Map<String, MediaItem>,
        dateKeys: Map<Uri, List<String>>,
    ): Map<String, TermHit> = coroutineScope {
        val variants = SearchSynonyms.expand(term)
        val bestPerUri = HashMap<String, TermHit>()

        fun record(uri: String, hit: TermHit) {
            val prev = bestPerUri[uri]
            if (prev == null || hit.score > prev.score) {
                bestPerUri[uri] = hit
            }
        }

        val ocrJob = async {
            val ftsUris = LinkedHashSet<String>()
            val likeRows = LinkedHashMap<String, OcrTextEntity>()
            for (v in variants) {
                SearchTokenizer.buildFtsMatchQuery(v)?.let { ftsQ ->
                    runCatching { ocrFtsDao.searchMatch(ftsQ) }.getOrNull()?.let { uris ->
                        uris.filter { it in candidateByUri }.forEach { ftsUris.add(it) }
                    }
                }
                runCatching { ocrDao.search(v) }.getOrNull()?.forEach { row ->
                    if (row.mediaUri in candidateByUri) likeRows[row.mediaUri] = row
                }
            }
            val needFetch = (ftsUris - likeRows.keys).toList()
            for (chunk in needFetch.chunked(400)) {
                ocrDao.byUris(chunk).forEach { row -> likeRows[row.mediaUri] = row }
            }
            likeRows.values.mapNotNull { row ->
                val matchedV = variants.firstOrNull { row.text.contains(it, ignoreCase = true) } ?: term
                val count = countOccurrences(row.text.lowercase(), matchedV.lowercase()).coerceAtLeast(1)
                val base = if (matchedV.equals(term, ignoreCase = true)) 125f else 95f
                val score = base + (count - 1).coerceAtMost(5) * 6f
                row.mediaUri to TermHit(score, MatchSource.OCR, snippet(row.text, matchedV))
            }
        }

        val exifJob = async {
            val out = ArrayList<Pair<String, TermHit>>()
            for (v in variants) {
                val rows = runCatching { mediaIndexDao.searchExif(v) }.getOrDefault(emptyList())
                for (row in rows) {
                    if (row.mediaUri !in candidateByUri) continue
                    val isDirect = v.equals(term, ignoreCase = true)
                    val exactFocalOrModel = row.focalLengthMm.equals(v, ignoreCase = true) ||
                        row.cameraModel.contains(v, ignoreCase = true)
                    val score = (if (exactFocalOrModel) 115f else 95f) + (if (isDirect) 5f else -10f)
                    val note = listOf(row.cameraModel, row.focalLengthMm, row.aperture, row.iso)
                        .filter { it.isNotBlank() }
                        .take(2)
                        .joinToString(" · ")
                        .ifBlank { null }
                    out += row.mediaUri to TermHit(score, MatchSource.EXIF, note)
                }
            }
            out
        }

        val labelJob = async {
            val out = ArrayList<Pair<String, TermHit>>()
            for (v in variants) {
                val rows = runCatching { labelDao.searchScored(v) }.getOrDefault(emptyList())
                for (row in rows) {
                    if (row.mediaUri !in candidateByUri) continue
                    val direct = v.equals(term, ignoreCase = true)
                    val score = 70f * row.confidence + (if (direct) 18f else 0f)
                    val labelText = row.labelZh.ifBlank { row.label }
                    out += row.mediaUri to TermHit(score, MatchSource.LABEL, labelText)
                }
            }
            out
        }

        val localJob = async {
            val out = ArrayList<Pair<String, TermHit>>()
            for (item in candidates) {
                val uriStr = item.uri.toString()
                for (v in variants) {
                    if (item.bucketName.contains(v, ignoreCase = true)) {
                        val exact = item.bucketName.equals(v, ignoreCase = true)
                        out += uriStr to TermHit(if (exact) 108f else 85f, MatchSource.ALBUM, item.bucketName)
                        break
                    }
                }
                if (dateKeys[item.uri]?.any { k -> k.contains(term, ignoreCase = true) } == true) {
                    out += uriStr to TermHit(65f, MatchSource.DATE, null)
                }
                for (v in variants) {
                    if (item.displayName.contains(v, ignoreCase = true)) {
                        out += uriStr to TermHit(55f, MatchSource.FILE, null)
                        break
                    }
                }
            }
            out
        }

        ocrJob.await().forEach { (u, h) -> record(u, h) }
        exifJob.await().forEach { (u, h) -> record(u, h) }
        labelJob.await().forEach { (u, h) -> record(u, h) }
        localJob.await().forEach { (u, h) -> record(u, h) }
        bestPerUri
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

    /** OCR 命中片段:忽略大小写定位关键词前后各取若干字。 */
    private fun snippet(text: String, q: String, radius: Int = 14): String {
        val idx = text.indexOf(q, ignoreCase = true)
        if (idx < 0) return text.take(radius * 2)
        val start = (idx - radius).coerceAtLeast(0)
        val end = (idx + q.length + radius).coerceAtMost(text.length)
        return (if (start > 0) "…" else "") + text.substring(start, end) +
            (if (end < text.length) "…" else "")
    }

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
        private const val DEBOUNCE_MS = 220L
    }
}
