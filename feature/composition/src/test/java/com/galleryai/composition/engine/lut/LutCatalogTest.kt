package com.galleryai.composition.engine.lut

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内置目录的自洽性。
 *
 * 这份目录是 tools/lut/gen_kotlin.py 从实测画像生成的，所以这里不重复校验数值，
 * 只钉住"生成本身没出错"与"字段之间的关系符合定义"——例如强度上限必须落在
 * 默认强度之上、monoSafe 必须与 monoIndex 一致。任何一条挂了，说明生成链路或
 * 槽位规则被改坏了，而这类错误如果漏到运行时，只会表现为"推荐怪怪的"。
 */
class LutCatalogTest {

    @Test
    fun idsAreUniqueAndAssetsAreNamed() {
        val ids = LutCatalog.ALL.map { it.id }
        assertEquals("id 有重复：${ids.groupBy { it }.filter { it.value.size > 1 }.keys}",
            ids.size, ids.toSet().size)
        LutCatalog.ALL.forEach {
            assertTrue("${it.id} 的 displayName 为空", it.displayName.isNotBlank())
            assertTrue("${it.id} 的 intent 为空", it.intent.isNotBlank())
            assertTrue("${it.id} 的 asset 不以 .png 结尾：${it.asset}", it.asset.endsWith(".png"))
            assertTrue("${it.id} 缺少 assetSha1", it.assetSha1.length >= 8)
            assertTrue("${it.id} 缺少 sourceSha1", it.sourceSha1.length >= 8)
        }
    }

    @Test
    fun strengthBoundsAreOrderedAndInRange() {
        LutCatalog.ALL.forEach {
            assertTrue("${it.id} maxStrength=${it.maxStrength} 越界", it.maxStrength in 0.1f..1.0f)
            assertTrue("${it.id} defaultStrength=${it.defaultStrength} 越界",
                it.defaultStrength in 0.1f..1.0f)
            assertTrue("${it.id} 默认强度 ${it.defaultStrength} 高于上限 ${it.maxStrength}",
                it.defaultStrength <= it.maxStrength + 1e-6f)
        }
    }

    @Test
    fun monoFlagAgreesWithMeasuredMonoIndex() {
        LutCatalog.ALL.forEach {
            assertEquals("${it.id} 的 monoSafe 与 monoIndex 不一致",
                it.monoIndex < 0.2f, it.monoSafe)
        }
        // 库里至少要有一个黑白 look，否则黑白源没有可选项
        assertTrue("目录里没有 monoSafe 的 LUT", LutCatalog.ALL.any { it.monoSafe })
    }

    @Test
    fun skinSafetyIsWithinUnitRangeAndConsistent() {
        LutCatalog.ALL.forEach {
            assertTrue("${it.id} skinSafe=${it.skinSafe} 越界", it.skinSafe in 0f..1f)
            assertTrue("${it.id} skinDe=${it.skinDe} 为负", it.skinDe >= 0f)
        }
    }

    @Test
    fun aggressivenessDrivesStrengthCap() {
        // 攻击性越强，上限必须不高于更温和的那些——这是"这批松下风格模拟套到手机上偏浓"
        // 的兜底。直接用全序对验证单调性，别用分组抽样（分组会把边界情况盖掉）。
        val all = LutCatalog.ALL
        for (a in all) for (b in all) {
            val dAg = a.aggressiveness - b.aggressiveness
            if (dAg > 1e-4f) {
                assertTrue(
                    "${a.id}(aggr=${a.aggressiveness}, max=${a.maxStrength}) 比 " +
                        "${b.id}(aggr=${b.aggressiveness}, max=${b.maxStrength}) 更猛，" +
                        "上限却更高 —— 强度上限算错了",
                    a.maxStrength <= b.maxStrength + 1e-6f,
                )
            } else if (dAg >= -1e-4f) {
                // 同一档 aggressiveness:两者 maxStrength 理论相同,但 aggr 只存 3 位小数,
                // 而上限公式 0.9/(0.5+aggr) 用的是生成时的全精度值 —— 0.62548 被两套
                // 脚本分别取整成 0.625 / 0.626(kodak_5207_cine vs hncs_fuji_classic_chrome)。
                // 容差放到 2e-3 刚好覆盖 3 位小数的取整误差,又不至于放过真实的公式错误。
                assertTrue(
                    "${a.id}(aggr=${a.aggressiveness}, max=${a.maxStrength}) 与 " +
                        "${b.id}(aggr=${b.aggressiveness}, max=${b.maxStrength}) 攻击性同档," +
                        "上限却差出一大截 —— 强度上限算错了",
                    a.maxStrength <= b.maxStrength + 2e-3f,
                )
            }
        }
        LutCatalog.ALL.forEach {
            assertTrue("${it.id} aggressiveness 非正", it.aggressiveness > 0f)
        }
        // 至少有一个被压到 0.6 以下，说明"偏浓"这件事真的被处理了
        assertTrue("没有任何 look 的强度上限被压低，攻击性阈值可能失效",
            LutCatalog.ALL.any { it.maxStrength < 0.65f })
    }

    @Test
    fun coverageIsSufficientForTheRecommendationFlow() {
        // 至少要覆盖：暖、冷、去饱和、增艳、单色 —— 否则推荐器会反复给同一个 look
        val warm = LutCatalog.ALL.count { it.warmthShift > 0.03f }
        val cool = LutCatalog.ALL.count { it.warmthShift < -0.03f }
        val vivid = LutCatalog.ALL.count { it.saturationGain > 0.15f }
        val muted = LutCatalog.ALL.count { it.saturationGain < -0.15f }
        assertTrue("暖调 look 不足", warm >= 2)
        assertTrue("冷调 look 不足", cool >= 1)
        assertTrue("增艳 look 缺失", vivid >= 1)
        assertTrue("去饱和 look 缺失", muted >= 2)
    }

    @Test
    fun byIdLookupWorks() {
        assertEquals("通透自然", LutCatalog.byId("clean_natural")?.displayName)
        assertEquals(null, LutCatalog.byId("not_a_lut"))
        assertTrue(LutCatalog.byId("mono_contrast")!!.monoSafe)
    }
}
