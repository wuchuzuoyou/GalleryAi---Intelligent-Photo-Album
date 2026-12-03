package com.galleryai.film

import android.graphics.Bitmap
import android.content.Context
import com.galleryai.dcp.DcpProfile
import com.galleryai.hncs.HncsRaw
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * 一次 RAW 会话：**解码一次，换参数只重跑引擎**。
 *
 * 为什么要这层：线性解码（12.6MP 约 0.9s）+ 校准矩阵与白点是与会话绑定的，
 * 而用户在页面上反复改胶片/DR/高光时会重渲染十几次。把解码与校准固化在会话里，
 * 每次改参数只做"矩阵 → 引擎"，交互才不至于每次从读盘开始。
 *
 * 预览与导出各自建一个会话（不同 [prepare] 长边），互不干扰；导出跑完调 [close] 释放。
 *
 * ## 并行（v4.15.0）
 * 引擎**逐像素、无空间算子**，按行带切给多线程后结果与单线程逐位相同，因此并行始终开启
 * （不是"性能换质量"）。每个线程各持一个 [FilmEngine]（内部 scratch 与 [HueSatOp] 不可共享）。
 *
 * ## 快速模式（用户开关，唯一有质量代价的旋钮）
 * 伪逆迭代 16 → 8 轮：ΔE00 p95 仅 +0.2（肉眼不可见），耗时再降约 40%；
 * 由 [FilmEngineParams.fast] 控制，可关回 16 轮保原始效果。
 */
