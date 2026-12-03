package com.galleryai.film

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galleryai.dcp.DcpParser
import com.galleryai.hncs.HncsRaw
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * RAW 链路**真机**验证（v4.13.0）。分三段，互不掩盖：
 *
 *  1. `decodeMatchesPcDecode`：native libraw（设备）↔ rawpy（PC）的线性解码差异。
 *     只比聚合量 + 元数据——两边编译选项/SIMD 不同，逐像素不可能为零，先量出量级再加门限。
 *  2. `engineMatchesPcFixture`：把 PC 生成的线性输入喂给设备端引擎，验证 Kotlin/ART 浮点
 *     与 JVM 单测一致（这一段应接近逐位相同）。
 *  3. `endToEndOnDevice`：解码 + 引擎全链路，产出与 PC 参考在同一抽样网格上对比，
 *     同时记录真实耗时（这是"要不要把引擎下沉 native"的决策依据）。
 *
 * 数据准备（一次性）：
 * ```
 * adb push IMG_20261011_081732.dng /sdcard/Android/data/com.galleryai/files/film_test/
 * adb push app/src/test/resources/film/ /sdcard/Android/data/com.galleryai/files/film_test/
 * ```
 * （注意 Kotlin 的块注释可嵌套，注释里别写通配符斜杠星号，会把注释吃掉。）
 */
@RunWith(AndroidJUnit4::class)
class FilmDeviceTest {

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun dir() = File(ctx.getExternalFilesDir(null), "film_test").apply { mkdirs() }
    private fun f(name: String) = File(dir(), name)
    private fun dng() = f("IMG_20261011_081732.dng")

    /**
     * `println` 在 AndroidJUnitRunner 里只在失败时才回传流里，成功时看不到。
     * 所以把关键数字写进外部目录的 report.txt，`adb pull` 即可取证。
     */
    private fun report(line: String) {
        println(line)
        runCatching { f("report.txt").appendText(line + "\n") }
    }

    private fun floats(file: File): FloatArray {
        val b = file.readBytes()
        require(b.size % 4 == 0) { "${file.name} 不是 float32 数组" }
        val fb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val out = FloatArray(b.size / 4)
        fb.get(out)
        return out
    }

    private fun kv(file: File): Map<String, String> =
        file.readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .mapNotNull { l ->
                val i = l.indexOf('=')
                // meta.txt 里 case=... 行有空格分隔的多段，这里只取第一个键值对
                val head = if (l.startsWith("case=")) l.substringBefore(' ') else l
                val j = head.indexOf('=')
                if (i <= 0 || j <= 0) null else head.substring(0, j) to head.substring(j + 1)
            }.toMap()

    @Test
    fun decodeMatchesPcDecode() {
        val dng = dng()
        assumeTrue("未推送 DNG 到 ${dir()}", dng.isFile)
        val expect = kv(f("device_expect.txt"))
        val dims = IntArray(2)
        val meta = FloatArray(8)
        val t0 = System.currentTimeMillis()
        // 此 PC 夹具使用 rawpy 默认解码，未应用 OpcodeList2。
        val cam = HncsRaw.decodeDngLinear16(dng.absolutePath, 0, dims, meta, correctDng = false)
        val ms = System.currentTimeMillis() - t0
        assertTrue("线性解码返回 null", cam != null)
        requireNotNull(cam)
        val w = dims[0]
        val h = dims[1]
        report("[decode] ${w}x${h} in ${ms}ms, camMul=${meta[0]},${meta[1]},${meta[2]} black=${meta[4]} white=${meta[5]}")

        // 尺寸应与 PC（rawpy sizes.height/width）一致
        assertEquals("宽", expect["full_w"]!!.toInt(), w)
        assertEquals("高", expect["full_h"]!!.toInt(), h)

        // cam_mul 是元数据，应当高度一致（比值口径，整体归一化无关）
        val em = expect["cam_mul"]!!.split(",").map { it.toFloat() }
        val g = meta[1]
        for (c in 0 until 3) {
            val got = if (abs(g) > 1e-6f) meta[c] / g else meta[c]
            val exp = em[c] / em[1]
            assertTrue("cam_mul[$c] 归一化后 ${got} vs ${exp}", abs(got - exp) < 5e-3f)
        }

        // 聚合量：在同一 stride 网格上比均值
        val stride = expect["stride"]!!.toInt()
        var sr = 0.0
        var sg = 0.0
        var sb = 0.0
        var cnt = 0L
        var y = 0
        while (y < h) {
            var x = 0
            val rowBase = y.toLong() * w
            while (x < w) {
                val idx = ((rowBase + x) * 3).toInt()
                sr += (cam[idx].toInt() and 0xFFFF) / 65535.0
                sg += (cam[idx + 1].toInt() and 0xFFFF) / 65535.0
                sb += (cam[idx + 2].toInt() and 0xFFFF) / 65535.0
                cnt++
                x += stride
            }
            y += stride
        }
        val mr = sr / cnt
        val mg = sg / cnt
        val mb = sb / cnt
        report("[decode] stride-mean R=%.5f G=%.5f B=%.5f (PC %.5f / %.5f / %.5f)".format(
            mr, mg, mb, expect["mean_r"]!!.toDouble(), expect["mean_g"]!!.toDouble(),
            expect["mean_b"]!!.toDouble()))
        assertTrue("R 均值偏差过大", abs(mr - expect["mean_r"]!!.toDouble()) < 0.004)
        assertTrue("G 均值偏差过大", abs(mg - expect["mean_g"]!!.toDouble()) < 0.004)
        assertTrue("B 均值偏差过大", abs(mb - expect["mean_b"]!!.toDouble()) < 0.004)
    }

