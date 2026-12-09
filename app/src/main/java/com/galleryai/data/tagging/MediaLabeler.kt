package com.galleryai.data.tagging

import android.content.Context
import android.net.Uri
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import com.galleryai.data.MediaStoreScanner
import com.galleryai.data.MediaType
import com.galleryai.data.db.LabelDao
import com.galleryai.data.db.LabelEntity
import com.galleryai.data.db.MediaIndexDao
import com.galleryai.data.search.mediaFingerprint
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.yield
import java.io.BufferedInputStream
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * ML Kit 离线图像标注器(bundled 模型,无需网络) + 轻量 EXIF 参数提取:
 * - 对尚未打标的图片做增量索引,写入 Room `labels` 与 `media_index_state`；
 * - **关键修复**: 即使图片产生 0 条高置信度标签(夜景/纹理/截图等),也会在
 *   `media_index_state.labelDone = 1` 落盘标记,避免每次更新/重启重复全量重扫。
 * - 同时提供轻量 EXIF 头解析 (`extractExifBatch`),支持焦距/光圈/ISO/机型/RAW 检索。
 */
@Singleton
class MediaLabeler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val labelDao: LabelDao,
    private val mediaIndexDao: MediaIndexDao,
    private val dictionary: LabelDictionary,
    private val progress: LabelingProgress,
) {
    private val labeler by lazy { ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS) }
    private val labelMutex = Mutex()
    private val exifMutex = Mutex()

    /**
     * 对 [all] 里未打标过(或 [force] 重打)的图片打标。
     * 新图优先处理,返回本次实际处理的数量。
     */
    suspend fun indexImages(
        all: List<MediaStoreScanner.MediaItem>,
        force: Boolean = false,
    ): Int {
        if (!labelMutex.tryLock()) return 0
        try {
            val images = all.filter { it.mediaType == MediaType.IMAGE }
            val doneUris = if (force) {
                emptySet()
            } else {
                HashSet<String>().apply {
                    addAll(mediaIndexDao.labelDoneUris())
                    addAll(labelDao.taggedUris())
                }
            }
            val targets = images
                .filter { it.uri.toString() !in doneUris }
                .sortedByDescending { it.sortTs }
            if (targets.isEmpty()) return 0

            var done = 0
            progress.update(done, targets.size)
            try {
                for (item in targets) {
                    val uriStr = item.uri.toString()
                    val fp = mediaFingerprint(item.displayName, item.size, item.sortTs)
                    val labels = labelOne(item.uri)
                    if (labels.isNotEmpty()) {
                        labelDao.insertAll(labels)
                    }
                    // 无论是否产出标签都记录 labelDone=1,彻底消除 0 标签照片重复推理
                    mediaIndexDao.markLabelDone(uriStr, fp, System.currentTimeMillis())
                    done++
                    progress.update(done, targets.size)
                }
            } finally {
                progress.finished()
            }
            return targets.size
        } finally {
            labelMutex.unlock()
        }
    }

    /**
     * 轻量提取 EXIF 拍摄参数 (机型 / 焦距 / 光圈 / ISO / RAW / UltraRAW)。
     * 只读文件头字节,不解码整图,耗时极低。
     */
    suspend fun extractExifBatch(
        all: List<MediaStoreScanner.MediaItem>,
        force: Boolean = false,
    ): Int {
        if (!exifMutex.tryLock()) return 0
        try {
            val images = all.filter { it.mediaType == MediaType.IMAGE }
            val doneUris = if (force) emptySet() else mediaIndexDao.exifDoneUris().toHashSet()
            val targets = images
                .filter { it.uri.toString() !in doneUris }
                .sortedByDescending { it.sortTs }
            if (targets.isEmpty()) return 0

            var processed = 0
            for (batch in targets.chunked(24)) {
                val now = System.currentTimeMillis()
                for (item in batch) {
                    val fp = mediaFingerprint(item.displayName, item.size, item.sortTs)
                    val parsed = readExifSummary(item)
                    mediaIndexDao.updateExif(
                        uri = item.uri.toString(),
                        fingerprint = fp,
                        cameraModel = parsed.cameraModel.orEmpty(),
                        focalLengthMm = parsed.focalLengthMm.orEmpty(),
                        aperture = parsed.aperture.orEmpty(),
                        iso = parsed.iso?.let { "ISO$it" }.orEmpty(),
                        isRaw = if (parsed.isRaw) 1 else 0,
                        isUltraRaw = if (parsed.isUltraRaw) 1 else 0,
                        now = now,
                    )
                    processed++
                }
                yield()
            }
            return processed
        } finally {
            exifMutex.unlock()
        }
    }

    private suspend fun labelOne(uri: Uri): List<LabelEntity> {
        val result = try {
            val image = InputImage.fromFilePath(context, uri)
            labeler.process(image).await()
        } catch (_: Exception) {
            // 部分 DNG / HEIF 无法直接 fromFilePath 解码时,降级走系统缩略图
            val bmp = runCatching {
                context.contentResolver.loadThumbnail(uri, Size(512, 512), null)
            }.getOrNull() ?: return emptyList()
            try {
                labeler.process(InputImage.fromBitmap(bmp, 0)).await()
            } catch (_: Exception) {
                return emptyList()
            } finally {
                bmp.recycle()
            }
        }
        val now = System.currentTimeMillis()
        return result
            .filter { it.confidence >= MIN_CONFIDENCE }
            .take(MAX_LABELS)
            .map { l ->
                LabelEntity(
                    mediaUri = uri.toString(),
                    label = l.text,
                    labelZh = dictionary.zh(l.text),
                    confidence = l.confidence,
                    taggedAt = now,
                )
            }
    }

    private data class ExifSummary(
        val cameraModel: String? = null,
        val focalLengthMm: String? = null,
        val aperture: String? = null,
        val iso: Int? = null,
        val isRaw: Boolean = false,
        val isUltraRaw: Boolean = false,
    )

    private fun readExifSummary(item: MediaStoreScanner.MediaItem): ExifSummary {
        val isRaw = item.displayName.endsWith(".dng", ignoreCase = true)
        var isUltraRaw = false
        var cameraModel: String? = null
        var focalLengthMm: String? = null
        var aperture: String? = null
        var iso: Int? = null

        runCatching {
            context.contentResolver.openInputStream(item.uri)?.use { rawIn ->
                val bis = BufferedInputStream(rawIn, 8192)
                if (isRaw) {
                    bis.mark(8192)
                    val probe = ByteArray(4096)
                    val n = bis.read(probe)
                    if (n > 0) {
                        isUltraRaw = String(probe, 0, n, Charsets.ISO_8859_1)
                            .contains("ultraraw", ignoreCase = true)
                    }
                    bis.reset()
                }
                val exif = ExifInterface(bis)
                val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
                val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
                cameraModel = when {
                    model.isBlank() && make.isBlank() -> null
                    make.isBlank() -> model
                    model.isBlank() -> make
                    model.startsWith(make, ignoreCase = true) -> model
                    else -> "$make $model"
                }?.take(48)

                val focal35 = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
                val focalRaw = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
                focalLengthMm = when {
                    focal35 > 0 -> "${focal35}mm"
                    focalRaw > 0.0 -> "${focalRaw.roundToInt()}mm"
                    else -> null
                }

                val fNum = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0)
                aperture = if (fNum > 0.0) String.format(Locale.US, "f/%.1f", fNum) else null

                iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.toIntOrNull()
                    ?: exif.getAttribute(ExifInterface.TAG_ISO_SPEED)?.toIntOrNull()
            }
        }

        return ExifSummary(
            cameraModel = cameraModel,
            focalLengthMm = focalLengthMm,
            aperture = aperture,
            iso = iso,
            isRaw = isRaw,
            isUltraRaw = isUltraRaw,
        )
    }

    companion object {
        private const val MIN_CONFIDENCE = 0.5f
        private const val MAX_LABELS = 5
    }
}
