package com.galleryai.ui.photos

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.Window

/**
 * 小米相册式"超动态显示"(HDR/XDR,技术线 3)核心:
 *
 * - 识别 Ultra HDR(gainmap)照片:API 34+ 的 BitmapFactory 解码 Ultra HDR JPEG 时
 *   会自动把增益图挂到 Bitmap 上,hasGainmap() 即为真(与解码降采样无关);
 * - 查看时把整个窗口切进系统 HDR 色彩模式(window.colorMode = COLOR_MODE_HDR,
 *   即小米 HdrManager.openHdrColorMode() 里 setColorMode(2) 的公开 API 等价物),
 *   照片高光才能真正"亮起来";
 * - 滑动亮度平滑过渡与周围 UI 动态调暗(HdrDimmerManager 式沉浸)由调用方
 *   以 Pager 偏移比例驱动。
 */
object HdrXdr {

    fun hasGainmap(drawable: Drawable?): Boolean =
        (drawable as? BitmapDrawable)?.bitmap?.hasGainmap() == true

    /** 切换窗口 HDR 色彩模式;目标值未变化时不重复设置,避免无谓的 surface 重建 */
    fun setHdrMode(window: Window?, enabled: Boolean) {
        window ?: return
        val target =
            if (enabled) ActivityInfo.COLOR_MODE_HDR else ActivityInfo.COLOR_MODE_DEFAULT
        if (window.colorMode != target) window.colorMode = target
    }

    /** Compose 树里向上找宿主 Activity 的 window */
    fun findWindow(context: Context): Window? {
        var ctx = context
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx.window
            ctx = ctx.baseContext
        }
        return null
    }
}
