package com.galleryai.film

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galleryai.dcp.DcpCatalog
import com.galleryai.dcp.DcpParser
import com.galleryai.hncs.HncsRaw
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * 真机端 Native C++ ↔ Kotlin 数学对拍与全引擎冒烟测试。
 *
 * 重点防范 `oppoTrilinearBand` 之类「JVM 单测因 FilmNative.available=false 而漏过，
 * 但真机 C++ 内存布局不一致导致成片错乱」的回归。
 */
@RunWith(AndroidJUnit4::class)
class FilmAuditDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun oppoNativeTrilinearAndFinishStripMatchKotlin() {
        assertTrue("FilmNative 应在真机可用", FilmNative.available)
        val n = 64
        val plane = n * n * n
        // 故意构造三通道不对称且含非线性弯折的 3D LUT（[1][3][n][n][n]）
        val lut = FloatArray(3 * plane) { idx ->
            val c = idx / plane
            val rem = idx % plane
            val b = rem / (n * n)
            val g = (rem / n) % n
            val r = rem % n
            val rf = r / (n - 1f)
            val gf = g / (n - 1f)
            val bf = b / (n - 1f)
            when (c) {
                0 -> (0.7f * rf + 0.2f * gf + 0.1f * bf * bf).coerceIn(0f, 1f)
                1 -> (0.1f * rf + 0.75f * gf + 0.15f * bf).coerceIn(0f, 1f)
                else -> (0.15f * rf * rf + 0.1f * gf + 0.75f * bf).coerceIn(0f, 1f)
            }
        }
        val pts = FloatArray(97 * 3) { i ->
            ((i * 37 + 13) % 101) / 100f
        }
        val expected = FloatArray(pts.size)
        OppoKernel.trilinear(lut, n, pts, 97, expected)

        val actual = FloatArray(pts.size)
        assertTrue(HncsRaw.oppoTrilinearBand(lut, n, pts, 0, 97, actual))

        var maxDiff = 0f
        for (i in expected.indices) {
            val d = abs(expected[i] - actual[i])
            if (d > maxDiff) maxDiff = d
            assertEquals("oppoTrilinearBand[$i]", expected[i], actual[i], 2e-5f)
        }
        Log.i("FilmAuditTest", "oppoTrilinearBand parity maxDiff=$maxDiff")

