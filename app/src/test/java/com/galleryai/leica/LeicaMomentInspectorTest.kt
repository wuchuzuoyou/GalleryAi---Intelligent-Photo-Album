package com.galleryai.leica

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 徕卡一瞬判定：老版本 / 变体格式的兼容边界。
 *
 * 全部用合成字节块（[LeicaMomentInspector.inspect] 是纯函数），覆盖：
 * 标准 MONOPAN、无底图变体、改名条目、只有 EXIF 0x88B0=2、普通照片负例。
 */
class LeicaMomentInspectorTest {

    private fun bytes(s: String) = s.toByteArray(Charsets.ISO_8859_1)

    private fun inspect(vararg parts: ByteArray): LeicaMomentInfo {
        val all = parts.reduce { a, b -> a + b }
        return LeicaMomentInspector.inspect(all, all.size)
    }

    /** 官方直出样本的条目形态（IMG_20260914_163956.jpg 实测）。 */
    private fun item(
        name: String,
        length: String,
        offset: String,
        useMain: String,
        w: String = "4096",
        h: String = "3072",
    ) = bytes(
        "<rdf:li rdf:parseType=\"Resource\">" +
            "<MiContainer:Item MiItem:name=\"Primary\" MiItem:SHA_Start=\"SOS\"/>" +
            "</rdf:li><rdf:li rdf:parseType=\"Resource\">" +
            "<MiContainer:Item MiItem:name=\"$name\" MiItem:length=\"$length\" " +
            "MiItem:Offset=\"$offset\" MiItem:OffsetType=\"EOF\" MiItem:Mime=\"image/jpeg\" " +
            "MiItem:width=\"$w\" MiItem:height=\"$h\" MiItem:Orient=\"0\" " +
            "MiItem:UseMainImage=\"$useMain\" MiItem:SHA_length=\"$length\"/>" +
            "</rdf:li>",
    )

    @Test
    fun standardMonopanWithBase() {
        val info = inspect(item("Legend.MONOPAN", "985982", "985982", "0"))
        assertTrue(info.detected)
        assertEquals(LeicaTagSource.XMP_ITEM, info.source)
        assertEquals("Legend.MONOPAN", info.itemName)
        assertTrue(info.hasCleanBase)
        assertEquals(985982L, info.baseBytes)
        assertEquals(985982L, info.baseOffsetFromEof)
        assertEquals(4096, info.baseWidth)
        assertEquals(3072, info.baseHeight)
    }

    /** `UseMainImage="1"` + length 0：老版本/无底图变体。 */
    @Test
    fun useMainImageVariantHasNoBase() {
        val info = inspect(item("Legend.MONOPAN", "0", "0", "1"))
        assertTrue(info.detected)
        assertFalse(info.hasCleanBase)
        assertEquals(0L, info.baseBytes)
    }

    /** 条目改名（小米改过命名）：前缀通配必须仍然认得出。 */
    @Test
    fun renamedLegendItemStillDetected() {
        val info = inspect(item("Legend.M3", "123456", "123456", "0"))
        assertTrue(info.detected)
        assertEquals("Legend.M3", info.itemName)
        assertTrue(info.hasCleanBase)
        assertEquals(123456L, info.baseBytes)
    }

    /** SHA_length 以下划线结尾，不能被当成底图长度。 */
    @Test
    fun shaLengthIsNotMistakenForBaseLength() {
        val info = inspect(
            bytes(
                "<MiContainer:Item MiItem:name=\"Legend.MONOPAN\" MiItem:SHA_length=\"777\"/>",
            ),
        )
        assertTrue(info.detected)
        assertFalse(info.hasCleanBase)
    }

    /** 只有 EXIF 0x88B0=2（模块改写、XMP 被剥离）：大端条目形态。 */
    @Test
    fun essentialTagBigEndian() {
        val info = inspect(
            bytes("Exif\u0000\u0000MM"),
            byteArrayOf(0x88.toByte(), 0xB0.toByte(), 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x02),
        )
        assertTrue(info.detected)
        assertEquals(LeicaTagSource.EXIF_ESSENTIAL, info.source)
        assertNull(info.itemName)
        assertFalse(info.hasCleanBase)
    }

    /** 小端（Intel）条目形态也要认。 */
    @Test
    fun essentialTagLittleEndian() {
        val info = inspect(
            bytes("Exif\u0000\u0000II"),
            byteArrayOf(0xB0.toByte(), 0x88.toByte(), 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00),
        )
        assertTrue(info.detected)
        assertEquals(LeicaTagSource.EXIF_ESSENTIAL, info.source)
    }

    /** 负例：普通照片同样带 0x88B0=0（真机实测），不能误判成徕卡一瞬。 */
    @Test
    fun plainPhotoWithZeroEssentialTagIsNotMoment() {
        val info = inspect(
            bytes("Exif\u0000\u0000MM"),
            byteArrayOf(0x88.toByte(), 0xB0.toByte(), 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00),
            bytes("<x:xmpmeta>ordinary photo, no legend item</x:xmpmeta>"),
        )
        assertFalse(info.detected)
        assertEquals(LeicaTagSource.NONE, info.source)
    }

    @Test
    fun shortOrEmptyInputIsSafe() {
        assertFalse(LeicaMomentInspector.inspect(ByteArray(0), 0).detected)
        assertFalse(LeicaMomentInspector.inspect(ByteArray(8), 8).detected)
    }

    // ---- 旧版导出（无任何内容标记，只能靠命名/落盘目录） ----

    @Test
    fun legacyExportRecognisedByNamingOrBucket() {
        // 命名约定
        assertTrue(LeicaLegacyNaming.isLegacyExport("LEICA_20260913_000548.jpg", null))
        assertTrue(LeicaLegacyNaming.isLegacyExport("LEICA_20260913_000548.JPG", "Camera"))
        // 落盘目录（Pictures/LeicaMoment → bucket LeicaMoment）
        assertTrue(LeicaLegacyNaming.isLegacyExport("anything.jpg", "LeicaMoment"))
    }

    @Test
    fun ordinaryPhotosAreNotMistakenForLegacyExport() {
        assertFalse(LeicaLegacyNaming.isLegacyExport("IMG_20260914_163956.jpg", "Camera"))
        assertFalse(
            LeicaLegacyNaming.isLegacyExport(
                "Screenshot_2026-11-07-22-32-03-716_com.galleryai.jpg", "Screenshots",
            ),
        )
        assertFalse(LeicaLegacyNaming.isLegacyExport("mmexport1793795729691.jpg", "WeiXin"))
        // 非 JPEG 一律不认（PNG 导出走过的不是同一条链路）
        assertFalse(LeicaLegacyNaming.isLegacyExport("LEICA_20260913_000548.png", null))
    }
}
