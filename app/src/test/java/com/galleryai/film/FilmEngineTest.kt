package com.galleryai.film

import com.galleryai.dcp.DcpParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * RAW 胶片链路的对拍：Kotlin（`DcpCalibration` + `FilmEngine`）↔ Python 参考实现
 * （`anythingfuji` 的 `dcp.py` / `gpu_engine.py`）。
 *
 * 夹具由 `tools/film/gen_fixtures.py` 从 **Xiaomi 14 Ultra 真机 DNG**
 * （`IMG_20261011_081732.dng`，主摄 23mm / 8.72mm / f2.0，CCT≈6011K）生成：
 *  - `camrgb.bin`：线性相机 RGB（rawpy `ColorSpace.raw` + `user_wb=1,1,1,1`），按 stride 抽样的 N 点；
 *  - `cam_to_pp.bin`：`load_raw_to_prophoto` 返回的 m_total（已并入 WB 与增益）；
 *  - `src_hsm.bin`：按 CCT 混合后的 14U 主摄 HueSatMap；
 *  - `out_<case>.bin`：参考引擎输出（sRGB 编码）。
 *
 * 容差 ±2/255：两边都是 float32 但算子顺序/`pow` 实现有差异，量化级内属正常。
 * **这条用例挂掉就等于 RAW 链路口径漂了，不允许调容差蒙过去。**
 */
class FilmEngineTest {