    @Test
    fun engineMatchesPcFixture() {
        val meta = f("meta.txt")
        assumeTrue("未推送夹具到 ${dir()}", meta.isFile)
        val m = kv(meta)
        val n = m["n"]!!.toInt()
        val cct = m["cct"]!!.toFloat()
        val cam = floats(f("camrgb.bin"))
        val mTotal = floats(f("cam_to_pp.bin"))
        val hsm = floats(f("src_hsm.bin"))
        val look = X100Look.load(File(ctx.cacheDir, "look.bin").also {
            ctx.assets.open("film/x100vi_classic_neg.bin").use { i -> it.outputStream().use(i::copyTo) }
        })

        val pp = FloatArray(n * 3)
        for (i in 0 until n) {
            val o = i * 3
            pp[o] = mTotal[0] * cam[o] + mTotal[1] * cam[o + 1] + mTotal[2] * cam[o + 2]
            pp[o + 1] = mTotal[3] * cam[o] + mTotal[4] * cam[o + 1] + mTotal[5] * cam[o + 2]
            pp[o + 2] = mTotal[6] * cam[o] + mTotal[7] * cam[o + 1] + mTotal[8] * cam[o + 2]
        }
        val engine = FilmEngine(
            look, FilmEngine.Params(), hsm, intArrayOf(90, 30, 1), false, cct,
            // The PC fixture uses the original highlight curve. Current
            // rendering is exercised separately by the RAW regression test.
            preserveHighlightHeadroom = false,
        )
        val out = FloatArray(n * 3)
        val t0 = System.currentTimeMillis()
        engine.render(pp, n, out)
        val ms = System.currentTimeMillis() - t0

        val expect = floats(f("out_classic_neg.bin"))
        var worst = 0f
        for (i in out.indices) worst = maxOf(worst, abs(out[i] - expect[i]))
        report("[engine] n=$n in ${ms}ms (%.2f us/px), worst=%.3f/255".format(
            ms * 1000.0 / n, worst * 255f))
        assertTrue("设备端引擎与 PC 参考最大偏差 ${"%.2f".format(worst * 255f)}/255 > 2", worst * 255f <= 2f)
    }

    @Test
    fun endToEndOnDevice() {
        val dng = dng()
        assumeTrue("未推送 DNG 到 ${dir()}", dng.isFile)
        val dcp = DcpParser.parse(ctx.assets.open("dcp/xiaomi14u_wide.dcp").use { it.readBytes() }, "14u_wide")
        val look = X100Look.load(File(ctx.cacheDir, "look.bin").also {
            ctx.assets.open("film/x100vi_classic_neg.bin").use { i -> it.outputStream().use(i::copyTo) }
        })

        // 端到端只验"跑通 + 数值合理 + 吞吐"，**不做全分辨率像素对拍**：
        // 12.6MP × 16 轮伪逆在 debug 包（解释执行）下是分钟级，会把验证变成耐力测试。
        // 逐像素口径已由 engineMatchesPcFixture（同一 PC 输入 → 设备引擎）与
        // 桌面单测（设备输入 ← 同一份夹具）双向钉住。
        val longEdge = 1024
        val t0 = System.currentTimeMillis()
        val res = FilmPipeline.render(
            FilmPipeline.Request(
                rawPath = dng.absolutePath,
                profile = dcp,
                look = look,
                params = FilmEngine.Params(),
                longEdge = longEdge,
            )
        )
        val ms = System.currentTimeMillis() - t0
        val bmp = res.bitmap
        val px = bmp.width.toLong() * bmp.height
        report(
            "[e2e] ${bmp.width}x${bmp.height} ($px px) in ${ms}ms -> %.1f px/s | CCT=%.1fK weight=%.3f".format(
                px * 1000.0 / ms, res.cct, res.weight
            )
        )

        // 数值合理性：不能是全黑/全白/NaN，均值应落在胶片模拟的常见区间
        val row = IntArray(bmp.width)
        var sum = 0.0
        var minV = 255
        var maxV = 0
        var y = 0
        while (y < bmp.height) {
            bmp.getPixels(row, 0, bmp.width, 0, y, bmp.width, 1)
            for (p in row) {
                val l = (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
                sum += l
                if (l < minV) minV = l
                if (l > maxV) maxV = l
            }
            y += 8
        }
        val mean = sum / (bmp.height / 8.0 * bmp.width)
        report("[e2e] luma mean=%.1f min=%d max=%d".format(mean, minV, maxV))
        assertTrue("输出不应接近全黑（mean=$mean）", mean > 20)
        assertTrue("输出不应接近全白（mean=$mean）", mean < 235)
        assertTrue("动态范围应有内容（min=$minV max=$maxV）", maxV - minV > 40)
    }
}
