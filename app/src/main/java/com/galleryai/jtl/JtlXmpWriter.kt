package com.galleryai.jtl

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Adds XMP without decoding the image or rewriting its color profile. */
internal object JtlXmpWriter {
    private const val XMP_TAG = 700
    private const val TIFF_ENTRY_SIZE = 12

    fun writeJpeg(file: File, target: OutputStream, packet: ByteArray) {
        val signature = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)
        val size = 2 + signature.size + packet.size
        require(size <= 0xffff)
        val output = DataOutputStream(target)
        DataInputStream(file.inputStream().buffered()).use { input ->
            check(input.readUnsignedShort() == 0xffd8) { "无效的 JPEG 成片。" }
            output.writeShort(0xffd8)
            var marker = input.readUnsignedShort()
            while (marker == 0xffe0) {
                // Keep JFIF APP0 immediately after the start marker.
                val length = input.readUnsignedShort()
                check(length >= 2)
                val payload = ByteArray(length - 2).also(input::readFully)
                output.writeShort(marker)
                output.writeShort(length)
                output.write(payload)
                marker = input.readUnsignedShort()
            }
            output.writeShort(0xffe1)
            output.writeShort(size)
            output.write(signature)
            output.write(packet)
            output.writeShort(marker)
            input.copyTo(output)
        }
    }

    fun writeTiff(file: File, target: OutputStream, packet: ByteArray) {
        fun littleEndian(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(entry: ByteArray) = littleEndian(entry).getShort(0).toInt() and 0xffff
        fun align(value: Long) = (value + 1) and -2L

        val length = file.length()
        val xmpOffset = align(length)
        val directoryOffset = align(xmpOffset + packet.size)
        require(directoryOffset <= 0xffffffffL && packet.size > 4)
        val header = ByteArray(8)
        val entries = mutableListOf<ByteArray>()
        val nextDirectory = ByteArray(4)
        RandomAccessFile(file, "r").use { input ->
            input.readFully(header)
            val tiff = littleEndian(header)
            check(tiff.getInt(0) == 0x002a4949) { "无效的 TIFF 成片。" }
            val offset = tiff.getInt(4).toLong() and 0xffffffffL
            check(offset in 8..(length - 6))
            input.seek(offset)
            val count = java.lang.Short.reverseBytes(input.readShort()).toInt() and 0xffff
            check(count in 1..65534 && offset + 6L + count * TIFF_ENTRY_SIZE <= length)
            repeat(count) {
                val entry = ByteArray(TIFF_ENTRY_SIZE).also(input::readFully)
                if (tag(entry) != XMP_TAG) entries += entry
            }
            input.readFully(nextDirectory)
            tiff.putInt(4, directoryOffset.toInt())
        }
        val xmpEntry = ByteArray(TIFF_ENTRY_SIZE)
        littleEndian(xmpEntry).putShort(XMP_TAG.toShort()).putShort(1).putInt(packet.size).putInt(xmpOffset.toInt())
        entries += xmpEntry
        entries.sortBy(::tag)

        // Append a replacement directory. Existing strip, profile and EXIF offsets still point to the original bytes.
        target.write(header)
        DataInputStream(file.inputStream().buffered()).use { input ->
            input.readFully(ByteArray(header.size))
            input.copyTo(target)
        }
        if (length != xmpOffset) target.write(0)
        target.write(packet)
        if (xmpOffset + packet.size != directoryOffset) target.write(0)
        target.write(entries.size and 0xff)
        target.write(entries.size ushr 8)
        entries.forEach { target.write(it) }
        target.write(nextDirectory)
    }
}
