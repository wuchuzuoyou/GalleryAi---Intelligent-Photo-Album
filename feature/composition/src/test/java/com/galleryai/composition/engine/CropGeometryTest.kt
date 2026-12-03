package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 几何纯函数回归。三个用例都对应真实踩过的缺陷,不是凭空构造:
 * 交并比的包含关系、mask 采样漏乘裁剪宽高、画幅标签漏原图宽高比。
 */
class CropGeometryTest {

    private val eps = 1e-4f

    // ---------- iou ----------

    @Test
    fun iou_identicalBoxes_isOne() {
        val v = CropGeometry.iou(0.1f, 0.1f, 0.9f, 0.9f, 0.1f, 0.1f, 0.9f, 0.9f)
        assertEquals(1f, v, eps)
    }

    @Test
    fun iou_containment_usesRealIntersection() {
        // 全幅框 vs 中央 80% 框:真实 IoU = 0.8*0.8 = 0.64。
        // 旧式交集公式 ((a.right-b.left) 对 (b.right-a.left) 取小)会得 0.975904,
        // 超过 0.95 的"几乎相同"阈值,把 AI 视角的有效方案误当重复丢掉。
        val v = CropGeometry.iou(0f, 0f, 1f, 1f, 0.1f, 0.1f, 0.9f, 0.9f)
        assertEquals(0.64f, v, eps)
        assertTrue("包含关系不得被判为高度重复", v < 0.95f)
    }

    @Test
    fun iou_isSymmetric() {
        val a = CropGeometry.iou(0f, 0f, 1f, 1f, 0.1f, 0.1f, 0.9f, 0.9f)
        val b = CropGeometry.iou(0.1f, 0.1f, 0.9f, 0.9f, 0f, 0f, 1f, 1f)
        assertEquals(a, b, eps)
    }

    @Test
    fun iou_disjointAndTouching_isZero() {
        assertEquals(0f, CropGeometry.iou(0f, 0f, 0.3f, 0.3f, 0.5f, 0.5f, 1f, 1f), eps)
        // 仅贴边(无重叠面积)也算 0
        assertEquals(0f, CropGeometry.iou(0f, 0f, 0.5f, 0.5f, 0.5f, 0.5f, 1f, 1f), eps)
    }

    @Test
    fun iou_partialOverlap_matchesHandComputed() {
        // [0,0,0.5,0.5] 与 [0.25,0.25,0.75,0.75]:交 0.25*0.25=0.0625,并 0.25+0.25-0.0625=0.4375
        assertEquals(0.0625f / 0.4375f, CropGeometry.iou(0f, 0f, 0.5f, 0.5f, 0.25f, 0.25f, 0.75f, 0.75f), eps)
    }

    // ---------- cropLocalToSource ----------

    @Test
    fun cropLocalToSource_scalesByCropSize() {
        // left=0.2、width=0.6、u=0.5 → 0.5(漏乘宽高会得 0.7,已跑到裁剪框右半之外)
        val p = CropGeometry.cropLocalToSource(0.2f, 0.1f, 0.6f, 0.4f, 0.5f, 0.5f)
        assertEquals(0.5f, p[0], eps)
        assertEquals(0.3f, p[1], eps)
    }

    @Test
    fun cropLocalToSource_fullFrameIsIdentity() {
        val p = CropGeometry.cropLocalToSource(0f, 0f, 1f, 1f, 0.3f, 0.75f)
        assertEquals(0.3f, p[0], eps)
        assertEquals(0.75f, p[1], eps)
    }

    @Test
    fun cropLocalToSource_mapsCornersToCropBounds() {
        val tl = CropGeometry.cropLocalToSource(0.2f, 0.1f, 0.6f, 0.4f, 0f, 0f)
        val br = CropGeometry.cropLocalToSource(0.2f, 0.1f, 0.6f, 0.4f, 1f, 1f)
        assertEquals(0.2f, tl[0], eps)
        assertEquals(0.1f, tl[1], eps)
        assertEquals(0.8f, br[0], eps)
        assertEquals(0.5f, br[1], eps)
    }

    // ---------- pixelAspectRatio / aspectLabelOfRatio ----------

    @Test
    fun pixelAspectRatio_usesImageDimensions() {
        // 4000×3000 等比保留中央 80%:归一化宽高都是 0.8(比值 1.0 → 会被错标成 1:1),
        // 真实比例仍是 4:3
        val r = CropGeometry.pixelAspectRatio(0.1f, 0.1f, 0.9f, 0.9f, 4000, 3000)
        assertEquals(4f / 3f, r, eps)
    }

    @Test
    fun pixelAspectRatio_squareImageMatchesNormalizedRatio() {
        val r = CropGeometry.pixelAspectRatio(0f, 0f, 0.5f, 0.5f, 2000, 2000)
        assertEquals(1f, r, eps)
    }

    @Test
    fun aspectLabel_knownRatiosAndFallback() {
        assertEquals("4:3", CropGeometry.aspectLabelOfRatio(4000f / 3000f))
        assertEquals("1:1", CropGeometry.aspectLabelOfRatio(1f))
        assertEquals("16:9", CropGeometry.aspectLabelOfRatio(16f / 9f))
        assertEquals("9:16", CropGeometry.aspectLabelOfRatio(9f / 16f))
        // 非标准比例给出数值标签
        assertEquals("2.4:1", CropGeometry.aspectLabelOfRatio(2.4f))
    }
}
