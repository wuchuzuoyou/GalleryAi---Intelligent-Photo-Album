package com.galleryai.composition.engine

import com.galleryai.composition.model.CompositionScore
import com.galleryai.composition.model.CropSuggestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 人脸保护:只罚"明确缺陷"。
 *
 * 人脸被切一半是几乎所有人都无法接受的硬伤,但"脸完整包含"和"脸完全在框外"
 * 都不是缺陷(前者正常,后者可能是刻意把人物排除)。这三条边界最容易写错,
 * 因此逐条钉死;并验证它只通过 finalScore 的乘系数生效——不会把好候选之间
 * 的相对顺序改掉。
 */
class SubjectProtectionTest {

    // 归一化坐标:脸在画面中央偏上
    private val faceL = 0.40f
    private val faceT = 0.30f
    private val faceR = 0.60f
    private val faceB = 0.50f

    private fun penalty(
        l: Float, t: Float, r: Float, b: Float,
    ) = SubjectProtection.faceTruncationPenalty(faceL, faceT, faceR, faceB, l, t, r, b)

    @Test
    fun faceFullyInsideNoPenalty() {
        assertEquals(1f, penalty(0f, 0f, 1f, 1f), 0f)
        assertEquals(1f, penalty(0.30f, 0.20f, 0.70f, 0.60f), 0f)
    }

    @Test
    fun faceCutInHalfIsPenalized() {
        // 上边切掉脸的一半
        assertEquals(SubjectProtection.FACE_TRUNCATION_PENALTY, penalty(0.3f, 0.40f, 0.7f, 1f), 0f)
        // 右边切掉一部分
        assertEquals(SubjectProtection.FACE_TRUNCATION_PENALTY, penalty(0f, 0f, 0.5f, 1f), 0f)
    }

    @Test
    fun faceEntirelyOutsideIsNotPenalized() {
        // 只取画面下方的景,人物被排除在外——构图选择,不是执行缺陷
        assertEquals(1f, penalty(0f, 0.60f, 1f, 1f), 0f)
        assertEquals(1f, penalty(0f, 0f, 0.30f, 1f), 0f)
    }

    @Test
    fun marginAbsorbsHairlineTouching() {
        // 脸右缘正好压在裁剪右缘:边距内视为贴边而非截断
        assertEquals(1f, SubjectProtection.faceTruncationPenalty(
            faceL, faceT, faceR, faceB,
            0.30f, 0.20f, faceR + 0.01f, 0.60f,
        ), 0f)
    }

    @Test
    fun missingFaceBoxIsNeutral() {
        assertEquals(1f, SubjectProtection.faceTruncationPenalty(
            0f, 0f, 0f, 0f, 0.1f, 0.1f, 0.9f, 0.9f,
        ), 0f)
    }

    @Test
    fun penaltyLowersFinalScoreWithoutReorderingOtherCandidates() {
        fun suggestion(safety: Float) = CropSuggestion(
            cropRect = android.graphics.RectF(0f, 0f, 1f, 1f),
            nimaScore = 6f,
            compositionScore = CompositionScore(ruleOfThirds = 0.6f),
            aspectLabel = "4:3",
            subjectSafety = safety,
        )

        val safe = suggestion(1f)
        val cutFace = suggestion(SubjectProtection.FACE_TRUNCATION_PENALTY)
        assertTrue(cutFace.finalScore < safe.finalScore)
        // 系数只做等比缩放:两个好候选之间的相对关系不受影响
        val better = suggestion(1f).copy(compositionScore = CompositionScore(ruleOfThirds = 0.9f))
        assertTrue(better.finalScore > safe.finalScore)
    }

    // ---------- 主体保留率:把"贴边"与"真的被切"分开 ----------

    private val maskSize = 16

