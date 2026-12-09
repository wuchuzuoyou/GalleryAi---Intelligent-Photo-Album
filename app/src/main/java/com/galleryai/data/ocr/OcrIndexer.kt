package com.galleryai.data.ocr

import android.content.Context
import android.net.Uri
import com.galleryai.composition.util.ImageUtils
import com.galleryai.data.MediaStoreScanner
import com.galleryai.data.MediaType
import com.galleryai.data.db.MediaIndexDao
import com.galleryai.data.db.OcrDao
import com.galleryai.data.db.OcrFtsDao
import com.galleryai.data.db.OcrTextEntity
import com.galleryai.data.search.SearchTokenizer
import com.galleryai.data.search.mediaFingerprint
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** OCR 索引进度(UI 可订阅;与打标进度同风格)。 */
data class OcrStatus(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
)

/**
 * OCR 全文索引器(FTS4 + 中文分词升级版):
 *
 * 1. **持久化在全局 Repository 作用域运行**,不再绑定 SearchViewModel(页面退出不再中断);
 * 2. **双表协同**: 识别文本写入 `ocr_text` 用于摘要展示,同时以 `SearchTokenizer` 切分的
 *    CJK Unigram + Bigram + ASCII Token 写入 SQLite `ocr_fts` 倒排索引,并将
 *    `media_index_state.ocrDone = 1` 与文件指纹一并落盘;
 * 3. **优先级调度**: 截图 / Pictures 目录与最新照片优先入库,用户能最快搜到刚截的图;
 * 4. **平滑回填**: 若检测到 `ocr_fts` 条目少于历史非空 `ocr_text` (如升级首启),后台自动补建 FTS4 索引。
 */
@Singleton
class OcrIndexer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val ocrDao: OcrDao,
    private val ocrFtsDao: OcrFtsDao,
    private val mediaIndexDao: MediaIndexDao,
) {
    private val _status = MutableStateFlow(OcrStatus())
    val status: StateFlow<OcrStatus> = _status.asStateFlow()

    @Volatile
    private var running = false

    /** 由媒体列表驱动启动(应在 @Singleton 作用域调用,避免页面销毁中断)。 */
    fun start(scope: CoroutineScope, items: List<MediaStoreScanner.MediaItem>) {
        if (running || items.isEmpty()) return
        running = true
        scope.launch(Dispatchers.IO) {
            var recognizer: TextRecognizer? = null
            var totalImages = 0
            try {
                backfillFtsIfNeeded()

                val images = items.filter { it.mediaType == MediaType.IMAGE }
                totalImages = images.size
                val doneUris = HashSet<String>().apply {
                    addAll(mediaIndexDao.ocrDoneUris())
                    addAll(ocrDao.allIndexedUris())
                }

                // 截图与近期图片优先识别,命中体验更好
                val todo = images
                    .filter { it.uri.toString() !in doneUris }
                    .sortedWith(
                        compareByDescending<MediaStoreScanner.MediaItem> {
                            it.bucketName.contains("Screenshot", ignoreCase = true) ||
                                it.bucketName.contains("截屏")
                        }.thenByDescending { it.sortTs },
                    )

                val alreadyDone = (totalImages - todo.size).coerceAtLeast(0)
                if (todo.isEmpty()) {
                    _status.value = OcrStatus(running = false, done = totalImages, total = totalImages)
                    return@launch
                }

                _status.value = OcrStatus(running = true, done = alreadyDone, total = totalImages)
                recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
                var done = alreadyDone
                for (batch in todo.chunked(6)) {
                    for (item in batch) {
                        runCatching { indexOne(recognizer, item) }
                        done++
                    }
                    _status.value = OcrStatus(running = true, done = done, total = totalImages)
                    delay(90)
                }
            } catch (_: Throwable) {
                // 索引失败不致命:搜索自动降级为已索引部分
            } finally {
                runCatching { recognizer?.close() }
                running = false
                _status.value = OcrStatus(running = false, done = _status.value.done, total = totalImages)
            }
        }
    }

    /** 兼容旧 v4 升级或缺失场景:为已有非空 ocr_text 回填 ocr_fts 分词倒排表。 */
    private suspend fun backfillFtsIfNeeded() {
        val nonEmptyCount = ocrDao.nonEmptyCount()
        if (nonEmptyCount <= 0) return
        if (ocrFtsDao.count() >= nonEmptyCount) return
        for (row in ocrDao.allNonEmpty()) {
            val tokens = SearchTokenizer.tokenizeForIndex(row.text)
            if (tokens.isNotBlank()) {
                ocrFtsDao.upsertTokens(row.mediaUri, tokens)
            }
        }
    }

    /** 单张:识别 → ocr_text + ocr_fts + media_index_state.ocrDone。 */
    private suspend fun indexOne(recognizer: TextRecognizer, item: MediaStoreScanner.MediaItem) {
        val uriStr = item.uri.toString()
        val fp = mediaFingerprint(item.displayName, item.size, item.sortTs)
        val now = System.currentTimeMillis()
        val bmp = ImageUtils.loadBitmap(context, item.uri, maxSize = 1280) ?: run {
            ocrDao.upsert(OcrTextEntity(uriStr, "", now))
            mediaIndexDao.markOcrDone(uriStr, fp, now)
            return
        }
        val text = try {
            recognizer.process(InputImage.fromBitmap(bmp, 0)).awaitTask()
                .text.replace(Regex("\\s+"), " ").trim()
        } finally {
            bmp.recycle()
        }
        ocrDao.upsert(OcrTextEntity(uriStr, text, now))
        val tokens = SearchTokenizer.tokenizeForIndex(text)
        if (tokens.isNotBlank()) {
            ocrFtsDao.upsertTokens(uriStr, tokens)
        }
        mediaIndexDao.markOcrDone(uriStr, fp, now)
    }
}

/** ML Kit Task → 挂起(免引入 kotlinx-coroutines-play-services 依赖)。 */
private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}
