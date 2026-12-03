package com.galleryai.composition.engine

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * M2 测量的地基:分位数与 JSONL 编码必须是纯的、可验证的——
 * 性能取舍要靠这些数据决定,统计口径本身不能有歧义。
 */
class CompositionMetricsTest {

    private val tmp = File.createTempFile("metrics", ".jsonl")

    @After
    fun tearDown() {
        CompositionMetrics.detach()
        CompositionMetrics.reset()
        tmp.delete()
    }

    @Test
    fun percentileNearestRank() {
        assertEquals(0L, CompositionMetrics.percentile(emptyList(), 95.0))
        assertEquals(42L, CompositionMetrics.percentile(listOf(42L), 50.0))
        val oneToTwenty = (1L..20L).toList()
        // nearest-rank:idx = ceil(0.50×20)-1 = 9 → 10;ceil(0.95×20)-1 = 18 → 19
        assertEquals(10L, CompositionMetrics.percentile(oneToTwenty, 50.0))
        assertEquals(19L, CompositionMetrics.percentile(oneToTwenty, 95.0))
        // 不依赖输入顺序
        assertEquals(19L, CompositionMetrics.percentile(oneToTwenty.reversed(), 95.0))
    }

    @Test
    fun stagePercentilesSkipMissingStages() {
        val records = listOf(
            metrics(stages = linkedMapOf("nimaB" to 10L, "rulesC" to 100L)),
            metrics(stages = linkedMapOf("nimaB" to 20L, "rot" to 200L)),
            metrics(stages = linkedMapOf("nimaB" to 30L)),
        )
        val p50 = CompositionMetrics.stagePercentiles(records, 50.0)
        assertEquals(20L, p50["nimaB"])
        // 只有一条样本的阶段,分位数即该值
        assertEquals(100L, p50["rulesC"])
        assertEquals(200L, p50["rot"])
    }

    @Test
    fun jsonLineIsWellFormedAndEscaped() {
        val line = CompositionMetrics.toJsonLine(
            metrics(
                imageId = "content://media/external=\"1\"",
                stages = linkedMapOf("nimaB" to 12L),
                entries = listOf(
                    CandidatePoolEntry(0.1f, 0.2f, 0.9f, 0.8f, "4:3", "generated", true, 0.75f),
                    CandidatePoolEntry(0f, 0f, 1f, 1f, "4:3", "window", true, null),
                ),
            )
        )
        assertTrue(line.startsWith("{"))
        assertTrue(line.endsWith("}"))
        // 引号被转义,不破坏 JSON 结构
        assertTrue(line.contains("\\\""))
        assertFalse(line.contains("\"imageId\":\"content://media/external=\"1\"\""))
        // 布尔与 null 不加引号,浮点保持定点格式
        assertTrue(line.contains("\"kept\":true"))
        assertTrue(line.contains("\"centerScore\":0.7500"))
        assertTrue(line.contains("\"centerScore\":null"))
        assertTrue(line.contains("\"source\":\"window\""))
        assertEquals(2, line.split("\"source\":").size - 1)
        // 配置标记必须落盘,否则不同配置的样本混在一起统计会骗人
        assertTrue(line.contains("\"rulesParallelism\":1"))
    }

    @Test
    fun windowIsBounded() {
        repeat(CompositionMetrics.WINDOW_SIZE + 5) { i ->
            CompositionMetrics.record(metrics(null).copy(totalMs = i.toLong() + 1))
        }
        val snap = CompositionMetrics.snapshot()
        assertEquals(CompositionMetrics.WINDOW_SIZE, snap.size)
        // 保留最近一批:最早 5 条已被挤出,末条是最新的
        assertEquals(6L, snap.first().totalMs)
        assertEquals((CompositionMetrics.WINDOW_SIZE + 5).toLong(), snap.last().totalMs)
    }

    @Test
    fun attachWritesJsonlAndDetachStops() {
        CompositionMetrics.attach(tmp)
        CompositionMetrics.record(metrics(null))
        assertEquals(1, tmp.readLines().count { it.isNotBlank() })

        CompositionMetrics.detach()
        assertFalse(CompositionMetrics.enabled)
        CompositionMetrics.record(metrics(null))
        assertEquals(1, tmp.readLines().count { it.isNotBlank() })
        // detach 后仍保留内存窗口,便于真机 dump
        assertEquals(2, CompositionMetrics.snapshot().size)
    }

    private fun metrics(
        imageId: String? = null,
        stages: Map<String, Long> = linkedMapOf("total" to 1L),
        entries: List<CandidatePoolEntry> = emptyList(),
    ) = AnalyzeMetrics(
        imageId = imageId,
        totalMs = 100L,
        stages = stages,
        pool = CandidatePool(generated = 60, kept = 50, windowAdded = 6, final = 54, entries = entries),
        scored = 54,
        rotated = 22,
        nimaAvailable = true,
        rulesParallelism = 1,
    )
}