    /** 生成 mask:给定归一化矩形内为 1,其余 0。 */
    private fun maskWithRect(l: Float, t: Float, r: Float, b: Float): FloatArray {
        val m = FloatArray(maskSize * maskSize)
        for (y in 0 until maskSize) {
            val cy = (y + 0.5f) / maskSize
            for (x in 0 until maskSize) {
                val cx = (x + 0.5f) / maskSize
                if (cx >= l && cx < r && cy >= t && cy < b) m[y * maskSize + x] = 1f
            }
        }
        return m
    }

    @Test
    fun retentionIsOneWhenSubjectTouchingCropEdgeButIntact() {
        // 主体顶到裁剪边缘、但完整在框内 —— 旧口径(边界带占比)会误判成"裁掉了主体",
        // 保留率口径必须给出 1(不罚)
        val mask = maskWithRect(0.05f, 0.05f, 0.95f, 0.95f)
        val retention = SubjectProtection.subjectRetention(
            mask, maskSize, 0.05f, 0.05f, 0.95f, 0.95f,
        )
        assertEquals(1f, retention, 1e-4f)
        assertEquals(1f, SubjectProtection.retentionPenalty(retention), 1e-4f)
    }

    @Test
    fun retentionDropsWhenSubjectIsActuallyCut() {
        // 主体铺满全图,只取左半边 → 丢掉一半质量
        val mask = maskWithRect(0f, 0f, 1f, 1f)
        val retention = SubjectProtection.subjectRetention(mask, maskSize, 0f, 0f, 0.5f, 1f)
        assertEquals(0.5f, retention, 0.02f)
        assertTrue(SubjectProtection.retentionPenalty(retention) < 1f)
    }

    @Test
    fun retentionZeroWhenSubjectExcludedEntirely() {
        val mask = maskWithRect(0f, 0f, 0.4f, 1f)
        val retention = SubjectProtection.subjectRetention(mask, maskSize, 0.6f, 0f, 1f, 1f)
        assertEquals(0f, retention, 1e-4f)
        // 完全排除只降到保守下限,不足以颠倒明显差异
        assertEquals(
            SubjectProtection.RETENTION_PENALTY_FLOOR,
            SubjectProtection.retentionPenalty(retention), 1e-4f,
        )
    }

    @Test
    fun retentionIsNeutralWithoutMask() {
        assertEquals(1f, SubjectProtection.subjectRetention(null, 0, 0f, 0f, 1f, 1f), 0f)
        assertEquals(1f, SubjectProtection.subjectRetention(FloatArray(4), 2, 0f, 0f, 1f, 1f), 0f)
        // 形状不符(size 大于数组)也不能崩,按"无证据"处理
        assertEquals(1f, SubjectProtection.subjectRetention(FloatArray(4), 4, 0f, 0f, 1f, 1f), 0f)
    }

    // ---------- 多人照:任何一张脸被切都算硬伤 ----------

    private fun box(l: Float, t: Float, r: Float, b: Float) = floatArrayOf(l, t, r, b)

    @Test
    fun groupPhotoProtectsEveryFaceNotJustMain() {
        // 主脸完整,但画面右侧还有一张脸被裁掉一半
        val faces = listOf(box(0.30f, 0.30f, 0.45f, 0.50f), box(0.80f, 0.30f, 0.95f, 0.50f))
        // 取左半幅:主脸完整、右脸被切
        val penalty = SubjectProtection.worstFaceTruncationPenalty(faces, 0f, 0f, 0.85f, 1f)
        assertEquals(SubjectProtection.FACE_TRUNCATION_PENALTY, penalty, 0f)
    }

    @Test
    fun groupPhotoAllFacesInsideNoPenalty() {
        val faces = listOf(box(0.20f, 0.30f, 0.35f, 0.50f), box(0.60f, 0.30f, 0.75f, 0.50f))
        assertEquals(1f, SubjectProtection.worstFaceTruncationPenalty(faces, 0f, 0f, 1f, 1f), 0f)
    }

