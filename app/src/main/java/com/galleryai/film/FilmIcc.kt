package com.galleryai.film

import android.graphics.Bitmap
import android.graphics.ColorSpace
import java.io.ByteArrayOutputStream

/**
 * 成片 JPEG 的 ICC：本工程的 4:4:4 编码器不写色彩配置，这里按位图的色彩空间补上。
 * ICC 字节取自平台编码器（压一张 1×1 的同色彩空间位图，抽出它的 APP2 段），
 * 不随包分发任何配置文件。
 */
internal object FilmIcc {
    private val cache = HashMap<ColorSpace, ByteArray?>()

    fun of(bitmap: Bitmap): ByteArray? = of(bitmap.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB))

    @Synchronized
    fun of(space: ColorSpace): ByteArray? = cache.getOrPut(space) {
        runCatching {
            val probe = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888, false, space)
            val jpeg = ByteArrayOutputStream().also { probe.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
            probe.recycle()
            extract(jpeg)
        }.getOrNull()
    }

    /** 从 JPEG 中抽出 ICC（只处理单段 ICC_PROFILE，sRGB / P3 都在 64 KB 内）。 */
    internal fun extract(jpeg: ByteArray): ByteArray? {
        val tag = "ICC_PROFILE\u0000".toByteArray(Charsets.ISO_8859_1)
        var pos = 2
        while (pos + 4 <= jpeg.size && jpeg[pos] == 0xFF.toByte()) {
            val marker = jpeg[pos + 1].toInt() and 0xFF
            if (marker == 0xDA) break
            val len = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            val body = pos + 4
            if (marker == 0xE2 && len >= tag.size + 4 &&
                (tag.indices).all { jpeg[body + it] == tag[it] }
            ) {
                val start = body + tag.size + 2
                return jpeg.copyOfRange(start, pos + 2 + len)
            }
            pos += 2 + len
        }
        return null
    }
}
