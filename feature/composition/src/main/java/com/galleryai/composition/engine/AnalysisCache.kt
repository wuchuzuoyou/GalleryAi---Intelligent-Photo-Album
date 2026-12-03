package com.galleryai.composition.engine

import com.galleryai.composition.model.AnalysisResult
import com.galleryai.composition.model.CompositionScore
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 进程内分析结果缓存(可用性:同一张图再次进入不必重跑十几秒)。
 *
 * 只缓存**轻量结构化结果**([AnalysisResult] 的热力图与建议 + [AnalysisSnapshot]),
 * 不缓存位图——位图由调用方从当前图重建,避免"缓存越用越大"(规划明确禁止无限缓存
 * Bitmap)。键 = URI,值附带文件指纹:指纹变了就当作新图,旧结果丢弃。
 *
 * 进程内生命周期:重启/重装即失效;命中时不自动重跑云端增强(避免重复计费),
 * 增强结果若在缓存写入后到达,由调用方回写刷新(见 AnalyzeViewModel)。
 *
 * 可测性:LRU 与指纹比对逻辑走 [getByKey]/[putByKey](纯字符串 + 指纹),
 * Uri/ContentResolver 只出现在 [FileStamps] 那一层。
 */
@Singleton
class AnalysisCache @Inject constructor(
    private val stamps: FileStamps,
) {

    /** 缓存命中内容:结果 + 与它配套的分析快照(裁剪页要用同一份主体/mask)。 */
    data class Hit(val result: AnalysisResult, val snapshot: AnalysisSnapshot)

    private class Entry(val stamp: Long, val hit: Hit)

    private val maxEntries = 6

    /** accessOrder = true:读取即算使用,淘汰最久未用的那张 */
    private val entries = LinkedHashMap<String, Entry>(8, 0.75f, true)

    private var hits = 0
    private var misses = 0

    fun get(uri: android.net.Uri): Hit? = getByKey(uri.toString(), stamps.stampOf(uri))

    fun put(uri: android.net.Uri, hit: Hit) = putByKey(uri.toString(), stamps.stampOf(uri), hit)

    fun invalidate(uri: android.net.Uri) = invalidateKey(uri.toString())

    fun clear() {
        synchronized(entries) { entries.clear() }
        hits = 0
        misses = 0
    }

    fun size(): Int = synchronized(entries) { entries.size }

    /** 命中/未命中计数(诊断用)。 */
    fun stats(): Pair<Int, Int> = hits to misses

    // ---------- 可测内核 ----------

    internal fun getByKey(key: String, stamp: Long?): Hit? = synchronized(entries) {
        val entry = entries[key]
        if (entry == null) {
            misses++
            return null
        }
        if (stamp == null || stamp != entry.stamp) {
            // 文件变了或读不到指纹:不敢复用
            entries.remove(key)
            misses++
            return null
        }
        hits++
        entry.hit
    }

    internal fun putByKey(key: String, stamp: Long?, hit: Hit) {
        if (stamp == null) return          // 读不到指纹就不缓存
        synchronized(entries) {
            entries[key] = Entry(stamp, hit)
            while (entries.size > maxEntries) {
                val oldest = entries.entries.iterator()
                if (oldest.hasNext()) {
                    oldest.next()
                    oldest.remove()
                }
            }
        }
    }

    internal fun invalidateKey(key: String) {
        synchronized(entries) { entries.remove(key) }
    }

    /** 测试/诊断用:当前键列表(按使用顺序,最早在前)。 */
    internal fun keysInOrder(): List<String> = synchronized(entries) { entries.keys.toList() }
}