    @Test
    fun emptyFaceListAndMalformedBoxesAreNeutral() {
        assertEquals(1f, SubjectProtection.worstFaceTruncationPenalty(emptyList(), 0f, 0f, 1f, 1f), 0f)
        assertEquals(1f, SubjectProtection.worstFaceTruncationPenalty(listOf(FloatArray(2)), 0f, 0f, 1f, 1f), 0f)
    }

    // ---------- 关节禁区:下边缘别落在中国人的脖子/膝盖上 ----------
    // 脸高 0.2(≥ NECK_MIN_FACE_HEIGHT),下巴在 0.50

    private fun neck(cropBottom: Float) = SubjectProtection.neckCutPenalty(
        faceL, faceT, faceR, faceB, 0f, 0f, 1f, cropBottom,
    )

    @Test
    fun neckCutFiresJustBelowChin() {
        // 下巴下方 0.02(10% 脸高)= 窗户中心,罚到最深
        assertEquals(SubjectProtection.NECK_CUT_PENALTY, neck(0.52f), 1e-4f)
        // 脖子中段(下巴下方 30% 脸高)仍在窗内但已减弱,不该是满额
        val mid = neck(0.56f)
        assertTrue(mid > SubjectProtection.NECK_CUT_PENALTY && mid < 1f)
    }

    @Test
    fun neckCutFadesOutAtChestAndAtJaw() {
        // 下巴下方 45% 脸高之外是胸口 —— 常规半身构图,不罚
        assertEquals(1f, neck(0.60f), 1e-4f)
        assertEquals(1f, neck(0.80f), 1e-4f)
        // 下巴以上 25% 脸高之外属于"脸被切",归 faceTruncationPenalty 管,这里不罚
        assertEquals(1f, neck(0.40f), 1e-4f)
    }

    @Test
    fun neckCutIgnoresSmallFacesAndPeopleOutsideFrame() {
        // 脸高 0.05 < 6% 画面高:人群里的小脸,不判脖子(否则任意裁剪都会中招)
        assertEquals(1f, SubjectProtection.neckCutPenalty(
            0.40f, 0.40f, 0.46f, 0.45f, 0f, 0f, 1f, 0.42f,
        ), 0f)
        // 人在框外(裁剪只取右侧风光)
        assertEquals(1f, SubjectProtection.neckCutPenalty(
            faceL, faceT, faceR, faceB, 0.7f, 0f, 1f, 0.52f,
        ), 0f)
    }

    @Test
    fun neckCutSkipsWhenHeadSitsAboveTheCrop() {
        // 裁剪只取胸口以下(cropTop 已越过下巴):框里根本没有脖子,
        // 不能因为"下边缘数值恰好落在脖子窗里"就罚
        assertEquals(1f, SubjectProtection.neckCutPenalty(
            faceL, faceT, faceR, faceB, 0f, 0.51f, 1f, 0.52f,
        ), 0f)
    }

    @Test
    fun kneeCutFiresOnlyWhenBodyIsTallEnough() {
        // 全身:主体框高 0.90,脸高 0.15 → 比值 6.0 ≥ 4.5
        val body = floatArrayOf(0.20f, 0.05f, 0.80f, 0.95f)
        // 身高的 74%(膝盖)处 → 最深罚
        val kneeY = 0.05f + 0.74f * 0.90f
        assertEquals(
            SubjectProtection.KNEE_CUT_PENALTY,
            SubjectProtection.kneeCutPenalty(0.15f, body, 0f, 1f, kneeY), 1e-3f,
        )
        // 大腿中段(身高 50%)→ 不罚
        assertEquals(
            1f, SubjectProtection.kneeCutPenalty(0.15f, body, 0f, 1f, 0.05f + 0.50f * 0.90f), 1e-4f,
        )
    }

