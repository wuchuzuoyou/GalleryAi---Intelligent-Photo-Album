package com.galleryai.film

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galleryai.dcp.DcpParser
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 高光品红修复验证（对齐 AnyCam 的判定口径）：
 * 品红像素 = R>0.55 且 B>0.55 且 G < min(R,B)-0.06。
 *
 * 期望（PC 报告，同一张 IMG_20261126_091803.dng）：
 *   Leica M Typ 240 修复前 7554 → 修复后 99；X100VI 11695 → 103。
 */
@RunWith(AndroidJUnit4::class)
class HighlightDesatDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir by lazy { File(context.filesDir, "anycam-device-fixtures") }
    private val log = StringBuilder()

    private data class Stats(val magenta: Int, val nearWhite: Int, val meanY: Double, val total: Int)

    private fun statsOf(bitmap: Bitmap): Stats {
        val w = bitmap.width
        val h = bitmap.height
        val row = IntArray(w)
        var magenta = 0
        var nearWhite = 0
        var sum = 0.0
        var n = 0
        var y = 0
        while (y < h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (p in row) {
                val r = ((p shr 16) and 0xff) / 255.0
                val g = ((p shr 8) and 0xff) / 255.0
                val b = (p and 0xff) / 255.0
                if (r > 0.55 && b > 0.55 && g < minOf(r, b) - 0.06) magenta++
                if (maxOf(r, maxOf(g, b)) >= 0.9) nearWhite++
                sum += 0.299 * r + 0.587 * g + 0.114 * b
                n++
            }
            y += 2
        }
        return Stats(magenta, nearWhite, sum / n, n)
    }

    private fun render(rawName: String, engine: FilmEngines.FilmEngine, lookAsset: String): Stats? {
        val raw = File(dir, rawName)
        if (!raw.isFile) {
            log.appendLine("$rawName: missing")
            return null
        }
        // 品红素材是 75mm 长焦照片（PC 报告同口径），其余按主摄校准
        val dcp = if (rawName.startsWith("magenta_091803")) "dcp/xiaomi14u_tele.dcp" else "dcp/xiaomi14u_wide.dcp"
        val dcpId = if (rawName.startsWith("magenta_091803")) "tele" else "wide"
        val profile = DcpParser.parseAsset(context, dcp, dcpId)
        val session = FilmSession(raw.absolutePath, profile)
        return try {
            session.prepare(0)
            val look = engine.looks.first { it.asset == lookAsset }
            val t0 = System.currentTimeMillis()
            val bitmap = session.renderSelected(
                context, engine, look, FilmEngineParams(engineId = engine.id, lookId = lookAsset),
            )
            val s = statsOf(bitmap)
            log.appendLine(
                "$rawName ${engine.id}/$lookAsset ${bitmap.width}x${bitmap.height} " +
                    "in ${System.currentTimeMillis() - t0}ms magenta=${s.magenta} nearWhite=${s.nearWhite} " +
                    "Y=${"%.4f".format(s.meanY)} sampled=${s.total}",
            )
            val out = File(context.filesDir, "desat-${rawName.removeSuffix(".dng")}-${engine.id}.png")
            out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            s
        } finally {
            session.close()
        }
    }

    @Test
    fun highlightMagentaAfterFix() {
        // 品红素材：长焦、树叶间天空过曝
        render("magenta_091803.dng", FilmEngines.LEICA_M240, "standard")
        render("magenta_091803.dng", FilmEngines.FUJI_X100VI, "provia")
        // 「发黑」素材：同一套引擎，看 Y 与近白像素占比
        render("dark_170602.dng", FilmEngines.LEICA_M240, "standard")
        render("dark_170602.dng", FilmEngines.FUJI_X100VI, "provia")
        // 反光杂色素材（v5.2.1 验证）
        render("lake_372.dng", FilmEngines.LEICA_M240, "standard")
        render("lake_321.dng", FilmEngines.LEICA_M240, "standard")
        File(context.filesDir, "desat-report.txt").writeText(log.toString())
        android.util.Log.i("Desat", log.toString())
    }
}