    private fun asset(name: String): File {
        val candidates = listOf(
            File("src/main/assets/$name"),
            File("app/src/main/assets/$name"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("找不到资产 $name，cwd=${File(".").absolutePath}")
    }

    private fun res(name: String): File {
        val candidates = listOf(
            File("src/test/resources/film/$name"),
            File("app/src/test/resources/film/$name"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("找不到夹具 $name，cwd=${File(".").absolutePath}")
    }

    private fun floats(file: File): FloatArray {
        val bytes = file.readBytes()
        require(bytes.size % 4 == 0) { "${file.name} 不是 float32 数组" }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(bytes.size / 4)
        buf.asFloatBuffer().get(out)
        return out
    }

    private fun meta(): Map<String, String> =
        res("meta.txt").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .mapNotNull { line ->
                val i = line.indexOf('=')
                if (i <= 0) null else line.substring(0, i) to line.substring(i + 1)
            }.toMap()

    private fun caseLines(): List<Map<String, String>> =
        res("meta.txt").readLines()
            .filter { it.startsWith("case=") }
            .map { line ->
                line.split(" ").mapNotNull { tok ->
                    val i = tok.indexOf('=')
                    if (i <= 0) null else tok.substring(0, i) to tok.substring(i + 1)
                }.toMap()
            }

    @Test
    fun calibrationReproducesReferenceSession() {
        val m = meta()
        val dcp = DcpParser.parse(asset("dcp/xiaomi14u_wide.dcp").readBytes(), "test_14u_wide")
        assertTrue("14U 主摄 profile 应带相机矩阵", dcp.colorMatrix1 != null && dcp.forwardMatrix2 != null)

        val camMul = m["wb"]!!.split(",").map { it.toFloat() }.toFloatArray()
        val cal = DcpCalibration.build(dcp, camMul, totalGain = 1f)

        val expectCct = m["cct"]!!.toFloat()
        assertEquals("CCT 应与参考实现一致", expectCct, cal.cct, 0.5f)
        assertTrue("CCT 应落在 5500~6500K（该片 6011K）", cal.cct in 5500f..6500f)

        val expectM = floats(res("cam_to_pp.bin"))
        var worstM = 0f
        for (i in 0 until 9) worstM = maxOf(worstM, abs(expectM[i] - cal.camToPp[i]))
        assertTrue("cam_to_pp 与参考差 $worstM（应 <1e-5）", worstM < 1e-5f)

        val expectHsm = floats(res("src_hsm.bin"))
        assertEquals("HSM 表长", expectHsm.size, cal.srcHueSat.size)
        var worstH = 0f
        for (i in expectHsm.indices) worstH = maxOf(worstH, abs(expectHsm[i] - cal.srcHueSat[i]))
        assertTrue("按 CCT 混合后的 HSM 与参考差 $worstH（应 <1e-6）", worstH < 1e-6f)
        assertEquals(listOf(90, 30, 1), cal.hueSatDims.toList())
    }

    @Test
    fun hueSatChainMatchesReferenceBeforeEngine() {
        // 只跑"正向源表 + 逆向目标表"这一步，隔离 HSM 与引擎的偏差来源
        val m = meta()
        val n = m["n"]!!.toInt()
        val cct = m["cct"]!!.toFloat()
        val cam = floats(res("camrgb.bin"))
        val mTotal = floats(res("cam_to_pp.bin"))
        val hsm = floats(res("src_hsm.bin"))
        val dims = intArrayOf(90, 30, 1)
        val look = X100Look.load(asset("film/x100vi_classic_neg.bin"))
        val dst = look.mixedHueSat(cct)

        val expect = floats(res("post_hsm.bin"))
        val op = HueSatOp()
        var worst = 0f
        var worstAt = -1
        for (i in 0 until n) {
            val o = i * 3
            val v = floatArrayOf(
                mTotal[0] * cam[o] + mTotal[1] * cam[o + 1] + mTotal[2] * cam[o + 2],
                mTotal[3] * cam[o] + mTotal[4] * cam[o + 1] + mTotal[5] * cam[o + 2],
                mTotal[6] * cam[o] + mTotal[7] * cam[o + 1] + mTotal[8] * cam[o + 2],
            )
            op.applyInPlace(v, hsm, dims, srgbEncoded = false)
            op.invertInPlace(v, dst, intArrayOf(look.hsmH, look.hsmS, 1))
            for (k in 0 until 3) {
                val d = abs(v[k] - expect[o + k])
                if (d > worst) { worst = d; worstAt = o + k }
            }
        }
        println("[post_hsm] worst=%.6f at idx=%d (got %.6f, exp %.6f)".format(
            worst, worstAt, 0f, expect[worstAt]))
        assertTrue("双 HSM 后与参考差 $worst（应 <1e-4，线性域的绝对差）", worst < 1e-4f)
    }

    @Test
    fun engineMatchesReferenceForAllCases() {
        val m = meta()
        val n = m["n"]!!.toInt()
        val cct = m["cct"]!!.toFloat()
        val cam = floats(res("camrgb.bin"))
        assertEquals("输入点数", n * 3, cam.size)

        val mTotal = floats(res("cam_to_pp.bin"))
        val hsm = floats(res("src_hsm.bin"))
        val dims = intArrayOf(90, 30, 1)

        // cam_rgb → ProPhoto(D50) 线性（这一步由 DcpCalibration 负责，上面已单独验过常数）
        val pp = FloatArray(n * 3)
        for (i in 0 until n) {
            val o = i * 3
            pp[o] = mTotal[0] * cam[o] + mTotal[1] * cam[o + 1] + mTotal[2] * cam[o + 2]
            pp[o + 1] = mTotal[3] * cam[o] + mTotal[4] * cam[o + 1] + mTotal[5] * cam[o + 2]
            pp[o + 2] = mTotal[6] * cam[o] + mTotal[7] * cam[o + 1] + mTotal[8] * cam[o + 2]
        }

        val cases = caseLines()
        assertTrue("夹具里应至少有两个用例", cases.size >= 2)
        for (c in cases) {
            val name = c["case"]!!
            val film = c["film"]!!
            val look = X100Look.load(asset("film/x100vi_$film.bin"))
            val params = FilmEngine.Params(
                dr = c["dr"]!!.toInt(),
                highlight = c["hl"]!!.toFloat(),
                shadow = c["sh"]!!.toFloat(),
                colorStep = c["color"]!!.toInt(),
                wbR = c["wbr"]!!.toInt(),
                wbB = c["wbb"]!!.toInt(),
                colorChrome = c["cce"]!!.toInt(),
                colorChromeBlue = c["fxb"]!!.toInt(),
            )
            val engine = FilmEngine(
                look, params, hsm, dims, srcHueSatSrgb = false, cct = cct,
                preserveHighlightHeadroom = false,
            )
            val out = FloatArray(n * 3)
            engine.render(pp.copyOf(), n, out)

            val expect = floats(res("out_$name.bin"))
            assertEquals("输出点数（$name）", out.size, expect.size)
            var worst = 0f
            var worstAt = -1
            var sum = 0.0
            for (i in out.indices) {
                val d = abs(out[i] - expect[i])
                sum += d
                if (d > worst) { worst = d; worstAt = i }
            }
            val worst255 = worst * 255f
            val mean255 = (sum / out.size) * 255.0
            println(
                "[$name] worst=%.3f/255 mean=%.4f/255 at px#%d (got %.4f, exp %.4f)".format(
                    worst255, mean255, worstAt / 3, out[worstAt], expect[worstAt],
                )
            )
            assertTrue(
                "[$name] 与参考实现最大偏差 ${"%.2f".format(worst255)}/255 > 2",
                worst255 <= 2.0f,
            )
            assertTrue("[$name] 平均偏差应远小于 1/255", mean255 < 0.5)
        }
    }

    @Test
    fun hueSatHighlightsUseLastValuePlaneWithoutClippingOrExtrapolation() {
        val op = HueSatOp(preserveHighlightHeadroom = true)
        val dims = intArrayOf(1, 2, 2)
        val table = floatArrayOf(
            0f, 1f, .8f, 0f, 1f, .8f,
            0f, 1f, 1.1f, 0f, 1f, 1.1f,
        )
        val rgb = floatArrayOf(2f, 1.6f, 1.8f)
        op.applyInPlace(rgb, table, dims)
        assertEquals(2.2f, rgb[0], 1e-5f)
        assertEquals(1.76f, rgb[1], 1e-5f)
        assertEquals(1.98f, rgb[2], 1e-5f)
        op.invertInPlace(rgb, table, dims)
        assertEquals(2f, rgb[0], 1e-5f)
        assertEquals(1.6f, rgb[1], 1e-5f)
        assertEquals(1.8f, rgb[2], 1e-5f)
    }

    @Test
    fun neutralRawHighlightsStayBrightAcrossAllLooksAndDynamicRanges() {
        val pp = floatArrayOf(1.8f, 1.8f, 1.8f, 2.8f, 2.8f, 2.8f)
        for (name in X100Look.NAMES) {
            val look = X100Look.load(asset("film/x100vi_$name.bin"))
            for (dr in listOf(100, 200)) {
                val engine = FilmEngine(look, FilmEngine.Params(dr = dr), null, intArrayOf(), false, 6000f)
                val rgb = FloatArray(pp.size)
                engine.render(pp, 2, rgb)
                for (i in 0..3 step 3) {
                    val r = rgb[i]
                    val g = rgb[i + 1]
                    val b = rgb[i + 2]
                    assertTrue("$name DR$dr: highlight $r/$g/$b", minOf(r, g, b) >= .65f)
                    assertTrue("$name DR$dr: purple highlight $r/$g/$b", minOf(r, b) - g <= .08f)
                }
            }
        }
    }

    @Test
    fun brightBlueSkyRollsOffWithoutClippingOrFlattening() {
        val look = X100Look.load(asset("film/x100vi_provia.bin"))
        // DCP-calibrated sky samples from a 14 Ultra DNG with +3.95 EV baseline.
        val sky = floatArrayOf(2.03f, 2.122f, 2.707f, 3.074f, 3.220f, 4.012f, 4.804f, 5.038f, 6.065f)
        for (dr in listOf(100, 200)) {
            val engine = FilmEngine(look, FilmEngine.Params(dr = dr), null, intArrayOf(), false, 6000f)
            val out = FloatArray(sky.size)
            engine.render(sky, 3, out)
            for (i in out.indices step 3) {
                assertTrue("DR$dr lost the sky hue: ${out.slice(i..i + 2)}", out[i] < out[i + 1] && out[i + 1] < out[i + 2])
                assertTrue("DR$dr clipped sky: ${out[i + 2]}", out[i + 2] < 254.5f / 255f)
            }
            assertTrue("DR$dr lost sky gradation", out[7] - out[1] > 1f / 255f)
        }
    }

    @Test
    fun allTwentyLooksDecode() {
        // 资产解析是最容易"差 4 字节不自知"的地方：20 套全解一遍，且表长正确
        var count = 0
        for (name in X100Look.NAMES) {
            val f = asset("film/x100vi_$name.bin")
            val look = X100Look.load(f)
            assertEquals("cube 尺寸（$name）", 17 * 17 * 17 * 3, look.cube.size)
            assertEquals("tone 点数（$name）", 40, look.tone.size)
            assertEquals("曲线（$name）", 3 * 31, look.curves.size)
            assertEquals("阴影表（$name）", 2 * 7 * 40, look.shadows.size)
            assertEquals("HSM 行数（$name）", 90, look.hsmH)
            assertEquals("HSM 列数（$name）", 30, look.hsmS)
            assertEquals("HSM 表长（$name）", 90 * 30 * 3, look.hsmTable1.size)
            assertTrue("scale 应 >0（$name）", look.scale > 0f)
            if (look.hueRes != null) {
                assertEquals("hueres 表长（$name）", 3 * 36 * 6 * 8, look.hueRes.size)
            }
            count++
        }
        assertEquals("20 套 look", 20, count)
    }

    @Test
    fun precomputedInverseTableMatchesDirectIteration() {
        val m = meta()
        val n = m["n"]!!.toInt()
        val cct = m["cct"]!!.toFloat()
        val cam = floats(res("camrgb.bin"))
        val mTotal = floats(res("cam_to_pp.bin"))
        val hsm = floats(res("src_hsm.bin"))
        val dims = intArrayOf(90, 30, 1)
        val pp = FloatArray(n * 3)
        for (i in 0 until n) {
            val o = i * 3
            pp[o] = mTotal[0] * cam[o] + mTotal[1] * cam[o + 1] + mTotal[2] * cam[o + 2]
            pp[o + 1] = mTotal[3] * cam[o] + mTotal[4] * cam[o + 1] + mTotal[5] * cam[o + 2]
            pp[o + 2] = mTotal[6] * cam[o] + mTotal[7] * cam[o + 1] + mTotal[8] * cam[o + 2]
        }

        val look = X100Look.load(asset("film/x100vi_classic_neg.bin"))
        val invTable = HueSatInverse.get(
            look.mixedHueSat(cct),
            look.hsmH,
            look.hsmS,
            preserveHighlightHeadroom = false,
        )
        val params = FilmEngine.Params()
        val direct = FilmEngine(look, params, hsm, dims, false, cct, preserveHighlightHeadroom = false)
        val tabled = FilmEngine(
            look, params, hsm, dims, false, cct,
            preserveHighlightHeadroom = false, inverseTable = invTable,
        )
        val outDirect = FloatArray(n * 3)
        val outTabled = FloatArray(n * 3)
        direct.render(pp.copyOf(), n, outDirect)
        tabled.render(pp.copyOf(), n, outTabled)

        var worst = 0f
        for (i in outDirect.indices) worst = maxOf(worst, abs(outDirect[i] - outTabled[i]))
        assertTrue("预计算逆表与逐像素迭代偏差 ${worst * 255f}/255 过大", worst * 255f <= 0.5f)
    }
}
