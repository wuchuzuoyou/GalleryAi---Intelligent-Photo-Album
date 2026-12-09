package com.galleryai.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.exifinterface.media.ExifInterface
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.min

/**
 * Extracts and decodes the embedded full-resolution JPEG preview inside DNG/RAW files
 * with full EXIF orientation handling for full-screen viewer display.
 *
 * Why needed: Android `MediaStore.loadThumbnail` often returns low-res (~512px) cached
 * thumbnails for `.dng` even when viewer dimensions (>1024px) are requested, causing 100%
 * fit-to-screen RAW viewing to look blurry until `HdTileLayer` engages at >1.1x zoom;
 * meanwhile Coil's default `BitmapFactoryDecoder` (`RESPECT_PERFORMANCE`) skips EXIF
 * orientation checks on `image/x-adobe-dng`.
 */
internal object DngPreviewLoader {

    private const val MAX_VIEWER_EDGE = 4096
    private const val MAX_IFDS_TO_SCAN = 16
    private const val MIN_PREVIEW_BYTES = 1024L

    private const val TAG_IMAGE_WIDTH = 256
    private const val TAG_IMAGE_LENGTH = 257
    private const val TAG_COMPRESSION = 259
    private const val TAG_PHOTOMETRIC = 262
    private const val TAG_STRIP_OFFSETS = 273
    private const val TAG_ORIENTATION = 274
    private const val TAG_SAMPLES_PER_PIXEL = 277
    private const val TAG_STRIP_BYTE_COUNTS = 279
    private const val TAG_SUB_IFDS = 330
    private const val TAG_JPEG_INTERCHANGE_FORMAT = 513
    private const val TAG_JPEG_INTERCHANGE_LENGTH = 514

    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4

    internal data class EmbeddedJpeg(
        val offset: Long,
        val length: Long,
        val width: Int,
        val height: Int,
        val ifd0Orientation: Int,
        val exifOrientation: Int,
    ) {
        val orientation: Int
            get() = when {
                exifOrientation in 1..8 -> exifOrientation
                ifd0Orientation in 1..8 -> ifd0Orientation
                else -> 1
            }
    }

