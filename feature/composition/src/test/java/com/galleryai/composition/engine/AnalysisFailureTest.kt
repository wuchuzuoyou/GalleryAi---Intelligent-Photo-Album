package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 失败原因必须"可行动"。
 *
 * 之前直接显示 e.message:多数是 null(只有一句"分析失败"),少数是技术串。
 * 这组测试保证每类已知故障都给出"用户能做什么",且未知故障不伪装成已知原因。
 */
class AnalysisFailureTest {

    @Test
    fun outOfMemorySuggestsRestart() {
        val text = AnalysisFailure.describe(OutOfMemoryError("Failed to allocate"))
        assertTrue(text, text.contains("内存不足"))
        assertTrue(text, text.contains("重启"))
    }

    @Test
    fun permissionProblemSaysWhereToFix() {
        val text = AnalysisFailure.describe(SecurityException("Permission Denial"))
        assertTrue(text, text.contains("权限"))
        assertTrue(text, text.contains("设置"))
    }

    @Test
    fun missingFileSaysRefreshGallery() {
        val text = AnalysisFailure.describe(java.io.FileNotFoundException("/sdcard/x.jpg"))
        assertTrue(text, text.contains("已不存在"))
    }

    @Test
    fun ioProblemIsRetryable() {
        val text = AnalysisFailure.describe(java.io.IOException("read failed"))
        assertTrue(text, text.contains("重试"))
    }

    @Test
    fun decodeProblemIsIdentified() {
        val text = AnalysisFailure.describe(IllegalArgumentException("decodeStream returned null"))
        assertTrue(text, text.contains("解码失败"))
    }

    @Test
    fun unknownKeepsTypeAndMessageWithoutPretending() {
        val text = AnalysisFailure.describe(RuntimeException("weird internal state"))
        assertTrue(text, text.startsWith("分析失败"))
        assertTrue(text, text.contains("weird internal state"))
        assertFalse("不能伪装成已知原因", text.contains("内存不足"))
    }

    @Test
    fun unknownWithoutMessageFallsBackToClassName() {
        // 未归类且没有 message:至少给出异常类型,别只剩一句"分析失败"
        assertEquals("分析失败：RuntimeException", AnalysisFailure.describe(RuntimeException()))
    }
}
