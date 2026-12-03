package com.galleryai.composition.engine

import java.io.File

/**
 * 单次分析的结构化指标:阶段耗时 + 候选池构成。
 *
 * 与 [EngineLog] 的区别:EngineLog 输出的是"给人看的一行日志",只能在 logcat
 * 里读、无法统计;这里记录的是**可聚合的数据**——阶段耗时分位数(P50/P95)与
 * 候选池保留情况必须落成结构化记录,否则 M2 的"先测哪段"只能靠猜,
 * 验收表里的"粗筛保留率 ≥95%"也永远算不出来。
 */
data class AnalyzeMetrics(
    val imageId: String?,
    val totalMs: Long,
    val stages: Map<String, Long>,
    val pool: CandidatePool,
    val scored: Int,
    val rotated: Int,
    val nimaAvailable: Boolean,
    /**
     * 规则评分并发上限(当前生效值)。
     * 必须随记录一起落盘:不同配置的样本混在一起统计,分位数会骗人——
     * 改配置前请先清空 `files/metrics/composition_metrics.jsonl`。
     */
    val rulesParallelism: Int = 0,
)

/** 候选池构成:粗筛前/后 + 每条候选的归属(离线算保留率的分母在这里)。 */
data class CandidatePool(
    val generated: Int,
    val kept: Int,
    val windowAdded: Int,
    val final: Int,
    val entries: List<CandidatePoolEntry> = emptyList(),
)

/**
 * 一条候选的归属。[source] 为 `generated`(枚举生成)或 `window`(热力图窗口补入);
 * [kept] 表示是否通过前置粗筛;[centerScore] 是粗筛采样到的中心分(null = 未参与粗筛)。
 */
data class CandidatePoolEntry(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val aspectLabel: String,
    val source: String,
    val kept: Boolean,
    val centerScore: Float?,
)

/**
 * 分析指标收集器。
 *
 * 内存里保留最近 [WINDOW_SIZE] 次记录(真机上可直接 dump 到文件/日志);
 * 若宿主注入了 [attach] 的文件,则每条记录追加一行 JSONL,供离线脚本统计。
 * 默认关闭——release 包不产生任何额外 IO。
 */
object CompositionMetrics {

    const val WINDOW_SIZE = 64

    private const val TAG = "CompositionMetrics"

    private val window = ArrayDeque<AnalyzeMetrics>()

    @Volatile
    private var sink: ((AnalyzeMetrics) -> Unit)? = null

    @Volatile
    var enabled: Boolean = false
        private set

    fun record(m: AnalyzeMetrics) {
        synchronized(window) {
            if (window.size >= WINDOW_SIZE) window.removeFirst()
            window.addLast(m)
        }
        if (!enabled) return
        sink?.invoke(m)
    }

    fun snapshot(): List<AnalyzeMetrics> = synchronized(window) { window.toList() }

    fun reset() {
        synchronized(window) { window.clear() }
    }

    /** 注入 JSONL 落点(宿主在 debug 包启动时调用);失败只记日志,不影响分析。 */
    fun attach(file: File) {
        sink = { m ->
            runCatching { file.appendText(toJsonLine(m) + "\n") }
                .onFailure { android.util.Log.w(TAG, "metrics write failed: ${it.message}") }
        }
        enabled = true
    }

    fun detach() {
        sink = null
        enabled = false
    }

    /**
     * 最近邻分位数(nearest-rank):`idx = ceil(p/100 × n) - 1`。
     * n=1 时返回该值;空集合返回 0。p 取 50 / 95 即可得中位数与尾部。
     */
    fun percentile(values: List<Long>, p: Double): Long {
        if (values.isEmpty()) return 0L
        val sorted = values.sorted()
        val rank = kotlin.math.ceil(p / 100.0 * sorted.size).toInt() - 1
        return sorted[rank.coerceIn(0, sorted.size - 1)]
    }

    /** 阶段名 → 该阶段的分位数,便于一行看清热点在哪。 */
    fun stagePercentiles(records: List<AnalyzeMetrics>, p: Double): Map<String, Long> {
        val names = records.flatMap { it.stages.keys }.distinct()
        return names.associateWith { name ->
            percentile(records.mapNotNull { it.stages[name] }, p)
        }
    }

    /** 单条记录 → 一行 JSON(纯函数,可 JVM 单测)。 */
    fun toJsonLine(m: AnalyzeMetrics): String = buildString {
        append("{\"imageId\":").append(m.imageId?.let { "\"${esc(it)}\"" } ?: "null")
        append(",\"totalMs\":").append(m.totalMs)
        append(",\"stages\":{")
        m.stages.entries.forEachIndexed { i, (k, v) ->
            if (i > 0) append(',')
            append("\"").append(esc(k)).append("\":").append(v)
        }
        append("},\"pool\":{\"generated\":").append(m.pool.generated)
        append(",\"kept\":").append(m.pool.kept)
        append(",\"windowAdded\":").append(m.pool.windowAdded)
        append(",\"final\":").append(m.pool.final)
        append(",\"entries\":[")
        m.pool.entries.forEachIndexed { i, e ->
            if (i > 0) append(',')
            append("{\"rect\":[")
            append(num(e.left)).append(',').append(num(e.top)).append(',')
            append(num(e.right)).append(',').append(num(e.bottom))
            append("],\"aspect\":\"").append(esc(e.aspectLabel))
            append("\",\"source\":\"").append(esc(e.source))
            append("\",\"kept\":").append(e.kept)
            append(",\"centerScore\":").append(e.centerScore?.let { num(it) } ?: "null")
            append('}')
        }
        append("]},\"scored\":").append(m.scored)
        append(",\"rotated\":").append(m.rotated)
        append(",\"nimaAvailable\":").append(m.nimaAvailable)
        append(",\"rulesParallelism\":").append(m.rulesParallelism)
        append('}')
    }

    private fun num(v: Float): String = String.format(java.util.Locale.US, "%.4f", v)

    private fun esc(s: String): String = buildString {
        for (c in s) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
    }
}
