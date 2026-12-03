package com.galleryai.composition.ranking

import com.galleryai.composition.api.NormalizedRect
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardConstraintFilterTest {

    @Test
    fun enforcesPixelReserveOn12MpAndUnlocksTightCropOn50MpOrRaw() {
        val standard12Mp = SourceImageMeta(4000, 3000, isRaw = false)
        val high50Mp = SourceImageMeta(8192, 6144, isRaw = false)
        val raw12Mp = SourceImageMeta(4000, 3000, isRaw = true)

        // 裁出宽 0.40 × 高 0.40 -> 在 4000×3000 上短边只有 1200px (< 1500px)
        val tightCrop = NormalizedRect(0.3f, 0.3f, 0.7f, 0.7f)
        assertFalse(HardConstraintFilter.meetsPixelReserve(tightCrop, standard12Mp))
        assertTrue(HardConstraintFilter.meetsPixelReserve(tightCrop, high50Mp))
        assertTrue(HardConstraintFilter.meetsPixelReserve(tightCrop, raw12Mp))

        // 裁出 0.60 × 0.60 -> 4000×3000 短边 1800px (>= 1500px)
        val safeCrop = NormalizedRect(0.2f, 0.2f, 0.8f, 0.8f)
        assertTrue(HardConstraintFilter.meetsPixelReserve(safeCrop, standard12Mp))
    }

    @Test
    fun rewardsLeadRoomInGazeDirectionAndPenalizesFacingWall() {
        val faceRightLooking = NormalizedRect(0.45f, 0.25f, 0.55f, 0.40f)
        // 右边留白 0.35 > 左边留白 0.15 * 1.35
        val goodCrop = NormalizedRect(0.30f, 0.10f, 0.90f, 0.90f)
        val bonus = HardConstraintFilter.leadRoomAdjustment(goodCrop, faceRightLooking, facingDir = +1)
        assertTrue("Expected positive lead room bonus, was $bonus", bonus > 0f)

        // 面壁裁切：面朝右侧却右边缘贴死 0.03，背面留白 0.25
        val wallCrop = NormalizedRect(0.20f, 0.10f, 0.58f, 0.90f)
        val penalty = HardConstraintFilter.leadRoomAdjustment(wallCrop, faceRightLooking, facingDir = +1)
        assertTrue("Expected negative penalty for wall crop, was $penalty", penalty < 0f)
    }

    @Test
    fun skeletonGuardPenalizesKneeChopAndAllowsMidThighSafeCrop() {
        val pts = MutableList(17) { 0.5f to 0.5f }
        pts[0] = 0.5f to 0.18f // nose
        pts[5] = 0.42f to 0.30f; pts[6] = 0.58f to 0.30f // shoulders
        pts[11] = 0.44f to 0.52f; pts[12] = 0.56f to 0.52f // hips
        pts[13] = 0.44f to 0.72f; pts[14] = 0.56f to 0.72f // knees
        pts[15] = 0.44f to 0.92f; pts[16] = 0.56f to 0.92f // ankles
        val confs = FloatArray(17) { 0.9f }
        val pose = PoseKeypoints17(pts, confs)

        // 底边正好切在膝盖 0.72 附近
        val kneeChop = NormalizedRect(0.2f, 0.08f, 0.8f, 0.725f)
        assertTrue(HardConstraintFilter.evaluateSkeletonSafety(kneeChop, pose) < 0.7f)

        // 底边落在七分身大腿中段 0.62（避开膝盖 0.72 与胯 0.52）
        val safeSevenTenths = NormalizedRect(0.2f, 0.08f, 0.8f, 0.62f)
        assertTrue(HardConstraintFilter.evaluateSkeletonSafety(safeSevenTenths, pose) == 1.0f)
    }
}
