package com.galleryai.film

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater

/**
 * OPPO 大师模式 look 资产（AnyCam `assets/oppo/oppo_master.bin`，`OPMMLOOK` v1 / kind 99）。
 *
 * ## 文件结构（与 `anycam/engines/oppo.py: decode_oppo_bin` 逐字段一致，小端）
 * ```
 * magic "OPMMLOOK" | ver=1 | kind=99 | cap(f32) | lux_thr(f32) | n_ccm(u32)
 * n_ccm × { lux_lo, lux_hi, cct_lo, cct_hi, ccm[9] }         // 大师模式 CCM 的 2D 触发区
 * trig_x[2] | trig_y[4]
 * raw_len(u32) | z_len(u32) | zlib(payload)                   // 解压后 raw_len 字节
 * ```
 * payload（全部小端）：
 * ```
 * builtin   65536 × f32     ProProc 内置 gamma（线性 → 编码）
 * tonecurve  1024 × f32     BasicTone 曲线
 * lmt     6×3×64³ × f16     LMT0..5 三通道立方表（X9U 的 6 个 lux/CCT 槽）
 * sc      9×3×16³ × f16     SC 立方表（9 个色调/饱和档）
 * cwcm    9×3×16³ × f16     CWCM 立方表
 * x8u     4×3×64³ × f16     X8 Ultra 的 LMT（4 条 → 摊到 6 槽）
 * x7u       3×64³ × f16     X7 Ultra 的 LMT（单条 → 重复 6 槽）
 * ```
 *
 * 本类只做**解码与结构校验**（vc263 占位版）：把 18MB 的表读进内存、校验长度与形状，
 * 供后续渲染接入；颜色管线（CCM 插值 / ProProc / BasicTone / HDR 变换）尚未移植。
 *
 * 注意：这个文件本身**不含**目标机身的 Adobe Standard 配置。渲染需要一个额外的
 * `OPPO Find X9 Ultra wide camera 23mm f1.5 Adobe Standard.dcp`（见 [OppoEngine]），
 * 否则大师模式的 CCM 无参考、双 DCP 桥接也没有落点。
 */
