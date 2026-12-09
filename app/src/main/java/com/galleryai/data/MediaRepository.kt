package com.galleryai.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.galleryai.data.db.FavoriteDao
import com.galleryai.data.db.FavoriteEntity
import com.galleryai.data.db.LabelDao
import com.galleryai.data.db.MediaIndexDao
import com.galleryai.data.db.MediaIndexStateEntity
import com.galleryai.data.db.OcrDao
import com.galleryai.data.db.OcrFtsDao
import com.galleryai.data.ocr.OcrIndexer
import com.galleryai.data.search.SearchTokenizer
import com.galleryai.data.search.mediaFingerprint
import com.galleryai.data.tagging.LabelingWorker
import com.galleryai.data.tagging.MediaLabeler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** 相册(按文件夹 bucket 分组) */
data class AlbumBucket(
    val bucketId: Long,
    val name: String,
    val cover: MediaStoreScanner.MediaItem,
    val count: Int,
)

/** 相册页虚拟精选合集 ID（与 MediaStore 真实正/哈希 bucketId 及 ViewerSource -1/-2 区分）。 */
object VirtualBuckets {
    const val RAW = -10L
    const val VIDEOS = -11L
}

enum class ScanState { IDLE, LOADING, READY }

/**
 * 媒体库统一数据门面(@Singleton):
 * - 图片+视频合并的照片流(按日期倒序)
 * - 按文件夹分组的相册
 * - 收藏(Room)
 * - 删除/回收站
 * - ContentObserver 驱动的增量刷新
 *
 * Compose UI 直接订阅这里的 StateFlow;ViewModel 只是薄封装。
 */
