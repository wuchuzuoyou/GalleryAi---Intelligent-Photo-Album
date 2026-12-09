package com.galleryai.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore
import android.util.LruCache

/**
 * DNG 预览的 EXIF 方向修正。
 *
 * ## 为什么需要
 * MediaStore 对 JPEG 已经做过方向烘焙，`loadThumbnail` 出来的就是正的；但部分机型
 * （实测小米 13 Ultra，`IMG_20261203_170013.dng`，4096×3072 + IFD0 Orientation=6）
 * 的系统缩略图**没有**应用方向：网格与大图都横着显示，而同一张图导出成片是
 * 3072×4096 正向——说明渲染链是对的，问题只在预览。
 *
 * ## 做法
 * 只对 `.dng` 查询一次 MediaStore 的 `ORIENTATION` 列并缓存（按 uri），预览出口按
 * 90/180/270 旋转位图。JPEG 一律返回 0：它的方向已由 provider 处理，再转一次会转歪。
 */
internal object RawOrientation {

    private val cache = LruCache<String, Int>(512)
    private val rawCache = LruCache<String, Boolean>(512)

    /** 是否是 `.dng`（按 MediaStore 的 DISPLAY_NAME 判定，结果缓存）。 */
    fun isRaw(context: Context, uri: Uri): Boolean {
        val key = uri.toString()
        rawCache.get(key)?.let { return it }
        val value = runCatching {
            if (uri.scheme != "content") return@runCatching false
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { c -> c.moveToFirst() && (c.getString(0) ?: "").endsWith(".dng", ignoreCase = true) }
                ?: false
        }.getOrDefault(false)
        rawCache.put(key, value)
        return value
    }

    /** 返回需要额外施加的顺时针旋转角（0/90/180/270）。 */
    fun rotationFor(context: Context, uri: Uri): Int {
        val key = uri.toString()
        cache.get(key)?.let { return it }
        if (!isRaw(context, uri)) {
            cache.put(key, 0)
            return 0
        }
        val value = runCatching {
            if (uri.scheme != "content") return@runCatching 0
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.ORIENTATION),
                null,
                null,
                null,
            )?.use { c ->
                if (!c.moveToFirst()) return@runCatching 0
                val name = c.getString(0) ?: return@runCatching 0
                if (!name.endsWith(".dng", ignoreCase = true)) return@runCatching 0
                val o = c.getInt(1)
                // 5/6 = 顺时针 90，7/8 = 逆时针 90；镜像的 2/4/5/7 只按旋转近似
                when (o) {
                    5, 6 -> 90
                    3, 4 -> 180
                    7, 8 -> 270
                    else -> 0
                }
            } ?: 0
        }.getOrDefault(0)
        cache.put(key, value)
        return value
    }

    /** 按 [rotationFor] 的结果旋转；0 度时原样返回。 */
    fun apply(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return bitmap
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        val out = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (out !== bitmap) bitmap.recycle()
        return out
    }
}