        // 验证条带 P3 -> sRGB 打包（含奇数行与越界钳位）
        val width = 13
        val rows = 7
        val p3ToSrgb = FilmMath.matMul(FilmMath.ADOBE_TO_SRGB, FilmMath.inv3(FilmMath.ADOBE_TO_P3))
        val strip = FloatArray(width * rows * 3) { i ->
            when (i % 5) {
                0 -> -0.05f
                1 -> 0.18f
                2 -> 0.55f
                3 -> 0.88f
                else -> 1.12f
            }
        }
        val kotlinPx = IntArray(width * rows)
        for (i in 0 until width * rows) {
            val o = i * 3
            val rr = FilmMath.srgbDecode(strip[o].coerceIn(0f, 1f))
            val gg = FilmMath.srgbDecode(strip[o + 1].coerceIn(0f, 1f))
            val bb = FilmMath.srgbDecode(strip[o + 2].coerceIn(0f, 1f))
            val sr = (p3ToSrgb[0] * rr + p3ToSrgb[1] * gg + p3ToSrgb[2] * bb).coerceIn(0f, 1f)
            val sg = (p3ToSrgb[3] * rr + p3ToSrgb[4] * gg + p3ToSrgb[5] * bb).coerceIn(0f, 1f)
            val sb = (p3ToSrgb[6] * rr + p3ToSrgb[7] * gg + p3ToSrgb[8] * bb).coerceIn(0f, 1f)
            val er = (FilmMath.srgbEncode(sr) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val eg = (FilmMath.srgbEncode(sg) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val eb = (FilmMath.srgbEncode(sb) * 255f + 0.5f).toInt().coerceIn(0, 255)
            kotlinPx[i] = (0xFF shl 24) or (er shl 16) or (eg shl 8) or eb
        }
        val nativePx = IntArray(width * rows)
        assertTrue(HncsRaw.oppoFinishStripBand(strip, width, rows, p3ToSrgb, nativePx, 0))
        for (i in kotlinPx.indices) {
            val kr = (kotlinPx[i] ushr 16) and 0xFF
            val kg = (kotlinPx[i] ushr 8) and 0xFF
            val kb = kotlinPx[i] and 0xFF
            val nr = (nativePx[i] ushr 16) and 0xFF
            val nc = (nativePx[i] ushr 8) and 0xFF
            val nb = nativePx[i] and 0xFF
            assertTrue("oppoFinishStripBand pixel $i", abs(kr - nr) <= 1 && abs(kg - nc) <= 1 && abs(kb - nb) <= 1)
        }
    }

    @Test
    fun allEnginesRenderRealDeviceDngsCleanly() {
        val inst = InstrumentationRegistry.getInstrumentation()
        runCatching {
            inst.uiAutomation.grantRuntimePermission(
                context.packageName,
                android.Manifest.permission.READ_MEDIA_IMAGES,
            )
        }
        val extDir = File(context.getExternalFilesDir(null), "audit_dngs")
        val samplePaths = listOf(
            File(extDir, "IMG_20261205_133956.dng").absolutePath,
            File(extDir, "X9U_23mm_1125.dng").absolutePath,
            "/sdcard/Pictures/17U_QA/IMG_20261205_133956.dng",
            "/sdcard/DCIM/Camera/X9U_23mm_1125.dng",
        )
        val available = samplePaths.map(::File).filter { it.isFile && it.canRead() }.distinctBy { it.name }
        assumeTrue("需要真机 DNG 样本", available.isNotEmpty())

        for (rawFile in available) {
            val profile = DcpCatalog.entryFor(
                if (rawFile.name.startsWith("X9U")) com.galleryai.dcp.DcpLens.WIDE else com.galleryai.dcp.DcpLens.TELE,
            ).let { DcpParser.parseAsset(context, it.assetPath, "audit") }
            val session = FilmSession(rawFile.absolutePath, profile)
            try {
                session.prepare(512, sampleM9 = true, sampleTyp240 = true, sampleM10R = true)
                for (engine in FilmEngines.ALL) {
                    val look = engine.looks.first()
                    val params = FilmEngineParams(
                        engineId = engine.id,
                        wb = if (engine.body == FilmEngines.Body.M9) "auto" else "camera",
                        fotu = FotuOptions(
                            film = if (engine.body == FilmEngines.Body.FOTUFILM) look.asset else "portra400",
                            halation = true,
                            grain = true,
                            lightBoost = "moderate",
                        ),
                    )
                    var gainCount = 0
                    val bmp = session.renderSelected(
                        context = context,
                        engine = engine,
                        look = look,
                        params = params,
                        gainSink = if (engine.body == FilmEngines.Body.OPPO) { _, gw, gh ->
                            gainCount = gw * gh
                        } else null,
                    )
                    try {
                        assertTrue("${rawFile.name}/${engine.id} 尺寸异常", bmp.width > 100 && bmp.height > 100)
                        val midRow = IntArray(bmp.width)
                        bmp.getPixels(midRow, 0, bmp.width, 0, bmp.height / 2, bmp.width, 1)
                        assertTrue("${rawFile.name}/${engine.id} 颜色单一/异常", midRow.toSet().size > 24)
                        if (engine.body == FilmEngines.Body.OPPO) {
                            assertTrue("${rawFile.name} OPPO Gainmap 为空", gainCount > 0)
                        }
                        Log.i("FilmAuditTest", "PASS ${rawFile.name} -> ${engine.id} (${bmp.width}x${bmp.height})")
                    } finally {
                        bmp.recycle()
                    }
                }
            } finally {
                session.close()
            }
        }
    }

    @Test
    fun fotuNativeBandsAndHsmMatchKotlin() {
        assertTrue("FilmNative 应在真机可用", FilmNative.available)
        val n = 9
        val lattice = FloatArray(n * n * n * 3)
        for (bi in 0 until n) for (gi in 0 until n) for (ri in 0 until n) {
            val base = ((bi * n + gi) * n + ri) * 3
            val rf = ri / (n - 1f)
            val gf = gi / (n - 1f)
            val bf = bi / (n - 1f)
            lattice[base] = (0.75f * rf + 0.15f * gf + 0.05f * bf).coerceIn(0f, 1f)
            lattice[base + 1] = (0.1f * rf + 0.8f * gf + 0.1f * bf).coerceIn(0f, 1f)
            lattice[base + 2] = (0.05f * rf + 0.15f * gf + 0.78f * bf).coerceIn(0f, 1f)
        }
        val ppToSrgb = FilmMath.matMul(FilmMath.ADOBE_TO_SRGB, FilmMath.inv3(FilmMath.ADOBE_TO_P3))
        val camToPp = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        val hsmDims = intArrayOf(6, 3, 2)
        val hsmTable = FloatArray(6 * 3 * 2 * 3) { i ->
            when (i % 3) {
                0 -> 6f
                1 -> 1.05f
                else -> 0.96f
            }
        }

        val count = 19
        val shortCam = ShortArray(count * 3) { i ->
            ((i * 4099 + 1234) and 0xFFFF).toShort()
        }
        val nativeCamPx = IntArray(count)
        assertTrue(
            HncsRaw.fotuRenderCameraBand(
                shortCam, 0, count, camToPp, ppToSrgb, hsmTable, hsmDims, true,
                1f, lattice, n, nativeCamPx,
            ),
        )

        val hsm = HueSatOp(preserveHighlightHeadroom = false)
        val tmp = FloatArray(3)
        val p3 = FloatArray(3)
        val srgb = FloatArray(3)
        val codeRgb = FloatArray(count * 3)
        for (i in 0 until count) {
            val o = i * 3
            tmp[0] = (shortCam[o].toInt() and 0xFFFF) / 65535f
            tmp[1] = (shortCam[o + 1].toInt() and 0xFFFF) / 65535f
            tmp[2] = (shortCam[o + 2].toInt() and 0xFFFF) / 65535f
            hsm.applyInPlace(tmp, hsmTable, hsmDims, true)
            val c0 = FotuFilmEngine.sceneToAxis(tmp[0])
            val c1 = FotuFilmEngine.sceneToAxis(tmp[1])
            val c2 = FotuFilmEngine.sceneToAxis(tmp[2])
            // Check evalLatticeSrgbBand parity with Kotlin trilinear
            codeRgb[o] = c0; codeRgb[o + 1] = c1; codeRgb[o + 2] = c2
        }
        val nativeLatPx = IntArray(count)
        assertTrue(HncsRaw.fotuEvalLatticeSrgbBand(codeRgb, count, ppToSrgb, lattice, n, nativeLatPx, 0))

        // Compare fotuEvalLatticeSrgbBand vs manual trilinear Kotlin and fotuRenderCameraBand
        for (i in 0 until count) {
            val o = i * 3
            val pr = codeRgb[o].coerceIn(0f, 1f) * (n - 1)
            val pg = codeRgb[o + 1].coerceIn(0f, 1f) * (n - 1)
            val pb = codeRgb[o + 2].coerceIn(0f, 1f) * (n - 1)
            val r0 = pr.toInt().coerceIn(0, n - 2)
            val g0 = pg.toInt().coerceIn(0, n - 2)
            val b0 = pb.toInt().coerceIn(0, n - 2)
            val fr = pr - r0; val fg = pg - g0; val fb = pb - b0
            val s0 = n * 3; val s1 = n * n * 3
            val base = b0 * s1 + g0 * s0 + r0 * 3
            for (c in 0..2) {
                val c000 = lattice[base + c]; val c100 = lattice[base + 3 + c]
                val c010 = lattice[base + s0 + c]; val c110 = lattice[base + s0 + 3 + c]
                val c001 = lattice[base + s1 + c]; val c101 = lattice[base + s1 + 3 + c]
                val c011 = lattice[base + s1 + s0 + c]; val c111 = lattice[base + s1 + s0 + 3 + c]
                val y0 = (c000 + fr * (c100 - c000)) + fg * ((c010 + fr * (c110 - c010)) - (c000 + fr * (c100 - c000)))
                val y1 = (c001 + fr * (c101 - c001)) + fg * ((c011 + fr * (c111 - c011)) - (c001 + fr * (c101 - c001)))
                val u = (y0 + fb * (y1 - y0)).coerceIn(0f, 1f)
                p3[c] = FilmMath.pow(u, 1.8f)
            }
            val sr = (ppToSrgb[0] * p3[0] + ppToSrgb[1] * p3[1] + ppToSrgb[2] * p3[2]).coerceIn(0f, 1f)
            val sg = (ppToSrgb[3] * p3[0] + ppToSrgb[4] * p3[1] + ppToSrgb[5] * p3[2]).coerceIn(0f, 1f)
            val sb = (ppToSrgb[6] * p3[0] + ppToSrgb[7] * p3[1] + ppToSrgb[8] * p3[2]).coerceIn(0f, 1f)
            srgb[0] = (FilmMath.srgbEncode(sr) * 255f + 0.5f).toInt().coerceIn(0, 255).toFloat()
            srgb[1] = (FilmMath.srgbEncode(sg) * 255f + 0.5f).toInt().coerceIn(0, 255).toFloat()
            srgb[2] = (FilmMath.srgbEncode(sb) * 255f + 0.5f).toInt().coerceIn(0, 255).toFloat()
            val nr = (nativeLatPx[i] ushr 16) and 0xFF
            val ng = (nativeLatPx[i] ushr 8) and 0xFF
            val nb = nativeLatPx[i] and 0xFF
            assertTrue("fotuEvalLatticeSrgbBand[$i]", abs(srgb[0] - nr) <= 1f && abs(srgb[1] - ng) <= 1f && abs(srgb[2] - nb) <= 1f)
            val cr = (nativeCamPx[i] ushr 16) and 0xFF
            val cg = (nativeCamPx[i] ushr 8) and 0xFF
            val cb = nativeCamPx[i] and 0xFF
            assertTrue("fotuRenderCameraBand[$i]", abs(srgb[0] - cr) <= 2f && abs(srgb[1] - cg) <= 2f && abs(srgb[2] - cb) <= 2f)
        }
    }

    @Test
    fun oppoRenderAppliesLinearHeadroom() {
        val w = 32
        val h = 32
        val cam = ShortArray(w * h * 3) { 6000.toShort() }
        val profile = DcpCatalog.entryFor(com.galleryai.dcp.DcpLens.WIDE).let {
            DcpParser.parseAsset(context, it.assetPath, "audit_oppo_hr")
        }
        val camMul = floatArrayOf(2.0f, 1.0f, 1.5f)
        val dimBmp = OppoEngine.render(
            context = context, cam = cam, width = w, height = h,
            source = profile, camMul = camMul,
            baselineEv = 0f, profileOffset = 0f, ev = 0f, lookAsset = "x9u",
            isCancelled = { false }, onProgress = null, linearHeadroom = 1f,
        )
        val brightBmp = OppoEngine.render(
            context = context, cam = cam, width = w, height = h,
            source = profile, camMul = camMul,
            baselineEv = 0f, profileOffset = 0f, ev = 0f, lookAsset = "x9u",
            isCancelled = { false }, onProgress = null, linearHeadroom = 2f,
        )
        try {
            val c1 = dimBmp.getPixel(w / 2, h / 2)
            val c2 = brightBmp.getPixel(w / 2, h / 2)
            val l1 = ((c1 ushr 16) and 0xFF) + ((c1 ushr 8) and 0xFF) + (c1 and 0xFF)
            val l2 = ((c2 ushr 16) and 0xFF) + ((c2 ushr 8) and 0xFF) + (c2 and 0xFF)
            Log.i("FilmAuditTest", "OPPO linearHeadroom 1x=$l1 vs 2x=$l2")
            assertTrue("linearHeadroom=2 应明显提亮 ($l2 vs $l1)", l2 > l1 + 60)
        } finally {
            dimBmp.recycle()
            brightBmp.recycle()
        }
    }
}
