package com.galleryai.film

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Ultra HDR（JPEG_R）容器组装：主图 SDR JPEG + 增益图 JPEG + MPF + GContainer XMP。
 *
 * 为什么不靠 `Bitmap.compress`：本工程的成片是 **4:4:4 JPEG**（`HncsRaw.encodeJpeg444`），
 * 而 Skia 的 `SkJpegGainmapEncoder` 只在走 `Bitmap.compress` 时触发。若要同时保住 4:4:4
 * 与 Ultra HDR，只能自己按 JPEG 段拼装 —— 与 AnyCam `core/output.py: save_uhdr_jpeg` 同构。
 *
 * 结构（ISO 21496-1 + Google GContainer）：
 * ```
 * SOI APP1(XMP: GContainer 目录) APP2(ISO 21496-1 头) APP2(MPF) 主图数据 EOI
 * 增益图 JPEG（自带 APP1 hdrgm XMP + APP2 ISO 头）
 * ```
 */
object UltraHdrWriter {

    /** `math.log2(5.0)`：增益上限 5×，与 AnyCam 的 `gain_map_max` 一致。 */
    const val GAIN_MAP_MAX = 2.3219281f

    private const val DENOM = 1048576L

    private val XMP_HEAD = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.UTF_8)
    private val ISO_NS = "urn:iso:std:iso:ts:21496:-1\u0000".toByteArray(Charsets.UTF_8)

    /**
     * @param sdrJpeg 主图（4:4:4）JPEG 字节
     * @param gainJpeg 增益图 JPEG 字节（RGB 三通道，值即 `log(ratio)/ln5 × 255`）
     */
    fun assemble(sdrJpeg: ByteArray, gainJpeg: ByteArray, icc: ByteArray? = null): ByteArray {
        val gainWithMeta = insertSegments(
            gainJpeg,
            listOf(
                0xE1 to (XMP_HEAD + gainXmp()),
                0xE2 to (ISO_NS + isoHeader()),
            ),
        )

        val priXmp = XMP_HEAD + containerXmp(gainWithMeta.size)
        val isoPri = ISO_NS + ByteArray(4)
        val mpfDummy = buildMpf(0, gainWithMeta.size, 0)

        // ICC 位置与相机原生一致：Exif → XMP/ICC → ISO → MPF。
        // Ultra HDR 的主图必须是可解释的 sRGB/P3，缺 ICC 时部分查看器会跳过 HDR 渲染。
        val priSegs = ArrayList<Pair<Int, ByteArray>>()
        priSegs += 0xE1 to priXmp
        if (icc != null && icc.isNotEmpty()) priSegs += 0xE2 to iccSegment(icc)
        priSegs += 0xE2 to isoPri
        priSegs += 0xE2 to mpfDummy
        val priTmp = insertSegments(sdrJpeg, priSegs)
        val mpfPos = indexOf(
            priTmp,
            byteArrayOf('M'.code.toByte(), 'P'.code.toByte(), 'F'.code.toByte(), 0),
        )
        require(mpfPos > 0) { "组装失败：找不到 MPF 段" }
        val tiffStart = mpfPos + 4
        val mpfReal = buildMpf(priTmp.size, gainWithMeta.size, priTmp.size - tiffStart)
        require(mpfReal.size == mpfDummy.size) { "MPF 长度不一致" }

        val tailStart = mpfPos + mpfDummy.size
        val priFinal = ByteArray(priTmp.size)
        System.arraycopy(priTmp, 0, priFinal, 0, mpfPos)
        System.arraycopy(mpfReal, 0, priFinal, mpfPos, mpfReal.size)
        System.arraycopy(priTmp, tailStart, priFinal, mpfPos + mpfReal.size, priTmp.size - tailStart)

        val out = ByteArrayOutputStream(priFinal.size + gainWithMeta.size)
        out.write(priFinal)
        out.write(gainWithMeta)
        return out.toByteArray()
    }

    private fun gainXmp(): ByteArray = (
        "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">" +
            "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
            "<rdf:Description xmlns:hdrgm=\"http://ns.adobe.com/hdr-gain-map/1.0/\" " +
            "hdrgm:Version=\"1.0\" hdrgm:GainMapMin=\"0\" " +
            "hdrgm:GainMapMax=\"" + fmt(GAIN_MAP_MAX) + "\" hdrgm:Gamma=\"1\" " +
            "hdrgm:OffsetSDR=\"0\" hdrgm:OffsetHDR=\"0\" " +
            "hdrgm:HDRCapacityMin=\"0\" hdrgm:HDRCapacityMax=\"" + fmt(GAIN_MAP_MAX) + "\" " +
            "hdrgm:BaseRenditionIsHDR=\"False\"/>" +
            "</rdf:RDF></x:xmpmeta>"
        ).toByteArray(Charsets.UTF_8)

    private fun containerXmp(gainLen: Int): ByteArray = (
        "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">" +
            "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
            "<rdf:Description xmlns:Container=\"http://ns.google.com/photos/1.0/container/\" " +
            "xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\" " +
            "xmlns:hdrgm=\"http://ns.adobe.com/hdr-gain-map/1.0/\" hdrgm:Version=\"1.0\">" +
            "<Container:Directory><rdf:Seq>" +
            "<rdf:li rdf:parseType=\"Resource\">" +
            "<Container:Item Item:Semantic=\"Primary\" Item:Mime=\"image/jpeg\"/></rdf:li>" +
            "<rdf:li rdf:parseType=\"Resource\">" +
            "<Container:Item Item:Semantic=\"GainMap\" Item:Mime=\"image/jpeg\" " +
            "Item:Length=\"" + gainLen + "\"/></rdf:li>" +
            "</rdf:Seq></Container:Directory>" +
            "</rdf:Description></rdf:RDF></x:xmpmeta>"
        ).toByteArray(Charsets.UTF_8)

    /** ISO 21496-1 增益图参数：3 通道的 (min=0, max, denom) + gamma/offset/方向。 */
    private fun isoHeader(): ByteArray {
        val gmax = Math.round(GAIN_MAP_MAX.toDouble() * DENOM).toInt()
        return ByteBuffer.allocate(61).order(ByteOrder.BIG_ENDIAN).apply {
            putS(0)
            putS(0)
            put(0x40)
            putInt(0); putInt(1); putInt(gmax); putInt(DENOM.toInt())
            putInt(0); putInt(1); putInt(gmax); putInt(DENOM.toInt())
            putInt(1); putInt(1); putInt(0); putInt(1); putInt(0); putInt(1)
        }.array()
    }

    /**
     * MPF 段："MPF\0" + 大端 TIFF 头 + IFD0（3 条）+ 2 条 MPEntry，共 86 字节。
     *
     * @param primarySize 主图字节数（含所有 APP 段）
     * @param gainSize 增益图字节数
     * @param gainOffset 增益图相对 TIFF 头的偏移
     */
    private fun buildMpf(primarySize: Int, gainSize: Int, gainOffset: Int): ByteArray {
        val buf = ByteBuffer.allocate(4 + 8 + 42 + 32).order(ByteOrder.BIG_ENDIAN)
        buf.put('M'.code.toByte()); buf.put('P'.code.toByte()); buf.put('F'.code.toByte()); buf.put(0)
        buf.put('M'.code.toByte()); buf.put('M'.code.toByte())
        buf.putS(42); buf.putInt(8)
        buf.putS(3)
        buf.putS(0xB000); buf.putS(7); buf.putInt(4); buf.putInt(0x30313030)
        buf.putS(0xB001); buf.putS(4); buf.putInt(1); buf.putInt(2)
        buf.putS(0xB002); buf.putS(7); buf.putInt(32); buf.putInt(50)
        buf.putInt(0)
        buf.putInt(0x00030000); buf.putInt(primarySize); buf.putInt(0); buf.putS(0); buf.putS(0)
        buf.putInt(0); buf.putInt(gainSize); buf.putInt(gainOffset); buf.putS(0); buf.putS(0)
        return buf.array()
    }

    private fun ByteBuffer.putS(v: Int) {
        put((v shr 8).toByte())
        put(v.toByte())
    }

    /** 给普通 JPEG 补一段 ICC（插在 Exif 之后）。 */
    fun withIcc(jpeg: ByteArray, icc: ByteArray): ByteArray = insertSegments(jpeg, listOf(0xE2 to iccSegment(icc)))

    /** 在主图 SOI（及其后的 APP0）之后插入若干 APP 段。 */
    private fun insertSegments(jpeg: ByteArray, segments: List<Pair<Int, ByteArray>>): ByteArray {
        require(jpeg.size > 4 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) { "不是 JPEG" }
        var pos = 2
        // 跳过 SOI 之后连续的 APP0(JFIF) / APP1(Exif)：与相机原生顺序一致，
        // Exif 保持在最前，XMP/ICC/ISO/MPF 紧随其后。
        while (pos + 3 < jpeg.size && jpeg[pos] == 0xFF.toByte()) {
            val marker = jpeg[pos + 1].toInt() and 0xFF
            if (marker != 0xE0 && marker != 0xE1) break
            val len = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            pos += 2 + len
        }
        val extra = segments.sumOf { 4 + it.second.size }
        val out = ByteArray(pos + extra + (jpeg.size - pos))
        System.arraycopy(jpeg, 0, out, 0, pos)
        var at = pos
        for ((marker, payload) in segments) {
            val len = payload.size + 2
            out[at++] = 0xFF.toByte()
            out[at++] = marker.toByte()
            out[at++] = ((len shr 8) and 0xFF).toByte()
            out[at++] = (len and 0xFF).toByte()
            System.arraycopy(payload, 0, out, at, payload.size)
            at += payload.size
        }
        System.arraycopy(jpeg, pos, out, at, jpeg.size - pos)
        return out
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    /** ICC 段：`ICC_PROFILE\0` + seq(1) + total(1) + 数据。单块足够（sRGB ≈ 588B）。 */
    private fun iccSegment(icc: ByteArray): ByteArray {
        val head = "ICC_PROFILE\u0000".toByteArray(Charsets.ISO_8859_1)
        return ByteArray(head.size + 2 + icc.size).also { out ->
            System.arraycopy(head, 0, out, 0, head.size)
            out[head.size] = 1
            out[head.size + 1] = 1
            System.arraycopy(icc, 0, out, head.size + 2, icc.size)
        }
    }

    private fun fmt(v: Float): String = String.format(java.util.Locale.US, "%.6f", v)
}
