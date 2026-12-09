package com.galleryai.composition.util

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.galleryai.composition.ranking.SourceImageMeta
import java.io.OutputStream

object ImageUtils {

    /**
     * 快速探测源图原始物理尺寸与 RAW/DNG 身份（仅 decodeBounds + EXIF 朝向 + MIME，不做像素解码），
     * 供动态最小裁切面积 A_min 校验（12MP 保底 >=1500px，50MP/200MP/RAW 解锁深度二次构图）。
     */
    fun readSourceMeta(context: Context, uri: Uri): SourceImageMeta? = runCatching {
        val opts = android.graphics.BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            android.graphics.BitmapFactory.decodeStream(stream, null, opts)
        }
        var w = opts.outWidth
        var h = opts.outHeight
        if (w <= 0 || h <= 0) return@runCatching null

        val orientation = readOrientation(context, uri)
        val rotated90 = orientation == androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSVERSE
        if (rotated90) {
            val tmp = w; w = h; h = tmp
        }

        val mime = context.contentResolver.getType(uri)?.lowercase().orEmpty()
        val pathHint = uri.toString().lowercase()
        val isRaw = mime.contains("dng") || mime.contains("raw") ||
            pathHint.endsWith(".dng") || pathHint.endsWith(".arw") ||
            pathHint.endsWith(".cr2") || pathHint.endsWith(".cr3") || pathHint.endsWith(".nef")
        SourceImageMeta(originalWidth = w, originalHeight = h, isRaw = isRaw)
    }.getOrNull()

    fun loadBitmap(context: Context, uri: Uri, maxSize: Int = 2048, p3: Boolean = false): Bitmap? {
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            val options = android.graphics.BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            android.graphics.BitmapFactory.decodeStream(input, null, options)
            input.close()

            var sampleSize = 1
            while (options.outWidth / sampleSize > maxSize || options.outHeight / sampleSize > maxSize) {
                sampleSize *= 2
            }

            val decodeOptions = android.graphics.BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                // 宽色域源按 Display P3 解码;默认 false 时完全不变(sRGB 解码)
                if (p3) {
                    inPreferredColorSpace =
                        android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.DISPLAY_P3)
                }
            }
            val input2 = context.contentResolver.openInputStream(uri) ?: return null
            val bitmap = android.graphics.BitmapFactory.decodeStream(input2, null, decodeOptions)
            input2.close()

            // Handle EXIF rotation
            bitmap?.let { rotateIfNeeded(context, uri, it) }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * EXIF 方向 → 归一化变换描述(纯数据,JVM 可测)。
     *
     * [rotateDegrees] 先绕原点旋转,[mirrorX] 再在旋转后的坐标系里左右翻转
     * (与 AndroidX ExifInterface 官方示例的 setRotate + postScale(-1, 1) 顺序一致)。
     * 覆盖全部 8 个方向:旧实现只处理 90/180/270,自拍镜像(FLIP_HORIZONTAL /
     * TRANSPOSE / TRANSVERSE)会原样透出——预览、云端输入、裁剪与保存全部反着。
     */
    internal data class ExifTransform(val rotateDegrees: Float, val mirrorX: Boolean)

    internal fun exifTransform(orientation: Int): ExifTransform? =
        when (orientation) {
            androidx.exifinterface.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL ->
                ExifTransform(0f, mirrorX = true)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180 ->
                ExifTransform(180f, mirrorX = false)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_FLIP_VERTICAL ->
                ExifTransform(180f, mirrorX = true)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSPOSE ->
                ExifTransform(90f, mirrorX = true)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90 ->
                ExifTransform(90f, mirrorX = false)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSVERSE ->
                ExifTransform(-90f, mirrorX = true)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270 ->
                ExifTransform(-90f, mirrorX = false)
            else -> null   // NORMAL / UNDEFINED / 未知:无需变换
        }

    /** 读取 EXIF 方向;失败或缺失返回 null(调用方按"不处理"降级)。 */
    private fun readOrientation(context: Context, uri: Uri): Int? = try {
        val input = context.contentResolver.openInputStream(uri) ?: return null
        val e = androidx.exifinterface.media.ExifInterface(input)
        input.close()
        e.getAttributeInt(
            androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
            androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL
        )
    } catch (_: Exception) {
        null
    }

    /**
     * EXIF 方向转正：按源图 Orientation 对 [bitmap] 做旋转/镜像（全 8 向），
     * 返回"显示坐标系"位图。自写解码链（如胶片模拟 decodeScaled）必须调用，
     * 否则竖拍照片（EXIF 90°/270°）渲染输出保持文件横向坐标——竖变横。
     */
    fun rotateIfNeeded(context: Context, uri: Uri, bitmap: Bitmap): Bitmap {
        val orientation = readOrientation(context, uri) ?: return bitmap
        val t = exifTransform(orientation) ?: return bitmap
        val matrix = Matrix().apply {
            postRotate(t.rotateDegrees)
            if (t.mirrorX) postScale(-1f, 1f)
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    /**
     * 判定源图是否 Display P3 宽色域。
     *  - JPEG:读前 256KB 找 ICC_PROFILE 段,段内含 "P3" 字节即判定
     *    (小米 632B Display P3 profile 实测含 "P3" 字符串;ICC profile 头部
     *    出现在文件头部附近,256KB 窗口足够覆盖);
     *  - HEIC/HEIF:直接 true(小米相机 HEIC 均为 Display P3);
     *  - PNG/其他:false;
     *  - 任何 IO/解析失败:false(sRGB 兜底,宁可保守)。
     */
    fun isWideGamutP3(context: Context, uri: Uri, mime: String?): Boolean {
        return try {
            when {
                mime == "image/jpeg" || mime == "image/jpg" -> jpegProfileHasP3(context, uri)
                mime == "image/heic" || mime == "image/heif" -> true
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * JPEG ICC 探测:openInputStream 读前 256KB,定位 b"ICC_PROFILE" APP2 标记,
     * 在其后 660 字节窗口内找 b"P3"(小米 632B profile 实测含 "P3" 描述串)。
     */
    private fun jpegProfileHasP3(context: Context, uri: Uri): Boolean {
        val input = context.contentResolver.openInputStream(uri) ?: return false
        input.use {
            val head = ByteArray(256 * 1024)
            var off = 0
            while (off < head.size) {
                val n = it.read(head, off, head.size - off)
                if (n <= 0) break
                off += n
            }
            val icc = scan(head, 0, off, ICC_PROFILE_MARKER) ?: return false
            // ICC 标记后 660 字节窗口内找 "P3"(小米 632B profile 覆盖绰绰有余)
            return scan(head, icc + ICC_PROFILE_MARKER.size, off, P3_MARKER,
                maxSpan = 660) != null
        }
    }

    /** JPEG APP2 段内的 ICC 标记(ICC_PROFILE\0,后随序号/总数各 1 字节)。 */
    private val ICC_PROFILE_MARKER = byteArrayOf(
        0x49, 0x43, 0x43, 0x5F, 0x50, 0x52, 0x4F, 0x46, 0x49, 0x4C, 0x45, 0x00,
    )

    /** Display P3 profile 描述串的 "P3" 字节。 */
    private val P3_MARKER = byteArrayOf(0x50, 0x33)

    /**
     * 在 [buf] 的 [from]..minOf([to], [from] + [maxSpan]) 范围内定位 [needle]
     * 首次出现的下标;找不到返回 null([maxSpan] 默认不限)。
     */
    private fun scan(
        buf: ByteArray,
        from: Int,
        to: Int,
        needle: ByteArray,
        maxSpan: Int = Int.MAX_VALUE,
    ): Int? {
        if (needle.isEmpty() || from < 0) return null
        val end = minOf(to, from + maxSpan) - needle.size
        var i = from
        while (i <= end) {
            var j = 0
            while (j < needle.size && buf[i + j] == needle[j]) j++
            if (j == needle.size) return i
            i++
        }
        return null
    }

    /**
     * 源图文件像素尺寸(inJustDecodeBounds,零解码开销)。
     * 返回 [width, height];注意这是**文件坐标系**,EXIF 旋转不生效——
     * 显示口径(旋转后)需调用方按 exifNormal 自行互换宽高。
     * 用于导出后的"成片分辨率是否符合预期"自查(小成片问题防线)。
     */
    fun sourceDimensions(context: Context, uri: Uri): IntArray? {
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            val options = android.graphics.BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            android.graphics.BitmapFactory.decodeStream(input, null, options)
            input.close()
            if (options.outWidth <= 0 || options.outHeight <= 0) null
            else intArrayOf(options.outWidth, options.outHeight)
        } catch (_: Exception) {
            null
        }
    }

    fun cropBitmap(bitmap: Bitmap, left: Float, top: Float, right: Float, bottom: Float): Bitmap {        val x = (left * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val y = (top * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        val w = ((right - left) * bitmap.width).toInt().coerceIn(1, bitmap.width - x)
        val h = ((bottom - top) * bitmap.height).toInt().coerceIn(1, bitmap.height - y)
        return Bitmap.createBitmap(bitmap, x, y, w, h)
    }

    /**
     * EXIF 朝向是否已归一(无需旋转)。区域解码走"文件原始坐标系",
     * 只有朝向归一(1/0/UNDEFINED)时才与显示坐标系一致,才可安全用区域解码。
     */
    fun exifNormal(context: Context, uri: Uri): Boolean {
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return false
            val e = androidx.exifinterface.media.ExifInterface(input)
            input.close()
            val o = e.getAttributeInt(
                androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL
            )
            o == androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL ||
                o == androidx.exifinterface.media.ExifInterface.ORIENTATION_UNDEFINED
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 解码内存预算(字节),按设备内存分档(小米相册 BigBitmapLoadUtils 同款策略):
     * 大内存设备(非 lowRam 且 memoryClass>=256)248MiB,否则 61MiB。
     * 预算/4 = 一次可解码的最大像素数(ARGB_8888)。
     */
    fun decodeBudgetBytes(context: Context): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        return if (!am.isLowRamDevice && am.memoryClass >= 256) {
            248L * 1024 * 1024
        } else {
            61L * 1024 * 1024
        }
    }

    /**
     * 只解码"裁切区域"的原始分辨率位图(BitmapRegionDecoder)——
     * 裁切导出高分辨率的正解:全图解码 50MP 要 200MB,区域解码只占裁切区域
     * (50MP 裁 70% ≈ 24MP ≈ 96MB),**结果分辨率 = 原图 × 裁切占比**,
     * 不再像"全图降采样后裁切"那样只剩原图的零头(用户反馈的核心问题)。
     *
     * 仅在调用方确认"无拉直角度 + EXIF 已归一"时使用(坐标系才与显示一致);
     * 区域超过像素上限时按 2 的幂降采样兜底(仍远高于旧实现)。
     * 上限默认 -1 = 自动:按 [decodeBudgetBytes] 分档,旗舰(248MiB)≈65MP 全分辨率、
     * 低内存设备(61MiB)≈15.9MP;调用方显式传入正值则覆盖自动档。
     * 不支持/失败返回 null,由调用方回退全图路径。
     */
    fun decodeRegion(
        context: Context,
        uri: Uri,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        maxRegionPx: Long = -1L,
        p3: Boolean = false,
    ): Bitmap? {
        return try {
            // -1 = 自动:预算/4(ARGB_8888 每像素 4 字节)= 一次可解码的最大像素数
            val cap = if (maxRegionPx > 0) maxRegionPx else decodeBudgetBytes(context) / 4
            val input = context.contentResolver.openInputStream(uri) ?: return null
            val decoder = android.graphics.BitmapRegionDecoder.newInstance(input, false)
            input.close()
            if (decoder == null || decoder.width <= 0 || decoder.height <= 0) {
                decoder?.recycle()
                return null
            }
            val w0 = decoder.width
            val h0 = decoder.height
            val x = (left * w0).toInt().coerceIn(0, w0 - 1)
            val y = (top * h0).toInt().coerceIn(0, h0 - 1)
            val w = ((right - left) * w0).toInt().coerceIn(1, w0 - x)
            val h = ((bottom - top) * h0).toInt().coerceIn(1, h0 - y)
            val options = android.graphics.BitmapFactory.Options().apply {
                inSampleSize = 1
                // 宽色域源按 Display P3 解码;默认 false 时完全不变(sRGB 解码)
                if (p3) {
                    inPreferredColorSpace =
                        android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.DISPLAY_P3)
                }
            }
            while ((w / options.inSampleSize).toLong() * (h / options.inSampleSize) > cap) {
                options.inSampleSize *= 2
            }
            val bitmap = decoder.decodeRegion(
                android.graphics.Rect(x, y, x + w, y + h),
                options,
            )
            decoder.recycle()
            bitmap
        } catch (t: Throwable) {
            t.rethrowIfCancellation()
            null
        }
    }

    /**
     * 读取源图 gainmap(采样小样解码——gainmap 本身是低分辨率引导层,质量损失可忽略)。
     * 无 gainmap/解码失败返回 null。
     *
     * BitmapFactory/BitmapRegionDecoder 的解码产物不带 gainmap,必须用
     * ImageDecoder(API 28+)解码才能保留;这里按主图最大边 ≤1024 采样解码,
     * gainmap 引导层尺寸与主图无需相同、比例对齐即可,小样足够。
     */
    fun loadGainmap(context: Context, uri: Uri): android.graphics.Gainmap? {
        return try {
            val source = android.graphics.ImageDecoder.createSource(context.contentResolver, uri)
            val bmp = android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                // 采样到主图最大边 ≤1024:setTargetSize 比 setTargetSampleSize 更精确
                val maxSide = maxOf(info.size.width, info.size.height).coerceAtLeast(1)
                val f = if (maxSide > 1024) 1024f / maxSide else 1f
                decoder.setTargetSize(
                    (info.size.width * f).toInt().coerceAtLeast(1),
                    (info.size.height * f).toInt().coerceAtLeast(1),
                )
            }
            if (bmp.hasGainmap()) bmp.gainmap else null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 把源图 gainmap 按归一化裁切矩形 [left,top,right,bottom] 裁出对应子区域,
     * 组装新 Gainmap(参数逐项拷贝)赋给 [target]。无源 gainmap 时静默跳过。
     * 仅在无旋转的路径调用(旋转后像素与 gainmap 错位,宁缺勿歪)。
     */
    fun attachCroppedGainmap(
        context: Context,
        sourceUri: Uri,
        target: Bitmap,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ) {
        try {
            val gm = loadGainmap(context, sourceUri) ?: return
            val gc = gm.gainmapContents
            // 归一化裁切矩形 → gainmap contents 像素坐标(与 cropBitmap 同款 clamp:
            // 坐标不越界,宽高 ≥1 且不超过右/下边界)
            val x = (left * gc.width).toInt().coerceIn(0, gc.width - 2)
            val y = (top * gc.height).toInt().coerceIn(0, gc.height - 2)
            val w = ((right - left) * gc.width).toInt().coerceIn(1, gc.width - x)
            val h = ((bottom - top) * gc.height).toInt().coerceIn(1, gc.height - y)
            val sub = Bitmap.createBitmap(gc, x, y, w, h)
            val ng = android.graphics.Gainmap(sub)
            // 增益参数逐项拷贝(子区域只是像素换了,亮度映射语义必须原样保留)。
            // 注意:Gainmap 的实际 API(API 34 起即为此形态,compileSdk 34/37 一致)是
            // per-channel float[3] 的 ratioMin/ratioMax/gamma/epsilon + 两个标量
            // displayRatioForFullHdr/minDisplayRatioForHdrTransition;
            // 双参拷贝构造器与 gainmapDirection/alternativeImagePrimaries 均为
            // API 36+,为保 minSdk 34 运行时安全不使用。
            gm.ratioMin?.let { ng.setRatioMin(it[0], it[1], it[2]) }
            gm.ratioMax?.let { ng.setRatioMax(it[0], it[1], it[2]) }
            gm.gamma?.let { ng.setGamma(it[0], it[1], it[2]) }
            gm.epsilonSdr?.let { ng.setEpsilonSdr(it[0], it[1], it[2]) }
            gm.epsilonHdr?.let { ng.setEpsilonHdr(it[0], it[1], it[2]) }
            ng.displayRatioForFullHdr = gm.displayRatioForFullHdr
            ng.minDisplayRatioForHdrTransition = gm.minDisplayRatioForHdrTransition
            target.gainmap = ng
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            android.util.Log.w("ImageUtils", "attachCroppedGainmap failed: ${t.message}")
        }
    }

    /**
     * 拉直旋转(M5):输出与源**同尺寸**的位图,内容绕中心旋转 [degrees]
     * (正=顺时针,同 Matrix/Compose 约定)并放大 coverScale 倍,四角无空。
     * 裁剪坐标/评分口径全部保持"框归一化"不变,所见即所得。
     * |degrees| < 0.05° 时原样返回(调用方用别名判断避免多余拷贝)。
     */
    fun rotateScaleFill(src: Bitmap, degrees: Float): Bitmap {
        if (kotlin.math.abs(degrees) < 0.05f) return src
        val w = src.width
        val h = src.height
        val s = com.galleryai.composition.engine.RotationMath.coverScale(
            w.toFloat(), h.toFloat(), degrees
        )
        val matrix = Matrix().apply {
            postRotate(degrees, w / 2f, h / 2f)
            postScale(s, s, w / 2f, h / 2f)
        }
        val out = Bitmap.createBitmap(w, h, src.config ?: Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(out).drawBitmap(
            src, matrix, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        )
        return out
    }

    /**
     * 读取 MediaStore 记录的文件字节数(导出体积日志用);失败 -1。
     * 优先 openAssetFileDescriptor 拿流长度;长度未知(管道类 provider)时
     * 回退查询 _size 列。
     */
    fun fileSizeOf(context: Context, uri: Uri): Long {
        return try {
            val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
            val len = afd?.use { it.length } ?: -1L
            if (len > 0) return len
            // 流长度未知 → 查询 MediaStore _size
            context.contentResolver
                .query(uri, arrayOf(MediaStore.Images.Media.SIZE), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getLong(0) else -1L } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    /**
     * 从源图继承 EXIF 到导出文件(小米相册同款策略):
     * 复制常用 tag(拍摄时间/机型/参数/GPS 等),覆写 Orientation=1(几何已烘焙)
     * 与 ImageWidth/ImageLength=输出尺寸。无源/无目标/失败静默返回 false。
     */
    fun inheritExif(
        context: Context,
        sourceUri: Uri,
        destUri: Uri,
        outWidth: Int,
        outHeight: Int,
    ): Boolean {
        return try {
            // 源:读流构建(不持有写句柄);构造完成或构造失败都要关闭读流
            val srcInput = context.contentResolver.openInputStream(sourceUri) ?: return false
            val src = try {
                androidx.exifinterface.media.ExifInterface(srcInput)
            } finally {
                srcInput.close()
            }
            // 目标:androidx ExifInterface 只支持 InputStream/FileDescriptor 构造,
            // 走 openFileDescriptor("rw") 拿可写句柄,saveAttributes() 原位回写
            val pfd = context.contentResolver.openFileDescriptor(destUri, "rw")
                ?: return false
            try {
                val dst = androidx.exifinterface.media.ExifInterface(pfd.fileDescriptor)
                for (tag in EXIF_INHERIT_TAGS) {
                    src.getAttribute(tag)?.let { dst.setAttribute(tag, it) }
                }
                // 覆写:几何已烘焙进像素,方向恒为 1(不旋转);
                // 尺寸标记改为导出后的实际宽高
                dst.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, "1")
                dst.setAttribute(
                    androidx.exifinterface.media.ExifInterface.TAG_IMAGE_WIDTH, outWidth.toString()
                )
                dst.setAttribute(
                    androidx.exifinterface.media.ExifInterface.TAG_IMAGE_LENGTH, outHeight.toString()
                )
                // saveAttributes 必须在写句柄关闭前调用,故用 try/finally 兜底关闭
                // 而非 .use(.use 在块尾立即关闭,语义上等价,这里显式 close 更直观)
                dst.saveAttributes()
                true
            } finally {
                // 成功/失败(含 ExifInterface 构造抛异常)都释放写句柄
                pfd.close()
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 与 [inheritExif] 同一套标签与覆写规则,但作用在**本地文件**上。
     *
     * 用途：Ultra HDR 导出必须在拼装 MPF 之前就把 Exif 写进主图 JPEG ——
     * MPF 里的偏移/长度是按主图字节数算的，事后再往 MediaStore 的图里插 Exif
     * 会让增益图定位整体偏移（实测 1207 字节），显示端读不到增益图。
     */
    fun inheritExifToFile(
        context: Context,
        sourceUri: Uri,
        file: java.io.File,
        outWidth: Int,
        outHeight: Int,
    ): Boolean {
        return try {
            val srcInput = context.contentResolver.openInputStream(sourceUri) ?: return false
            val src = try {
                androidx.exifinterface.media.ExifInterface(srcInput)
            } finally {
                srcInput.close()
            }
            val dst = androidx.exifinterface.media.ExifInterface(file)
            for (tag in EXIF_INHERIT_TAGS) {
                src.getAttribute(tag)?.let { dst.setAttribute(tag, it) }
            }
            dst.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, "1")
            dst.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_IMAGE_WIDTH, outWidth.toString())
            dst.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_IMAGE_LENGTH, outHeight.toString())
            dst.saveAttributes()
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * EXIF 继承白名单:拍摄时间/机型/镜头/曝光参数/GPS 等"来历信息"原样保留;
     * 方向与宽高不在此列(导出时由 [inheritExif] 强制覆写)。
     */
    private val EXIF_INHERIT_TAGS = listOf(
        androidx.exifinterface.media.ExifInterface.TAG_DATETIME,
        androidx.exifinterface.media.ExifInterface.TAG_DATETIME_ORIGINAL,
        androidx.exifinterface.media.ExifInterface.TAG_MAKE,
        androidx.exifinterface.media.ExifInterface.TAG_MODEL,
        androidx.exifinterface.media.ExifInterface.TAG_LENS_MODEL,
        androidx.exifinterface.media.ExifInterface.TAG_ISO_SPEED_RATINGS,   // 感光度(即 ISO)
        androidx.exifinterface.media.ExifInterface.TAG_F_NUMBER,
        androidx.exifinterface.media.ExifInterface.TAG_EXPOSURE_TIME,
        androidx.exifinterface.media.ExifInterface.TAG_FOCAL_LENGTH,
        androidx.exifinterface.media.ExifInterface.TAG_WHITE_BALANCE,
        androidx.exifinterface.media.ExifInterface.TAG_FLASH,
        androidx.exifinterface.media.ExifInterface.TAG_GPS_LATITUDE,
        androidx.exifinterface.media.ExifInterface.TAG_GPS_LATITUDE_REF,
        androidx.exifinterface.media.ExifInterface.TAG_GPS_LONGITUDE,
        androidx.exifinterface.media.ExifInterface.TAG_GPS_LONGITUDE_REF,
        androidx.exifinterface.media.ExifInterface.TAG_GPS_ALTITUDE,
        androidx.exifinterface.media.ExifInterface.TAG_GPS_ALTITUDE_REF,
        androidx.exifinterface.media.ExifInterface.TAG_GPS_TIMESTAMP,
        androidx.exifinterface.media.ExifInterface.TAG_GPS_DATESTAMP,
        androidx.exifinterface.media.ExifInterface.TAG_EXPOSURE_BIAS_VALUE,  // 曝光补偿
        androidx.exifinterface.media.ExifInterface.TAG_METERING_MODE,
        androidx.exifinterface.media.ExifInterface.TAG_SCENE_CAPTURE_TYPE,
    )

    /**
     * 保存到 MediaStore 的 Pictures/GalleryAI。
     * [format] 按源图格式选择:PNG 走无损压缩保留透明通道,其余走 JPEG 100
     * (对齐小米相册编辑器 best 档——逆向取证 QualityLevel.BEST=100;
     * q100 较 q95 同分辨率体积约 +50% 以上,画质最大保真;
     * q100 相比 q98 体积再增约 25-35%,属预期——修复"导出成片体积约为系统截图
     * 一半"的压缩率问题,保真优先于体积)。
     */
    fun saveBitmap(
        context: Context,
        bitmap: Bitmap,
        displayName: String,
        format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG,
    ): Uri? {
        val mime = if (format == Bitmap.CompressFormat.PNG) "image/png" else "image/jpeg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/GalleryAI")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = context.contentResolver.insert(collection, values) ?: return null

        val stream: OutputStream? = context.contentResolver.openOutputStream(uri)
        stream?.use {
            val quality = if (format == Bitmap.CompressFormat.PNG) 100 else 100
            bitmap.compress(format, quality, it)
        }

        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        context.contentResolver.update(uri, values, null, null)

        return uri
    }
}
