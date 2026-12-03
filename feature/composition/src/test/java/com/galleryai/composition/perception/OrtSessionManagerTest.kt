package com.galleryai.composition.perception

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class OrtSessionManagerTest {

    private class FakeSession : AutoCloseable {
        val closed = AtomicBoolean(false)
        override fun close() {
            closed.set(true)
        }
    }

    @Test
    fun evictsIdleSessionAfterTtlAndProtectsActiveBorrow() {
        var now = 1_000L
        val pool = SessionIdlePool<FakeSession>(idleTimeoutMs = 60_000L, clockMs = { now })
        val createdCount = AtomicInteger(0)
        var firstRef: FakeSession? = null

        val res = pool.use("nima", {
            FakeSession().also {
                createdCount.incrementAndGet()
                firstRef = it
            }
        }) { sess ->
            // 推理中推进时钟超过 TTL：正在借用的会话绝不能被驱逐关闭
            now += 120_000L
            assertTrue(pool.evictIdle().isEmpty())
            assertFalse(sess.closed.get())
            42
        }

        assertEquals(42, res)
        assertEquals(1, createdCount.get())
        val first = firstRef!!
        assertFalse(first.closed.get())

        // 归还后仅过 30s：未到 60s TTL，应继续常驻复用
        now += 30_000L
        assertTrue(pool.evictIdle().isEmpty())
        pool.use("nima", { FakeSession().also { createdCount.incrementAndGet() } }) { 1 }
        assertEquals(1, createdCount.get())

        // 归还后再过 61s：空闲超 TTL，应自动 close 释放 Native 堆
        now += 61_000L
        val evicted = pool.evictIdle()
        assertEquals(listOf("nima"), evicted)
        assertTrue(first.closed.get())
        assertTrue(pool.activeKeys().isEmpty())
    }
}
