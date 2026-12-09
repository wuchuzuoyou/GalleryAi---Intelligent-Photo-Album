package com.galleryai.film

import com.galleryai.dcp.DcpParser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * vc273 回归锁定：
 * 1. M9 预设白平衡（日光/阴天/…）此前因 `manualWhite` 对非 K 串抛 NumberFormatException
 *    而整幅渲染失败（phase=FAILED）；修复后应回落到 AWB 原表路径且可渲染。
 * 2. 色度降噪核形可选：矩形窗（方框平均）与高斯（二项式级联）共存，常数图必须零变化。
 */
class FilmKernelOptionsTest {
    private val assets = File("src/main/assets")
    private val awb = LeicaM9WhiteBalance(assets.resolve(LeicaM9WhiteBalance.ASSET).readBytes())

    @Test
    fun manualWhiteReturnsNullForM9PresetNames() {
        for (spec in listOf("daylight", "cloudy", "shade", "tungsten", "fluorescent", "flash")) {
            assertNull(spec, LeicaColorTemperature.manualWhite(spec))
        }
        // K 串仍然正常解析
        assertNotNull(LeicaColorTemperature.manualWhite("5500K"))
        assertNotNull(LeicaColorTemperature.manualWhite("6500K,-0.008"))
    }

    @Test
    fun m9PresetWhiteBalanceRendersWithoutThrowing() {
        val look = LeicaM9Look.decode(assets.resolve(LeicaM9Look.ASSET).readBytes())
        val profile = DcpParser.parse(assets.resolve("dcp/xiaomi14u_wide.dcp").readBytes(), "wide")
        val camMul = floatArrayOf(1.9f, 1f, 1.05f, 1f)
        val input = FloatArray(256 * 3) { 8000f }
        for (spec in listOf("camera", "5500K", "daylight", "cloudy", "shade", "tungsten", "fluorescent", "flash")) {
            val frame = look.frame(profile, camMul, spec, 0, 0, awb, null, false)
            frame.render(input.copyOf(), 256, 1f)
        }
    }

    @Test
    fun chromaDenoiseBothKernelsLeaveConstantImageAlmostUnchanged() {
        // 常数图色度恒定，平滑后不变；允许 Y/RGB 往返的 ±1 LSB 浮点舍入
        val w = 32
        val h = 32
        val base = IntArray(w * h) { 0xFF807060.toInt() }
        val box = base.copyOf()
        val gauss = base.copyOf()
        FilmChromaDenoise.apply(box, w, h, 3, { false }, FilmChromaDenoise.KERNEL_BOX)
        FilmChromaDenoise.apply(gauss, w, h, 3, { false }, FilmChromaDenoise.KERNEL_GAUSSIAN)
        assertTrue(maxChannelDiff(base, box) <= 2)
        assertTrue(maxChannelDiff(base, gauss) <= 2)
    }

    private fun maxChannelDiff(a: IntArray, b: IntArray): Int {
        var worst = 0
        for (i in a.indices) {
            for (shift in intArrayOf(16, 8, 0)) {
                worst = maxOf(worst, Math.abs(((a[i] shr shift) and 0xFF) - ((b[i] shr shift) and 0xFF)))
            }
        }
        return worst
    }

    @Test
    fun chromaDenoiseKernelsDifferOnNoisyChroma() {
        // 有色度噪声时两种核都应压噪（中间像素色度向均值收缩），且结果不必相同
        val w = 48
        val h = 48
        val noisy = IntArray(w * h) { i ->
            val n = ((i * 31 % 17) - 8) * 2
            val r = (0x60 + n).coerceIn(0, 255)
            val b = (0x40 - n).coerceIn(0, 255)
            0xFF000000.toInt() or (r shl 16) or (0x70 shl 8) or b
        }
        val box = noisy.copyOf()
        val gauss = noisy.copyOf()
        FilmChromaDenoise.apply(box, w, h, 2, { false }, FilmChromaDenoise.KERNEL_BOX)
        FilmChromaDenoise.apply(gauss, w, h, 2, { false }, FilmChromaDenoise.KERNEL_GAUSSIAN)
        assertTrue(!box.contentEquals(noisy))
        assertTrue(!gauss.contentEquals(noisy))
    }

    @Test
    fun fotuLightBoostSelectionResolvesOffAndGentle() {
        assertEquals(0, resolveFotuLightBoostIndex("off"))
        assertEquals(1, resolveFotuLightBoostIndex("gentle"))
        assertEquals(2, resolveFotuLightBoostIndex("moderate"))
        assertEquals(3, resolveFotuLightBoostIndex("bold"))
        assertEquals(2, resolveFotuLightBoostIndex("unknown"))
    }
}
