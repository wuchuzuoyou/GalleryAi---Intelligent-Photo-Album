package com.galleryai.composition.engine.lut

import com.galleryai.composition.ai.AiLutPick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AI 影调门控(方案 §4.3 / 验收判据 #3):
 * 越权 id 拦截 / 低 boost 过滤 / top-3 截断 / 空输入短路。
 * 用 LutCatalog 真实条目构造池——与生产同一批数据。
 */
class LutAiFusionTest {

    private val pool = LutCatalog.ALL.take(5)
    private val ids = pool.map { it.id }

    private fun pick(id: String, boost: Float = 0.8f) =
        AiLutPick(id = id, boost = boost, why = "test", strength = 0.5f)

    @Test
    fun filtersOutOfPoolIds() {
        val picks = listOf(
            pick(ids[0], 0.9f),
            pick("not_a_real_lut", 0.95f),      // 幻觉 id:即使 boost 更高也必须被拦
            pick(ids[1], 0.5f),
        )
        val map = LutAiFusion.boostMap(picks, pool)
        assertEquals(setOf(ids[0], ids[1]), map.keys)
        assertTrue("池外 id 不得进入结果", "not_a_real_lut" !in map)
    }

    @Test
    fun filtersIdsOutsideCurrentPool() {
        // 池子只剩一条 = 模拟"其余影调被管理页隐藏":隐藏项不得被 AI 复活
        val tiny = listOf(pool[2])
        val map = LutAiFusion.boostMap(listOf(pick(ids[0]), pick(ids[2])), tiny)
        assertEquals(setOf(ids[2]), map.keys)
    }

    @Test
    fun filtersLowBoostNoise() {
        val picks = listOf(
            pick(ids[0], LutAiFusion.MIN_BOOST - 0.01f),   // 噪声:低于阈
            pick(ids[1], LutAiFusion.MIN_BOOST),           // 边界:恰好等于阈,保留
        )
        val map = LutAiFusion.boostMap(picks, pool)
        assertEquals(setOf(ids[1]), map.keys)
    }

    @Test
    fun capsAtMaxPicksKeepingHighestBoost() {
        val picks = pool.mapIndexed { i, p -> pick(p.id, 0.3f + i * 0.1f) }
        val map = LutAiFusion.boostMap(picks, pool)
        assertEquals(LutAiFusion.MAX_PICKS, map.size)
        // 留的是 boost 最高的三条
        val top3 = picks.sortedByDescending { it.boost }.take(LutAiFusion.MAX_PICKS).map { it.id }
        assertEquals(top3.toSet(), map.keys)
    }

    @Test
    fun emptyInputsShortCircuit() {
        assertTrue(LutAiFusion.boostMap(emptyList(), pool).isEmpty())
        assertTrue(LutAiFusion.boostMap(listOf(pick(ids[0])), emptyList()).isEmpty())
    }

    @Test
    fun boostValueIsPreserved() {
        val map = LutAiFusion.boostMap(listOf(pick(ids[0], 0.42f)), pool)
        assertEquals(0.42f, map[ids[0]]!!, 1e-6f)
    }

    @Test
    fun normalizesCaseAndSeparatorDrift() {
        // P1-2 补丁:模型输出 "Night-Lift" / 大小写漂移时归一匹配回目录 id,
        // 映射后的 key 必须是**目录原样 id**(消费方按目录 id 查表)
        val drift = pick(ids[0].replace("_", "-").replaceFirstChar { it.uppercase() }, 0.7f)
        val map = LutAiFusion.boostMap(listOf(drift), pool)
        assertEquals(setOf(ids[0]), map.keys)
        assertEquals(ids[0], map.keys.first())
    }

    @Test
    fun inventedIdsStillRejected() {
        // 意译型自创 id(真机 2026-09-25:cool_calm/vibrant)归一也救不回,必须拒
        val map = LutAiFusion.boostMap(listOf(pick("cool_calm"), pick("vibrant")), pool)
        assertTrue(map.isEmpty())
    }
}
