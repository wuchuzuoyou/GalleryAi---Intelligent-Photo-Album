package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * M6:地平线位置轴(gl-03)与视线留白轴(ws-01)的纯函数单测。
 */
class NewCompositionAxesTest {

    private val rules = CompositionRules()

    // ---------- gl-03 地平线位置 ----------

    @Test
    fun noHorizonIsNeutral() {
        assertEquals(0.5f, rules.scoreHorizonPosition(-1f), 1e-4f)
    }

    @Test
    fun centeredHorizonIsPenalized() {
        // 正中 0.5 → 禁区最深处 0.10
        assertEquals(0.10f, rules.scoreHorizonPosition(0.5f), 1e-4f)
        // 禁区内 0.45 → 仍是低分区(0.10~0.45 区间)
        val score = rules.scoreHorizonPosition(0.45f)
        assert(score < 0.45f) { "centered-ish horizon should stay low, got $score" }
    }

    @Test
    fun horizonOnThirdLineIsBest() {
        // 恰好压在 1/3 / 2/3 线上 → 满分
        assertEquals(1.0f, rules.scoreHorizonPosition(1f / 3f), 1e-4f)
        assertEquals(1.0f, rules.scoreHorizonPosition(2f / 3f), 1e-4f)
    }

    @Test
    fun offCenterHorizonBeatsCentered() {
        // 偏离中心但不在三分线上(0.2)也要好过居中禁区
        val offCenter = rules.scoreHorizonPosition(0.2f)
        val centered = rules.scoreHorizonPosition(0.5f)
        assert(offCenter > centered) { "off-center $offCenter should beat centered $centered" }
    }

    // ---------- ws-01 视线留白(基本类型口径,RectF 在 JVM 单测未 mock) ----------

    @Test
    fun noFaceOrUnknownDirectionIsNeutral() {
        // faceW <= 0 等价于无脸
        assertEquals(0.5f, rules.gazeSpaceScore(0.4f, 0.4f, 1, 0f, 1f), 1e-4f)
        assertEquals(0.5f, rules.gazeSpaceScore(0.4f, 0.6f, 0, 0f, 1f), 1e-4f)
    }

    @Test
    fun facingLeftWithSpaceOnLeftScoresHigh() {
        // 脸在画面右侧(0.6~0.8),朝左 → 前方留白 60%,略降但仍属好
        val score = rules.gazeSpaceScore(0.6f, 0.8f, -1, 0f, 1f)
        assert(score >= 0.5f) { "space in front should not be penalized, got $score" }

        // 脸在 0.65~0.8 朝左 → 前方留白 65%
        val score2 = rules.gazeSpaceScore(0.65f, 0.8f, -1, 0f, 1f)
        assert(score2 >= 0.5f)
    }

    @Test
    fun sweetSpotTwentyToFortyPercent() {
        // 脸右缘 0.7,朝右 → 前方留白 30%,黄金区间满分
        assertEquals(1.0f, rules.gazeSpaceScore(0.5f, 0.7f, 1, 0f, 1f), 1e-4f)
    }

    @Test
    fun facingRightIntoNearEdgeIsPunished() {
        // 脸右缘 0.97 朝右 → 前方留白 3%,撞边重罚
        assertEquals(0.10f, rules.gazeSpaceScore(0.8f, 0.97f, 1, 0f, 1f), 1e-4f)
    }

    @Test
    fun cropRelativeSpaceIsRespected() {
        // 裁剪框只取画面左半(0~0.5):脸 0.3~0.4,朝右 →
        // 前方留白 = (0.5 - 0.4) / 0.5 = 20%,黄金区间满分
        assertEquals(1.0f, rules.gazeSpaceScore(0.3f, 0.4f, 1, 0f, 0.5f), 1e-4f)
    }
}
