package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * vc171:地平线对齐候选(CropCandidateGenerator.horizonQuads)。
 *
 * 纯 float 口径——JVM 上 android.graphics.RectF 是零值壳,所以几何断言都走
 * 返回的 FloatArray(与 fallbackQuads 同一套做法)。
 */
class HorizonCandidateTest {

    private val gen = CropCandidateGenerator()

    /** 横图 4:3,16:9 裁剪:最大框 1.0×0.75 */
    private fun wide(hy: Float, sb: Float = 0.5f) = gen.horizonQuads(
        horizonY = hy, imgAspect = 4f / 3f, aspectRatio = 16f / 9f, subjectCenterX = sb,
    )

    @Test
    fun noHorizonMeansNoCandidates() {
        assertTrue(gen.horizonQuads(-1f, 4f / 3f, 16f / 9f, 0.5f).isEmpty())
        // 贴边(0.01)也视为无效:检测器给出的极端值不可靠
        assertTrue(gen.horizonQuads(0.01f, 4f / 3f, 16f / 9f, 0.5f).isEmpty())
    }

    @Test
    fun horizonActuallyLandsOnThirdLines() {
        val quads = wide(0.42f)
        assertEquals("上下两个三分位各一条", 2, quads.size)
        val thirds = quads.map { q ->
            val top = q[1]
            val h = q[3] - q[1]
            (0.42f - top) / h
        }.sorted()
        assertEquals("第一条压 1/3", 1f / 3f, thirds[0], 1e-3f)
        assertEquals("第二条压 2/3", 2f / 3f, thirds[1], 1e-3f)
    }

    @Test
    fun quadsStayInsideFrame() {
        for (hy in floatArrayOf(0.12f, 0.3f, 0.42f, 0.55f, 0.7f, 0.88f)) {
            for (q in wide(hy)) {
                assertTrue("hy=$hy quad=${q.toList()}", q[0] >= -1e-4f && q[1] >= -1e-4f)
                assertTrue("hy=$hy quad=${q.toList()}", q[2] <= 1.0001f && q[3] <= 1.0001f)
                assertTrue("宽必须为正", q[2] - q[0] > 0.05f)
                assertTrue("高必须为正", q[3] - q[1] > 0.05f)
            }
        }
    }

    @Test
    fun horizonNearEdgeDoesNotProduceSlivers() {
        // 地平线贴顶(0.05):要对齐到 1/3 只能切一条 0.15 高的细带 —— 不像裁剪,宁可不生成
        assertTrue("贴边地平线不该产出细条候选", wide(0.05f).isEmpty())
    }

    @Test
    fun subjectTooLargeBlocksCandidate() {
        // 主体框 0.9×0.9 不可能塞进 16:9 的框里 → 不生成(截断主体是硬伤)
        val quads = gen.horizonQuads(
            horizonY = 0.42f, imgAspect = 4f / 3f, aspectRatio = 16f / 9f, subjectCenterX = 0.5f,
            bboxLeft = 0.05f, bboxTop = 0.05f, bboxRight = 0.95f, bboxBottom = 0.95f,
            hasSubject = true,
        )
        assertTrue("主体塞不进就不该生成:$quads", quads.isEmpty())
    }

    @Test
    fun subjectIsKeptInsideCropWhenItFits() {
        // 主体贴左边:裁剪左边界不得切进主体
        val quads = gen.horizonQuads(
            horizonY = 0.42f, imgAspect = 4f / 3f, aspectRatio = 16f / 9f, subjectCenterX = 0.15f,
            bboxLeft = 0.05f, bboxTop = 0.30f, bboxRight = 0.30f, bboxBottom = 0.55f,
            hasSubject = true,
        )
        assertTrue("应当生成候选", quads.isNotEmpty())
        for (q in quads) {
            assertTrue("左界切到主体了:${q.toList()}", q[0] <= 0.05f + 1e-4f)
            assertTrue("右界没包住主体:${q.toList()}", q[2] >= 0.30f - 1e-4f)
            assertTrue("上界切到主体了:${q.toList()}", q[1] <= 0.30f + 1e-4f)
            assertTrue("下界没包住主体:${q.toList()}", q[3] >= 0.55f - 1e-4f)
        }
    }

    @Test
    fun onlyPreferredAspectsGetHorizonCandidates() {
        // 4:3 横图,地平线 0.42;优先画幅 4:3 与 3:2(与 PRIORITY_LABELS 一致)
        val got = gen.horizonCandidates(
            imageWidth = 4000, imageHeight = 3000,
            subjectCenterX = 0.5f,
            preferredAspects = setOf("4:3", "3:2"),
            horizonY = 0.42f,
        )
        assertTrue("应产出候选:$got", got.isNotEmpty())
        assertTrue(
            "只该给优先画幅生成:" + got.map { it.first },
            got.all { it.first in setOf("4:3", "3:2") },
        )
        // 每个画幅最多两条(两个三分位各一条)
        got.groupBy { it.first }.forEach { (label, list) ->
            assertTrue("$label 最多 2 条,实际 ${list.size}", list.size <= 2)
        }
    }

    @Test
    fun horizonCandidatesRespectPreferredAspectChoice() {
        // 同样的图,只优先 16:9 → 只出 16:9 的候选
        val got = gen.horizonCandidates(
            imageWidth = 4000, imageHeight = 3000,
            subjectCenterX = 0.5f,
            preferredAspects = setOf("16:9"),
            horizonY = 0.42f,
        )
        assertTrue("应产出候选:$got", got.isNotEmpty())
        assertTrue("只该出 16:9:" + got.map { it.first }, got.all { it.first == "16:9" })
    }
}
