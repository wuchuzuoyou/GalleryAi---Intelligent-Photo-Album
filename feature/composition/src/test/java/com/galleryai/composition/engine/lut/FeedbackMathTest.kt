package com.galleryai.composition.engine.lut

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1-1 反馈去偏的纯计算层单测。
 *
 * **核心回归判据(方案验收 1)**:曝光不均的假数据下,采纳比例高的 LUT 权重
 * 必须**高于**曝光次数多但采纳比例低的——旧 adoptRate(采纳数/最高采纳数)
 * 在此数据上给出相反结论(曝光偏差),本测试钉死新行为。
 */
class FeedbackMathTest {

    private fun impressions(vararg specs: Pair<String, Int>): List<FeedbackMath.Impression> =
        specs.flatMap { (lutId, n) ->
            (0 until n).map { FeedbackMath.Impression(lutId, "GENERAL", "img_$lutId$it") }
        }

    private fun adopts(vararg specs: Pair<String, Int>): List<FeedbackMath.AdoptedPair> =
        specs.flatMap { (lutId, n) ->
            (0 until n).map { FeedbackMath.AdoptedPair(lutId, "img_$lutId$it") }
        }

    /** 方案验收 1(核心):Y 曝光 6 采纳 4,X 曝光 200 采纳 10 → Y 权重必须更高。 */
    @Test
    fun ctrRewardsSelectionRatioNotExposureCount() {
        val s = FeedbackMath.aggregate(
            impressions = impressions("X" to 200, "Y" to 6),
            adoptedPairs = adopts("X" to 10, "Y" to 4),
            totalImpressions = 206,
            minImpressions = 200, alpha = 5f, minBucket = 8,
        )
        assertTrue(s.enabled)
        val ctrX = s.globalCtrOf("X")
        val ctrY = s.globalCtrOf("Y")
        // 手算:prior = 14/206 ≈ 0.068;X = 10.34/205 ≈ 0.050;Y = 4.34/11 ≈ 0.395
        assertEquals(0.0504f, ctrX, 0.005f)
        assertEquals(0.3945f, ctrY, 0.01f)
        assertTrue("Y 的 CTR 应显著高于 X: X=$ctrX Y=$ctrY", ctrY > ctrX * 3)
        // 反馈权重映射后同样反转(旧 adoptRate 逻辑下 X=1.0 > Y=0.4,方向相反)
        val wX = 0.6f + 0.4f * ctrX
        val wY = 0.6f + 0.4f * ctrY
        assertTrue("Y 的权重应高于 X: wX=$wX wY=$wY", wY > wX)
    }

    /** 方案验收 2:曝光总量低于阈值时反馈整体关闭,经唯一映射点回中性 1.0。 */
    @Test
    fun coldStartDisablesFeedbackCompletely() {
        val s = FeedbackMath.aggregate(
            impressions = impressions("X" to 10),
            adoptedPairs = adopts("X" to 5),
            totalImpressions = 10,
            minImpressions = 200, alpha = 5f, minBucket = 8,
        )
        assertFalse(s.enabled)
        assertEquals(0.5f, s.ctrOf("X", "GENERAL"), 1e-4f)
        // 消费方语义:disabled 时映射点恒 1.0(纯画像)——冷启动 CTR 0.5 若被
        // 直接映射会得 0.8,所以映射必须走 enabled 分支(钉死此约束)
        assertEquals(1.0f, FeedbackMath.ctrToWeight(s.enabled, s.globalCtrOf("X")), 1e-4f)
        assertEquals(1.0f, FeedbackMath.ctrToWeight(false, 0.9f), 1e-4f)
        // enabled 时正常映射
        assertEquals(0.8f, FeedbackMath.ctrToWeight(true, 0.5f), 1e-4f)
        assertEquals(1.0f, FeedbackMath.ctrToWeight(true, 1.0f), 1e-4f)
        assertEquals(0.6f, FeedbackMath.ctrToWeight(true, 0.0f), 1e-4f)
    }

    /** scene 条件化:桶曝光不足时回落该 LUT 全局 CTR(分层回退)。 */
    @Test
    fun sceneBucketFallsBackToGlobalWhenSmall() {
        val imgs = buildList {
            repeat(100) { add(FeedbackMath.Impression("X", "GENERAL", "g$it")) }
            repeat(3) { add(FeedbackMath.Impression("X", "PORTRAIT", "p$it")) }
            repeat(60) { add(FeedbackMath.Impression("Z", "GENERAL", "z$it")) }
        }
        val ad = buildList {
            repeat(20) { add(FeedbackMath.AdoptedPair("X", "g$it")) }
            add(FeedbackMath.AdoptedPair("X", "p0"))
            repeat(6) { add(FeedbackMath.AdoptedPair("Z", "z$it")) }
        }
        val s = FeedbackMath.aggregate(
            impressions = imgs, adoptedPairs = ad, totalImpressions = 163,
            minImpressions = 100, alpha = 5f, minBucket = 8,
        )
        // PORTRAIT 桶只有 3 曝光(<8) → 回落 X 的全局 CTR
        assertEquals(s.globalCtrOf("X"), s.ctrOf("X", "PORTRAIT"), 1e-5f)
        // GENERAL 桶 100 曝光(≥8) → 用桶 CTR(≠全局,全局含 PORTRAIT)
        assertTrue(s.bucketSizes["X" to "GENERAL"] == 100)
        val gCtr = s.globalCtrOf("X")
        val bucketCtr = s.ctrOf("X", "GENERAL")
        assertTrue("桶 CTR 应独立于全局: bucket=$bucketCtr global=$gCtr", bucketCtr != gCtr)
    }

    /** 时间衰减:刚采纳最重(0.70),随天数指数恢复到 1.0。 */
    @Test
    fun recentDecayRecoversOverDays() {
        assertEquals(0.70f, FeedbackMath.recentDecay(0.0), 0.01f)
        val d3 = FeedbackMath.recentDecay(3.0)
        assertTrue("3 天 ≈ 0.89: $d3", d3 in 0.86f..0.92f)
        assertTrue(FeedbackMath.recentDecay(30.0) > 0.99f)
        // 单调递增(越久越接近 1.0)
        assertTrue(FeedbackMath.recentDecay(0.0) < FeedbackMath.recentDecay(3.0))
        assertTrue(FeedbackMath.recentDecay(3.0) < FeedbackMath.recentDecay(30.0))
    }
}