    @Test
    fun kneeCutSkipsHeadshotBecauseKneesAreNotInFrame() {
        // 脸高 0.30,主体框高 0.90 → 比值 3.0 < 4.5:大概只是半身,膝盖不在画面里
        val body = floatArrayOf(0.20f, 0.05f, 0.80f, 0.95f)
        assertEquals(
            1f, SubjectProtection.kneeCutPenalty(0.30f, body, 0f, 1f, 0.72f), 1e-4f,
        )
        // 没有 mask(无主体框)也不罚
        assertEquals(1f, SubjectProtection.kneeCutPenalty(0.15f, null, 0f, 1f, 0.72f), 1e-4f)
    }

    @Test
    fun jointCutTakesWorstSingleOffenseInsteadOfMultiplying() {        // 两张脸:左边脖子中刀,右边完整在框外远处
        val faces = listOf(box(0.40f, 0.30f, 0.60f, 0.50f), box(0.05f, 0.06f, 0.14f, 0.14f))
        val p = SubjectProtection.jointCutPenalty(faces, null, 0f, 0f, 1f, 0.52f)
        assertEquals(SubjectProtection.NECK_CUT_PENALTY, p, 1e-4f)
    }

    // ---------- 薄片切割:切走 1%~8% 比"整块不要"更刺眼 ----------

    @Test
    fun sliverCutIsPenalizedHarderThanFullExclusion() {
        val excluded = SubjectProtection.retentionPenalty(0f)
        val sliver = SubjectProtection.retentionPenalty(0.04f)   // 凹口底部(4% 质量被切)
        assertTrue(sliver < excluded)
        // 已压到地板附近(当前参数下凹口底 ≈ 0.871,地板是安全网)
        assertTrue(sliver >= SubjectProtection.EDGE_CUT_MIN_PENALTY)
        assertTrue(sliver <= SubjectProtection.EDGE_CUT_MIN_PENALTY + 0.02f)
        // 切掉 25% 反而比切掉 4% 罚得轻 —— 这是刻意设计的非单调
        assertTrue(SubjectProtection.retentionPenalty(0.25f) > sliver)
    }

    /**
     * 幅度上限:保留率罚单条候选最多只能吃掉 **5%** 的 finalScore。
     *
     * 这条断言是防"平局打破器退化成否决器"的闸门。`finalScore = base × subjectSafety`,
     * `base` 实测 0.50~0.55,而候选之间决定胜负的改善量只有 0.015~0.03。5% 上限对应
     * `0.52 × 0.05 ≈ 0.026`,与决胜边距同量级;一旦超过,这条"轻微罚"就会开始颠倒
     * 真实排序(旧值 0.85 是 15%,即 0.078,是边距的 4 倍,真机上压掉了 65% 的候选)。
     * 当前值 0.97 → 影响 0.016;叠加凹口底 0.871 → 合计约 0.067 / 12.9%。
     *
     * 改这个常量前请先读 [SubjectProtection.RETENTION_PENALTY_FLOOR] 的注释。
     */
    @Test
    fun retentionPenaltyStaysWithinTieBreakMagnitude() {
        val maxDrop = 1f - SubjectProtection.RETENTION_PENALTY_FLOOR
        assertTrue("maxDrop=$maxDrop 超过 5%,已从'打破平局'退化为'否决'", maxDrop <= 0.05f)
        // 但仍必须真的有一点罚:完全没罚等于废掉这条规则(方向也要守住)
        assertTrue(maxDrop >= 0.005f)
        // 凹口底同样要在同一量级内:它最多再压 10 个百分点
        assertTrue(SubjectProtection.EDGE_CUT_DEPTH <= 0.12f)
    }

    @Test
    fun sliverNotchIsContinuousSoMaskQuantizationCannotFlipIt() {
        // 凹口两端必须与线性线相接:1 格 mask(≈0.1%)之差不能换掉 30 个百分点
        val band = SubjectProtection.EDGE_CUT_BAND
        assertEquals(
            SubjectProtection.retentionPenalty(band + 1e-4f),
            SubjectProtection.retentionPenalty(band - 1e-4f), 2e-3f,
        )
        assertEquals(
            SubjectProtection.retentionPenalty(0f),
            SubjectProtection.retentionPenalty(0.001f), 2e-2f,
        )
    }