@Singleton
class MediaRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val favoriteDao: FavoriteDao,
    private val labelDao: LabelDao,
    private val ocrDao: OcrDao,
    private val ocrFtsDao: OcrFtsDao,
    private val mediaIndexDao: MediaIndexDao,
    private val ocrIndexer: OcrIndexer,
    private val mediaLabeler: MediaLabeler,
) {
    private val scanner = MediaStoreScanner(context.contentResolver)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _media = MutableStateFlow<List<MediaStoreScanner.MediaItem>>(emptyList())
    val media: StateFlow<List<MediaStoreScanner.MediaItem>> = _media.asStateFlow()

    private val _albums = MutableStateFlow<List<AlbumBucket>>(emptyList())
    val albums: StateFlow<List<AlbumBucket>> = _albums.asStateFlow()

    private val _favoriteIds = MutableStateFlow<Set<String>>(emptySet())
    val favoriteIds: StateFlow<Set<String>> = _favoriteIds.asStateFlow()

    private val _scanState = MutableStateFlow(ScanState.IDLE)
    val scanState: StateFlow<ScanState> = _scanState.asStateFlow()

    private var watermarks: Map<MediaType, MediaStoreScanner.ScanWatermark> =
        MediaType.entries.associateWith { MediaStoreScanner.loadWatermark(context, it) }

    private var started = false
    private var debounceJob: Job? = null

    /** 连续扫描失败次数与下次允许重试的时间（指数退避，封顶 30s）。 */
    private var consecutiveFailures = 0
    private var retryAtMs = 0L

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) = scheduleRefresh()
    }

    /** 幂等启动:首次进入全量扫描,之后靠 ContentObserver 增量刷新。 */
    fun ensureStarted() {
        if (started) return
        started = true
        registerObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        registerObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        reload()
    }

    /**
     * 全量重扫。失败不再让进程崩溃：收敛到 [MediaProviderUnavailableException] 后走退避。
     *
     * 2026-12-05：真机（3.8 万条）MediaProvider OOM 重启时，`external_primary` 短暂缺失，
     * 旧代码让异常冒泡到 `scope.launch` → 进程 30 秒内被杀 6 次。这里是止血点。
     */
    private fun reload() {
        _scanState.value = ScanState.LOADING
        scope.launch {
            try {
                val t0 = System.currentTimeMillis()
                val images = scanner.scanFull(MediaType.IMAGE, limit = MediaStoreScanner.HARD_CAP)
                val videos = scanner.scanFull(MediaType.VIDEO, limit = MediaStoreScanner.HARD_CAP)
                watermarks = watermarks.toMutableMap().apply {
                    this[MediaType.IMAGE] = images.watermark
                    this[MediaType.VIDEO] = videos.watermark
                }
                MediaStoreScanner.saveWatermark(context, MediaType.IMAGE, images.watermark)
                MediaStoreScanner.saveWatermark(context, MediaType.VIDEO, videos.watermark)
                publish(images.items, videos.items)
                _scanState.value = ScanState.READY
                consecutiveFailures = 0
                retryAtMs = 0L
                android.util.Log.i(
                    "Media",
                    "scan done: images=${images.items.size} videos=${videos.items.size} " +
                        "elapsed=${System.currentTimeMillis() - t0}ms",
                )
                kickOffIndexing(_media.value, runWorkManager = true)
            } catch (e: Exception) {
                onScanFailure(e, full = true)
            }
        }
    }

    /** 用户手动刷新（UI 上的「重试」）：清空退避与熔断，按当前数据量选择全量或增量。 */
    fun refreshNow() {
        consecutiveFailures = 0
        retryAtMs = 0L
        if (_media.value.isEmpty()) reload() else scope.launch { incrementalRefresh() }
    }

    private fun onScanFailure(e: Exception, full: Boolean = false) {
        consecutiveFailures++
        val backoff = (1000L shl (consecutiveFailures - 1).coerceIn(0, 5)).coerceAtMost(30_000L)
        retryAtMs = System.currentTimeMillis() + backoff
        android.util.Log.w(
            "Media",
            "scan failed (#$consecutiveFailures, full=$full): ${e.javaClass.simpleName}: ${e.message}",
        )
        if (consecutiveFailures >= MAX_SCAN_FAILURES) {
            // 熔断：不再自动重试，避免"崩溃-重启"风暴；等用户手动刷新
            android.util.Log.e("Media", "scan circuit open after $consecutiveFailures failures")
            _scanState.value = ScanState.READY
            return
        }
        scope.launch {
            // +80ms 松弛：retryAtMs 与 delay 同时起算，早几毫秒会被上面那道门挡掉
            delay(backoff + 80)
            if (full && _media.value.isEmpty()) reload() else incrementalRefresh()
        }
    }

    private fun registerObserver(uri: Uri) {
        context.contentResolver.registerContentObserver(uri, true, observer)
    }

    /** §4.3:MediaStore 连发变更先去抖再重扫。 */
    fun scheduleRefresh() {
        if (_scanState.value != ScanState.READY) return
        if (System.currentTimeMillis() < retryAtMs) return
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(DEBOUNCE_MS)
            incrementalRefresh()
        }
    }

    private suspend fun incrementalRefresh() {
        if (System.currentTimeMillis() < retryAtMs) return
        try {
            incrementalRefreshInner()
            consecutiveFailures = 0
            retryAtMs = 0L
        } catch (e: Exception) {
            onScanFailure(e)
        }
    }

    private suspend fun incrementalRefreshInner() {
        val imgResult = scanner.scanIncremental(MediaType.IMAGE, watermarks.getValue(MediaType.IMAGE))
        val vidResult = scanner.scanIncremental(MediaType.VIDEO, watermarks.getValue(MediaType.VIDEO))

        // 合并:新条目在前,按 uri 去重
        val merged = LinkedHashMap<Uri, MediaStoreScanner.MediaItem>()
        (imgResult.items + vidResult.items).forEach { merged[it.uri] = it }
        _media.value.sortedByDescending { it.sortTs }.forEach { item ->
            merged.putIfAbsent(item.uri, item)
        }

        // 清掉已消失/进回收站/重新 pending 的条目
        val existingImages = scanner.existingUris(MediaType.IMAGE, merged.values.filter { it.mediaType == MediaType.IMAGE }.map { it.uri })
        val existingVideos = scanner.existingUris(MediaType.VIDEO, merged.values.filter { it.mediaType == MediaType.VIDEO }.map { it.uri })
        val cleaned = merged.values.filter { it.uri in existingImages || it.uri in existingVideos }

        if (imgResult.items.isNotEmpty() || vidResult.items.isNotEmpty() || cleaned.size != _media.value.size) {
            // 清理孤儿数据:消失的媒体对应的收藏/标签一并删除,防止表无限膨胀
            val currentUris = _media.value.map { it.uri }.toSet()
            val cleanedUris = cleaned.map { it.uri }.toSet()
            val vanished = (currentUris - cleanedUris).map { it.toString() }
            if (vanished.isNotEmpty()) {
                favoriteDao.removeAll(vanished)
                labelDao.removeForUris(vanished)
                ocrDao.removeForUris(vanished)
                ocrFtsDao.deleteByUris(vanished)
                mediaIndexDao.removeForUris(vanished)
            }
            watermarks = watermarks.toMutableMap().apply {
                this[MediaType.IMAGE] = imgResult.watermark
                this[MediaType.VIDEO] = vidResult.watermark
            }
            MediaStoreScanner.saveWatermark(context, MediaType.IMAGE, imgResult.watermark)
            MediaStoreScanner.saveWatermark(context, MediaType.VIDEO, vidResult.watermark)
            publish(emptyList(), emptyList(), preMerged = cleaned.sortedByDescending { it.sortTs })
            if (imgResult.items.isNotEmpty() || vidResult.items.isNotEmpty()) {
                kickOffIndexing(_media.value, runWorkManager = imgResult.items.isNotEmpty())
            }
        }
    }

    /** 手动立即触发增量 AI 识图 + EXIF + OCR 索引补全（用户在搜索页主动点击时使用）。 */
    fun triggerImmediateIndexing() {
        val current = _media.value
        if (current.isEmpty()) return
        scope.launch {
            relinkAndSyncIndexState(current)
            ocrIndexer.start(scope, current)
            launch { mediaLabeler.extractExifBatch(current) }
            mediaLabeler.indexImages(current)
        }
    }

    private fun kickOffIndexing(list: List<MediaStoreScanner.MediaItem>, runWorkManager: Boolean) {
        if (list.isEmpty()) return
        scope.launch {
            relinkAndSyncIndexState(list)
            ocrIndexer.start(scope, list)
            mediaLabeler.extractExifBatch(list)
        }
        if (runWorkManager) scheduleLabeling()
    }

    /**
     * 指纹关联恢复与迁移回填：
     * 1. 为从 v4 迁移过来尚无 `fingerprint` 的记录补齐 `displayName|size|sortTs` 指纹；
     * 2. 若系统升级/媒体重建导致 MediaStore `_id`（即 URI）变化,按指纹把历史
     *    `labels`、`ocr_text`、`ocr_fts`、`media_index_state` 无损迁移到新 URI,避免重复分析。
     */
    private suspend fun relinkAndSyncIndexState(list: List<MediaStoreScanner.MediaItem>) {
        runCatching {
            val byUri = list.associateBy { it.uri.toString() }
            val byFp = HashMap<String, String>(list.size)
            for (item in list) {
                val fp = mediaFingerprint(item.displayName, item.size, item.sortTs)
                byFp.putIfAbsent(fp, item.uri.toString())
            }

            val states = mediaIndexDao.allStates()
            if (states.isEmpty()) return
            val statesByUri = states.associateBy { it.mediaUri }
            val toUpsert = ArrayList<MediaIndexStateEntity>()
            val toRemove = ArrayList<String>()

            for (s in states) {
                val live = byUri[s.mediaUri]
                if (live != null) {
                    if (s.fingerprint.isBlank()) {
                        toUpsert += s.copy(
                            fingerprint = mediaFingerprint(live.displayName, live.size, live.sortTs),
                        )
                    }
                    continue
                }
                if (s.fingerprint.isBlank()) continue
                val newUri = byFp[s.fingerprint] ?: continue
                if (newUri == s.mediaUri) continue

                labelDao.relinkUri(s.mediaUri, newUri)
                ocrDao.relinkUri(s.mediaUri, newUri)
                ocrFtsDao.deleteByUris(listOf(s.mediaUri))
                ocrDao.byUris(listOf(newUri)).firstOrNull()?.takeIf { it.text.isNotBlank() }?.let { ocr ->
                    val tokens = SearchTokenizer.tokenizeForIndex(ocr.text)
                    if (tokens.isNotBlank()) ocrFtsDao.upsertTokens(newUri, tokens)
                }

                val existingNew = statesByUri[newUri]
                val merged = if (existingNew != null) {
                    existingNew.copy(
                        fingerprint = s.fingerprint,
                        labelDone = if (existingNew.labelDone == 1 || s.labelDone == 1) 1 else 0,
                        ocrDone = if (existingNew.ocrDone == 1 || s.ocrDone == 1) 1 else 0,
                        exifDone = if (existingNew.exifDone == 1 || s.exifDone == 1) 1 else 0,
                        cameraModel = existingNew.cameraModel.ifBlank { s.cameraModel },
                        focalLengthMm = existingNew.focalLengthMm.ifBlank { s.focalLengthMm },
                        aperture = existingNew.aperture.ifBlank { s.aperture },
                        iso = existingNew.iso.ifBlank { s.iso },
                        isRaw = if (existingNew.isRaw == 1 || s.isRaw == 1) 1 else 0,
                        isUltraRaw = if (existingNew.isUltraRaw == 1 || s.isUltraRaw == 1) 1 else 0,
                    )
                } else {
                    s.copy(mediaUri = newUri)
                }
                toUpsert += merged
                toRemove += s.mediaUri
            }

            if (toUpsert.isNotEmpty()) {
                toUpsert.chunked(200).forEach { mediaIndexDao.upsertAll(it) }
            }
            if (toRemove.isNotEmpty()) {
                toRemove.chunked(200).forEach { mediaIndexDao.removeForUris(it) }
            }
        }
    }

    /** 发现新媒体后安排一轮后台打标(链式追加,进行中则排队)。 */
    private fun scheduleLabeling() {
        // 2026-12-05：原实现无任何约束、每次进前台 APPEND_OR_REPLACE 再排一次，
        // 亮屏用电池也在跑 ML 推理（发热、与相机争 CPU），且已索引条目重复计算。
        // 现在：只在「充电 + 息屏」时跑；同名任务未完成时保留（KEEP），不重复入队。
        val request = OneTimeWorkRequestBuilder<LabelingWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiresCharging(true)
                    .setRequiresDeviceIdle(true)
                    .build(),
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_LABELING_WORK,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    private fun publish(
        images: List<MediaStoreScanner.MediaItem>,
        videos: List<MediaStoreScanner.MediaItem>,
        preMerged: List<MediaStoreScanner.MediaItem>? = null,
    ) {
        // distinctBy 防御个别 ROM(MIUI 云同步行)返回重复记录,LazyColumn key 要求唯一
        val list = (preMerged ?: (images + videos).sortedByDescending { it.sortTs })
            .distinctBy { it.uri }
        _media.value = list
        _albums.value = list.groupBy { it.bucketId }
            .map { (bucketId, items) ->
                AlbumBucket(
                    bucketId = bucketId,
                    name = items.first().bucketName,
                    cover = items.maxBy { it.sortTs },
                    count = items.size,
                )
            }
            .sortedByDescending { it.cover.sortTs }
    }

    /** 收藏列表对应的媒体条目(收藏可能已被删除,取交集)。 */
    fun favoriteItems(): List<MediaStoreScanner.MediaItem> =
        _media.value.filter { it.uri.toString() in _favoriteIds.value }

    fun isFavorite(item: MediaStoreScanner.MediaItem): Boolean =
        item.uri.toString() in _favoriteIds.value

    fun loadFavorites() {
        scope.launch { _favoriteIds.value = favoriteDao.favoriteIdsOnce().toSet() }
    }

    fun toggleFavorite(item: MediaStoreScanner.MediaItem) {
        val key = item.uri.toString()
        scope.launch {
            if (key in _favoriteIds.value) {
                favoriteDao.remove(key)
                _favoriteIds.value = _favoriteIds.value - key
            } else {
                favoriteDao.add(FavoriteEntity(mediaUri = key, addedAt = System.currentTimeMillis()))
                _favoriteIds.value = _favoriteIds.value + key
            }
        }
    }

    /** 指定相册或虚拟精选合集（RAW / 视频）的条目(倒序)。 */
    fun itemsInBucket(bucketId: Long): List<MediaStoreScanner.MediaItem> = when (bucketId) {
        VirtualBuckets.RAW -> _media.value
            .filter { it.displayName.endsWith(".dng", ignoreCase = true) }
            .sortedByDescending { it.sortTs }
        VirtualBuckets.VIDEOS -> _media.value
            .filter { it.mediaType == MediaType.VIDEO }
            .sortedByDescending { it.sortTs }
        else -> _media.value.filter { it.bucketId == bucketId }.sortedByDescending { it.sortTs }
    }

    /**
     * 回收站请求:返回需要由 Activity 启动的 PendingIntent;
     * 空列表返回 null。
     */
    fun createTrashRequest(item: MediaStoreScanner.MediaItem): PendingIntent? =
        createTrashRequest(listOf(item))

    fun createTrashRequest(items: List<MediaStoreScanner.MediaItem>): PendingIntent? {
        if (items.isEmpty()) return null
        return MediaStore.createTrashRequest(context.contentResolver, items.map { it.uri }, true)
    }

    /** API 26-29 的直接删除(需要 WRITE_EXTERNAL_STORAGE,maxSdk 28)。 */
    fun deleteDirect(item: MediaStoreScanner.MediaItem): Boolean =
        deleteDirect(listOf(item)) > 0

    fun deleteDirect(items: List<MediaStoreScanner.MediaItem>): Int = items.count { item ->
        try {
            context.contentResolver.delete(item.uri, null, null) > 0
        } catch (_: Exception) {
            false
        }
    }

    /** 批量收藏(已收藏的更新时间戳,不取消)。 */
    fun addFavorites(items: List<MediaStoreScanner.MediaItem>) {
        if (items.isEmpty()) return
        scope.launch {
            val now = System.currentTimeMillis()
            val keys = items.map { it.uri.toString() }
            favoriteDao.addAll(items.map { FavoriteEntity(it.uri.toString(), now) })
            _favoriteIds.value = _favoriteIds.value + keys.toSet()
        }
    }

    companion object {
        private const val DEBOUNCE_MS = 500L
        /** 连续失败到这个次数就熔断，等用户手动刷新。 */
        private const val MAX_SCAN_FAILURES = 3
        private const val UNIQUE_LABELING_WORK = "media_labeling"
    }
}
