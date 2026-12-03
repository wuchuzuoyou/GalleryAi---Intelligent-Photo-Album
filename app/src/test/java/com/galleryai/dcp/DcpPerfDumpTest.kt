package com.galleryai.dcp

import org.junit.Assert.assertTrue
import org.junit.Test
import com.galleryai.composition.engine.lut.Lut3D
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * 桌面 JVM 诊断：DCP 渲染吞吐 + 观感对比图导出。
 *
 * **不是性能验收**。桌面 CPU 与手机的差距没法用这个数字直接换算，它只解决两件事：
 *  1. 给出「每百万像素多少毫秒」的相对量级，配合手机约为桌面 1/2~1/3 的经验折扣，
 *     判断预览（长边 2048 ≈ 2.8MP）的滑杆跟手度是否可能达标；
 *  2. 在没有真机的时候，把「原图 / 三支 profile」拼成一张图，人眼先过一遍观感
 *     （肤色、天空、绿植有没有被改坏），不必等设备。
 *
 * 输出：`app/build/dcp-check/`（build 目录，不进版本库）。
 * 真机数字仍以 `Dcp` tag 的 `render ... in Xms` 日志为准。
 */
class DcpPerfDumpTest {

    private val benchDir = listOf(
        File("../04-参考资料/benchmark_set"),
        File("<repo>/04-参考资料/benchmark_set"),
    ).firstOrNull { it.isDirectory }

    private fun assetFile(name: String): File {
        val candidates = listOf(
            File("src/main/assets/dcp/$name"),
            File("app/src/main/assets/dcp/$name"),
        )
        return candidates.firstOrNull { it.exists() } ?: error("找不到 $name")
    }

    private fun profiles(): List<DcpProfile> = listOf(
        "xiaomi14u_ultrawide.dcp" to DcpLens.ULTRAWIDE,
        "xiaomi14u_wide.dcp" to DcpLens.WIDE,
        "xiaomi14u_tele.dcp" to DcpLens.TELE,
        "xiaomi14u_supertele.dcp" to DcpLens.SUPER_TELE,
    ).map { (file, _) -> DcpParser.parse(assetFile(file).readBytes(), file) }

    private fun loadScaled(file: File, longSide: Int): BufferedImage {
        val src = ImageIO.read(file)
        val scale = longSide.toDouble() / maxOf(src.width, src.height)
        val w = (src.width * scale).toInt()
        val h = (src.height * scale).toInt()
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(src, 0, 0, w, h, null)
        g.dispose()
        return out
    }

    private fun toPixels(img: BufferedImage): IntArray =
        img.getRGB(0, 0, img.width, img.height, null, 0, img.width)

    private fun render(pixels: IntArray, w: Int, h: Int, p: DcpProfile): IntArray {
        val copy = pixels.copyOf()
        DcpRenderer.renderPixels(copy, w, h, p, 1f, false, 1f)
        return copy
    }

    @Test
    fun desktopThroughputAndVisualDump() {
        val dir = benchDir ?: run {
            println("[DcpPerf] 跳过：找不到 benchmark_set")
            return
        }
        val profiles = profiles()
        val outDir = File("build/dcp-check").apply { mkdirs() }

        val report = StringBuilder()
        for (name in listOf("img_03.jpg", "img_12.jpg")) {
            val file = File(dir, name)
            if (!file.exists()) continue
            val scaled = loadScaled(file, 2048)
            val w = scaled.width
            val h = scaled.height
            val mp = w * h / 1e6
            val src = toPixels(scaled)

            // 预热 1 次（JIT + 编码表初始化），再测 5 次取中位数
            render(src, w, h, profiles[1])
            val rows = profiles.map { p ->
                val samples = (1..5).map { _ ->
                    val t0 = System.nanoTime()
                    render(src, w, h, p)
                    (System.nanoTime() - t0) / 1e6
                }.sorted()
                val med = samples[samples.size / 2]
                Triple(p.lens, med, samples.first())
            }
            report.appendLine(
                "[DcpPerf] $name  ${w}x$h (%.2f MP)".format(mp)
            )
            for ((lens, med, min) in rows) {
                report.appendLine(
                    "[DcpPerf]   %-10s 中位 %6.1f ms  最快 %6.1f ms  %.2f MP/s"
                        .format(lens, med, min, mp / (med / 1000.0))
                )
            }

            // 观感对比：原图 / 超广 / 主摄 / 长焦 四格
            val cell = 900
            val cw = cell
            val ch = (cell * h.toDouble() / w).toInt()
            val sheet = BufferedImage(cw * 2, ch * 2, BufferedImage.TYPE_INT_RGB)
            val g = sheet.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val panels = listOf<Pair<String, IntArray>>(
                "ORIGINAL" to src,
                "ULTRA WIDE" to render(src, w, h, profiles[0]),
                "WIDE" to render(src, w, h, profiles[1]),
                "TELE" to render(src, w, h, profiles[2]),
            )
            panels.forEachIndexed { i, (label, px) ->
                val bi = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
                bi.setRGB(0, 0, w, h, px, 0, w)
                val x = (i % 2) * cw
                val y = (i / 2) * ch
                g.drawImage(bi, x, y, cw, ch, null)
                g.color = Color(0f, 0f, 0f, 0.55f)
                g.fillRect(x, y, 190, 30)
                g.color = Color.WHITE
                g.font = java.awt.Font("SansSerif", java.awt.Font.BOLD, 17)
                g.drawString(label, x + 10, y + 22)
            }
            g.dispose()
            val out = File(outDir, name.replace(".jpg", "_dcp_compare.jpg"))
            ImageIO.write(sheet, "jpg", out)
            report.appendLine("[DcpPerf]   dump → ${out.absolutePath}")
        }
        println(report)

        // 只做观感断言：主摄该让画面更有"份量"（饱和度上升），不能整图偏移
        val scaled = loadScaled(File(dir, "img_03.jpg"), 1024)
        val src = toPixels(scaled)
        val wide = render(src, scaled.width, scaled.height, profiles[1])
        val meanSatBefore = meanSaturation(src)
        val meanSatAfter = meanSaturation(wide)
        println("[DcpPerf] img_03 平均饱和度 %.4f → %.4f（主摄 profile）".format(meanSatBefore, meanSatAfter))
        assertTrue("主摄 profile 应提升平均饱和度，实际 $meanSatBefore → $meanSatAfter",
            meanSatAfter > meanSatBefore)
    }

