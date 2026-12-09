package com.galleryai.data

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.util.Size
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.Options
import coil.size.pxOrElse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * 网格缩略图 Fetcher:走 MediaStore 系统缩略图(小米相册 getMicroPath 的等价实现)。
 *
 * **为什么必须走它**(真机诊断结论):
 * - 直接 `.data(原图 uri)` 时 Coil 走 ContentUriFetcher:每张冷图都要读原图
 *   (12MB 级 JPEG)+ 采样解码 4000px——单张 20-100ms;视频更糟,
 *   VideoFrameDecoder 现场 open MediaMetadataRetriever 抓 4K 首帧,
 *   单帧缓冲 30MB+(真机实测单次 GC 释放 44MB、Choreographer 连续丢 30-66 帧)。
 * - `ContentResolver.loadThumbnail(uri, size)`(API 29+)返回 MediaStore 已生成并
 *   缓存的系统缩略图(~30KB):图片含 EXIF 方向修正、视频为首帧,读+解 2-8ms。
 *
 * **触发条件**:请求目标尺寸 ≤ [MAX_THUMB_SIZE]。网格(330~512px)与预热命中此路径;
 * 查看器大图(>1024px)自动落到默认 ContentUriFetcher 拿原图,画质不受影响。
 *
 * **回退安全**:非 content scheme、尺寸过大、loadThumbnail 失败(非 MediaStore
 * provider 等)一律 return null —— Coil 的 Fetcher 链会继续尝试默认实现
 * (ContentUriFetcher / VideoFrameDecoder),行为与改造前完全一致。
 */
class MediaStoreThumbFetcher(
    private val data: Uri,
    private val options: Options,
) : Fetcher {

    override suspend fun fetch(): FetchResult? {
        // Coil 2.7 的 Size 分量是 Dimension(value class),未定义时取 0 回退
        val w = options.size.width.pxOrElse { 0 }
        val h = options.size.height.pxOrElse { 0 }
        val fullPreview = options.parameters.value<Boolean>(FULL_PREVIEW_PARAM) == true
        if (!fullPreview && (w <= 0 || h <= 0)) return null
        val raw = isDng()
        // 非 RAW 的查看器大图或超过网格阈值时交给 Coil 原图解码器；
        // DNG 在查看器尺寸走内嵌全尺寸 JPEG / 原图解码，避免系统缩略图低清模糊。
        if (!raw && (fullPreview || w > MAX_THUMB_SIZE || h > MAX_THUMB_SIZE)) return null
        if (raw && (fullPreview || w > MAX_THUMB_SIZE || h > MAX_THUMB_SIZE)) {
            val targetW = w.takeIf { it > 0 } ?: MAX_RAW_SIZE
            val targetH = h.takeIf { it > 0 } ?: MAX_RAW_SIZE
            val fullBmp = runCatching {
                withContext(ThumbFetchDispatchers.visible) {
                    DngPreviewLoader.decode(options.context, data, targetW, targetH)
                }
            }.getOrNull()
            if (fullBmp != null) {
                return DrawableResult(
                    drawable = BitmapDrawable(options.context.resources, fullBmp),
                    isSampled = true,
                    dataSource = DataSource.DISK,
                )
            }
        }
        val rotation = RawOrientation.rotationFor(options.context, data)
        val maxSize = if (raw) MAX_RAW_SIZE else MAX_THUMB_SIZE
        val tw = (if (w > 0) w else maxSize).coerceAtMost(maxSize)
        val th = (if (h > 0) h else maxSize).coerceAtMost(maxSize)
        // 队列分流:预热请求(带 prefetch 参数,见 PhotosScreen 双层预热)进单线程
        // 队列排队;用户可见请求(网格直出/停稳补齐/查看器)走 IO——
        // 停稳补齐不再排在几十个预热请求后面(Coil 2.7 无 per-request priority,
        // 只能按请求参数物理分流;参数 memoryCacheKey=null,缓存条目与普通请求同一份)
        val dispatcher = if (options.parameters.values().containsKey("prefetch")) {
            ThumbFetchDispatchers.prefetch
        } else {
            ThumbFetchDispatchers.visible
        }
        return runCatching {
            withContext(dispatcher) {
                val ctx: Context = options.context
                val bmp = ctx.contentResolver.loadThumbnail(
                    data,
                    Size(tw, th.coerceAtLeast(1)),
                    null,
                )
                // DNG 预览补方向：provider 只对 JPEG 烘焙过方向
                val oriented = RawOrientation.apply(bmp, rotation)
                DrawableResult(
                    drawable = BitmapDrawable(ctx.resources, oriented),
                    isSampled = true,
                    dataSource = DataSource.DISK,
                )
            }
        }.getOrNull()  // 失败交给默认 Fetcher 链,不放大异常
    }

    class Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (data.scheme == "content") MediaStoreThumbFetcher(data, options) else null
    }

    /**
     * String 数据兜底:Fetcher 按 data 类型匹配,曾因预热请求传 String(而非 Uri)
     * 整体绕过本 fetcher,落到 Coil 默认链路做整原图解码(ImageDecoder ~36ms/张,
     * 94 张/3s 打满一核 + GC 风暴 = 网格 200ms/帧的根源)。注册 String 工厂后
     * 任何调用方的 String 数据同样命中系统缩略图快路径。
     */
    class StringFactory : Fetcher.Factory<String> {
        override fun create(data: String, options: Options, imageLoader: ImageLoader): Fetcher? {
            val uri = android.net.Uri.parse(data) ?: return null
            return if (uri.scheme == "content") MediaStoreThumbFetcher(uri, options) else null
        }
    }

    /** 仅用于判断是否 DNG（查询结果已缓存，避免重复 binder 调用）。 */
    private fun isDng(): Boolean = RawOrientation.isRaw(options.context, data)

    companion object {
        /** Explicit viewer request parameter so full-screen viewing bypasses cached grid thumbnails. */
        const val FULL_PREVIEW_PARAM = "full_preview"

        /** 超过此边长视为查看器/大图请求,走原图或 DNG 内嵌大图解码保证画质。 */
        private const val MAX_THUMB_SIZE = 1024
        /** DNG 原图/内嵌预览均不可用时回退 provider 缩略图的最大边长。 */
        private const val MAX_RAW_SIZE = 2048
    }
}

/**
 * 缩略图加载的队列隔离:loadThumbnail 是 binder 调用 MediaProvider(首拍/首见
 * 可能触发 provider 生成缩略图,单张 50-200ms)。预热风暴若与可见请求共用
 * Coil 默认队列,停稳补齐会排在队尾拖慢首帧。
 * 不用 limitedParallelism(协程版本相关、曾标实验性),直接一个守护单线程,
 * 与进程同生命周期,无需 close。
 */
object ThumbFetchDispatchers {
    /** 用户可见请求(网格直出/停稳补齐/查看器缩略图):与 Coil 默认一致。 */
    val visible: CoroutineDispatcher = Dispatchers.IO

    /** 后台预热(低清 ±16 块 / 全尺寸 +12/-6):单线程串行,慢就是它的本分。 */
    val prefetch: CoroutineDispatcher by lazy {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "thumb-prefetch").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }
}
