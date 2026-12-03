package com.galleryai.composition.cloud

import com.galleryai.composition.ranking.HardConstraintFilter
import com.galleryai.composition.ranking.SourceImageMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroundingRefinerTest {

    @Test
    fun parsesYminXminYmaxXmaxFrom1000ScaleJson() {
        val raw = """
            {
              "primary_subject": [200, 300, 700, 600],
              "distractors": ["左侧反光灯牌", "边缘半个路人"],
              "recommended_crop": [120, 150, 880, 900],
              "reason": "保留建筑纵深同时切掉左侧灯牌"
            }
        """.trimIndent()
        val parsed = GroundingRefiner.parseGroundingJson(raw)
        assertNotNull(parsed)
        assertEquals(0.15f, parsed!!.recommendedCrop.left, 1e-4f)
        assertEquals(0.12f, parsed.recommendedCrop.top, 1e-4f)
        assertEquals(0.90f, parsed.recommendedCrop.right, 1e-4f)
        assertEquals(0.88f, parsed.recommendedCrop.bottom, 1e-4f)
        assertEquals(2, parsed.distractors.size)
    }

    @Test
    fun snapToStandardAspectRespects12MpPixelReserveFloor() {
        val meta = SourceImageMeta(4000, 3000, isRaw = false)
        // 云端给出一个极小的 20%x20% 粗框（短边 600px < 1500px 保护阈值）
        val tinyRaw = GroundingRefiner.parseBox1000(
            org.json.JSONArray("[400,400,600,600]")
        )!!
        val snapped = GroundingRefiner.snapToStandardAspect(
            raw = tinyRaw,
            imageWidth = 4000,
            imageHeight = 3000,
            sourceMeta = meta,
        )
        assertTrue(HardConstraintFilter.meetsPixelReserve(snapped, meta))
        assertTrue(snapped.area > tinyRaw.area)
    }
}
