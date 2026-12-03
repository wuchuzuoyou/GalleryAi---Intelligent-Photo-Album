package com.galleryai.hncs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.File

/**
 * HNCS 源格式判定与统一解码(2026-10-31 格式拓展,v4.4.x)。
 *
 * 从零复盘的结论(此前所有"仅支持 DNG"的说法均系 Java 层门控造成,与解码能力无关):
 * - **native 层无格式门控**:`hncsraw.cpp` 的 `open_file → unpack → dcraw_process`
 *   对 LibRaw 所支持的格式一视同仁;CMake 以全量 src 目录 cpp 文件 + libjpeg-turbo + zlib
 *   编译 LibRaw 0.22.1,CR2/CR3/NEF/ARW/RAF/ORF/RW2 等家族原生可解。
 * - **管线层无格式前提**:[HncsPipeline] 契约是 8bit sRGB BGR Mat,与"是否 RAW"无关——
 *   libraw 输出与 BitmapFactory 解码输出同域(sRGB 8bit),管线语义直接通用。
 * 因此本文件把"格式"收敛为一层:RAW 家族走 libraw,常规照片(JPEG/HEIF/PNG/WebP)
 * 走 BitmapFactory(带 EXIF 转正 + 不透明化),下游零改动。
 *
 * RAW 家族清单 = LibRaw 常见可解格式的保守子集(按扩展名;LibRaw 按内容嗅探,
 * 扩展名只做入口路由,解不开会在解码层报错而非误判)。
 */
object HncsSource {

    /** 源类型:RAW(走 libraw) / RASTER(常规位图,走 BitmapFactory)。 */
    enum class Kind { RAW, RASTER }

    /** RAW 家族扩展名(小写,不含点)。LibRaw 0.22 全解码器编译,按内容嗅探。 */
    val RAW_EXTS: Set<String> = setOf(
        "dng", "cr2", "cr3", "crw", "nef", "nrw", "arw", "srf", "srw",
        "raf", "orf", "rw2", "raw", "pef", "ptx", "rwl", "erf",
        "3fr", "fff", "gpr", "iiq", "kdc", "dcr", "mrw", "x3f",
    )

    /** 常规照片扩展名:走 BitmapFactory + EXIF 转正。 */
    val RASTER_EXTS: Set<String> = setOf("jpg", "jpeg", "heic", "heif", "png", "webp", "bmp")

    fun extOf(displayName: String): String =
        displayName.substringAfterLast('.', "").lowercase()

    /** 源类型判定;不支持返回 null。 */
    fun kindOf(displayName: String): Kind? = when (extOf(displayName)) {
        in RAW_EXTS -> Kind.RAW
        in RASTER_EXTS -> Kind.RASTER
        else -> null
    }

    /** 查看器入口门控:RAW 家族 ∪ 常规照片。 */
    fun isSupported(displayName: String): Boolean = kindOf(displayName) != null

    /**
     * 统一预览解码(长边 [longEdge],native/采样双路径):
     * RAW → 复制到缓存文件(libraw open_file 需要真实路径,文件名唯一+finally 删除,
     * 修复旧版固定名 `hncs_input.dng` 的复用/泄漏问题) → [HncsRaw.decodeDngScaled]
     * (native 降采样,Java 堆零压力);
     * RASTER → BitmapFactory inSampleSize 采样 + EXIF 转正 + 不透明化。
     * 返回 RGBA 字节流([HncsPipeline.rgbaBytesToBgrMat] 入口格式),dims 回填宽高。
     */
    fun decodeScaled(
        context: Context,
        uri: Uri,
        kind: Kind,
        longEdge: Int,
        dims: IntArray,
    ): ByteArray? = when (kind) {
        Kind.RAW -> withRawCacheFile(context, uri) {
            HncsRaw.decodeDngScaled(it, longEdge, dims)
        }
        Kind.RASTER -> decodeRasterScaled(context, uri, longEdge, dims)
    }

    /**
     * 统一全分辨率解码(导出链路):
     * RAW → 缓存文件 → [HncsRaw.decodeDngFull](native 直写 Bitmap);
     * RASTER → BitmapFactory 全解(inSampleSize=1,长边超 [longEdgeCap] 时步进降采样
     * 防极端图 OOM,如 200MP 扫描件)+ EXIF 转正 + 不透明化。
     */
    fun decodeFull(
        context: Context,
        uri: Uri,
        kind: Kind,
        longEdgeCap: Int = 8192,
    ): Bitmap? = when (kind) {
        Kind.RAW -> withRawCacheFile(context, uri) {
            HncsRaw.decodeDngFull(it)
        }
        Kind.RASTER -> decodeRasterFull(context, uri, longEdgeCap)
    }

