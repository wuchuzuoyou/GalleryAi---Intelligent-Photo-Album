package com.galleryai.film

import android.graphics.Bitmap
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galleryai.dcp.DcpParser
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class AnyCamPortDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun typ240MatchesPythonOnArm64() {
        val look = context.assets.open(LeicaM240Look.ASSET).use { LeicaM240Look.decode(it.readBytes()) }
        val input = FloatArray(3)
        val output = FloatArray(3)
        var samples = 0
        var maxError = 0f
        instrumentation.context.assets.open("anycam_m240_kernel.tsv").bufferedReader().useLines { lines ->
            for (line in lines.drop(1)) {
                val fields = line.split('\t')
                val mode = LeicaM240Mode.valueOf(fields[0].uppercase(Locale.ROOT))
                val kernel = LeicaM240Kernel(look, mode, fields[1].toInt(), fields[2].toInt(), fields[3].toBooleanStrict())
                for (channel in 0..2) input[channel] = fields[4 + channel].toFloat()
                kernel.render(input, 1, output)
                for (channel in 0..2) {
                    val expected = fields[7 + channel].toFloat()
                    maxError = maxOf(maxError, abs(output[channel] - expected))
                    assertEquals(line, expected, output[channel], 2e-5f)
                }
                samples++
            }
        }
        assertEquals(2250, samples)
        Log.i("AnyCamPortTest", "Typ 240 samples=$samples maxError=$maxError")
    }

    @Test
    fun existingFujiSessionRendersAllFourRawLenses() {
        val look = FilmAssets.load(context, FilmEngines.FUJI_X100VI.looks.first())
        renderFourDngs("fuji") { it.render(look, FilmEngineParams()) }
    }

    @Test
    fun typ240SessionRendersAllFourRawLenses() {
        val engine = FilmEngines.LEICA_M240
        renderFourDngs("typ240") { it.renderSelected(context, engine, engine.looks.first(), FilmEngineParams()) }
    }

    @Test
    fun m10rAndM9RenderAllFourRawLenses() {
        for ((engine, name) in listOf(FilmEngines.LEICA_M10R to "m10r", FilmEngines.LEICA_M9 to "m9")) {
            renderFourDngs(name) {
                it.renderSelected(context, engine, engine.looks.first(), FilmEngineParams(engineId = engine.id))
            }
        }
    }

    @Test
    fun m9AutoWhiteUsesSameSensorWindowsForPreviewAndExport() {
        val rawDir = File(context.filesDir, "anycam-device-fixtures")
        val look = FilmAssets.loadM9(context)
        val awb = FilmAssets.loadM9Wb(context)
        val scenes = mapOf("120704" to "ultrawide", "120713" to "wide", "120719" to "tele", "120726" to "supertele")
        val points = mutableSetOf<LeicaM9WhiteBalance.Point>()
        for ((scene, lens) in scenes) {
            val raw = File(rawDir, "IMG_20261127_$scene.dng")
            val profile = DcpParser.parseAsset(context, "dcp/xiaomi14u_$lens.dcp", lens)
            fun solve(file: File, edge: Int, width: Int, height: Int): LeicaM9Look.AutoWhite {
                val session = FilmSession(file.absolutePath, profile)
                return try {
                    val prepared = session.prepare(edge)
                    assertEquals(width, prepared.width)
                    assertEquals(height, prepared.height)
                    session.m9AutoWhite(look, awb, 0f)
                } finally {
                    session.close()
                }
            }
            val preview = solve(raw, 512, 512, 384)
            val full = solve(raw, 0, 4096, 3072)
            assertEquals(scene, preview.point, full.point)
            assertArrayEquals(scene, preview.white, full.white, 0f)
            assertArrayEquals(scene, preview.neutral, full.neutral, 0f)
            points += full.point
            Log.i("AnyCamPortTest",
                "M9 BF547 $scene lens=$lens point=${full.point} CCT=${LeicaColorTemperature.nearestKelvin(full.white)}")
            if (lens == "wide") {
                for (orientation in listOf(6, 8)) {
                    val fixture = File(rawDir, "wide-orientation-$orientation.dng")
                    if (!fixture.isFile) continue
                    val rotated = solve(fixture, 1024, 768, 1024)
                    assertEquals("orientation=$orientation", full.point, rotated.point)
                    assertArrayEquals(full.neutral, rotated.neutral, 0f)
                }
            }
        }
        assertEquals("Four lenses yield scene-dependent white points", scenes.size, points.size)
    }

    @Test
    fun m10rAndM9MatchPythonOnSameLinearInput() {
        val m10r = FilmAssets.loadM10R(context)
        val m9 = FilmAssets.loadM9(context)
        val awb = FilmAssets.loadM9Wb(context)
        val maxima = mutableMapOf<String, Float>()
        var current = emptyList<String>()
        var render: ((FloatArray, Int, Float) -> Unit)? = null
        var count = 0
        instrumentation.context.assets.open("anycam_mcolor.tsv").bufferedReader().useLines { lines ->
            for (line in lines.drop(1)) {
                val cells = line.split('\t')
                val options = cells.take(9)
                val engine = cells[0]
                if (options != current) {
                    val lens = cells[1]
                    val profile = DcpParser.parseAsset(context, "dcp/xiaomi14u_$lens.dcp", lens)
                    val mul = FloatArray(3) { cells[6 + it].toFloat() }
                    val c = cells[3].toInt()
                    val s = cells[4].toInt()
                    render = if (engine == "m9") {
                        m9.frame(profile, mul, cells[2], c, s, awb)::render
                    } else {
                        m10r.frame(profile, mul, cells[2], c, s, cells[5].toBooleanStrict())::render
                    }
                    current = options
                }
                val input = FloatArray(3) { cells[9 + it].toFloat() }
                checkNotNull(render)(input, 1, 1f)
                for (i in 0..2) {
                    val expected = cells[12 + i].toFloat()
                    maxima[engine] = maxOf(maxima[engine] ?: 0f, abs(input[i] - expected))
                    assertEquals(line, expected, input[i], 1.01f / 255f)
                }
                count++
            }
        }
        assertEquals(384, count)
        Log.i("AnyCamPortTest", "M10-R/M9 samples=$count max rgb errors=$maxima")
    }

    @Test
    fun typ240DualDcpMatchesPythonOnSameLinearInput() {
        val look = context.assets.open(LeicaM240Look.ASSET).use { LeicaM240Look.decode(it.readBytes()) }
        var currentLens = ""
        var bridge: LeicaDcpBridge? = null
        var maxError = 0f
        var samples = 0
        instrumentation.context.assets.open("anycam_m240_bridge.tsv").bufferedReader().useLines { lines ->
            for (line in lines.drop(1)) {
                val fields = line.split('\t')
                val lens = fields[0]
                if (lens != currentLens) {
                    val profile = DcpParser.parseAsset(context, "dcp/xiaomi14u_$lens.dcp", lens)
                    val wb = FloatArray(3) { fields[1 + it].toFloat() }
                    bridge = LeicaDcpBridge.typ240(profile, look, wb)
                    currentLens = lens
                }
                val calibrated = checkNotNull(bridge)
                assertEquals(line, fields[4].toFloat(), calibrated.sceneKelvin, 1f)
                val rgb = FloatArray(3) { fields[5 + it].toFloat() }
                calibrated.toTyp240Camera12(rgb, 1, 1f)
                for (c in 0..2) {
                    val expected = fields[8 + c].toFloat()
                    maxError = maxOf(maxError, abs(rgb[c] - expected))
                    assertEquals(line, expected, rgb[c], 0.1f)
                }
                samples++
            }
        }
        assertEquals(64, samples)
        Log.i("AnyCamPortTest", "Typ 240 dual-DCP samples=$samples maxError12Bit=$maxError")
    }

    private fun renderFourDngs(engine: String, render: (FilmSession) -> Bitmap) {
        val rawDir = File(context.filesDir, "anycam-device-fixtures")
        val scenes = mapOf("120704" to "ultrawide", "120713" to "wide", "120719" to "tele", "120726" to "supertele")
        for ((scene, lens) in scenes) {
            val raw = File(rawDir, "IMG_20261127_$scene.dng")
            assertTrue("Missing test DNG ${raw.path}", raw.isFile)
            val profile = DcpParser.parseAsset(context, "dcp/xiaomi14u_$lens.dcp", lens)
            val session = FilmSession(raw.absolutePath, profile)
            try {
                val prepared = session.prepare(1024)
                assertEquals(1024, prepared.width)
                assertEquals(768, prepared.height)
                val start = android.os.SystemClock.elapsedRealtime()
                val bitmap = render(session)
                val renderMs = android.os.SystemClock.elapsedRealtime() - start
                try {
                    val colors = IntArray(bitmap.width)
                    bitmap.getPixels(colors, 0, bitmap.width, 0, bitmap.height / 2, bitmap.width, 1)
                    assertTrue("$scene center scanline should have tonal detail", colors.toSet().size > 64)
                    File(rawDir, "${scene}_${engine}_android.jpg").outputStream().use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it))
                    }
                    Log.i("AnyCamPortTest",
                        "$engine $scene ${bitmap.width}x${bitmap.height} decodeMs=${prepared.decodeMs} renderMs=$renderMs")
                } finally {
                    bitmap.recycle()
                }
            } finally {
                session.close()
            }
        }
    }
}
