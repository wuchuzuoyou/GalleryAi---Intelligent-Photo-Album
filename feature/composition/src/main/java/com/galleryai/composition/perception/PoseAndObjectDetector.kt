package com.galleryai.composition.perception

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.galleryai.composition.api.NormalizedRect
import com.galleryai.composition.ranking.DetectedPerson
import com.galleryai.composition.ranking.PoseKeypoints17
import com.galleryai.composition.util.rethrowIfCancellation
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.FloatBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * 端侧 YOLO11n-pose 人物框与 COCO 17 关键点检测器（Phase 2 §3.3）：
 * - 输入：[1, 3, 384, 384] NCHW float32 RGB [0..1]（等比 letterbox 填充灰边 114/255）；
 * - 输出：[1, 56, 3024] -> 4(cx,cy,w,h) + 1(conf) + 17*3(kx,ky,kconf)；
 * - 统一交由 [OrtSessionManager] 按需加载与 60s 空闲回收（CPU EP，严守 XNNPACK/QNN 崩溃红线）。
 */
@Singleton
class PoseAndObjectDetector @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessionManager: OrtSessionManager,
) {
    data class PoseDetectionResult(
        val people: List<DetectedPerson>,
        val available: Boolean,
    )

    private fun loadSession(ortEnv: OrtEnvironment): OrtSession? {
        val modelBytes = try {
            context.assets.open(ASSET_PATH).readBytes()
        } catch (_: Exception) {
            return null
        }
        return try {
            sessionManager.createCpuSession(
                ortEnv = ortEnv,
                modelBytes = modelBytes,
                intraOpThreads = 4,
            )
        } catch (t: Throwable) {
            t.rethrowIfCancellation()
            null
        }
    }

    fun detect(bitmap: Bitmap): PoseDetectionResult {
        if (bitmap.width <= 0 || bitmap.height <= 0) {
            return PoseDetectionResult(emptyList(), available = false)
        }
        return try {
            val decoded = sessionManager.withSession(SESSION_KEY, ::loadSession) { ortEnv, s ->
                val lb = YoloPoseDecoder.computeLetterbox(bitmap.width, bitmap.height, INPUT_SIZE)
                val input = prepareLetterboxInput(bitmap, lb)
                val tensor = OnnxTensor.createTensor(
                    ortEnv,
                    FloatBuffer.wrap(input),
                    longArrayOf(1L, 3L, INPUT_SIZE.toLong(), INPUT_SIZE.toLong()),
                )
                try {
                    val inputName = s.inputNames.first()
                    s.run(mapOf(inputName to tensor)).use { results ->
                        val outTensor = results[0] as? OnnxTensor ?: return@withSession null
                        val shape = outTensor.info.shape
                        if (shape.size < 3 || shape[1].toInt() < 56) return@withSession null
                        val channels = shape[1].toInt()
                        val numAnchors = shape[2].toInt()
                        val buf = outTensor.floatBuffer
                        val raw = FloatArray(channels * numAnchors)
                        buf.get(raw)
                        YoloPoseDecoder.decodeOutput(
                            outputChannelsFirst = raw,
                            numChannels = channels,
                            numAnchors = numAnchors,
                            letterbox = lb,
                        )
                    }
                } finally {
                    tensor.close()
                }
            }
            if (decoded == null) {
                PoseDetectionResult(emptyList(), available = false)
            } else {
                PoseDetectionResult(decoded, available = true)
            }
        } catch (t: Throwable) {
            t.rethrowIfCancellation()
            PoseDetectionResult(emptyList(), available = false)
        }
    }

    private fun prepareLetterboxInput(bitmap: Bitmap, lb: YoloPoseDecoder.LetterboxInfo): FloatArray {
        val dst = Bitmap.createBitmap(lb.dstSize, lb.dstSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(dst)
        canvas.drawColor(Color.rgb(114, 114, 114))
        val left = lb.padX.roundToInt()
        val top = lb.padY.roundToInt()
        val dstRect = Rect(left, top, left + lb.scaledW, top + lb.scaledH)
        canvas.drawBitmap(bitmap, null, dstRect, Paint(Paint.FILTER_BITMAP_FLAG))

        val n = lb.dstSize * lb.dstSize
        val pixels = IntArray(n)
        dst.getPixels(pixels, 0, lb.dstSize, 0, 0, lb.dstSize, lb.dstSize)
        dst.recycle()

        val chw = FloatArray(3 * n)
        val inv255 = 1f / 255f
        for (i in 0 until n) {
            val p = pixels[i]
            chw[i] = ((p shr 16) and 0xFF) * inv255
            chw[n + i] = ((p shr 8) and 0xFF) * inv255
            chw[2 * n + i] = (p and 0xFF) * inv255
        }
        return chw
    }

    companion object {
        const val SESSION_KEY = "yolo11n_pose"
        const val ASSET_PATH = "models/yolo11n_pose.onnx"
        const val INPUT_SIZE = 384
    }
}

/**
 * 纯 Kotlin YOLO11n-pose Letterbox 与张量后处理解码器（可在 JVM 单元测试直接验证）。
 */
internal object YoloPoseDecoder {

    data class LetterboxInfo(
        val scale: Float,
        val padX: Float,
        val padY: Float,
        val scaledW: Int,
        val scaledH: Int,
        val dstSize: Int = 384,
    )

    fun computeLetterbox(srcW: Int, srcH: Int, dstSize: Int = 384): LetterboxInfo {
        val sw = srcW.coerceAtLeast(1)
        val sh = srcH.coerceAtLeast(1)
        val scale = minOf(dstSize.toFloat() / sw, dstSize.toFloat() / sh)
        val scaledW = kotlin.math.round(sw * scale).toInt().coerceIn(1, dstSize)
        val scaledH = kotlin.math.round(sh * scale).toInt().coerceIn(1, dstSize)
        val padX = (dstSize - scaledW) * 0.5f
        val padY = (dstSize - scaledH) * 0.5f
        return LetterboxInfo(scale, padX, padY, scaledW, scaledH, dstSize)
    }

    fun decodeOutput(
        outputChannelsFirst: FloatArray,
        numChannels: Int = 56,
        numAnchors: Int = 3024,
        letterbox: LetterboxInfo,
        confThreshold: Float = 0.28f,
        iouThreshold: Float = 0.45f,
        maxDetections: Int = 8,
    ): List<DetectedPerson> {
        if (numChannels < 56 || numAnchors <= 0 || outputChannelsFirst.size < numChannels * numAnchors) {
            return emptyList()
        }
        val raw = mutableListOf<DetectedPerson>()
        val invW = 1f / letterbox.scaledW.coerceAtLeast(1).toFloat()
        val invH = 1f / letterbox.scaledH.coerceAtLeast(1).toFloat()

        for (a in 0 until numAnchors) {
            val conf = outputChannelsFirst[4 * numAnchors + a]
            if (conf < confThreshold || conf.isNaN()) continue

            val cx = outputChannelsFirst[a]
            val cy = outputChannelsFirst[numAnchors + a]
            val bw = outputChannelsFirst[2 * numAnchors + a]
            val bh = outputChannelsFirst[3 * numAnchors + a]
            if (bw <= 1f || bh <= 1f) continue

            val left = ((cx - bw * 0.5f - letterbox.padX) * invW).coerceIn(0f, 1f)
            val top = ((cy - bh * 0.5f - letterbox.padY) * invH).coerceIn(0f, 1f)
            val right = ((cx + bw * 0.5f - letterbox.padX) * invW).coerceIn(left, 1f)
            val bottom = ((cy + bh * 0.5f - letterbox.padY) * invH).coerceIn(top, 1f)
            if (right - left < 0.01f || bottom - top < 0.01f) continue

            val kps = ArrayList<Pair<Float, Float>>(17)
            val kpConfs = FloatArray(17)
            for (k in 0 until 17) {
                val base = 5 + k * 3
                val kx = ((outputChannelsFirst[base * numAnchors + a] - letterbox.padX) * invW).coerceIn(0f, 1f)
                val ky = ((outputChannelsFirst[(base + 1) * numAnchors + a] - letterbox.padY) * invH).coerceIn(0f, 1f)
                val kc = outputChannelsFirst[(base + 2) * numAnchors + a].coerceIn(0f, 1f)
                kps += kx to ky
                kpConfs[k] = kc
            }
            raw += DetectedPerson(
                box = NormalizedRect(left, top, right, bottom),
                confidence = conf.coerceIn(0f, 1f),
                pose = PoseKeypoints17(kps, kpConfs),
            )
        }
        if (raw.isEmpty()) return emptyList()
        raw.sortByDescending { it.confidence }

        val kept = ArrayList<DetectedPerson>(minOf(maxDetections, raw.size))
        for (cand in raw) {
            if (kept.size >= maxDetections) break
            val suppressed = kept.any { prev -> iou(prev.box, cand.box) >= iouThreshold }
            if (!suppressed) kept += cand
        }
        return kept
    }

    /**
     * 基于 COCO 17 关键点（0=鼻尖, 1..2=双眼, 3..4=双耳, 5..6=双肩）推算人物朝向（-1=朝左, 0=正面/未知, +1=朝右）。
     * 用于侧脸/半背身人像 ML Kit 漏检人脸时的视线留白（Lead Room）兜底。
     */
    fun inferFacingDir(pose: PoseKeypoints17, minConf: Float = 0.30f): Int {
        if (pose.points.size < 7 || pose.confidences.size < 7) return 0
        fun ok(idx: Int) = pose.confidences[idx] >= minConf
        if (!ok(0)) return 0
        val noseX = pose.points[0].first
        val lEar = ok(3)
        val rEar = ok(4)
        if (lEar && rEar) {
            val mid = (pose.points[3].first + pose.points[4].first) * 0.5f
            val span = kotlin.math.abs(pose.points[3].first - pose.points[4].first).coerceAtLeast(0.02f)
            val ratio = (noseX - mid) / span
            return when {
                ratio > 0.18f -> 1
                ratio < -0.18f -> -1
                else -> 0
            }
        }
        if (lEar || rEar) {
            val earX = if (lEar) pose.points[3].first else pose.points[4].first
            val dx = noseX - earX
            return when {
                dx > 0.012f -> 1
                dx < -0.012f -> -1
                else -> 0
            }
        }
        if (ok(1) && ok(2)) {
            val mid = (pose.points[1].first + pose.points[2].first) * 0.5f
            val span = kotlin.math.abs(pose.points[1].first - pose.points[2].first).coerceAtLeast(0.015f)
            val ratio = (noseX - mid) / span
            return when {
                ratio > 0.16f -> 1
                ratio < -0.16f -> -1
                else -> 0
            }
        }
        return 0
    }

    /**
     * 基于可见头部关键点 (0..4) 推算近似头部包围框，无明显头部点时回退人物框上缘。
     */
    fun inferHeadBox(
        pose: PoseKeypoints17,
        personBox: NormalizedRect,
        minConf: Float = 0.30f,
    ): NormalizedRect? {
        if (pose.points.size < 5 || pose.confidences.size < 5) return null
        val xs = mutableListOf<Float>()
        val ys = mutableListOf<Float>()
        for (i in 0..4) {
            if (pose.confidences[i] >= minConf) {
                xs += pose.points[i].first
                ys += pose.points[i].second
            }
        }
        if (xs.isEmpty()) return null
        val padX = (personBox.width * 0.18f).coerceIn(0.02f, 0.06f)
        val padY = (personBox.height * 0.10f).coerceIn(0.02f, 0.06f)
        val l = (xs.min() - padX).coerceIn(0f, 1f)
        val t = (ys.min() - padY).coerceIn(0f, 1f)
        val r = (xs.max() + padX).coerceIn(l + 0.02f, 1f)
        val b = (ys.max() + padY).coerceIn(t + 0.02f, 1f)
        return NormalizedRect(l, t, r, b)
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
}
