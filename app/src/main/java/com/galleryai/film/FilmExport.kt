package com.galleryai.film

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.galleryai.hncs.HncsRaw
import java.io.File

/**
 * 成片导出：**4:4:4 JPEG**（不走 `Bitmap.compress`）。
 *
 * 原因（实测，见 `work/film_compare/metrics.json`）：`Bitmap.compress(JPEG, 100)` 由 Skia
 * 输出固定 4:2:0——手机成片与无损参考的最大偏差 p95 11/255、max 143 全部来自色度子采样，
 * 渲染链路本身逐像素一致。换成 4:4:4 后色度不再降采样，成片与参考只差量化噪声。
 *
 * 实现：native 用已链入的 libjpeg-turbo 直接吃 Bitmap 的像素（AndroidBitmap_lockPixels），
 * 写临时文件 → 拷贝进 MediaStore → 删临时文件。全程不在 Java 堆里再拷一份 50MB 像素。
 */
object FilmExport {

    /**
     * 质量：4:4:4 + q100。实测与无损参考的差异 mean 0.46/255、p95 1、max 4（12.6MP 约 20MB）。
     * q96 是 8.4MB / p95 5，q98 是 12MB / p95 3——按"先保证原始效果"取最高档。
     */
    const val QUALITY = 100

    fun saveJpeg444(
        context: Context,
        bitmap: Bitmap,
        displayName: String,
        quality: Int = QUALITY,
    ): Uri? {
        val tmp = File(context.cacheDir, "film_export_${System.currentTimeMillis()}.jpg")
        val encoded = HncsRaw.encodeJpeg444(bitmap, quality, tmp.absolutePath)
        if (!encoded || !tmp.isFile || tmp.length() == 0L) {
            tmp.delete()
            return null
        }
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/GalleryAI",
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val resolver = context.contentResolver
            val uri = resolver.insert(collection, values) ?: return null
            var committed = false
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    tmp.inputStream().use { it.copyTo(out) }
                } ?: return null
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                committed = resolver.update(uri, values, null, null) > 0
                if (committed) uri else null
            } finally {
                if (!committed) runCatching { resolver.delete(uri, null, null) }
            }
        } finally {
            tmp.delete()
        }
    }
}
