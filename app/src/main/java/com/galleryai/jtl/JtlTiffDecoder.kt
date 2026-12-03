package com.galleryai.jtl

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.decode.ContentMetadata
import coil.decode.DecodeResult
import coil.decode.Decoder
import coil.fetch.SourceResult
import coil.request.Options
import coil.size.Scale
import coil.size.pxOrElse
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.roundToInt

/** Preview the uncompressed, single-strip RGB16 TIFFs emitted by the JTL engine. */
@OptIn(ExperimentalCoilApi::class)
internal class JtlTiffDecoder(private val source: SourceResult, private val options: Options) : Decoder {
    override suspend fun decode(): DecodeResult? = runCatching {
        val metadata = source.source.metadata as? ContentMetadata
        val resolver = options.context.contentResolver
        val bitmap = if (metadata != null) {
            val descriptor = resolver.openFileDescriptor(metadata.uri, "r") ?: return null
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { read(it.channel) }
        } else {
            FileInputStream(source.source.file().toFile()).use { read(it.channel) }
        } ?: return null
        DecodeResult(BitmapDrawable(options.context.resources, bitmap), isSampled = true)
    }.getOrNull()

    private data class Tag(val type: Int, val count: Int, val value: Int)

    private fun read(channel: FileChannel): Bitmap? {
        fun fill(target: ByteBuffer, offset: Long) {
            target.clear()
            channel.position(offset)
            while (target.hasRemaining()) check(channel.read(target) > 0) { "Unexpected end of TIFF" }
            target.flip()
        }
        fun bytes(position: Long, count: Int) = ByteBuffer.allocate(count).order(ByteOrder.LITTLE_ENDIAN).also { fill(it, position) }
        val header = bytes(0, 8)
        if (header.getInt(0) != 0x002a4949) return null
        val ifd = header.getInt(4).toLong() and 0xffffffffL
        val total = bytes(ifd, 2).short.toInt() and 65535
        if (total !in 1..128) return null
        val directory = bytes(ifd + 2, total * 12)
        val tags = HashMap<Int, Tag>(total)
        repeat(total) {
            val id = directory.short.toInt() and 65535
            tags[id] = Tag(directory.short.toInt() and 65535, directory.int, directory.int)
        }
        fun one(id: Int): Int? = tags[id]?.takeIf { it.count == 1 }?.let {
            when (it.type) { 3 -> it.value and 65535; 4 -> it.value; else -> null }
        }
        val width = one(256) ?: return null
        val height = one(257) ?: return null
        if (width !in 1..16384 || height !in 1..16384 || one(259) != 1 || one(262) != 2 || one(277) != 3 ||
            one(278) != height || one(284) != 1 || (one(274) ?: 1) != 1) return null
        val bits = tags[258]?.takeIf { it.type == 3 && it.count == 3 } ?: return null
        val values = bytes(bits.value.toLong() and 0xffffffffL, 6)
        if (List(3) { values.short.toInt() }.any { it != 16 }) return null
        val offset = one(273)?.toLong()?.and(0xffffffffL) ?: return null
        val imageBytes = width * height.toLong() * 6
        if (one(279)?.toLong() != imageBytes || offset + imageBytes > channel.size()) return null

        val dx = options.size.width.pxOrElse { width }.toDouble() / width
        val dy = options.size.height.pxOrElse { height }.toDouble() / height
        val factor = if (options.scale == Scale.FILL) maxOf(dx, dy) else minOf(dx, dy)
        val scale = minOf(1.0, factor, 4096.0 / maxOf(width, height))
        val outWidth = (width * scale).roundToInt().coerceAtLeast(1)
        val outHeight = (height * scale).roundToInt().coerceAtLeast(1)
        val output = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
        val row = ByteBuffer.allocate(width * 6).order(ByteOrder.LITTLE_ENDIAN)
        val pixels = IntArray(outWidth)
        val columns = IntArray(outWidth) { ((it + 0.5) * width / outWidth).toInt() * 6 }
        for (y in 0 until outHeight) {
            val sampledRow = ((y + 0.5) * height / outHeight).toInt()
            fill(row, offset + sampledRow * width.toLong() * 6)
            for (x in 0 until outWidth) {
                val col = columns[x]
                val r = (row.getShort(col).toInt() and 65535) ushr 8
                val g = (row.getShort(col + 2).toInt() and 65535) ushr 8
                val b = (row.getShort(col + 4).toInt() and 65535) ushr 8
                pixels[x] = 0xff000000.toInt() or (r shl 16) or (g shl 8) or b
            }
            output.setPixels(pixels, 0, outWidth, 0, y, outWidth, 1)
        }
        return output
    }

    class Factory : Decoder.Factory {
        override fun create(result: SourceResult, options: Options, imageLoader: ImageLoader): Decoder? =
            if (result.mimeType == "image/tiff" || result.mimeType == "image/x-tiff") JtlTiffDecoder(result, options) else null
    }
}