    /**
     * RASTER 零拷贝解码结果:四张单通道 Lab 平面 + 源图色域 + Gainmap 透传
     * (2026-11-07 vc174)。
     *
     * 所有权:构造后由调用方负责 [release];[gainmap] 不归本对象回收
     * (位图与 Gainmap 是独立实例,主图 recycle 不影响它)。
     */
    class RasterPlanes(
        val l8: org.opencv.core.Mat,
        val origL8: org.opencv.core.Mat,
        val a8: org.opencv.core.Mat,
        val b8: org.opencv.core.Mat,
        val isDisplayP3: Boolean,
        val gainmap: android.graphics.Gainmap?,
        val width: Int,
        val height: Int,
    ) {
        fun release() {
            l8.release(); origL8.release(); a8.release(); b8.release()
        }
    }

    /**
     * RASTER 全幅解码 → Lab 四平面(零拷贝入口)。
     *
     * 与 [decodeFull] 的差别:不再返回 Bitmap,而是直锁像素一步拆成 Lab 平面,
     * 省掉「RGBA 中间 Mat → BGR Mat → Lab Mat → split」四次全图分配。
     * 解码体位图在转换完成、Gainmap 取出之后立刻 recycle。
     *
     * 失败返回 null(含 native 拒绝:非 RGBA_8888 位图)。
     */
    fun decodeFullToPlanes(context: Context, uri: Uri): RasterPlanes? {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val bmp = decodeRaster(context, uri, 8192) ?: return null
        val tDecode = android.os.SystemClock.elapsedRealtime() - t0
        // Gainmap 必须在 recycle 前取出(native 只锁主图像素,不会代管 Gainmap)
        val gm = HncsGainmapHelper.gainmapOf(bmp)
        val isP3 = runCatching {
            bmp.colorSpace?.isWideGamut == true
        }.getOrDefault(false)
        val w = bmp.width
        val h = bmp.height
        val l8 = org.opencv.core.Mat(h, w, org.opencv.core.CvType.CV_8UC1)
        val origL8 = org.opencv.core.Mat(h, w, org.opencv.core.CvType.CV_8UC1)
        val a8 = org.opencv.core.Mat(h, w, org.opencv.core.CvType.CV_8UC1)
        val b8 = org.opencv.core.Mat(h, w, org.opencv.core.CvType.CV_8UC1)
        val t1 = android.os.SystemClock.elapsedRealtime()
        val ok = runCatching {
            HncsRaw.nativeBitmapToLabPlanes(
                bitmap = bmp, isDisplayP3 = isP3,
                l8DataAddr = l8.dataAddr(), l8Step = l8.step1(0).toInt(),
                lOrig8DataAddr = origL8.dataAddr(), lOrig8Step = origL8.step1(0).toInt(),
                a8DataAddr = a8.dataAddr(), a8Step = a8.step1(0).toInt(),
                b8DataAddr = b8.dataAddr(), b8Step = b8.step1(0).toInt(),
            )
        }.getOrDefault(false)
        android.util.Log.i(
            "HncsSource",
            "decodeFullToPlanes ${w}x${h} decode=${tDecode}ms " +
                "planes=${android.os.SystemClock.elapsedRealtime() - t1}ms p3=$isP3 " +
                "gm=${gm != null} ok=$ok",
        )
        bmp.recycle()
        if (!ok) {
            l8.release(); origL8.release(); a8.release(); b8.release()
            return null
        }
        return RasterPlanes(l8, origL8, a8, b8, isP3, gm, w, h)
    }

    /** libraw 需要真实文件路径:唯一名缓存文件 + 必删(成功/失败/中断三路径)。 */    private inline fun <T> withRawCacheFile(context: Context, uri: Uri, block: (String) -> T): T? {
        val f = File(context.cacheDir, "hncs_in_${System.nanoTime()}.bin")
        try {
            context.contentResolver.openInputStream(uri)?.use { ins ->
                f.outputStream().use { ins.copyTo(it, DEFAULT_BUFFER_SIZE * 8) }
            } ?: return null
            return block(f.absolutePath)
        } finally {
            f.delete()
        }
    }

    // ---------- RASTER 内部实现 ----------

    private fun decodeRasterScaled(
        context: Context,
        uri: Uri,
        longEdge: Int,
        dims: IntArray,
    ): ByteArray? {
        val bmp = decodeRaster(context, uri, longEdge) ?: return null
        dims[0] = bmp.width
        dims[1] = bmp.height
        val bytes = bitmapToRgbaBytes(bmp)
        bmp.recycle()
        return bytes
    }

    private fun decodeRasterFull(context: Context, uri: Uri, longEdgeCap: Int): Bitmap? =
        decodeRaster(context, uri, longEdgeCap)

