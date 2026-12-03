package com.galleryai.data.ocr

import android.content.Context
import android.net.Uri
import com.galleryai.composition.util.ImageUtils
import com.galleryai.data.db.OcrDao
import com.galleryai.data.db.OcrTextEntity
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
 * OCR 全文索引器(小米相册"搜照片里的文字"的等价实现)。
 *
 * 小米用 Lucene + IKAnalyzer 建离线全文索引、增量条件 `flag=0`;
 * 本实现同思路但轻量化:**端侧 ML Kit 中文识别**逐张提字 → Room 表存
 * `mediaUri → text`,检索时 LIKE 命中(库规模上万级足够),省掉 Lucene 依赖。
 *
 * 索引策略(对齐小米"增量建索引"):启动时跳过已索引 uri,只处理增量;
 * 分批(6 张/批 + 120ms 间隔)温和跑在 IO 线程,进度实时上报;
 * 识别为空也落库(标记已处理,避免每次重扫纯风景照)。
 */
@Singleton
class OcrIndexer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val ocrDao: OcrDao,
) {
    private val _status = MutableStateFlow(OcrStatus())
    val status: StateFlow<OcrStatus> = _status.asStateFlow()

    @Volatile
    private var running = false

    /** 由媒体列表驱动启动(媒体变化后再次调用会自动补增量)。 */
    fun start(scope: CoroutineScope, uris: List<String>) {
        if (running || uris.isEmpty()) return
        running = true
        scope.launch(Dispatchers.IO) {
            var recognizer: TextRecognizer? = null
            try {
                val indexed = ocrDao.allIndexedUris().toHashSet()
                val todo = uris.filterNot { it in indexed }
                _status.value = OcrStatus(running = true, done = indexed.size, total = uris.size)
                if (todo.isEmpty()) return@launch
                recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
                var done = indexed.size
                for (batch in todo.chunked(6)) {
                    for (u in batch) {
                        runCatching { indexOne(recognizer, u) }
                        done++
                    }
                    _status.value = OcrStatus(running = true, done = done, total = uris.size)
                    delay(120)
                }
            } catch (_: Throwable) {
                // 索引失败不致命:搜索自动降级为"已索引部分可用"
            } finally {
                runCatching { recognizer?.close() }
                running = false
                _status.value = OcrStatus(running = false, done = _status.value.done, total = uris.size)
            }
        }
    }

    /** 单张:识别 → 落库(空文本也落库,标记已处理)。 */
    private suspend fun indexOne(recognizer: TextRecognizer, uri: String) {
        val bmp = ImageUtils.loadBitmap(context, Uri.parse(uri), maxSize = 1280) ?: run {
            ocrDao.upsert(OcrTextEntity(uri, "", System.currentTimeMillis()))
            return
        }
        val text = try {
            recognizer.process(InputImage.fromBitmap(bmp, 0)).awaitTask()
                .text.replace(Regex("\\s+"), " ").trim()
        } finally {
            bmp.recycle()
        }
        ocrDao.upsert(OcrTextEntity(uri, text, System.currentTimeMillis()))
    }
}

/** ML Kit Task → 挂起(免引入 kotlinx-coroutines-play-services 依赖)。 */
private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}
