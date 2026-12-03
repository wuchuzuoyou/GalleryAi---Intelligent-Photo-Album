package com.galleryai.composition.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.galleryai.composition.perception.OrtSessionManager
import com.galleryai.composition.util.rethrowIfCancellation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.FloatBuffer
import javax.inject.Inject
import javax.inject.Singleton

/** 主体感知结果:mask 统计出的质心/外接框/面积占比(全部归一化坐标)。 */
data class SubjectInfo(
    val centerX: Float,
    val centerY: Float,
    val bbox: RectF,
    val areaRatio: Float,
    val available: Boolean,
    /** 降采样前景置信图(0..1),[maskSize×maskSize],行主序;供规则评分按坐标采样。 */
    val mask: FloatArray? = null,
    val maskSize: Int = 0,
)

/**
 * P1 主体感知:U²-Net-lite(u2netp,4.4MB,Apache-2.0)ONNX 前景分割。
 * 替代 64² 边缘质心(Q1)——纹理背景/多主体/低对比场景的质心不再漂移。
 *
 * - 输入 [1,3,320,320] NCHW,像素 /255 后做 ImageNet 归一化(rembg 同口径);
 * - 输出首个 [1,1,320,320] 显著图,min-max 归一后 0.5 阈值;
 * - 前景占比 <0.5% 或 >92% 视为分割不可信 → available=false,调用方回退旧口径;
 * - 首次加载 ~几十 ms,单张推理 CPU 约百毫秒级(320² u2netp)。
 */