    /**
     * BitmapFactory 解码:inSampleSize 步进到"解码尺寸长边 ≥ 目标且 < 2×目标"
     * (与 Android 官方采样惯例一致);随后 EXIF 转正。
     * 不透明化(2026-11-07 vc173 起):仅当源图真有 alpha 才做黑底合成
     * (透明 PNG 的 premultiplied 语义不进入管线),否则原样返回——
     * `Bitmap.createBitmap/createScaledBitmap` 会自动同步变换 Ultra HDR Gainmap,
     * 而"新建空图 + Canvas 绘制"会丢,故 JPEG 路径必须跳过合成才能保住 HDR。
     */
    private fun decodeRaster(context: Context, uri: Uri, longEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // 注意:inJustDecodeBounds 模式 decodeStream 恒返回 null,只回填 bounds——
        // 不能把 use{} 的结果当判据(复盘时仪表化测试抓出的第一颗雷)。
        runCatching {
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= longEdge) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = runCatching {
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        }.getOrNull() ?: return null
        // inSampleSize 只做 2 的幂步进(4096 长边对 2400 目标不会降),预览契约要求
        // 长边 ≤ 目标(与 RAW native 路径同契约,CLAHE 分辨率相关的视觉一致性);
        // 这里补一次精确双线性降采样。
        val long = maxOf(decoded.width, decoded.height)
        val bitmap = if (longEdge > 0 && long > longEdge) {
            val scale = longEdge.toFloat() / long
            val w = Math.max(1, Math.round(decoded.width * scale))
            val h = Math.max(1, Math.round(decoded.height * scale))
            val scaled = Bitmap.createScaledBitmap(decoded, w, h, true)
            if (scaled !== decoded) decoded.recycle()
            scaled
        } else {
            decoded
        }

        val oriented = applyExifOrientation(context, uri, bitmap)
        if (oriented !== bitmap) bitmap.recycle()

        // 不透明化:仅当源图**真的**带 alpha 时才黑底合成(2026-11-07 vc173)。
        // 改这一行的理由:新建空 Bitmap + Canvas 绘制会丢掉 Android 14+ 的 Ultra HDR
        // Gainmap(官方文档:createBitmap/createScaledBitmap 会自动处理 Gainmap,
        // 但「新建空图再 drawBitmap」不在其列)。JPEG 按规范无 alpha 通道,直接跳过
        // 合成既省一次全图分配/拷贝,又原样保住 Gainmap。
        // hasAlpha() 对 BitmapFactory 解出的 ARGB_8888 可能保守返回 true,故用
        // MIME 兜底(JPEG 一定不透明)。
        val opaque = bounds.outMimeType == "image/jpeg" || !oriented.hasAlpha()
        if (opaque) return oriented

        val out = Bitmap.createBitmap(oriented.width, oriented.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(android.graphics.Color.BLACK)
        c.drawBitmap(oriented, 0f, 0f, null)
        // 合成后的新图没有 Gainmap → 人工回挂(同尺寸 1:1,几何无需变换)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HncsGainmapHelper.reattach(oriented, out)
        }
        oriented.recycle()
        return out
    }

    private fun applyExifOrientation(context: Context, uri: Uri, bmp: Bitmap): Bitmap {
        val orientation = try {
            context.contentResolver.openInputStream(uri)?.use { ins ->
                ExifInterface(ins).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (t: Throwable) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            ExifInterface.ORIENTATION_TRANSPOSE -> 90f
            ExifInterface.ORIENTATION_TRANSVERSE -> 270f
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 0f
            else -> 0f
        }
        val needsFlip = orientation == ExifInterface.ORIENTATION_FLIP_HORIZONTAL ||
            orientation == ExifInterface.ORIENTATION_FLIP_VERTICAL ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
        if (degrees == 0f && !needsFlip) return bmp
        val m = Matrix()
        m.postRotate(degrees)
        if (orientation == ExifInterface.ORIENTATION_FLIP_HORIZONTAL) m.postScale(-1f, 1f)
        if (orientation == ExifInterface.ORIENTATION_FLIP_VERTICAL) m.postScale(1f, -1f)
        if (orientation == ExifInterface.ORIENTATION_TRANSPOSE) m.postScale(-1f, 1f)
        if (orientation == ExifInterface.ORIENTATION_TRANSVERSE) m.postScale(1f, -1f)
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    /**
     * Bitmap → RGBA 字节流([HncsPipeline.rgbaBytesToBgrMat] 入口契约)。
     * 走 getPixels(Color int,非预乘)逐像素打包,天然规避 rowBytes 步进与非预乘歧义;
     * 仅用于 ≤2400px 预览尺寸(50MP 全分辨率走 Bitmap 直通,不经过此函数)。
     */
    private fun bitmapToRgbaBytes(bmp: Bitmap): ByteArray {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val out = ByteArray(w * h * 4)
        var d = 0
        for (p in px) {
            out[d] = ((p shr 16) and 0xFF).toByte()     // R
            out[d + 1] = ((p shr 8) and 0xFF).toByte()  // G
            out[d + 2] = (p and 0xFF).toByte()          // B
            out[d + 3] = 0xFF.toByte()                  // A
            d += 4
        }
        return out
    }
}
