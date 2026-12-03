package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「主体框过大」修复的回归锁。
 *
 * 背景:u2netp 的显著图是**散布**的(路面/建筑/横幅各占一块),而原实现取"全部前景
 * 像素的外接框",于是前景只占 4% 的图能拿到 74% 的框。后果连锁三处——候选池近乎全被
 * "装不下主体"跳过、锚点夹紧后塌缩去重、地平线候选被"不许截主体"挡掉。
 *
 * 选型记录(24 图离线复算,见 `tools/probe_subject_box_algo.py`):
 * - 「逐边裁掉质量最少的边」试过并弃用:裁一条边会拉低对向边质量 → 上面一轮、下面
 *   一轮交替裁,框往右下漂;且"边质量少"≠噪声,横带主体会被切。
 * - 最终采用**连通块累计质量**:噪声的特征是碎片化,判据就该是连通性。
 *   单块主导的图与原始外接框逐位一致(不冤枉满幅主体),这是关键差别。
 *
 * 同一批合成 mask 在 `tools/probe_subject_box_algo.py:components` 有镜像口径
 * (4 连通、行主序、邻居顺序 上→下→左→右),**两边必须同时改**。
 */
class SubjectSegmenterTest {

    private val S = 320

    private fun mk(vararg boxes: IntArray): BooleanArray {
        val m = BooleanArray(S * S)
        for (b in boxes) {
            for (y in b[1]..b[3]) for (x in b[0]..b[2]) m[y * S + x] = true
        }
        return m
    }

    @Test
    fun emptyMaskReturnsNull() {
        assertNull(SubjectSegmenter.subjectBoxByMass(BooleanArray(S * S), S, 0.85f))
    }

    @Test
    fun undersizedMaskReturnsNull() {
        assertNull(SubjectSegmenter.subjectBoxByMass(BooleanArray(100), S, 0.85f))
    }

    @Test
    fun degenerateSizeReturnsNull() {
        assertNull(SubjectSegmenter.subjectBoxByMass(BooleanArray(1) { true }, 1, 0.85f))
    }

    @Test
    fun consumesMaskAsVisitedFlag() {
        // 契约:mask 会被就地消耗(复用为访问标记)。调用方若还要用 mask 必须自行复制。
        // 这条钉死是为了防止以后有人在 segment() 里"顺手"再读一次 fg。
        val m = mk(intArrayOf(100, 100, 180, 180))
        SubjectSegmenter.subjectBoxByMass(m, S, 0.85f)
        assertFalse("mask 应已被清空", m.any { it })
    }

    @Test
    fun singleBlobIsNotShrunkAtAll() {
        // 核心差别:单块主导时(真实主体占满),框必须**原样返回**。
        // 旧"逐边裁剪"方案会把这图的框从 0.83 裁到 0.67,等于允许候选切掉主体边缘。
        val m = mk(intArrayOf(100, 120, 199, 219))
        val b = SubjectSegmenter.subjectBoxByMass(m, S, 0.85f)!!
        assertEquals(100, b[0])
        assertEquals(120, b[1])
        assertEquals(199, b[2])
        assertEquals(219, b[3])
    }

    @Test
    fun fullFrameSingleBlobStaysFullFrame() {
        val m = BooleanArray(S * S) { true }
        val b = SubjectSegmenter.subjectBoxByMass(m, S, 0.85f)!!
        assertEquals(0, b[0])
        assertEquals(0, b[1])
        assertEquals(S - 1, b[2])
        assertEquals(S - 1, b[3])
    }

    @Test
    fun cornerFragmentIsDroppedFromBox() {
        // 病灶复现:主块 + 角落里一小块散布前景。原始外接框会是 20..179(0.25 幅面),
        // 按连通块质量取,碎片整块被丢,框收到主块上。
        val m = mk(intArrayOf(20, 20, 25, 25), intArrayOf(140, 140, 179, 179))
        val b = SubjectSegmenter.subjectBoxByMass(m, S, 0.85f)!!
        assertEquals(140, b[0])
        assertEquals(140, b[1])
        assertEquals(179, b[2])
        assertEquals(179, b[3])
    }

    @Test
    fun keepOneRetainsEveryFragment() {
        // keep=1.0 表示"不许丢质量" → 碎片全部纳入 → 退化成原始外接框
        val m = mk(intArrayOf(20, 20, 25, 25), intArrayOf(140, 140, 179, 179))
        val b = SubjectSegmenter.subjectBoxByMass(m, S, 1.0f)!!
        assertEquals(20, b[0])
        assertEquals(20, b[1])
        assertEquals(179, b[2])
        assertEquals(179, b[3])
    }

    @Test
    fun twoComparableSubjectsAreBothKept() {
        // 多主体(人 + 物体):两块质量相当,85% 预算装得下两块 → 并集框,不能只留最大的
        val m = mk(intArrayOf(10, 10, 44, 44), intArrayOf(200, 200, 234, 234))
        val b = SubjectSegmenter.subjectBoxByMass(m, S, 0.85f)!!
        assertEquals(10, b[0])
        assertEquals(10, b[1])
        assertEquals(234, b[2])
        assertEquals(234, b[3])
    }

    @Test
    fun boxCarriesAtLeastKeepMass() {
        // 不变量:框内质量 >= ceil(total*keep)。用大小悬殊的多块验证累计逻辑。
        val spec = arrayOf(
            intArrayOf(10, 10, 60, 60),    // 51×51
            intArrayOf(200, 20, 239, 59),  // 40×40
            intArrayOf(120, 250, 129, 259),// 10×10
            intArrayOf(300, 300, 302, 302),// 3×3
        )
        val probe = mk(*spec)
        val total = probe.count { it }
        for (keep in floatArrayOf(0.3f, 0.6f, 0.85f, 1.0f)) {
            val m = mk(*spec)   // 每次新建:函数会消耗 mask
            val b = SubjectSegmenter.subjectBoxByMass(m, S, keep)!!
            val inside = (b[1]..b[3]).sumOf { y -> (b[0]..b[2]).count { x -> probe[y * S + x] } }
            val need = Math.ceil(total * keep.toDouble()).toInt()
            assertTrue("keep=$keep 框内质量 $inside < 需要的 $need", inside >= need)
        }
    }

    @Test
    fun keepMassConstantIsTheDocumentedOne() {
        // 常量被离线复算脚本与诊断日志依赖,改动要连带改 probe_subject_box_algo.py
        assertEquals(0.85f, SubjectSegmenter.KEEP_MASS, 0f)
    }

    @Test
    fun minAreaThresholdKeepsTinySubjectUsable() {
        // 小主体(单像素级)也不能返回空框或倒置框
        val m = mk(intArrayOf(77, 88, 77, 88))
        val b = SubjectSegmenter.subjectBoxByMass(m, S, 0.85f)
        assertNotNull(b)
        assertEquals(77, b!![0])
        assertEquals(88, b[1])
        assertEquals(77, b[2])
        assertEquals(88, b[3])
    }
}
