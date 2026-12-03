package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 边界简洁轴的软膝下限。
 *
 * 旧口径 `(1 − 边界/内部边缘均值).coerceIn(0,1)` 把"边界比内部还密"的所有情况
 * 压成 0;实测 24 张基准图里 7 张落在 0.000,而它们的边界/内部比从 1.013 到
 * 1.904 —— 差异在夹紧那一步就没了。软膝要的不是"别到 0",是"别丢排序"。
 */
class BoundaryFloorTest {

    private fun soft(v: Float) = CompositionRules().softFloor(v)

    @Test
    fun valuesAboveTheKneePassThroughUnchanged() {
        assertEquals(0.5f, soft(0.5f), 1e-6f)
        assertEquals(0.197f, soft(0.197f), 1e-6f)
        // 拐点本身连续:刚好在 0.12 时等于 0.12,而不是被压下去
        assertEquals(CompositionRules.BOUNDARY_FLOOR, soft(CompositionRules.BOUNDARY_FLOOR), 1e-6f)
    }

    @Test
    fun negativeRatiosStayOrderedInsteadOfCollapsingToZero() {
        // 对应实测的边界/内部比 1.013 / 1.466 / 1.904 → raw = −0.013 / −0.466 / −0.904
        val mild = soft(-0.013f)
        val mid = soft(-0.466f)
        val worst = soft(-0.904f)
        assertTrue("最差的一档必须低于轻微的一档", worst < mild)
        assertTrue("中等的一档必须介于两者之间", mid < mild && mid > worst)
        // 全部为正:这条轴不能变成"零值黑洞"
        assertTrue(worst > 0f && mid > 0f && mild > 0f)
        // 也不能超过拐点(否则负区反而比正区得分高)
        assertTrue(mild <= CompositionRules.BOUNDARY_FLOOR + 1e-6f)
    }

    @Test
    fun perfectEdgeBeatsTheKneeAndZeroStaysAboveTheWorstNegative() {
        assertEquals(1f, soft(1f), 1e-6f)
        // 边界完全不密(raw=0)仍应好于"边界比内部还密"(raw<0)
        assertTrue(soft(0f) > soft(-0.5f))
        // 越界输入不外溢
        assertEquals(1f, soft(1.7f), 1e-6f)
        assertTrue(soft(-5f) > 0f)
    }
}
