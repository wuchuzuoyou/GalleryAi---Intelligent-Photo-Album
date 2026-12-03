package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1/Q5:主体框到热点交叠评分的纯数学测试(无 Android 依赖)。
 */
class ScoreBoxToPointsTest {

    private val thirds = listOf(1f / 3f, 2f / 3f)

    @Test
    fun subjectExactlyOnThirdsPointScoresPerfect() {
        // 0.2 大小的主体,中心压在 (1/3, 1/3) 交点上
        val s = CompositionRulesHolder.scoreBoxToPoints(
            1f / 3f - 0.1f, 1f / 3f - 0.1f, 1f / 3f + 0.1f, 1f / 3f + 0.1f, thirds
        )
        assertTrue("压在交点上应得高分,实际 $s", s > 0.9f)
    }

    @Test
    fun largeSubjectNearThirdsIsForgiven() {
        // 大主体(0.6 宽)中心偏离交点 0.12——按 Q5 应被尺寸宽容
        val s = CompositionRulesHolder.scoreBoxToPoints(
            1f / 3f + 0.12f - 0.3f, 1f / 3f - 0.3f, 1f / 3f + 0.12f + 0.3f, 1f / 3f + 0.3f, thirds
        )
        val small = CompositionRulesHolder.scoreBoxToPoints(
            1f / 3f + 0.12f - 0.05f, 1f / 3f - 0.05f, 1f / 3f + 0.12f + 0.05f, 1f / 3f + 0.05f, thirds
        )
        assertTrue("大主体应比小主体更宽容:大=$s 小=$small", s > small)
    }

    @Test
    fun subjectInDeadZoneScoresLow() {
        // 死区:两线之间 (0.5, 0.5) 附近的小主体
        val s = CompositionRulesHolder.scoreBoxToPoints(0.45f, 0.45f, 0.55f, 0.55f, thirds)
        assertTrue("死区应得低分,实际 $s", s < 0.5f)
    }

    @Test
    fun outOfRangeSubjectStillScoredByClippedArea() {
        // 主体大部分在画面外,只切进来一角 → 低分但不崩
        val s = CompositionRulesHolder.scoreBoxToPoints(-0.4f, -0.4f, 0.05f, 0.05f, thirds)
        assertTrue(s in 0f..1f)
    }
}

/** 测试桥:scoreBoxToPoints 是 CompositionRules 的 internal 成员。 */
object CompositionRulesHolder {
    private val rules = com.galleryai.composition.engine.CompositionRules()
    fun scoreBoxToPoints(l: Float, t: Float, r: Float, b: Float, points: List<Float>): Float =
        rules.scoreBoxToPoints(l, t, r, b, points)
}
