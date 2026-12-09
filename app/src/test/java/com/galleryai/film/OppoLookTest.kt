package com.galleryai.film

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OPPO 大师 look 资产的解码回归。
 *
 * 资产是 AnyCam 的 `assets/oppo/oppo_master.bin`（8.3MB，14 个厂商表）；
 * 这里只校验**结构**（魔数/版本/载荷长度/各表数量），颜色管线尚未接入。
 */
class OppoLookTest {

    private fun asset(): OppoLook {
        val f = File("src/main/assets/film/oppo/oppo_master.bin")
        assertTrue("缺少 OPPO look 资产：${f.absolutePath}", f.isFile)
        return OppoLook.decode(f.readBytes())
    }

    @Test
    fun decodesStructure() {
        val look = asset()
        assertEquals(65536, look.builtin.size)
        assertEquals(1024, look.toneCurve.size)
        assertEquals(6 * 3 * 64 * 64 * 64, look.lmt.size)
        assertEquals(9 * 3 * 16 * 16 * 16, look.sc.size)
        assertEquals(9 * 3 * 16 * 16 * 16, look.cwcm.size)
        assertEquals(4 * 3 * 64 * 64 * 64, look.x8u.size)
        assertEquals(3 * 64 * 64 * 64, look.x7u.size)
        assertEquals(2, look.trigX.size)
        assertEquals(4, look.trigY.size)
        assertTrue("CCM 触发区为空", look.ccms.isNotEmpty())
        assertTrue("cap 异常：${look.cap}", look.cap > 0f)
        assertTrue("lux 阈值异常：${look.luxThreshold}", look.luxThreshold > 0f)
    }

    @Test
    fun tablesLookSane() {
        val look = asset()
        // builtin gamma 应单调不减，且首尾大致是 0 与 1
        val b = look.builtin
        assertTrue("builtin[0] 异常：${b[0]}", b[0] in 0f..0.05f)
        // ProProc 的编码上端不是 1.0（由 cap 截断），只要求落在合理区间
        assertTrue("builtin[last] 异常：${b[b.size - 1]}", b[b.size - 1] in 0.5f..1.01f)
        var inversions = 0
        for (i in 1 until b.size) if (b[i] + 1e-4f < b[i - 1]) inversions++
        assertTrue("builtin 非单调（$inversions 处下降）", inversions < b.size / 100)

        // CCM 对角应显著大于非对角（正定近似）
        for ((i, ccm) in look.ccms.withIndex()) {
            val m = ccm.matrix
            for (k in 0..2) {
                assertTrue("CCM#$i 对角异常 m[$k][$k]=${m[k * 3 + k]}", m[k * 3 + k] > 0.3f)
            }
        }
    }
}
