package com.galleryai.composition.engine

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.asCoroutineDispatcher
import java.io.File
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A2 模型预热:NIMA 与 u2netp 的加载此前是懒加载——首次分析要背上
 * 两个模型的加载 + 首推理(数百 ms)。App 启动后延迟 1.5s 在后台预热。
 *
 * **2026-11-01(v4.6.0)两处收紧**——固定 1.5s + 默认优先级曾在真机手感的正中间开火
 * (冷启动 0.5~2s 内用户就已在滑动,两个 ONNX 会话初始化 ≈ 数十 MB 模型读入 + 图优化,
 * 与渲染线程同核竞争):
 * 1. **等用户松手**:启动后先等 [InteractionGate] 静默 [IDLE_MS],最多等 [MAX_WAIT_MS]
 *    (用户一直滑也不能永远不预热)。网格滚动状态由 PhotosScreen 上报,无订阅、无状态。
 * 2. **专线程 + 最低优先级**:预热跑在自己的单线程(THREAD_PRIORITY_BACKGROUND 级),
 *    CPU 让位给 UI/RenderThread,而不是与它们平权抢核。
 *
 * 同时负责挂载分析指标落盘(仅 debug):M2 的性能取舍要靠真机阶段耗时
 * 与候选池数据决定,而 logcat 单行无法统计分位数。
 */
@Singleton
class CompositionWarmup @Inject constructor(
    @ApplicationContext private val context: Context,
    private val nimaScorer: NimaScorer,
    private val subjectSegmenter: SubjectSegmenter,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * 预热专用线程:单线程串行 + 后台优先级。ONNX 会话初始化是"一次性、可延迟"的重活,
     * 没有任何理由和 UI 抢同一批大核;真机若看到首次分析变慢,先看这里是不是被让位拖长。
     */
    private val warmupDispatcher by lazy {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "composition-warmup").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            }
        }.asCoroutineDispatcher()
    }

    fun start(delayMs: Long = 1500L) {
        scope.launch {
            delay(delayMs)
            // 等用户停手(滚动中不抢 CPU);用户长时间连续滑动时最多再等 MAX_WAIT_MS。
            val waitedFrom = android.os.SystemClock.elapsedRealtime()
            while (InteractionGate.idleForMs() < IDLE_MS &&
                android.os.SystemClock.elapsedRealtime() - waitedFrom < MAX_WAIT_MS
            ) {
                delay(IDLE_POLL_MS)
            }
            val idleMs = InteractionGate.idleForMs().coerceAtMost(999_999L)
            EngineLog.i("Warmup", "start preload (idle ${idleMs}ms)")
            withContext(warmupDispatcher) {
                attachMetricsIfDebug()
                runCatching { nimaScorer.preload() }
                    .onFailure { EngineLog.w("Warmup", "nima preload: ${it.message}") }
                runCatching { subjectSegmenter.preload() }
                    .onFailure { EngineLog.w("Warmup", "segmenter preload: ${it.message}") }
            }
            EngineLog.i("Warmup", "composition models preloaded")
        }
    }

    /**
     * debug 包把每次分析的指标追加到 `filesDir/metrics/composition_metrics.jsonl`,
     * 用 `adb exec-out run-as <pkg> cat files/metrics/composition_metrics.jsonl` 取回,
     * 交给 `tools/metrics_report.py` 出阶段分位数与候选池统计。release 不做任何 IO。
     */
    private fun attachMetricsIfDebug() {
        if (!EngineLog.enabled) return
        runCatching {
            val dir = File(context.filesDir, "metrics")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "composition_metrics.jsonl")
            if (file.exists() && file.length() > MAX_METRICS_BYTES) {
                File(dir, "composition_metrics.prev.jsonl").also { prev ->
                    if (prev.exists()) prev.delete()
                    file.renameTo(prev)
                }
            }
            CompositionMetrics.attach(file)
            EngineLog.i("Warmup", "composition metrics → ${file.absolutePath}")
        }.onFailure { EngineLog.w("Warmup", "metrics attach failed: ${it.message}") }
    }

    private companion object {
        /** 单文件上限 2 MiB(约 150 次分析),避免 debug 包无限增长。 */
        const val MAX_METRICS_BYTES = 2L * 1024 * 1024

        /** 需要连续静默多久才认为"用户停手了"(覆盖一次 fling 的尾段)。 */
        const val IDLE_MS = 700L

        /** 轮询粒度(100ms 足够,开销可忽略)。 */
        const val IDLE_POLL_MS = 100L

        /** 用户一直滑动时的让步上限:超过就照常预热,避免"永远不预热"。 */
        const val MAX_WAIT_MS = 8_000L
    }
}

