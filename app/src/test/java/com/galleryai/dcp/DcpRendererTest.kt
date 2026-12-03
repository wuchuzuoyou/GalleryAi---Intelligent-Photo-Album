package com.galleryai.dcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * DCP 解析与渲染口径单测。
 *
 * 对拍母本：`tools/dcp/dcp_reference.py`（Python 参考实现），夹具由
 * `tools/dcp/gen_fixtures.py` 生成到 `src/test/resources/dcp_fixture.tsv`。
 * 容差 ±2/255：渲染器用 float + 4096 段编码表，Python 用 float64，差异落在量化级内。
 *
 * 关键断言（任何一条挂掉都说明口径漂了，不允许调容差蒙过去）：
 *  1. 解析出的 dims/表长/无曲线 与文件一致；
 *  2. 705 组颜色在 3 组参数下与参考实现逐像素一致；
 *  3. 中性色不被染色（profile 只该动色相/饱和，不该动白点）；
 *  4. strength=0 逐像素位级等于输入。
 */
class DcpRendererTest {

    private fun assetFile(name: String): File {
        // Gradle 单测工作目录 = app 模块根
        val candidates = listOf(
            File("src/main/assets/dcp/$name"),
            File("app/src/main/assets/dcp/$name"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("找不到测试资源 $name，cwd=${File(".").absolutePath}")
    }

    private fun loadWide(): DcpProfile =
        DcpParser.parse(assetFile("xiaomi14u_wide.dcp").readBytes(), "test_wide")

    @Test
    fun parsesHueSatAndLookTable() {
        val p = loadWide()
        assertTrue("profile 名应来自文件", p.name.contains("Adobe Standard"))
        assertTrue("相机型号应可读", p.cameraModel.contains("Xiaomi 14 Ultra"))
        assertEquals(DcpLens.WIDE, p.lens)

        assertEquals(listOf(90, 30, 1), p.hueSatDims.toList())
        assertEquals(90 * 30 * 1 * 3, p.hueSat1!!.size)
        assertEquals(90 * 30 * 1 * 3, p.hueSat2!!.size)
        assertEquals(listOf(36, 8, 16), p.lookDims.toList())
        assertEquals(36 * 8 * 16 * 3, p.lookTable!!.size)

        // 这批"Adobe Standard"是外观型 profile：饱和度倍率 >1，色相偏移只有几度
        var maxSat = 0f
        var maxHue = 0f
        for (i in p.hueSat2!!.indices step 3) {
            maxSat = maxOf(maxSat, p.hueSat2!![i + 1])
            maxHue = maxOf(maxHue, abs(p.hueSat2!![i]))
        }
        assertTrue("饱和度倍率应 >1（14U 主摄实测 1.3~1.6），实际 $maxSat", maxSat > 1.2f)
        assertTrue("色相偏移应是小角度，实际 $maxHue", maxHue < 10f)
    }

    @Test
    fun matchesPythonReferenceOnAllFixtureCases() {
        val p = loadWide()
        val lines = File("src/test/resources/dcp_fixture.tsv").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
        assertTrue("夹具为空", lines.size > 500)

        // 按 (strength, illum) 分组，一组一次渲染
        val groups = lines.groupBy { line ->
            val c = line.split("\t")
            c[0] to c[1]
        }
        var worst = 0
        var worstCase = ""
        for ((key, cases) in groups) {
            val strength = key.first.toFloat()
            val illum = key.second.toFloat()
            val pixels = IntArray(cases.size)
            for ((i, line) in cases.withIndex()) {
                val c = line.split("\t")
                pixels[i] = (0xFF shl 24) or
                    (c[2].toInt() shl 16) or (c[3].toInt() shl 8) or c[4].toInt()
            }
            DcpRenderer.renderPixels(pixels, cases.size, 1, p, strength, false, illum)
            for ((i, line) in cases.withIndex()) {
                val c = line.split("\t")
                val r = (pixels[i] shr 16) and 0xFF
                val g = (pixels[i] shr 8) and 0xFF
                val b = pixels[i] and 0xFF
                val d = maxOf(abs(r - c[5].toInt()), abs(g - c[6].toInt()), abs(b - c[7].toInt()))
                if (d > worst) {
                    worst = d
                    worstCase = "s=$strength i=$illum in=${c[2]},${c[3]},${c[4]} " +
                        "exp=${c[5]},${c[6]},${c[7]} got=$r,$g,$b"
                }
            }
        }
        assertTrue("与 Python 参考实现偏差 $worst/255 > 2：$worstCase", worst <= 2)
    }

    @Test
    fun neutralStaysNeutral() {
        val p = loadWide()
        // 白/中灰/暗灰：外观层只该改色相与饱和，不该引入色偏
        val values = intArrayOf(255, 230, 180, 128, 80, 40, 12)
        val pixels = IntArray(values.size) { i ->
            val v = values[i]
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        DcpRenderer.renderPixels(pixels, values.size, 1, p, 1f, false, 1f)
        for ((i, v) in values.withIndex()) {
            val r = (pixels[i] shr 16) and 0xFF
            val g = (pixels[i] shr 8) and 0xFF
            val b = pixels[i] and 0xFF
            val spread = maxOf(r, g, b) - minOf(r, g, b)
            assertTrue("中性灰 $v 被染色：$r,$g,$b", spread <= 3)
        }
    }

    @Test
    fun zeroStrengthIsBitIdentical() {
        val p = loadWide()
        val pixels = IntArray(64) { i ->
            (0xFF shl 24) or ((i * 4 and 0xFF) shl 16) or ((255 - i * 3 and 0xFF) shl 8) or (i * 2 and 0xFF)
        }
        val copy = pixels.copyOf()
        DcpRenderer.renderPixels(pixels, 64, 1, p, 0f, false, 1f)
        assertTrue("strength=0 必须不改任何像素", pixels.contentEquals(copy))
    }

    /**
     * 拖动滑杆时旧帧必须能被叫停（v4.11.1）。
     *
     * 这条单测不关心速度，只钉住语义：取消谓词一旦为真，renderPixels 必须抛
     * CancellationException 而不是返回半成品——否则 ViewModel 会把一帧只渲染了
     * 上半截的图当成结果贴出来（表现为照片上半截调色、下半截原色）。
     */
    @Test
    fun cancellationAbortsWithoutReturningPartialImage() {
        val p = loadWide()
        val n = 256
        val pixels = IntArray(n * n) { i ->
            (0xFF shl 24) or ((i and 0xFF) shl 16) or (((i shr 3) and 0xFF) shl 8) or ((i shr 6) and 0xFF)
        }
        var checks = 0
        val thrown = runCatching {
            DcpRenderer.renderPixels(pixels, n, n, p, 1f, false, 1f) {
                checks++
                checks > 2
            }
        }.exceptionOrNull()
        assertTrue(
            "取消后应抛 CancellationException，实际 ${thrown?.javaClass?.simpleName}",
            thrown is java.util.concurrent.CancellationException,
        )
    }
}
