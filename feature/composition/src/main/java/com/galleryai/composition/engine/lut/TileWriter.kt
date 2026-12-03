package com.galleryai.composition.engine.lut

import android.graphics.Bitmap
import android.graphics.Color

/**
 * Lut3D → PNG 拼图(私有目录持久化)。
 *
 * 布局与 tools/lut/lut_pack.py、LutAssets.decodeTile 三方一致:
 * 宽 = size²,高 = size,行 = b,列 = g·size + r。用户导入的 LUT 用同一布局
 * 存到私有目录,加载路径(LutAssets.sourcePath 分支)与内置 assets/ 完全同构。
 */
object TileWriter {

    fun toBitmap(lut: Lut3D): Bitmap {
        val size = lut.size
        val bmp = Bitmap.createBitmap(size * size, size, Bitmap.Config.ARGB_8888)
        val data = lut.data   // FloatArray(size³*3),索引 (b*size+g)*size+r
        val px = IntArray(size * size * size)
        var i = 0
        for (v in data.indices step 3) {
            val r = (data[v] * 255f + 0.5f).toInt().coerceIn(0, 255)
            val g = (data[v + 1] * 255f + 0.5f).toInt().coerceIn(0, 255)
            val b = (data[v + 2] * 255f + 0.5f).toInt().coerceIn(0, 255)
            px[i++] = Color.rgb(r, g, b)
        }
        bmp.setPixels(px, 0, size * size, 0, 0, size * size, size)
        return bmp
    }
}
