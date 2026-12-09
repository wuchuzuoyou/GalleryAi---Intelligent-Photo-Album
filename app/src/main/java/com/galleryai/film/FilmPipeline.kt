package com.galleryai.film

import android.graphics.Bitmap
import com.galleryai.data.DngMetadata
import com.galleryai.dcp.DcpProfile
import com.galleryai.hncs.HncsRaw

/**
 * RAW 胶片链路编排：**线性解码 → 双 DCP 校准 → X100VI 引擎 → 位图**。
 *
 * ```
 * DNG ──libraw(线性)──► cam_rgb(uint16)
 *     ──diag(wb)·ForwardMatrix──► ProPhoto(D50) 线性
 *     ──HSM_源镜头(正向)──► 公共参考空间
 *     ──HSM_X100VI⁻¹(伪逆)──► 目标传感器视角
 *     ──kind-13 引擎(12 级)──► sRGB 编码
 * ```
 *
 * ## 为什么必须走 RAW
 * 这条链路的第一步是"相机线性 RGB"。JPEG 里那是 `G(e_A)`，`e_A` 已经不可逆地混进了
 * ISP 的 tone curve、局部提亮与锐化里，任何"反解"都只能放大截断（伪逆天花板）。所以本
 * 入口只接受 RAW 家族；对 JPEG 请用 `com.galleryai.dcp` 的外观层（那是有意的降级借用）。
 *
 * ## 内存
 * 12.6MP 全分辨率：uint16 三通道 75MB + 输出 IntArray 50MB + Bitmap 50MB ≈ 175MB。
 * 50MP 会到 300MB+，所以 [Request.longEdge] 在预览必须给长边上限，导出也建议 ≤4096
 * （与 `M3Engine.LONG_EDGE` 同一个理由）。逐块转换/渲染，不额外分配整幅 float 数组。
 */
object FilmPipeline {

    /** 每块处理的像素数（12.6MP 约 24 块），兼顾进度反馈与缓存局部性。 */
    private const val CHUNK_POINTS = 1 shl 18

    data class Request(
        val rawPath: String,
        val profile: DcpProfile,
        val look: X100Look,
        val params: FilmEngine.Params = FilmEngine.Params(),
        /** 长边上限；<=0 全分辨率（50MP 会 OOM，谨慎）。 */
        val longEdge: Int = 4096,
        /** 曝光补偿（EV），在线性域乘 2^ev。 */
        val ev: Float = 0f,
        val fmPolicy: DcpCalibration.FmPolicy = DcpCalibration.FmPolicy.FIXED_D65,
        val onProgress: ((Float) -> Unit)? = null,
        val isCancelled: () -> Boolean = { false },
    )

    data class Result(
        val bitmap: Bitmap,
        val cct: Float,
        val camMul: FloatArray,
        /** 双光源插值权重（0=StdA 表，1=D65 表）。 */
        val weight: Float,
        val elapsedMs: Long,
    )

    fun render(req: Request): Result {
        val t0 = System.currentTimeMillis()
        val dims = IntArray(2)
        val meta = FloatArray(HncsRaw.LINEAR_META_SIZE)
        val cam = HncsRaw.decodeDngLinear16(req.rawPath, req.longEdge, dims, meta)
            ?: error("RAW 线性解码失败（${req.rawPath}）")
        val w = dims[0]
        val h = dims[1]
        require(w > 0 && h > 0) { "解码尺寸异常 ${w}x$h" }

        val camMul = floatArrayOf(meta[0], meta[1], meta[2], meta[3])
        val baselineExposure = meta[HncsRaw.BASELINE_EXPOSURE_INDEX]
        val activeProfile = DngMetadata.read(req.rawPath)?.applyTo(req.profile) ?: req.profile
        val totalGain = meta[HncsRaw.LINEAR_HEADROOM_INDEX] *
            FilmMath.pow(2f, req.ev + baselineExposure + activeProfile.baselineExposureOffset)
        val calib = DcpCalibration.build(activeProfile, camMul, totalGain, req.fmPolicy)

        val engine = FilmEngine(
            look = req.look,
            params = req.params,
            srcHueSat = calib.srcHueSat,
            srcHueSatDims = calib.hueSatDims,
            srcHueSatSrgb = calib.hueSatSrgbEncoded,
            cct = calib.cct,
        )

        val n = w * h
        val outPixels = IntArray(n)
        val m = calib.camToPp
        val buf = FloatArray(minOf(CHUNK_POINTS, n) * 3)
        val pp = FloatArray(buf.size)
        val out = FloatArray(buf.size)

        var start = 0
        while (start < n) {
            if (req.isCancelled()) throw java.util.concurrent.CancellationException("胶片渲染已取消")
            val count = minOf(CHUNK_POINTS, n - start)
            val base = start * 3
            for (i in 0 until count * 3) {
                // uint16 → [0,1]；ShortArray 是位容器，>32767 会读成负数
                buf[i] = (cam[base + i].toInt() and 0xFFFF) / 65535f
            }
            for (i in 0 until count) {
                val o = i * 3
                val r = buf[o]
                val g = buf[o + 1]
                val b = buf[o + 2]
                pp[o] = m[0] * r + m[1] * g + m[2] * b
                pp[o + 1] = m[3] * r + m[4] * g + m[5] * b
                pp[o + 2] = m[6] * r + m[7] * g + m[8] * b
            }
            engine.render(pp, count, out)
            for (i in 0 until count) {
                val o = i * 3
                val r = (out[o].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                val g = (out[o + 1].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                val b = (out[o + 2].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                outPixels[start + i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            start += count
            req.onProgress?.invoke(start.toFloat() / n)
        }

        FilmEdgeFringe.apply(outPixels, w, h, req.isCancelled)
        val bitmap = Bitmap.createBitmap(outPixels, w, h, Bitmap.Config.ARGB_8888)
        return Result(
            bitmap = bitmap,
            cct = calib.cct,
            camMul = camMul,
            weight = calib.weight,
            elapsedMs = System.currentTimeMillis() - t0,
        )
    }
}