    /**
     * Scans TIFF IFD0, SubIFDs, and NextIFD chain in [ch] for the largest embedded JPEG preview.
     * Returns `null` if no valid embedded JPEG image is present.
     */
    internal fun findEmbeddedJpeg(ch: FileChannel): EmbeddedJpeg? {
        val fileLen = runCatching { ch.size() }.getOrDefault(0L)
        if (fileLen < 16L) return null
        val head = readBytes(ch, 0, 8) ?: return null
        val order = when {
            head[0] == 'I'.code.toByte() && head[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            head[0] == 'M'.code.toByte() && head[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> return null
        }
        val hb = ByteBuffer.wrap(head).order(order)
        if ((hb.getShort(2).toInt() and 0xFFFF) != 42) return null
        val ifd0 = hb.getInt(4).toLong() and 0xFFFFFFFFL
        if (ifd0 < 8L || ifd0 > fileLen - 2L) return null

        val queue = ArrayDeque<Long>()
        val visited = HashSet<Long>()
        queue += ifd0
        var ifd0Orientation = 0
        var bestOffset = 0L
        var bestLength = 0L
        var bestWidth = 0
        var bestHeight = 0
        var bestScore = -1L

        while (queue.isNotEmpty() && visited.size < MAX_IFDS_TO_SCAN) {
            val ifdOff = queue.removeFirst()
            if (!visited.add(ifdOff) || ifdOff < 8L || ifdOff > fileLen - 2L) continue
            val countBytes = readBytes(ch, ifdOff, 2) ?: continue
            val count = ByteBuffer.wrap(countBytes).order(order).short.toInt() and 0xFFFF
            if (count <= 0 || count > 512) continue
            val entryBytes = count * 12
            if (ifdOff + 2L + entryBytes + 4L > fileLen) continue
            val entries = readBytes(ch, ifdOff + 2L, entryBytes) ?: continue
            val eb = ByteBuffer.wrap(entries).order(order)

            var width = 0
            var height = 0
            var compression = 0
            var photometric = -1
            var orientation = 0
            var samplesPerPixel = 0
            var stripOffset = 0L
            var stripLen = 0L
            var jpegOffset = 0L
            var jpegLen = 0L

            for (i in 0 until count) {
                val base = i * 12
                val tag = eb.getShort(base).toInt() and 0xFFFF
                val type = eb.getShort(base + 2).toInt() and 0xFFFF
                val cnt = eb.getInt(base + 4)
                val rawVal = eb.getInt(base + 8)
                fun scalar(): Long? = if (cnt != 1) null else when (type) {
                    TYPE_SHORT -> (if (order == ByteOrder.BIG_ENDIAN) rawVal ushr 16 else rawVal and 0xFFFF).toLong()
                    TYPE_LONG -> rawVal.toLong() and 0xFFFFFFFFL
                    else -> null
                }

                when (tag) {
                    TAG_IMAGE_WIDTH -> scalar()?.let { width = it.toInt() }
                    TAG_IMAGE_LENGTH -> scalar()?.let { height = it.toInt() }
                    TAG_COMPRESSION -> scalar()?.let { compression = it.toInt() }
                    TAG_PHOTOMETRIC -> scalar()?.let { photometric = it.toInt() }
                    TAG_ORIENTATION -> scalar()?.let { orientation = it.toInt() }
                    TAG_SAMPLES_PER_PIXEL -> scalar()?.let { samplesPerPixel = it.toInt() }
                    TAG_STRIP_OFFSETS -> scalar()?.let { stripOffset = it }
                    TAG_STRIP_BYTE_COUNTS -> scalar()?.let { stripLen = it }
                    TAG_JPEG_INTERCHANGE_FORMAT -> scalar()?.let { jpegOffset = it }
                    TAG_JPEG_INTERCHANGE_LENGTH -> scalar()?.let { jpegLen = it }
                    TAG_SUB_IFDS -> if (type == TYPE_LONG && cnt in 1..16) {
                        if (cnt == 1) {
                            queue += rawVal.toLong() and 0xFFFFFFFFL
                        } else {
                            val ptrOff = rawVal.toLong() and 0xFFFFFFFFL
                            val ptrBytes = readBytes(ch, ptrOff, cnt * 4)
                            if (ptrBytes != null) {
                                val pb = ByteBuffer.wrap(ptrBytes).order(order)
                                repeat(cnt) { queue += pb.getInt().toLong() and 0xFFFFFFFFL }
                            }
                        }
                    }
                }
            }

            if (ifdOff == ifd0 && orientation in 1..8) {
                ifd0Orientation = orientation
            }

            val nextBytes = readBytes(ch, ifdOff + 2L + entryBytes, 4)
            if (nextBytes != null) {
                val nextIfd = ByteBuffer.wrap(nextBytes).order(order).getInt(0).toLong() and 0xFFFFFFFFL
                if (nextIfd > 0L) queue += nextIfd
            }

            val (candOff, candLen) = when {
                jpegOffset > 0L && jpegLen >= MIN_PREVIEW_BYTES -> jpegOffset to jpegLen
                stripOffset > 0L && stripLen >= MIN_PREVIEW_BYTES &&
                    (compression == 6 || compression == 7) && photometric != 32803 &&
                    (samplesPerPixel == 0 || samplesPerPixel >= 3) -> stripOffset to stripLen
                else -> 0L to 0L
            }

            if (candOff > 0L && candOff + candLen <= fileLen && hasJpegSoi(ch, candOff)) {
                val score = if (width > 0 && height > 0) width.toLong() * height else candLen
                if (score > bestScore) {
                    bestScore = score
                    bestOffset = candOff
                    bestLength = candLen
                    bestWidth = width
                    bestHeight = height
                }
            }
        }

        if (bestScore < 0L) return null
        val exifOri = readJpegExifOrientation(ch, bestOffset, bestLength)
        return EmbeddedJpeg(
            offset = bestOffset,
            length = bestLength,
            width = bestWidth,
            height = bestHeight,
            ifd0Orientation = ifd0Orientation,
            exifOrientation = exifOri,
        )
    }

    /**
     * Decodes a crisp screen-resolution preview for a DNG [uri]. Returns `null` if the DNG
     * cannot be decoded directly (caller should fall back to `MediaStore.loadThumbnail`).
     */
    fun decode(context: Context, uri: Uri, reqW: Int, reqH: Int): Bitmap? = runCatching {
        val pfd: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
        pfd.use { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { fis ->
                val ch = fis.channel
                val targetW = reqW.coerceAtLeast(1)
                val targetH = reqH.coerceAtLeast(1)
                val embedded = findEmbeddedJpeg(ch)
                if (embedded != null) {
                    decodeEmbeddedJpeg(ch, embedded, targetW, targetH)?.let { return@runCatching it }
                }
                decodeFullFallback(ch, descriptor, context, uri, targetW, targetH, embedded?.ifd0Orientation ?: 0)
            }
        }
    }.getOrNull()

    private fun decodeEmbeddedJpeg(
        ch: FileChannel,
        embedded: EmbeddedJpeg,
        targetW: Int,
        targetH: Int,
    ): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        FileChannelSliceInputStream(ch, embedded.offset, embedded.length).use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        }
        val rawW = boundsOpts.outWidth
        val rawH = boundsOpts.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        val orientation = embedded.orientation
        val transposed = orientation in 5..8
        val dispW = if (transposed) rawH else rawW
        val dispH = if (transposed) rawW else rawH

        // Skip tiny thumbnail previews (e.g. 320x240) if larger target is requested so full fallback can run.
        if (maxOf(dispW, dispH) < minOf(maxOf(targetW, targetH), 1024)) return null

        val sample = computeSampleSize(dispW, dispH, targetW, targetH)
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val rawBitmap = FileChannelSliceInputStream(ch, embedded.offset, embedded.length).use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null
        return applyExifOrientation(rawBitmap, orientation)
    }

