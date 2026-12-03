package com.galleryai.composition.perception

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import com.galleryai.composition.api.NormalizedRect
import com.galleryai.composition.util.rethrowIfCancellation
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.FloatBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * GAICv2（MobileNetV2 + Pure RoIAlignAvg & RoDAlignAvg）端侧专职裁切评分器（Phase 2 §3.2）：
 * - 单次前向提取整图特征并一次性对 K 个候选框完成 RoI/RoD 评估（替代反复裁小图跑 CNN 的视角盲区）；
 * - 通过 [OrtSessionManager] 按需加载与空闲自动回收（CPU EP）。
 */
@Singleton
class CroppingNetScorer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessionManager: OrtSessionManager,
) {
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

    /**
     * 对单个图像与一批归一化裁切框 [rects] 执行一次性 RoI+RoD 批量打分，返回等长 MOS 评分列表（~1..5）；
     * 模型缺失或加载失败时返回 null。
     */
    fun scoreBoxes(bitmap: Bitmap, rects: List<NormalizedRect>): List<Float>? {
        if (rects.isEmpty() || bitmap.width <= 0 || bitmap.height <= 0) return null
        return try {
            sessionManager.withSession(SESSION_KEY, ::loadSession) { ortEnv, s ->
                val (nw, nh) = GaicMath.computeTargetSize(bitmap.width, bitmap.height)
                val imageInput = prepareNormalizedImage(bitmap, nw, nh)
                val boxesInput = GaicMath.packBoxes(rects, nw, nh)

                val imageTensor = OnnxTensor.createTensor(
                    ortEnv,
                    FloatBuffer.wrap(imageInput),
                    longArrayOf(1L, 3L, nh.toLong(), nw.toLong()),
                )
                val boxesTensor = OnnxTensor.createTensor(
                    ortEnv,
                    FloatBuffer.wrap(boxesInput),
                    longArrayOf(rects.size.toLong(), 4L),
                )
                try {
                    s.run(mapOf("image" to imageTensor, "boxes" to boxesTensor)).use { results ->
                        val out = results[0].value as? FloatArray
                            ?: (results[0] as? OnnxTensor)?.let { t ->
                                FloatArray(rects.size).also { arr -> t.floatBuffer.get(arr) }
                            }
                        if (out == null || out.size < rects.size) null else out.toList()
                    }
                } finally {
                    imageTensor.close()
                    boxesTensor.close()
                }
            }
        } catch (t: Throwable) {
            t.rethrowIfCancellation()
            null
        }
    }

    private fun prepareNormalizedImage(bitmap: Bitmap, nw: Int, nh: Int): FloatArray {
        val scaled = if (bitmap.width == nw && bitmap.height == nh) bitmap
        else Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        val n = nw * nh
        val pixels = IntArray(n)
        scaled.getPixels(pixels, 0, nw, 0, 0, nw, nh)
        if (scaled !== bitmap) scaled.recycle()

        val chw = FloatArray(3 * n)
        val inv255 = 1f / 255f
        for (i in 0 until n) {
            val p = pixels[i]
            chw[i] = (((p shr 16) and 0xFF) * inv255 - MEAN_R) / STD_R
            chw[n + i] = (((p shr 8) and 0xFF) * inv255 - MEAN_G) / STD_G
            chw[2 * n + i] = ((p and 0xFF) * inv255 - MEAN_B) / STD_B
        }
        return chw
    }

    companion object {
        const val SESSION_KEY = "gaic_mobilenetv2"
        const val ASSET_PATH = "models/gaic_mobilenetv2.onnx"
        private const val MEAN_R = 0.485f
        private const val MEAN_G = 0.456f
        private const val MEAN_B = 0.406f
        private const val STD_R = 0.229f
        private const val STD_G = 0.224f
        private const val STD_B = 0.225f
    }
}

internal object GaicMath {

    /**
     * 对齐 GAIC 推理缩放口径：短边缩放至 256px 且宽高对齐 32 的整数倍（MobileNetV2 步幅 32 要求）。
     */
    fun computeTargetSize(srcW: Int, srcH: Int): Pair<Int, Int> {
        val w = srcW.coerceAtLeast(1)
        val h = srcH.coerceAtLeast(1)
        val scale = 256f / minOf(w, h)
        val nw = ((w * scale / 32f).roundToInt() * 32).coerceIn(256, 512)
        val nh = ((h * scale / 32f).roundToInt() * 32).coerceIn(256, 512)
        return nw to nh
    }

    fun packBoxes(rects: List<NormalizedRect>, nw: Int, nh: Int): FloatArray {
        val maxX = (nw - 1).toFloat().coerceAtLeast(1f)
        val maxY = (nh - 1).toFloat().coerceAtLeast(1f)
        val out = FloatArray(rects.size * 4)
        for (i in rects.indices) {
            val r = rects[i]
            val x1 = (r.left * maxX).coerceIn(0f, maxX - 1f)
            val y1 = (r.top * maxY).coerceIn(0f, maxY - 1f)
            val x2 = (r.right * maxX).coerceIn(x1 + 1f, maxX)
            val y2 = (r.bottom * maxY).coerceIn(y1 + 1f, maxY)
            out[i * 4] = x1
            out[i * 4 + 1] = y1
            out[i * 4 + 2] = x2
            out[i * 4 + 3] = y2
        }
        return out
    }

    /**
     * 将单批 GAIC MOS 原始分转换为相对于原图的排序增益（限幅 [-0.14f, +0.16f]）。
     */
    fun relativeRankBoost(candidateGaic: Float?, originalGaic: Float?): Float {
        if (candidateGaic == null || originalGaic == null || candidateGaic.isNaN() || originalGaic.isNaN()) {
            return 0f
        }
        return ((candidateGaic - originalGaic) / 2.5f).coerceIn(-0.14f, 0.16f) * 0.85f
    }
}
