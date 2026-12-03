package com.galleryai.film

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File

/**
 * 富士 X100VI 胶片模拟资产（`x100vi_*.bin`，容器 `MCOLLOOK` v1 / kind 13）。
 *
 * 字段顺序与 `anythingfuji/looks.py:decode_look_bin` 严格一致，末尾有"读满即校验"，
 * 任何偏移写错都会在解析阶段抛异常而不会静默错位（这类二进制资产最怕的就是差 4 字节）。
 *
 * 每一套 look 含：
 *  - `tone` 40 点贝塞尔（3 段/节点）——由 DR100/200 + Highlight + Shadow 解析出一张 40 点表；
 *  - `curves` 3×31——逐通道编码曲线；
 *  - `matrix` / `color` / `luma`——胶片矩阵与彩度混合矩阵；
 *  - `cube` 17³×3——主 3D LUT；
 *  - `shadows` 2×7×40——DR100/DR200 两组 × 5 档 Shadow × 40 点（供 tone 解析插值）；
 *  - `gmod` 14——明度相关的对比保护；
 *  - `huegain` 36×5 与 `hueres` 3×36×6×8——色相增益与高饱和残差；
 *  - `hsm` 两组 90×30×3——本机型自己的 HueSatMap，双 DCP 消元里的"逆向"那一半。
 */
class X100Look(
    val name: String,
    val scale: Float,
    val tone: FloatArray,
    val curves: FloatArray,
    val edges: FloatArray,
    val matrix: FloatArray,
    val color: FloatArray,
    val luma: FloatArray,
    val cube: FloatArray,
    val shadows: FloatArray,
    val gmod: FloatArray?,
    val hueGain: FloatArray?,
    val hueRes: FloatArray?,
    val hsmH: Int,
    val hsmS: Int,
    val hsmT1: Float,
    val hsmT2: Float,
    val hsmTable1: FloatArray,
    val hsmTable2: FloatArray,
    val modeD: Boolean,
) {
    /** 双光源权重（0 = 表1/StdA，1 = 表2/D65）。 */
    fun cctWeight(cct: Float): Float = HueSatMap.weight(cct, hsmT1, hsmT2)

    /** 按 CCT 混合后的"目标相机" HueSatMap（双 DCP 里的逆向表）。 */
    fun mixedHueSat(cct: Float): FloatArray =
        HueSatMap.mix(hsmTable1, hsmTable2, cctWeight(cct))

    companion object {
        private const val MAGIC = "MCOLLOOK"
        private const val KIND = 13
        private const val CUBE_N = 17
        private const val HUE_GAIN_HUES = 36
        private const val HUE_GAIN_YS = 5
        private const val HUE_RES_CK = 8
        private const val HUE_RES_YK = 6

        /** 20 套 X100VI 胶片模拟（与 assets/film 下的 bin 一一对应）。 */
        val NAMES = listOf(
            "provia", "velvia", "astia", "classic_chrome", "reala_ace",
            "pro_neg_hi", "pro_neg_std", "classic_neg", "nostalgic_neg",
            "eterna", "bleach_bypass",
            "acros", "acros_ye", "acros_r", "acros_g",
            "monochrome", "monochrome_ye", "monochrome_r", "monochrome_g",
            "sepia",
        )

        fun load(file: File): X100Look = decode(file.readBytes(), file.nameWithoutExtension)

        fun decode(bytes: ByteArray, name: String): X100Look {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(8)
            buf.get(magic)
            require(String(magic, Charsets.US_ASCII) == MAGIC) {
                "不是 MCOLLOOK 资产：$name"
            }
            val version = buf.int
            val kind = buf.int
            require(kind == KIND) { "只支持 kind=$KIND，实际 kind=$kind（$name, v$version）" }

            val scale = buf.float
            val tone = readFloats(buf, 40)
            val curves = readFloats(buf, 3 * 31)
            val edges = readFloats(buf, 11)
            val matrix = readFloats(buf, 9)
            val color = readFloats(buf, 9)
            val luma = readFloats(buf, 3)
            val cube = readFloats(buf, CUBE_N * CUBE_N * CUBE_N * 3)
            val shadows = readFloats(buf, 2 * 7 * 40)
            val gm = readFloats(buf, 14)
            val hgLen = 1 + HUE_GAIN_HUES * HUE_GAIN_YS + 3 * HUE_GAIN_HUES * HUE_RES_YK * HUE_RES_CK
            val hgAll = readFloats(buf, hgLen)

            val hd = buf.int
            val sd = buf.int
            val t1 = buf.float
            val t2 = buf.float
            val n = hd * sd * 3
            val tb1 = readFloats(buf, n)
            val tb2 = readFloats(buf, n)
            require(!buf.hasRemaining()) {
                "尾部残留 ${buf.remaining()} 字节（$name），资产损坏或字段顺序变了"
            }

            val gmodIdentity = gm.take(9).all { it == 0f } && gm.drop(9).all { it == 256f }
            val hasHg = hgAll[0] != 0f

            return X100Look(
                name = name,
                scale = scale,
                tone = tone,
                curves = curves,
                edges = edges,
                matrix = matrix,
                color = color,
                luma = luma,
                cube = cube,
                shadows = shadows,
                gmod = if (gmodIdentity) null else gm,
                hueGain = if (hasHg) hgAll.copyOfRange(1, 1 + HUE_GAIN_HUES * HUE_GAIN_YS) else null,
                hueRes = if (hasHg) hgAll.copyOfRange(
                    1 + HUE_GAIN_HUES * HUE_GAIN_YS, hgLen
                ) else null,
                hsmH = hd,
                hsmS = sd,
                hsmT1 = t1,
                hsmT2 = t2,
                hsmTable1 = tb1,
                hsmTable2 = tb2,
                modeD = name == "x100vi_reala_ace",
            )
        }

        private fun readFloats(buf: ByteBuffer, count: Int): FloatArray {
            val a = FloatArray(count)
            buf.asFloatBuffer().get(a)
            // asFloatBuffer 不复位位置，必须手动前移
            buf.position(buf.position() + count * 4)
            return a
        }
    }
}
