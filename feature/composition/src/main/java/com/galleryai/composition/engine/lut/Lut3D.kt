package com.galleryai.composition.engine.lut

/**
 * 一个 3D LUT（通常 33³）的纯数据表示与三线性采样。
 *
 * 三条不可动摇的口径（与 tools/lut/cube_io.py 逐字等价，由 Kotlin 单测对拍）：
 *  1. **坐标与输出都是非线性 sRGB 编码值 0..1**。不做任何色彩空间转换——
 *     调用方必须在采样前把像素归一到 sRGB（见 LutApply 的文档）。
 *  2. 采样 = 三线性（8 角点加权），不是最近邻。
 *  3. 内存序为 `[b][g][r]`，即 `index = ((b*n + g)*n + r) * 3`，
 *     与 .cube 的数据行序（红最快）以及 2D 拼图的布局一致。
 *
 * 采样不分配内存：结果写进调用方给的 out 数组。这是硬要求——构图链路上
 * 已证明瓶颈是每候选数 MB 分配的 GC/带宽，而不是算术。
 */
class Lut3D(
    val size: Int,
    val data: FloatArray,
) {
    init {
        require(size > 1) { "LUT size 必须 > 1，实际 $size" }
        require(data.size == size * size * size * 3) {
            "数据长度 ${data.size} 与 size³×3 = ${size * size * size * 3} 不符"
        }
    }

    /** 三线性采样。rgb 与 out 都是长度 3 的数组，取值 0..1。 */
    fun sample(rgb: FloatArray, out: FloatArray) {
        val n1 = size - 1
        val tr = (rgb[0].coerceIn(0f, 1f)) * n1
        val tg = (rgb[1].coerceIn(0f, 1f)) * n1
        val tb = (rgb[2].coerceIn(0f, 1f)) * n1

        val r0 = tr.toInt(); val g0 = tg.toInt(); val b0 = tb.toInt()
        val r1 = if (r0 < n1) r0 + 1 else n1
        val g1 = if (g0 < n1) g0 + 1 else n1
        val b1 = if (b0 < n1) b0 + 1 else n1
        val fr = tr - r0; val fg = tg - g0; val fb = tb - b0

        val i000 = index(r0, g0, b0); val i001 = index(r1, g0, b0)
        val i010 = index(r0, g1, b0); val i011 = index(r1, g1, b0)
        val i100 = index(r0, g0, b1); val i101 = index(r1, g0, b1)
        val i110 = index(r0, g1, b1); val i111 = index(r1, g1, b1)

        for (c in 0..2) {
            val c000 = data[i000 + c]; val c001 = data[i001 + c]
            val c010 = data[i010 + c]; val c011 = data[i011 + c]
            val c100 = data[i100 + c]; val c101 = data[i101 + c]
            val c110 = data[i110 + c]; val c111 = data[i111 + c]

            val c00 = c000 + (c001 - c000) * fr
            val c01 = c010 + (c011 - c010) * fr
            val c10 = c100 + (c101 - c100) * fr
            val c11 = c110 + (c111 - c110) * fr
            val c0 = c00 + (c01 - c00) * fg
            val c1 = c10 + (c11 - c10) * fg
            val v = c0 + (c1 - c0) * fb
            out[c] = if (v < 0f) 0f else if (v > 1f) 1f else v
        }
    }

    /** 单通道格式的便捷重载（避免调用方为了传参再造数组）。 */
    fun sample(r: Float, g: Float, b: Float, out: FloatArray) {
        val n1 = size - 1
        val tr = r.coerceIn(0f, 1f) * n1
        val tg = g.coerceIn(0f, 1f) * n1
        val tb = b.coerceIn(0f, 1f) * n1
        val r0 = tr.toInt(); val g0 = tg.toInt(); val b0 = tb.toInt()
        val r1 = if (r0 < n1) r0 + 1 else n1
        val g1 = if (g0 < n1) g0 + 1 else n1
        val b1 = if (b0 < n1) b0 + 1 else n1
        val fr = tr - r0; val fg = tg - g0; val fb = tb - b0

        val i000 = index(r0, g0, b0); val i001 = index(r1, g0, b0)
        val i010 = index(r0, g1, b0); val i011 = index(r1, g1, b0)
        val i100 = index(r0, g0, b1); val i101 = index(r1, g0, b1)
        val i110 = index(r0, g1, b1); val i111 = index(r1, g1, b1)

        for (c in 0..2) {
            val c00 = data[i000 + c] + (data[i001 + c] - data[i000 + c]) * fr
            val c01 = data[i010 + c] + (data[i011 + c] - data[i010 + c]) * fr
            val c10 = data[i100 + c] + (data[i101 + c] - data[i100 + c]) * fr
            val c11 = data[i110 + c] + (data[i111 + c] - data[i110 + c]) * fr
            val c0 = c00 + (c01 - c00) * fg
            val c1 = c10 + (c11 - c10) * fg
            val v = c0 + (c1 - c0) * fb
            out[c] = if (v < 0f) 0f else if (v > 1f) 1f else v
        }
    }

    private fun index(r: Int, g: Int, b: Int): Int = ((b * size + g) * size + r) * 3

    companion object {
        /** 2D 拼图的宽度 = size²，高度 = size（行 = b，列 = g*size + r）。 */
        fun tileWidth(size: Int): Int = size * size
        fun tileHeight(size: Int): Int = size

        /**
         * 把 2D 拼图的 RGBA 像素还原成 Lut3D。
         * [argb] 为 ARGB_8888 的 int 数组，长度必须是 size*size*size。
         * 8bit 量化误差实测 ΔE00 p95 ≈ 0.2，占 1.5 预算的约 13%，可接受。
         */
        fun fromTile(size: Int, argb: IntArray): Lut3D {
            require(argb.size == size * size * size) {
                "拼图像素数 ${argb.size} 与 size³ = ${size * size * size} 不符"
            }
            val data = FloatArray(size * size * size * 3)
            for (i in argb.indices) {
                val p = argb[i]
                data[i * 3] = ((p shr 16) and 0xFF) / 255f
                data[i * 3 + 1] = ((p shr 8) and 0xFF) / 255f
                data[i * 3 + 2] = (p and 0xFF) / 255f
            }
            return Lut3D(size, data)
        }

        /**
         * 解析 Adobe CUBE 文本。宽容处理 BOM / CRLF / 注释 / 未知指令。
         * 只支持 LUT_3D_SIZE；1D LUT 与数据行数不符时返回 null 由调用方降级。
         */
        fun parseCube(text: String): Lut3D? {
            var size = 0
            val values = ArrayList<Float>(36_000 * 3)
            for (raw in text.lineSequence()) {
                val s = raw.trim()
                if (s.isEmpty() || s.startsWith("#")) continue
                val upper = s.uppercase()
                when {
                    upper.startsWith("TITLE") -> Unit
                    upper.startsWith("LUT_3D_SIZE") -> size = s.split(Regex("\\s+"))
                        .getOrNull(1)?.toIntOrNull() ?: return null
                    upper.startsWith("LUT_1D_SIZE") -> return null
                    upper.startsWith("DOMAIN_MIN") || upper.startsWith("DOMAIN_MAX") -> Unit
                    else -> {
                        val parts = s.split(Regex("\\s+"))
                        if (parts.size < 3) continue
                        val r = parts[0].toFloatOrNull() ?: continue
                        val g = parts[1].toFloatOrNull() ?: continue
                        val b = parts[2].toFloatOrNull() ?: continue
                        values.add(r); values.add(g); values.add(b)
                    }
                }
            }
            if (size <= 1) return null
            if (values.size != size * size * size * 3) return null
            return Lut3D(size, values.toFloatArray())
        }

        /** 造一个恒等 LUT：单测的基准（套上去必须逐像素不变）。 */
        fun identity(size: Int): Lut3D {
            val n1 = (size - 1).toFloat()
            val data = FloatArray(size * size * size * 3)
            var i = 0
            for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
                data[i++] = r / n1; data[i++] = g / n1; data[i++] = b / n1
            }
            return Lut3D(size, data)
        }
    }
}