class OppoLook private constructor(
    val cap: Float,
    val luxThreshold: Float,
    val ccms: List<Ccm>,
    val trigX: FloatArray,
    val trigY: FloatArray,
    /** 65536 级 ProProc 内置 gamma。 */
    val builtin: FloatArray,
    /** 1024 点 BasicTone 曲线。 */
    val toneCurve: FloatArray,
    /** 6 × 3 × 64³，fp16 原始位。 */
    val lmt: ShortArray,
    /** 9 × 3 × 16³，fp16 原始位。 */
    val sc: ShortArray,
    /** 9 × 3 × 16³，fp16 原始位。 */
    val cwcm: ShortArray,
    /** 4 × 3 × 64³，fp16 原始位。 */
    val x8u: ShortArray,
    /** 3 × 64³，fp16 原始位。 */
    val x7u: ShortArray,
) {
    /** lum/CCT 触发区：`[luxLo, luxHi] × [cctLo, cctHi] → 3×3 CCM`。 */
    data class Ccm(
        val luxLo: Float,
        val luxHi: Float,
        val cctLo: Float,
        val cctHi: Float,
        val matrix: FloatArray,
    )

    @Volatile private var slotCache: Map<String, ShortArray>? = null

    /**
     * 三套风格对应的 6 槽 LMT（fp16 原始位）。
     * - x9u：look 自带 6 槽；
     * - x8u：4 条 → 6 槽（每 lux 档 cool / 中间混 / warm，中间权重 0.591，同 AnyCam `_x8u_slots`）；
     * - x7u：单条重复 6 槽。
     */
    fun slots(name: String): ShortArray {
        slotCache?.get(name)?.let { return it }
        val built = when (name) {
            "x8u" -> {
                val vol = 3 * 64 * 64 * 64
                val out = ShortArray(6 * vol)
                for (e in 0 until 2) {
                    val cool = 2 * e
                    val warm = 2 * e + 1
                    System.arraycopy(x8u, cool * vol, out, (3 * e) * vol, vol)
                    System.arraycopy(x8u, warm * vol, out, (3 * e + 2) * vol, vol)
                    for (i in 0 until vol) {
                        val c = java.lang.Float.float16ToFloat(x8u[cool * vol + i])
                        val w = java.lang.Float.float16ToFloat(x8u[warm * vol + i])
                        out[(3 * e + 1) * vol + i] = java.lang.Float.floatToFloat16(c * (1f - 0.591f) + w * 0.591f)
                    }
                }
                out
            }
            "x7u" -> {
                val vol = 3 * 64 * 64 * 64
                ShortArray(6 * vol).also { out ->
                    for (s in 0 until 6) System.arraycopy(x7u, 0, out, s * vol, vol)
                }
            }
            else -> lmt
        }
        val map = HashMap(slotCache ?: emptyMap()).apply { put(name, built) }
        slotCache = map
        return built
    }

    /** UI/日志用的一句话摘要。 */
    fun summary(): String =
        "OPPO 大师 look：CCM ${ccms.size} 区 · cap ${"%.3f".format(cap)} · lux 阈值 ${luxThreshold.toInt()} · " +
            "LMT 6×3×64³ · SC/CWCM 9×3×16³ · X8U 4 条 · X7U 3 条"

    companion object {
        const val ASSET = "film/oppo/oppo_master.bin"

        private const val MAGIC = "OPMMLOOK"
        private const val VERSION = 1
        private const val KIND = 99

        private const val BUILTIN_N = 65536
        private const val TONE_N = 1024
        private const val LMT_N = 6 * 3 * 64 * 64 * 64
        private const val SC_N = 9 * 3 * 16 * 16 * 16
        private const val X8U_N = 4 * 3 * 64 * 64 * 64
        private const val X7U_N = 3 * 64 * 64 * 64

        private val PAYLOAD_BYTES =
            BUILTIN_N * 4 + TONE_N * 4 + (LMT_N + 2 * SC_N + X8U_N + X7U_N) * 2

        fun decode(bytes: ByteArray): OppoLook {
            val head = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(8).also { head.get(it) }
            require(String(magic, Charsets.US_ASCII) == MAGIC) { "OPPO look 魔数不匹配" }
            val ver = head.int
            val kind = head.int
            require(ver == VERSION && kind == KIND) { "OPPO look 版本不支持 $ver/$kind" }
            val cap = head.float
            val luxThreshold = head.float
            val nCcm = head.int
            require(nCcm in 1..64) { "OPPO look CCM 数量异常 $nCcm" }
            val ccms = ArrayList<Ccm>(nCcm)
            repeat(nCcm) {
                val luxLo = head.float
                val luxHi = head.float
                val cctLo = head.float
                val cctHi = head.float
                val m = FloatArray(9)
                head.asFloatBuffer().get(m)
                head.position(head.position() + 36)
                ccms += Ccm(luxLo, luxHi, cctLo, cctHi, m)
            }
            val trigX = FloatArray(2).also { head.asFloatBuffer().get(it); head.position(head.position() + 8) }
            val trigY = FloatArray(4).also { head.asFloatBuffer().get(it); head.position(head.position() + 16) }
            val rawLen = head.int
            val zLen = head.int
            require(rawLen == PAYLOAD_BYTES) { "OPPO look 载荷长度不符 raw=$rawLen 期望=$PAYLOAD_BYTES" }
            val offset = head.position()
            require(offset + zLen == bytes.size) { "OPPO look 压缩段长度不符 file=${bytes.size} off=$offset z=$zLen" }

            val raw = ByteArray(rawLen)
            val inflater = Inflater()
            try {
                inflater.setInput(bytes, offset, zLen)
                var written = 0
                while (written < rawLen && !inflater.finished()) {
                    val n = inflater.inflate(raw, written, rawLen - written)
                    if (n == 0) {
                        if (inflater.needsInput() || inflater.needsDictionary()) break
                    }
                    written += n
                }
                require(written == rawLen) { "OPPO look 解压不完整 $written/$rawLen" }
            } finally {
                inflater.end()
            }

            val body = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            val builtin = FloatArray(BUILTIN_N)
            body.asFloatBuffer().get(builtin)
            body.position(body.position() + BUILTIN_N * 4)
            val toneCurve = FloatArray(TONE_N)
            body.asFloatBuffer().get(toneCurve)
            body.position(body.position() + TONE_N * 4)
            val lmt = readShorts(body, LMT_N)
            val sc = readShorts(body, SC_N)
            val cwcm = readShorts(body, SC_N)
            val x8u = readShorts(body, X8U_N)
            val x7u = readShorts(body, X7U_N)
            require(!body.hasRemaining()) { "OPPO look 载荷有尾余 ${body.remaining()}" }

            return OppoLook(cap, luxThreshold, ccms, trigX, trigY, builtin, toneCurve, lmt, sc, cwcm, x8u, x7u)
        }

        private fun readShorts(buf: ByteBuffer, count: Int): ShortArray =
            ShortArray(count).also {
                buf.asShortBuffer().get(it)
                buf.position(buf.position() + count * 2)
            }
    }
}