    private fun meanSaturation(px: IntArray): Double {
        var sum = 0.0
        var n = 0
        for (p in px) {
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val mx = maxOf(r, g, b)
            val mn = minOf(r, g, b)
            if (mx > 12) { sum += (mx - mn).toDouble() / mx; n++ }
        }
        return if (n == 0) 0.0 else sum / n
    }

    /**
     * 参照物：LUT 面板的预览成本。
     *
     * 为什么要比：DCP 预览的绝对毫秒数在桌面上没有意义，但「比已经上线、用户接受
     * 的 LUT 面板更贵还是更便宜」是个能直接下判断的问题。LUT 预览配置是
     * `previewResolution() = coerceIn(1440, 4096)`（ViewerLutViewModel:216）+
     * **单线程** `LutApply.applyArgbInPlace`；DCP 预览是 2048 长边 + 6 线程。
     *
     * 这里不能用 `LutApply.applyArgbInPlace` 本身——它签名里有 android.graphics.Bitmap，
     * JVM 单测加载不到。故按它的循环逐行复刻（同样的 3D 采样 + t 混合 + 写回），
     * 只用于计时，正确性口径以 LutApply 自己的单测为准。
     */
    @Test
    fun desktopLutCostForComparison() {
        val dir = benchDir ?: return
        val file = File(dir, "img_03.jpg")
        if (!file.exists()) return
        val scaled = loadScaled(file, 2048)
        val w = scaled.width
        val h = scaled.height
        val mp = w * h / 1e6
        val src = toPixels(scaled)

        // 33³ 表（成本与真实 LUT 相同：都是 8 点三线性；数值本身无关，只计时）
        val lut = Lut3D(33, FloatArray(33 * 33 * 33 * 3) { i -> ((i / 3) % 33) / 32f })

        val samples = (1..5).map { _ ->
            val px = src.copyOf()
            val t0 = System.nanoTime()
            applyLutSingleThread(px, lut, 1f)
            (System.nanoTime() - t0) / 1e6
        }.sorted()
        val med = samples[samples.size / 2]
        // 手机屏幕长边 3200（1440p）时的 LUT 预览规模；单线程不随核数变
        val lutPreviewMp = 3200.0 * 1440.0 / 1e6
        println(
            "[DcpPerf] LUT 单线程 %.2f MP 中位 %.1f ms → 若按 1440p(%.2f MP) 预览约 %.0f ms"
                .format(mp, med, lutPreviewMp, med * lutPreviewMp / mp)
        )
    }

    /** 复刻 LutApply.applyArgbInPlace 的循环（仅计时用）。 */
    private fun applyLutSingleThread(pixels: IntArray, lut: Lut3D, t: Float) {
        val src = FloatArray(3)
        val dst = FloatArray(3)
        for (i in pixels.indices) {
            val p = pixels[i]
            val a = p ushr 24
            if (a == 0) continue
            val r = ((p shr 16) and 0xFF) * INV255
            val g = ((p shr 8) and 0xFF) * INV255
            val b = (p and 0xFF) * INV255
            src[0] = r; src[1] = g; src[2] = b
            lut.sample(src, dst)
            val nr = r + (dst[0] - r) * t
            val ng = g + (dst[1] - g) * t
            val nb = b + (dst[2] - b) * t
            pixels[i] = (a shl 24) or (to255(nr) shl 16) or (to255(ng) shl 8) or to255(nb)
        }
    }

    private fun to255(v: Float): Int {
        val x = (v * 255f + 0.5f).toInt()
        return if (x < 0) 0 else if (x > 255) 255 else x
    }

    private companion object {
        const val INV255 = 1f / 255f
    }
}
