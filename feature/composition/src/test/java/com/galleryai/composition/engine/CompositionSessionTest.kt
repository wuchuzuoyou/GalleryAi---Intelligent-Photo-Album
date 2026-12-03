package com.galleryai.composition.engine

import com.galleryai.composition.model.CropSuggestion
import com.galleryai.composition.model.CompositionScore
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 分析快照的替换语义。
 *
 * 旧设计把 8 个字段散在会话对象上逐个赋值,读者可能读到"新图的主体框 + 旧图的
 * mask"这类混合状态。新设计只暴露一个引用、写入是整体替换——本组测试把这个
 * 不变量钉死(尤其是并发发布时)。
 */
class CompositionSessionTest {

    private val session = CompositionSession()

    private fun snapshot(
        id: Long,
        maskSize: Int,
        faceDir: Int,
        suggestions: List<CropSuggestion> = emptyList(),
        eventId: Long = -1L,
    ) = AnalysisSnapshot(
        analysisId = id,
        imageUri = "content://img/$id",
        subjectBBox = null,
        subjectCenter = 0.5f to 0.5f,
        mask = FloatArray(maskSize) { 1f },
        maskSize = maskSize,
        faceBox = null,
        faceDir = faceDir,
        heatmap = null,
        suggestions = suggestions,
        analysisEventId = eventId,
        publishedAtMs = 0L,
    )

    private fun suggestion(label: String) = CropSuggestion(
        cropRect = RectF(0f, 0f, 1f, 1f),
        nimaScore = 6f,
        compositionScore = CompositionScore(),
        aspectLabel = label,
    )

    @Test
    fun publishIsWholeReplacement() {
        session.publish(snapshot(1, maskSize = 64, faceDir = -1))
        session.publish(snapshot(2, maskSize = 16, faceDir = 1))
        val s = session.current!!
        assertEquals(2L, s.analysisId)
        assertEquals(16, s.maskSize)
        assertEquals(1, s.faceDir)
        assertEquals("content://img/2", s.imageUri)
    }

    @Test
    fun updateSuggestionsKeepsSubjectFields() {
        session.publish(snapshot(1, maskSize = 64, faceDir = -1))
        val updated = session.updateSuggestions(listOf(suggestion("3:2")))
        assertNotNull(updated)
        assertEquals(listOf("3:2"), updated!!.suggestions.map { it.aspectLabel })
        // 主体/mask/朝向不能被建议更新带走
        assertEquals(64, updated.maskSize)
        assertEquals(-1, updated.faceDir)
        assertEquals(1L, updated.analysisId)
        assertEquals(updated.publishedAtMs, session.current!!.publishedAtMs)
    }

    @Test
    fun updateEventIdKeepsSuggestions() {
        session.publish(snapshot(1, maskSize = 8, faceDir = 0, suggestions = listOf(suggestion("4:3"))))
        session.updateEventId(42L)
        val s = session.current!!
        assertEquals(42L, s.analysisEventId)
        assertEquals("4:3", s.suggestions.single().aspectLabel)
        assertEquals(1L, s.analysisId)
    }

    @Test
    fun updatesOnEmptySessionAreNoOps() {
        assertNull(session.updateSuggestions(listOf(suggestion("1:1"))))
        assertNull(session.updateEventId(7L))
        assertNull(session.current)
    }

    @Test
    fun clearRemovesSnapshot() {
        session.publish(snapshot(1, 1, 0))
        session.clear()
        assertNull(session.current)
    }

    @Test
    fun concurrentPublishNeverYieldsMixedFields() {
        // 两个线程各自发布"整组"数据:A = (mask 1, dir -1),B = (mask 2, dir +1)。
        // 读者只允许看到整组一致,不允许出现 (1, +1) 或 (2, -1) 的组合。
        val running = AtomicBoolean(true)
        val mixed = AtomicInteger(0)
        val reads = AtomicInteger(0)
        val ready = CountDownLatch(2)

        val writerA = Thread {
            ready.countDown(); ready.await()
            while (running.get()) session.publish(snapshot(1, maskSize = 1, faceDir = -1))
        }
        val writerB = Thread {
            ready.countDown(); ready.await()
            while (running.get()) session.publish(snapshot(2, maskSize = 2, faceDir = 1))
        }
        val reader = Thread {
            ready.countDown(); ready.await()
            while (running.get()) {
                val s = session.current ?: continue
                reads.incrementAndGet()
                val ok = (s.maskSize == 1 && s.faceDir == -1) || (s.maskSize == 2 && s.faceDir == 1)
                if (!ok) mixed.incrementAndGet()
            }
        }
        listOf(writerA, writerB, reader).forEach { it.start() }
        Thread.sleep(200)
        running.set(false)
        listOf(writerA, writerB, reader).forEach { it.join() }

        assertTrue("读取次数太少,测试无意义: $reads", reads.get() > 100)
        assertEquals("出现混合状态: $mixed / ${reads.get()}", 0, mixed.get())
    }
}
