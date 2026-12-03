package com.galleryai.film

import android.content.SharedPreferences
import java.util.concurrent.CancellationException

/**
 * 末段色度降噪：(2r+1)² 盒式平滑（R-Y）与（B-Y），亮度 Y 不动，再逆变换回 RGB。
 *
 * ## 为什么放在最后
 * 实测（小米 14 Ultra + 现有 DCP 链路）：成片的白管、石材表面有 1px 彩色麻点；同一张图
 * 只用 AHD 去马赛克的参考渲染，色度高频只有它的 1/5。说明噪点不是 raw 的色度细节被放大，
 * 而是**亮度微变化经 HueSatMap 映射后变成了色度**——所以解码侧平滑色度无效（实测只差 2%），
 * 只能在渲染完成、像素定稿后处理。
 *
 * ## 档位
 * 档位即半径：0=关，1=3x3（默认，只压 1px 麻点），2=5x5，3=7x7（高 ISO/大面积细密结构，
 * 彩色边界会明显变软）。
 *
 * 亮度通道完全不动，锐度不受影响；平坦区色度实测 0 变化。
 */
internal object FilmChromaDenoise {

    const val RADIUS_WEAK = 1
    const val RADIUS_STRONG = 2

    /** 档位 = 半径：0=关，1=3x3，2=5x5，3=7x7。 */
    const val MAX_LEVEL = 3

    const val PREF_KEY = "chroma_denoise"

    /** 读偏好：0=关，1=3x3，2=5x5。缺省 [RADIUS_WEAK]。 */
    fun readLevel(prefs: SharedPreferences): Int =
        prefs.getInt(PREF_KEY, RADIUS_WEAK).coerceIn(0, MAX_LEVEL)

    /**
     * @param pixels ARGB 像素数组，就地修改
     * @param radius 0 表示不处理；1 = 3x3；2 = 5x5
     */
    fun apply(pixels: IntArray, width: Int, height: Int, radius: Int, cancelled: () -> Boolean) {
        if (radius < 1 || width < 3 || height < 3) return
        val r = radius
        val slots = 2 * r + 1
        val w = width
        // 每行缓存"水平 (2r+1) 邻域平均后的 (R-Y)/(B-Y)"
        val hCr = Array(slots) { FloatArray(w) }
        val hCb = Array(slots) { FloatArray(w) }
        val yRow = FloatArray(w)
        var loadedTo = -1

        fun loadRow(y: Int) {
            val slot = y % slots
            val base = y * w
            for (x in 0 until w) {
                val p = pixels[base + x]
                val cr = (p shr 16) and 0xFF
                val cg = (p shr 8) and 0xFF
                val cb = p and 0xFF
                yRow[x] = 0.30f * cr + 0.59f * cg + 0.11f * cb
            }
            val dstCr = hCr[slot]
            val dstCb = hCb[slot]
            for (x in 0 until w) {
                val x0 = if (x > r) x - r else 0
                val x1 = if (x + r < w) x + r else w - 1
                var s1 = 0f
                var s2 = 0f
                for (xx in x0..x1) {
                    val p = pixels[base + xx]
                    s1 += ((p shr 16) and 0xFF) - yRow[xx]
                    s2 += (p and 0xFF) - yRow[xx]
                }
                val n = (x1 - x0 + 1).toFloat()
                dstCr[x] = s1 / n
                dstCb[x] = s2 / n
            }
        }

        fun ensure(y: Int) {
            val target = if (y < height) y else height - 1
            while (loadedTo < target) {
                loadedTo++
                loadRow(loadedTo)
            }
        }

        ensure(r)
        val accCr = FloatArray(w)
        val accCb = FloatArray(w)
        for (y in 0 until height) {
            if ((y and 0x3F) == 0 && cancelled()) throw CancellationException("胶片渲染已取消")
            ensure(y + r)
            java.util.Arrays.fill(accCr, 0f)
            java.util.Arrays.fill(accCb, 0f)
            var cnt = 0
            val y0 = if (y > r) y - r else 0
            val y1 = if (y + r < height) y + r else height - 1
            for (yy in y0..y1) {
                val cr = hCr[yy % slots]
                val cb = hCb[yy % slots]
                for (x in 0 until w) {
                    accCr[x] += cr[x]
                    accCb[x] += cb[x]
                }
                cnt++
            }
            val inv = 1f / cnt
            val base = y * w
            for (x in 0 until w) {
                val p = pixels[base + x]
                val r0 = (p shr 16) and 0xFF
                val g0 = (p shr 8) and 0xFF
                val b0 = p and 0xFF
                val yv = 0.30f * r0 + 0.59f * g0 + 0.11f * b0
                var rv = yv + accCr[x] * inv
                var bv = yv + accCb[x] * inv
                var gv = (yv - 0.30f * rv - 0.11f * bv) / 0.59f
                rv = if (rv < 0f) 0f else if (rv > 255f) 255f else rv
                gv = if (gv < 0f) 0f else if (gv > 255f) 255f else gv
                bv = if (bv < 0f) 0f else if (bv > 255f) 255f else bv
                pixels[base + x] = (p and -0x1000000) or
                    ((rv.toInt() shl 16) or (gv.toInt() shl 8) or bv.toInt())
            }
        }
    }
}
