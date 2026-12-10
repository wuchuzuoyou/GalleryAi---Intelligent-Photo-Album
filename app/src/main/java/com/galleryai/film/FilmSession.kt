package com.galleryai.film

import android.graphics.Bitmap
import android.content.Context
import com.galleryai.data.DngMetadata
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

    private var activeProfile: DcpProfile = profile
    private var cam: ShortArray? = null
    private var camMul: FloatArray = floatArrayOf(1f, 1f, 1f, 1f)
    private var baselineExposure = 0f

    /** 大师模式的引导滤波核（0 = 矩形窗，1 = 二项式级联高斯）。 */
    var oppoKernel = OppoKernel.KERNEL_BOX
    private var linearHeadroom = 1f
    private var m9Samples: ShortArray? = null
    private var typ240Samples: ShortArray? = null
    private var m10rSamples: ShortArray? = null
    private var meterBv = 1500
    private data class M9AutoCache(val ev: Float, val balance: LeicaM9Look.AutoWhite)
    @Volatile private var m9AutoCache: M9AutoCache? = null
    private data class Typ240AutoCache(val ev: Float, val balance: LeicaM240WhiteBalance.Balance)
    @Volatile private var typ240AutoCache: Typ240AutoCache? = null
    private data class M10rAutoCache(val ev: Float, val balance: LeicaM10RWhiteBalance.Balance)
    @Volatile private var m10rAutoCache: M10rAutoCache? = null
    private var width = 0
    private var height = 0

    /**
     * 末段色度降噪半径：0=关闭（默认），1=3x3，2=5x5，3=7x7。见 [FilmChromaDenoise]。
     * 只影响渲染定稿，不改变解码，因此切换后无需重新 prepare，直接重渲染即可。
     */
    var chromaDenoiseRadius: Int = FilmChromaDenoise.DEFAULT_LEVEL

    /** 色度降噪核形：0=矩形窗（方框平均），1=二项式级联高斯（默认）。 */
    var chromaKernel: Int = FilmChromaDenoise.KERNEL_GAUSSIAN

    var prepared: Prepared? = null
        private set

    /**
     * 解码 + 首次校准。长边超限时 native 侧已降采样。
     *
     * @param correctDng 是否应用 DNG 的镜头增益表（OpcodeList2 暗角校正）、噪声模型降噪与 RAW 高光恢复。
     *   默认 **false**：与 AnyCam 电脑端（rawpy 不应用 DNG opcode）暗角与高光口径一致；
     *   无论该开关真假，Bayer RAW 都会在白平衡归一后的中性域完成 AHD 去马赛克与 1 轮色差中值滤波
     *   再还原回相机线性 RGB，以从根源消除未白平衡去马赛克造成的边缘伪色。
     */
    fun prepare(
        longEdge: Int,
        sampleM9: Boolean = true,
        sampleTyp240: Boolean = sampleM9,
        sampleM10R: Boolean = sampleTyp240,
        correctDng: Boolean = false,
    ): Prepared {
        val t0 = System.currentTimeMillis()
        val dims = IntArray(2)
        val meta = FloatArray(HncsRaw.LINEAR_META_SIZE)
        val samples = when {
            sampleM10R -> arrayOfNulls<ShortArray>(3)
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
        // native 对部分第三方 DNG 回填 0（实测 OPPO X9 Ultra 实为 1.99），
        // 少 2EV 会让显影输入整体暗 4 倍，大师模式的内置曲线因此落在不同区段而偏色。
        baselineExposure = meta[HncsRaw.BASELINE_EXPOSURE_INDEX].let { v ->
            if (v != 0f) v else com.galleryai.data.DngBaseline.read(rawPath) ?: 0f
        }
        linearHeadroom = meta[HncsRaw.LINEAR_HEADROOM_INDEX]
        val ev100 = meta[HncsRaw.METER_EV100_INDEX].let { v ->
            if (v.isFinite()) v else com.galleryai.data.DngBaseline.readEv100(rawPath) ?: Float.NaN
        }
        meterBv = if (ev100.isFinite()) round((ev100.toDouble() + baselineExposure - 5.0) * 256).toInt() else 1500
        m9Samples = samples?.get(0)
        typ240Samples = samples?.getOrNull(1)
        m10rSamples = samples?.getOrNull(2)
        m9AutoCache = null
        typ240AutoCache = null
        m10rAutoCache = null
        require(width > 0 && height > 0) { "解码尺寸异常 ${width}x$height" }

        activeProfile = DngMetadata.read(rawPath)?.applyTo(profile) ?: profile
        val calib = DcpCalibration.build(activeProfile, camMul, 1f, DcpCalibration.FmPolicy.BLEND_BY_CCT)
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

    /** 独立的小尺寸会话复用已解码的线性像素，渲染缩略图/草稿预览时不占用主预览的工作缓存。 */
    internal fun thumbnailSession(longEdge: Int): FilmSession? {
        val source = cam ?: return null
        val scale = (longEdge.toFloat() / maxOf(width, height)).coerceAtMost(1f)
        val thumbWidth = (width * scale).roundToInt().coerceAtLeast(1)
        val thumbHeight = (height * scale).roundToInt().coerceAtLeast(1)
        val pixels = ShortArray(thumbWidth * thumbHeight * 3)
        // 2×2 盒式降采样替代单点最近邻：抑制锯齿与摩尔纹，260px 风格格小图明显更锐利干净
        val stepX = width.toFloat() / thumbWidth
        val stepY = height.toFloat() / thumbHeight
        for (y in 0 until thumbHeight) {
            val baseY = (y + 0.5f) * stepY
            val y0 = (baseY - stepY * 0.25f).toInt().coerceIn(0, height - 1)
            val y1 = (baseY + stepY * 0.25f).toInt().coerceIn(0, height - 1)
            for (x in 0 until thumbWidth) {
                val baseX = (x + 0.5f) * stepX
                val x0 = (baseX - stepX * 0.25f).toInt().coerceIn(0, width - 1)
                val x1 = (baseX + stepX * 0.25f).toInt().coerceIn(0, width - 1)
                val i00 = (y0 * width + x0) * 3
                val i01 = (y0 * width + x1) * 3
                val i10 = (y1 * width + x0) * 3
                val i11 = (y1 * width + x1) * 3
                val target = (y * thumbWidth + x) * 3
                for (c in 0 until 3) {
                    val sum = (source[i00 + c].toInt() and 0xFFFF) +
                        (source[i01 + c].toInt() and 0xFFFF) +
                        (source[i10 + c].toInt() and 0xFFFF) +
                        (source[i11 + c].toInt() and 0xFFFF)
                    pixels[target + c] = ((sum + 2) shr 2).toShort()
                }
            }
        }
        return FilmSession(rawPath, activeProfile).also {
            it.activeProfile = activeProfile
            it.cam = pixels
            it.width = thumbWidth
            it.height = thumbHeight
            it.camMul = camMul
            it.baselineExposure = baselineExposure
            it.linearHeadroom = linearHeadroom
            it.m9Samples = m9Samples
            it.typ240Samples = typ240Samples
            it.typ240AutoCache = typ240AutoCache
            it.m10rSamples = m10rSamples
            it.m10rAutoCache = m10rAutoCache
            it.meterBv = meterBv
            it.chromaDenoiseRadius = chromaDenoiseRadius
            it.chromaKernel = chromaKernel
            it.oppoKernel = oppoKernel
            it.prepared = prepared?.copy(width = thumbWidth, height = thumbHeight)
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

        val totalGain = sceneExposureGain(params.ev)
        val calib = DcpCalibration.build(activeProfile, camMul, totalGain, DcpCalibration.FmPolicy.BLEND_BY_CCT)
        // 各线程只读引用
        srcHueSatCache = calib.srcHueSat
        srcHueSatDimsCache = calib.hueSatDims
        srcHueSatSrgbCache = calib.hueSatSrgbEncoded
        cctCache = calib.cct

        val inverseTable = if (n >= HueSatInverse.TABLE_MIN_PIXELS) {
            HueSatInverse.get(
                x100.mixedHueSat(calib.cct),
                x100.hsmH,
                x100.hsmS,
                preserveHighlightHeadroom = true,
            )
        } else null
        // 查表命中时用与建表相同的 16 轮兜底（避免粗糙格/高亮兜底与查表之间出现精度台阶），
        // 仅缩略图（不建表）保留 fast 降轮数。
        val rounds = if (inverseTable != null || !params.fast) HueSatMap.DEFAULT_ROUNDS else FAST_ROUNDS
        val outPixels = IntArray(n)
        val desatPixels = java.util.BitSet(n)
        val workers = if (n >= PARALLEL_MIN_PX) {
            Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_THREADS)
        } else 1

        val tR = System.currentTimeMillis()
        android.util.Log.i("Film", "render start n=$n workers=$workers rounds=$rounds fast=${params.fast}")
        if (workers == 1) {
            renderBand(cam, calib.camToPp, x100, params, rounds, inverseTable, 0, n, outPixels, desatPixels, isCancelled, null)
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
                            cam, calib.camToPp, x100, params, rounds, inverseTable, from, to, outPixels, desatPixels,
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
            FilmChromaDenoise.apply(outPixels, width, height, chromaDenoiseRadius, isCancelled, chromaKernel)
        }
        val bmp = Bitmap.createBitmap(outPixels, width, height, Bitmap.Config.ARGB_8888)
        android.util.Log.i(
            "Film",
            "render done ${System.currentTimeMillis() - tR}ms (bitmap ${System.currentTimeMillis() - tB}ms) " +
                "workers=$workers rounds=$rounds -> ${(n * 1000L / (System.currentTimeMillis() - tR + 1))} px/s",
        )
        return bmp
    }

    /** 仅当主会话分辨率显著高于 [longEdge] 时构建内存快速草稿会话。 */
    internal fun draftSession(longEdge: Int): FilmSession? =
        if (maxOf(width, height) > longEdge) thumbnailSession(longEdge) else null

    /** Render the selected camera style from the corrected linear RAW session. */
    internal fun renderSelected(
        context: Context,
        engine: FilmEngines.FilmEngine,
        look: FilmEngines.FilmLook,
        params: FilmEngineParams,
        onProgress: ((Float) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
        gainSink: ((ByteArray, Int, Int) -> Unit)? = null,
        draftMode: Boolean = false,
    ): Bitmap = when (engine.body) {
        FilmEngines.Body.X100VI -> render(
            FilmAssets.load(context, look),
            if (draftMode) params.copy(fast = true) else params,
            onProgress,
            isCancelled,
        )
        FilmEngines.Body.TYP240 -> {
            val target = FilmAssets.loadTyp240(context)
            val awb = FilmAssets.loadTyp240Wb(context)
            val auto = if (params.wb == "auto") typ240AutoWhite(target, awb, params.ev, isCancelled) else null
            renderTyp240(target, params.ev,
                when (look.asset) {
                    "vivid" -> LeicaM240Mode.VIVID
                    "natural", "smooth" -> LeicaM240Mode.NATURAL
                    else -> LeicaM240Mode.STANDARD
                },
                params.contrast, params.saturation, params.monochrome, isCancelled, onProgress, params.wb, auto, awb,
                enhance = params.enhance,
            )
        }
        FilmEngines.Body.M10R -> {
            val lookM10r = FilmAssets.loadM10R(context)
            val awb = FilmAssets.loadM10RWb(context)
            val auto = if (params.wb == "auto") m10rAutoWhite(lookM10r, awb, params.ev, isCancelled) else null
            renderParallelWithFactory(params.ev - BE_M10R, isCancelled, onProgress) {
                val frame = lookM10r.frame(
                    activeProfile, camMul, params.wb, params.contrast, params.saturation, params.monochrome, awb, auto,
                )
                frame::render
            }
        }
        FilmEngines.Body.M9 -> {
            val lookM9 = FilmAssets.loadM9(context)
            val awb = FilmAssets.loadM9Wb(context)
            val auto = if (params.wb == "auto") m9AutoWhite(lookM9, awb, params.ev, isCancelled) else null
            // enhance：off 不带肩部；soft / range 带肩部，range 在 Ultra HDR 导出时另出肩部以上的高光
            val softShoulder = if (params.enhance == "off") null else sceneExposureGain(params.ev)
            val hdrSink = if (params.enhance == "range") gainSink else null
            renderBands(params.ev, isCancelled, onProgress, gainSink = hdrSink) {
                val frame = lookM9.frame(
                    activeProfile, camMul, params.wb, params.contrast, params.saturation, awb, auto, params.monochrome,
                    softShoulderGain = softShoulder,
                )
                val fn: (FloatArray, Int, Float, FloatArray?) -> Unit = { buf, count, gain, hdr ->
                    frame.render(buf, count, gain, hdr)
                }
                fn
            }
        }
        FilmEngines.Body.OPPO -> {
            val camera = checkNotNull(cam) { "会话未 prepare()" }
            OppoEngine.render(
                context = context,
                cam = camera,
                width = width,
                height = height,
                source = activeProfile,
                camMul = camMul,
                baselineEv = baselineExposure,
                profileOffset = activeProfile.baselineExposureOffset,
                ev = params.ev,
                lookAsset = look.asset,
                controls = params.oppoControls(),
                isCancelled = isCancelled,
                onProgress = onProgress,
                gainSink = gainSink,
                kernel = oppoKernel,
                linearHeadroom = linearHeadroom,
            )
        }
        FilmEngines.Body.ARRI -> {
            val display = FilmAssets.loadArriDisplay(context)
            // "standard" = 不加 Look，与电脑端不带 --look 同口径
            val lut = if (look.asset == "standard") null else FilmAssets.loadArriLook(context, look.asset)
            val gain = ArriEngine.exposure(
                baselineExposure + activeProfile.baselineExposureOffset, params.ev, linearHeadroom,
            )
            // ARRI 的曝光已折进引擎（ACR 中灰定位到 LogC3 0.18），忽略外层 gain。
            renderParallelWithFactory(params.ev, isCancelled, onProgress) {
                val engine = ArriEngine.create(activeProfile, camMul, lut, display, gain)
                val renderFn: (FloatArray, Int, Float) -> Unit = { chunk, count, _ -> engine.render(chunk, count, chunk) }
                renderFn
            }
        }
        FilmEngines.Body.LLOG -> {
            val display = FilmAssets.loadLLog(context, look.asset)
            // 曝光与 ARRI 同一口径（scene_exposure：源 18% 灰 → L-Log 0.18）
            val gain = ArriEngine.exposure(
                baselineExposure + activeProfile.baselineExposureOffset, params.ev, linearHeadroom,
            )
            renderParallelWithFactory(params.ev, isCancelled, onProgress) {
                val engine = ArriEngine.create(
                    activeProfile, camMul, null, display, gain, encoding = ArriEngine.LogEncoding.LLOG,
                )
                val renderFn: (FloatArray, Int, Float) -> Unit = { chunk, count, _ -> engine.render(chunk, count, chunk) }
                renderFn
            }
        }
        FilmEngines.Body.X2D -> {
            val x2dLook = FilmAssets.loadX2d(context)
            val x2dAdobe = FilmAssets.loadX2dAdobe(context)
            val engine = X2dEngine.create(
                x2dLook, x2dAdobe, activeProfile, camMul, params.wb, look.asset, params.wbTemp, params.wbTint,
            )
            renderBands(params.ev, isCancelled, onProgress, p3 = true, gainSink = gainSink) {
                val worker = engine.newWorker()
                val fn: (FloatArray, Int, Float, FloatArray?) -> Unit = { chunk, count, gain, hdr ->
                    worker.render(chunk, count, gain, chunk, hdr)
                }
                fn
            }
        }
        FilmEngines.Body.FOTUFILM -> {
            val camera = checkNotNull(cam) { "会话未 prepare()" }
            val data = FilmAssets.loadFotuFilm(context)
            val isThumb = maxOf(width, height) <= 320
            val fastSpatialSkip = isThumb || draftMode
            val opts = params.fotu.copy(
                film = look.asset,
                grain = if (fastSpatialSkip) false else params.fotu.grain,
                halation = if (fastSpatialSkip) false else params.fotu.halation,
            )
            val kScene = sceneExposureGain(params.ev)
            val maxNeutral = maxOf(camMul[1] / camMul[0], maxOf(1f, camMul[1] / camMul[2]))
            val ppClip = kScene / maxOf(1f, maxNeutral)
            val lutN = if (fastSpatialSkip) FotuFilmEngine.THUMB_LATTICE_N else FotuFilmEngine.LATTICE_N
            val fotuEng = FotuFilmEngine.create(
                data, activeProfile, camMul, kScene, ppClip, opts,
                cacheDir = context.cacheDir, latticeN = lutN,
            )
            val pixels = fotuEng.renderImage(camera, width, height, opts, isCancelled, onProgress)
            if (!fastSpatialSkip) {
                FilmEdgeFringe.apply(pixels, width, height, isCancelled)
                if (chromaDenoiseRadius > 0 && !opts.grain) {
                    FilmChromaDenoise.apply(pixels, width, height, chromaDenoiseRadius, isCancelled, chromaKernel)
                }
            }
            Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        }
    }

    internal fun m9AutoWhite(
        look: LeicaM9Look, awb: LeicaM9WhiteBalance, ev: Float, isCancelled: () -> Boolean = { false },
    ): LeicaM9Look.AutoWhite {
        m9AutoCache?.takeIf { it.ev == ev }?.let { return it.balance }
        val samples = checkNotNull(m9Samples) { "缺少 M9 自动白平衡 RAW 取样" }
        val balance = look.solveAuto(activeProfile, camMul, awb, samples, sceneExposureGain(ev), meterBv, isCancelled)
        android.util.Log.i("Film", "m9Auto bv=$meterBv xy=${balance.point}")
        m9AutoCache = M9AutoCache(ev, balance)
        return balance
    }

    private fun sceneExposureGain(ev: Float): Float =
        linearHeadroom * FilmMath.pow(2f, ev + baselineExposure + activeProfile.baselineExposureOffset) * SCENE_EXPOSURE_SCALE

    internal fun typ240AutoWhite(
        look: LeicaM240Look, awb: LeicaM240WhiteBalance, ev: Float, cancelled: () -> Boolean = { false },
    ): LeicaM240WhiteBalance.Balance {
        typ240AutoCache?.takeIf { it.ev == ev }?.let { return it.balance }
        val samples = checkNotNull(typ240Samples) { "缺少 Typ 240 自动白平衡 RAW 取样" }
        return awb.solve(activeProfile, camMul, look, samples, sceneExposureGain(ev - BE_M240), meterBv, cancelled)
            .also {
                android.util.Log.i("Film", "typ240Auto bv=$meterBv xy=${it.point.x},${it.point.y} q8=(${it.point.red},${it.point.blue})")
                typ240AutoCache = Typ240AutoCache(ev, it)
            }
    }

    internal fun m10rAutoWhite(
        look: LeicaM10RLook, awb: LeicaM10RWhiteBalance, ev: Float, cancelled: () -> Boolean = { false },
    ): LeicaM10RWhiteBalance.Balance {
        m10rAutoCache?.takeIf { it.ev == ev }?.let { return it.balance }
        val samples = checkNotNull(m10rSamples) { "缺少 M10-R 自动白平衡 RAW 取样" }
        return awb.solve(activeProfile, camMul, look, samples, sceneExposureGain(ev - BE_M10R), meterBv, cancelled)
            .also {
                android.util.Log.i("Film", "m10rAuto bv=$meterBv xy=${it.point.x},${it.point.y} q8=(${it.point.red},${it.point.blue})")
                m10rAutoCache = M10rAutoCache(ev, it)
            }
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
        awb: LeicaM240WhiteBalance? = null,
        enhance: String = "off",
    ): Bitmap {
        if (isCancelled()) throw CancellationException("胶片渲染已取消")
        val asShot = LeicaDcpBridge.cameraWhite(activeProfile, camMul)
        // 交接白点固定为源相机现场白点；仅在未传 AWB 表时退化到纯 CCT/Duv 手动白点
        val scale = auto?.targetScale ?: awb?.targetScaleFor(look, asShot, wb)
        val bridgeWhite = if (auto != null || awb != null) asShot else {
            LeicaColorTemperature.manualWhite(wb, LeicaColorTemperature.duvOf(asShot)) ?: asShot
        }
        val shoulder = if (enhance == "soft") sceneExposureGain(ev - BE_M240) else null
        val gamut = enhance == "gamut"
        return renderBands(ev - BE_M240, isCancelled, onProgress, p3 = gamut && !monochrome) {
            // 内核带逐像素暂存，一个线程一个
            val kernel = LeicaM240Kernel(look, mode, contrast, saturation, monochrome, shoulder, gamut)
            val workerBridge = LeicaDcpBridge.create(activeProfile, look.adobe, bridgeWhite, targetScale = scale)
            val renderFn: (FloatArray, Int, Float, FloatArray?) -> Unit = { chunk, count, gain, _ ->
                workerBridge.toTyp240Camera12(chunk, count, gain)
                kernel.render(chunk, count, chunk)
            }
            renderFn
        }
    }

    private fun renderParallelWithFactory(
        ev: Float,
        isCancelled: () -> Boolean,
        onProgress: ((Float) -> Unit)?,
        createRenderer: () -> ((FloatArray, Int, Float) -> Unit),
    ): Bitmap = renderBands(ev, isCancelled, onProgress) {
        val r = createRenderer()
        val fn: (FloatArray, Int, Float, FloatArray?) -> Unit = { buf, count, gain, _ -> r(buf, count, gain) }
        fn
    }

    /**
     * 按行带并行渲染整幅。
     *
     * @param p3 渲染器输出的是 Display P3（sRGB 传递函数）编码，位图按 P3 标注
     * @param gainSink 非 null 时渲染器还要把每个像素的 HDR 线性值（与输出同一色域，SDR 白 = 1）
     *   写进第 4 个参数；这里按 2×2 线性平均算 Ultra HDR 增益图（log(ratio)/ln5，半分辨率）
     */
    private fun renderBands(
        ev: Float,
        isCancelled: () -> Boolean,
        onProgress: ((Float) -> Unit)?,
        p3: Boolean = false,
        gainSink: ((ByteArray, Int, Int) -> Unit)? = null,
        createRenderer: () -> ((FloatArray, Int, Float, FloatArray?) -> Unit),
    ): Bitmap {
        val camera = checkNotNull(cam) { "会话未 prepare()" }
        val gain = sceneExposureGain(ev)
        val pixels = IntArray(width * height)
        val workers = minOf(maxOf(Runtime.getRuntime().availableProcessors() - 1, 2), 6)
        val bandRows = maxOf(2, (CHUNK / maxOf(width, 1)) and 1.inv())
        val rounds = (height + bandRows - 1) / bandRows
        val gmW = width / 2
        val gmRows = arrayOfNulls<ByteArray>(if (gainSink != null) rounds else 0)
        val next = java.util.concurrent.atomic.AtomicInteger(0)
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(workers)
        try {
            val futures = (0 until workers).map {
                pool.submit {
                    val render = createRenderer()
                    val buf = FloatArray(bandRows * width * 3)
                    val hdr = if (gainSink != null) FloatArray(bandRows * width * 3) else null
                    while (true) {
                        if (isCancelled()) throw CancellationException("胶片渲染已取消")
                        val round = next.getAndIncrement()
                        if (round >= rounds) break
                        val top = round * bandRows
                        val rows = minOf(bandRows, height - top)
                        val start = top * width
                        val count = rows * width
                        val offset = start * 3
                        for (i in 0 until count * 3) buf[i] = (camera[offset + i].toInt() and 0xffff) / 65535f
                        render(buf, count, gain, hdr)
                        for (i in 0 until count) pixels[start + i] = toArgb(buf, i * 3)
                        if (hdr != null) gmRows[round] = gainBand(buf, hdr, rows, width, gmW)
                        onProgress?.invoke(done.incrementAndGet().toFloat() / rounds)
                    }
                }
            }
            for (f in futures) {
                try {
                    f.get()
                } catch (e: java.util.concurrent.ExecutionException) {
                    throw (e.cause ?: e)
                }
            }
        } finally {
            pool.shutdownNow()
        }
        FilmEdgeFringe.apply(pixels, width, height, isCancelled)
        if (chromaDenoiseRadius > 0) {
            FilmChromaDenoise.apply(pixels, width, height, chromaDenoiseRadius, isCancelled, chromaKernel)
        }
        if (gainSink != null) {
            val out = java.io.ByteArrayOutputStream()
            for (r in gmRows) if (r != null) out.write(r)
            gainSink(out.toByteArray(), gmW, height / 2)
        }
        val space = android.graphics.ColorSpace.get(
            if (p3) android.graphics.ColorSpace.Named.DISPLAY_P3 else android.graphics.ColorSpace.Named.SRGB,
        )
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, space)
            .apply { setPixels(pixels, 0, width, 0, 0, width, height) }
    }

    /** 一条行带的增益图：SDR（编码值）与 HDR（线性）各自 2×2 线性平均后取 log(ratio)/ln5。 */
    private fun gainBand(sdr: FloatArray, hdr: FloatArray, rows: Int, w: Int, gmW: Int): ByteArray {
        val out = ByteArray((rows / 2) * gmW * 3)
        for (hy in 0 until rows / 2) {
            for (hx in 0 until gmW) {
                for (c in 0..2) {
                    var hs = 0f
                    var ss = 0f
                    for (dy in 0..1) for (dx in 0..1) {
                        val o = ((hy * 2 + dy) * w + hx * 2 + dx) * 3 + c
                        hs += hdr[o].coerceAtLeast(0f)
                        ss += OppoKernel.srgbEotfHdrt(sdr[o].coerceIn(0f, 1f))
                    }
                    val ratio = (hs * 0.25f) / (ss * 0.25f).coerceAtLeast(1e-6f)
                    val v = (kotlin.math.ln(ratio.coerceAtLeast(1e-6f)) / GAIN_MAP_FACTOR).coerceIn(0f, 1f)
                    out[(hy * gmW + hx) * 3 + c] = (v * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return out
    }

    private fun renderLeica(
        ev: Float,
        isCancelled: () -> Boolean,
        onProgress: ((Float) -> Unit)?,
        highlightDesat: Boolean = true,
        render: (FloatArray, Int, Float) -> Unit,
    ): Bitmap {
        val camera = checkNotNull(cam) { "会话未 prepare()" }
        val gain = sceneExposureGain(ev)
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
            FilmChromaDenoise.apply(pixels, width, height, chromaDenoiseRadius, isCancelled, chromaKernel)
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
        inverseTable: HueSatInverse.Table?,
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
            inverseTable = inverseTable,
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

    private fun toArgb(rgb: FloatArray, offset: Int): Int = Companion.toArgb(rgb, offset)

    fun close() {
        cam = null
        m9Samples = null
        m9AutoCache = null
        typ240Samples = null
        typ240AutoCache = null
        m10rSamples = null
        m10rAutoCache = null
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

        /** 统一场景参考中灰基准：`0.18 / ACR3_GREY_IN`（`anycam/core/raw.py: scene_exposure`）。 */
        private const val SCENE_EXPOSURE_SCALE = 0.18f / 0.0941414f
        /** Ultra HDR 增益图编码的 ln(5)（与 [OppoKernel] 同一口径）。 */
        private const val GAIN_MAP_FACTOR = 1.6094379f
        private const val BE_M240 = 0.80f
        private const val BE_M10R = 0.75f

        private val EMPTY_FLOAT = FloatArray(0)
        /** 每块像素数：太小进度回调过密，太大取消响应慢。 */
        private const val CHUNK = 1 shl 16

        /** 低于此像素数不值得开线程池（512 预览 = 262k，仍然受益）。 */
        private const val PARALLEL_MIN_PX = 60_000

        /** 14U 是 8 核；再往上抢缓存不划算。 */
        private const val MAX_THREADS = 8

        /** 快速模式伪逆轮数。 */
        const val FAST_ROUNDS = 8

        internal fun toArgb(rgb: FloatArray, offset: Int): Int {
            val r = (rgb[offset].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
            val g = (rgb[offset + 1].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
            val b = (rgb[offset + 2].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}