    // ---------- 总入口:最重硬伤 × 保留率 ----------

    @Test
    fun subjectSafetyIsNeutralOnCleanFullFrameCrop() {
        assertEquals(1f, SubjectProtection.subjectSafety(emptyList(), null, 0, 0f, 0f, 1f, 1f), 0f)
        assertEquals(1f, SubjectProtection.subjectSafety(
            listOf(box(faceL, faceT, faceR, faceB)), null, 0, 0f, 0f, 1f, 1f,
        ), 0f)
    }

    @Test
    fun subjectSafetyAppliesNeckPenaltyToIntactFace() {
        val faces = listOf(box(faceL, faceT, faceR, faceB))
        val safety = SubjectProtection.subjectSafety(faces, null, 0, 0f, 0f, 1f, 0.52f)
        assertEquals(SubjectProtection.NECK_CUT_PENALTY, safety, 1e-4f)
    }

    @Test
    fun subjectSafetyDoesNotStackTruncationAndNeckOnSameFace() {
        // 下边缘切掉脸的下 20%:截断罚 0.85,脖子窗也响(略小于 0.85)→ 取最重的一处
        val faces = listOf(box(faceL, faceT, faceR, faceB))
        val safety = SubjectProtection.subjectSafety(faces, null, 0, 0f, 0f, 1f, 0.46f)
        assertEquals(SubjectProtection.FACE_TRUNCATION_PENALTY, safety, 1e-4f)
    }

    @Test
    fun subjectBoundsIgnoresSoftMaskEdge() {
        // 实心主体在 [4..9]×[4..9],另有一个 0.05 的软边噪声点在角上
        val m = maskWithRect(0.25f, 0.25f, 0.625f, 0.625f)
        m[0] = 0.05f
        val b = SubjectProtection.subjectBounds(m, maskSize)!!
        assertEquals(0.25f, b[0], 1e-4f)
        assertEquals(0.25f, b[1], 1e-4f)
        assertEquals(0.625f, b[2], 1e-4f)
        assertEquals(0.625f, b[3], 1e-4f)
        // 没有 mask / 尺寸不符 → null(不给无证据的判断)
        assertNull(SubjectProtection.subjectBounds(null, maskSize))
        assertNull(SubjectProtection.subjectBounds(FloatArray(4), maskSize))
        // 质量不足(几乎是空 mask)→ null
        assertNull(SubjectProtection.subjectBounds(FloatArray(maskSize * maskSize), maskSize))
    }

    // ---------- mask 可信度:没有可信证据就不评判裁剪 ----------

    @Test
    fun maskSpanningNearlyFullWidthIsNotTrusted() {
        // 真机实测形态(24031PN0DC):u2netp 把书桌和显示器也算成主体,
        // 主体框横跨 90% 画面宽 —— 此时"保留率"实际在衡量"有没有留住桌子"
        val m = maskWithRect(0f, 0.156f, 0.906f, 0.625f)
        val b = SubjectProtection.subjectBounds(m, maskSize)!!
        assertTrue(b[2] - b[0] >= SubjectProtection.MASK_TRUST_MAX_WIDTH)
        assertFalse(SubjectProtection.maskTrustworthy(m, maskSize, b))
    }

    @Test
    fun sparseMaskInsideWideBoxIsNotTrusted() {
        // 框不小但框里大部分是空的:散点 mask,填充率远低于下限
        val m = FloatArray(maskSize * maskSize)
        val cells = listOf(2 to 2, 13 to 3, 7 to 8, 4 to 13, 13 to 12, 8 to 5)
        for ((x, y) in cells) m[y * maskSize + x] = 1f
        val b = SubjectProtection.subjectBounds(m, maskSize)!!
        assertTrue(b[2] - b[0] < SubjectProtection.MASK_TRUST_MAX_WIDTH)
        assertFalse(SubjectProtection.maskTrustworthy(m, maskSize, b))
    }

