package com.galleryai.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DngPreviewLoaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun findsLargestEmbeddedJpegPreviewInSubIfdAndPreservesOrientation() {
        val smallThumb = fakeJpegWithExifOrientation(orientation = 0)
        val fullPreview = fakeJpegWithExifOrientation(orientation = 6, extraPad = 4096)

        val dng = writeSyntheticDngWithSubIfdJpegs(
            ifd0Orientation = 6,
            smallThumb = smallThumb,
            fullPreview = fullPreview,
            fullW = 4080,
            fullH = 3072,
        )

        val found = RandomAccessFile(dng, "r").use { raf ->
            DngPreviewLoader.findEmbeddedJpeg(raf.channel)
        }
        assertNotNull(found)
        found!!
        assertEquals(4080, found.width)
        assertEquals(3072, found.height)
        assertEquals(fullPreview.size.toLong(), found.length)
        assertEquals(6, found.ifd0Orientation)
        assertEquals(6, found.exifOrientation)
        assertEquals(6, found.orientation)
    }

    @Test
    fun fallsBackToIfd0OrientationWhenEmbeddedJpegHasNoExif() {
        val fullPreview = fakeJpegWithExifOrientation(orientation = 0, extraPad = 2048)
        val dng = writeSyntheticDngWithSubIfdJpegs(
            ifd0Orientation = 8,
            smallThumb = null,
            fullPreview = fullPreview,
            fullW = 4080,
            fullH = 3072,
        )

        val found = RandomAccessFile(dng, "r").use { raf ->
            DngPreviewLoader.findEmbeddedJpeg(raf.channel)
        }
        assertNotNull(found)
        found!!
        assertEquals(8, found.ifd0Orientation)
        assertEquals(0, found.exifOrientation)
        assertEquals(8, found.orientation)
    }

    @Test
    fun computeSampleSizeNeverUndersamplesBelowTargetViewport() {
        // Portrait 3072x4080 on 1260x1673 viewport -> sample=2 gives 1536x2040 (>= 1260x1673)
        assertEquals(2, DngPreviewLoader.computeSampleSize(3072, 4080, 1260, 1673))
        // On 1600x2133 viewport -> 3072/2=1536 < 1600 -> sample=1 (full 3072x4080)
        assertEquals(1, DngPreviewLoader.computeSampleSize(3072, 4080, 1600, 2133))
        // Landscape 4080x3072 on 1260x948 viewport -> sample=2 gives 2040x1536
        assertEquals(2, DngPreviewLoader.computeSampleSize(4080, 3072, 1260, 948))
    }

    @Test
    fun locatesEmbeddedPreviewInReal17UltraSamplesWhenPresent() {
        val dir = File(
            "<home>/.gemini/antigravity/brain/5d1e3bc3-d8b2-48ce-b095-7ea63102678c/scratch/17U",
        )
        val cases = listOf(
            Triple("IMG_20261119_153256.dng", 4096, 3072),
            Triple("IMG_20261119_162514.dng", 4080, 3072),
            Triple("IMG_20261205_133956.dng", 4080, 3072),
        )
        for ((name, expW, expH) in cases) {
            val file = File(dir, name)
            assumeTrue("Local 17U sample DNG not present: $name", file.isFile)
            val found = RandomAccessFile(file, "r").use { raf ->
                DngPreviewLoader.findEmbeddedJpeg(raf.channel)
            }
            assertNotNull(name, found)
            found!!
            assertEquals(name, expW, found.width)
            assertEquals(name, expH, found.height)
            assertEquals(name, 6, found.ifd0Orientation)
            assertEquals(name, 6, found.exifOrientation)
            assertEquals(name, 6, found.orientation)
        }
    }

    private fun fakeJpegWithExifOrientation(orientation: Int, extraPad: Int = 1536): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte())) // SOI
        if (orientation in 1..8) {
            val tiff = ByteArrayOutputStream()
            // II * 42 -> ifd0=8 -> 1 entry(Orientation=274, SHORT=3, count=1, val=orientation) -> next=0
            val buf = ByteBuffer.allocate(8 + 2 + 12 + 4).order(ByteOrder.LITTLE_ENDIAN)
            buf.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(8)
            buf.putShort(1)
            buf.putShort(274).putShort(3).putInt(1).putShort(orientation.toShort()).putShort(0)
            buf.putInt(0)
            tiff.write(buf.array())
            val exifPayload = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiff.toByteArray()
            val segLen = exifPayload.size + 2
            out.write(0xFF)
            out.write(0xE1)
            out.write((segLen ushr 8) and 0xFF)
            out.write(segLen and 0xFF)
            out.write(exifPayload)
        }
        out.write(ByteArray(extraPad))
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte())) // EOI
        return out.toByteArray()
    }

    private fun writeSyntheticDngWithSubIfdJpegs(
        ifd0Orientation: Int,
        smallThumb: ByteArray?,
        fullPreview: ByteArray,
        fullW: Int,
        fullH: Int,
    ): File {
        data class Entry(val tag: Int, val type: Int, val count: Int, val valueOrOffset: Int)

        val subIfds = if (smallThumb != null) 2 else 1
        val ifd0Count = 6 // width, height, compression(7), photometric(32803 CFA), orientation, subIFDs
        val ifd0Offset = 8
        val ifd0Size = 2 + ifd0Count * 12 + 4

        val subPtrsOffset = ifd0Offset + ifd0Size
        val subPtrsSize = if (subIfds > 1) subIfds * 4 else 0

        val subFullOffset = subPtrsOffset + subPtrsSize
        val subFullCount = 7
        val subFullSize = 2 + subFullCount * 12 + 4

        val subSmallOffset = subFullOffset + subFullSize
        val subSmallCount = if (smallThumb != null) 6 else 0
        val subSmallSize = if (smallThumb != null) 2 + subSmallCount * 12 + 4 else 0

        val payloadStart = subSmallOffset + subSmallSize
        val fullDataOffset = payloadStart
        val smallDataOffset = fullDataOffset + fullPreview.size

        fun writeIfd(entries: List<Entry>, next: Int = 0): ByteArray {
            val sorted = entries.sortedBy { it.tag }
            val bb = ByteBuffer.allocate(2 + sorted.size * 12 + 4).order(ByteOrder.LITTLE_ENDIAN)
            bb.putShort(sorted.size.toShort())
            for (e in sorted) {
                bb.putShort(e.tag.toShort())
                bb.putShort(e.type.toShort())
                bb.putInt(e.count)
                bb.putInt(e.valueOrOffset)
            }
            bb.putInt(next)
            return bb.array()
        }

        val ifd0Entries = listOf(
            Entry(256, 4, 1, fullW),
            Entry(257, 4, 1, fullH),
            Entry(259, 3, 1, 7),
            Entry(262, 3, 1, 32803), // CFA raw (must NOT be chosen as JPEG preview)
            Entry(274, 3, 1, ifd0Orientation),
            Entry(330, 4, subIfds, if (subIfds == 1) subFullOffset else subPtrsOffset),
        )
        val fullSubEntries = listOf(
            Entry(256, 4, 1, fullW),
            Entry(257, 4, 1, fullH),
            Entry(259, 3, 1, 7),
            Entry(262, 3, 1, 6),
            Entry(273, 4, 1, fullDataOffset),
            Entry(277, 3, 1, 3),
            Entry(279, 4, 1, fullPreview.size),
        )

        val out = ByteArrayOutputStream()
        val head = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(ifd0Offset).array()
        out.write(head)
        out.write(writeIfd(ifd0Entries))
        if (subIfds > 1) {
            val ptrs = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(subSmallOffset).putInt(subFullOffset).array()
            out.write(ptrs)
        }
        out.write(writeIfd(fullSubEntries))
        if (smallThumb != null) {
            val smallSubEntries = listOf(
                Entry(256, 4, 1, 320),
                Entry(257, 4, 1, 240),
                Entry(259, 3, 1, 6),
                Entry(262, 3, 1, 6),
                Entry(513, 4, 1, smallDataOffset),
                Entry(514, 4, 1, smallThumb.size),
            )
            out.write(writeIfd(smallSubEntries))
        }
        out.write(fullPreview)
        if (smallThumb != null) out.write(smallThumb)

        val file = tmp.newFile("preview_test.dng")
        file.writeBytes(out.toByteArray())
        return file
    }
}
