package com.galleryai.film

import com.galleryai.dcp.DcpProfile
import com.galleryai.hncs.HncsRaw
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ln
import kotlin.math.pow

/**
 * FotuFilm spectral-physical film engine (`anycam/engines/film.py`).
 *
 * Single-DCP ProPhoto D50 transfer -> optional physical halation -> 65^3 ProPhoto 1.8 LUT
 * (+ optional Poisson clump grain on LUT code) -> Display P3 -> sRGB.
 */
internal class FotuFilmEngine private constructor(
    val prepared: FotuPreparedFilm,
    val latticeN: Int,
    val lattice: FloatArray, // N * N * N * 3
    private val calib: DcpCalibration.Result,
    private val kScene: Float,
    private val ppClip: Float,
) {
    /** Converts linear camera RGB -> encoded sRGB [0..1] for pixel arrays (no spatial effects). */
    fun renderPixels(
        cam: FloatArray,
        count: Int,
        out: FloatArray,
    ) {
        val hsmOp = if (calib.srcHueSat.isNotEmpty()) HueSatOp(preserveHighlightHeadroom = true) else null
        val pp = FloatArray(3)
        val encPp = FloatArray(3)
        val srgb = FloatArray(3)
        val camToPp = calib.camToPp
        val table = calib.srcHueSat
        val dims = calib.hueSatDims
        val srgbHsm = calib.hueSatSrgbEncoded
        for (i in 0 until count * 3 step 3) {
            FilmMath.mul(camToPp, cam[i], cam[i + 1], cam[i + 2], pp)
            pp[0] = pp[0].coerceAtLeast(0f)
            pp[1] = pp[1].coerceAtLeast(0f)
            pp[2] = pp[2].coerceAtLeast(0f)
            hsmOp?.applyInPlace(pp, table, dims, srgbHsm)
            val c0 = sceneToAxis(pp[0] * kScene)
            val c1 = sceneToAxis(pp[1] * kScene)
            val c2 = sceneToAxis(pp[2] * kScene)
            evalLatticeAndDecodeSrgb(c0, c1, c2, encPp, srgb)
            out[i] = srgb[0]; out[i + 1] = srgb[1]; out[i + 2] = srgb[2]
        }
    }

    /**
     * Full-frame ARGB renderer supporting optional physical halation + Poisson clump grain
     * in bounded heap memory even at 12.6MP.
     */
    fun renderImage(
        camera: ShortArray,
        w: Int,
        h: Int,
        options: FotuOptions,
        isCancelled: () -> Boolean = { false },
        onProgress: ((Float) -> Unit)? = null,
    ): IntArray {
        val opts = options
        val haloModel = if (opts.halation) {
            FotuFilmSpatial.HalationModel(
                prepared.stock.halation, prepared, ppClip, opts.frameSize,
                FotuFilmSpatial.BOOSTS[opts.lightBoost],
            ).takeIf { it.active }
        } else null
        val grainModel = if (opts.grain) {
            FotuFilmSpatial.GrainModel(prepared.stock.grain, prepared, ::axisToSceneScalar).takeIf { it.active }
        } else null

        val pixels = IntArray(w * h)
        if (haloModel == null && grainModel == null) {
            renderFastParallel(camera, w, h, pixels, isCancelled, onProgress)
            return pixels
        }

        val camToPp = calib.camToPp
        val table = calib.srcHueSat
        val dims = calib.hueSatDims
        val srgbHsm = calib.hueSatSrgbEncoded

        fun readPpAt(x: Int, y: Int, hsmOp: HueSatOp?, outPp: FloatArray) {
            val o = (y * w + x) * 3
            val r = (camera[o].toInt() and 0xffff) / 65535f
            val g = (camera[o + 1].toInt() and 0xffff) / 65535f
            val b = (camera[o + 2].toInt() and 0xffff) / 65535f
            FilmMath.mul(camToPp, r, g, b, outPp)
            outPp[0] = outPp[0].coerceAtLeast(0f)
            outPp[1] = outPp[1].coerceAtLeast(0f)
            outPp[2] = outPp[2].coerceAtLeast(0f)
            hsmOp?.applyInPlace(outPp, table, dims, srgbHsm)
            outPp[0] *= kScene; outPp[1] *= kScene; outPp[2] *= kScene
        }

        val haloField = if (haloModel != null) {
            val tlHsm = if (table.isNotEmpty()) ThreadLocal.withInitial { HueSatOp(preserveHighlightHeadroom = true) } else null
            haloModel.prepareField(w, h) { x, y, out -> readPpAt(x, y, tlHsm?.get(), out) }
        } else null
        onProgress?.invoke(0.25f)

        val useNative = FilmNative.available
        if (grainModel == null) {
            val workers = minOf(maxOf(Runtime.getRuntime().availableProcessors() - 1, 2), 6)
            val rowsPerBand = maxOf(8, 65536 / maxOf(w, 1))
            val totalBands = (h + rowsPerBand - 1) / rowsPerBand
            val next = AtomicInteger(0)
            val done = AtomicInteger(0)
            val pool = Executors.newFixedThreadPool(workers)
            try {
                val futures = (0 until workers).map {
                    pool.submit {
                        val hsm = if (table.isNotEmpty()) HueSatOp(preserveHighlightHeadroom = true) else null
                        val ppW = FloatArray(3)
                        val eBW = FloatArray(3); val iJW = FloatArray(9); val dEW = FloatArray(3); val dLW = FloatArray(3)
                        val encW = FloatArray(3); val srgbW = FloatArray(3)
                        val codeBand = if (useNative) FloatArray(rowsPerBand * w * 3) else null
                        while (true) {
                            if (isCancelled()) throw CancellationException("胶片渲染已取消")
                            val b = next.getAndIncrement()
                            if (b >= totalBands) break
                            val y0 = b * rowsPerBand
                            val y1 = minOf(y0 + rowsPerBand, h)
                            val bandRows = y1 - y0
                            if (codeBand != null) {
                                var off = 0
                                for (y in y0 until y1) {
                                    for (x in 0 until w) {
                                        readPpAt(x, y, hsm, ppW)
                                        if (haloModel != null && haloField != null) {
                                            haloModel.applyPixel(haloField, x, y, w, h, ppW, eBW, iJW, dEW, dLW)
                                        }
                                        codeBand[off] = sceneToAxis(ppW[0])
                                        codeBand[off + 1] = sceneToAxis(ppW[1])
                                        codeBand[off + 2] = sceneToAxis(ppW[2])
                                        off += 3
                                    }
                                }
                                val ok = HncsRaw.fotuEvalLatticeSrgbBand(
                                    codeBand, bandRows * w, PP_TO_SRGB, lattice, latticeN, pixels, y0 * w,
                                )
                                if (!ok) {
                                    for (i in 0 until bandRows * w) {
                                        val cOff = i * 3
                                        evalLatticeAndDecodeSrgb(codeBand[cOff], codeBand[cOff + 1], codeBand[cOff + 2], encW, srgbW)
                                        pixels[y0 * w + i] = FilmSession.toArgb(srgbW, 0)
                                    }
                                }
                            } else {
                                for (y in y0 until y1) {
                                    for (x in 0 until w) {
                                        readPpAt(x, y, hsm, ppW)
                                        if (haloModel != null && haloField != null) {
                                            haloModel.applyPixel(haloField, x, y, w, h, ppW, eBW, iJW, dEW, dLW)
                                        }
                                        evalLatticeAndDecodeSrgb(
                                            sceneToAxis(ppW[0]), sceneToAxis(ppW[1]), sceneToAxis(ppW[2]),
                                            encW, srgbW,
                                        )
                                        pixels[y * w + x] = FilmSession.toArgb(srgbW, 0)
                                    }
                                }
                            }
                            onProgress?.invoke(0.25f + 0.75f * done.incrementAndGet() / totalBands)
                        }
                    }
                }
                for (f in futures) {
                    try { f.get() } catch (e: ExecutionException) { throw (e.cause ?: e) }
                }
            } finally {
                pool.shutdownNow()
            }
            return pixels
        }

        // Grain enabled: parallel deterministic strips with O(radius * W) per worker
        val tlHsm = if (table.isNotEmpty()) ThreadLocal.withInitial { HueSatOp(preserveHighlightHeadroom = true) } else null
        val tlHaloScratch = if (haloModel != null) ThreadLocal.withInitial {
            Array(4) { i -> if (i == 1) FloatArray(9) else FloatArray(3) }
        } else null
        val tlEvalScratch = ThreadLocal.withInitial { Array(3) { FloatArray(3) } }
        grainModel.applyParallel(
            w = w,
            h = h,
            frameKey = opts.frameSize,
            seed = opts.grainSeed,
            isCancelled = isCancelled,
            fillInputBand = { yStart, rows, codeBand ->
                val hsm = tlHsm?.get()
                val hs = tlHaloScratch?.get()
                val pp = tlEvalScratch.get()!![0]
                var off = 0
                for (y in yStart until (yStart + rows)) {
                    for (x in 0 until w) {
                        readPpAt(x, y, hsm, pp)
                        if (haloModel != null && haloField != null && hs != null) {
                            haloModel.applyPixel(haloField, x, y, w, h, pp, hs[0], hs[1], hs[2], hs[3])
                        }
                        codeBand[off] = sceneToAxis(pp[0])
                        codeBand[off + 1] = sceneToAxis(pp[1])
                        codeBand[off + 2] = sceneToAxis(pp[2])
                        off += 3
                    }
                }
            },
            consumeOutputBand = { yStart, rows, codeBand ->
                val count = rows * w
                val dstOffset = yStart * w
                if (useNative && HncsRaw.fotuEvalLatticeSrgbBand(
                        codeBand, count, PP_TO_SRGB, lattice, latticeN, pixels, dstOffset,
                    )
                ) {
                    return@applyParallel
                }
                val scratch = tlEvalScratch.get()!!
                val encPp = scratch[1]
                val srgb = scratch[2]
                for (i in 0 until count) {
                    val o = i * 3
                    evalLatticeAndDecodeSrgb(codeBand[o], codeBand[o + 1], codeBand[o + 2], encPp, srgb)
                    pixels[dstOffset + i] = FilmSession.toArgb(srgb, 0)
                }
            },
            onProgress = onProgress,
        )
        return pixels
    }

    private fun renderFastParallel(
        camera: ShortArray,
        w: Int,
        h: Int,
        pixels: IntArray,
        isCancelled: () -> Boolean,
        onProgress: ((Float) -> Unit)?,
    ) {
        val size = w * h
        val useNative = FilmNative.available
        val band = 1 shl 16
        val rounds = (size + band - 1) / band
        val workers = minOf(maxOf(Runtime.getRuntime().availableProcessors() - 1, 2), 6)
        val next = AtomicInteger(0)
        val done = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(workers)
        try {
            val camToPp = calib.camToPp
            val table = calib.srcHueSat.takeIf { it.isNotEmpty() }
            val dims = if (table != null) calib.hueSatDims else null
            val srgbHsm = calib.hueSatSrgbEncoded
            val futures = (0 until workers).map {
                pool.submit {
                    val buf = if (!useNative) FloatArray(band * 3) else null
                    while (true) {
                        if (isCancelled()) throw CancellationException("胶片渲染已取消")
                        val r = next.getAndIncrement()
                        if (r >= rounds) break
                        val start = r * band
                        val count = minOf(band, size - start)
                        if (useNative && HncsRaw.fotuRenderCameraBand(
                                camera, start, count, camToPp, PP_TO_SRGB,
                                table, dims, srgbHsm, kScene, lattice, latticeN, pixels,
                            )
                        ) {
                            onProgress?.invoke(done.incrementAndGet().toFloat() / rounds)
                            continue
                        }
                        val localBuf = buf ?: FloatArray(band * 3)
                        val offset = start * 3
                        for (i in 0 until count) {
                            val o = offset + i * 3
                            localBuf[i * 3] = (camera[o].toInt() and 0xffff) / 65535f
                            localBuf[i * 3 + 1] = (camera[o + 1].toInt() and 0xffff) / 65535f
                            localBuf[i * 3 + 2] = (camera[o + 2].toInt() and 0xffff) / 65535f
                        }
                        renderPixels(localBuf, count, localBuf)
                        for (i in 0 until count) pixels[start + i] = FilmSession.toArgb(localBuf, i * 3)
                        onProgress?.invoke(done.incrementAndGet().toFloat() / rounds)
                    }
                }
            }
            for (f in futures) {
                try { f.get() } catch (e: ExecutionException) { throw (e.cause ?: e) }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun evalLatticeAndDecodeSrgb(c0: Float, c1: Float, c2: Float, encPp: FloatArray, srgb: FloatArray) {
        val n = latticeN
        val m = n - 1
        val pr = c0.coerceIn(0f, 1f) * m
        val pg = c1.coerceIn(0f, 1f) * m
        val pb = c2.coerceIn(0f, 1f) * m
        val r0 = pr.toInt().coerceIn(0, n - 2)
        val g0 = pg.toInt().coerceIn(0, n - 2)
        val b0 = pb.toInt().coerceIn(0, n - 2)
        val fr = pr - r0; val fg = pg - g0; val fb = pb - b0
        val s0 = n * 3
        val s1 = n * n * 3
        val base = b0 * s1 + g0 * s0 + r0 * 3
        for (c in 0..2) {
            val c000 = lattice[base + c]; val c100 = lattice[base + 3 + c]
            val c010 = lattice[base + s0 + c]; val c110 = lattice[base + s0 + 3 + c]
            val c001 = lattice[base + s1 + c]; val c101 = lattice[base + s1 + 3 + c]
            val c011 = lattice[base + s1 + s0 + c]; val c111 = lattice[base + s1 + s0 + 3 + c]
            val y0 = (c000 + fr * (c100 - c000)) + fg * ((c010 + fr * (c110 - c010)) - (c000 + fr * (c100 - c000)))
            val y1 = (c001 + fr * (c101 - c001)) + fg * ((c011 + fr * (c111 - c011)) - (c001 + fr * (c101 - c001)))
            val u = (y0 + fb * (y1 - y0)).coerceIn(0f, 1f)
            encPp[c] = pow18Fast(u)
        }
        FilmMath.mul(PP_TO_SRGB, encPp[0], encPp[1], encPp[2], srgb)
        srgb[0] = srgbEncodeFast(srgb[0].coerceIn(0f, 1f))
        srgb[1] = srgbEncodeFast(srgb[1].coerceIn(0f, 1f))
        srgb[2] = srgbEncodeFast(srgb[2].coerceIn(0f, 1f))
    }

    companion object {
        const val LATTICE_N = 65
        const val THUMB_LATTICE_N = 33
        private const val NORMAL_TOP = 2.88
        private const val AXIS_NORMAL = 0.8
        private const val HEADROOM_STOPS = 7.0
        private const val PP_GAMMA = 1.8f

        private val INV_LN2 = 1.0 / ln(2.0)

        private val PROPHOTO_TO_XYZ = doubleArrayOf(
            0.7976749, 0.1351917, 0.0313534,
            0.2880402, 0.7118741, 0.0000857,
            0.0000000, 0.0000000, 0.8252100,
        )
        private val XYZ_D65 = doubleArrayOf(0.95047, 1.0, 1.08883)
        private val XYZ_D50 = doubleArrayOf(0.9642, 1.0, 0.8249)
        private val BRADFORD = doubleArrayOf(
            0.8951, 0.2664, -0.1614,
            -0.7502, 1.7135, 0.0367,
            0.0389, -0.0685, 1.0296,
        )
        private val SRGB_TO_XYZ = doubleArrayOf(
            0.4124564, 0.3575761, 0.1804375,
            0.2126729, 0.7151522, 0.0721750,
            0.0193339, 0.1191920, 0.9503041,
        )
        private val P3_TO_XYZ = doubleArrayOf(
            0.4865709, 0.2656677, 0.1982173,
            0.2289746, 0.6917385, 0.0792869,
            0.0000000, 0.0451134, 1.0439444,
        )
        private val CAT_D50_D65 = cat(XYZ_D50, XYZ_D65)
        private val P3_TO_PP = matMul3(inv3(PROPHOTO_TO_XYZ), matMul3(inv3(CAT_D50_D65), P3_TO_XYZ))
        private val PP_TO_P3 = matMul3(inv3(P3_TO_XYZ), matMul3(CAT_D50_D65, PROPHOTO_TO_XYZ)).map { it.toFloat() }.toFloatArray()
        private val P3_TO_SRGB = matMul3(inv3(SRGB_TO_XYZ), P3_TO_XYZ).map { it.toFloat() }.toFloatArray()
        private val PP_TO_SRGB = matMul3(inv3(SRGB_TO_XYZ), matMul3(CAT_D50_D65, PROPHOTO_TO_XYZ)).map { it.toFloat() }.toFloatArray()

        private const val FAST_LUT_N = 4096
        private val POW_18_LUT = FloatArray(FAST_LUT_N + 2) { i ->
            minOf(1.0, i.toDouble() / FAST_LUT_N).pow(PP_GAMMA.toDouble()).toFloat()
        }
        private val SRGB_ENC_LUT = FloatArray(FAST_LUT_N + 2) { i ->
            val x = minOf(1.0, i.toDouble() / FAST_LUT_N)
            if (x <= 0.0031308) (x * 12.92).toFloat() else (1.055 * x.pow(1.0 / 2.4) - 0.055).toFloat()
        }

        private fun pow18Fast(u: Float): Float {
            if (u <= 0f) return 0f
            if (u >= 1f) return 1f
            val f = u * FAST_LUT_N
            val idx = f.toInt()
            val v0 = POW_18_LUT[idx]
            return v0 + (POW_18_LUT[idx + 1] - v0) * (f - idx)
        }

        private fun srgbEncodeFast(x: Float): Float {
            if (x <= 0.0031308f) return if (x > 0f) x * 12.92f else 0f
            if (x >= 1f) return 1f
            val f = x * FAST_LUT_N
            val idx = f.toInt()
            val v0 = SRGB_ENC_LUT[idx]
            return v0 + (SRGB_ENC_LUT[idx + 1] - v0) * (f - idx)
        }

        fun axisToSceneScalar(u: Double): Double {
            val uc = u.coerceIn(0.0, 1.0)
            return if (uc <= AXIS_NORMAL) {
                NORMAL_TOP * (uc / AXIS_NORMAL).pow(PP_GAMMA.toDouble())
            } else {
                NORMAL_TOP * 2.0.pow(HEADROOM_STOPS * (uc - AXIS_NORMAL) / (1.0 - AXIS_NORMAL))
            }
        }

        fun sceneToAxis(x: Float): Float {
            val xc = x.coerceAtLeast(0f)
            return if (xc <= NORMAL_TOP.toFloat()) {
                (AXIS_NORMAL * (xc / NORMAL_TOP).coerceIn(0.0, 1.0).pow(1.0 / PP_GAMMA)).toFloat()
            } else {
                val log2v = ln((xc / NORMAL_TOP).coerceAtLeast(1.0)) * INV_LN2
                (AXIS_NORMAL + (1.0 - AXIS_NORMAL) * log2v / HEADROOM_STOPS).coerceAtMost(1.0).toFloat()
            }
        }

        fun create(
            data: FotuData,
            source: DcpProfile,
            camMul: FloatArray,
            kScene: Float,
            ppClip: Float,
            options: FotuOptions,
            cacheDir: File? = null,
            latticeN: Int = LATTICE_N,
        ): FotuFilmEngine {
            val prepared = FotuPreparedFilm.create(data, options)
            val lattice = getOrBuildLattice(data, prepared, cacheDir, latticeN)
            // `film.py`：src.white_of_neutral（dcp.py 的 Robertson 解）定场景白点，FM/HSM 都在它的 CCT 上插值
            val sceneCct = LeicaColorTemperature.nearestKelvin(LeicaDcpBridge.cameraWhite(source, camMul))
            val calib = DcpCalibration.build(
                source, camMul, 1f, DcpCalibration.FmPolicy.BLEND_BY_CCT, cctOverride = sceneCct,
            )
            return FotuFilmEngine(prepared, latticeN, lattice, calib, kScene, ppClip)
        }

        // 纯 Kotlin 内存 LRU（兼容 JVM 单元测试 + 避免滑杆微调重复读盘）
        private val memoryLuts = object : LinkedHashMap<String, FloatArray>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?): Boolean = size > 4
        }

        private fun getCachedLut(key: String, totalFloats: Int): FloatArray? = synchronized(memoryLuts) {
            memoryLuts[key]?.takeIf { it.size == totalFloats }
        }

        private fun putCachedLut(key: String, arr: FloatArray) = synchronized(memoryLuts) {
            memoryLuts[key] = arr
        }

        fun getOrBuildLattice(
            data: FotuData,
            prepared: FotuPreparedFilm,
            cacheDir: File? = null,
            latticeN: Int = LATTICE_N,
        ): FloatArray {
            val totalFloats = latticeN * latticeN * latticeN * 3
            val key = "${prepared.options.latticeKey(data.digest)}_n$latticeN"
            getCachedLut(key, totalFloats)?.let { return it }

            val cacheFile = cacheDir?.let { File(File(it, "fotufilm"), "$key.lut") }
            if (cacheFile != null && cacheFile.isFile && cacheFile.length() == totalFloats * 4L + 8L) {
                val loaded = runCatching {
                    val bytes = cacheFile.readBytes()
                    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
                    val magic = buf.int
                    val n = buf.int
                    if (magic == 0x464C5554 && n == latticeN) {
                        FloatArray(totalFloats).also { arr -> buf.asFloatBuffer().get(arr) }
                    } else null
                }.getOrNull()
                if (loaded != null) {
                    putCachedLut(key, loaded)
                    return loaded
                }
            }

            val sc = DoubleArray(latticeN) { axisToSceneScalar(it.toDouble() / (latticeN - 1)) }
            val out = FloatArray(totalFloats)
            val invGamma = 1.0 / PP_GAMMA
            val workers = minOf(maxOf(Runtime.getRuntime().availableProcessors() - 1, 2), 6)
            val nextB = AtomicInteger(0)
            val pool = Executors.newFixedThreadPool(workers)
            try {
                val futures = (0 until workers).map {
                    pool.submit {
                        val worker = prepared.newWorker()
                        val p3 = DoubleArray(3)
                        while (true) {
                            val bi = nextB.getAndIncrement()
                            if (bi >= latticeN) break
                            val bVal = sc[bi]
                            for (gi in 0 until latticeN) {
                                val gVal = sc[gi]
                                for (ri in 0 until latticeN) {
                                    worker.renderP3Linear(sc[ri], gVal, bVal, p3)
                                    val pp0 = maxOf(P3_TO_PP[0] * p3[0] + P3_TO_PP[1] * p3[1] + P3_TO_PP[2] * p3[2], 0.0)
                                    val pp1 = maxOf(P3_TO_PP[3] * p3[0] + P3_TO_PP[4] * p3[1] + P3_TO_PP[5] * p3[2], 0.0)
                                    val pp2 = maxOf(P3_TO_PP[6] * p3[0] + P3_TO_PP[7] * p3[1] + P3_TO_PP[8] * p3[2], 0.0)
                                    val idx = ((bi * latticeN + gi) * latticeN + ri) * 3
                                    out[idx] = pp0.pow(invGamma).coerceIn(0.0, 1.0).toFloat()
                                    out[idx + 1] = pp1.pow(invGamma).coerceIn(0.0, 1.0).toFloat()
                                    out[idx + 2] = pp2.pow(invGamma).coerceIn(0.0, 1.0).toFloat()
                                }
                            }
                        }
                    }
                }
                for (f in futures) {
                    try { f.get() } catch (e: ExecutionException) { throw (e.cause ?: e) }
                }
            } finally {
                pool.shutdownNow()
            }

            if (cacheFile != null) {
                runCatching {
                    cacheFile.parentFile?.mkdirs()
                    val tmp = File(cacheFile.parentFile, "$key.tmp")
                    val buf = ByteBuffer.allocate(8 + totalFloats * 4).order(ByteOrder.BIG_ENDIAN)
                    buf.putInt(0x464C5554)
                    buf.putInt(latticeN)
                    buf.asFloatBuffer().put(out)
                    tmp.writeBytes(buf.array())
                    tmp.renameTo(cacheFile)
                }
            }
            putCachedLut(key, out)
            return out
        }

        private fun cat(from: DoubleArray, to: DoubleArray): DoubleArray {
            val s0 = BRADFORD[0] * from[0] + BRADFORD[1] * from[1] + BRADFORD[2] * from[2]
            val s1 = BRADFORD[3] * from[0] + BRADFORD[4] * from[1] + BRADFORD[5] * from[2]
            val s2 = BRADFORD[6] * from[0] + BRADFORD[7] * from[1] + BRADFORD[8] * from[2]
            val d0 = BRADFORD[0] * to[0] + BRADFORD[1] * to[1] + BRADFORD[2] * to[2]
            val d1 = BRADFORD[3] * to[0] + BRADFORD[4] * to[1] + BRADFORD[5] * to[2]
            val d2 = BRADFORD[6] * to[0] + BRADFORD[7] * to[1] + BRADFORD[8] * to[2]
            val scales = doubleArrayOf(d0 / s0, d1 / s1, d2 / s2)
            val scaled = DoubleArray(9) { i -> BRADFORD[i] * scales[i / 3] }
            return matMul3(inv3(BRADFORD), scaled)
        }

        private fun matMul3(a: DoubleArray, b: DoubleArray): DoubleArray = DoubleArray(9) { idx ->
            val r = idx / 3; val c = idx % 3
            a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
        }

        private fun inv3(m: DoubleArray): DoubleArray {
            val a = m[0]; val b = m[1]; val c = m[2]
            val d = m[3]; val e = m[4]; val f = m[5]
            val g = m[6]; val h = m[7]; val i = m[8]
            val c00 = e * i - f * h; val c01 = -(d * i - f * g); val c02 = d * h - e * g
            val c10 = -(b * i - c * h); val c11 = a * i - c * g; val c12 = -(a * h - b * g)
            val c20 = b * f - c * e; val c21 = -(a * f - c * d); val c22 = a * e - b * d
            val det = a * c00 + b * c01 + c * c02
            return doubleArrayOf(
                c00 / det, c10 / det, c20 / det,
                c01 / det, c11 / det, c21 / det,
                c02 / det, c12 / det, c22 / det,
            )
        }
    }
}
