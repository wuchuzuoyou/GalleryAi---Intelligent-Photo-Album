package com.galleryai.composition.engine.lut

/**
 * .cube(3D 格网文本)解析器——用户导入 LUT 的入口格式。
 *
 * 解析后统一三线性重采样到 33³(与内置库同规格;采样复用 [Lut3D.sample],
 * 与运行时逐像素口径完全一致)。
 *
 * 口径:
 *  - `#` 开头为注释;TITLE/DOMAIN_MIN/DOMAIN_MAX 记录但不生效(值域超出 0..1 直接拒绝);
 *  - LUT_1D_SIZE 出现 = 1D LUT,不支持,拒绝;
 *  - 数据行 r 变化最快,与内置拼图布局 (b*size+g)*size+r 对齐;
 *  - 非法行(浮点解析失败/数量不符)→ IllegalArgumentException,上层标 failed。
 */
object CubeParser {

    const val TARGET_SIZE = 33
    private const val MAX_SOURCE_SIZE = 129   // 防御:超大格网(65³+)也能重采样,但 >129 视为异常

    data class Parsed(val lut: Lut3D, val sourceSize: Int, val title: String)

    fun parse(text: String): Parsed {
        var size = -1
        var title = ""
        var dMin = 0f
        var dMax = 1f
        val values = ArrayList<Float>(1024 * 3)
        var dataStarted = false

        text.lineSequence().forEachIndexed { _, raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            if (!dataStarted) {
                when {
                    line.startsWith("TITLE", ignoreCase = true) ->
                        title = line.substringAfter('"').substringBefore('"').trim()
                    line.startsWith("LUT_1D_SIZE", ignoreCase = true) ->
                        throw IllegalArgumentException("不支持 1D LUT")
                    line.startsWith("LUT_3D_SIZE", ignoreCase = true) ->
                        size = line.substringAfter("SIZE").trim().toIntOrNull()
                            ?: throw IllegalArgumentException("LUT_3D_SIZE 无法解析")
                    line.startsWith("DOMAIN_MIN", ignoreCase = true) ->
                        dMin = firstFloat(line) ?: dMin
                    line.startsWith("DOMAIN_MAX", ignoreCase = true) ->
                        dMax = firstFloat(line) ?: dMax
                }
            }
            // 数据行:三个浮点(有些 LUT 带第四列 alpha,忽略)
            val head = line.firstOrNull()
            if (head != '#' && (head?.isDigit() == true || head == '.' || head == '-')) {
                dataStarted = true
                if (size <= 0) throw IllegalArgumentException("数据行先于 LUT_3D_SIZE")
                val parts = line.split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
                if (parts.size < 3) throw IllegalArgumentException("数据行列数不足：$line")
                val r = parts[0].toFloatOrNull() ?: throw IllegalArgumentException("非法数据行：$line")
                val g = parts[1].toFloatOrNull() ?: throw IllegalArgumentException("非法数据行：$line")
                val b = parts[2].toFloatOrNull() ?: throw IllegalArgumentException("非法数据行：$line")
                values.add(r); values.add(g); values.add(b)
            }
        }

        if (size <= 1) throw IllegalArgumentException("缺少 LUT_3D_SIZE")
        if (size > MAX_SOURCE_SIZE) throw IllegalArgumentException("格网维度 $size 过大")
        val expected = size * size * size * 3
        if (values.size != expected) {
            throw IllegalArgumentException("数据点数量 ${values.size / 3} ≠ ${size}³")
        }
        if (dMin < -0.001f || dMax > 1.001f || dMin >= dMax) {
            throw IllegalArgumentException("值域 [$dMin,$dMax] 超出 0..1，疑似对数域或特殊域 LUT")
        }

        // 源 LUT(任意 n):数据布局与拼图一致,r 最快
        val src = Lut3D(size, values.toFloatArray())
        if (size == TARGET_SIZE) return Parsed(src, size, title)

        // 三线性重采样到 33³(逐格点 sample,与运行时逐像素口径一致)
        val out = FloatArray(TARGET_SIZE * TARGET_SIZE * TARGET_SIZE * 3)
        val src3 = FloatArray(3)
        val dst3 = FloatArray(3)
        var i = 0
        for (b in 0 until TARGET_SIZE) {
            for (g in 0 until TARGET_SIZE) {
                for (r in 0 until TARGET_SIZE) {
                    src3[0] = r / (TARGET_SIZE - 1f)
                    src3[1] = g / (TARGET_SIZE - 1f)
                    src3[2] = b / (TARGET_SIZE - 1f)
                    src.sample(src3, dst3)
                    out[i] = dst3[0]; out[i + 1] = dst3[1]; out[i + 2] = dst3[2]
                    i += 3
                }
            }
        }
        return Parsed(Lut3D(TARGET_SIZE, out), size, title)
    }

    private fun firstFloat(line: String): Float? =
        line.split(Regex("[\\s]+")).lastOrNull()?.toFloatOrNull()
}
