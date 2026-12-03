package com.galleryai

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class GalleryAiApp : Application(), Configuration.Provider, ImageLoaderFactory {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var compositionWarmup: com.galleryai.composition.engine.CompositionWarmup

    override fun onCreate() {
        super.onCreate()
        // 引擎诊断日志:debug 包默认打开;release 静默,但允许用 run-as 改 ui_prefs
        // 里的 engine_log=true 临时打开(免重编译 release 就能取证)。
        //   adb shell run-as com.galleryai sh -c 'sed -i "s/<\\/map>/<boolean name=\\"engine_log\\" value=\\"true\\" \\/>\\n<\\/map>/" \
        //     shared_prefs/ui_prefs.xml'
        // 排查完记得置回 false —— 日志量大(每秒数十行),且会拖慢分析链路。
        com.galleryai.composition.engine.EngineLog.enabled =
            (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0 ||
            getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE)
                .getBoolean("engine_log", false)
        // A2:构图模型后台预热(延迟 1.5s,不与冷启动渲染/媒体库扫描抢 CPU)
        compositionWarmup.start()
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    /**
     * 网格缩略图走 MediaStore 系统缩略图(loadThumbnail,~30KB),
     * 视频首帧不再现场跑 MediaMetadataRetriever;查看器大图仍走原图解码。
     * 自定义组件优先于 Coil 默认链,失败自动回退。
     *
     * v4.0.0 流畅度:内存缓存 25%(默认)→30%——照片流回滚时更多命中、
     * 更少重解码;respectCacheHeaders(false) 跳过本地源的无谓缓存头校验
     * (MediaStore uri 无 HTTP 头,免一层判断)。
     */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .components {
                add(com.galleryai.data.MediaStoreThumbFetcher.Factory())
                // String 数据兜底(见 StringFactory 注释:绕过 fetcher = 整原图解码)
                add(com.galleryai.data.MediaStoreThumbFetcher.StringFactory())
                add(com.galleryai.jtl.JtlTiffDecoder.Factory())
                add(VideoFrameDecoder.Factory())
            }
            .memoryCache {
                coil.memory.MemoryCache.Builder(this)
                    .maxSizePercent(0.30)
                    .build()
            }
            .respectCacheHeaders(false)
            .build()
}
