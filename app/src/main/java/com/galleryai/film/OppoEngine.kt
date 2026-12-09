package com.galleryai.film

import android.content.Context
import android.graphics.Bitmap
import com.galleryai.dcp.DcpLens
import com.galleryai.dcp.DcpParser
import com.galleryai.dcp.DcpProfile
import com.galleryai.hncs.HncsRaw
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.pow

/**
 * OPPO 大师模式（Find X9 Ultra）引擎入口 —— **vc263 占位版**。
 *
 * ## 现在的状态
 * - 已完成：`oppo_master.bin`（8.3MB）解码与结构校验（[OppoLook]），三套风格（x9u / x8u / x7u）在 UI 里可选；
 * - 未完成：颜色管线本身（CCM 二维触发插值 → ProProc builtin gamma → BasicTone（6 槽 LMT + SC + CWCM）
 *   → HDR 变换 / gainmap），以及双 DCP 桥接的落点。
 *
 * ## 硬性依赖（缺了无法出正确颜色）
 * 目标机身的 Adobe Standard 配置：
 * `OPPO Find X9 Ultra wide camera 23mm f1.5 Adobe Standard.dcp`。
 * AnyCam 的 `oppo.py` 里写死这个文件名，它既用于解场景白点（`neutral_of_white`），
 * 也是双 DCP 桥接的目标端；没有它，大师模式 CCM/LMT 没有参考，颜色会整体偏。
 *
 * 放进 `app/src/main/assets/dcp/oppo_x9u_wide.dcp` 后 [hasTargetProfile] 即为 true，
 * 再把渲染分支接上即可（见 [OppoLook] 头注释里的载荷布局）。
 */
object OppoEngine {

    /** 目标机身 DCP 在 assets 里的位置：按镜头分档（Find X9 Ultra 四支）。 */
    const val TARGET_DCP_ASSET = "dcp/oppo_x9u_wide.dcp"

    /** 镜头 → 目标 DCP（23mm 主摄 / 14mm 超广 / 70mm 长焦 / 230mm 超长焦）。 */
    private val TARGET_PROFILES = mapOf(
        DcpLens.WIDE to "dcp/oppo_x9u_wide.dcp",
        DcpLens.ULTRAWIDE to "dcp/oppo_x9u_ultrawide.dcp",
        DcpLens.TELE to "dcp/oppo_x9u_tele.dcp",
        DcpLens.SUPER_TELE to "dcp/oppo_x9u_supertele.dcp",
    )

    /** AnyCam 侧对应的原始文件名，报错时直接告诉用户找哪个文件。 */
    const val TARGET_DCP_NAME = "OPPO Find X9 Ultra wide camera 23mm f1.5 Adobe Standard.dcp"

    @Volatile
    private var cached: OppoLook? = null

    fun load(context: Context): OppoLook =
        cached ?: context.assets.open(OppoLook.ASSET).use { OppoLook.decode(it.readBytes()) }
            .also { cached = it }

    fun profileAsset(lens: DcpLens): String = TARGET_PROFILES[lens] ?: TARGET_DCP_ASSET

    fun hasTargetProfile(context: Context): Boolean =
        TARGET_PROFILES.values.any { runCatching { context.assets.open(it).close() }.isSuccess }

    /** 解码资产并返回一句摘要（同时写入日志，便于真机排查）。 */
    fun probe(context: Context): String {
        val look = load(context)
        val summary = look.summary()
        android.util.Log.i("Film", "OPPO look decoded: $summary")
        return summary
    }

    /** 占位期的统一报错文案。 */
    /** 占位期的统一报错文案（不解码 8.3MB 资产，选到引擎时不额外卡 1s）。 */
    fun notWiredMessage(context: Context): String {
        val profiles = TARGET_PROFILES.values.count { runCatching { context.assets.open(it).close() }.isSuccess }
        return "OPPO 大师引擎：目标配置已内置 $profiles/4 支（23/14/70/230mm）；" +
            "渲染管线（HDR 变换）待接入，暂不能出图"
    }

