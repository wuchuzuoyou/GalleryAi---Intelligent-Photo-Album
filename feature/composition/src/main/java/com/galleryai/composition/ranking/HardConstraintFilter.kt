package com.galleryai.composition.ranking

import com.galleryai.composition.api.NormalizedRect
import kotlin.math.abs

/**
 * 源图物理分辨率与传感器规格（用于计算像素余量下限 A_min）。
 */
data class SourceImageMeta(
    val originalWidth: Int,
    val originalHeight: Int,
    val isRaw: Boolean = false,
) {
    val megaPixels: Float
        get() = (originalWidth.toLong() * originalHeight.toLong()).toFloat() / 1_000_000f

    val shortSide: Int get() = minOf(originalWidth, originalHeight).coerceAtLeast(0)
}

/**
 * COCO 17 关键点归一化坐标接口（为 Phase 2 YOLO11n-pose 预留无缝接入点）。
 */
data class PoseKeypoints17(
    val points: List<Pair<Float, Float>>, // (x, y) normalized [0..1], index 0..16
    val confidences: FloatArray,
)

/**
 * 端侧人物检测实体（含外接框、置信度与 COCO 17 关键点）。
 */
data class DetectedPerson(
    val box: NormalizedRect,
    val confidence: Float,
    val pose: PoseKeypoints17,
)

/**
 * 端侧硬约束过滤器与先验调整器（Phase 2 §3.3 & Phase 3 §5.3 纯 Kotlin 模块）：
 * 1. 动态像素余量下限 A_min：12MP 常规照兜底裁后短边 >= 1500px；高像素(>=36MP)或 RAW 允许更大胆二次构图(低至 16%)；
 * 2. 视线与运动方向留白（Lead Room Prior）：W_front > 1.35 * W_back 给加分，“面壁式”裁切给罚分；
 * 3. 人体 17 关键点解剖学禁止落刀带（±12% 肢体连线长度：颈/肘/腕/腰胯/膝/踝）与头部保护（供 YOLO11n-pose 接入）。
 */
object HardConstraintFilter {

    const val STANDARD_MIN_SHORT_PX = 1500
    const val HIGH_RES_MIN_SHORT_PX = 1200
    const val HIGH_MP_THRESHOLD = 36f

    /** 计算给定源图规格允许的最小归一化裁切面积比 A_min。 */
    fun minAllowedCropArea(meta: SourceImageMeta): Float {
        if (meta.originalWidth <= 0 || meta.originalHeight <= 0) return 0.25f
        val short = meta.shortSide.coerceAtLeast(1)
        return if (meta.isRaw || meta.megaPixels >= HIGH_MP_THRESHOLD) {
            val byPx = (HIGH_RES_MIN_SHORT_PX.toFloat() / short).let { it * it }
            maxOf(0.16f, byPx).coerceAtMost(0.95f)
        } else {
            val targetShort = minOf(STANDARD_MIN_SHORT_PX, short)
            val linearRatio = targetShort.toFloat() / short
            (linearRatio * linearRatio).coerceIn(0.22f, 0.95f)
        }
    }

    /** 检查候选裁切框在真实像素层面是否满足分辨率保底。 */
    fun meetsPixelReserve(rect: NormalizedRect, meta: SourceImageMeta): Boolean {
        if (meta.originalWidth <= 0 || meta.originalHeight <= 0) return true
        val croppedShort = minOf(rect.width * meta.originalWidth, rect.height * meta.originalHeight)
        val requiredShort = if (meta.isRaw || meta.megaPixels >= HIGH_MP_THRESHOLD) {
            minOf(HIGH_RES_MIN_SHORT_PX, meta.shortSide).toFloat()
        } else {
            minOf(STANDARD_MIN_SHORT_PX, meta.shortSide).toFloat()
        }
        return croppedShort >= requiredShort * 0.98f
    }

    /**
     * 视线方向留白打分调整 [-0.05f, +0.04f]：
     * @param facingDir -1 = 朝左，+1 = 朝右，0 = 正面/未知。
     */
    fun leadRoomAdjustment(
        crop: NormalizedRect,
        faceBox: NormalizedRect?,
        facingDir: Int,
    ): Float {
        if (faceBox == null || facingDir == 0 || crop.width <= 1e-4f) return 0f
        val leftMargin = (faceBox.left - crop.left).coerceAtLeast(0f)
        val rightMargin = (crop.right - faceBox.right).coerceAtLeast(0f)
        val front = if (facingDir < 0) leftMargin else rightMargin
        val back = if (facingDir < 0) rightMargin else leftMargin
        if (front + back < 0.03f) return 0f
        return when {
            front >= 1.35f * back.coerceAtLeast(0.01f) -> 0.035f
            front < 0.70f * back -> -0.045f
            else -> 0f
        }
    }