class FilmSession(
    private val rawPath: String,
    private val profile: DcpProfile,
) {

    data class Prepared(
        val width: Int,
        val height: Int,
        /** 解出的 CCT（K）。 */
        val cct: Float,
        /** 双光源插值权重。 */
        val weight: Float,
        val camMul: FloatArray,
        val decodeMs: Long,
    ) {
        val pixels: Int get() = width * height
    }

    private var cam: ShortArray? = null
    private var camMul: FloatArray = floatArrayOf(1f, 1f, 1f, 1f)
    private var baselineExposure = 0f
    private var linearHeadroom = 1f
    private var m9Samples: ShortArray? = null
    private var typ240Samples: ShortArray? = null
    private var meterBv = 1500
    private data class M9AutoCache(val ev: Float, val balance: LeicaM9Look.AutoWhite)
    @Volatile private var m9AutoCache: M9AutoCache? = null
    private data class Typ240AutoCache(val ev: Float, val balance: LeicaM240WhiteBalance.Balance)
    @Volatile private var typ240AutoCache: Typ240AutoCache? = null
    private var width = 0
    private var height = 0

    /**
     * 末段色度降噪半径：0=关闭，1=3x3（默认），2=5x5。见 [FilmChromaDenoise]。
     * 只影响渲染定稿，不改变解码，因此切换后无需重新 prepare，直接重渲染即可。
     */
    var chromaDenoiseRadius: Int = FilmChromaDenoise.RADIUS_WEAK

    var prepared: Prepared? = null
        private set

    /**
     * 解码 + 首次校准。长边超限时 native 侧已降采样。
     *
     * @param correctDng 是否应用 DNG 的镜头增益表（OpcodeList2 暗角校正）与白平衡归一化。
     *   默认 **false**：与 AnyCam 电脑端（rawpy 不应用 DNG opcode）逐像素对齐。
     *   开启会让四角明显提亮（14U 广角实测全图 Y +10.5%、右下角 +40%），属于"镜头校正"而非
     *   "胶片显影"，两者混在一起就无法解释为什么手机比电脑白。需要暗角校正的场景由用户显式开启。
     */
    fun prepare(
        longEdge: Int,
        sampleM9: Boolean = true,
        sampleTyp240: Boolean = sampleM9,
        correctDng: Boolean = false,
    ): Prepared {
        val t0 = System.currentTimeMillis()
        val dims = IntArray(2)
        val meta = FloatArray(HncsRaw.LINEAR_META_SIZE)
        val samples = when {
            sampleTyp240 -> arrayOfNulls<ShortArray>(2)
            sampleM9 -> arrayOfNulls<ShortArray>(1)
            else -> null
        }
        val buf = HncsRaw.decodeDngLinear16(rawPath, longEdge, dims, meta, correctDng, samples)
            ?: error("RAW 线性解码失败（$rawPath）")
        cam = buf
        width = dims[0]
        height = dims[1]
        camMul = floatArrayOf(meta[0], meta[1], meta[2], meta[3])
        baselineExposure = meta[HncsRaw.BASELINE_EXPOSURE_INDEX]
        linearHeadroom = meta[HncsRaw.LINEAR_HEADROOM_INDEX]
        val ev100 = meta[HncsRaw.METER_EV100_INDEX]
        meterBv = if (ev100.isFinite()) round((ev100.toDouble() + baselineExposure - 5.0) * 256).toInt() else 1500
        m9Samples = samples?.get(0)
        typ240Samples = samples?.getOrNull(1)
        m9AutoCache = null
        typ240AutoCache = null
        require(width > 0 && height > 0) { "解码尺寸异常 ${width}x$height" }

        val calib = DcpCalibration.build(profile, camMul, 1f)
        val p = Prepared(
            width = width,
            height = height,
            cct = calib.cct,
            weight = calib.weight,
            camMul = camMul,
            decodeMs = System.currentTimeMillis() - t0,
        )
        prepared = p
        return p
    }

    /** 独立的小尺寸会话复用已解码的线性像素，渲染缩略图时不占用主预览的工作缓存。 */
    internal fun thumbnailSession(longEdge: Int): FilmSession? {
        val source = cam ?: return null
        val scale = (longEdge.toFloat() / maxOf(width, height)).coerceAtMost(1f)
        val thumbWidth = (width * scale).roundToInt().coerceAtLeast(1)
        val thumbHeight = (height * scale).roundToInt().coerceAtLeast(1)
        val pixels = ShortArray(thumbWidth * thumbHeight * 3)
        for (y in 0 until thumbHeight) {
            val sourceY = (y + 0.5f) * height / thumbHeight
            for (x in 0 until thumbWidth) {
                val sourceX = (x + 0.5f) * width / thumbWidth
                val offset = (sourceY.toInt() * width + sourceX.toInt()) * 3
                val target = (y * thumbWidth + x) * 3
                source.copyInto(pixels, target, offset, offset + 3)
            }
        }
        return FilmSession(rawPath, profile).also {
            it.cam = pixels
            it.width = thumbWidth
            it.height = thumbHeight
            it.camMul = camMul
            it.baselineExposure = baselineExposure
            it.linearHeadroom = linearHeadroom
            it.m9Samples = m9Samples
            it.typ240Samples = typ240Samples
            it.typ240AutoCache = typ240AutoCache
            it.meterBv = meterBv
        }
    }

    /**
     * 按当前参数渲染一帧。
     *
     * @param x100 已解码的 look 资产（VM 侧按 look 缓存，避免每次重新读 148KB 并解表）
     * @param onProgress 0..1（按块回调，主线程用要自己切）
     * @throws CancellationException 外部取消
     */
    fun render(
        x100: X100Look,
        params: FilmEngineParams,
        onProgress: ((Float) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
    ): Bitmap {
        val cam = this.cam ?: error("会话未 prepare()")
        val n = width * height

        val totalGain = linearHeadroom *
            FilmMath.pow(2f, params.ev + baselineExposure + profile.baselineExposureOffset)
        val calib = DcpCalibration.build(profile, camMul, totalGain)
        // 各线程只读引用
        srcHueSatCache = calib.srcHueSat
        srcHueSatDimsCache = calib.hueSatDims
        srcHueSatSrgbCache = calib.hueSatSrgbEncoded
        cctCache = calib.cct

        val rounds = if (params.fast) FAST_ROUNDS else HueSatMap.DEFAULT_ROUNDS
        val outPixels = IntArray(n)
        val desatPixels = java.util.BitSet(n)
        val workers = if (n >= PARALLEL_MIN_PX) {
            Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_THREADS)
        } else 1

        val tR = System.currentTimeMillis()
        android.util.Log.i("Film", "render start n=$n workers=$workers rounds=$rounds fast=${params.fast}")
        if (workers == 1) {
            renderBand(cam, calib.camToPp, x100, params, rounds, 0, n, outPixels, desatPixels, isCancelled, null)
            onProgress?.invoke(1f)
        } else {
            val done = AtomicInteger(0)
            val band = (n + workers - 1) / workers
            val pool = Executors.newFixedThreadPool(workers) { r ->
                Thread(r, "film-render").apply { priority = Thread.NORM_PRIORITY + 1 }
            }
            try {
                val futures = (0 until workers).mapNotNull { t ->
                    val from = t * band
                    val to = minOf(n, from + band)
                    if (from >= to) return@mapNotNull null
                    pool.submit {
                        renderBand(
                            cam, calib.camToPp, x100, params, rounds, from, to, outPixels, desatPixels,
                            isCancelled,
                        ) { c ->
                            val total = done.addAndGet(c)
                            onProgress?.invoke(total.toFloat() / n)
                        }
                    }
                }
                futures.forEach {
                    try {
                        it.get()
                    } catch (e: ExecutionException) {
                        val cause = e.cause
                        if (cause is CancellationException) throw cause
                        throw cause ?: e
                    }
                }
            } finally {
                pool.shutdownNow()
            }
        }

        val tB = System.currentTimeMillis()
        FilmEdgeFringe.apply(outPixels, width, height, isCancelled, desatPixels)
        // 末段色度降噪：HueSatMap 会把亮度微变化搬成色度，只能在像素定稿后压掉。
        if (chromaDenoiseRadius > 0) {
            FilmChromaDenoise.apply(outPixels, width, height, chromaDenoiseRadius, isCancelled)
        }
        val bmp = Bitmap.createBitmap(outPixels, width, height, Bitmap.Config.ARGB_8888)
        android.util.Log.i(
            "Film",
            "render done ${System.currentTimeMillis() - tR}ms (bitmap ${System.currentTimeMillis() - tB}ms) " +
                "workers=$workers rounds=$rounds -> ${(n * 1000L / (System.currentTimeMillis() - tR + 1))} px/s",
        )
        return bmp
    }

    /** Render the selected camera style from the corrected linear RAW session. */
    internal fun renderSelected(
        context: Context,
        engine: FilmEngines.FilmEngine,
        look: FilmEngines.FilmLook,
        params: FilmEngineParams,
        onProgress: ((Float) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
    ): Bitmap = when (engine.body) {
        FilmEngines.Body.X100VI -> render(FilmAssets.load(context, look), params, onProgress, isCancelled)
        FilmEngines.Body.TYP240 -> {
            val target = FilmAssets.loadTyp240(context)
            val auto = if (params.wb == "auto") typ240AutoWhite(target, FilmAssets.loadTyp240Wb(context), params.ev, isCancelled) else null
            renderTyp240(target, params.ev,
                when (look.asset) {
                    "vivid" -> LeicaM240Mode.VIVID
                    "natural" -> LeicaM240Mode.NATURAL
                    else -> LeicaM240Mode.STANDARD
                },
                params.contrast, params.saturation, params.monochrome, isCancelled, onProgress, params.wb, auto,
            )
        }
        FilmEngines.Body.M10R -> {
            val frame = FilmAssets.loadM10R(context).frame(profile, camMul, params.wb,
                params.contrast, params.saturation, params.monochrome)
            renderLeica(params.ev, isCancelled, onProgress, render = frame::render)
        }
        FilmEngines.Body.M9 -> {
            val look = FilmAssets.loadM9(context)
            val awb = FilmAssets.loadM9Wb(context)
            val auto = if (params.wb == "auto") m9AutoWhite(look, awb, params.ev, isCancelled) else null
            val frame = look.frame(profile, camMul, params.wb, params.contrast, params.saturation, awb, auto, params.monochrome)
            renderLeica(params.ev, isCancelled, onProgress, render = frame::render)
        }
        FilmEngines.Body.ARRI -> {
            val display = FilmAssets.loadArriDisplay(context)
            // "standard" = 不加 Look，与电脑端不带 --look 同口径
            val lut = if (look.asset == "standard") null else FilmAssets.loadArriLook(context, look.asset)
            val gain = ArriEngine.exposure(
                baselineExposure + profile.baselineExposureOffset, params.ev, linearHeadroom,
            )
            val engine = ArriEngine.create(profile, camMul, lut, display, gain)
            // ARRI 的曝光已折进引擎（ACR 中灰定位到 LogC3 0.18），renderLeica 的 gain 参数不再使用。
            // ArriEngine 内部已做高光去饱和，这里关掉外层，避免二次收敛
            renderLeica(params.ev, isCancelled, onProgress, highlightDesat = false) { chunk, count, _ ->
                engine.render(chunk, count, chunk)
            }
        }
    }

    internal fun m9AutoWhite(
        look: LeicaM9Look, awb: LeicaM9WhiteBalance, ev: Float, isCancelled: () -> Boolean = { false },
    ): LeicaM9Look.AutoWhite {
        m9AutoCache?.takeIf { it.ev == ev }?.let { return it.balance }
        val samples = checkNotNull(m9Samples) { "缺少 M9 自动白平衡 RAW 取样" }
        val balance = look.solveAuto(profile, awb, samples, exposureGain(ev), meterBv, isCancelled)
        m9AutoCache = M9AutoCache(ev, balance)
        return balance
    }

    private fun exposureGain(ev: Float): Float =
        linearHeadroom * FilmMath.pow(2f, ev + baselineExposure + profile.baselineExposureOffset)

    internal fun typ240AutoWhite(
        look: LeicaM240Look, awb: LeicaM240WhiteBalance, ev: Float, cancelled: () -> Boolean = { false },
    ): LeicaM240WhiteBalance.Balance {
        typ240AutoCache?.takeIf { it.ev == ev }?.let { return it.balance }
        val samples = checkNotNull(typ240Samples) { "缺少 Typ 240 自动白平衡 RAW 取样" }
        return awb.solve(profile, look, samples, exposureGain(ev), meterBv, cancelled)
            .also { typ240AutoCache = Typ240AutoCache(ev, it) }
    }

    internal fun renderTyp240(
        look: LeicaM240Look,
        ev: Float = 0f,
        mode: LeicaM240Mode = LeicaM240Mode.STANDARD,
        contrast: Int = 0,
        saturation: Int = 0,
        monochrome: Boolean = false,
        isCancelled: () -> Boolean = { false },
        onProgress: ((Float) -> Unit)? = null,
        wb: String = "camera",
        auto: LeicaM240WhiteBalance.Balance? = null,
    ): Bitmap {
        if (isCancelled()) throw CancellationException("胶片渲染已取消")
        val white = auto?.white ?: LeicaColorTemperature.manualWhite(wb) ?: LeicaDcpBridge.cameraWhite(profile, camMul)
        val bridge = LeicaDcpBridge.create(profile, look.adobe, white, targetScale = auto?.targetScale)
        val kernel = LeicaM240Kernel(look, mode, contrast, saturation, monochrome)
        return renderLeica(ev, isCancelled, onProgress, render = { chunk, count, gain ->
            bridge.toTyp240Camera12(chunk, count, gain)
            kernel.render(chunk, count, chunk)
        })
    }

    private fun renderLeica(
        ev: Float,
        isCancelled: () -> Boolean,
        onProgress: ((Float) -> Unit)?,
        highlightDesat: Boolean = true,
        render: (FloatArray, Int, Float) -> Unit,
    ): Bitmap {
        val camera = checkNotNull(cam) { "会话未 prepare()" }
        val gain = exposureGain(ev)
        val size = width * height
        val pixels = IntArray(size)
        // 去饱和拉白的像素：紫边修复会在这些"半拉白"像素上误判，需要跳过
        val desatPixels = if (highlightDesat) java.util.BitSet(size) else null
        val chunk = FloatArray(minOf(CHUNK, size) * 3)
        var start = 0
        while (start < size) {
            if (isCancelled()) throw CancellationException("胶片渲染已取消")
            val count = minOf(CHUNK, size - start)
            val offset = start * 3
            // 先记源 RAW 的最大通道：引擎会原地改写 chunk，高光去饱和要靠它判断"原始数据已饱和"
            val srcMax = if (highlightDesat) FloatArray(count) else EMPTY_FLOAT
            for (i in 0 until count) {
                val o = offset + i * 3
                val r = (camera[o].toInt() and 0xffff) / 65535f
                val g = (camera[o + 1].toInt() and 0xffff) / 65535f
                val b = (camera[o + 2].toInt() and 0xffff) / 65535f
                chunk[i * 3] = r
                chunk[i * 3 + 1] = g
                chunk[i * 3 + 2] = b
                if (highlightDesat) srcMax[i] = maxOf(r, maxOf(g, b))
            }
            render(chunk, count, gain)
            for (i in 0 until count) {
                if (highlightDesat && fadeHighlights(chunk, i * 3, srcMax[i])) desatPixels?.set(start + i)
                pixels[start + i] = toArgb(chunk, i * 3)
            }
            start += count
            onProgress?.invoke(start.toFloat() / size)
        }
        FilmEdgeFringe.apply(pixels, width, height, isCancelled, desatPixels)
        if (chromaDenoiseRadius > 0) {
            FilmChromaDenoise.apply(pixels, width, height, chromaDenoiseRadius, isCancelled)
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /** 渲染 [from, to) 像素；每段自带引擎与缓冲。 */
    private fun renderBand(
        cam: ShortArray,
        m: FloatArray,
        x100: X100Look,
        params: FilmEngineParams,
        rounds: Int,
        from: Int,
        to: Int,
        outPixels: IntArray,
        desatPixels: java.util.BitSet?,
        isCancelled: () -> Boolean,
        onBandProgress: ((Int) -> Unit)?,
    ) {
        val engine = FilmEngine(
            look = x100,
            params = params.toEngine(),
            srcHueSat = srcHueSatCache,
            srcHueSatDims = srcHueSatDimsCache,
            srcHueSatSrgb = srcHueSatSrgbCache,
            cct = cctCache,
            hsmRounds = rounds,
        )
        val len = to - from
        val chunk = minOf(CHUNK, len)
        val buf = FloatArray(chunk * 3)
        val pp = FloatArray(chunk * 3)
        val out = FloatArray(chunk * 3)

        var start = from
        while (start < to) {
            if (isCancelled()) throw CancellationException("胶片渲染已取消")
            val count = minOf(chunk, to - start)
            val base = start * 3
            for (i in 0 until count * 3) {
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
                // buf 仍是源相机值（pp 是它的副本），用它判断源 RAW 是否已饱和
                if (fadeHighlights(out, i * 3, maxOf(buf[i * 3], maxOf(buf[i * 3 + 1], buf[i * 3 + 2])))) {
                    desatPixels?.set(start + i)
                }
                outPixels[start + i] = toArgb(out, i * 3)
            }
            start += count
            onBandProgress?.invoke(count)
        }
    }

    /**
     * 高光去饱和（对齐 AnyCam `desat_highlights_t`）：过曝区收敛到像素自身最亮通道。
     *
     * 为什么需要：源 RAW 某通道饱和后数值不再携带信息，但通道比值仍被双 DCP 桥接搬运，
     * 目标机身的高光曲线把这点误差放大成肉眼可见的品红。相机自己在最亮端去饱和，过曝区读作白。
     * 收敛到最亮通道（而不是亮度）保证亮度不变：过曝区变白，不会变灰。
     */
    /** 返回 true 表示该像素触发了高光去饱和（FilmEdgeFringe 需要跳过这些像素）。 */
    private fun fadeHighlights(rgb: FloatArray, offset: Int, srcMax: Float): Boolean {
        val v = maxOf(rgb[offset], maxOf(rgb[offset + 1], rgb[offset + 2]))
        var w = ((v - HIGHLIGHT_DESAT_START) / (1f - HIGHLIGHT_DESAT_START)).coerceIn(0f, 1f)
        w = maxOf(w, ((srcMax - HIGHLIGHT_DESAT_START) / (1f - HIGHLIGHT_DESAT_START)).coerceIn(0f, 1f))
        if (w <= 0f) return false
        w = w * w * (3f - 2f * w)  // smoothstep：膝点柔和、到白端果断
        rgb[offset] += (v - rgb[offset]) * w
        rgb[offset + 1] += (v - rgb[offset + 1]) * w
        rgb[offset + 2] += (v - rgb[offset + 2]) * w
        return true
    }

    private fun toArgb(rgb: FloatArray, offset: Int): Int {
        val r = (rgb[offset].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val g = (rgb[offset + 1].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val b = (rgb[offset + 2].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun close() {
        cam = null
        m9Samples = null
        m9AutoCache = null
        typ240Samples = null
        typ240AutoCache = null
        prepared = null
    }

    // 渲染前写入，各线程只读引用（避免每线程重建校准）
    @Volatile private var srcHueSatCache: FloatArray = FloatArray(0)
    @Volatile private var srcHueSatDimsCache: IntArray = intArrayOf(90, 30, 1)
    @Volatile private var srcHueSatSrgbCache: Boolean = false
    @Volatile private var cctCache: Float = 6000f

    companion object {
        /** 与 AnyCam `HIGHLIGHT_DESAT_START` 一致。 */
        private const val HIGHLIGHT_DESAT_START = 0.90f

        private val EMPTY_FLOAT = FloatArray(0)
        /** 每块像素数：太小进度回调过密，太大取消响应慢。 */
        private const val CHUNK = 1 shl 16

        /** 低于此像素数不值得开线程池（512 预览 = 262k，仍然受益）。 */
        private const val PARALLEL_MIN_PX = 60_000

        /** 14U 是 8 核；再往上抢缓存不划算。 */
        private const val MAX_THREADS = 8

        /** 快速模式伪逆轮数。 */
        const val FAST_ROUNDS = 8
    }
}
