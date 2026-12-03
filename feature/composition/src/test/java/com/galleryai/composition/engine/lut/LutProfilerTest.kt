package com.galleryai.composition.engine.lut

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * LutProfiler 强度定标单测(P0-3):
 * 公式与 tools/lut/make_shortlist.py 严格同口径,由
 * `tools/lut/gen_fixtures.py --strength` 生成的 fixture 对拍钉死——
 * 两端任何一侧改公式而不改 fixture,这里立刻红(方案 H3 的教训:公式
 * 各自演化、靠注释声称"一致"必然漂移)。
 */
class LutProfilerTest {

    private fun fixture(): org.json.JSONObject {
        val stream = javaClass.getResourceAsStream("/lut_strength_parity.json")
            ?: error("缺 lut_strength_parity.json —— 先跑 tools/lut/gen_fixtures.py --strength")
        return org.json.JSONObject(stream.readBytes().decodeToString())
    }

    /** Python 侧期望值对拍:31 个固定输入点(全零 + 7 维×3 档 + 混合),偏差 <1e-4。 */
    @Test
    fun strengthCalibrationMatchesPythonFixture() {
        val cases = fixture().getJSONArray("cases")
        assertTrue("fixture 用例数异常: ${cases.length()}", cases.length() >= 30)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val id = c.getString("id")
            val input = c.getJSONObject("in")
            val (aggr, maxS, defS) = LutProfiler.strengthCalibration(
                warmthShift = input.getDouble("warmthShift").toFloat(),
                castGreen = input.getDouble("castGreen").toFloat(),
                saturationGain = input.getDouble("saturationGain").toFloat(),
                contrastGain = input.getDouble("contrastGain").toFloat(),
                skinDe = input.getDouble("skinDe").toFloat(),
                liftShadow = input.getDouble("liftShadow").toFloat(),
                rollHighlight = input.getDouble("rollHighlight").toFloat(),
            )
            val exp = c.getJSONObject("expected")
            assertEquals("$id.aggressiveness", exp.getDouble("aggressiveness"), aggr.toDouble(), 1e-4)
            assertEquals("$id.maxStrength", exp.getDouble("maxStrength"), maxS.toDouble(), 1e-4)
            assertEquals("$id.defaultStrength", exp.getDouble("defaultStrength"), defS.toDouble(), 1e-4)
        }
    }

    /** 全零画像:aggr=0 → 上限 1.0,但默认强度仍收敛到 0.7(不给满)。 */
    @Test
    fun allZeroProfileGivesCapOneDefaultPointSeven() {
        val (aggr, maxS, defS) = LutProfiler.strengthCalibration(0f, 0f, 0f, 0f, 0f, 0f, 0f)
        assertEquals(0f, aggr, 1e-6f)
        assertEquals(1.0f, maxS, 1e-6f)
        assertEquals(0.7f, defS, 1e-6f)
    }

    /**
     * 方案 H3 案例 B 回归钉子(高对比 LUT):contrast=0.30 / sat=0.10 / ΔE=2.0。
     * 旧 Kotlin 口径给 0.847(导入宽 1.69×),统一口径必须与 Python 一致 = 0.5。
     */
    @Test
    fun highContrastCaseBPinnedToUnifiedFormula() {
        val (_, maxS, defS) = LutProfiler.strengthCalibration(
            warmthShift = 0f, castGreen = 0f, saturationGain = 0.10f,
            contrastGain = 0.30f, skinDe = 2.0f, liftShadow = 0f, rollHighlight = 0f,
        )
        assertEquals(0.5f, maxS, 1e-4f)
        assertEquals(0.5f, defS, 1e-4f)   // max=0.5 < 0.7 → 默认=上限
    }

    /** 下限钳制:极端攻击性时 maxStrength 不得低于 0.5。 */
    @Test
    fun floorClampedAtPointFive() {
        val (_, maxS, _) = LutProfiler.strengthCalibration(
            warmthShift = 0f, castGreen = 0f, saturationGain = 0f,
            contrastGain = 0.60f, skinDe = 0f, liftShadow = 0f, rollHighlight = 0f,
        )
        assertEquals(0.5f, maxS, 1e-4f)
    }
}