    /**
     * 基于 17 关键点检查底边是否落入解剖学禁止落刀带（±12% 肢体节段）或切穿头部。
     * 返回安全乘数 [0.35f, 1.0f]。
     */
    fun evaluateSkeletonSafety(crop: NormalizedRect, pose: PoseKeypoints17, minConf: Float = 0.35f): Float {
        if (pose.points.size < 17 || pose.confidences.size < 17) return 1f
        fun valid(idx: Int) = pose.confidences[idx] >= minConf
        fun pt(idx: Int) = pose.points[idx]

        // 头部关键点 (0=nose, 1..2=eyes, 3..4=ears) 若在原始框内且被切出底/顶，直接一票重罚
        val headIndices = (0..4).filter { valid(it) }
        for (hi in headIndices) {
            val (hx, hy) = pt(hi)
            if (hx < crop.left || hx > crop.right || hy < crop.top || hy > crop.bottom) {
                return 0.35f
            }
        }

        // 底边禁区：若某关键点位于裁切左右范围内且临近 crop.bottom ± 12% 关联骨段，则重罚
        // 关节对：(关键点, 参考邻近关节) —— 覆盖 肘(7/8)、腕(9/10)、胯(11/12)、膝(13/14)、踝(15/16)
        val jointPairs = listOf(
            7 to 5, 8 to 6,       // elbows vs shoulders
            9 to 7, 10 to 8,      // wrists vs elbows
            11 to 5, 12 to 6,     // hips vs shoulders
            13 to 11, 14 to 12,   // knees vs hips
            15 to 13, 16 to 14,   // ankles vs knees
        )
        var worst = 1.0f
        for ((joint, ref) in jointPairs) {
            if (!valid(joint) || !valid(ref)) continue
            val (jx, jy) = pt(joint)
            if (jx !in crop.left..crop.right) continue
            val (_, ry) = pt(ref)
            val band = (abs(jy - ry) * 0.12f).coerceIn(0.015f, 0.045f)
            if (abs(crop.bottom - jy) <= band) {
                worst = minOf(worst, 0.55f)
            }
        }
        return worst
    }

    /**
     * 多人姿态与边界路人截断综合保护 [0.35f, 1.0f]：
     * 1. 主体人物执行头部防切穿 + 关节禁止落刀带检查；
     * 2. 背景路人/边际人物若被完整剔除（覆盖率 < 8%）不罚分；若从身体中间被半截切在画框边缘（覆盖率 8%~72%）重罚。
     */
    fun evaluatePeopleSafety(
        crop: NormalizedRect,
        people: List<DetectedPerson>,
        subjectBox: NormalizedRect? = null,
    ): Float {
        if (people.isEmpty()) return 1f
        val maxArea = people.maxOf { it.box.area }.coerceAtLeast(1e-4f)
        fun subjectOverlap(box: NormalizedRect): Float {
            if (subjectBox == null) return 0f
            val sx0 = maxOf(subjectBox.left, box.left)
            val sy0 = maxOf(subjectBox.top, box.top)
            val sx1 = minOf(subjectBox.right, box.right)
            val sy1 = minOf(subjectBox.bottom, box.bottom)
            val sa = if (sx1 > sx0 && sy1 > sy0) (sx1 - sx0) * (sy1 - sy0) else 0f
            return sa / box.area.coerceAtLeast(1e-4f)
        }
        val anyOverlapsSubject = subjectBox != null && people.any { subjectOverlap(it.box) >= 0.25f }
        var worst = 1f
        for (person in people) {
            val pArea = person.box.area.coerceAtLeast(1e-4f)
            val ix0 = maxOf(crop.left, person.box.left)
            val iy0 = maxOf(crop.top, person.box.top)
            val ix1 = minOf(crop.right, person.box.right)
            val iy1 = minOf(crop.bottom, person.box.bottom)
            val interArea = if (ix1 > ix0 && iy1 > iy0) (ix1 - ix0) * (iy1 - iy0) else 0f
            val coverage = (interArea / pArea).coerceIn(0f, 1f)

            val isPrimary = if (anyOverlapsSubject) {
                subjectOverlap(person.box) >= 0.25f
            } else {
                pArea >= maxArea * 0.55f
            }

            if (isPrimary) {
                if (coverage < 0.72f) {
                    worst = minOf(worst, (0.45f + 0.55f * coverage).coerceIn(0.35f, 1f))
                }
                if (coverage >= 0.08f) {
                    worst = minOf(worst, evaluateSkeletonSafety(crop, person.pose))
                    // 头部/轮廓贴边紧绷惩罚（非全幅满构图时，头顶/侧脸距框边 < 1.8% 施加轻度安全降权）
                    if (crop.height < 0.88f && person.pose.points.size >= 5 && person.pose.confidences.size >= 5) {
                        for (hi in 0..4) {
                            if (person.pose.confidences[hi] < 0.35f) continue
                            val (hx, hy) = person.pose.points[hi]
                            val minEdge = minOf(hx - crop.left, crop.right - hx, hy - crop.top)
                            if (minEdge in 0f..0.018f) {
                                worst = minOf(worst, 0.78f)
                            }
                        }
                    }
                }
            } else {
                // 路人/边缘人物：要么完整保留(>72%)，要么干净裁出(<8%)；半截切穿边框重罚
                if (coverage in 0.08f..0.72f) {
                    worst = minOf(worst, 0.62f)
                } else if (coverage > 0.72f) {
                    worst = minOf(worst, evaluateSkeletonSafety(crop, person.pose))
                }
            }
        }
        return worst
    }
}
