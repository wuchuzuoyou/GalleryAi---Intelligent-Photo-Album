package com.galleryai.film

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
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

    /**
     * Ultra HDR（JPEG_R）导出：主图仍走 4:4:4 q100，增益图单独编码后由 [UltraHdrWriter] 拼装。
     *
     * @param gain 半分辨率 RGB 增益图（值 = log(ratio)/ln5 × 255），长度 gw*gh*3
     */
    fun saveUltraHdr444(
        context: Context,
        bitmap: Bitmap,
        gain: ByteArray,
        gw: Int,
        gh: Int,
        displayName: String,
        quality: Int = QUALITY,
        exifSource: Uri? = null,
    ): Uri? {
        val gmPixels = IntArray(gw * gh)
        for (i in 0 until gw * gh) {
            val r = gain[i * 3].toInt() and 0xFF
            val g = gain[i * 3 + 1].toInt() and 0xFF
            val b = gain[i * 3 + 2].toInt() and 0xFF
            gmPixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val gmBmp = Bitmap.createBitmap(gmPixels, gw, gh, Bitmap.Config.ARGB_8888)
        val priTmp = File(context.cacheDir, "film_hdr_pri_${System.currentTimeMillis()}.jpg")
        val gmTmp = File(context.cacheDir, "film_hdr_gm_${System.currentTimeMillis()}.jpg")
        val outTmp = File(context.cacheDir, "film_hdr_out_${System.currentTimeMillis()}.jpg")
        try {
            if (!HncsRaw.encodeJpeg444(bitmap, quality, priTmp.absolutePath)) return null
            // Exif 必须在 assemble 之前写进主图：MPF 的长度/偏移按主图字节数计算，
            // 事后再插 Exif 会让增益图定位整体偏移。
            if (exifSource != null) {
                com.galleryai.composition.util.ImageUtils.inheritExifToFile(
                    context, exifSource, priTmp, bitmap.width, bitmap.height,
                )
            }
            if (!HncsRaw.encodeJpeg444(gmBmp, 90, gmTmp.absolutePath)) return null
            val icc = FilmIcc.of(bitmap)
            val merged = UltraHdrWriter.assemble(priTmp.readBytes(), gmTmp.readBytes(), icc)
            outTmp.writeBytes(merged)
            android.util.Log.i(
                "FilmExport",
                "UltraHDR assembled: primary=${priTmp.length()} gain=${gmTmp.length()} total=${outTmp.length()}",
            )
            // 自检：用系统解码器回读，确认 JPEG_R 被平台识别（hasGainmap 为 false 说明结构不对）
            runCatching {
                val probe = android.graphics.BitmapFactory.decodeFile(outTmp.absolutePath)
                val gm = probe?.gainmap
                android.util.Log.i(
                    "FilmExport",
                    "UltraHDR self-check hasGainmap=${probe?.hasGainmap()} " +
                        "contents=${gm?.gainmapContents?.width}x${gm?.gainmapContents?.height} " +
                        "ratioMax=${gm?.ratioMax?.contentToString()} ratioMin=${gm?.ratioMin?.contentToString()} " +
                        "gamma=${gm?.gamma?.contentToString()} dir=${gm?.gainmapDirection}",
                )
                probe?.recycle()
            }.onFailure { android.util.Log.w("FilmExport", "UltraHDR self-check failed", it) }
            return commit(context, outTmp, displayName)
        } catch (t: Throwable) {
            android.util.Log.w("FilmExport", "UltraHDR 组装失败，回退 SDR", t)
            return saveJpeg444(context, bitmap, displayName, quality)
        } finally {
            priTmp.delete()
            gmTmp.delete()
            outTmp.delete()
            gmBmp.recycle()
        }
    }

    private fun commit(context: Context, tmp: File, displayName: String): Uri? {
        if (!tmp.isFile || tmp.length() == 0L) return null
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/GalleryAI")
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
            return if (committed) uri else null
        } finally {
            if (!committed) runCatching { resolver.delete(uri, null, null) }
        }
    }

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
        // 广色域成片（Display P3）必须带 ICC，否则查看器按 sRGB 解释、颜色整体变淡
        val space = bitmap.colorSpace
        if (space != null && space != ColorSpace.get(ColorSpace.Named.SRGB)) {
            FilmIcc.of(space)?.let { tmp.writeBytes(UltraHdrWriter.withIcc(tmp.readBytes(), it)) }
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