@Singleton
class SubjectSegmenter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessionManager: OrtSessionManager,
) {
    private fun loadSession(ortEnv: OrtEnvironment): OrtSession? {
        val modelBytes = try {
            context.assets.open(MODEL_PATH).readBytes()
        } catch (_: Exception) {
            return null
        }
        val created = try {
            sessionManager.createCpuSession(
                ortEnv = ortEnv,
                modelBytes = modelBytes,
                intraOpThreads = 4,
            )
        } catch (t: Throwable) {
            t.rethrowIfCancellation()
            null
        }
        created?.let { runCatching { warmup(ortEnv, it) } }
        return created
    }

    private fun warmup(ortEnv: OrtEnvironment, s: OrtSession) {
        val side = 320
        val dummy = FloatArray(3 * side * side)
        OnnxTensor.createTensor(
            ortEnv,
            FloatBuffer.wrap(dummy),
            longArrayOf(1, 3, side.toLong(), side.toLong())
        ).use { tensor ->
            s.run(mapOf(s.inputNames.first() to tensor)).use { }
        }
    }

    /** A2 预热:App 启动后台调用,把模型加载与首推理成本挪出首次分析。 */
    fun preload() {
        sessionManager.preload(SESSION_KEY, ::loadSession)
    }

    suspend fun segment(bitmap: Bitmap): SubjectInfo = withContext(Dispatchers.Default) {
        try {
            val input = preprocess(bitmap)
            val result = sessionManager.withSession(SESSION_KEY, ::loadSession) { ortEnv, s ->
                val tensor = OnnxTensor.createTensor(
                    ortEnv,
                    FloatBuffer.wrap(input.pixels),
                    longArrayOf(1, 3, input.size.toLong(), input.size.toLong())
                )
                try {
                    s.run(mapOf(s.inputNames.first() to tensor)).use { results ->
                        // 首个输出为 d0 显著图 [1,1,S,S]
                        val raw = results[0].value as? Array<Array<Array<FloatArray>>>
                            ?: return@withSession unavailable()
                        val map = raw[0][0]
                        val size = map.size
                        // min-max 归一(u2net 输出未过 sigmoid)
                        var mn = Float.MAX_VALUE
                        var mx = -Float.MAX_VALUE
                        for (row in map) for (v in row) {
                            if (v < mn) mn = v
                            if (v > mx) mx = v
                        }
                        val range = (mx - mn).coerceAtLeast(1e-6f)

                        var sx = 0.0
                        var sy = 0.0
                        var cnt = 0.0
                        var minX = size
                        var maxX = -1
                        var minY = size
                        var maxY = -1
                        val fg = BooleanArray(size * size)
                        for (y in 0 until size) {
                            for (x in 0 until size) {
                                if ((map[y][x] - mn) / range >= 0.5f) {
                                    sx += x
                                    sy += y
                                    cnt++
                                    fg[y * size + x] = true
                                    if (x < minX) minX = x
                                    if (x > maxX) maxX = x
                                    if (y < minY) minY = y
                                    if (y > maxY) maxY = y
                                }
                            }
                        }
                        val ratio = (cnt / (size * size)).toFloat()
                        if (cnt < 1 || ratio < 0.005f || ratio > 0.92f) {
                            return@withSession unavailable()
                        }
                        val core = subjectBoxByMass(fg, size, KEEP_MASS)
                            ?: intArrayOf(minX, minY, maxX, maxY)
                        val bboxCore = RectF(
                            core[0].toFloat() / size,
                            core[1].toFloat() / size,
                            (core[2] + 1).toFloat() / size,
                            (core[3] + 1).toFloat() / size,
                        )
                        if (EngineLog.enabled) {
                            fun f(v: Float) = String.format(java.util.Locale.US, "%.2f", v)
                            EngineLog.i(
                                "Segmenter",
                                "area=" + f(ratio) +
                                    " boxRaw=" + f((maxX - minX + 1).toFloat() / size) + "x" +
                                    f((maxY - minY + 1).toFloat() / size) +
                                    " boxCore=" + f(bboxCore.width()) + "x" + f(bboxCore.height()) +
                                    " center=" + f(bboxCore.centerX()) + "," + f(bboxCore.centerY())
                            )
                        }
                        // 降采样 64×64 前景置信图(浮点置信,非二值——评分加权更平滑)
                        val M = 64
                        val mask64 = FloatArray(M * M)
                        for (my in 0 until M) {
                            val sy2 = (my * size / M).coerceIn(0, size - 1)
                            for (mx in 0 until M) {
                                val sx2 = (mx * size / M).coerceIn(0, size - 1)
                                mask64[my * M + mx] = (map[sy2][sx2] - mn) / range
                            }
                        }

                        SubjectInfo(
                            centerX = (sx / cnt / size).toFloat(),
                            centerY = (sy / cnt / size).toFloat(),
                            bbox = bboxCore,
                            areaRatio = ratio,
                            available = true,
                            mask = mask64,
                            maskSize = M,
                        )
                    }
                } finally {
                    tensor.close()
                }
            }
            result ?: unavailable()
        } catch (t: Throwable) {
            t.rethrowIfCancellation()
            android.util.Log.e("SubjectSegmenter", "segment degraded: ${t.javaClass.simpleName}: ${t.message}")
            unavailable()
        }
    }

    /** 缩放到正方形并按 ImageNet 口径归一(NCHW)。 */
    private fun preprocess(bitmap: Bitmap): Preprocessed {
        val size = 320
        val scaled = Bitmap.createScaledBitmap(bitmap, size, size, true)
        val px = IntArray(size * size)
        scaled.getPixels(px, 0, size, 0, 0, size, size)
        if (scaled !== bitmap) scaled.recycle()

        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        val out = FloatArray(3 * size * size)
        var i = 0
        for (y in 0 until size) {
            for (x in 0 until size) {
                val p = px[y * size + x]
                val r = (p shr 16 and 0xFF) / 255f
                val g = (p shr 8 and 0xFF) / 255f
                val b = (p and 0xFF) / 255f
                out[i] = (r - mean[0]) / std[0]
                out[size * size + i] = (g - mean[1]) / std[1]
                out[2 * size * size + i] = (b - mean[2]) / std[2]
                i++
            }
        }
        return Preprocessed(out, size)
    }

    private data class Preprocessed(val pixels: FloatArray, val size: Int)

    private fun unavailable() = SubjectInfo(0.5f, 0.5f, RectF(0f, 0f, 1f, 1f), 0f, false)

    companion object {
        private const val MODEL_PATH = "models/u2netp.onnx"
        private const val SESSION_KEY = "u2netp"

        /**
         * 主体框保留的前景质量比例。
         *
         * 语义:框必须**承载**这么多前景质量,而不是"裁到某条边"。
         * 24 张基准图复算:框面积均值 0.397→0.335、中位 0.327→0.251;
         * 单块主导的图(top1 质量占比 = 1.00)与原始外接框**逐位一致**——
         * 真正的满幅主体不会被冤枉缩小,这是它与"逐边裁剪"方案的关键差别。
         */
        internal const val KEEP_MASS = 0.85f

        /**
         * 主体框 = **承载 [keep] 前景质量的那些连通块的并集外接框**。返回
         * [minX, minY, maxX, maxY](含端点),空图返回 null。
         *
         * 为什么不用"所有前景像素的外接框":u2netp 的显著图是散布的(路面+建筑+横幅),
         * 外接框会被边角碎片撑到接近全幅——24 图复算:前景只占 4% 的图,外接框占 74%,
         * 于是一百多条候选全被"装不下主体"跳过、锚点夹紧后塌缩去重、地平线候选被
         * "不许截主体"挡掉(三处同源)。
         *
         * 为什么不用"逐边裁掉质量最少的边"(试过,已弃):裁一条边会降低**对向**边的
         * 质量,导致上→左→上→左 交替裁,框往右下漂;更要命的是"边质量少"≠"噪声",
         * 横带主体的左右边质量同样很少,按该判据裁会切主体。噪声的真实特征是**碎片化**,
         * 所以判据必须是连通性。
         *
         * 副作用:[mask] 会被就地消耗(复用为访问标记),调用方不能再读它。
         * 纯函数(JVM 可测),与 `tools/probe_subject_box_algo.py:components` 同口径
         * (4 连通、行主序、邻居顺序 上→下→左→右);改这里必须同步改那边。
         */
        internal fun subjectBoxByMass(mask: BooleanArray, size: Int, keep: Float): IntArray? {
            if (size <= 1 || mask.size < size * size) return null
            var total = 0
            for (i in 0 until size * size) if (mask[i]) total++
            if (total == 0) return null
            val need = kotlin.math.ceil(total * keep.coerceIn(0f, 1f)).toInt()

            // 4 连通标记:队列长度按"所有前景像素都在同一块"的最坏情况开,免扩容
            val queue = IntArray(total)
            val comps = ArrayList<IntArray>(8)
            for (start in 0 until size * size) {
                if (!mask[start]) continue
                var head = 0
                var tail = 0
                queue[tail++] = start
                mask[start] = false
                var mass = 0
                var minX = size
                var maxX = -1
                var minY = size
                var maxY = -1
                while (head < tail) {
                    val p = queue[head++]
                    mass++
                    val x = p % size
                    val y = p / size
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                    if (y > 0) {
                        val q = p - size
                        if (mask[q]) { mask[q] = false; queue[tail++] = q }
                    }
                    if (y + 1 < size) {
                        val q = p + size
                        if (mask[q]) { mask[q] = false; queue[tail++] = q }
                    }
                    if (x > 0) {
                        val q = p - 1
                        if (mask[q]) { mask[q] = false; queue[tail++] = q }
                    }
                    if (x + 1 < size) {
                        val q = p + 1
                        if (mask[q]) { mask[q] = false; queue[tail++] = q }
                    }
                }
                comps.add(intArrayOf(mass, minX, minY, maxX, maxY))
            }
            if (comps.isEmpty()) return null
            comps.sortByDescending { it[0] }
            var acc = 0
            var bx0 = size
            var by0 = size
            var bx1 = -1
            var by1 = -1
            for (c in comps) {
                acc += c[0]
                if (c[1] < bx0) bx0 = c[1]
                if (c[2] < by0) by0 = c[2]
                if (c[3] > bx1) bx1 = c[3]
                if (c[4] > by1) by1 = c[4]
                if (acc >= need) break
            }
            return intArrayOf(bx0, by0, bx1, by1)
        }
    }
}
