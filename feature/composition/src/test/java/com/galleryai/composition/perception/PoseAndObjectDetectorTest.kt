package com.galleryai.composition.perception

import com.galleryai.composition.api.NormalizedRect
import com.galleryai.composition.ranking.DetectedPerson
import com.galleryai.composition.ranking.HardConstraintFilter
import com.galleryai.composition.ranking.PoseKeypoints17
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PoseAndObjectDetectorTest {

    @Test
    fun `computeLetterbox preserves aspect ratio inside 384 square`() {
        val lb = YoloPoseDecoder.computeLetterbox(1200, 600, 384)
        assertEquals(384, lb.scaledW)
        assertEquals(192, lb.scaledH)
        assertEquals(0f, lb.padX, 0.01f)
        assertEquals(96f, lb.padY, 0.01f)
    }

    @Test
    fun `decodeOutput applies inverse letterbox and NMS suppression`() {
        val lb = YoloPoseDecoder.computeLetterbox(1200, 600, 384)
        val numAnchors = 4
        val arr = FloatArray(56 * numAnchors)

        // Anchor 0 (high conf): centered at (192, 192), box 192x96 in 384 space => full frame centered 0.5x0.5
        arr[0 * numAnchors + 0] = 192f
        arr[1 * numAnchors + 0] = 192f
        arr[2 * numAnchors + 0] = 192f
        arr[3 * numAnchors + 0] = 96f
        arr[4 * numAnchors + 0] = 0.88f
        // Nose keypoint at center (192, 192) => norm (0.5, 0.5)
        arr[5 * numAnchors + 0] = 192f
        arr[6 * numAnchors + 0] = 192f
        arr[7 * numAnchors + 0] = 0.92f

        // Anchor 1 (overlapping duplicate of Anchor 0 with lower conf -> should be suppressed by NMS)
        arr[0 * numAnchors + 1] = 195f
        arr[1 * numAnchors + 1] = 192f
        arr[2 * numAnchors + 1] = 190f
        arr[3 * numAnchors + 1] = 94f
        arr[4 * numAnchors + 1] = 0.62f

        // Anchor 2 (far right person, non-overlapping -> kept)
        arr[0 * numAnchors + 2] = 340f
        arr[1 * numAnchors + 2] = 192f
        arr[2 * numAnchors + 2] = 40f
        arr[3 * numAnchors + 2] = 80f
        arr[4 * numAnchors + 2] = 0.71f

        // Anchor 3 (below conf threshold -> dropped)
        arr[4 * numAnchors + 3] = 0.15f

        val people = YoloPoseDecoder.decodeOutput(
            outputChannelsFirst = arr,
            numChannels = 56,
            numAnchors = numAnchors,
            letterbox = lb,
        )
        assertEquals(2, people.size)
        assertEquals(0.88f, people[0].confidence, 1e-4f)
        assertEquals(0.50f, people[0].pose.points[0].first, 0.01f)
        assertEquals(0.50f, people[0].pose.points[0].second, 0.01f)
    }

    @Test
    fun `evaluatePeopleSafety penalizes bystander half-cut but allows clean exclusion`() {
        val dummyPoints = List(17) { 0.5f to 0.5f }
        val dummyConfs = FloatArray(17) { 0.9f }
        val mainPerson = DetectedPerson(
            box = NormalizedRect(0.20f, 0.20f, 0.55f, 0.85f),
            confidence = 0.90f,
            pose = PoseKeypoints17(dummyPoints, dummyConfs),
        )
        val bystander = DetectedPerson(
            box = NormalizedRect(0.80f, 0.30f, 0.96f, 0.80f),
            confidence = 0.70f,
            pose = PoseKeypoints17(List(17) { 0.88f to 0.5f }, dummyConfs),
        )

        val cleanExcludeCrop = NormalizedRect(0.10f, 0.10f, 0.75f, 0.95f)
        val halfCutBystanderCrop = NormalizedRect(0.10f, 0.10f, 0.88f, 0.95f)

        val cleanScore = HardConstraintFilter.evaluatePeopleSafety(
            cleanExcludeCrop,
            listOf(mainPerson, bystander),
            subjectBox = mainPerson.box,
        )
        val cutScore = HardConstraintFilter.evaluatePeopleSafety(
            halfCutBystanderCrop,
            listOf(mainPerson, bystander),
            subjectBox = mainPerson.box,
        )
        assertTrue("Clean exclusion should pass safe: $cleanScore", cleanScore >= 0.99f)
        assertTrue("Half-cut bystander should be penalized: $cutScore", cutScore <= 0.65f)
    }

    @Test
    fun `inferFacingDir and inferHeadBox recover profile gaze from keypoints`() {
        // Side profile facing LEFT: nose at 0.40, only ear(3) visible at 0.48 -> nose < ear -> -1 (left)
        val ptsLeft = MutableList(17) { 0.45f to 0.50f }
        ptsLeft[0] = 0.40f to 0.25f
        ptsLeft[3] = 0.48f to 0.25f
        val confLeft = FloatArray(17) { 0f }
        confLeft[0] = 0.90f
        confLeft[3] = 0.85f
        val poseLeft = PoseKeypoints17(ptsLeft, confLeft)
        assertEquals(-1, YoloPoseDecoder.inferFacingDir(poseLeft))

        // Side profile facing RIGHT: nose at 0.56, only ear(4) visible at 0.48 -> nose > ear -> +1 (right)
        val ptsRight = MutableList(17) { 0.45f to 0.50f }
        ptsRight[0] = 0.56f to 0.25f
        ptsRight[4] = 0.48f to 0.25f
        val confRight = FloatArray(17) { 0f }
        confRight[0] = 0.90f
        confRight[4] = 0.85f
        val poseRight = PoseKeypoints17(ptsRight, confRight)
        assertEquals(1, YoloPoseDecoder.inferFacingDir(poseRight))

        val headBox = YoloPoseDecoder.inferHeadBox(
            poseRight,
            NormalizedRect(0.35f, 0.20f, 0.65f, 0.90f),
        )
        assertTrue("Head box should cover nose", headBox != null && headBox.left <= 0.48f && headBox.right >= 0.56f)
    }

    @Test
    fun `evaluatePeopleSafety flags tight head border-hug below 1_8 percent`() {
        val pts = MutableList(17) { 0.50f to 0.50f }
        pts[0] = 0.50f to 0.205f // nose near top border of crop
        val confs = FloatArray(17) { 0.90f }
        val person = DetectedPerson(
            box = NormalizedRect(0.35f, 0.18f, 0.65f, 0.85f),
            confidence = 0.92f,
            pose = PoseKeypoints17(pts, confs),
        )
        val tightTopCrop = NormalizedRect(0.20f, 0.195f, 0.80f, 0.90f) // nose top gap = 0.010 (< 0.018), height=0.705
        val safety = HardConstraintFilter.evaluatePeopleSafety(tightTopCrop, listOf(person), person.box)
        assertTrue("Head border hug should reduce safety <= 0.80: $safety", safety <= 0.80f)
    }
}
