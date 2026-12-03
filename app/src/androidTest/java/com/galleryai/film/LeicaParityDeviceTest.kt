package com.galleryai.film

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galleryai.dcp.DcpParser
import com.galleryai.hncs.HncsRaw
import java.io.File
import kotlin.math.pow
import org.junit.Test
import org.junit.runner.RunWith

/**
 * PC(AnyCam, torch) 与手机(Kotlin) 同图同参渲染对照。
 *
 * 只做取证：把解码、桥接、曝光、kernel 各环节的中间均值写进 report.txt，
 * 便于和 PC 端 python 脚本逐项对齐，定位"手机偏白"发生在哪一步。
 */
@RunWith(AndroidJUnit4::class)
class LeicaParityDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val log = StringBuilder()
    private val outDir by lazy { File(context.filesDir, "leica-parity").apply { mkdirs() } }
    private val raw by lazy { File(context.filesDir, "anycam-device-fixtures/IMG_20261127_120713.dng") }

    private fun line(s: String) {
        log.appendLine(s)
        android.util.Log.i("LeicaParity", s)
    }

    /** 采样统计：稀疏取点，避开 JPEG/统计开销。 */
    private fun sampleMean(values: FloatArray, pixels: Int, step: Int): DoubleArray {
        val sum = DoubleArray(3)
        var n = 0
        var i = 0
        while (i < pixels) {
            for (c in 0..2) sum[c] += values[i * 3 + c]
            n++
            i += step
        }
        return DoubleArray(3) { sum[it] / n }
    }

    private fun bitmapYMean(bitmap: Bitmap): DoubleArray {
        val row = IntArray(bitmap.width)
        val sum = DoubleArray(4) // R, G, B, Y
        var n = 0
        var y = 0
        while (y < bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            var x = 0
            while (x < bitmap.width) {
                val p = row[x]
                val r = ((p shr 16) and 0xff) / 255.0
                val g = ((p shr 8) and 0xff) / 255.0
                val b = (p and 0xff) / 255.0
                sum[0] += r; sum[1] += g; sum[2] += b
                sum[3] += 0.299 * r + 0.587 * g + 0.114 * b
                n++
                x += 16
            }
            y += 16
        }
        return DoubleArray(4) { sum[it] / n }
    }

    @Test
    fun dumpTyp240Pipeline() {        check(raw.isFile) { "missing test DNG ${raw.path}" }
        val profile = DcpParser.parseAsset(context, "dcp/xiaomi14u_wide.dcp", "wide")
        val dims = IntArray(2)
        val meta = FloatArray(HncsRaw.LINEAR_META_SIZE)
        val cam = checkNotNull(HncsRaw.decodeDngLinear16(raw.absolutePath, 0, dims, meta, true, null)) {
            "linear decode failed"
        }
        val w = dims[0]
        val h = dims[1]
        val n = w * h
        line("decode ${w}x$h camMul=${meta[0]},${meta[1]},${meta[2]},${meta[3]} black=${meta[4]} white=${meta[5]}")
        line("baseline=${meta[8]} headroom=${meta[9]} ev100=${meta[10]} profileOffset=${profile.baselineExposureOffset}")

        val camUnit = FloatArray(n * 3) { (cam[it].toInt() and 0xffff) / 65535f }
        val camMean = sampleMean(camUnit, n, 997)
        line("cam /65535 mean = ${camMean[0]},${camMean[1]},${camMean[2]}")

        val look = context.assets.open(LeicaM240Look.ASSET).use { LeicaM240Look.decode(it.readBytes()) }
        val camMul = FloatArray(3) { meta[it] }
        val white = LeicaDcpBridge.cameraWhite(profile, camMul)
        line("sceneWhite=${white[0]},${white[1]},${white[2]}")
        val bridge = LeicaDcpBridge.create(profile, look.adobe, white)
        line("sceneKelvin=${bridge.sceneKelvin}")

        val gain = meta[9] * 2f.pow(0f + meta[8] + profile.baselineExposureOffset)
        line("exposureGain=$gain  (headroom=${meta[9]} * 2^(0+${meta[8]}+${profile.baselineExposureOffset}))")

        // 桥接到 Typ 240 12bit 相机码值（不含 kernel）
        val bridged = camUnit.copyOf()
        bridge.toTyp240Camera12(bridged, n, gain)
        val bridgeMean = sampleMean(bridged, n, 997)
        line("bridge out mean = ${bridgeMean[0]},${bridgeMean[1]},${bridgeMean[2]} (of 3750)")

        // 同一批采样点过 kernel，看每一步的亮度重心
        val kernel = LeicaM240Kernel(look, LeicaM240Mode.STANDARD, 0, 0, false)
        val probe = FloatArray(3)
        val out = FloatArray(3)
        var s0 = 0.0
        var s1 = 0.0
        var s2 = 0.0
        var k = 0
        var i = 0
        while (i < n) {
            for (c in 0..2) probe[c] = camUnit[i * 3 + c]
            bridge.toTyp240Camera12(probe, 1, gain)
            kernel.render(probe, 1, out)
            s0 += out[0]; s1 += out[1]; s2 += out[2]
            k++
            i += 997
        }
        line("kernel out mean = ${s0 / k},${s1 / k},${s2 / k}")

        // 全尺寸走 App 真实入口
        val session = FilmSession(raw.absolutePath, profile)
        try {
            val prepared = session.prepare(0)
            line("session prepared ${prepared.width}x${prepared.height} cct=${prepared.cct} weight=${prepared.weight}")
            val t0 = System.currentTimeMillis()
            val engine = FilmEngines.LEICA_M240
            val bitmap = session.renderSelected(
                context, engine, engine.looks.first(), FilmEngineParams(engineId = engine.id),
            )
            line("renderSelected ${bitmap.width}x${bitmap.height} in ${System.currentTimeMillis() - t0}ms")
            val stats = bitmapYMean(bitmap)
            line("bitmap mean R=${stats[0]} G=${stats[1]} B=${stats[2]} Y=${stats[3]}")
            File(outDir, "android_m240p_standard_camera.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            bitmap.recycle()
        } finally {
            session.close()
        }
        File(outDir, "report_m240.txt").writeText(log.toString())
    }

    /**
     * 反证「手机偏亮来自 DNG 镜头增益表」：同一套 bridge + kernel，只切换解码时是否应用
     * OpcodeList2 增益表。PC(AnyCam/rawpy) 不应用，所以 correctDng=false 那一张应与 PC 对齐。
     */
    @Test
    fun renderTyp240WithAndWithoutDngCorrection() {
        val profile = DcpParser.parseAsset(context, "dcp/xiaomi14u_wide.dcp", "wide")
        val look = context.assets.open(LeicaM240Look.ASSET).use { LeicaM240Look.decode(it.readBytes()) }
        for (correct in listOf(false, true)) {
            val dims = IntArray(2)
            val meta = FloatArray(HncsRaw.LINEAR_META_SIZE)
            val cam = checkNotNull(HncsRaw.decodeDngLinear16(raw.absolutePath, 0, dims, meta, correct, null))
            val n = dims[0] * dims[1]
            val gain = meta[9] * 2f.pow(0f + meta[8] + profile.baselineExposureOffset)
            val buf = FloatArray(n * 3) { (cam[it].toInt() and 0xffff) / 65535f }
            val camMul = FloatArray(3) { meta[it] }
            val bridge = LeicaDcpBridge.create(profile, look.adobe, LeicaDcpBridge.cameraWhite(profile, camMul))
            bridge.toTyp240Camera12(buf, n, gain)
            LeicaM240Kernel(look, LeicaM240Mode.STANDARD, 0, 0, false).render(buf, n, buf)
            val pixels = IntArray(n) { i ->
                val r = (buf[i * 3].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                val g = (buf[i * 3 + 1].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                val b = (buf[i * 3 + 2].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            val bitmap = Bitmap.createBitmap(pixels, dims[0], dims[1], Bitmap.Config.ARGB_8888)
            val name = if (correct) "manual_m240_dngcorr.png" else "manual_m240_nodngcorr.png"
            File(outDir, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val stats = bitmapYMean(bitmap)
            line("$name ${dims[0]}x${dims[1]} gain=$gain R=${stats[0]} G=${stats[1]} B=${stats[2]} Y=${stats[3]}")
            bitmap.recycle()
        }
        File(outDir, "report_nodng.txt").writeText(log.toString())
    }

    /** M10-R / M9 走的是另一套 LeicaMColor，但共用解码层；一并取证确认同源。 */
    @Test
    fun dumpM10rAndM9() {
        val profile = DcpParser.parseAsset(context, "dcp/xiaomi14u_wide.dcp", "wide")
        for (engine in listOf(FilmEngines.LEICA_M10R, FilmEngines.LEICA_M9)) {
            val session = FilmSession(raw.absolutePath, profile)
            try {
                session.prepare(0)
                val t0 = System.currentTimeMillis()
                val bitmap = session.renderSelected(
                    context, engine, engine.looks.first(), FilmEngineParams(engineId = engine.id),
                )
                val stats = bitmapYMean(bitmap)
                line("${engine.id} ${bitmap.width}x${bitmap.height} in ${System.currentTimeMillis() - t0}ms " +
                    "R=${stats[0]} G=${stats[1]} B=${stats[2]} Y=${stats[3]}")
                File(outDir, "android_${engine.id}_standard_camera.png").outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                bitmap.recycle()
            } finally {
                session.close()
            }
        }
        File(outDir, "report_m10r_m9.txt").writeText(log.toString())
    }

    /** ARRI SDR 端到端：与电脑端 `run_anycam.py arri --look 3110 --display sdr` 同图对比。 */
    @Test
    fun renderArriLook() {
        val profile = DcpParser.parseAsset(context, "dcp/xiaomi14u_wide.dcp", "wide")
        val engine = FilmEngines.ARRI
        val look = engine.looks.first { it.asset == "3110" }
        val session = FilmSession(raw.absolutePath, profile)
        try {
            session.prepare(0)
            val t0 = System.currentTimeMillis()
            val bitmap = session.renderSelected(
                context, engine, look, FilmEngineParams(engineId = engine.id, lookId = "3110"),
            )
            val stats = bitmapYMean(bitmap)
            line("arri_3110 ${bitmap.width}x${bitmap.height} in ${System.currentTimeMillis() - t0}ms " +
                "R=${stats[0]} G=${stats[1]} B=${stats[2]} Y=${stats[3]}")
            File(outDir, "android_arri_3110_sdr.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            bitmap.recycle()
        } finally {
            session.close()
        }
        File(outDir, "report_arri.txt").writeText(log.toString())
    }
}
