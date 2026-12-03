package com.galleryai.composition.engine

import android.content.Context
import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.galleryai.composition.perception.OrtSessionManager
import com.galleryai.composition.util.rethrowIfCancellation
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.FloatBuffer
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NimaScorer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessionManager: OrtSessionManager,
) {
    private fun loadSession(ortEnv: OrtEnvironment): OrtSession? {
        val modelBytes = try {
            context.assets.open("models/nima_mobilenetv2.onnx").readBytes()
        } catch (_: Exception) {
            return null
        }
        // A2 推理后端实验结论(真机 <device> 实测,闭环):
        //   XNNPACK EP(createSession + 首推理验证的自动回退设计)在 createSession
        //   阶段直接触发 ORT C++ 层 std::terminate → 进程 abort(tombstone 崩溃,
        //   Abort message: 'terminating')。abort 无法被 Java try/catch 捕获,
        //   "EP 失败自动回退 CPU"对 session 创建型失败根本不成立 ⇒ CPU EP 定稿。
        // Q6:intra-op 4→8,批量推理在 8 核机上更快(纯线程划分,数学结果不变)
        val created = try {
            sessionManager.createCpuSession(
                ortEnv = ortEnv,
                modelBytes = modelBytes,
                intraOpThreads = 6,
            )
        } catch (t: Throwable) {
            t.rethrowIfCancellation()
            null
        }
        created?.let { runCatching { warmup(ortEnv, it) } }
        return created
    }

    private fun warmup(ortEnv: OrtEnvironment, s: OrtSession) {
        val dummy = FloatArray(INPUT_SIZE * INPUT_SIZE * 3)
        OnnxTensor.createTensor(
            ortEnv,
            FloatBuffer.wrap(dummy),
            longArrayOf(1, INPUT_SIZE.toLong(), INPUT_SIZE.toLong(), 3)
        ).use { tensor ->
            s.run(mapOf(s.inputNames.first() to tensor)).use { }
        }
    }

    /** A2 预热:App 启动后台调用,把"模型加载 + 首推理"成本挪出首次分析。 */
    fun preload() {
        sessionManager.preload(SESSION_KEY, ::loadSession)
    }

    fun score(bitmap: Bitmap): Float? {
        return try {
            sessionManager.withSession(SESSION_KEY, ::loadSession) { ortEnv, s ->
                val resized = Bitmap.createScaledBitmap(bitmap, INPUT_SIZE, INPUT_SIZE, true)
                val input = bitmapToFloatArray(resized)
                if (resized !== bitmap) resized.recycle()

                val tensor = OnnxTensor.createTensor(
                    ortEnv,
                    FloatBuffer.wrap(input),
                    longArrayOf(1, INPUT_SIZE.toLong(), INPUT_SIZE.toLong(), 3)
                )
                try {
                    val inputName = s.inputNames.first()
                    s.run(mapOf(inputName to tensor)).use { results ->
                        val output = results[0].value as? Array<FloatArray> ?: return@withSession null
                        val probs = output[0]
                        var meanScore = 0f
                        for (i in probs.indices) {
                            meanScore += (i + 1) * probs[i]
                        }
                        meanScore
                    }
                } finally {
                    tensor.close()
                }
            }
        } catch (t: Throwable) {
            t.rethrowIfCancellation()
            null
        }
    }

    /**
     * 批量评分:输入任意尺寸位图列表,内部统一缩放到 224 后
     * 拼成 [N,224,224,3] 张量**一次推理**——替代逐候选单发(Q4)。
     */
    fun scoreBatch(bitmaps: List<Bitmap>): List<Float?> {
        if (bitmaps.isEmpty()) return emptyList()
        return try {
            val out = sessionManager.withSession(SESSION_KEY, ::loadSession) { ortEnv, s ->
                val inputName = s.inputNames.first()
                val singleFloats = INPUT_SIZE * INPUT_SIZE * 3
                val flat = FloatArray(bitmaps.size * singleFloats)
                val pixelScratch = IntArray(INPUT_SIZE * INPUT_SIZE)
                bitmaps.forEachIndexed { idx, bmp ->
                    val resized = Bitmap.createScaledBitmap(bmp, INPUT_SIZE, INPUT_SIZE, true)
                    writeBitmapFloats(resized, pixelScratch, flat, idx * singleFloats)
                    if (resized !== bmp) resized.recycle()
                }
                val shape = longArrayOf(
                    bitmaps.size.toLong(), INPUT_SIZE.toLong(), INPUT_SIZE.toLong(), 3
                )
                val tensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(flat), shape)
                try {
                    s.run(mapOf(inputName to tensor)).use { results ->
                        val output = results[0].value as? Array<FloatArray>
                            ?: return@withSession bitmaps.map { null }
                        output.map { probs ->
                            var meanScore = 0f
                            for (i in probs.indices) {
                                meanScore += (i + 1) * probs[i]
                            }
                            meanScore
                        }
                    }
                } finally {
                    tensor.close()
                }
            }
            out ?: run {
                android.util.Log.e("NimaScorer", "scoreBatch: session unavailable")
                bitmaps.map { null }
            }
        } catch (t: Throwable) {
            t.rethrowIfCancellation()
            android.util.Log.e("NimaScorer", "scoreBatch failed: ${t.javaClass.simpleName}: ${t.message}", t)
            bitmaps.map { null }
        }
    }

    private fun writeBitmapFloats(
        bitmap: Bitmap,
        pixelScratch: IntArray,
        dst: FloatArray,
        dstOffset: Int,
    ) {
        val w = bitmap.width
        val h = bitmap.height
        bitmap.getPixels(pixelScratch, 0, w, 0, 0, w, h)
        val count = w * h
        for (i in 0 until count) {
            val px = pixelScratch[i]
            val r = (px shr 16 and 0xFF)
            val g = (px shr 8 and 0xFF)
            val b = (px and 0xFF)
            val base = dstOffset + i * 3
            dst[base] = r / 127.5f - 1f
            dst[base + 1] = g / 127.5f - 1f
            dst[base + 2] = b / 127.5f - 1f
        }
    }

    private fun bitmapToFloatArray(bitmap: Bitmap): FloatArray {
        val w = bitmap.width
        val h = bitmap.height
        val scratch = IntArray(w * h)
        return FloatArray(w * h * 3).also { out -> writeBitmapFloats(bitmap, scratch, out, 0) }
    }

    fun close() {
        sessionManager.releaseIdleNow()
    }

    companion object {
        private const val SESSION_KEY = "nima_mobilenetv2"
        /**
         * 实测(2026-09,tools/inspect_onnx.py):线上模型为 **MobileNet V1**
         * (tf2onnx 1.17 导出,27×Conv/Clip/Mul/Add 全浮点算子,输入 NHWC [1,224,224,3])。
         * 历史命名 "mobilenetv2" 有误;图内无 ConvInteger——Q2"量化锁死 NNAPI"的
         * 前提不成立,NNAPI 不可用原因待单独实验(当前保持 CPU EP + 批量推理)。
         */
        const val INPUT_SIZE = 224
    }
}
