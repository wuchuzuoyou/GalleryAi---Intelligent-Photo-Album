package com.galleryai.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * v3.6.1 拼贴行打包纯函数单测(修复"很多只有两张照片就换行"):
 * 1) 密度 3.4 下 4:3/3:2 普遍 3 张/行、16:9 两张/行;
 * 2) 行对齐分块不变量:逐块 packRows == 整天 packRows(贪心边界重合)。
 */
class MediaPackingTest {

    private val TARGET = 3.4f
    private val MAX = 3
    private val MERGE = 1.2f

    private fun pack(aspects: List<Float>): List<List<Float>> =
        packRowsByAspect(aspects, { it }, TARGET, MAX, MERGE)

    // ---------- 密度行为 ----------

    @Test
    fun fourThirdsPhotosPackThreePerRow() {
        // 6 张 4:3(1.333):两两相加 2.67 < 3.4,三张 4.0 成行 → [3,3]
        val rows = pack(List(6) { 4f / 3f })
        assertEquals(listOf(3, 3), rows.map { it.size })
    }

    @Test
    fun threeHalvesPhotosPackThreePerRow() {
        // 6 张 3:2(1.5):3.0 < 3.4,4.5 成行 → [3,3]
        val rows = pack(List(6) { 1.5f })
        assertEquals(listOf(3, 3), rows.map { it.size })
    }

    @Test
    fun widescreenPhotosPackTwoPerRow() {
        // 4 张 16:9(1.78):3.56 ≥ 3.4 → [2,2]
        val rows = pack(List(4) { 16f / 9f })
        assertEquals(listOf(2, 2), rows.map { it.size })
    }

    @Test
    fun portraitsCappedAtThreePerRow() {
        // 6 张竖图(0.75):0.75×3=2.25 < 3.4,靠每行上限 3 成行 → [3,3]
        val rows = pack(List(6) { 0.75f })
        assertEquals(listOf(3, 3), rows.map { it.size })
    }

    @Test
    fun mixedAspectsPackThreePerRow() {
        // 4:3 + 3:2 = 2.83 < 3.4,再 + 4:3 = 4.17 成行
        val rows = pack(listOf(4f / 3f, 1.5f, 4f / 3f, 1.5f, 4f / 3f, 1.5f))
        assertEquals(listOf(3, 3), rows.map { it.size })
    }

    // ---------- 天尾行为 ----------

    @Test
    fun smallTailMergesIntoPreviousRow() {
        // 3.0 < 3.4 继续;+0.5=3.5 成行;尾行 0.5 < 1.2 且 2+1=3 ≤ 3 → 并回前一行
        val rows = pack(listOf(3.0f, 0.5f, 0.5f))
        assertEquals(listOf(3), rows.map { it.size })
    }

    @Test
    fun largeTailStaysItsOwnRow() {
        // 尾行零头 3.0 ≥ 1.2 → 不并,独立成行(渲染层天尾自然宽度收窄)
        val rows = pack(listOf(3.0f, 0.5f, 1.5f, 1.5f))
        assertEquals(listOf(2, 2), rows.map { it.size })
    }

    @Test
    fun dayTailShortRowStaysItsOwnRow() {
        // 5 张 4:3:[3, 2]——天尾 2 张是独立行(渲染层按自然宽度收窄,不再拉伸)
        val rows = pack(List(5) { 4f / 3f })
        assertEquals(listOf(3, 2), rows.map { it.size })
    }

    // ---------- 行对齐分块不变量 ----------

    @Test
    fun rowAlignedChunksRepackIdenticallyToWholeDay() {
        val rnd = Random(42)
        repeat(200) {
            val n = rnd.nextInt(1, 40)
            val aspects = List(n) {
                listOf(4f / 3f, 1.5f, 16f / 9f, 0.75f, 1f, 2.4f, 0.6f, 3f).random(rnd)
            }
            val dayRows = pack(aspects)
            val chunks = groupRowsIntoChunks(dayRows, chunkSize = 6)
            // 每块 ≤6 张且行完整
            assertTrue(chunks.all { it.size in 1..6 })
            // 逐块重打包 == 整天打包(渲染与快滚条几何一致性的根基)
            val repacked = chunks.flatMap { packRowsByAspect(it, { it }, TARGET, MAX, MERGE) }
            assertEquals(dayRows, repacked)
        }
    }

