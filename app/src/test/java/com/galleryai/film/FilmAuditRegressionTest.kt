package com.galleryai.film

import com.galleryai.dcp.DcpLens
import com.galleryai.dcp.DcpProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 显影系统巡检回归测试（JVM 单测）：
 * 1. FotuFilm 风格文案不出现 `++1` 或重复分组前缀；
 * 2. 引擎说明不再残留已过期占位文案；
 * 3. LeicaDcpBridge 与 ArriEngine 对三维（vd > 1）及退化二维（sd == 1）HueSatMap 不崩溃。
 */
class FilmAuditRegressionTest {

    @Test
    fun fotuFilmHintsHaveSinglePlusSignAndNoDuplicateGroup() {
        for (look in FilmEngines.FOTUFILM.looks) {
            assertFalse("${look.asset} hint 包含双加号: ${look.hint}", look.hint.contains("++"))
            assertFalse(
                "${look.asset} hint 重复分组前缀: ${look.hint}",
                look.hint.startsWith("彩色负片 ·") && look.hint.contains("· 彩色负片 ·"),
            )
        }
    }

    @Test
    fun wiredEnginesDoNotAdvertiseUnwiredPlaceholders() {
        assertFalse(FilmEngines.ARRI.tagline.contains("暂未接入"))
        assertFalse(FilmEngines.OPPO_X9U.tagline.contains("暂未引入"))
    }

    @Test
    fun leicaHueSatSupportsThreeDimensionalAndSingleSatTables() {
        val h = 6
        val s = 3
        val v = 2
        val data3d = FloatArray(h * s * v * 3) { idx ->
            val vIdx = (idx / (h * s * 3))
            when (idx % 3) {
                0 -> 10f * vIdx
                1 -> 1f + 0.25f * vIdx
                else -> 1f + 0.1f * vIdx
            }
        }
        val hs3d = LeicaHueSat2d(h, s, data3d, v)
        val outLo = FloatArray(3)
        val outHi = FloatArray(3)
        hs3d.sample(1.5f, 0.5f, 0f, outLo)
        hs3d.sample(1.5f, 0.5f, 1f, outHi)
        assertEquals(0f, outLo[0], 1e-4f)
        assertEquals(1f, outLo[1], 1e-4f)
        assertEquals(10f, outHi[0], 1e-4f)
        assertEquals(1.25f, outHi[1], 1e-4f)
        assertEquals(1.1f, outHi[2], 1e-4f)

        val singleSat = LeicaHueSat2d(h, 1, FloatArray(h * 3) { if (it % 3 == 0) 5f else 1f }, 1)
        singleSat.sample(2f, 0.7f, 0.3f, outLo)
        assertEquals(5f, outLo[0], 1e-4f)
        assertEquals(1f, outLo[1], 1e-4f)
    }

    @Test
    fun leicaBridgeAndArriAccept3dHueSatSourceProfile() {
        val cm = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        val h = 6
        val s = 2
        val v = 2
        val table3d = FloatArray(h * s * v * 3) { idx ->
            when (idx % 3) {
                0 -> 0f
                1 -> 1f
                else -> 1f
            }
        }
        val profile3d = DcpProfile(
            id = "test_3d",
            name = "Test 3D DCP",
            cameraModel = "TestCam",
            lens = DcpLens.WIDE,
            hueSatDims = intArrayOf(h, s, v),
            hueSat1 = table3d,
            hueSat2 = table3d,
            hueSatEncoding = 0,
            lookDims = IntArray(0),
            lookTable = null,
            lookEncoding = 0,
            toneCurve = null,
            baselineExposureOffset = 0f,
            illuminant1 = 17,
            illuminant2 = 21,
            colorMatrix1 = cm,
            colorMatrix2 = cm,
        )
        val camMul = floatArrayOf(1f, 1f, 1f)
        val identityMapping = LeicaM240Look.AdobeMapping(
            forwardMatrix1 = floatArrayOf(
                0.7976749f, 0.1351917f, 0.0313534f,
                0.2880402f, 0.7118741f, 0.0000857f,
                0f, 0f, 0.8252100f,
            ),
            forwardMatrix2 = floatArrayOf(
                0.7976749f, 0.1351917f, 0.0313534f,
                0.2880402f, 0.7118741f, 0.0000857f,
                0f, 0f, 0.8252100f,
            ),
            hueDivisions = 6,
            satDivisions = 2,
            illuminant1Kelvin = 2856f,
            illuminant2Kelvin = 6504f,
            hueSat1 = FloatArray(6 * 2 * 3) { if (it % 3 == 0) 0f else 1f },
            hueSat2 = FloatArray(6 * 2 * 3) { if (it % 3 == 0) 0f else 1f },
        )
        val bridge = LeicaDcpBridge.create(
            profile3d, identityMapping, LeicaColorTemperature.white(6500f), useHueSat = true,
        )
        val leicaBuf = floatArrayOf(0.18f, 0.18f, 0.18f)
        bridge.toCameraCodes(leicaBuf, 1, 1f, 16383f)
        assertTrue(leicaBuf.all { it.isFinite() && it >= 0f })

        val displayLut = ArriLut.decode(
            java.io.File("src/main/assets/film/arri/display_sdr.bin").readBytes(),
        )
        val arri = ArriEngine.create(profile3d, camMul, null, displayLut, 1f, useHueSat = true)
        val arriOut = FloatArray(3)
        arri.render(floatArrayOf(0.18f, 0.18f, 0.18f), 1, arriOut)
        assertTrue(arriOut.all { it.isFinite() && it >= 0f })
    }

    @Test
    fun filmParamsRoundTripsAcrossAllEngines() {
        for (engine in FilmEngines.ALL) {
            val look = engine.looks.first()
            val encoded = FilmEngineParams(
                ev = 0.5f,
                engineId = engine.id,
                wb = if (engine.body == FilmEngines.Body.M9) "auto" else "camera",
                fotu = FotuOptions(film = if (engine.body == FilmEngines.Body.FOTUFILM) look.asset else "portra400", halation = false),
            ).encode()
            val decoded = FilmEngineParams.decode(encoded, lookId = look.asset, engineId = engine.id)
            assertEquals(engine.id, decoded.engineId)
            assertEquals(0.5f, decoded.ev, 1e-4f)
        }
    }

    @Test
    fun oppoExposureScaleHonorsLinearHeadroom() {
        val base = OppoEngine.exposureScale(ev = 0f, baselineEv = 1f, profileOffset = 0f, linearHeadroom = 1f)
        val withHeadroom = OppoEngine.exposureScale(ev = 0f, baselineEv = 1f, profileOffset = 0f, linearHeadroom = 2.25f)
        assertEquals(0.5f, base, 1e-6f)
        assertEquals(base * 2.25f, withHeadroom, 1e-6f)
    }
}
