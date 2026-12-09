package com.galleryai.film

import com.galleryai.dcp.DcpParser
import java.io.File
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class AnyCamSyncUnitTest {
    private val assets = File("src/main/assets")

    @Test
    fun m10rAwbMatchesPythonPresetsKelvinAndLattice() {
        val awb = LeicaM10RWhiteBalance(assets.resolve(LeicaM10RWhiteBalance.ASSET).readBytes())
        val expectedPresets = mapOf(
            "daylight" to Triple(873, 256, 397),
            "cloudy" to Triple(923, 256, 378),
            "shade" to Triple(978, 256, 358),
            "tungsten" to Triple(579, 256, 546),
            "fluoro_warm" to Triple(661, 256, 516),
            "fluoro_cool" to Triple(978, 256, 381),
            "flash" to Triple(1008, 256, 362),
        )
        for ((name, exp) in expectedPresets) {
            val pt = awb.pointFor(name)
            assertNotNull(name, pt)
            assertEquals(name, exp, Triple(pt!!.red, 256, pt.blue))
        }
        val k5500 = awb.pointFor("5500K")!!
        assertEquals(Triple(910, 256, 390), Triple(k5500.red, 256, k5500.blue))

        val cases = listOf(
            Triple(1, 800 + 256, intArrayOf(744, 414, 258, 229)),
            Triple(1, 1500 + 256, intArrayOf(949, 374, 205, 278)),
            Triple(1, 2300 + 256, intArrayOf(885, 390, 218, 257)),
            Triple(2, 1500 + 256, intArrayOf(936, 381, 208, 269)),
        )
        for ((mode, extBv, exp) in cases) {
            val rb = LongArray(4096) { i -> 1500L + (i * 137 + mode * 91) % 8000 }
            val gb = LongArray(4096) { i -> 2200L + (i * 211 + extBv) % 9000 }
            val bb = LongArray(4096) { i -> 1400L + (i * 173 + mode * 53) % 8500 }
            if (extBv == 2300 + 256) {
                for (i in 0 until 3000) {
                    rb[i] = 50L; gb[i] = 50L; bb[i] = 50L
                }
            }
            val pt = awb.select(rb, gb, bb, extBv, mode)
            assertEquals("mode=$mode bv=$extBv r", exp[0], pt.red)
            assertEquals("mode=$mode bv=$extBv b", exp[1], pt.blue)
            assertEquals("mode=$mode bv=$extBv x", exp[2], pt.x)
            assertEquals("mode=$mode bv=$extBv y", exp[3], pt.y)
        }
    }

    @Test
    fun m240AwbMatchesPythonPresetsKelvinAndSinglePassSolve() {
        val awb = LeicaM240WhiteBalance(assets.resolve(LeicaM240WhiteBalance.ASSET).readBytes())
        val expectedPresets = mapOf(
            "daylight" to (595 to 341),
            "cloudy" to (612 to 312),
            "shade" to (642 to 289),
            "tungsten" to (417 to 478),
            "fluoro_warm" to (485 to 564),
            "fluoro_cool" to (612 to 516),
            "flash" to (642 to 297),
        )
        for ((name, exp) in expectedPresets) {
            val pt = awb.pointFor(name)
            assertNotNull(name, pt)
            assertEquals(name, exp, pt!!.red to pt.blue)
        }
        val k5500 = awb.pointFor("5500K")!!
        assertEquals(569 to 310, k5500.red to k5500.blue)

        val look = LeicaM240Look.decode(assets.resolve(LeicaM240Look.ASSET).readBytes())
        val profile = DcpParser.parse(assets.resolve("dcp/xiaomi14u_wide.dcp").readBytes(), "wide")
        val camMul = floatArrayOf(1.9f, 1.0f, 1.5f)
        val expectedSceneWhite = LeicaDcpBridge.cameraWhite(profile, camMul)
        val samples = ShortArray(900 * 3) { idx ->
            when (idx % 3) {
                0 -> 3200
                1 -> 4500
                else -> 2800
            }
        }
        val bal = awb.solve(profile, camMul, look, samples, 1.1f, 1500) { false }
        for (c in 0..2) {
            assertEquals(expectedSceneWhite[c], bal.white[c], 1e-6f)
        }
    }

    @Test
    fun leicaHighlightSoftShoulderMatchesPython() {
        val curve = FloatArray(2048) { i -> kotlin.math.sqrt(i / 2047f) }
        val hl = LeicaHighlight(curve, 12000f)
        assertEquals(1659f, hl.knee, 0f)
        val xs = floatArrayOf(500f, 1660f, 2047f, 3500f, 8000f)
        val expected = floatArrayOf(0.49422657f, 0.90052295f, 0.9516163f, 0.98444927f, 0.99720407f)
        for (i in xs.indices) {
            assertEquals("x=${xs[i]}", expected[i], hl.sampleSoft(xs[i]), 2e-5f)
        }
    }

    @Test
    fun arriExposureUsesContinuousLinearSceneExposure() {
        val k0 = ArriEngine.exposure(0f, 0f, 1f)
        val kNeg = ArriEngine.exposure(-1.0f, 0f, 1f)
        val kPos = ArriEngine.exposure(1.0f, 0f, 1f)
        assertEquals(0.18f / 0.0941414f, k0, 1e-6f)
        assertEquals(k0 * 0.5f, kNeg, 1e-6f)
        assertEquals(k0 * 2.0f, kPos, 1e-6f)
    }

    @Test
    fun fujiSceneUsesBlendByCctWhenRequested() {
        val profile = DcpParser.parse(assets.resolve("dcp/xiaomi14u_wide.dcp").readBytes(), "wide")
        val camMul = floatArrayOf(1.9f, 1.0f, 1.5f)
        val fixed = DcpCalibration.build(profile, camMul, 1f, DcpCalibration.FmPolicy.FIXED_D65)
        val blended = DcpCalibration.build(profile, camMul, 1f, DcpCalibration.FmPolicy.BLEND_BY_CCT)
        // Below 6504K (tungsten/daylight mix), blended ForwardMatrix differs from fixed D65 FM2.
        var maxDiff = 0f
        for (i in 0 until 9) maxDiff = maxOf(maxDiff, kotlin.math.abs(fixed.camToPp[i] - blended.camToPp[i]))
        assert(maxDiff > 1e-3f)
        assertEquals(0.18f / 0.0941414f * 2f.pow(-0.6f), LeicaM9Look.EXPOSURE_SCALE * (0.18f / 0.0941414f), 1e-5f)
    }

    @Test
    fun x2dMatchesAnyCamSdrAcrossAllSixLooks() {
        val lookData = X2dLook.decode(assets.resolve(X2dLook.ASSET).readBytes())
        val x2dAdobe = DcpParser.parse(assets.resolve(X2dLook.ADOBE_DCP_ASSET).readBytes(), "x2d")
        val source = DcpParser.parse(assets.resolve("dcp/xiaomi14u_wide.dcp").readBytes(), "wide")
        val lines = javaClass.getResourceAsStream("/film/x2d_sdr.tsv")!!
            .bufferedReader().readLines().filter { it.isNotBlank() }
        val header = lines.first()
        val parts = header.removePrefix("# ").split(' ')
        val camMul = parts[0].removePrefix("camMul=").split(',').map { it.toFloat() }.toFloatArray()
        val k = parts[1].removePrefix("k=").toFloat()

        val byLook = linkedMapOf<String, MutableList<FloatArray>>()
        for (line in lines.drop(1)) {
            val cols = line.split('\t')
            byLook.getOrPut(cols[0]) { mutableListOf() }.add(
                floatArrayOf(
                    cols[1].toFloat(), cols[2].toFloat(), cols[3].toFloat(),
                    cols[4].toFloat(), cols[5].toFloat(), cols[6].toFloat(),
                ),
            )
        }
        assertEquals(6, byLook.size)

        var maxErr = 0f
        for ((lookName, rows) in byLook) {
            val engine = X2dEngine.create(lookData, x2dAdobe, source, camMul, "camera", lookName)
            val worker = engine.newWorker()
            val cam = FloatArray(rows.size * 3)
            val out = FloatArray(rows.size * 3)
            for (i in rows.indices) {
                cam[i * 3] = rows[i][0]
                cam[i * 3 + 1] = rows[i][1]
                cam[i * 3 + 2] = rows[i][2]
            }
            worker.render(cam, rows.size, k, out)
            for (i in rows.indices) {
                for (c in 0..2) {
                    val err = kotlin.math.abs(out[i * 3 + c] - rows[i][3 + c])
                    if (err > maxErr) maxErr = err
                    assertEquals(
                        "look=$lookName row=$i c=$c got=${out[i * 3 + c]} exp=${rows[i][3 + c]}",
                        rows[i][3 + c],
                        out[i * 3 + c],
                        0.008f,
                    )
                }
            }
        }
        println("X2D max sRGB abs err across 6 looks x 28 pts = $maxErr (${maxErr * 255f}/255)")
    }

    @Test
    fun fotuFilmPreparedModelsMatchPythonAcrossAllPresets() {
        val data = FotuData.decode(assets.resolve(FotuData.ASSET_BIN).readBytes())
        val presets = linkedMapOf(
            "portra400_def" to FotuOptions(film = "portra400"),
            "portra400_push_bleach" to FotuOptions(film = "portra400", push = 2.0f, dirStrength = 1.5f, bleach = 0.4f, filterId = "w85b", cameraPreflash = 0.05f),
            "portra400_dig_graded" to FotuOptions(film = "portra400", medium = "digital-reference", style = 1, grade = 3.5f, expiredYears = 20.0f, shutterSeconds = 8.0f, shadowDetail = 0.5f, highlightDetail = 0.5f),
            "velvia50_def" to FotuOptions(film = "velvia50"),
            "velvia50_ilfo" to FotuOptions(film = "velvia50", printStock = "ilfochrome-cps-1k", viewingKelvin = 6504.0f),
            "trix400_bw" to FotuOptions(film = "trix400", push = 2.0f, filterId = "w25", shadowDetail = 0.4f, highlightDetail = 0.3f),
            "instax_def" to FotuOptions(film = "instaxmini"),
            "cinema_2383" to FotuOptions(film = "vision250d", medium = "print", printStock = "vision-2383", printerLightR = 20.0f, printerLightG = 25.0f, printerLightB = 30.0f, expiredYears = 5.0f),
            "neg_scan" to FotuOptions(film = "gold200", medium = "negative", negativeScanner = true, filterId = "w21", printerFilter = true, magenta = 0.55f, yellow = 0.35f),
            "portra400_dig_ref" to FotuOptions(film = "portra400", medium = "digital-reference", style = 0, shadowDetail = 0.3f, highlightDetail = 0.3f),
            "portra400_filter_head" to FotuOptions(film = "portra400", medium = "print", printerPreflash = 0.04f, printerFilter = true, magenta = 0.55f, yellow = 0.35f),
        )
        val lines = javaClass.getResourceAsStream("/film/fotufilm_models.tsv")!!
            .bufferedReader().readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        val workers = presets.mapValues { FotuPreparedFilm.create(data, it.value).newWorker() }
        val outP3 = DoubleArray(3)
        var maxErr = 0.0
        for (line in lines) {
            val cols = line.split('\t')
            val w = workers.getValue(cols[0])
            w.renderP3Linear(cols[1].toDouble(), cols[2].toDouble(), cols[3].toDouble(), outP3)
            for (c in 0..2) {
                val exp = cols[4 + c].toDouble()
                val err = kotlin.math.abs(outP3[c] - exp)
                if (err > maxErr) maxErr = err
                assertEquals("${cols[0]} c=$c", exp, outP3[c], 2e-5)
            }
        }
        println("FotuFilm PreparedFilm max P3 linear err across ${presets.size} presets = $maxErr")
    }

    @Test
    fun fotuFilmEndToEndMatchesPython65CubedLut() {
        val data = FotuData.decode(assets.resolve(FotuData.ASSET_BIN).readBytes())
        val source = DcpParser.parse(assets.resolve("dcp/xiaomi14u_wide.dcp").readBytes(), "wide")
        val lines = javaClass.getResourceAsStream("/film/fotufilm_e2e.tsv")!!
            .bufferedReader().readLines().filter { it.isNotBlank() }
        val hdr = lines.first().removePrefix("# ").split(' ')
        val camMul = hdr[0].removePrefix("camMul=").split(',').map { it.toFloat() }.toFloatArray()
        val kScene = hdr[1].removePrefix("k=").toFloat()
        val ppClip = hdr[2].removePrefix("pp_clip=").toFloat()

        val byFilm = linkedMapOf<String, MutableList<FloatArray>>()
        for (line in lines.drop(1)) {
            val cols = line.split('\t')
            byFilm.getOrPut(cols[0]) { mutableListOf() }.add(
                floatArrayOf(cols[1].toFloat(), cols[2].toFloat(), cols[3].toFloat(), cols[4].toFloat(), cols[5].toFloat(), cols[6].toFloat()),
            )
        }
        var maxErr = 0f
        for ((fid, rows) in byFilm) {
            val t0 = System.currentTimeMillis()
            val eng = FotuFilmEngine.create(data, source, camMul, kScene, ppClip, FotuOptions(film = fid), cacheDir = null)
            val lutMs = System.currentTimeMillis() - t0
            val cam = FloatArray(rows.size * 3)
            val out = FloatArray(rows.size * 3)
            for (i in rows.indices) {
                cam[i * 3] = rows[i][0]; cam[i * 3 + 1] = rows[i][1]; cam[i * 3 + 2] = rows[i][2]
            }
            eng.renderPixels(cam, rows.size, out)
            for (i in rows.indices) {
                for (c in 0..2) {
                    val err = kotlin.math.abs(out[i * 3 + c] - rows[i][3 + c])
                    if (err > maxErr) maxErr = err
                    assertEquals("film=$fid row=$i c=$c", rows[i][3 + c], out[i * 3 + c], 0.005f)
                }
            }
            println("FotuFilm $fid 65^3 build=${lutMs}ms")
        }
        println("FotuFilm e2e max sRGB abs err = $maxErr (${maxErr * 255f}/255)")
    }

    @Test
    fun fotuFilmSpatialBoostAndHalationMatchPython() {
        val data = FotuData.decode(assets.resolve(FotuData.ASSET_BIN).readBytes())
        val lines = javaClass.getResourceAsStream("/film/fotufilm_spatial.tsv")!!
            .bufferedReader().readLines().filter { it.isNotBlank() }
        val hdr = lines.first().removePrefix("# ").split(' ').associate {
            val i = it.indexOf('='); it.substring(0, i) to it.substring(i + 1)
        }
        val h = hdr.getValue("H").toInt()
        val w = hdr.getValue("W").toInt()
        val ppClip = hdr.getValue("pp_clip").toFloat()
        val expDisc = hdr.getValue("disc_sigma").toDouble()
        val expVar = hdr.getValue("grain_var_p400_g_085").toDouble()

        val pf = FotuPreparedFilm.create(data, FotuOptions(film = "portra400"))
        val discGot = FotuFilmSpatial.discreteGrainSigma(0.008 * (kotlin.math.hypot(w.toDouble(), h.toDouble()) / FotuFilmSpatial.FRAMES.getValue("135")))
        val varGot = FotuFilmSpatial.grainVariance(pf.stock.grain, 1, 0.85)
        assertEquals(expDisc, discGot, 1e-4)
        assertEquals(expVar, varGot, 1e-4)

        val ppIn = FloatArray(h * w * 3)
        val baseVal = 0.18f * ppClip / 2.88f
        for (y in 0 until h) for (x in 0 until w) {
            val v = if (y in 14..17 && x in 14..17) ppClip * 1.4f else baseVal
            val o = (y * w + x) * 3
            ppIn[o] = v; ppIn[o + 1] = v; ppIn[o + 2] = v
        }
        val boostProfile = FotuFilmSpatial.BOOSTS.getValue("moderate")
        val boostField = FotuFilmSpatial.computeLightBoostField(w, h, boostProfile) { x, y, out ->
            val o = (y * w + x) * 3
            out[0] = (ppIn[o] / ppClip).coerceIn(0f, 1f)
            out[1] = (ppIn[o + 1] / ppClip).coerceIn(0f, 1f)
            out[2] = (ppIn[o + 2] / ppClip).coerceIn(0f, 1f)
        }
        val ppHalo = ppIn.copyOf()
        val hm = FotuFilmSpatial.HalationModel(pf.stock.halation, pf, ppClip, "135", boostProfile)
        hm.applyInPlace(w, h, "135",
            readPp = { x, y, out -> val o = (y * w + x) * 3; out[0] = ppHalo[o]; out[1] = ppHalo[o + 1]; out[2] = ppHalo[o + 2] },
            writePp = { x, y, r, g, b -> val o = (y * w + x) * 3; ppHalo[o] = r; ppHalo[o + 1] = g; ppHalo[o + 2] = b },
        )
        val tmpEx = FloatArray(3)
        for (line in lines.drop(1)) {
            val cols = line.split('\t')
            val y = cols[0].toInt(); val x = cols[1].toInt()
            val o = (y * w + x) * 3
            boostField.sampleExtra(
                x, y, w, h,
                (ppIn[o] / ppClip).coerceIn(0f, 1f),
                (ppIn[o + 1] / ppClip).coerceIn(0f, 1f),
                (ppIn[o + 2] / ppClip).coerceIn(0f, 1f),
                tmpEx,
            )
            for (c in 0..2) {
                assertEquals("boost ($y,$x) c=$c", cols[5 + c].toFloat(), tmpEx[c], 0.02f)
                assertEquals("halo ($y,$x) c=$c", cols[8 + c].toFloat(), ppHalo[o + c], 0.01f)
            }
        }
        println("FotuFilm spatial boost + halation matched Python!")
    }

    @Test
    fun fotuCatalogMatchesUpstreamJsonAndParamsRoundTrip() {
        val text = assets.resolve(FotuData.ASSET_CATALOG).readText()
        val idMatches = Regex("\"id\":\\s*\"([^\"]+)\"").findAll(text).map { it.groupValues[1] }.toList()
        val labelMatches = Regex("\"label\":\\s*\"([^\"]+)\"").findAll(text).map { it.groupValues[1] }.toList()
        val groupMatches = Regex("\"group\":\\s*\"([^\"]+)\"").findAll(text).map { it.groupValues[1] }.toList()
        val data = FotuData.decode(assets.resolve(FotuData.ASSET_BIN).readBytes())
        assertEquals(44, idMatches.size)
        assertEquals(FotuCatalog.SPECS.size, idMatches.size)
        for (i in idMatches.indices) {
            val s = FotuCatalog.SPECS[i]
            assertEquals(idMatches[i], s.id)
            assertEquals(labelMatches[i], s.label)
            assertEquals(groupMatches[i], s.group)
            assertNotNull("stock ${s.id} in fotufilm.bin", data.stocks[s.id])
        }

        val srcParams = FilmEngineParams(
            engineId = FilmEngines.FOTUFILM.id,
            lookId = "portra400",
            ev = 0.5f,
            fotu = FotuOptions(
                film = "portra400", medium = "print", printStock = "vision-2383",
                push = 2f, expiredYears = 12f, filterId = "w85b", shutterSeconds = 15f,
                dirStrength = 1.4f, bleach = 0.25f, viewingKelvin = 6504f,
                printerPreflash = 0.03f, cameraPreflash = 0.04f, printerFilter = true,
                magenta = 0.52f, yellow = 0.38f, printerLightR = 22f, printerLightG = 25f, printerLightB = 28f,
                negativeScanner = true, shadowDetail = 0.35f, highlightDetail = 0.45f,
                grain = false, halation = true, frameSize = "6x7", lightBoost = "bold", grainSeed = 42,
            ),
        )
        val decoded = FilmEngineParams.decode(srcParams.encode(), lookId = "portra400", engineId = FilmEngines.FOTUFILM.id)
        assertEquals(srcParams.ev, decoded.ev, 1e-5f)
        assertEquals(srcParams.fotu, decoded.fotu)
    }

    @Test
    fun fotuGrainParallelMatchesSequentialStripExactly() {
        val data = FotuData.decode(assets.resolve(FotuData.ASSET_BIN).readBytes())
        val pf = FotuPreparedFilm.create(data, FotuOptions(film = "portra400"))
        val gm = FotuFilmSpatial.GrainModel(pf.stock.grain, pf, FotuFilmEngine.Companion::axisToSceneScalar)
        assertEquals(true, gm.active)

        val w = 420
        val h = 300
        val base = FloatArray(w * h * 3) { idx ->
            val pix = idx / 3
            val ch = idx % 3
            0.2f + 0.5f * (((pix + ch * 17) % 97) / 96f)
        }
        val seq = FloatArray(w * h * 3)
        gm.applyToStrip(
            w = w, h = h, frameKey = "135", seed = 777,
            getCodeRow = { y, out -> System.arraycopy(base, y * w * 3, out, 0, w * 3) },
            putCodeRow = { y, rowIn -> System.arraycopy(rowIn, 0, seq, y * w * 3, w * 3) },
        )

        val par = FloatArray(w * h * 3)
        gm.applyParallel(
            w = w, h = h, frameKey = "135", seed = 777,
            isCancelled = { false },
            fillInputBand = { y0, rows, band -> System.arraycopy(base, y0 * w * 3, band, 0, rows * w * 3) },
            consumeOutputBand = { y0, rows, band -> System.arraycopy(band, 0, par, y0 * w * 3, rows * w * 3) },
        )

        for (i in seq.indices) {
            assertEquals("grain parity idx=$i", seq[i], par[i], 1e-6f)
        }
    }
}
