package com.galleryai.film

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import com.galleryai.dcp.DcpParser
import com.galleryai.dcp.DcpProfile
import com.galleryai.hncs.HncsRaw
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

/**
 * OPPO Find X9 Ultra 大师模式引擎，逐环节对齐 `anycam/engines/oppo.py`：
 *
 * 源 DCP ─双 DCP 桥（同一场景白点）→ X9U 23mm 主摄相机值 → X9U WB + CCM(lux × CCT) → ProProc builtin gamma
 * → BasicTone（LMT 6 槽 + SC + CWCM，64³）→ HDRTransform processMasterV2 → Display P3 SDR（+ Ultra HDR 增益图）。
 *
 * 全分辨率渲染，不在内存里留整幅中间图：第一遍逐条带算到 HLG，只累加 ~1K 的面积缩略图；
 * 系数解出后第二遍重算条带并直接写成片。目标端固定为 X9U 23mm 主摄的 Adobe Standard，
 * 因为 look 里的 CCM / LMT / builtin gamma 都只属于主摄模组。
 */
object OppoEngine {

    /** 目标端：X9U 23mm 主摄 Adobe Standard（AnyCam `X9U_DCP`）。 */
    const val TARGET_DCP_ASSET = "dcp/oppo_x9u_wide.dcp"

    /** `X9U_BASELINE_EV`：X9U 自家 RAW 的 BaselineExposure。 */
    private const val X9U_BASELINE_EV = 2f

    /** 大师模式面板上的 BasicTone / CCM 控件（范围与 AnyCam CLI 相同）。 */
    data class Controls(
        /** -1 = TriggerBIN 自动；0..5 = 固定 LMT 槽。 */
        val lmt: Int = -1,
        /** 影调、饱和、冷暖、色调：-100..100。 */
        val tone: Float = 0f,
        val saturation: Float = 0f,
        val warmth: Float = 0f,
        val tint: Float = 0f,
        /** 场景照度 luxIndex：选 CCM 触发区；超过 look 阈值时打开 ProProc 色度混合支路。 */
        val lux: Float = 200f,
    )

    @Volatile
    private var cached: OppoLook? = null

    fun load(context: Context): OppoLook =
        cached ?: context.assets.open(OppoLook.ASSET).use { OppoLook.decode(it.readBytes()) }
            .also { cached = it }

    internal fun exposureScale(
        ev: Float,
        baselineEv: Float,
        profileOffset: Float,
        linearHeadroom: Float = 1f,
    ): Float = linearHeadroom * FilmMath.pow(2f, ev + baselineEv + profileOffset - X9U_BASELINE_EV)

    /** 前段：源相机线性 → ProProc code（逐像素，状态在实例里，一个线程一个）。 */
    private class Front(
        private val bridge: LeicaDcpBridge,
        private val ccm: FloatArray,
        private val look: OppoLook,
        private val k: Float,
        private val luxBlend: Boolean,
    ) {
        private val tmp = FloatArray(3)

        /** [buf] 为 [count] 个交错的线性相机 RGB，原地变成 code。 */
        fun run(buf: FloatArray, count: Int) {
            bridge.toCameraCodes(buf, count, k, 1f)
            for (i in 0 until count * 3 step 3) {
                FilmMath.mul(ccm, buf[i], buf[i + 1], buf[i + 2], tmp)
                buf[i] = tmp[0]; buf[i + 1] = tmp[1]; buf[i + 2] = tmp[2]
            }
            OppoKernel.encodeMain(buf, count, look.builtin, look.cap, luxBlend, buf)
        }
    }