    /** 单次渲染的最大长边：HDR 变换需要整幅 float 缓冲，2048 以内内存可控（约 3MP×2 份 = 72MB）。 */
    const val MAX_EDGE = 2048

    internal fun exposureScale(
        ev: Float,
        baselineEv: Float,
        profileOffset: Float,
        linearHeadroom: Float = 1f,
    ): Float = linearHeadroom * FilmMath.pow(2f, ev + baselineEv + profileOffset - 2f)

    /**
     * 渲染一帧（SDR 支路，无 GainMap）。
     *
     * 链路：源 DCP → ProPhoto → X9U 相机值（目标 DCP 逆） → CCM/WB → ProProc → LMT(6 槽) →
     * HDRTransform(SDR) → sRGB。
     */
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
        isCancelled: () -> Boolean,
        onProgress: ((Float) -> Unit)?,
        /** 非 null 时顺带产出 Ultra HDR 增益图（半分辨率 RGB，值 = log(ratio)/ln5×255）。 */
        gainSink: ((ByteArray, Int, Int) -> Unit)? = null,
        /** 引导滤波核：0 = 矩形窗（与 AnyCam 逐位一致），1 = 二项式级联高斯。 */
        kernel: Int = OppoKernel.KERNEL_BOX,
        /** 原生线性解码为留出白平衡去马赛克净空而整体除以的倍率，需在此乘回以对齐实际曝光。 */
        linearHeadroom: Float = 1f,
    ): Bitmap {
        val look = load(context)
        val lens = lensOf(source)
        val target = DcpParser.parseAsset(context, profileAsset(lens), "oppo_${lens.name.lowercase()}")
        // 原项目 DualDcpBridge 用"按 CCT 混合的 ForwardMatrix"，不是固定 D65 表
        val calib = DcpCalibration.build(source, camMul, 1f, DcpCalibration.FmPolicy.BLEND_BY_CCT)
        val white = LeicaDcpBridge.cameraWhite(source, camMul)
        val cct = LeicaColorTemperature.nearestKelvin(white)

        val t1 = illuminant(target.illuminant1)
        val t2 = illuminant(target.illuminant2)
        val wTarget = DcpCalibration.weight(cct, t1, t2)
        val fm = DcpCalibration.blend(
            requireNotNull(target.forwardMatrix1) { "X9U DCP 缺 ForwardMatrix1" },
            target.forwardMatrix2 ?: target.forwardMatrix1, wTarget,
        )
        val n = LeicaDcpBridge.neutralOfWhite(
            white,
            requireNotNull(target.colorMatrix1) { "X9U DCP 缺 ColorMatrix1" },
            target.colorMatrix2 ?: target.colorMatrix1, t1, t2,
        )
        // m_from_pp = diag(n) · inv(fm) · ProPhoto→XYZ
        val ppToXyz = FilmMath.inv3(FilmMath.XYZ_TO_PROPHOTO)
        val mFromPp = FilmMath.matMul(diag(n), FilmMath.matMul(FilmMath.inv3(fm), ppToXyz))
        val targetDims = intArrayOf(target.hueSatDims[0], target.hueSatDims[1], 1)
        val targetTable = target.hueSat1?.let { h1 ->
            HueSatMap.mix(h1, target.hueSat2 ?: h1, wTarget)
        }
        val gain = FloatArray(3) { 1f / n[it].coerceAtLeast(1e-6f) }
        val ccm = interpolateCcm(look.ccms, 200f, cct)
        val mPost = FilmMath.matMul(ccm, diag(gain))
        // AnyCam: k = 2^(ev + src_base_ev) · (grey_lin / ACR3_GREY_IN)，grey_lin/ACR3 = 2^-2；
        // 再乘回 HncsRaw.decodeDngLinear16 预留的白平衡/GainMap 线性净空。
        val k = exposureScale(ev, baselineEv, profileOffset, linearHeadroom)

        val n9u = width * height
        val code = FloatArray(n9u * 3)
        val srcDims = calib.hueSatDims
        val srcHsmTable = calib.srcHueSat
        val srcHsmSrgb = calib.hueSatSrgbEncoded
        val camToPp = calib.camToPp
        val targetHsmSrgb = target.hueSatEncoding == 1
        val cap = look.cap
        val workers = minOf(maxOf(Runtime.getRuntime().availableProcessors() - 1, 2), 6)
        run {
            val band = 32768
            val rounds = (n9u + band - 1) / band
            val next = AtomicInteger(0)
            val done = AtomicInteger(0)
            val pool = Executors.newFixedThreadPool(workers)
            try {
                val futures = (0 until workers).map {
                    pool.submit {
                        val hsmSrc = HueSatOp(preserveHighlightHeadroom = false).apply { this.rounds = 16 }
                        val hsmTarget = HueSatOp(preserveHighlightHeadroom = false).apply { this.rounds = 24 }
                        val p = FloatArray(3)
                        val x = FloatArray(3)
                        val lin = FloatArray(3)
                        while (true) {
                            if (isCancelled()) throw CancellationException("胶片渲染已取消")
                            val rIdx = next.getAndIncrement()
                            if (rIdx >= rounds) break
                            val start = rIdx * band
                            val end = minOf(start + band, n9u)
                            for (i in start until end) {
                                val o = i * 3
                                p[0] = (cam[o].toInt() and 0xFFFF) / 65535f
                                p[1] = (cam[o + 1].toInt() and 0xFFFF) / 65535f
                                p[2] = (cam[o + 2].toInt() and 0xFFFF) / 65535f
                                FilmMath.mul(camToPp, p[0], p[1], p[2], p)
                                if (srcHsmTable.isNotEmpty()) hsmSrc.applyInPlace(p, srcHsmTable, srcDims, srcHsmSrgb)
                                if (targetTable != null) hsmTarget.invertInPlaceHs(p, targetTable, targetDims, srgbEncoded = targetHsmSrgb)
                                FilmMath.mul(mFromPp, p[0], p[1], p[2], x)
                                if (x[0] < 0f) x[0] = 0f
                                if (x[1] < 0f) x[1] = 0f
                                if (x[2] < 0f) x[2] = 0f
                                FilmMath.mul(mPost, x[0] * k, x[1] * k, x[2] * k, lin)
                                code[o] = look.builtin[(lin[0].coerceIn(0f, 1f) * 65535f).toInt().coerceIn(0, 65535)].coerceAtMost(cap)
                                code[o + 1] = look.builtin[(lin[1].coerceIn(0f, 1f) * 65535f).toInt().coerceIn(0, 65535)].coerceAtMost(cap)
                                code[o + 2] = look.builtin[(lin[2].coerceIn(0f, 1f) * 65535f).toInt().coerceIn(0, 65535)].coerceAtMost(cap)
                            }
                            onProgress?.invoke(0.35f * done.incrementAndGet() / rounds)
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

        // TriggerBIN：从 code 反解线性亮度做 AEC 统计
        val weights = lmtWeights(look, code, n9u)
        val slots = look.slots(lookAsset)
        val lut = OppoKernel.composeLmt(slots, 6, 64, weights)
        val hlg = FloatArray(n9u * 3)
        run {
            val useNative = FilmNative.available
            val band = 65536
            val rounds = (n9u + band - 1) / band
            val next = AtomicInteger(0)
            val pool = Executors.newFixedThreadPool(workers)
            try {
                val futures = (0 until workers).map {
                    pool.submit {
                        val subCode = if (!useNative) FloatArray(band * 3) else null
                        val subHlg = if (!useNative) FloatArray(band * 3) else null
                        while (true) {
                            if (isCancelled()) throw CancellationException("胶片渲染已取消")
                            val rIdx = next.getAndIncrement()
                            if (rIdx >= rounds) break
                            val start = rIdx * band
                            val count = minOf(band, n9u - start)
                            if (useNative && HncsRaw.oppoTrilinearBand(lut, 64, code, start, count, hlg)) {
                                continue
                            }
                            System.arraycopy(code, start * 3, subCode!!, 0, count * 3)
                            OppoKernel.trilinear(lut, 64, subCode, count, subHlg!!)
                            System.arraycopy(subHlg, 0, hlg, start * 3, count * 3)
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
        onProgress?.invoke(0.55f)

        // HDRTransform：小图求引导系数，再按条带并行作用回全分辨率
        val (smallW, smallH) = smallSize(width, height)
        val plane = FloatArray(n9u)
        val planeG = FloatArray(n9u)
        val planeB = FloatArray(n9u)
        for (i in 0 until n9u) {
            plane[i] = hlg[i * 3]
            planeG[i] = hlg[i * 3 + 1]
            planeB[i] = hlg[i * 3 + 2]
        }
        val (sr, sg, sb) = OppoKernel.areaResize(plane, planeG, planeB, width, height, smallW, smallH)
        val (a, b) = OppoKernel.hdrtCoefficients(sr, sg, sb, smallW, smallH, look.toneCurve, kernel)
        onProgress?.invoke(0.7f)

        val p3ToSrgb = P3_TO_SRGB
        val pixels = IntArray(n9u)
        val stripH = 128
        val stripCount = (height + stripH - 1) / stripH
        val gmW = width / 2
        val gmChunks = if (gainSink != null) arrayOfNulls<ByteArray>(stripCount) else null
        if (gainSink != null) android.util.Log.i("OppoHdr", "gainmap ${gmW}x${height / 2}")
        run {
            val useNative = FilmNative.available
            val next = AtomicInteger(0)
            val done = AtomicInteger(0)
            val pool = Executors.newFixedThreadPool(minOf(workers, maxOf(stripCount, 1)))
            try {
                val futures = (0 until minOf(workers, maxOf(stripCount, 1))).map {
                    pool.submit {
                        val strip = FloatArray(stripH * width * 3)
                        val gmStrip = if (gmChunks != null) ByteArray((stripH / 2) * gmW * 3) else null
                        while (true) {
                            if (isCancelled()) throw CancellationException("胶片渲染已取消")
                            val sIdx = next.getAndIncrement()
                            if (sIdx >= stripCount) break
                            val top = sIdx * stripH
                            val rows = minOf(stripH, height - top)
                            OppoKernel.applyHdrtRegion(plane, planeG, planeB, width, height, top, rows, a, b, smallW, smallH, strip)
                            if (!useNative || !HncsRaw.oppoFinishStripBand(strip, width, rows, p3ToSrgb, pixels, top * width)) {
                                for (y in 0 until rows) {
                                    for (x0 in 0 until width) {
                                        val o = (y * width + x0) * 3
                                        val rr = OppoKernel.srgbEotfHdrt(strip[o])
                                        val gg = OppoKernel.srgbEotfHdrt(strip[o + 1])
                                        val bb = OppoKernel.srgbEotfHdrt(strip[o + 2])
                                        val lr = (p3ToSrgb[0] * rr + p3ToSrgb[1] * gg + p3ToSrgb[2] * bb).coerceIn(0f, 1f)
                                        val lg = (p3ToSrgb[3] * rr + p3ToSrgb[4] * gg + p3ToSrgb[5] * bb).coerceIn(0f, 1f)
                                        val lb = (p3ToSrgb[6] * rr + p3ToSrgb[7] * gg + p3ToSrgb[8] * bb).coerceIn(0f, 1f)
                                        val r8 = (srgbOetf(lr) * 255f + 0.5f).toInt().coerceIn(0, 255)
                                        val g8 = (srgbOetf(lg) * 255f + 0.5f).toInt().coerceIn(0, 255)
                                        val b8 = (srgbOetf(lb) * 255f + 0.5f).toInt().coerceIn(0, 255)
                                        pixels[(top + y) * width + x0] = (0xFF shl 24) or (r8 shl 16) or (g8 shl 8) or b8
                                    }
                                }
                            }
                            if (gmStrip != null && gmChunks != null) {
                                OppoKernel.gainmapStrip(
                                    plane, planeG, planeB, width, top, rows, strip, p3ToSrgb, gmStrip, gmW,
                                )
                                val gmBytesLen = (rows / 2) * gmW * 3
                                gmChunks[sIdx] = gmStrip.copyOf(gmBytesLen)
                            }
                            onProgress?.invoke(0.7f + 0.3f * done.incrementAndGet() / stripCount)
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
        if (gmChunks != null) {
            val out = ByteArrayOutputStream()
            for (c in gmChunks) if (c != null) out.write(c)
            gainSink?.invoke(out.toByteArray(), gmW, height / 2)
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun lmtWeights(look: OppoLook, code: FloatArray, count: Int): FloatArray {
        val step = maxOf(1, count / 20000)
        val ys = ArrayList<Float>(count / step + 1)
        var i = 0
        while (i < count) {
            val o = i * 3
            val r = OppoKernel.decodeMain(code[o], look.builtin)
            val g = OppoKernel.decodeMain(code[o + 1], look.builtin)
            val b = OppoKernel.decodeMain(code[o + 2], look.builtin)
            ys += 0.299f * r + 0.587f * g + 0.114f * b
            i += step
        }
        if (ys.isEmpty()) return FloatArray(6).also { it[0] = 1f }
        val sorted = ys.toFloatArray()
        sorted.sort()
        val avg = ys.average().toFloat() * 255f * 4f // × 2^X9U_BASELINE_EV(2.0)
        val qHi = sorted[(sorted.size * 0.97f).toInt().coerceIn(0, sorted.size - 1)]
        val qLo = sorted[(sorted.size * 0.30f).toInt().coerceIn(0, sorted.size - 1)]
        var brightSum = 0f
        var brightN = 0
        var darkSum = 0f
        var darkN = 0
        for (v in sorted) {
            if (v >= qHi) { brightSum += v; brightN++ }
            if (v <= qLo) { darkSum += v; darkN++ }
        }
        val bright = if (brightN > 0) brightSum / brightN else qHi
        val dark = if (darkN > 0) darkSum / darkN else qLo
        val ratio = bright / maxOf(dark, 1e-4f)
        return OppoKernel.triggerLmtWeights(avg, ratio, look.trigX, look.trigY)
    }

    private fun smallSize(w: Int, h: Int): Pair<Int, Int> {
        val f = minOf(w, h).toFloat() / maxOf(w, h)
        if (f <= 0.8f) return if (h > w) 768 to 1024 else 1024 to 768
        val scale = 1024f / maxOf(w, h)
        return maxOf(16, (scale * h).toInt()) to maxOf(16, (scale * w).toInt())
    }

    private fun diag(v: FloatArray) = floatArrayOf(
        v[0], 0f, 0f,
        0f, v[1], 0f,
        0f, 0f, v[2],
    )

    private fun srgbOetf(v: Float): Float =
        if (v <= 0.0031308f) v * 12.92f
        else 1.055f * v.pow(1f / 2.4f) - 0.055f

    /** 由源 DCP 的镜头或机型名里的焦距推镜头档（23mm→主摄，14→超广，70→长焦，230→超长焦）。 */
    private fun lensOf(source: DcpProfile): DcpLens {
        if (source.lens != DcpLens.UNKNOWN) return source.lens
        val name = source.uniqueCameraModel.ifBlank { source.cameraModel }
        val focal = Regex("(\\d+(?:\\.\\d+)?)mm").find(name)?.groupValues?.get(1)?.toFloatOrNull()
        return when {
            focal == null -> DcpLens.WIDE
            focal < 20f -> DcpLens.ULTRAWIDE
            focal < 45f -> DcpLens.WIDE
            focal < 150f -> DcpLens.TELE
            else -> DcpLens.SUPER_TELE
        }
    }

    private fun illuminant(code: Int): Float = when (code) {
        17 -> 2856f; 18 -> 4874f; 19 -> 6774f; 20 -> 5503f
        21 -> 6504f; 22 -> 7504f; 23 -> 5003f; 24 -> 3200f
        else -> 6504f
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

    private val P3_TO_SRGB = floatArrayOf(
        1.224745f, -0.224904f, 0.000159f,
        -0.042058f, 1.041898f, 0.000160f,
        -0.019642f, -0.078636f, 1.098278f,
    )
}
