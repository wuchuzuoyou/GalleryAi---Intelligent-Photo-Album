package com.galleryai.hncs

import android.graphics.Bitmap
import android.graphics.Gainmap
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * Ultra HDR (JPEG_R) Gainmap 保真辅助(2026-11-07,vc173)。
 *
 * 背景:HNCS 主路径对 RASTER 照片做了「黑底 Canvas 不透明化合成」,生成了全新的
 * Bitmap 对象 → Android 14+ 挂在源 Bitmap 上的 Gainmap 在进入管线前就丢了,
 * 导出的成片退化为普通 SDR JPEG。
 *
 * 平台事实(据 AOSP hwui/Bitmap.cpp + 官方「编辑 Ultra HDR 图片」文档):
 *  - `Bitmap.compress(Jpeg)` 在 `hasGainmap()` 为真时走
 *    `SkJpegGainmapEncoder::EncodeHDRGM` → 写出标准 JPEG_R(MPF + GContainer XMP);
 *  - createBitmap / createScaledBitmap / 带 Matrix 的 createBitmap 会**自动**对
 *    Gainmap 做旋转、裁剪、缩放 —— 所以 EXIF 转正那一步不需要我们手工再转一次
 *    (手工转会转两遍,是这类移植最常见的错);
 *  - 只有「新建空 Bitmap + Canvas 绘制」会丢掉 Gainmap,需人工回挂。
 *
 * 因此本类只做三件事:取内容、保证可变(供 native 原地改写)、回挂。
 */
object HncsGainmapHelper {

    /** API 34 起才有 Gainmap。降级返回 null,调用方无需到处写版本判断。 */
    fun gainmapOf(bmp: Bitmap?): Gainmap? {
        if (bmp == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        return try {
            if (bmp.hasGainmap()) bmp.gainmap else null
        } catch (t: Throwable) {
            android.util.Log.w("HncsGainmap", "gainmapOf failed: ${t.message}")
            null
        }
    }

    /**
     * 把 Gainmap 的内容位图换成**可变副本**,供 native 原地改写。
     *
     * 解码出来的 gainmapContents 通常是不可变 ALPHA_8(单通道灰图)或 RGBA_8888
     * (三通道彩图),`AndroidBitmap_lockPixels` 对不可变位图的行为未定义,
     * 必须换可变副本。返回同一个 Gainmap 对象(就地替换 contents),便于链式使用。
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun ensureMutableContents(gm: Gainmap): Gainmap {
        val contents = gm.gainmapContents ?: return gm
        if (contents.isMutable) return gm
        val config = contents.config ?: Bitmap.Config.ALPHA_8
        val copy = try {
            contents.copy(config, true)
        } catch (t: Throwable) {
            android.util.Log.w("HncsGainmap", "copy gainmapContents failed: ${t.message}")
            null
        } ?: return gm
        gm.gainmapContents = copy
        return gm
    }

    /**
     * 输出主图尺寸与源不同时(>8192 长边的极端图会被步进降采样),按同一比例
     * 缩放 Gainmap 内容;等比缩放保证长宽比与主图一致(格式硬要求)。
     * 尺寸一致时直接返回原对象,零开销。
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun fitContents(gm: Gainmap, srcW: Int, srcH: Int, outW: Int, outH: Int): Gainmap {
        if (srcW <= 0 || srcH <= 0 || outW <= 0 || outH <= 0) return gm
        if (srcW == outW && srcH == outH) return gm
        val contents = gm.gainmapContents ?: return gm
        val scale = outW.toFloat() / srcW.toFloat()
        val w = Math.max(1, Math.round(contents.width * scale))
        val h = Math.max(1, Math.round(contents.height * scale))
        if (w == contents.width && h == contents.height) return gm
        val scaled = try {
            Bitmap.createScaledBitmap(contents, w, h, true)
        } catch (t: Throwable) {
            android.util.Log.w("HncsGainmap", "scale gainmapContents failed: ${t.message}")
            null
        } ?: return gm
        val mutable = if (scaled.isMutable) scaled else scaled.copy(scaled.config ?: Bitmap.Config.ALPHA_8, true)
        if (mutable !== scaled) scaled.recycle()
        if (mutable != null) gm.gainmapContents = mutable
        return gm
    }

    /**
     * 把 [src] 的 Gainmap 回挂到新建的 [dst] 上(Canvas 合成路径专用)。
     * 两者几何必须一致:不透明化合成是同尺寸 1:1 绘制,故 Gainmap 无需变换。
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun reattach(src: Bitmap, dst: Bitmap) {
        val gm = gainmapOf(src) ?: return
        try {
            dst.gainmap = gm
        } catch (t: Throwable) {
            android.util.Log.w("HncsGainmap", "reattach failed: ${t.message}")
        }
    }

    /**
     * Gainmap 方向(API 35 起可查)。能量守恒公式 `L_hdr=(L_sdr+ε)·G-ε` 对应
     * SDR_TO_HDR;HDR_TO_SDR 的图方向相反,衰减会算反,必须跳过。
     * API 34 只有 SDR_TO_HDR 一种,直接放行。
     */
    fun isSdrToHdr(gm: Gainmap): Boolean {
        if (Build.VERSION.SDK_INT < 35) return true
        return try {
            gm.gainmapDirection == Gainmap.GAINMAP_DIRECTION_SDR_TO_HDR
        } catch (t: Throwable) {
            true
        }
    }
}
