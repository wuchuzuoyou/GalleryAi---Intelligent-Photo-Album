package com.galleryai.film

import com.galleryai.jtl.JtlXmpWriter
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JtlFilmTagTest {
    @get:Rule val temp = TemporaryFolder()

    private val tag = FilmTag.Info(
        "jtl", "classic", """{"ev":42,"curves":[[0,10000]]}""",
        "content://media/external/images/media/17?q=a&b=1", "花 & 叶 <2>.dng", "tiff",
    )

    @Test
    fun xmpRoundTripsSourceAndSettings() {
        assertEquals(tag, FilmTag.parseXmp(FilmTag.xmpPacket(tag)))
    }

    @Test
    fun tiffAppendPreservesAllOriginalBytesExceptDirectoryPointer() {
        val original = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x002a4949).putInt(8).putShort(1)
            .putShort(273).putShort(4).putInt(1).putInt(26).putInt(0).putInt(0x12345678).array()
        val file = temp.newFile().apply { writeBytes(original) }
        val output = ByteArrayOutputStream()
        val packet = FilmTag.xmpPacket(tag).toByteArray()
        JtlXmpWriter.writeTiff(file, output, packet)
        val written = output.toByteArray()
        assertArrayEquals(original.copyOfRange(8, 30), written.copyOfRange(8, 30))
        val tiff = ByteBuffer.wrap(written).order(ByteOrder.LITTLE_ENDIAN)
        val ifd = tiff.getInt(4)
        assertEquals(2.toShort(), tiff.getShort(ifd))
        assertEquals(26, tiff.getInt(ifd + 10))
        assertEquals(700.toShort(), tiff.getShort(ifd + 14))
        val offset = tiff.getInt(ifd + 22)
        assertArrayEquals(packet, written.copyOfRange(offset, offset + packet.size))
    }
}
