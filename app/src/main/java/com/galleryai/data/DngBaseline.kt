package com.galleryai.data

import androidx.exifinterface.media.ExifInterface
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log2

/**
 * 直接从 DNG 文件读 `BaselineExposure`（TIFF tag 50730）。
 *
 * 存在的原因：native 解码（`HncsRaw.decodeDngLinear16`）回填的
 * `BASELINE_EXPOSURE_INDEX` 对部分第三方 DNG（例如 OPPO Find X9 Ultra）恒为 0，
 * 而这些文件的 50730 实际是 1.99。`FilmSession` 的曝光是
 * `2^(ev + baseline + profileOffset)`，少 2 EV 会让显影链路的输入整体暗 4 倍：
 * 富士/徕卡的 `linearHeadroom` 能把亮度拉回，但大师模式的 ProProc 内置曲线在
 * 暗部极陡（`builtin[1]` = 0.029），亮度偏移会把 code 推进曲线的不同区段，
 * 进而改变 3D LMT 的落点（实测整幅偏品红、G 低约 15%）。
 *
 * 只在 native 返回 0 时作为兜底使用，读不到就保持 0（多数 DNG 本就没有该标签）。
 */
object DngBaseline {

    private const val TAG_BASELINE_EXPOSURE = 50730
    private const val TYPE_RATIONAL = 5
    private const val TYPE_SRATIONAL = 10

    /** @return BaselineExposure（EV），读不到返回 null。 */
    fun read(path: String): Float? = runCatching {
        RandomAccessFile(path, "r").use { f ->
            val head = ByteArray(8)
            f.readFully(head)
            val order = when {
                head[0] == 'I'.code.toByte() && head[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
                head[0] == 'M'.code.toByte() && head[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
                else -> return null
            }
            val hb = ByteBuffer.wrap(head).order(order)
            if (hb.getShort(2).toInt() != 42) return null
            val ifd0 = hb.getInt(4).toLong() and 0xFFFFFFFFL
            if (ifd0 <= 8 || ifd0 > f.length() - 2) return null

            f.seek(ifd0)
            val countBytes = ByteArray(2)
            f.readFully(countBytes)
            val count = ByteBuffer.wrap(countBytes).order(order).short.toInt() and 0xFFFF
            if (count <= 0 || count > 512) return null
            val entries = ByteArray(count * 12)
            f.readFully(entries)
            val eb = ByteBuffer.wrap(entries).order(order)

            for (i in 0 until count) {
                val base = i * 12
                if ((eb.getShort(base).toInt() and 0xFFFF) != TAG_BASELINE_EXPOSURE) continue
                val type = eb.getShort(base + 2).toInt() and 0xFFFF
                val n = eb.getInt(base + 4)
                if (n != 1) return null
                // count=1 且为 RATIONAL/SRATIONAL 时，值字段是偏移；其余类型才是内联值。
                val valueAt = if (type == TYPE_RATIONAL || type == TYPE_SRATIONAL) {
                    eb.getInt(base + 8).toLong() and 0xFFFFFFFFL
                } else {
                    ifd0 + 2 + base + 8
                }
                if (valueAt <= 0 || valueAt > f.length() - 8) return null
                f.seek(valueAt)
                val pair = ByteArray(8)
                f.readFully(pair)
                val pb = ByteBuffer.wrap(pair).order(order)
                val num = pb.getInt(0)
                val den = pb.getInt(4)
                if (den == 0) return null
                val v = num.toFloat() / den
                return if (v.isFinite() && v > -16f && v < 16f) v else null
            }
            null
        }
    }.getOrNull()

    /**
     * 读取 DNG 的 `EV100 = log2(N^2 / t) - log2(ISO / 100)`，供 native LibRaw 未填 `imgdata.other`
     * （`aperture/shutter/iso_speed`）时兜底，避免徕卡 AWB 的 BV 测光权重固定退回默认 1500。
     */
    fun readEv100(path: String): Float? = runCatching {
        val exif = ExifInterface(path)
        val fNumber = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0)
        val expTime = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
        val iso = exif.getAttributeDouble(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0.0)
            .let { if (it > 0.0) it else exif.getAttributeDouble(ExifInterface.TAG_ISO_SPEED, 0.0) }
        if (fNumber > 0.0 && expTime > 0.0 && iso > 0.0) {
            (log2(fNumber * fNumber / expTime) - log2(iso / 100.0)).toFloat()
                .takeIf { it.isFinite() }
        } else null
    }.getOrNull()
}