    @Test
    fun compactDenseMaskIsTrusted() {
        val m = maskWithRect(0.25f, 0.25f, 0.625f, 0.625f)
        assertTrue(SubjectProtection.maskTrustworthy(m, maskSize))
        // 无 mask / 尺寸不符 → 不可信(而不是"可信且不罚",语义要分清)
        assertFalse(SubjectProtection.maskTrustworthy(null, maskSize))
        assertFalse(SubjectProtection.maskTrustworthy(FloatArray(4), maskSize))
    }

    @Test
    fun untrustedMaskSkipsRetentionPenaltyEntirely() {
        // 满幅主体框:裁掉右半边本会让保留率降到 0.5、罚到 0.985;
        // 但 mask 不可信 → 完全跳过,总入口只剩硬伤项(这里无脸 → 1.0)
        val m = maskWithRect(0f, 0f, 1f, 1f)
        assertTrue(SubjectProtection.subjectRetention(m, maskSize, 0f, 0f, 0.5f, 1f) < 0.9f)
        assertEquals(
            1f,
            SubjectProtection.subjectSafety(emptyList(), m, maskSize, 0f, 0f, 0.5f, 1f),
            1e-4f,
        )
    }

    @Test
    fun trustedMaskStillAppliesRetentionPenalty() {
        // 紧凑 mask 要照常罚:证明闸门只拦"不可信",没有把规则废掉
        val m = maskWithRect(0.10f, 0.10f, 0.70f, 0.70f)
        assertTrue(SubjectProtection.maskTrustworthy(m, maskSize))
        val safety = SubjectProtection.subjectSafety(emptyList(), m, maskSize, 0f, 0f, 0.40f, 1f)
        assertTrue("紧凑 mask 裁掉 60% 宽度应受罚,实际 $safety", safety < 1f)
        assertTrue(safety >= SubjectProtection.RETENTION_PENALTY_FLOOR - 1e-4f)
    }

    // ---------- 解剖学包络(规划 §1.2):不换模型净化被背景污染的人像 mask ----------

    /** vc183 真机那张室内坐姿人像的实测形态:mask 横跨 90% 画幅,纵向只到腰部。 */
    private fun pollutedSittingPortraitMask(): FloatArray {
        val m = FloatArray(maskSize * maskSize)
        for (y in 0 until maskSize) {
            val cy = (y + 0.5f) / maskSize
            for (x in 0 until maskSize) {
                val cx = (x + 0.5f) / maskSize
                // 整条"人 + 书桌 + 显示器"的横带:0.156 ~ 0.625
                if (cy >= 0.156f && cy < 0.625f) m[y * maskSize + x] = 1f
            }
        }
        return m
    }

    /** 在给定列/行窗口内取 mask 均值(只统计窗口内的格子)。 */
    private fun meanMaskValue(
        m: FloatArray, l: Float, r: Float, top: Float = 0f, bottom: Float = 1f,
    ): Float {
        var sum = 0f
        var n = 0
        for (y in 0 until maskSize) {
            val cy = (y + 0.5f) / maskSize
            if (cy < top || cy >= bottom) continue
            for (x in 0 until maskSize) {
                val cx = (x + 0.5f) / maskSize
                if (cx < l || cx >= r) continue
                sum += m[y * maskSize + x]
                n++
            }
        }
        return if (n == 0) 0f else sum / n
    }

