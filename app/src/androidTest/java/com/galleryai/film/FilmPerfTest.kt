package com.galleryai.film

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galleryai.dcp.DcpParser
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 渲染吞吐真机基线（v4.15.0）。
 *
 * 为什么单独一条：UI 上测会被 JIT/首帧/Compose 重组混在一起，数字不可复现。
 * 这里直接驱动 [FilmSession]，同一张 DNG、同一 look，分别测：
 *  - fast=true （8 轮伪逆 + 多线程）
 *  - fast=false（16 轮伪逆 + 多线程）
 * 用 2048 长边（3.1MP）跑，按 px/s 线性外推到 4096（12.6MP）。
 *
 * 数据准备：`adb push IMG_20261011_081732.dng /sdcard/Android/data/com.galleryai/files/film_test/`
 */
@RunWith(AndroidJUnit4::class)
class FilmPerfTest {

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun dng() = File(File(ctx.getExternalFilesDir(null), "film_test"), "IMG_20261011_081732.dng")

    @Test
    fun throughputFastVsAccurate() {
        assumeTrue("未推送 DNG", dng().isFile)
        val profile = DcpParser.parse(
            ctx.assets.open("dcp/xiaomi14u_wide.dcp").use { it.readBytes() }, "14u_wide",
        )
        val look = FilmAssets.load(ctx, FilmEngines.FUJI_X100VI.looks.first { it.asset == "provia" })

        val session = FilmSession(dng().absolutePath, profile)
        try {
            val prep = session.prepare(2048)
            val n = prep.pixels
            val lines = mutableListOf<String>()
            lines += "prepare: ${prep.width}x${prep.height} ($n px) decode=${prep.decodeMs}ms cct=${prep.cct}"

            repeat(2) { pass ->
                val fast = pass == 0
                val warm = session.render(look, FilmEngineParams(fast = fast))
                val t0 = System.currentTimeMillis()
                val bmp = session.render(look, FilmEngineParams(fast = fast))
                val ms = System.currentTimeMillis() - t0
                val rate = n * 1000L / ms.coerceAtLeast(1)
                val est4096 = 12_582_912L * 1000L / rate.coerceAtLeast(1) / 1000L
                lines += "fast=$fast  ${ms}ms  ${rate} px/s  外推4096(12.6MP)≈${est4096}s  " +
                    "(warm ${warm.width}x${warm.height})"
                assertTrue("渲染无输出", bmp.width > 0)
            }
            val text = lines.joinToString("\n")
            println(text)
            File(File(ctx.getExternalFilesDir(null), "film_test"), "perf.txt").writeText(text + "\n")
        } finally {
            session.close()
        }
    }
}
