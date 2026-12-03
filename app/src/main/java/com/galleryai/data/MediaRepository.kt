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
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.galleryai.data.db.FavoriteDao
import com.galleryai.data.db.FavoriteEntity
import com.galleryai.data.db.LabelDao
import com.galleryai.data.tagging.LabelingWorker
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

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) = scheduleRefresh()
    }

    /** 幂等启动:首次进入全量扫描,之后靠 ContentObserver 增量刷新。 */
    fun ensureStarted() {
        if (started) return
        started = true
        registerObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        registerObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        _scanState.value = ScanState.LOADING
        scope.launch {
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
            scheduleLabeling()
        }
    }

    private fun registerObserver(uri: Uri) {
        context.contentResolver.registerContentObserver(uri, true, observer)
    }

    /** §4.3:MediaStore 连发变更先去抖再重扫。 */
    fun scheduleRefresh() {
        if (_scanState.value != ScanState.READY) return
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(DEBOUNCE_MS)
            incrementalRefresh()
        }
    }

    private suspend fun incrementalRefresh() {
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
            }
            watermarks = watermarks.toMutableMap().apply {
                this[MediaType.IMAGE] = imgResult.watermark
                this[MediaType.VIDEO] = vidResult.watermark
            }
            MediaStoreScanner.saveWatermark(context, MediaType.IMAGE, imgResult.watermark)
            MediaStoreScanner.saveWatermark(context, MediaType.VIDEO, vidResult.watermark)
            publish(emptyList(), emptyList(), preMerged = cleaned.sortedByDescending { it.sortTs })
            if (imgResult.items.isNotEmpty()) scheduleLabeling()
        }
    }

    /** 发现新媒体后安排一轮后台打标(链式追加,进行中则排队)。 */
    private fun scheduleLabeling() {
        // 不设电量约束:首次全库索引若等"电量充足"可能迟迟不跑,搜索页会长时间空置
        val request = OneTimeWorkRequestBuilder<LabelingWorker>()
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_LABELING_WORK,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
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

    /** 指定相册内的条目(倒序)。bucket_id 是目录哈希,图片/视频同目录同值。 */
    fun itemsInBucket(bucketId: Long): List<MediaStoreScanner.MediaItem> =
        _media.value.filter { it.bucketId == bucketId }.sortedByDescending { it.sortTs }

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
        private const val UNIQUE_LABELING_WORK = "media_labeling"
    }
}
