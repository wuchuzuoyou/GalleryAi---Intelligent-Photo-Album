package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CropCandidateGenerator 兜底逻辑(v2.9.1)纯 float 口径单测:
 * 极端比例/超大主体下此前会返回 0 候选(推荐只剩旋转卡),
 * 现在必须保底产出全幅 + 主体贴合。
 * (JVM 上 android.graphics.RectF 是全 0 壳,几何断言走 fallbackQuads 的 float 输出)
 */
class CropCandidateGeneratorFallbackTest {

    private val gen = CropCandidateGenerator()

    @Test
    fun emptyListGetsFullFrameFallback() {
        val quads = gen.fallbackQuads(0f, 0f, 0f, 0f, hasSubject = false)
        assertEquals(1, quads.size)
        assertEquals("原图", quads[0].first)
        assertEquals(0f, quads[0].second[0], 1e-4f)
        assertEquals(1f, quads[0].second[2], 1e-4f)
    }

    @Test
    fun fullFramePlusSubjectFitWhenSubjectKnown() {
        // 0.4:1 长截图,bbox 0.6×0.8:所有画幅最大裁剪高只有 ~0.71,装不下 → 候选空;
        // 外扩 25% 后 cW=0.75/cH=1.0 仍是有效贴合框 → 双保底
        val quads = gen.fallbackQuads(0.2f, 0.15f, 0.8f, 0.95f, hasSubject = true)
        assertEquals(2, quads.size)
        assertEquals("原图", quads[0].first)
        assertEquals("主体贴合", quads[1].first)
        val q = quads[1].second
        val w = q[2] - q[0]
        val h = q[3] - q[1]
        assertTrue("w=$w h=$h", w in 0.15f..1.0001f && h in 0.15f..1.0001f)
        assertTrue(q[0] >= 0f && q[1] >= 0f && q[2] <= 1.0001f && q[3] <= 1.0001f)
        // 主体居中于贴合框
        assertEquals((0.2f + 0.8f) / 2f, (q[0] + q[2]) / 2f, 0.02f)
    }

    @Test
    fun nearFullBboxSkipsDegenerateFit() {
        // bbox 0.96×0.98:外扩 25% 超过全图,贴合框=全幅无意义,只保留全幅
        val quads = gen.fallbackQuads(0.02f, 0.01f, 0.98f, 0.99f, hasSubject = true)
        assertEquals(1, quads.size)
        assertEquals("原图", quads[0].first)
    }

    @Test
    fun subjectFillingImageSkipsFitCandidate() {
        // bbox 已是全图:贴合框=全幅,无意义,只保留全幅
        val quads = gen.fallbackQuads(0f, 0f, 1f, 1f, hasSubject = true)
        assertEquals(1, quads.size)
        assertEquals("原图", quads[0].first)
    }

    @Test
    fun nonEmptyCaseNotApplicable() {
        // fallbackQuads 只在候选为空时由 generate() 调用;此处验证
        // 常规照片正常网格不触发兜底(无主体框时网格必有产出)
        val candidates = gen.generate(
            subjectCenterX = 0.5f, subjectCenterY = 0.5f,
            imageWidth = 1080, imageHeight = 2700,
        )
        assertTrue(candidates.isNotEmpty())
        assertTrue(candidates.none { it.aspectLabel == "原图" })
    }
}
