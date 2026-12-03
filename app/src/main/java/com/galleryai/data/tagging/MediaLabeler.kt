package com.galleryai.data.tagging

import android.content.Context
import android.net.Uri
import com.galleryai.data.MediaType
import com.galleryai.data.MediaStoreScanner
import com.galleryai.data.db.LabelDao
import com.galleryai.data.db.LabelEntity
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ML Kit 离线图像标注器(bundled 模型,无需网络):
 * 对尚未打标的图片做全库/增量索引,写入 Room labels 表。
 * 只处理静态图片;视频首帧打标成本高,暂不支持。
 * 进度实时写入 [LabelingProgress] 供 UI 展示。
 */
@Singleton
class MediaLabeler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val labelDao: LabelDao,
    private val dictionary: LabelDictionary,
    private val progress: LabelingProgress,
) {
    private val labeler by lazy { ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS) }

    /**
     * 对 [all] 里未打标过(或 [force] 重打)的图片打标。
     * 返回本次处理的数量。
     */
    suspend fun indexImages(
        all: List<MediaStoreScanner.MediaItem>,
        force: Boolean = false,
    ): Int {
        val images = all.filter { it.mediaType == MediaType.IMAGE }
        val tagged = if (force) emptySet() else labelDao.taggedUris().toSet()
        val targets = images.filter { it.uri.toString() !in tagged }
        if (targets.isEmpty()) return 0

        var done = 0
        progress.update(done, targets.size)
        try {
            for (item in targets) {
                val labels = labelOne(item.uri)
                if (labels.isNotEmpty()) {
                    labelDao.insertAll(labels)
                }
                done++
                progress.update(done, targets.size)
            }
        } finally {
            progress.finished()
        }
        return targets.size
    }

    private suspend fun labelOne(uri: Uri): List<LabelEntity> {
        return try {
            val image = InputImage.fromFilePath(context, uri)
            val result = labeler.process(image).await()
            val now = System.currentTimeMillis()
            result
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
        } catch (_: Exception) {
            // 损坏/不支持的图片直接跳过
            emptyList()
        }
    }

    companion object {
        private const val MIN_CONFIDENCE = 0.5f
        private const val MAX_LABELS = 5
    }
}
