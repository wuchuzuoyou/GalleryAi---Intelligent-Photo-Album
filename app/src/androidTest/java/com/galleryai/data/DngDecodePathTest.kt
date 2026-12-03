package com.galleryai.data

import android.content.ContentUris
import android.graphics.BitmapFactory
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galleryai.hncs.HncsSource
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 对比同一张相机 DNG 的两条查看器解码路径的亮度：
 *  - BitmapFactory（vc247 里 Coil 默认链走的路，读 DNG 内嵌预览）
 *  - HncsSource.decodeScaled（vc248 起我们补的 libraw 兜底）
 *
 * 「RAW 很黑」到底来自哪条路，用数字说话。
 */
@RunWith(AndroidJUnit4::class)
class DngDecodePathTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun meanY(bitmap: android.graphics.Bitmap): Double {
        val w = bitmap.width
        val h = bitmap.height
        val row = IntArray(w)
        var sum = 0.0
        var n = 0
        var y = h / 4
        while (y < h * 3 / 4) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (p in row) {
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                sum += (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
                n++
            }
            y += 8
        }
        return sum / n
    }

    @Test
    fun compareDecoderBrightness() {
        val log = StringBuilder()
        val projection = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
        val selection = "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?"
        for (pattern in arrayOf("IMG_20261201_225710%.dng", "PROBE_LINEAR%.dng")) {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, projection, selection, arrayOf(pattern), null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) {
                    log.appendLine("$pattern: not in MediaStore")
                    return@use
                }
                val id = cursor.getLong(0)
                val name = cursor.getString(1)
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

                val factory = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                }.getOrNull()
                log.appendLine("$name BitmapFactory=${factory?.let { "${it.width}x${it.height} Y=${"%.4f".format(meanY(it))}" } ?: "null"}")

                val dims = IntArray(2)
                val bytes = HncsSource.decodeScaled(context, uri, HncsSource.Kind.RAW, 1024, dims)
                if (bytes != null) {
                    val bmp = android.graphics.Bitmap.createBitmap(dims[0], dims[1], android.graphics.Bitmap.Config.ARGB_8888)
                    bmp.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(bytes))
                    log.appendLine("$name libraw=${dims[0]}x${dims[1]} Y=${"%.4f".format(meanY(bmp))}")
                    bmp.recycle()
                } else {
                    log.appendLine("$name libraw=null")
                }
            }
        }
        File(context.filesDir, "dng-decode-paths.txt").writeText(log.toString())
        android.util.Log.i("DngPaths", log.toString())
    }
}
