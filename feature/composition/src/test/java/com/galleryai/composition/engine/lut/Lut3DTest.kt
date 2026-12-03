package com.galleryai.composition.engine.lut

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import kotlin.math.abs

/**
 * LUT 数学的正确性。
 *
 * 最关键的是 [parityWithPythonReference]：LUT 数学在两处实现（Python 参考实现是
 * 验收仲裁者，Kotlin 是实际出片的那个）。轴序或插值任一处写错，表现都只是"颜色
 * 不对"，不会报错——所以必须用固定夹具逐值对拍，而不是靠肉眼。
 */
class Lut3DTest {

    // ------------------------------------------------------------ 解析

    @Test
    fun parseCubeReadsSizeAndValues() {
        val text = """
            # comment
            TITLE "test"
            LUT_3D_SIZE 2
            DOMAIN_MIN 0 0 0
            DOMAIN_MAX 1 1 1
            
            0.0 0.0 0.0
            1.0 0.0 0.0
            0.0 1.0 0.0
            1.0 1.0 0.0
            0.0 0.0 1.0
            1.0 0.0 1.0
            0.0 1.0 1.0
            1.0 1.0 1.0
        """.trimIndent()
        val lut = Lut3D.parseCube(text)
        assertNotNull(lut)
        assertEquals(2, lut!!.size)
        // 红最快：第 1 条 = (1,0,0)，第 4 条 = (0,0,1) 之前的最后一条
        assertEquals(1f, lut.data[3], 0f)      // 第 1 个格点的 R
        assertEquals(1f, lut.data[12 + 2], 0f) // 第 5 个格点 (0,0,1) 的 B
    }

    @Test
    fun parseCubeRejectsOneDimensionalAndTruncated() {
        assertNull(Lut3D.parseCube("LUT_1D_SIZE 32\n0.1 0.1 0.1"))
        assertNull(Lut3D.parseCube("LUT_3D_SIZE 2\n0.0 0.0 0.0"))
    }

    @Test
    fun identityLutIsExactlyIdentity() {
        val lut = Lut3D.identity(33)
        val out = FloatArray(3)
        for (v in listOf(0f, 0.13f, 0.5f, 0.777f, 1f)) {
            lut.sample(v, v, v, out)
            for (c in 0..2) assertEquals(v, out[c], 1e-6f)
        }
        // 恒等 LUT 下任意彩色值也不变
        lut.sample(0.9f, 0.2f, 0.4f, out)
        assertEquals(0.9f, out[0], 1e-5f)
        assertEquals(0.2f, out[1], 1e-5f)
        assertEquals(0.4f, out[2], 1e-5f)
    }

    @Test
    fun latticePointsAreExactAndCornersMatch() {
        // 在格点上采样必须等于格点本身（插值权重为 0），这能钉住轴序
        val lut = Lut3D.identity(33)
        val out = FloatArray(3)
        val n1 = 32f
        for (r in 0..32 step 7) for (g in 0..32 step 5) for (b in 0..32 step 3) {
            lut.sample(r / n1, g / n1, b / n1, out)
            assertEquals(r / n1, out[0], 1e-5f)
            assertEquals(g / n1, out[1], 1e-5f)
            assertEquals(b / n1, out[2], 1e-5f)
        }
    }

    @Test
    fun channelIndependenceIsPreserved() {
        // 构造一个只在 R 上做倍增的 LUT：采样后 G/B 必须逐位不变，
        // 若轴序写反，G/B 会跟着 R 变化——这是一条能抓出轴序错误的判据。
        val n = 5
        val data = FloatArray(n * n * n * 3)
        var i = 0
        for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) {
            data[i++] = (r.toFloat() / (n - 1)) * 0.5f   // R 减半
            data[i++] = g.toFloat() / (n - 1)
            data[i++] = b.toFloat() / (n - 1)
        }
        val lut = Lut3D(n, data)
        val out = FloatArray(3)
        lut.sample(1f, 1f, 1f, out)
        assertEquals(0.5f, out[0], 1e-6f)
        assertEquals(1f, out[1], 1e-6f)
        assertEquals(1f, out[2], 1e-6f)
        lut.sample(0.3f, 0.7f, 0.9f, out)
        assertEquals(0.7f, out[1], 1e-5f)
        assertEquals(0.9f, out[2], 1e-5f)
    }

    @Test
    fun outOfRangeInputIsClamped() {
        val lut = Lut3D.identity(33)
        val out = FloatArray(3)
        lut.sample(-3f, 2f, 0.5f, out)
        assertEquals(0f, out[0], 0f)
        assertEquals(1f, out[1], 0f)
    }

    // ------------------------------------------------------------ 跨语言对拍

    @Test
    fun parityWithPythonReference() {
        val stream = javaClass.classLoader!!.getResourceAsStream("lut_parity.json")
        assertNotNull("缺少夹具 lut_parity.json，请跑 tools/lut/gen_fixtures.py", stream)
        val root = JSONObject(stream!!.bufferedReader().readText())

        val probesArr = root.getJSONArray("probes")
        val probes = Array(probesArr.length()) { i ->
            val a = probesArr.getJSONArray(i)
            floatArrayOf(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat())
        }

        val cases = root.getJSONArray("cases")
        assertTrue("夹具用例为空", cases.length() > 0)

        var worst = 0f
        var worstCase = ""
        for (ci in 0 until cases.length()) {
            val c = cases.getJSONObject(ci)
            val size = c.getInt("size")
            val bytes = Base64.getDecoder().decode(c.getString("latticeB64"))
            assertEquals("格点字节数不符", size * size * size * 3, bytes.size)

            val data = FloatArray(bytes.size)
            for (i in bytes.indices) data[i] = (bytes[i].toInt() and 0xFF) / 255f
            val lut = Lut3D(size, data)

            val expected = c.getJSONArray("expected")
            assertEquals("探针数与期望值数不符", probes.size, expected.length())

            val out = FloatArray(3)
            for (i in probes.indices) {
                lut.sample(probes[i], out)
                val e = expected.getJSONArray(i)
                for (ch in 0..2) {
                    val d = abs(out[ch] - e.getDouble(ch).toFloat())
                    if (d > worst) { worst = d; worstCase = "${c.getString("id")}#$i[$ch]" }
                    assertTrue(
                        "与 Python 参考实现不一致：$worstCase 差 $d（探针 ${probes[i].toList()}）",
                        d <= 1e-5f,
                    )
                }
            }
        }
        // 夹具共 776 探针 × 2 用例 × 3 通道，全部落在 1e-5 以内
        assertTrue("最大偏差 $worst 超出预期", worst <= 1e-5f)
    }

    // ------------------------------------------------------------ 拼图还原

    @Test
    fun fromTileRoundTripsThroughLinearOrder() {
        val size = 33
        val argb = IntArray(size * size * size)
        var i = 0
        for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
            // 拼图的线性顺序 = ((b*N + g)*N + r)，与 .cube 行序一致
            argb[i++] = (0xFF shl 24) or ((r * 255 / (size - 1)) shl 16) or
                ((g * 255 / (size - 1)) shl 8) or (b * 255 / (size - 1))
        }
        val lut = Lut3D.fromTile(size, argb)
        val out = FloatArray(3)
        lut.sample(1f, 0.5f, 0f, out)
        assertEquals(1f, out[0], 2f / 255f)
        assertEquals(0.5f, out[1], 2f / 255f)
        assertEquals(0f, out[2], 2f / 255f)
    }
}