    fun render(
        context: Context,
        cam: ShortArray,
        width: Int,
        height: Int,
        source: DcpProfile,
        camMul: FloatArray,
        baselineEv: Float,
        profileOffset: Float,
        ev: Float,
        lookAsset: String,
        controls: Controls = Controls(),
        isCancelled: () -> Boolean,
        onProgress: ((Float) -> Unit)?,
        /** 非 null 时顺带产出 Ultra HDR 增益图（半分辨率 RGB，值 = log(ratio)/ln5×255，P3 域）。 */
        gainSink: ((ByteArray, Int, Int) -> Unit)? = null,
        /** 引导滤波核：0 = 矩形窗（与 AnyCam 逐位一致），1 = 二项式级联高斯。 */
        kernel: Int = OppoKernel.KERNEL_BOX,
        /** 原生线性解码为留出白平衡去马赛克净空而整体除以的倍率，需在此乘回以对齐实际曝光。 */
        linearHeadroom: Float = 1f,
    ): Bitmap {
        val look = load(context)
        val target = DcpParser.parseAsset(context, TARGET_DCP_ASSET, "oppo_x9u_wide")
        val mapping = LeicaDcpBridge.mappingOf(target)
        // `solve_wb`（camera）：源配置解出场景白点，两端都在它上面取插值；CCM 的 CCT 也取它。
        val white = LeicaDcpBridge.cameraWhite(source, camMul)
        val cct = LeicaColorTemperature.nearestKelvin(white)
        val ccm = interpolateCcm(look.ccms, controls.lux, cct)
        val k = exposureScale(ev, baselineEv, profileOffset, linearHeadroom)
        val luxBlend = controls.lux > look.luxThreshold
        val workers = minOf(maxOf(Runtime.getRuntime().availableProcessors() - 1, 2), 6)
        val fronts = ThreadLocal.withInitial {
            Front(LeicaDcpBridge.create(source, mapping, white), ccm, look, k, luxBlend)
        }

        fun loadRows(top: Int, rows: Int, buf: FloatArray) {
            val base = top * width * 3
            for (i in 0 until rows * width * 3) buf[i] = (cam[base + i].toInt() and 0xFFFF) / 65535f
        }

        // Step 2：TriggerBIN —— 对 code 图每 8 行 8 列取一点做 AEC 统计
        val weights = if (controls.lmt in 0..5) {
            FloatArray(6).also { it[controls.lmt] = 1f }
        } else {
            lmtWeights(look, cam, width, height, fronts.get()!!)
        }
        if (isCancelled()) throw CancellationException("胶片渲染已取消")
        val lut = OppoKernel.composeBasicTone(
            look.slots(lookAsset), weights, look.sc, look.cwcm,
            controls.tone, controls.saturation, controls.warmth, controls.tint,
        )

        val stripH = 128
        val stripCount = (height + stripH - 1) / stripH
        val useNative = FilmNative.available

        /** 一条 strip：源 → code → HLG（交错 RGB），写进 [hlg]。 */
        fun hlgStrip(top: Int, rows: Int, buf: FloatArray, hlg: FloatArray) {
            loadRows(top, rows, buf)
            val count = rows * width
            fronts.get()!!.run(buf, count)
            if (!(useNative && HncsRaw.oppoTrilinearBand(lut, 64, buf, 0, count, hlg))) {
                OppoKernel.trilinear(lut, 64, buf, count, hlg)
            }
        }

        // 第一遍：只累加 HDRTransform 需要的 ~1K 面积缩略图
        val (smallW, smallH) = smallSize(width, height)
        val small = Array(3) { FloatArray(smallW * smallH) }
        val area = AreaAccumulator(width, height, smallW, smallH)
        runStrips(stripCount, width, workers, isCancelled, { onProgress?.invoke(0.45f * it) }) { sIdx, scratch ->
            val top = sIdx * stripH
            val rows = minOf(stripH, height - top)
            hlgStrip(top, rows, scratch.buf, scratch.hlg)
            area.addStrip(scratch.hlg, top, rows, small)
        }
        val (a, b) = OppoKernel.hdrtCoefficients(small[0], small[1], small[2], smallW, smallH, look.toneCurve, kernel)
        onProgress?.invoke(0.5f)

        // 第二遍：重算 strip，作用 HDRTransform，直接写 Display P3 成片与增益图
        val pixels = IntArray(width * height)
        val gmW = width / 2
        val gmChunks = if (gainSink != null) arrayOfNulls<ByteArray>(stripCount) else null
        runStrips(stripCount, width, workers, isCancelled, { onProgress?.invoke(0.5f + 0.5f * it) }) { sIdx, scratch ->
            val top = sIdx * stripH
            val rows = minOf(stripH, height - top)
            hlgStrip(top, rows, scratch.buf, scratch.hlg)
            val n = rows * width
            for (i in 0 until n) {
                scratch.r[i] = scratch.hlg[i * 3]
                scratch.g[i] = scratch.hlg[i * 3 + 1]
                scratch.b[i] = scratch.hlg[i * 3 + 2]
            }
            OppoKernel.applyHdrtRegion(scratch.r, scratch.g, scratch.b, width, height, top, rows, a, b, smallW, smallH, scratch.sdr)
            for (i in 0 until n) {
                val o = i * 3
                val r8 = (scratch.sdr[o] * 255f + 0.5f).toInt().coerceIn(0, 255)
                val g8 = (scratch.sdr[o + 1] * 255f + 0.5f).toInt().coerceIn(0, 255)
                val b8 = (scratch.sdr[o + 2] * 255f + 0.5f).toInt().coerceIn(0, 255)
                pixels[top * width + i] = (0xFF shl 24) or (r8 shl 16) or (g8 shl 8) or b8
            }
            if (gmChunks != null) {
                val gm = ByteArray((rows / 2) * gmW * 3)
                OppoKernel.gainmapStrip(scratch.r, scratch.g, scratch.b, width, 0, rows, scratch.sdr, IDENTITY, gm, gmW)
                gmChunks[sIdx] = gm
            }
        }
        if (gmChunks != null) {
            val out = ByteArrayOutputStream()
            for (c in gmChunks) if (c != null) out.write(c)
            gainSink?.invoke(out.toByteArray(), gmW, height / 2)
        }
        return Bitmap.createBitmap(
            width, height, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.DISPLAY_P3),
        ).apply { setPixels(pixels, 0, width, 0, 0, width, height) }
    }

    private class Scratch(width: Int, stripH: Int) {
        val buf = FloatArray(width * stripH * 3)
        val hlg = FloatArray(width * stripH * 3)
        val sdr = FloatArray(width * stripH * 3)
        val r = FloatArray(width * stripH)
        val g = FloatArray(width * stripH)
        val b = FloatArray(width * stripH)
    }

    private fun runStrips(
        count: Int,
        width: Int,
        workers: Int,
        isCancelled: () -> Boolean,
        progress: (Float) -> Unit,
        body: (Int, Scratch) -> Unit,
    ) {
        if (count == 0) return
        val next = AtomicInteger(0)
        val done = AtomicInteger(0)
        val threads = minOf(workers, count)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val futures: List<Future<*>> = (0 until threads).map {
                pool.submit {
                    var scratch: Scratch? = null
                    while (true) {
                        if (isCancelled()) throw CancellationException("胶片渲染已取消")
                        val s = next.getAndIncrement()
                        if (s >= count) break
                        val sc = scratch ?: Scratch(width, 128).also { scratch = it }
                        body(s, sc)
                        progress(done.incrementAndGet().toFloat() / count)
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

    /**
     * `_area` 的流式版：面积重采样可分离且线性，逐 strip 先横向积分到 [dw]，
     * 再把每行按与输出行区间的重叠长度加进对应输出行。
     */
    private class AreaAccumulator(private val sw: Int, private val sh: Int, private val dw: Int, private val dh: Int) {
        private val lock = Any()
        private val x0 = IntArray(dw)
        private val x1 = IntArray(dw)
        private val p0 = DoubleArray(dw)
        private val p1 = DoubleArray(dw)

        init {
            for (x in 0 until dw) {
                p0[x] = x.toDouble() * sw / dw
                p1[x] = (x + 1).toDouble() * sw / dw
                x0[x] = p0[x].toInt()
                x1[x] = minOf(kotlin.math.ceil(p1[x]).toInt(), sw)
            }
        }

        fun addStrip(hlg: FloatArray, top: Int, rows: Int, out: Array<FloatArray>) {
            val yScale = dh.toDouble() / sh
            val local = Array(3) { DoubleArray(dw * dh) }
            val rowVals = Array(3) { DoubleArray(dw) }
            var jMin = Int.MAX_VALUE
            var jMax = -1
            for (y in 0 until rows) {
                val row = y * sw
                for (x in 0 until dw) {
                    var sr = 0.0; var sg = 0.0; var sb = 0.0
                    for (sx in x0[x] until x1[x]) {
                        val w = minOf(p1[x], sx + 1.0) - maxOf(p0[x], sx.toDouble())
                        if (w <= 0.0) continue
                        val o = (row + sx) * 3
                        sr += w * hlg[o]; sg += w * hlg[o + 1]; sb += w * hlg[o + 2]
                    }
                    val inv = 1.0 / (p1[x] - p0[x])
                    rowVals[0][x] = (sr * inv).toFloat().toDouble()
                    rowVals[1][x] = (sg * inv).toFloat().toDouble()
                    rowVals[2][x] = (sb * inv).toFloat().toDouble()
                }
                // 源行 [yy, yy+1) 落在输出行 j 的区间 [j·sh/dh, (j+1)·sh/dh) 上的重叠
                val yy = (top + y).toDouble()
                val jLo = (yy * yScale).toInt().coerceIn(0, dh - 1)
                val jHi = minOf(kotlin.math.ceil((yy + 1.0) * yScale).toInt(), dh) - 1
                for (j in jLo..jHi) {
                    val q0 = j.toDouble() / yScale
                    val q1 = (j + 1).toDouble() / yScale
                    val w = (minOf(q1, yy + 1.0) - maxOf(q0, yy)) / (q1 - q0)
                    if (w <= 0.0) continue
                    for (c in 0 until 3) {
                        val dst = local[c]
                        val src = rowVals[c]
                        val base = j * dw
                        for (x in 0 until dw) dst[base + x] += w * src[x]
                    }
                    if (j < jMin) jMin = j
                    if (j > jMax) jMax = j
                }
            }
            if (jMax < 0) return
            synchronized(lock) {
                for (c in 0 until 3) {
                    val dst = out[c]
                    val src = local[c]
                    for (i in jMin * dw until (jMax + 1) * dw) dst[i] += src[i].toFloat()
                }
            }
        }
    }

    /**
     * TriggerBIN 的 AEC 统计（`render` 的 lmt=auto 支路）：code 图 `[::8, ::8]` 反解线性，
     * BT.601 亮度的均值、97% 以上的亮部均值、30% 以下的暗部均值。
     */
    private fun lmtWeights(look: OppoLook, cam: ShortArray, width: Int, height: Int, front: Front): FloatArray {
        val sw = (width + 7) / 8
        val sh = (height + 7) / 8
        val ys = FloatArray(sw * sh)
        val buf = FloatArray(sw * 3)
        for (j in 0 until sh) {
            val y = j * 8
            for (i in 0 until sw) {
                val o = (y * width + i * 8) * 3
                buf[i * 3] = (cam[o].toInt() and 0xFFFF) / 65535f
                buf[i * 3 + 1] = (cam[o + 1].toInt() and 0xFFFF) / 65535f
                buf[i * 3 + 2] = (cam[o + 2].toInt() and 0xFFFF) / 65535f
            }
            front.run(buf, sw)
            for (i in 0 until sw) {
                val r = OppoKernel.decodeMain(buf[i * 3], look.builtin)
                val g = OppoKernel.decodeMain(buf[i * 3 + 1], look.builtin)
                val b = OppoKernel.decodeMain(buf[i * 3 + 2], look.builtin)
                ys[j * sw + i] = 0.299f * r + 0.587f * g + 0.114f * b
            }
        }
        var sum = 0.0
        for (v in ys) sum += v
        val avg = (sum / ys.size).toFloat() * 255f * FilmMath.pow(2f, X9U_BASELINE_EV)
        val sorted = ys.copyOf().also { it.sort() }
        val qHi = OppoKernel.percentile(sorted, 97f)
        val qLo = OppoKernel.percentile(sorted, 30f)
        var brightSum = 0.0
        var brightN = 0
        var darkSum = 0.0
        var darkN = 0
        for (v in ys) {
            if (v >= qHi) { brightSum += v; brightN++ }
            if (v <= qLo) { darkSum += v; darkN++ }
        }
        val bright = if (brightN > 0) (brightSum / brightN).toFloat() else qHi
        val dark = if (darkN > 0) (darkSum / darkN).toFloat() else qLo
        val ratio = bright / maxOf(dark, 1e-4f)
        return OppoKernel.triggerLmtWeights(avg, ratio, look.trigX, look.trigY)
    }

    private fun smallSize(w: Int, h: Int): Pair<Int, Int> {
        val f = minOf(w, h).toFloat() / maxOf(w, h)
        if (f <= 0.8f) return if (h > w) 768 to 1024 else 1024 to 768
        val scale = 1024f / maxOf(w, h)
        return maxOf(16, (scale * w).toInt()) to maxOf(16, (scale * h).toInt())
    }

    /** `interpolate_ccm`：lux × cct 二维触发区双线性。 */
    private fun interpolateCcm(ccms: List<OppoLook.Ccm>, lux: Float, cct: Float): FloatArray {
        val luxBins = ccms.map { it.luxLo to it.luxHi }.distinct().sortedBy { it.first }
        val cctBins = ccms.map { it.cctLo to it.cctHi }.distinct().sortedBy { it.first }
        fun regions(x: Float, bins: List<Pair<Float, Float>>): List<Pair<Int, Float>> {
            if (x <= bins.first().second) return listOf(0 to 1f)
            if (x >= bins.last().first) return listOf(bins.size - 1 to 1f)
            for (i in bins.indices) {
                val (lo, hi) = bins[i]
                if (lo <= x && x <= hi) return listOf(i to 1f)
                if (i + 1 < bins.size && hi < x && x < bins[i + 1].first) {
                    val w = (x - hi) / (bins[i + 1].first - hi)
                    return listOf(i to (1f - w), i + 1 to w)
                }
            }
            return listOf(bins.size - 1 to 1f)
        }
        val wl = regions(lux, luxBins)
        val wc = regions(cct, cctBins)
        val out = FloatArray(9)
        for ((il, fl) in wl) {
            for ((ic, fc) in wc) {
                val key = ccms.firstOrNull {
                    it.luxLo == luxBins[il].first && it.luxHi == luxBins[il].second &&
                        it.cctLo == cctBins[ic].first && it.cctHi == cctBins[ic].second
                } ?: continue
                for (k in 0 until 9) out[k] += fl * fc * key.matrix[k]
            }
        }
        return out
    }

    private val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
}
