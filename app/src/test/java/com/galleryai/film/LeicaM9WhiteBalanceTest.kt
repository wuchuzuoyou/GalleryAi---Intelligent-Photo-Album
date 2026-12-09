package com.galleryai.film

import com.galleryai.dcp.DcpParser
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class LeicaM9WhiteBalanceTest {
    private val assets = File("src/main/assets")
    private val awb = LeicaM9WhiteBalance(assets.resolve(LeicaM9WhiteBalance.ASSET).readBytes())

    @Test
    fun matchesAnyCamBf547AcrossMeteringAndBlockRejection() {
        // Expected points from AnyCam's Awb.run on the same floating-point block means.
        val bv = listOf(-512, 256, 1000, 1500, 2600)
        val expected = listOf(
            listOf(66 to 156, 66 to 156, 64 to 157, 64 to 157, 180 to 223),
            listOf(150 to 125, 150 to 125, 150 to 125, 150 to 125, 180 to 170),
            listOf(196 to 127, 196 to 127, 206 to 125, 193 to 126, 244 to 175),
            List(5) { 276 to 236 },
        )
        for ((mode, points) in expected.withIndex()) {
            val blocks = DoubleArray(600 * 3)
            for (i in 0 until 600) {
                if (mode == 3 || (mode == 2 && i >= 7)) continue
                val green = if (mode == 2) 30 + i * 127 % 200 else 600 + i * 127 % 4000
                val cast = mode == 1 && i % 5 < 2
                blocks[i * 3] = green * if (cast) 2.3 else (2700 + i * 51 % 2300) / 4096.0
                blocks[i * 3 + 1] = green.toDouble()
                blocks[i * 3 + 2] = green * if (cast) 0.15 else (1700 + i * 179 % 2400) / 4096.0
            }
            for ((level, point) in bv.zip(points)) {
                assertEquals("mode=$mode BV=$level", LeicaM9WhiteBalance.Point(point.first, point.second),
                    awb.select(blocks, level))
            }
        }
    }

    @Test
    fun matchesAnyCamSinglePassFixedSceneWhiteOnSameLinearSamples() {
        val look = LeicaM9Look.decode(assets.resolve(LeicaM9Look.ASSET).readBytes())
        val profile = DcpParser.parse(assets.resolve("dcp/xiaomi14u_wide.dcp").readBytes(), "wide")
        val camMul = floatArrayOf(1.9f, 1.0f, 1.5f)
        val expectSceneWhite = floatArrayOf(1.085304f, 1.0f, 1.178484f)
        val lightLevels = listOf(800, 1500, 2300)
        val expected = listOf(
            LeicaM9WhiteBalance.Point(158, 290),
            LeicaM9WhiteBalance.Point(210, 353),
            LeicaM9WhiteBalance.Point(180, 270),
        )
        for ((variant, expectedPoint) in expected.withIndex()) {
            val samples = ShortArray(19 * 29 * 2 * 4 * 4 * 3)
            var index = 0
            for (block in 0 until 19 * 29) {
                for (blue in 0..1) for (row in 0..3) for (col in 0..3) {
                    val green = 1500 + Math.floorMod(block * 357 + row * 29 + (col - blue) * 37, 14200)
                    samples[index++] = (green * (87 + (block * 11 + variant * 31) % 95) / 100).toShort()
                    samples[index++] = green.toShort()
                    samples[index++] = (green * (61 + (block * 13 + variant * 17) % 115) / 100).toShort()
                }
            }
            val balance = look.solveAuto(profile, camMul, awb, samples, 0.75f + variant * 0.25f, lightLevels[variant]) { false }
            assertEquals("variant=$variant", expectedPoint, balance.point)
            assertArrayEquals("variant=$variant", expectSceneWhite, balance.white, 2e-4f)
        }
    }
}
