package com.galleryai.composition.ranking

import com.galleryai.composition.api.CompositionIntent
import com.galleryai.composition.api.NormalizedRect
import kotlin.math.abs

/**
 * Stage-1 快速粗排条目：聚合 GAICv2 + 几何先验 + 边缘干扰 + 人体安全约束，
 * 在不裁剪小图、不跑逐框 NIMA/Rules 的前提下筛选出跨意图桶 Top-K 精评名单。
 */
data class FunnelCandidate(
    val index: Int,
    val rect: NormalizedRect,
    val aspectLabel: String,
    val stage1Score: Float,
    val safeToKeep: Boolean,
)

/**
 * 跨意图桶多样性初筛器（Phase 2 §3.2 漏斗核心，纯 Kotlin 可单测）：
 * 保证 [REFINE] / [CINEMATIC] / [FOCUS_TIGHT] 三个正交意图桶各有代表入围 Stage-2 NIMA+Rules 精评，
 * 将逐框 NIMA/Rules 负载从 60~90 框压缩至 `<= maxTotal`（默认 16 框），兼顾三槽位覆盖率与端侧提速。
 */
object ShortlistSelector {

    const val DEFAULT_MAX_SHORTLIST = 24

    fun bucketOf(c: FunnelCandidate, originalAspect: Float = 1f): CompositionIntent {
        val area = c.rect.area
        val w = c.rect.width.coerceAtLeast(1e-4f)
        val h = c.rect.height.coerceAtLeast(1e-4f)
        val pixelAspect = (w / h) * originalAspect.coerceAtLeast(0.1f)
        return when {
            area >= 0.72f && abs(pixelAspect - originalAspect) <= 0.35f -> CompositionIntent.REFINE
            c.aspectLabel in WIDE_LABELS || pixelAspect >= maxOf(1.44f, originalAspect * 1.12f) ->
                CompositionIntent.CINEMATIC
            else -> CompositionIntent.FOCUS_TIGHT
        }
    }

    /**
     * 按三桶配额（每桶保底最多 [perBucketQuota] 个彼此不高度重叠的优胜框）挑出至多 [maxTotal] 个候选下标。
     */
    fun selectIndices(
        candidates: List<FunnelCandidate>,
        originalAspect: Float = 1f,
        maxTotal: Int = DEFAULT_MAX_SHORTLIST,
        perBucketQuota: Int = 8,
    ): List<Int> {
        if (candidates.size <= maxTotal) return candidates.map { it.index }

        val ranked = candidates.sortedWith(
            compareByDescending<FunnelCandidate> { it.safeToKeep }
                .thenByDescending { it.stage1Score }
        )

        val picked = ArrayList<FunnelCandidate>(maxTotal)
        val pickedIndices = HashSet<Int>(maxTotal)

        fun pickFrom(pool: List<FunnelCandidate>, limit: Int, iouLimit: Float) {
            var count = 0
            for (cand in pool) {
                if (count >= limit || picked.size >= maxTotal) break
                if (cand.index in pickedIndices) continue
                if (picked.any { iou(it.rect, cand.rect) >= iouLimit }) continue
                picked += cand
                pickedIndices += cand.index
                count++
            }
        }

        val byBucket = ranked.groupBy { bucketOf(it, originalAspect) }
        for (intent in listOf(CompositionIntent.REFINE, CompositionIntent.CINEMATIC, CompositionIntent.FOCUS_TIGHT)) {
            pickFrom(byBucket[intent].orEmpty(), perBucketQuota, iouLimit = 0.72f)
        }
        // 名额未满时从全局高分池顺次补齐（放宽 IoU 上限到 0.88 仅排除近重复）
        if (picked.size < maxTotal) {
            pickFrom(ranked, maxTotal - picked.size, iouLimit = 0.88f)
        }
        if (picked.size < maxTotal) {
            for (cand in ranked) {
                if (picked.size >= maxTotal) break
                if (pickedIndices.add(cand.index)) picked += cand
            }
        }
        return picked.map { it.index }
    }

    private fun iou(a: NormalizedRect, b: NormalizedRect): Float {
        val ix0 = maxOf(a.left, b.left)
        val iy0 = maxOf(a.top, b.top)
        val ix1 = minOf(a.right, b.right)
        val iy1 = minOf(a.bottom, b.bottom)
        if (ix1 <= ix0 || iy1 <= iy0) return 0f
        val inter = (ix1 - ix0) * (iy1 - iy0)
        val union = a.area + b.area - inter
        return if (union > 1e-6f) inter / union else 0f
    }

    private val WIDE_LABELS = setOf("16:9", "2.39:1", "21:9", "3:2", "16:10")
}
