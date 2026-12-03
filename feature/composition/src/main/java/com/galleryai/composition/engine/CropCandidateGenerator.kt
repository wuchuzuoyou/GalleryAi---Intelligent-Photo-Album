package com.galleryai.composition.engine

import android.graphics.RectF
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class CropCandidateGenerator @Inject constructor() {

    data class CropCandidate(
        val rect: RectF,     // normalized [0,1] coordinates in the original image
        val aspectLabel: String,
    )

    companion object {
        // User preference: re-composed photos should favor these landscape ratios
        val PRIORITY_LABELS = setOf("4:3", "3:2")
    }

    // Priority landscape ratios get a denser candidate grid (more scales + full anchor set)
    private val priorityAspects = listOf(
        4f / 3f to "4:3",
        3f / 2f to "3:2",
    )

    private val otherAspects = listOf(
        3f / 4f to "3:4",
        2f / 3f to "2:3",
        16f / 9f to "16:9",
        9f / 16f to "9:16",
        1f to "1:1",
    )

    // M6:全部画幅(题材预设从这里面挑优先项)
    private val allAspects = priorityAspects + otherAspects

    // Where the subject sits inside the crop: center, rule-of-thirds and golden-ratio points
    private val fullAnchors = listOf(
        0.5f to 0.5f,
        1f / 3f to 1f / 3f, 2f / 3f to 1f / 3f,
        1f / 3f to 2f / 3f, 2f / 3f to 2f / 3f,
        0.382f to 0.382f, 0.618f to 0.382f,
        0.382f to 0.618f, 0.618f to 0.618f,
    )

    // Secondary ratios only use the strongest anchors to keep the total candidate count balanced
    private val basicAnchors = listOf(
        0.5f to 0.5f,
        1f / 3f to 1f / 3f, 2f / 3f to 1f / 3f,
        1f / 3f to 2f / 3f, 2f / 3f to 2f / 3f,
    )

    private val priorityScales = listOf(1.0f, 0.9f, 0.8f, 0.7f)
    private val baseScales = listOf(1.0f, 0.85f, 0.7f)

    fun generate(
        subjectCenterX: Float,
        subjectCenterY: Float,
        imageWidth: Int,
        imageHeight: Int,
        subjectBBox: android.graphics.RectF? = null,
        preferredAspects: Set<String> = PRIORITY_LABELS,
        /**
         * 主导水平线的归一化 y,<0 = 未检出。
         *
         * 有值时额外生成"地平线压在三分线上"的候选(见 [horizonQuads])。
         * 旧实现纯枚举网格(画幅×尺度×锚点),完全不知道自己正在把一条地平线
         * 切在画面正中间——那正是《构图与取舍》gl-03 判为最差的位置。
         */
        horizonY: Float = -1f,
    ): List<CropCandidate> {
        val sx = subjectCenterX.coerceIn(0f, 1f)
        val sy = subjectCenterY.coerceIn(0f, 1f)
        val imgAspect = imageWidth.toFloat() / imageHeight

        val candidates = mutableListOf<CropCandidate>()
        // M6:题材驱动的画幅优先级——题材推荐画幅用密集网格 + 全锚点,
        // 其余画幅维持基础网格,避免候选总数膨胀。
        for ((ratio, label) in allAspects) {
            val preferred = label in preferredAspects
            appendCandidates(
                candidates, ratio, label,
                if (preferred) priorityScales else baseScales,
                if (preferred) fullAnchors else basicAnchors,
                sx, sy, imgAspect, subjectBBox,
            )
        }

        // P1 补充:每个优先比例追加一个"主体贴合"候选——
        // 主体框外扩 25% 为裁剪框(bbox 居中)。大主体此前因放不进小尺度被跳过,
        // 近景特写从此也有不截断主体的建议。
        if (subjectBBox != null && !subjectBBox.isEmpty) {
            val bw = subjectBBox.width()
            val bh = subjectBBox.height()
            for ((ratio, label) in allAspects) {
                if (label !in preferredAspects) continue
                val maxW: Float
                val maxH: Float
                if (ratio >= imgAspect) { maxW = 1f; maxH = imgAspect / ratio } else { maxH = 1f; maxW = ratio / imgAspect }
                val fitScale = maxOf(bw * 1.25f / maxW, bh * 1.25f / maxH)
                if (fitScale > 1f) continue
                val cW = maxW * fitScale
                val cH = maxH * fitScale
                val left = (subjectBBox.centerX() - cW / 2f).coerceIn(0f, 1f - cW)
                val top = (subjectBBox.centerY() - cH / 2f).coerceIn(0f, 1f - cH)
                candidates.add(CropCandidate(RectF(left, top, left + cW, top + cH), label))
            }
        }

        // M8:地平线对齐候选——把主导水平线压到上/下三分线。
        // 每画幅最多 2 条(两个三分位各一),只对优先画幅生成,避免池子膨胀。
        var horizonCount = 0
        if (horizonY > 0f) {
            val hasBox = subjectBBox != null && !subjectBBox.isEmpty
            for ((label, q) in horizonCandidates(
                imageWidth = imageWidth, imageHeight = imageHeight,
                subjectCenterX = sx,
                preferredAspects = preferredAspects,
                horizonY = horizonY,
                bboxLeft = subjectBBox?.left ?: 0f,
                bboxTop = subjectBBox?.top ?: 0f,
                bboxRight = subjectBBox?.right ?: 0f,
                bboxBottom = subjectBBox?.bottom ?: 0f,
                hasSubject = hasBox,
            )) {
                candidates.add(CropCandidate(RectF(q[0], q[1], q[2], q[3]), label))
                horizonCount++
            }
        }

        // v2.9.1 兜底:极端比例(如 0.4:1 长截图)或超大主体下,所有画幅的
        // 最大裁剪框都装不下主体 → 全部被跳过,生成器返回空,推荐只剩旋转候选。
        if (candidates.isEmpty()) {
            for ((label, quad) in fallbackQuads(
                bboxLeft = subjectBBox?.left ?: 0f, bboxTop = subjectBBox?.top ?: 0f,
                bboxRight = subjectBBox?.right ?: 0f, bboxBottom = subjectBBox?.bottom ?: 0f,
                hasSubject = subjectBBox != null && !subjectBBox.isEmpty,
            )) {
                candidates.add(CropCandidate(RectF(quad[0], quad[1], quad[2], quad[3]), label))
            }
        }

        val deduped = deduplicate(candidates)
        // M8 诊断:带地平线时到底多加了几条。没有这行就无法在真机上回答
        // "地平线候选生效了吗"——池子最终数量会被粗筛/热力图补入改写,
        // 只能在生成出口处快照。
        if (EngineLog.enabled) EngineLog.i(
            "CropGen",
            "raw=" + candidates.size + " dedup=" + deduped.size + " horizon=" + horizonCount +
                " hy=" + String.format(java.util.Locale.US, "%.3f", horizonY) +
                " preferred=" + preferredAspects.joinToString("/")
        )
        return deduped
    }

    /**
     * 候选为空时的保底(v2.9.1):① 全幅(必有且有效);② 主体贴合框
     * (bbox 外扩 25% 夹回图内)。返回 (label, [l,t,r,b]) 纯 float 口径,JVM 可测。
     */
    internal fun fallbackQuads(
        bboxLeft: Float, bboxTop: Float, bboxRight: Float, bboxBottom: Float,
        hasSubject: Boolean,
    ): List<Pair<String, FloatArray>> {
        val out = mutableListOf(Pair("原图", floatArrayOf(0f, 0f, 1f, 1f)))
        if (!hasSubject) return out
        val cW = ((bboxRight - bboxLeft) * 1.25f).coerceAtMost(1f)
        val cH = ((bboxBottom - bboxTop) * 1.25f).coerceAtMost(1f)
        if (cW >= 1f && cH >= 1f) return out
        val left = ((bboxLeft + bboxRight) / 2f - cW / 2f).coerceIn(0f, 1f - cW)
        val top = ((bboxTop + bboxBottom) / 2f - cH / 2f).coerceIn(0f, 1f - cH)
        out.add(Pair("主体贴合", floatArrayOf(left, top, left + cW, top + cH)))
        return out
    }

    private fun appendCandidates(
        out: MutableList<CropCandidate>,
        ratio: Float,
        label: String,
        scales: List<Float>,
        anchors: List<Pair<Float, Float>>,
        sx: Float,
        sy: Float,
        imgAspect: Float,
        subjectBBox: android.graphics.RectF?,
    ) {
        // Largest crop of this exact aspect ratio that fits inside the image,
        // expressed in normalized coordinates
        val maxW: Float
        val maxH: Float
        if (ratio >= imgAspect) {
            maxW = 1f
            maxH = imgAspect / ratio
        } else {
            maxH = 1f
            maxW = ratio / imgAspect
        }

        // P1:主体框已知时,放不进该尺度裁剪框的候选直接跳过——主体截断是硬伤
        val bw = subjectBBox?.width() ?: 0f
        val bh = subjectBBox?.height() ?: 0f

        for (scale in scales) {
            val cW = maxW * scale
            val cH = maxH * scale
            if (subjectBBox != null && (bw > cW || bh > cH)) continue

            for ((ax, ay) in anchors) {
                // Place the subject at (ax, ay) of the crop, clamped so the crop
                // always stays fully inside the image with its ratio intact
                val left0 = sx - ax * cW
                val top0 = sy - ay * cH
                var left = left0.coerceIn(0f, 1f - cW)
                var top = top0.coerceIn(0f, 1f - cH)
                // P1:再夹紧保证主体框完整包含在裁剪内(平移裁剪框而非截断主体)
                if (subjectBBox != null) {
                    left = left.coerceIn(
                        (subjectBBox.right - cW).coerceAtLeast(0f),
                        subjectBBox.left.coerceAtMost(1f - cW),
                    )
                    top = top.coerceIn(
                        (subjectBBox.bottom - cH).coerceAtLeast(0f),
                        subjectBBox.top.coerceAtMost(1f - cH),
                    )
                }
                out.add(CropCandidate(RectF(left, top, left + cW, top + cH), label))
            }
        }
    }

    /**
     * 地平线对齐候选(纯 float 口径,JVM 可测)。
     *
     * 《构图与取舍》gl-03:地平线居中是最差的位置,压在 1/3 / 2/3 线上最好。
     * 给定水平线的 y,反解出能把它准确放到三分位上的裁剪框:
     * 裁剪高度有上限 `min(hy/t, (1-hy)/(1-t))`,否则放不平;
     * 在此上限内取该画幅**最大**的裁剪(尽量多留内容)。
     *
     * 三条"宁可不生成"的闸门——生成一条对不齐的候选比不生成更糟,
     * 它会占一个评分名额,还可能因为别的轴得分高被推荐出去:
     * 1. 高度低于该画幅最大高的 [minHeightFraction] → 只剩一条细带,不像裁剪;
     * 2. 夹回图内后地平线实际位置偏离目标超过 [tolerance] → 对不齐;
     * 3. 主体框塞不进裁剪 → 必然截断主体(P1 铁律)。
     */
    internal fun horizonQuads(
        horizonY: Float,
        imgAspect: Float,
        aspectRatio: Float,
        subjectCenterX: Float,
        bboxLeft: Float = 0f,
        bboxTop: Float = 0f,
        bboxRight: Float = 0f,
        bboxBottom: Float = 0f,
        hasSubject: Boolean = false,
        minHeightFraction: Float = 0.55f,
        tolerance: Float = 0.04f,
    ): List<FloatArray> {
        if (horizonY !in 0.02f..0.98f) return emptyList()
        if (!(imgAspect > 0f) || !(aspectRatio > 0f)) return emptyList()
        val maxW: Float
        val maxH: Float
        if (aspectRatio >= imgAspect) {
            maxW = 1f
            maxH = imgAspect / aspectRatio
        } else {
            maxH = 1f
            maxW = aspectRatio / imgAspect
        }
        val bowl = mutableListOf<FloatArray>()
        for (t in floatArrayOf(1f / 3f, 2f / 3f)) {
            val allowedH = minOf(horizonY / t, (1f - horizonY) / (1f - t))
            var cH = minOf(maxH, allowedH)
            if (cH < maxH * minHeightFraction) continue
            var cW = cH * aspectRatio / imgAspect
            if (cW > maxW) {
                cW = maxW
                cH = cW * imgAspect / aspectRatio
            }
            if (hasSubject) {
                val bw = bboxRight - bboxLeft
                val bh = bboxBottom - bboxTop
                if (bw > cW || bh > cH) continue
            }
            val top = (horizonY - t * cH).coerceIn(0f, (1f - cH).coerceAtLeast(0f))
            if (abs((horizonY - top) / cH - t) > tolerance) continue
            var left = (subjectCenterX - cW / 2f).coerceIn(0f, (1f - cW).coerceAtLeast(0f))
            if (hasSubject) {
                val lo = (bboxRight - cW).coerceAtLeast(0f)
                val hi = bboxLeft.coerceAtMost(1f - cW)
                if (lo > hi) continue
                left = left.coerceIn(lo, hi)
            }
            bowl.add(floatArrayOf(left, top, left + cW, top + cH))
        }
        return bowl
    }

    /**
     * 按画幅把 [horizonQuads] 铺一遍,返回 (画幅标签, 四边形) ——纯 float 口径,
     * 让"到底往池子里加了哪些画幅的候选"这件事可以在 JVM 上断言
     * (generate() 返回的 RectF 在单测里是零值壳,断不出几何)。
     */
    internal fun horizonCandidates(
        imageWidth: Int,
        imageHeight: Int,
        subjectCenterX: Float,
        preferredAspects: Set<String>,
        horizonY: Float,
        bboxLeft: Float = 0f,
        bboxTop: Float = 0f,
        bboxRight: Float = 0f,
        bboxBottom: Float = 0f,
        hasSubject: Boolean = false,
    ): List<Pair<String, FloatArray>> {
        if (!(imageWidth > 0) || !(imageHeight > 0)) return emptyList()
        val imgAspect = imageWidth.toFloat() / imageHeight
        val out = mutableListOf<Pair<String, FloatArray>>()
        for ((ratio, label) in allAspects) {
            if (label !in preferredAspects) continue
            for (q in horizonQuads(
                horizonY = horizonY,
                imgAspect = imgAspect,
                aspectRatio = ratio,
                subjectCenterX = subjectCenterX,
                bboxLeft = bboxLeft, bboxTop = bboxTop,
                bboxRight = bboxRight, bboxBottom = bboxBottom,
                hasSubject = hasSubject,
            )) {
                out.add(Pair(label, q))
            }
        }
        return out
    }

    private fun deduplicate(candidates: List<CropCandidate>): List<CropCandidate> {
        val result = mutableListOf<CropCandidate>()
        for (c in candidates) {
            val isDupe = result.any { existing ->
                abs(existing.rect.left - c.rect.left) < 0.02f &&
                abs(existing.rect.top - c.rect.top) < 0.02f &&
                abs(existing.rect.width() - c.rect.width()) < 0.02f &&
                abs(existing.rect.height() - c.rect.height()) < 0.02f
            }
            if (!isDupe) result.add(c)
        }
        return result
    }
}
