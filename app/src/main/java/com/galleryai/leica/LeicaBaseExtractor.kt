package com.galleryai.leica

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns

/**
 * 干净底图提取（2026-11-08，老版本兼容的核心）。
 *
 * 徕卡一瞬照片里，**主图是已显影的成片**，真正的底图是一段独立 JPEG，追加在主图
 * EOI 之后。要正确处理（而不是对成片二次显影），就得把这段底图取出来。
 *
 * ## XMP 的 `length` / `Offset` 不能直接用（真机实证）
 *
 * 样本 `IMG_20260914_163956.jpg`：XMP 写 `length="985982" Offset="985982"`，
 * 但文件里主图 EOI 在 7,785,377、底图 SOI 在 7,785,379，**实际尾附段只有 189,618 B**。
 * 按 XMP 数值算区间会越界，直接放弃底图——这正是任何"照字面实现"的坑。
 *
 * 所以改用 **JPEG 结构定位**：文件必须以 EOI(`FFD9`) 结尾，从尾部往前找
 * SOI(`FFD8FF`) 候选，逐个试解；尺寸与 XMP 的 width/height 相符者胜出
 * （底图内部还可能嵌 EXIF 缩略图，它也是 SOI，靠尺寸校验排除）。
 *
 * 老版本 / 无底图变体（`UseMainImage="1"`）根本没有尾附段——此时返回 null，
 * 由调用方回落主图，并在确认页明示"将以原图为底"。
 */
object LeicaBaseExtractor {

    /** 尾读窗口下限：足够覆盖典型底图（样本 190 KB / 常见 <2 MB）。 */
    private const val MIN_WINDOW = 4L * 1024 * 1024

    /** 尾读窗口上限：防御损坏的 XMP 属性把整个文件吞进内存。 */
    private const val MAX_WINDOW = 12L * 1024 * 1024

    /**
     * 最多试解几个 SOI 候选。压缩数据里偶发的 `FFD8FF` 会消耗名额，给足余量；
     * 决定权在"面积最大且长宽比合格"，不靠先后顺序。
     */
    private const val MAX_CANDIDATES = 24

    /**
     * 取干净底图并解码到长边 ≤ [longEdge]。
     *
     * @param mainAspectWide 主图预览的横竖（`width > height`）。底图与主图同一取景，
     *   若解出来的横竖相反就转 90°——底图是裸 JPEG，没有自己的 EXIF 方向可依。
     * @return 底图；不存在/结构不符/解码失败一律 null（调用方回落主图）
     */
    fun load(
        context: Context,
        uri: Uri,
        info: LeicaMomentInfo,
        longEdge: Int,
        mainAspectWide: Boolean? = null,
    ): Bitmap? {
        android.util.Log.i("LeicaBase", "load hasBase=${info.hasCleanBase} bytes=${info.baseBytes}")
        if (!info.hasCleanBase) {
            android.util.Log.i("LeicaBase", "skip: no clean base in info")
            return null
        }
        val size = fileSize(context, uri) ?: run {
            android.util.Log.w("LeicaBase", "size unknown")
            return null
        }
        val want = (info.baseBytes + 64 * 1024).coerceAtLeast(MIN_WINDOW).coerceAtMost(MAX_WINDOW)
        val window = minOf(size, want)
        android.util.Log.i("LeicaBase", "size=$size want=$want window=$window")
        if (window <= 4L) return null
        val start = size - window
        val buf = readRange(context, uri, start, window.toInt()) ?: return null
        val bmp = locateAndDecode(buf, info, longEdge, mainAspectWide) ?: run {
            android.util.Log.w("LeicaBase", "no base found in tail ${buf.size} B")
            return null
        }
        android.util.Log.i(
            "LeicaBase",
            "base ${bmp.width}x${bmp.height} (tail ${buf.size} B, file $size B)",
        )
        return bmp
    }

