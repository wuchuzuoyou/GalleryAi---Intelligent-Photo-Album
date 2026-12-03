package com.galleryai.composition.util

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * 降级分支不得吞掉协程取消。
 *
 * 引擎/网络层的 catch(Throwable) 旨在"失败即降级",但 CancellationException
 * 是 Throwable 子类——被吞掉后换图取消要等下一个挂起点才生效。
 */
class CancellationTest {

    @Test
    fun cancellationIsRethrown() {
        val c = CancellationException("页面已退出")
        try {
            c.rethrowIfCancellation()
            fail("CancellationException 必须继续上抛")
        } catch (e: CancellationException) {
            assertEquals("页面已退出", e.message)
        }
    }

    @Test
    fun otherThrowablesAreSwallowed() {
        // 普通故障必须保持"降级"语义:调用方继续返回 null / 默认分。
        // 能走到方法末尾即说明没有被中断——JUnit 会在抛出时判失败。
        IllegalStateException("模型未就绪").rethrowIfCancellation()
        java.io.IOException("网络断开").rethrowIfCancellation()
    }
}