    private fun decodeFullFallback(
        ch: FileChannel,
        pfd: ParcelFileDescriptor,
        context: Context,
        uri: Uri,
        targetW: Int,
        targetH: Int,
        ifd0Orientation: Int,
    ): Bitmap? {
        ch.position(0L)
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor, null, boundsOpts)
        val rawW = boundsOpts.outWidth
        val rawH = boundsOpts.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        val orientation = when {
            ifd0Orientation in 1..8 -> ifd0Orientation
            else -> when (RawOrientation.rotationFor(context, uri)) {
                90 -> ExifInterface.ORIENTATION_ROTATE_90
                180 -> ExifInterface.ORIENTATION_ROTATE_180
                270 -> ExifInterface.ORIENTATION_ROTATE_270
                else -> ExifInterface.ORIENTATION_NORMAL
            }
        }
        val transposed = orientation in 5..8
        val dispW = if (transposed) rawH else rawW
        val dispH = if (transposed) rawW else rawH

        ch.position(0L)
        val sample = computeSampleSize(dispW, dispH, targetW, targetH)
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor, null, decodeOpts) ?: return null
        return applyExifOrientation(bmp, orientation)
    }

    internal fun computeSampleSize(dispW: Int, dispH: Int, targetW: Int, targetH: Int): Int {
        var sample = 1
        while (dispW / (sample * 2) >= targetW && dispH / (sample * 2) >= targetH) {
            sample *= 2
        }
        while (maxOf(dispW / sample, dispH / sample) > MAX_VIEWER_EDGE) {
            sample *= 2
        }
        return sample
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_TRANSVERSE -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
        }
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_TRANSVERSE -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE -> matrix.postRotate(-90f)
        }
        if (matrix.isIdentity) return bitmap
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    private fun hasJpegSoi(ch: FileChannel, offset: Long): Boolean {
        val marker = readBytes(ch, offset, 2) ?: return false
        return marker[0] == 0xFF.toByte() && marker[1] == 0xD8.toByte()
    }

    /**
     * Reads EXIF Orientation (tag 274) from the JPEG stream starting at [offset], if present.
     * Avoids loading the full embedded JPEG into memory.
     */
    private fun readJpegExifOrientation(ch: FileChannel, offset: Long, length: Long): Int {
        val headLen = min(length, 65536L).toInt()
        if (headLen < 16) return 0
        val head = readBytes(ch, offset, headLen) ?: return 0
        if (head[0] != 0xFF.toByte() || head[1] != 0xD8.toByte()) return 0

        var pos = 2
        while (pos + 4 <= head.size) {
            if (head[pos] != 0xFF.toByte()) break
            val marker = head[pos + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break // SOS / EOI
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7) {
                pos += 2
                continue
            }
            val segLen = ((head[pos + 2].toInt() and 0xFF) shl 8) or (head[pos + 3].toInt() and 0xFF)
            if (segLen < 2 || pos + 2 + segLen > head.size) break
            if (marker == 0xE1 && segLen >= 16 &&
                head[pos + 4] == 'E'.code.toByte() &&
                head[pos + 5] == 'x'.code.toByte() &&
                head[pos + 6] == 'i'.code.toByte() &&
                head[pos + 7] == 'f'.code.toByte() &&
                head[pos + 8] == 0.toByte() &&
                head[pos + 9] == 0.toByte()
            ) {
                return parseTiffOrientation(head, pos + 10, pos + 2 + segLen)
            }
            pos += 2 + segLen
        }
        return 0
    }

    private fun parseTiffOrientation(buf: ByteArray, start: Int, end: Int): Int {
        if (end - start < 10) return 0
        val order = when {
            buf[start] == 'I'.code.toByte() && buf[start + 1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            buf[start] == 'M'.code.toByte() && buf[start + 1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> return 0
        }
        val bb = ByteBuffer.wrap(buf, start, end - start).slice().order(order)
        if ((bb.getShort(2).toInt() and 0xFFFF) != 42) return 0
        val ifd0 = bb.getInt(4)
        if (ifd0 < 8 || ifd0 + 2 > end - start) return 0
        val cnt = bb.getShort(ifd0).toInt() and 0xFFFF
        if (cnt <= 0 || ifd0 + 2 + cnt * 12 > end - start) return 0
        for (i in 0 until cnt) {
            val base = ifd0 + 2 + i * 12
            val tag = bb.getShort(base).toInt() and 0xFFFF
            if (tag == TAG_ORIENTATION) {
                val type = bb.getShort(base + 2).toInt() and 0xFFFF
                if (type == TYPE_SHORT) {
                    val v = bb.getShort(base + 8).toInt() and 0xFFFF
                    if (v in 1..8) return v
                }
            }
        }
        return 0
    }

    private fun readBytes(ch: FileChannel, offset: Long, len: Int): ByteArray? {
        if (len <= 0 || offset < 0L) return null
        val buf = ByteBuffer.allocate(len)
        var pos = offset
        while (buf.hasRemaining()) {
            val n = ch.read(buf, pos)
            if (n <= 0) return null
            pos += n
        }
        return buf.array()
    }

    private class FileChannelSliceInputStream(
        private val channel: FileChannel,
        private val baseOffset: Long,
        private val sliceLength: Long,
    ) : InputStream() {
        private var cursor = 0L
        private val oneByte = ByteArray(1)

        override fun read(): Int {
            val n = read(oneByte, 0, 1)
            return if (n == 1) oneByte[0].toInt() and 0xFF else -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val remaining = sliceLength - cursor
            if (remaining <= 0L) return -1
            val toRead = min(len.toLong(), remaining).toInt()
            val buf = ByteBuffer.wrap(b, off, toRead)
            val n = channel.read(buf, baseOffset + cursor)
            if (n > 0) cursor += n
            return n
        }

        override fun skip(n: Long): Long {
            if (n <= 0L) return 0L
            val skipped = min(n, sliceLength - cursor)
            cursor += skipped
            return skipped
        }

        override fun available(): Int = min(Int.MAX_VALUE.toLong(), sliceLength - cursor).toInt()
    }
}
