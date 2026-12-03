package com.galleryai.data.tagging

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.galleryai.data.MediaStoreScanner
import com.galleryai.data.MediaType
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * 后台打标 Worker:每次运行对未打标的图片做一轮增量索引。
 * 由 MediaRepository 在全量扫描完成/发现新媒体时调度(APPEND 链式)。
 */
@HiltWorker
class LabelingWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val labeler: MediaLabeler,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            // 重新扫一遍图片表——20k 上限下开销可接受,且天然覆盖增量
            // (indexImages 内部按已打标 uri 集合跳过,只处理新增)。
            val scanner = MediaStoreScanner(applicationContext.contentResolver)
            val images = scanner.scanFull(MediaType.IMAGE)
            labeler.indexImages(images.items)
            Result.success()
        } catch (_: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}
