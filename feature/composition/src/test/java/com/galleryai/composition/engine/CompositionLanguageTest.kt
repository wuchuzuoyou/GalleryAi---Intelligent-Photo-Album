package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 构图语言知识库的纯函数单测。
 *
 * 重点钉死两件事:
 * 1. 清单体量上限——prompt 是**有预算**的,p5 加了 600 多字已经吃掉一部分
 *    遵从度预算,再往上加必须先删。
 * 2. 景别/影调的阈值边界——离线点评的判断依据,阈值漂移会直接改口径。
 */
class CompositionLanguageTest {

    @Test
    fun checklistWithinBudget() {
        val len = CompositionLanguage.AI_CHECKLIST.length
        assertTrue(
            "清单 ${len} 字,超过上限 ${CompositionLanguage.CHECKLIST_MAX_CHARS}",
            len <= CompositionLanguage.CHECKLIST_MAX_CHARS,
        )
    }

    @Test
    fun checklistCoversSixStepsAndTerms() {
        val s = CompositionLanguage.AI_CHECKLIST
        listOf("构图诊断清单", "①", "②", "③", "④", "⑤", "⑥")
            .forEach { assertTrue("清单缺少步骤 $it", s.contains(it)) }
        // 术语纪律必须点名"开放式构图"——这是本次接入最核心的一条修正
        listOf("视觉中心", "景别", "纵深", "影调", "留白", "开放式构图")
            .forEach { assertTrue("清单缺少术语 $it", s.contains(it)) }
    }

    @Test
    fun checklistDoesNotTeachBannedPhrases() {
        // 清单里出现禁词,等于亲手教模型说套话
        CompositionLanguage.BANNED_PHRASES.forEach {
            assertTrue("清单出现禁词:$it", !CompositionLanguage.AI_CHECKLIST.contains(it))
        }
    }

    @Test
    fun principlesAreWellFormedAndUnique() {
        val ps = CompositionLanguage.PRINCIPLES
        assertTrue("判据太少", ps.size >= 12)
        assertEquals("判据 id 重复", ps.size, ps.map { it.id }.distinct().size)
        ps.forEach {
            assertTrue("${it.id} 名称为空", it.name.isNotBlank())
            assertTrue("${it.id} 缺少出处", it.source.isNotBlank())
            assertTrue("${it.id} 缺少可操作动作", it.action.isNotBlank())
        }
    }

    @Test
    fun shotScaleThresholds() {
        assertNull(CompositionLanguage.shotScale(null))
        assertNull(CompositionLanguage.shotScale(0f))
        assertEquals(
            CompositionLanguage.ShotSize.CLOSE_UP,
            CompositionLanguage.shotScale(0.50f)!!.size,
        )
        assertEquals(
            CompositionLanguage.ShotSize.MEDIUM,
            CompositionLanguage.shotScale(0.20f)!!.size,
        )
        assertEquals(
            CompositionLanguage.ShotSize.FULL,
            CompositionLanguage.shotScale(0.06f)!!.size,
        )
        assertEquals(
            CompositionLanguage.ShotSize.LONG,
            CompositionLanguage.shotScale(0.01f)!!.size,
        )
        // 边界值归属:0.33 归特写,0.12 归中景(阈值取闭区间下界)
        assertEquals(
            CompositionLanguage.ShotSize.CLOSE_UP,
            CompositionLanguage.shotScale(0.33f)!!.size,
        )
        assertEquals(
            CompositionLanguage.ShotSize.MEDIUM,
            CompositionLanguage.shotScale(0.12f)!!.size,
        )
    }

    @Test
    fun toneVerdictOnlyTriggersOnRealClipping() {
        assertNull("两端都正常不该报", CompositionLanguage.toneVerdict(0.10f, 0.10f))
        assertEquals(
            CompositionLanguage.ToneProblem.HIGHLIGHT_LOST,
            CompositionLanguage.toneVerdict(0.10f, 0.25f)!!.problem,
        )
        assertEquals(
            CompositionLanguage.ToneProblem.SHADOW_LOST,
            CompositionLanguage.toneVerdict(0.45f, 0.10f)!!.problem,
        )
        // 高光优先:两端同时失守时报更常被忽略的亮部
        assertEquals(
            CompositionLanguage.ToneProblem.HIGHLIGHT_LOST,
            CompositionLanguage.toneVerdict(0.50f, 0.30f)!!.problem,
        )
    }
}
