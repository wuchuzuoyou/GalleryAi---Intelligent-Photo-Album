package com.galleryai.composition.engine

import com.galleryai.composition.model.AnalysisResult
import com.galleryai.composition.model.CompositionScore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分析结果缓存的复用判据。
 *
 * 缓存的风险不在"存不下",而在"用旧结果糊弄用户":文件改了却命中旧分析、
 * 读不到指纹还硬用、缓存无限增长。本组测试把这三条钉死。
 */
class AnalysisCacheTest {

    /** 可替换的指纹来源:测试里直接给固定值,不碰 ContentResolver。 */
    private class FakeStamps(var stamp: Long?) : FileStamps {
        override fun stampOf(uri: android.net.Uri): Long? = stamp
    }

    private val stamps = FakeStamps(1000L)
    private val cache = AnalysisCache(stamps)

    private fun hit(overall: Int) = AnalysisCache.Hit(
        result = AnalysisResult(
            originalNimaScore = 6f,
            originalComposition = CompositionScore(),
            suggestions = emptyList(),
            subjectCenter = 0.5f to 0.5f,
            overallScore = overall,
        ),
        snapshot = AnalysisSnapshot(
            analysisId = overall.toLong(),
            imageUri = "key$overall",
            subjectBBox = null,
            subjectCenter = 0.5f to 0.5f,
            mask = null,
            maskSize = 0,
            faceBox = null,
            faceDir = 0,
            heatmap = null,
            suggestions = emptyList(),
            analysisEventId = -1L,
            publishedAtMs = 0L,
        ),
    )

    @Test
    fun sameStampHits() {
        cache.putByKey("a", 1000L, hit(70))
        val got = cache.getByKey("a", 1000L)
        assertNotNull(got)
        assertEquals(70, got!!.result.overallScore)
        assertEquals(1, cache.size())
    }

    @Test
    fun changedStampDropsEntry() {
        cache.putByKey("a", 1000L, hit(70))
        // 文件被改(大小或修改时间变了):旧结果必须作废,且顺手清掉
        assertNull(cache.getByKey("a", 2000L))
        assertEquals(0, cache.size())
    }

    @Test
    fun unknownStampNeverCaches() {
        cache.putByKey("a", null, hit(70))
        assertEquals(0, cache.size())
        assertNull(cache.getByKey("a", null))
    }

    @Test
    fun lruEvictsOldestBeyondCapacity() {
        repeat(6) { i -> cache.putByKey("k$i", 1000L, hit(i)) }
        assertEquals(6, cache.size())
        cache.putByKey("k6", 1000L, hit(6))
        assertEquals(6, cache.size())
        // k0 最久未用,应被淘汰;最新的 k6 必须在
        assertNull(cache.getByKey("k0", 1000L))
        assertNotNull(cache.getByKey("k6", 1000L))
    }

    @Test
    fun recentlyReadEntrySurvivesEviction() {
        repeat(6) { i -> cache.putByKey("k$i", 1000L, hit(i)) }
        // 读一次 k0,它变成"最近使用",应逃过本次淘汰
        assertNotNull(cache.getByKey("k0", 1000L))
        cache.putByKey("k6", 1000L, hit(6))
        assertNotNull(cache.getByKey("k0", 1000L))
        assertNull(cache.getByKey("k1", 1000L))
    }

    @Test
    fun invalidateAndStats() {
        cache.putByKey("a", 1000L, hit(70))
        assertNotNull(cache.getByKey("a", 1000L))      // hit
        assertNull(cache.getByKey("b", 1000L))         // miss
        val (h, m) = cache.stats()
        assertEquals(1, h)
        assertEquals(1, m)

        cache.invalidateKey("a")
        assertNull(cache.getByKey("a", 1000L))
        cache.clear()
        assertEquals(0, cache.size())
    }

    @Test
    fun oversizedContentIsBounded() {
        // 再次确认上限是常量级(不随使用增长)
        repeat(50) { i -> cache.putByKey("k$i", 1000L, hit(i)) }
        assertTrue("缓存必须保持常量级: ${cache.size()}", cache.size() <= 6)
    }
}
