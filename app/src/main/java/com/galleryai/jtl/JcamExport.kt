package com.galleryai.jtl

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.galleryai.film.FilmEngines
import com.galleryai.film.FilmTag
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal enum class JtlExportFormat(val key: String, val title: String) {
    /** 默认项，排第一：导出面板默认选中它。 */
    JPEG("jpeg", "最高质量 JPEG · 4:4:4"),
    TIFF("tiff", "16 位无损 TIFF"),
    DNG("dng", "10 位 Linear DNG"),
}

internal data class JtlExportRequest(
    val uri: Uri,
    val displayName: String,
    val profile: String,
    val previewEdge: Int,
    val grade: String,
    val format: JtlExportFormat,
) {
    val title: String get() {
        val look = FilmEngines.JTL.looks.first { it.id == profile }
        return "${FilmEngines.JTL.displayName} · ${look.label}"
    }
}

internal object JcamExport {
    private data class Tag(val id: Int, val type: Int, val count: Int, val value: ByteArray)

    fun linearDng(pixels: File, width: Int, height: Int): File {
        require(width > 0 && height > 0)
        val expected = ((width * 30L + 7) / 8) * height
        require(expected == pixels.length() && expected <= Int.MAX_VALUE) { "Linear DNG 像素数据不完整。" }
        fun numbers(tag: Int, type: Int, vararg values: Int): Tag {
            val size = when (type) { 3 -> 2; 4, 5, 10 -> 4; else -> 1 }
            val bytes = ByteBuffer.allocate(values.size * size).order(ByteOrder.LITTLE_ENDIAN)
            for (value in values) when (size) {
                1 -> bytes.put(value.toByte())
                2 -> bytes.putShort(value.toShort())
                else -> bytes.putInt(value)
            }
            return Tag(tag, type, values.size / if (type == 5 || type == 10) 2 else 1, bytes.array())
        }
        val name = "GalleryAI JTL Linear sRGB\u0000".toByteArray(Charsets.US_ASCII)
        val matrix = intArrayOf(3240454, -1537139, -498531, -969266, 1876011, 41556, 55643, -204026, 1057225)
        val rationalMatrix = matrix.flatMap { listOf(it, 1_000_000) }.toIntArray()
        val fields = listOf(
            numbers(256, 4, width), numbers(257, 4, height), numbers(258, 3, 10, 10, 10),
            numbers(259, 3, 1), numbers(262, 3, 34892), numbers(273, 4, 0), numbers(274, 3, 1),
            numbers(277, 3, 3), numbers(278, 4, height), numbers(279, 4, expected.toInt()), numbers(284, 3, 1),
            numbers(50706, 1, 1, 4, 0, 0), numbers(50707, 1, 1, 1, 0, 0), Tag(50708, 2, name.size, name),
            numbers(50717, 4, 1023, 1023, 1023), numbers(50721, 10, *rationalMatrix),
            numbers(50728, 5, 1, 1, 1, 1, 1, 1), numbers(50778, 3, 21),
        )
        val inlineEnd = 8 + 2 + fields.size * 12 + 4
        val footer = fields.filter { it.value.size > 4 }.sumOf { (it.value.size + 1) and -2 }
        val header = ByteBuffer.allocate(inlineEnd + footer).order(ByteOrder.LITTLE_ENDIAN)
        header.putShort(0x4949).putShort(42).putInt(8).putShort(fields.size.toShort())
        var auxiliary = inlineEnd
        for (field in fields) {
            header.putShort(field.id.toShort()).putShort(field.type.toShort()).putInt(field.count)
            if (field.id == 273) header.putInt(header.capacity())
            else if (field.value.size <= 4) header.put(field.value.copyOf(4))
            else {
                header.putInt(auxiliary)
                field.value.copyInto(header.array(), auxiliary)
                auxiliary += (field.value.size + 1) and -2
            }
        }
        val result = File(pixels.parentFile, "render.dng")
        result.outputStream().buffered().use { out ->
            out.write(header.array())
            pixels.inputStream().use { it.copyTo(out) }
        }
        return result
    }

    fun saveRender(
        context: Context,
        session: JcamRuntime.Session,
        event: JSONObject,
        request: JtlExportRequest,
        beforePublish: () -> Unit,
    ): Uri {
        val name = request.displayName.substringBeforeLast('.').take(80) +
            "-JTL-${request.profile}-${System.currentTimeMillis()}"
        val (file, extension, mime) = when (request.format) {
            JtlExportFormat.DNG -> Triple(
                linearDng(session.file(event, "pixels"), event.getInt("width"), event.getInt("height")),
                "dng", "image/x-adobe-dng",
            )
            JtlExportFormat.JPEG -> Triple(session.file(event, "jpeg"), "jpg", "image/jpeg")
            JtlExportFormat.TIFF -> Triple(session.file(event, "tiff"), "tiff", "image/tiff")
        }
        val info = FilmTag.Info(
            engineId = FilmEngines.JTL.id,
            lookId = request.profile,
            params = request.grade,
            source = request.uri.toString(),
            sourceName = request.displayName,
            format = request.format.key,
        )
        return save(context, name, file, extension, mime, info, beforePublish)
    }

    private fun save(
        context: Context, name: String, file: File, extension: String, mime: String,
        info: FilmTag.Info, beforePublish: () -> Unit,
    ): Uri {
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val packet = FilmTag.xmpPacket(info).toByteArray(Charsets.UTF_8)
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$name.$extension")
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/GalleryAI/JTL")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val item = checkNotNull(resolver.insert(collection, values)) { "无法创建显影文件。" }
        try {
            checkNotNull(resolver.openOutputStream(item)).buffered().use { output ->
                if (extension == "jpg") JtlXmpWriter.writeJpeg(file, output, packet)
                else JtlXmpWriter.writeTiff(file, output, packet)
            }
            beforePublish()
            val publish = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            check(resolver.update(item, publish, null, null) == 1)
            return item
        } catch (error: Throwable) {
            runCatching { resolver.delete(item, null, null) }
            throw error
        }
    }
}
