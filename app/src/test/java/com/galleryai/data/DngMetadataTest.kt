package com.galleryai.data

import com.galleryai.dcp.DcpLens
import com.galleryai.dcp.DcpParser
import com.galleryai.dcp.DcpProfile
import com.galleryai.film.DcpCalibration
import com.galleryai.film.LeicaColorTemperature
import com.galleryai.film.LeicaDcpBridge
import com.galleryai.film.LeicaM240Look
import com.galleryai.film.LeicaM240WhiteBalance
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DngMetadataTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val assets = File("src/main/assets")

    // Exact Xiaomi 17 Ultra wide (23mm) IFD0 calibration tags from IMG_20261119_153256.dng:
    // Illuminant1 = 21 (D65), Illuminant2 = 17 (StdA)
    private val xm17uWideCm1 = floatArrayOf( // StdA (illuminant 17)
        1.46875f, -0.6953125f, -0.234375f,
        -0.734375f, 1.6953125f, 0.3046875f,
        -0.109375f, 0.2265625f, 0.765625f,
    )
    private val xm17uWideCm2 = floatArrayOf( // D65 (illuminant 21)
        0.9453125f, -0.2734375f, -0.1484375f,
        -0.640625f, 1.484375f, 0.1171875f,
        -0.2265625f, 0.4140625f, 0.453125f,
    )
    private val xm17uWideCc1 = floatArrayOf(
        1.0078125f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 0.96875f,
    )
    private val xm17uWideCc2 = floatArrayOf(
        1.0078125f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 0.96875f,
    )
    private val xm17uWideFm1 = floatArrayOf(
        0.6015625f, 0.1796875f, 0.1796875f,
        0.2578125f, 0.78125f, -0.0390625f,
        0.046875f, -0.4765625f, 1.2578125f,
    )
    private val xm17uWideFm2 = xm17uWideFm1.copyOf()
    private val xm17uWideAb = floatArrayOf(2.3981264f, 1f, 1.4670488f)

    @Test
    fun parsesIfd0TagsAndCanonicalizesIlluminantOrder() {
        // Deliberately store illuminant1=21 (D65) and illuminant2=17 (StdA) out of order
        // to verify DngMetadata swaps them into canonical warm->daylight order.
        val dng = writeSyntheticDng(
            name = "xm17u_wide.dng",
            make = "Xiaomi",
            model = "25128PNA1C",
            uniqueModel = "25128PNA1C-Xiaomi-Xiaomi",
            analogBalance = xm17uWideAb,
            cal1 = xm17uWideCc2,
            cal2 = xm17uWideCc1,
            illum1 = 21,
            illum2 = 17,
            cm1 = xm17uWideCm2,
            cm2 = xm17uWideCm1,
            fm1 = xm17uWideFm2,
            fm2 = xm17uWideFm1,
            baselineOffset = 0.25f,
        )

        val meta = DngMetadata.read(dng.absolutePath)
        assertNotNull(meta)
        meta!!
        assertEquals("Xiaomi", meta.make)
        assertEquals("25128PNA1C", meta.model)
        assertEquals("25128PNA1C-Xiaomi-Xiaomi", meta.uniqueCameraModel)
        assertTrue(meta.hasColorMatrix)
        assertTrue(meta.hasAnalogBalance)
        assertEquals(0.25f, meta.baselineExposureOffset, 1e-4f)

        val profile = meta.toDcpProfile(lens = DcpLens.WIDE)
        assertNotNull(profile)
        profile!!
        assertTrue(profile.shotCalibrated)
        assertEquals(DcpProfile.DNG_EMBEDDED_ID, profile.id)
        assertEquals(DcpLens.WIDE, profile.lens)
        assertEquals("Should swap D65/StdA so illuminant1=StdA (17)", 17, profile.illuminant1)
        assertEquals("Should swap D65/StdA so illuminant2=D65 (21)", 21, profile.illuminant2)

        // ColorMatrix1 (StdA) must have AB * CC1 applied to row R, G, B.
        val cm1 = profile.colorMatrix1!!
        assertEquals(xm17uWideCm1[0] * xm17uWideAb[0] * xm17uWideCc1[0], cm1[0], 1e-4f)
        assertEquals(xm17uWideCm1[4] * xm17uWideAb[1] * xm17uWideCc1[4], cm1[4], 1e-4f)
        assertEquals(xm17uWideCm1[8] * xm17uWideAb[2] * xm17uWideCc1[8], cm1[8], 1e-4f)

        // ForwardMatrix maps already white-balanced camera RGB -> XYZ D50 (never multiplied by AB * CC),
        // and FM2 corresponds to swapped illuminant2 (D65).
        val fm2 = profile.forwardMatrix2!!
        assertEquals(xm17uWideFm2[0], fm2[0], 1e-4f)

        // Idempotent when applied again.
        assertSame(profile, meta.applyTo(profile))
    }

    @Test
    fun unityAnalogBalanceLeaves14UltraProfilesUntouchedAnd17UltraCalibrationFixesCctAndDuv() {
        val asset14u = DcpParser.parse(assets.resolve("dcp/xiaomi14u_wide.dcp").readBytes(), "xm14u_wide")
        val dng14 = writeSyntheticDng(
            name = "xm14u_wide.dng",
            make = "Xiaomi",
            model = "24031PN0DC",
            uniqueModel = "24031PN0DC-Xiaomi-Xiaomi",
            analogBalance = floatArrayOf(1f, 1f, 1f),
            cal1 = floatArrayOf(1.023f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1.008f),
            cal2 = floatArrayOf(1.023f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1.008f),
            illum1 = 17,
            illum2 = 21,
            cm1 = asset14u.colorMatrix1!!,
            cm2 = asset14u.colorMatrix2!!,
            fm1 = asset14u.forwardMatrix1,
            fm2 = asset14u.forwardMatrix2,
        )
        val meta14 = DngMetadata.read(dng14.absolutePath)!!
        assertFalse(meta14.hasAnalogBalance)
        assertSame("14U profiles must remain bit-identical", asset14u, meta14.applyTo(asset14u))

        // 17U has AsShotNeutral=[1,1,1] (camMul=[1,1,1,1]) with AnalogBalance baked into raw pixels.
        val dng17 = writeSyntheticDng(
            name = "xm17u_cal.dng",
            make = "Xiaomi",
            model = "25128PNA1C",
            uniqueModel = "25128PNA1C-Xiaomi-Xiaomi",
            analogBalance = xm17uWideAb,
            cal1 = xm17uWideCc1,
            cal2 = xm17uWideCc2,
            illum1 = 17,
            illum2 = 21,
            cm1 = xm17uWideCm1,
            cm2 = xm17uWideCm2,
            fm1 = xm17uWideFm1,
            fm2 = xm17uWideFm2,
        )
        val meta17 = DngMetadata.read(dng17.absolutePath)!!
        val profile17 = meta17.toDcpProfile(lens = DcpLens.WIDE)!!
        val camMul = floatArrayOf(1f, 1f, 1f, 1f)

        val calib = DcpCalibration.build(profile17, camMul, 1f, DcpCalibration.FmPolicy.BLEND_BY_CCT)
        assertEquals(6504f, calib.cct, 1f)
        assertEquals(1f, calib.weight, 1e-4f)

        val asShot = LeicaDcpBridge.cameraWhite(profile17, camMul)
        val kelvin = LeicaColorTemperature.nearestKelvin(asShot)
        val duv = LeicaColorTemperature.duvOf(asShot)
        assertEquals("Expected ~7265K solved as-shot Kelvin", 7265f, kelvin, 60f)
        assertTrue("Expected non-magenta as-shot Duv, got $duv", abs(duv) < 0.015f)

        val m240Look = LeicaM240Look.decode(assets.resolve(LeicaM240Look.ASSET).readBytes())
        val m240Wb = LeicaM240WhiteBalance(assets.resolve(LeicaM240WhiteBalance.ASSET).readBytes())
        val scale = m240Wb.targetScaleFor(m240Look, asShot, "5500K")
        assertNotNull(scale)
        // Ensure R/B scale doesn't diverge wildly into GM +40 magenta
        assertTrue("Expected balanced M240 target scale, got ${scale!!.contentToString()}", scale[0] in 0.5f..2.0f && scale[2] in 0.5f..2.0f)
    }

    @Test
    fun realLocal17UltraAnd14UltraSamplesWhenPresent() {
        val dir17 = File(
            "<home>/.gemini/antigravity/brain/5d1e3bc3-d8b2-48ce-b095-7ea63102678c/scratch/17U",
        )
        val samples = listOf(
            Triple("IMG_20261119_153256.dng", DcpLens.WIDE, 7265f),
            Triple("IMG_20261119_162514.dng", DcpLens.TELE, 6014f),
            Triple("IMG_20261205_133956.dng", DcpLens.TELE, 4423f),
        )
        for ((name, lens, expectedKelvin) in samples) {
            val file = File(dir17, name)
            assumeTrue("Local 17U sample DNG not present: $name", file.isFile)
            val meta = DngMetadata.read(file.absolutePath)!!
            assertEquals("25128PNA1C-Xiaomi-Xiaomi", meta.uniqueCameraModel)
            assertTrue(meta.hasAnalogBalance)
            val prof = meta.toDcpProfile(lens = lens)!!
            assertEquals(17, prof.illuminant1)
            assertEquals(21, prof.illuminant2)
            val camMul = floatArrayOf(1f, 1f, 1f, 1f)
            val asShot = LeicaDcpBridge.cameraWhite(prof, camMul)
            val kelvin = LeicaColorTemperature.nearestKelvin(asShot)
            val duv = LeicaColorTemperature.duvOf(asShot)
            assertEquals("$name Kelvin", expectedKelvin, kelvin, 60f)
            assertTrue("$name expected non-magenta Duv, got $duv", abs(duv) < 0.01f)
            val calib = DcpCalibration.build(prof, camMul, 1f, DcpCalibration.FmPolicy.BLEND_BY_CCT)
            assertEquals("$name clamped DcpCalibration CCT", expectedKelvin.coerceIn(2856f, 6504f), calib.cct, 60f)
        }
    }

    private fun writeSyntheticDng(
        name: String,
        make: String,
        model: String,
        uniqueModel: String,
        analogBalance: FloatArray,
        cal1: FloatArray,
        cal2: FloatArray,
        illum1: Int,
        illum2: Int,
        cm1: FloatArray,
        cm2: FloatArray,
        fm1: FloatArray? = null,
        fm2: FloatArray? = null,
        baselineOffset: Float = 0f,
    ): File {
        data class Entry(val tag: Int, val type: Int, val count: Int, val payload: ByteArray)

        fun ascii(s: String) = s.toByteArray(Charsets.US_ASCII) + byteArrayOf(0)
        fun uShort(v: Int): ByteArray =
            ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array()
        fun rationalArray(vals: FloatArray): ByteArray {
            val bb = ByteBuffer.allocate(vals.size * 8).order(ByteOrder.LITTLE_ENDIAN)
            for (v in vals) {
                bb.putInt(kotlin.math.round(v * 10000f).toInt())
                bb.putInt(10000)
            }
            return bb.array()
        }
        fun srationalArray(vals: FloatArray): ByteArray {
            val bb = ByteBuffer.allocate(vals.size * 8).order(ByteOrder.LITTLE_ENDIAN)
            for (v in vals) {
                bb.putInt(kotlin.math.round(v * 10000f).toInt())
                bb.putInt(10000)
            }
            return bb.array()
        }

        val entries = mutableListOf(
            Entry(271, 2, ascii(make).size, ascii(make)),
            Entry(272, 2, ascii(model).size, ascii(model)),
            Entry(50708, 2, ascii(uniqueModel).size, ascii(uniqueModel)),
            Entry(50721, 10, 9, srationalArray(cm1)),
            Entry(50722, 10, 9, srationalArray(cm2)),
            Entry(50723, 10, 9, srationalArray(cal1)),
            Entry(50724, 10, 9, srationalArray(cal2)),
            Entry(50727, 5, 3, rationalArray(analogBalance)),
            Entry(50778, 3, 1, uShort(illum1)),
            Entry(50779, 3, 1, uShort(illum2)),
            Entry(51109, 10, 1, srationalArray(floatArrayOf(baselineOffset))),
        )
        if (fm1 != null) entries += Entry(50964, 10, 9, srationalArray(fm1))
        if (fm2 != null) entries += Entry(50965, 10, 9, srationalArray(fm2))
        entries.sortBy { it.tag }

        val ifdOffset = 8
        val ifdSize = 2 + entries.size * 12 + 4
        var dataOffset = ifdOffset + ifdSize
        val dir = ByteBuffer.allocate(ifdSize).order(ByteOrder.LITTLE_ENDIAN)
        dir.putShort(entries.size.toShort())
        val extra = ByteArrayOutputStream()
        for (e in entries) {
            dir.putShort(e.tag.toShort())
            dir.putShort(e.type.toShort())
            dir.putInt(e.count)
            if (e.payload.size <= 4) {
                val padded = ByteArray(4)
                e.payload.copyInto(padded)
                dir.put(padded)
            } else {
                dir.putInt(dataOffset)
                extra.write(e.payload)
                dataOffset += e.payload.size
            }
        }
        dir.putInt(0)

        val head = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(ifdOffset).array()

        val file = tmp.newFile(name)
        file.writeBytes(head + dir.array() + extra.toByteArray())
        return file
    }
}
