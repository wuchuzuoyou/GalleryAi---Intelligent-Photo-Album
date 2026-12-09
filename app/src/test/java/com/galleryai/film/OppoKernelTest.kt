package com.galleryai.film

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * OPPO 大师内核的数值回归：金标准由 AnyCam 的 torch 实现（`engines/oppo.py` 原函数）
 * 在合成输入上生成，见 `scripts/oppo_golden.py`。
 *
 * 覆盖三块高风险数学：ProProc 编码、LMT 三线性查表、HDRTransform 的系数与应用。
 */
class OppoKernelTest {

    private class Npy(val data: FloatArray, val shape: IntArray)

    /** 与 `scripts/oppo_golden.py` 导出的 shape 对齐（unit test 里 android 的 JSONObject 是空壳）。 */
    private val SHAPES = mapOf(
        "hlg" to intArrayOf(24, 32, 3),
        "tonecurve" to intArrayOf(1024),
        "hdrt_out" to intArrayOf(24, 32, 3),
        "lut" to intArrayOf(1, 3, 8, 8, 8),
        "pts" to intArrayOf(5, 3),
        "tri" to intArrayOf(5, 3),
        "trig_x" to intArrayOf(2),
        "trig_y" to intArrayOf(4),
        "trig_w" to intArrayOf(4, 6),
        "builtin" to intArrayOf(65536),
        "lin" to intArrayOf(2, 3),
        "enc" to intArrayOf(2, 3),
    )

    private fun load(name: String): Npy {
        val f = File("src/test/resources/oppo/$name.f32")
        require(f.isFile) { "缺少金标准：${f.absolutePath}" }
        val raw = f.readBytes()
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val data = FloatArray(raw.size / 4)
        buf.asFloatBuffer().get(data)
        return Npy(data, SHAPES[name] ?: intArrayOf(data.size))
    }

    private fun assertClose(expected: FloatArray, actual: FloatArray, tol: Float, label: String) {
        assertEquals("$label 长度", expected.size, actual.size)
        var max = 0f
        var at = -1
        for (i in expected.indices) {
            val d = kotlin.math.abs(expected[i] - actual[i])
            if (d > max) {
                max = d
                at = i
            }
        }
        assert(max <= tol) { "$label 最大差 $max @$at（期望 ${expected[at]}，实际 ${actual[at]}）" }
    }

    @Test
    fun encodeMainMatchesReference() {
        val builtin = load("builtin")
        val lin = load("lin")
        val enc = load("enc")
        val out = OppoKernel.encodeMain(lin.data, lin.data.size / 3, builtin.data, 0.9f, luxBlend = false)
        assertClose(enc.data, out, 2e-6f, "ProProc encode")
    }

    @Test
    fun trilinearMatchesReference() {
        val lut = load("lut")
        val pts = load("pts")
        val tri = load("tri")
        val n = lut.shape.last()
        val out = OppoKernel.trilinear(lut.data, n, pts.data, pts.data.size / 3, FloatArray(pts.data.size))
        assertClose(tri.data, out, 2e-6f, "trilinear")
    }

    @Test
    fun triggerWeightsMatchReference() {
        val tx = load("trig_x").data
        val ty = load("trig_y").data
        val w = load("trig_w")
        val cases = floatArrayOf(100f, 300f, 500f, 220f)
        val ratios = floatArrayOf(3f, 6f, 10f, 4.5f)
        for (k in cases.indices) {
            val got = OppoKernel.triggerLmtWeights(cases[k], ratios[k], tx, ty)
            val exp = w.data.copyOfRange(k * 6, k * 6 + 6)
            assertClose(exp, got, 1e-6f, "trigger weights #$k")
            assertEquals("权重和", 1f, got.sum(), 1e-5f)
        }
    }

    @Test
    fun hdrtMatchesReference() {
        val hlg = load("hlg")
        val tc = load("tonecurve").data
        val expected = load("hdrt_out")
        val h = hlg.shape[0]
        val w = hlg.shape[1]
        val n = w * h
        val r = FloatArray(n)
        val g = FloatArray(n)
        val b = FloatArray(n)
        for (i in 0 until n) {
            r[i] = hlg.data[i * 3]
            g[i] = hlg.data[i * 3 + 1]
            b[i] = hlg.data[i * 3 + 2]
        }
        val (a, bb) = OppoKernel.hdrtCoefficients(r, g, b, w, h, tc)
        val out = FloatArray(n * 3)
        OppoKernel.applyHdrtRegion(r, g, b, w, h, 0, h, a, bb, w, h, out)
        assertClose(expected.data, out, 5e-5f, "HDRTransform")
    }
}
