package com.galleryai.film

import com.galleryai.dcp.DcpParser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * ARRI SDR 链路与 AnyCam(PC) 的逐点对拍。
 *
 * 夹具由 `tools/arri/gen_fixtures.py` 生成：真实 14U 广角 DNG 的 160 个采样点 + 54 个
 * 合成网格点，各走 5 个 Look，覆盖黑白/商业/电影/色调/复古五类。
 */
class ArriEngineTest {
    private val assets = File("src/main/assets")
    private val lookDir = File(assets, "film/arri")

    private fun lut(code: String): ArriLut = ArriLut.decode(File(lookDir, "look_$code.bin").readBytes())

    @Test
    fun matchesAnyCamArriSdrAcrossLooks() {
        val fixture = javaClass.getResourceAsStream("/film/arri_sdr.tsv") ?: error("missing arri fixture")
        var camMul = FloatArray(3)
        var k = 1f
        var profile: com.galleryai.dcp.DcpProfile? = null
        val display = ArriLut.decode(File(lookDir, "display_sdr.bin").readBytes())
        val engines = HashMap<String, ArriEngine>()
        val input = FloatArray(3)
        val output = FloatArray(3)
        var samples = 0
        var worst = 0f
        var worstLine = ""

        fixture.bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.startsWith("# camMul=")) {
                    val v = line.removePrefix("# camMul=").split(',').map { it.trim().toFloat() }
                    camMul = FloatArray(3) { v[it] }
                    profile = DcpParser.parse(File(assets, "dcp/xiaomi14u_wide.dcp").readBytes(), "wide")
                    continue
                }
                if (line.startsWith("# k=")) {
                    k = line.removePrefix("# k=").trim().toFloat()
                    continue
                }
                if (line.startsWith("look") || line.isBlank()) continue
                val f = line.split('\t')
                val code = f[0]
                val engine = engines.getOrPut(code) {
                    ArriEngine.create(
                        source = checkNotNull(profile),
                        camMul = camMul,
                        look = if (code == "standard") null else lut(code),
                        display = display,
                        exposure = k,
                    )
                }
                for (c in 0..2) input[c] = f[1 + c].toFloat()
                engine.render(input, 1, output)
                for (c in 0..2) {
                    val expected = f[4 + c].toFloat()
                    val delta = kotlin.math.abs(expected - output[c])
                    if (delta > worst) {
                        worst = delta
                        worstLine = "$code in=${f[1]},${f[2]},${f[3]} ch=$c exp=$expected got=${output[c]}"
                    }
                    assertEquals("$code $line", expected, output[c], 3e-3f)
                }
                samples++
            }
        }
        assertEquals(6 * 214, samples)
        println("ARRI SDR samples=$samples maxError=$worst worst=$worstLine")
    }
}