    @Test
    fun chunksNeverSplitSingleRowEvenOversized() {
        // 极端:单行就超块大小(理论不出现,行上限 3 ≤ 6;防御性验证不丢行)
        val rows = listOf(listOf(1f, 1f, 1f, 1f, 1f))
        val chunks = groupRowsIntoChunks(rows, chunkSize = 2)
        assertEquals(1, chunks.size)
        assertEquals(5, chunks[0].size)
    }

    @Test
    fun mosaicFourLandscapesBalancedTwoByTwo() {
        val rows = packMosaicRowsByAspect(List(4) { 4f / 3f }, { it })
        assertEquals(listOf(2, 2), rows.map { it.size })
    }

    @Test
    fun mosaicPortraitAndLandscapePairLarge() {
        val rows = packMosaicRowsByAspect(listOf(4f / 3f, 0.75f), { it })
        assertEquals(1, rows.size)
        assertEquals(2, rows[0].size)
    }

    @Test
    fun mosaicThreePortraitsFillRow() {
        val rows = packMosaicRowsByAspect(listOf(0.75f, 0.75f, 0.75f), { it })
        assertEquals(1, rows.size)
        assertEquals(3, rows[0].size)
    }

    @Test
    fun mosaicWideHeroStandaloneRow() {
        val rows = packMosaicRowsByAspect(listOf(2.5f, 0.75f, 4f / 3f), { it })
        assertEquals(listOf(1, 2), rows.map { it.size })
    }

    @Test
    fun mosaicStaggersAsymmetricTwoItemSeams() {
        val input = listOf(1.5f, 0.75f, 1.5f, 0.75f, 1.5f, 0.75f)
        val rows = packMosaicRowsByAspect(input, { it })
        assertEquals(listOf(2, 2, 2), rows.map { it.size })
        // 相邻非对称 2 图行应左右错开: [1.5, 0.75], [0.75, 1.5], [1.5, 0.75]
        assertEquals(listOf(1.5f, 0.75f), rows[0])
        assertEquals(listOf(0.75f, 1.5f), rows[1])
        assertEquals(listOf(1.5f, 0.75f), rows[2])
    }

    @Test
    fun mosaicSliceRowsBySizesMatchesDayRowsAcrossChunks() {
        val rnd = Random(123)
        repeat(200) {
            val n = rnd.nextInt(1, 50)
            val aspects = List(n) {
                listOf(4f / 3f, 1.5f, 16f / 9f, 0.75f, 1f, 2.4f, 0.62f, 2.5f).random(rnd)
            }
            val dayRows = packMosaicRowsByAspect(aspects, { it })
            assertEquals(n, dayRows.sumOf { it.size })
            assertTrue(dayRows.all { it.size in 1..3 })

            // 按 chunkSize=6 分组并保留行大小边界, 模拟 LibraryViewModel.groupToChunks
            val chunkItems = mutableListOf<List<Float>>()
            val chunkRowSizes = mutableListOf<List<Int>>()
            var buf = mutableListOf<Float>()
            var sizes = mutableListOf<Int>()
            for (r in dayRows) {
                if (buf.isNotEmpty() && buf.size + r.size > 6) {
                    chunkItems += buf.toList()
                    chunkRowSizes += sizes.toList()
                    buf = mutableListOf()
                    sizes = mutableListOf()
                }
                buf += r
                sizes += r.size
            }
            if (buf.isNotEmpty()) {
                chunkItems += buf.toList()
                chunkRowSizes += sizes.toList()
            }

            val restored = chunkItems.indices.flatMap { i ->
                sliceRowsBySizes(chunkItems[i], chunkRowSizes[i])
            }
            assertEquals(dayRows, restored)
        }
    }
}