    @Test
    fun envelopeSuppressesDeskOnBothSidesOfFace() {
        // 脸在画面中央(宽 0.12):净化后左右两侧的"书桌/显示器"必须被压到 0.5 以下
        val face = floatArrayOf(0.44f, 0.20f, 0.56f, 0.36f)
        val raw = pollutedSittingPortraitMask()
        val clean = SubjectProtection.anatomicalEnvelope(raw, maskSize, listOf(face))
        assertTrue("被污染的人像必须触发净化", clean != null)

        val before = SubjectProtection.subjectBounds(raw, maskSize)!!
        val after = SubjectProtection.subjectBounds(clean!!, maskSize)!!
        assertTrue(
            "净化前应横跨近满幅,实际 ${before[2] - before[0]}",
            before[2] - before[0] > 0.85f,
        )
        assertTrue("净化后主体框必须收敛,实际 ${after[2] - after[0]}", after[2] - after[0] < 0.70f)
        assertTrue(
            "主体框左缘不得再贴 0(桌面被错误保留),实际 ${after[0]}",
            after[0] > 0.02f,
        )
        // 脸所在的一列必须几乎无损保留(只在 mask 横带内比较)
        assertEquals(1f, meanMaskValue(clean, 0.44f, 0.56f, 0.156f, 0.625f), 1e-3f)
        // 画面两端(书桌/显示器)必须接近 0
        assertTrue(meanMaskValue(clean, 0.90f, 0.99f, 0.156f, 0.625f) < 0.05f)
        assertTrue(meanMaskValue(clean, 0.01f, 0.10f, 0.156f, 0.625f) < 0.05f)
    }

    @Test
    fun envelopeIsNotAppliedWithoutSubjectLevelFace() {
        val raw = pollutedSittingPortraitMask()
        // 没有脸 / 脸太小(人群、街拍、风光)→ 不做任何净化,返回 null
        assertNull(SubjectProtection.anatomicalEnvelope(raw, maskSize, emptyList()))
        assertNull(
            SubjectProtection.anatomicalEnvelope(
                raw, maskSize, listOf(floatArrayOf(0.5f, 0.3f, 0.53f, 0.33f)),
            )
        )
        // null mask / 尺寸不符同样不适用
        assertNull(SubjectProtection.anatomicalEnvelope(null, maskSize, emptyList()))
        assertNull(SubjectProtection.anatomicalEnvelope(FloatArray(4), maskSize, emptyList()))
    }

    @Test
    fun envelopeLeavesCleanPortraitUntouched() {
        // 紧凑人像(框只覆盖真人):一个像素都不用改 → 返回 null,不白拷数组
        val tight = maskWithRect(0.30f, 0.18f, 0.52f, 0.70f)
        val face = floatArrayOf(0.36f, 0.20f, 0.46f, 0.32f)
        assertNull(SubjectProtection.anatomicalEnvelope(tight, maskSize, listOf(face)))
        // safetyMask 此时应原样返回同一引用
        assertTrue(SubjectProtection.safetyMask(tight, maskSize, listOf(face)) === tight)
    }

    @Test
    fun envelopeClippingAboveHeadRemovesCeilingClutter() {
        // mask 比脸顶高出 1 个脸高(吊灯/画框):脸顶上方 0.35 脸高以外必须清零
        val m = FloatArray(maskSize * maskSize)
        for (y in 0 until maskSize) {
            val cy = (y + 0.5f) / maskSize
            if (cy < 0.80f) for (x in 0 until maskSize) m[y * maskSize + x] = 1f
        }
        val face = floatArrayOf(0.42f, 0.40f, 0.58f, 0.52f)   // 脸高 0.12
        val clean = SubjectProtection.anatomicalEnvelope(m, maskSize, listOf(face))!!
        val top = SubjectProtection.subjectBounds(clean, maskSize)!![1]
        // 脸顶 0.40 − 0.35×0.12 = 0.358 → 净化后主体框顶不应高于这个值太多(留一格量化)
        assertTrue("主体框顶 $top 仍停留在头顶之上", top > 0.30f)
    }