    private fun locateAndDecode(
        buf: ByteArray,
        info: LeicaMomentInfo,
        longEdge: Int,
        mainAspectWide: Boolean?,
    ): Bitmap? {
        val n = buf.size
        // 尾附段的最后两个字节必须是 EOI，否则这张图没有追加数据
        if (n < 4 || buf[n - 2] != 0xFF.toByte() || buf[n - 1] != 0xD9.toByte()) return null
        // 收集候选（底图内部还嵌着 EXIF 缩略图，它也是 SOI），取面积最大的合格者
        var bestOffset = -1
        var bestArea = 0L
        var tried = 0
        var i = n - 4
        while (i >= 0 && tried < MAX_CANDIDATES) {
            if (buf[i] == 0xFF.toByte() && buf[i + 1] == 0xD8.toByte() && buf[i + 2] == 0xFF.toByte()) {
                tried++
                val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(buf, i, n - i, b)
                val w = b.outWidth
                val h = b.outHeight
                if (w >= 256 && h >= 256 && aspectOk(w, h, info)) {
                    val area = w.toLong() * h
                    if (area > bestArea) {
                        bestArea = area
                        bestOffset = i
                    }
                }
            }
            i--
        }
        if (bestOffset < 0) {
            android.util.Log.w("LeicaBase", "no candidate in tail ${n} B")
            return null
        }
        val bmp = decodeScaled(buf, bestOffset, n - bestOffset, longEdge) ?: return null
        android.util.Log.i("LeicaBase", "picked @${bestOffset} ${bmp.width}x${bmp.height}")
        return matchAspect(bmp, mainAspectWide)
    }

    /**
     * 长宽比校验。
     *
     * **不能比像素尺寸**：XMP 声明 4096×3072，实测尾附底图是 2048×1536
     * （样本 IMG_20260914_163956.jpg），严格比对会把唯一正确的候选排除掉。
     * 只要求与 XMP 的长宽比一致（允许横竖互换），用来排除内嵌缩略图。
     */
    private fun aspectOk(w: Int, h: Int, info: LeicaMomentInfo): Boolean {
        if (info.baseWidth <= 0 || info.baseHeight <= 0) return true
        val want = info.baseWidth.toFloat() / info.baseHeight
        val got = w.toFloat() / h
        return kotlin.math.abs(got - want) <= want * 0.02f ||
            kotlin.math.abs(got - 1f / want) <= (1f / want) * 0.02f
    }

    /** 底图字节段 → 长边 ≤ [longEdge] 的位图（两趟：先量尺寸决定采样率）。 */
    private fun decodeScaled(buf: ByteArray, offset: Int, length: Int, longEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(buf, offset, length, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        var le = maxOf(bounds.outWidth, bounds.outHeight)
        while (le / (sample * 2) >= longEdge) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = BitmapFactory.decodeByteArray(buf, offset, length, opts) ?: return null
        val rawLong = maxOf(raw.width, raw.height)
        if (rawLong <= longEdge) return raw
        val scale = longEdge.toFloat() / rawLong
        val scaled = Bitmap.createScaledBitmap(
            raw,
            (raw.width * scale).toInt().coerceAtLeast(1),
            (raw.height * scale).toInt().coerceAtLeast(1),
            true,
        )
        if (scaled != raw) raw.recycle()
        return scaled
    }

    /** 底图横竖与主图相反时转 90°（底图无 EXIF 方向，只能以主图为参照）。 */
    private fun matchAspect(bmp: Bitmap, mainAspectWide: Boolean?): Bitmap {
        if (mainAspectWide == null) return bmp
        val baseWide = bmp.width > bmp.height
        if (baseWide == mainAspectWide) return bmp
        val rotated = Bitmap.createBitmap(
            bmp, 0, 0, bmp.width, bmp.height,
            Matrix().apply { postRotate(90f) },
            true,
        )
        if (rotated != bmp) bmp.recycle()
        return rotated
    }

    private fun readRange(context: Context, uri: Uri, start: Long, length: Int): ByteArray? {
        return try {
            // 用 fd + channel.position 而不是 InputStream.skip：部分 provider 的
            // skip 会提前返回 0 或直接跳到 EOF，静默变成"读不满 → 底图取不到"。
            val afd = context.contentResolver.openAssetFileDescriptor(uri, "r") ?: run {
                android.util.Log.w("LeicaBase", "no afd")
                return null
            }
            afd.use { d ->
                java.io.FileInputStream(d.fileDescriptor).use { fis ->
                    val ch = fis.channel
                    val base = d.startOffset
                    ch.position(base + start)
                    val buf = ByteArray(length)
                    val bb = java.nio.ByteBuffer.wrap(buf)
                    while (bb.hasRemaining()) {
                        if (ch.read(bb) < 0) break
                    }
                    if (bb.hasRemaining()) {
                        android.util.Log.w(
                            "LeicaBase",
                            "short read: got ${length - bb.remaining()} of $length @$start",
                        )
                        return null
                    }
                    buf
                }
            }
        } catch (t: Throwable) {
            android.util.Log.w("LeicaBase", "read failed: ${t.message}")
            null
        }
    }

    /** 文件长度：优先 AssetFileDescriptor.length（MediaStore 直接给），退回 SIZE 列。 */
    private fun fileSize(context: Context, uri: Uri): Long? {
        runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { fd ->
                if (fd.length >= 0L) return fd.length
            }
        }
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0) }
        }
        return null
    }
}
