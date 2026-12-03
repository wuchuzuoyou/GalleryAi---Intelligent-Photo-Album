package com.galleryai.composition.perception

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.locks.ReentrantLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.withLock

/**
 * 纯 Kotlin 引用计数 + 空闲 TTL 会话池（与 ONNX 具体对象解耦，便于 JVM 单测验证生命周期与防并发释放）。
 */
internal class SessionIdlePool<S : AutoCloseable>(
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private class Entry<S : AutoCloseable>(
        val session: S,
        var activeUsers: Int = 0,
        var lastUsedMs: Long = 0L,
    )

    private val lock = ReentrantLock()
    private val entries = HashMap<String, Entry<S>>()

    fun preload(key: String, loader: () -> S?): Boolean {
        val loaded = lock.withLock {
            val existing = entries[key]
            if (existing != null) {
                existing.lastUsedMs = clockMs()
                return true
            }
            null
        }
        if (loaded == true) return true
        val created = loader() ?: return false
        lock.withLock {
            if (entries.containsKey(key)) {
                runCatching { created.close() }
            } else {
                entries[key] = Entry(created, activeUsers = 0, lastUsedMs = clockMs())
            }
        }
        return true
    }

    fun <R> use(key: String, loader: () -> S?, block: (S) -> R): R? {
        val entry = acquire(key, loader) ?: return null
        return try {
            block(entry.session)
        } finally {
            release(key, entry)
        }
    }

    private fun acquire(key: String, loader: () -> S?): Entry<S>? {
        lock.withLock {
            entries[key]?.let { existing ->
                existing.activeUsers++
                existing.lastUsedMs = clockMs()
                return existing
            }
        }
        val created = loader() ?: return null
        return lock.withLock {
            val existing = entries[key]
            if (existing != null) {
                runCatching { created.close() }
                existing.activeUsers++
                existing.lastUsedMs = clockMs()
                existing
            } else {
                Entry(created, activeUsers = 1, lastUsedMs = clockMs()).also {
                    entries[key] = it
                }
            }
        }
    }

    private fun release(key: String, entry: Entry<S>) {
        lock.withLock {
            entry.activeUsers = (entry.activeUsers - 1).coerceAtLeast(0)
            entry.lastUsedMs = clockMs()
        }
    }

    /** 回收所有空闲超过 [ttlMs] 且当前无并发借用的会话，返回被关闭的 key 列表。 */
    fun evictIdle(ttlMs: Long = idleTimeoutMs): List<String> {
        val now = clockMs()
        val toClose = mutableListOf<Pair<String, S>>()
        lock.withLock {
            val it = entries.entries.iterator()
            while (it.hasNext()) {
                val (k, entry) = it.next()
                if (entry.activeUsers == 0 && now - entry.lastUsedMs >= ttlMs) {
                    toClose += k to entry.session
                    it.remove()
                }
            }
        }
        toClose.forEach { (_, s) -> runCatching { s.close() } }
        return toClose.map { it.first }
    }

    fun closeAll(): List<String> {
        val toClose = mutableListOf<Pair<String, S>>()
        lock.withLock {
            val it = entries.entries.iterator()
            while (it.hasNext()) {
                val (k, entry) = it.next()
                if (entry.activeUsers == 0) {
                    toClose += k to entry.session
                    it.remove()
                }
            }
        }
        toClose.forEach { (_, s) -> runCatching { s.close() } }
        return toClose.map { it.first }
    }

    fun activeKeys(): Set<String> = lock.withLock { entries.keys.toSet() }

    companion object {
        const val DEFAULT_IDLE_TIMEOUT_MS = 60_000L
    }
}

/**
 * 统一 ONNX Runtime Native 会话生命周期管理器（Phase 2 §3.5）：
 * - 按需加载，推理期引用计数保护绝不中途关闭；
 * - 退出构图页或空闲超过 60s 自动 `close()` 释放 Native 堆内存，杜绝相册主流程 RSS 累积膨胀。
 */
@Singleton
class OrtSessionManager @Inject constructor() {

    val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

    private val pool = SessionIdlePool<OrtSession>(
        idleTimeoutMs = SessionIdlePool.DEFAULT_IDLE_TIMEOUT_MS,
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var idleJob: Job? = null

    fun preload(key: String, loader: (OrtEnvironment) -> OrtSession?) {
        pool.preload(key) { loader(env) }
        scheduleIdleRelease()
    }

    fun <R> withSession(
        key: String,
        loader: (OrtEnvironment) -> OrtSession?,
        block: (OrtEnvironment, OrtSession) -> R,
    ): R? {
        val out = pool.use(key, { loader(env) }) { s -> block(env, s) }
        scheduleIdleRelease()
        return out
    }

    fun scheduleIdleRelease(delayMs: Long = SessionIdlePool.DEFAULT_IDLE_TIMEOUT_MS) {
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(delayMs + 500L)
            pool.evictIdle(delayMs)
        }
    }

    fun releaseIdleNow(): List<String> = pool.evictIdle(0L)

    fun releaseAll(): List<String> = pool.closeAll()

    fun activeSessionKeys(): Set<String> = pool.activeKeys()

    /**
     * P0 Native 内存治理：创建受控 CPU EP 会话。
     * 关闭粘性 CPU Arena 与动态形状内存模式缓存，确保多形状批推理/空闲释放时 Native 堆即时归还，不滞留几十 MB 碎片区。
     */
    fun createCpuSession(
        ortEnv: OrtEnvironment,
        modelBytes: ByteArray,
        intraOpThreads: Int = 4,
        disableCpuArena: Boolean = true,
        disableMemPattern: Boolean = true,
    ): OrtSession? {
        val opts = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(intraOpThreads)
            if (disableCpuArena) {
                setCPUArenaAllocator(false)
            }
            if (disableMemPattern) {
                setMemoryPatternOptimization(false)
            }
        }
        return opts.use { ortEnv.createSession(modelBytes, it) }
    }
}