    @Test
    fun envelopeMultiFaceUsesMaxNotSum() {
        // 合照:两个等大脸分居左右,外加头顶以上的"吊灯"污染(用来触发净化)。
        // 关键语义是**逐点取最大值**而不是"取主脸":否则只有一个人被保留,
        // 另一个人会在裁掉时被误记成"切主体"。
        val m = FloatArray(maskSize * maskSize)
        for (y in 0 until maskSize) {
            val cy = (y + 0.5f) / maskSize
            for (x in 0 until maskSize) {
                val cx = (x + 0.5f) / maskSize
                if (cy < 0.10f) { m[y * maskSize + x] = 1f; continue }   // 天花板污染
                if (cy >= 0.20f && cy < 0.80f &&
                    ((cx >= 0.12f && cx < 0.42f) || (cx >= 0.58f && cx < 0.88f))
                ) m[y * maskSize + x] = 1f
            }
        }
        val left = floatArrayOf(0.20f, 0.22f, 0.32f, 0.36f)
        val right = floatArrayOf(0.68f, 0.22f, 0.78f, 0.36f)

        val both = SubjectProtection.anatomicalEnvelope(m, maskSize, listOf(left, right))
        assertTrue("多脸包络必须生效", both != null)
        assertTrue("左侧人物被误删", meanMaskValue(both!!, 0.16f, 0.38f, 0.20f, 0.80f) > 0.5f)
        assertTrue("右侧人物被误删", meanMaskValue(both, 0.62f, 0.84f, 0.20f, 0.80f) > 0.5f)
        // 头顶以上污染被削掉
        assertEquals(0f, meanMaskValue(both, 0f, 1f, 0f, 0.10f), 1e-4f)

        // 对照:只给主脸(左)时,右侧那个人在包络外 → 被压到 0.5 以下。
        // 这条对照正是"取主脸 vs 取最大值"的分水岭。
        val onlyLeft = SubjectProtection.anatomicalEnvelope(m, maskSize, listOf(left))!!
        assertTrue(
            "单脸包络本应压掉旁人,实际 ${meanMaskValue(onlyLeft, 0.62f, 0.84f, 0.20f, 0.80f)}",
            meanMaskValue(onlyLeft, 0.62f, 0.84f, 0.20f, 0.80f) < 0.5f,
        )
    }

    @Test
    fun envelopeIgnoresImplausiblyWideFaceBox() {
        // 真机实测:ML Kit 在一张半身人像上给出宽 66% 的错框。若拿它推肩宽,
        // 包络半径 1.2 倍画面宽 = 什么都没拦(静默失效);更坏的情况是错框偏离
        // 真人,包络会以错误中心去掐主体。超尺寸脸框必须**不参与**包络。
        val raw = pollutedSittingPortraitMask()
        val bogus = floatArrayOf(0.163f, 0.200f, 0.829f, 0.658f)
        assertNull(SubjectProtection.anatomicalEnvelope(raw, maskSize, listOf(bogus)))
        // 同样这张错框也不能拖累一个正常脸:正常脸仍然要能净化
        val good = floatArrayOf(0.44f, 0.20f, 0.56f, 0.36f)
        assertTrue(
            SubjectProtection.anatomicalEnvelope(raw, maskSize, listOf(bogus, good)) != null
        )
    }

    @Test
    fun envelopeRestoresMaskTrustForPollutedPortrait() {
        // 这是包络要救的核心场景:被污染的 mask 本身"不可信"→ 保留率罚整条跳过;
        // 净化后回到可信区间 → 保留率重新参与(且只剩真人那部分)
        val raw = pollutedSittingPortraitMask()
        assertFalse(SubjectProtection.maskTrustworthy(raw, maskSize))
        val face = floatArrayOf(0.22f, 0.20f, 0.34f, 0.36f)
        val clean = SubjectProtection.anatomicalEnvelope(raw, maskSize, listOf(face))!!
        assertTrue(SubjectProtection.maskTrustworthy(clean, maskSize))
    }
}
