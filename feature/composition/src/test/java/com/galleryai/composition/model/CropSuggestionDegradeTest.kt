package com.galleryai.composition.model

import android.graphics.RectF
import com.galleryai.composition.engine.CompositionAdvisor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 模型不可用时的降级语义。
 *
 * 旧实现让 NIMA 失败退化成虚构的 5.0/10,于是"模型没加载"会伪装成
 * "候选审美中等":既污染排序(名义 50/50 其实是 50% 虚构值),又会让用户
 * 看到"美学评分"却不知道模型根本不在场。本组测试把新契约钉死:
 * 不可用时一律退化为纯构图规则分,占位值不得进入任何分数。
 */
class CropSuggestionDegradeTest {

    private val comp = CompositionScore(ruleOfThirds = 0.6f, subjectIsolation = 0.8f)

    private fun suggestion(nima: Float, available: Boolean) = CropSuggestion(
        cropRect = RectF(0f, 0f, 1f, 1f),
        nimaScore = nima,
        compositionScore = comp,
        aspectLabel = "4:3",
        nimaAvailable = available,
    )

    @Test
    fun withNimaFinalScoreIsHalfHalf() {
        val s = suggestion(nima = 6f, available = true)
        assertEquals(0.5f * 0.6f + 0.5f * comp.composite, s.finalScore, 1e-6f)
    }

    @Test
    fun withoutNimaFinalScoreIsPureComposition() {
        val s = suggestion(nima = 0f, available = false)
        assertEquals(comp.composite, s.finalScore, 1e-6f)
    }

    @Test
    fun placeholderNimaValueNeverLeaksIntoScore() {
        // 占位值换成任何数字,排序分都必须不变
        val a = suggestion(nima = 0f, available = false)
        val b = suggestion(nima = 5f, available = false)
        val c = suggestion(nima = 9.9f, available = false)
        assertEquals(a.finalScore, b.finalScore, 0f)
        assertEquals(a.finalScore, c.finalScore, 0f)
    }

    @Test
    fun availabilityActuallyMatters() {
        // 反向保护:有/无 NIMA 的分数必须不同,否则说明开关没接上
        val withNima = suggestion(nima = 6f, available = true)
        val withoutNima = suggestion(nima = 6f, available = false)
        assertNotEquals(withNima.finalScore, withoutNima.finalScore)
    }

    @Test
    fun advisorOverallScoreDegradesToCompositionOnly() {
        val advisor = CompositionAdvisor()
        val compOnly = advisor.calibratedAxes(comp).average().toFloat() * 100f
        val degraded = advisor.overallScore(nima = 0f, composition = comp, nimaAvailable = false)
        assertEquals(compOnly.toInt().coerceIn(1, 100), degraded)
        // 同样输入但模型可用时,分数必须被 NIMA 拉动
        assertTrue(advisor.overallScore(9f, comp, true) > degraded)
    }
}
