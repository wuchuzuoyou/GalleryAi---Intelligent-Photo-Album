package com.galleryai.search

import com.galleryai.data.search.SearchFacet
import com.galleryai.data.search.SearchQueryParser
import com.galleryai.data.search.SearchSynonyms
import com.galleryai.data.search.SearchTokenizer
import com.galleryai.data.search.mediaFingerprint
import com.galleryai.ui.search.TimeQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class SearchEngineTest {

    @Test
    fun `tokenizeForIndex splits Chinese into unigrams and bigrams alongside lowercase ascii`() {
        val tokens = SearchTokenizer.tokenizeForIndex("科大讯飞 Xiaomi 18 Pro 小票")
        val list = tokens.split(' ')
        assertTrue(list.contains("科"))
        assertTrue(list.contains("科大"))
        assertTrue(list.contains("大"))
        assertTrue(list.contains("大讯"))
        assertTrue(list.contains("讯"))
        assertTrue(list.contains("讯飞"))
        assertTrue(list.contains("xiaomi"))
        assertTrue(list.contains("18"))
        assertTrue(list.contains("pro"))
        assertTrue(list.contains("小票"))
    }

    @Test
    fun `buildFtsMatchQuery prefers bigrams for multi-char chinese and preserves singletons`() {
        val qMulti = SearchTokenizer.buildFtsMatchQuery("科大讯飞")
        assertNotNull(qMulti)
        assertTrue(qMulti!!.contains("\"科大\"*"))
        assertTrue(qMulti.contains("\"大讯\"*"))
        assertTrue(qMulti.contains("\"讯飞\"*"))
        assertFalse(qMulti.contains("\"科\"*"))

        val qSingle = SearchTokenizer.buildFtsMatchQuery("猫")
        assertEquals("\"猫\"*", qSingle)

        assertNull(SearchTokenizer.buildFtsMatchQuery("---...///"))
    }

    @Test
    fun `SearchQueryParser extracts time range, facets, and remaining free terms`() {
        val fixedNow = ZonedDateTime.of(2026, 12, 8, 9, 0, 0, 0, ZoneId.systemDefault())
            .toInstant().toEpochMilli()

        val p1 = SearchQueryParser.parse("去年 海边", fixedNow)
        assertEquals("2025年", p1.timeRange?.label)
        assertTrue(p1.facets.isEmpty())
        assertEquals(listOf("海边"), p1.freeTerms)

        val p2 = SearchQueryParser.parse("近7天 UltraRAW 收藏 23mm 夜景", fixedNow)
        assertEquals("近7天", p2.timeRange?.label)
        assertTrue(SearchFacet.ULTRA_RAW in p2.facets)
        assertTrue(SearchFacet.FAVORITES in p2.facets)
        assertEquals(listOf("23mm", "夜景"), p2.freeTerms)

        val p3 = SearchQueryParser.parse("视频", fixedNow)
        assertNull(p3.timeRange)
        assertEquals(setOf(SearchFacet.VIDEO), p3.facets)
        assertTrue(p3.freeTerms.isEmpty())
    }

    @Test
    fun `TimeQuery supports relative 7 day and 30 day windows`() {
        val fixedNow = ZonedDateTime.of(2026, 12, 8, 9, 0, 0, 0, ZoneId.systemDefault())
            .toInstant().toEpochMilli()

        val week = TimeQuery.parse("最近一周 咖啡", fixedNow)
        assertNotNull(week)
        assertEquals("近7天", week!!.label)
        assertEquals("咖啡", week.rest)
        assertTrue(week.endMs > week.startMs)

        val month = TimeQuery.parse("近30天", fixedNow)
        assertNotNull(month)
        assertEquals("近30天", month!!.label)
        assertEquals("", month.rest)
    }

    @Test
    fun `SearchSynonyms expands bilingual semantic groups`() {
        val sunsetTerms = SearchSynonyms.expand("晚霞")
        assertTrue("日落" in sunsetTerms)
        assertTrue("sunset" in sunsetTerms)
        assertTrue("晚霞" in sunsetTerms)

        val reverse = SearchSynonyms.expand("Sunset")
        assertTrue("夕阳" in reverse)

        assertEquals(listOf("customtoken"), SearchSynonyms.expand("CustomToken"))
    }

    @Test
    fun `mediaFingerprint produces stable distinct identifiers`() {
        val fp1 = mediaFingerprint("IMG_2026.dng", 42_000_123L, 1796680000L)
        val fp2 = mediaFingerprint("IMG_2026.dng", 42_000_123L, 1796680000L)
        val fp3 = mediaFingerprint("IMG_2026.jpg", 42_000_123L, 1796680000L)
        assertEquals(fp1, fp2)
        assertNotEquals(fp1, fp3)
    }
}
