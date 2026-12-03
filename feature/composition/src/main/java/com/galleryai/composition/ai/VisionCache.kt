package com.galleryai.composition.ai

import android.content.Context
import android.util.LruCache
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * AI 评议结果缓存(零输出影响优化 A):
 * 以「照片 uri + 模型名」为键缓存模型输出的评议 JSON 原文——同一张照片
 * 重进分析页直接复用,不再重复上传与生成(此前每次 5-15s)。
 *
 * 载体选 cacheDir JSON 文件而非 Room:值仅数 KB、条目量用户照片级,
 * Room 需要迁移且过重;SharedPreferences 不适合大量+大值。
 * 淘汰:内存 LruCache 索引 + 落盘条目超 [MAX_ENTRIES] 时按 mtime 删最旧。
 * 换模型(键含模型名)自动触发重新评议;文件损坏按未命中降级。
 */
@Singleton
class VisionCache @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val dir: File by lazy {
        File(context.cacheDir, "vision_cache").apply { mkdirs() }
    }

    /** 进程内热缓存:键 → 原文 JSON(省重复磁盘读) */
    private val hot = LruCache<String, String>(HOT_ENTRIES)

    private fun key(uri: String, model: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("$uri|$model".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun fileFor(key: String): File = File(dir, "$key.json")

    /** 取缓存的评议 JSON 原文;未命中/损坏返回 null。 */
    suspend fun get(uri: String, model: String): String? = withContext(Dispatchers.IO) {
        val k = key(uri, model)
        hot.get(k)?.let { return@withContext it }
        val f = fileFor(k)
        if (!f.isFile) return@withContext null
        runCatching { f.readText() }.getOrNull()
            ?.takeIf { it.startsWith("{") }
            ?.also { hot.put(k, it) }
    }

    /** 写入评议 JSON 原文;失败静默(缓存永远不影响主流程)。 */
    suspend fun put(uri: String, model: String, reviewJson: String) = withContext(Dispatchers.IO) {
        if (reviewJson.isBlank()) return@withContext
        runCatching {
            val k = key(uri, model)
            hot.put(k, reviewJson)
            fileFor(k).writeText(reviewJson)
            pruneIfNeeded()
        }
    }

    /** 落盘条目超上限时按 mtime 删最旧(热缓存自然 LRU,无需处理)。 */
    private fun pruneIfNeeded() {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return
        if (files.size <= MAX_ENTRIES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_ENTRIES)
            .forEach { runCatching { it.delete() } }
    }

    private companion object {
        const val MAX_ENTRIES = 100
        const val HOT_ENTRIES = 32
    }
}
