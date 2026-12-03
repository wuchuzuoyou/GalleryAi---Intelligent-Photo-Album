package com.galleryai.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import com.galleryai.composition.util.ImageUtils
import com.galleryai.hncs.HncsGainmapHelper
import com.galleryai.hncs.HncsPipeline
import com.galleryai.hncs.HncsSource
import com.galleryai.ui.settings.HncsPrefs
import org.opencv.core.Mat
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.viewModelScope

/**
 * 照片查看器「HNCS 原子级处理」ViewModel。
 *
 * 格式拓展(2026-10-31 复盘):RAW 家族(DNG/CR2/CR3/NEF/ARW/RAF/ORF/RW2…,libraw
 * native 全解码器)+ 常规照片(JPEG/HEIF/PNG/WebP,BitmapFactory+EXIF 转正)。
 * [HncsSource] 统一解码为 8bit sRGB → Lab L 通道管线(pipeline JSON 契约)→ 预览位图
 * 走 ZoomableImage 的 previewBitmap 覆盖层(与 LUT 预览同机制,零重载)。
 *
 * v1 范围:预览级处理(长边 2400)+ 保存成片(全分辨率 JPEG,RASTER 长边 8192 保护)。
 */
@HiltViewModel
class HncsViewerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
) : androidx.lifecycle.ViewModel() {

    /** HNCS 模式开关：true 时查看器主图显示处理结果。 */
    var active by mutableStateOf(false)
        private set

    /** 处理中（解码+管线 ~1-2 分钟级，UI 显示进度态）。 */
    var processing by mutableStateOf(false)
        private set

    /**
     * 处理阶段文案(进度反馈,2026-10-31 复盘新增):解码/管线/导出三段。
     * 1-2 分钟级等待里只给"处理中"一个词太黑箱,阶段文案让等待可感知。
     */
    var phase by mutableStateOf<String?>(null)
        private set

    /** 处理结果位图（覆盖层）；null = 显示原图。 */
    var preview by mutableStateOf<Bitmap?>(null)
        private set

    var lastError by mutableStateOf<String?>(null)
        private set

    var lastElapsedMs by mutableStateOf(-1L)
        private set

    var saving by mutableStateOf(false)
        private set

    /**
     * 对比态(按住「对比」查看原貌,2026-11-06):主图覆盖层置 null → 直接显示原图。
     * 与 [ViewerLutViewModel.comparing] 同机制——不重建 Bitmap、不重解码,松手即恢复,
     * 所以可以放心做成长按。注意它与 [restore] 语义不同:restore 是退出 HNCS,
     * comparing 只是临时不显示结果。
     */
    var comparing by mutableStateOf(false)
        private set

    fun updateComparing(value: Boolean) {
        comparing = value
    }

    /** 主图覆盖层内容:对比态返回 null(显示原图);否则为处理结果。 */
    val overlay: Bitmap?
        get() = if (comparing) null else preview

    /** 当前选中风格（面板卡片点击写入；处理时 resolveStages 经 HncsPrefs 快照生效）。 */
    var selectedLook by mutableStateOf(HncsPrefs.look(context))
        private set

    private var sourceUri: Uri? = null
    private var sourceKind: HncsSource.Kind? = null
    private var baseBitmap: Bitmap? = null
    private var job: Job? = null

    /**
     * 预览结果缓存(流畅度,2026-10-31):键 = uri|look|mode|hifi。
     * 「相机风格」面板的连续选片预览,回看已处理过的组合直接命中——
     * 免去 1.3s 级重解码+管线(2400px 位图 ~17MB/张,容量 3 ≈ 52MB 上限);
     * 翻页/关闭查看器(reset)整体清空。
     */
    private val previewCache = object : LinkedHashMap<String, Bitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean =
            size > 3
    }

    private fun previewCacheKey(uri: Uri, lookId: String): String =
        "$uri|$lookId|${HncsPrefs.mode(context)}|${HncsPrefs.hifi(context)}"

    /** 点击入口：未激活 → 处理并激活；已激活 → 恢复原图。 */
    fun toggle(uri: Uri, displayName: String) {
        if (active) {
            restore()
        } else {
            start(uri, displayName)
        }
    }

    /** 风格面板卡片点击：记住选择并按该风格处理。 */
    fun processWith(uri: Uri, lookId: String, displayName: String) {
        if (processing) return
        HncsPrefs.setLook(context, lookId)
        selectedLook = lookId
        start(uri, displayName)
    }

    fun start(uri: Uri, displayName: String) {
        if (processing) return
        val kind = HncsSource.kindOf(displayName)
        if (kind == null) {
            lastError = "不支持的格式：$displayName"
            return
        }
        sourceUri = uri
        sourceKind = kind
        lastError = null
        // 缓存命中:回看已处理组合,零等待直接上屏(不取消进行中的导出)
        val cached = previewCache[previewCacheKey(uri, HncsPrefs.look(context))]
        if (cached != null) {
            baseBitmap = cached
            preview = cached
            active = true
            processing = false
            phase = null
            return
        }
        processing = true
        active = false
        comparing = false
        job?.cancel()
        job = viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { processInternal(uri, kind) } }
            processing = false
            result.onSuccess { bmp ->
                // 纪律:凡进过 Compose(BitmapPainter)的位图一律不手动 recycle——
                // 状态置空后绘制层仍可能持有引用到下一帧,同步回收必触发
                // "Canvas: trying to use a recycled bitmap" 崩溃。交给 GC。
                baseBitmap = bmp
                preview = bmp
                active = true
                // 入缓存(sourceUri 可能已被下一次 start 改写,用快照)
                val uriNow = sourceUri
                if (uriNow != null) {
                    previewCache[previewCacheKey(uriNow, HncsPrefs.look(context))] = bmp
                }
            }.onFailure { e ->
                android.util.Log.e("HncsViewer", "process failed", e)
                phase = null
                lastError = e.message ?: e.javaClass.simpleName
            }
        }
    }

    /** 恢复原图（主图回原 uri，零重载）。位图不手动 recycle（见 onSuccess 注释）。 */
    fun restore() {
        job?.cancel()
        active = false
        preview = null
        baseBitmap = null
        phase = null
        comparing = false
    }

    /** 翻页/关闭查看器时调用：复位全部状态（与 ViewerLutViewModel 同纪律）。 */
    fun reset() {
        restore()
        processing = false
        phase = null
        lastError = null
        previewCache.clear()
    }

    /** UI 消费一次错误后清除（lastError 为 private set，外部经此方法置空）。 */
    fun clearError() {
        lastError = null
    }

    /**
     * 保存成片 = 全分辨率导出:RAW 走 native 解码直写 Bitmap(50MP 级);
     * 常规照片走 BitmapFactory(长边 8192 保护)→ 全幅 Lab 管线 → JPEG q100
     * 入 Pictures/GalleryAI,EXIF 继承源片。预览仍是 2400px(processInternal),
     * 导出与预览同契约同管线,仅分辨率不同。
     */
    fun save(onDone: (Boolean) -> Unit) {
        val uri = sourceUri
        val kind = sourceKind
        if (uri == null || kind == null || saving) {
            onDone(false)
            return
        }
        saving = true
        phase = "导出中(全分辨率，约 1-2 分钟)…"
        job?.cancel()
        job = viewModelScope.launch {
            val ok = runCatching {
                withContext(Dispatchers.IO) {
                    org.opencv.android.OpenCVLoader.initLocal()
                    val isRaster = kind == HncsSource.Kind.RASTER
                    // 零拷贝可行?只有 RASTER 且本次 stage 序列不含 sat_pre 时才能走平面路径
                    // (sat_pre 的语义在 BGR 域,平面里已经没有 BGR 了)。
                    val usePlanes = isRaster && !stagesMayContainSatPre()
                    val t0 = android.os.SystemClock.elapsedRealtime()

                    // ---- 入口 A:RASTER 零拷贝(直锁 Bitmap → Lab 四平面) ----
                    // 省掉 RGBA 中间 Mat / BGR Mat / Lab Mat / split 四次全图分配。
                    val outMat: org.opencv.core.Mat
                    val gmReady: android.graphics.Gainmap?
                    val outW: Int
                    val outH: Int
                    if (usePlanes) {
                        val planes = HncsSource.decodeFullToPlanes(context, uri)
                            ?: throw IllegalStateException("零拷贝解码失败(RASTER)")
                        outW = planes.width
                        outH = planes.height
                        val gm = planes.gainmap?.let { HncsGainmapHelper.ensureMutableContents(it) }
                        val decision = resolveStages(null, planes.l8, isRaster, outW, outH)
                        android.util.Log.i("HncsViewer", "${decision.log} (export/planes)")
                        gmReady = gm?.let {
                            HncsGainmapHelper.fitContents(it, outW, outH, outW, outH)
                        }
                        outMat = HncsPipeline.applyLabPlanes(
                            planes.l8, planes.a8, planes.b8, planes.origL8,
                            decision.stages, isRaster, gmReady,
                        )
                        android.util.Log.i(
                            "HncsViewer",
                            "export planes ${outW}x${outH} isP3=${planes.isDisplayP3} " +
                                "in ${android.os.SystemClock.elapsedRealtime() - t0}ms",
                        )
                    } else {
                        // ---- 入口 B:BGR(RAW,或含 sat_pre 的 RASTER spec) ----
                        // 1. 全分辨率解码(RAW=native 直写位图;RASTER=采样+EXIF 转正)
                        val full = HncsSource.decodeFull(context, uri, kind)
                            ?: throw IllegalStateException("全分辨率解码失败(${kind.name})")
                        // Ultra HDR(2026-11-07 vc173):源图若是 JPEG_R,解出的 Bitmap 上挂着
                        // Gainmap。必须先取出并换成可变副本(native 要原地改写像素),
                        // 再转 Mat —— full.recycle() 不会连带回收 Gainmap 的内容位图,
                        // 但引用必须提前持有。
                        val srcW = full.width
                        val srcH = full.height
                        val srcGainmap = HncsGainmapHelper.gainmapOf(full)
                        val gm = srcGainmap?.let { HncsGainmapHelper.ensureMutableContents(it) }
                        // 2. 全幅 HNCS 管线(模式按设置:faithful=静态 JSON,adaptive=场景自适应;
                        //    与预览同一决策函数,直接在全图算分位数)
                        val bgr = HncsPipeline.rgbaBitmapToBgrMat(full)
                        full.recycle()
                        outW = bgr.cols()
                        outH = bgr.rows()
                        val decision = resolveStages(bgr, null, isRaster, outW, outH)
                        android.util.Log.i("HncsViewer", "${decision.log} (export)")
                        gmReady = gm?.let {
                            HncsGainmapHelper.fitContents(it, srcW, srcH, outW, outH)
                        }
                        outMat = HncsPipeline.apply(bgr, decision.stages, isRaster, gmReady)
                        bgr.release()
                    }

                    val final = HncsPipeline.bgrMatToBitmap(outMat)
                    outMat.release()
                    // 3. 挂回(重构后的)Gainmap,让 compress 写出 Ultra HDR(JPEG_R)
                    if (gmReady != null) {
                        val attached = runCatching { final.setGainmap(gmReady) }.isSuccess
                        android.util.Log.i(
                            "HncsViewer",
                            "gainmap attach=$attached hasGainmap=${final.hasGainmap()}",
                        )
                    }
                    // 4. 导出 + EXIF
                    val name = "galleryai_hncs_${System.currentTimeMillis()}.jpg"
                    val w = final.width
                    val h = final.height
                    val saved = ImageUtils.saveBitmap(
                        context, final, name, Bitmap.CompressFormat.JPEG,
                    )
                    if (saved != null) {
                        ImageUtils.inheritExif(context, uri, saved, w, h)
                        // EXIF 重写是 JPEG_R 最可能被毁的一步(旧版 ExifInterface 会截断
                        // EOI 之后的副图 / 不更新 MPF 偏移)。这里做一次落盘回读取证,
                        // 只解码 1/8 尺寸,代价约 1~2MB。
                        val survived = runCatching {
                            context.contentResolver.openInputStream(saved)?.use { ins ->
                                val o = android.graphics.BitmapFactory.Options().apply {
                                    inSampleSize = 8
                                }
                                android.graphics.BitmapFactory.decodeStream(ins, null, o)
                                    ?.hasGainmap() ?: false
                            } ?: false
                        }.getOrDefault(false)
                        android.util.Log.i("HncsViewer", "hdr survival after exif=$survived")
                    }
                    final.recycle()
                    android.util.Log.i(
                        "HncsViewer",
                        "export done ${w}x${h} size=${saved != null}",
                    )
                    saved != null
                }
            }.onFailure { e ->
                android.util.Log.e("HncsViewer", "save failed", e)
            }.getOrDefault(false)
            saving = false
            phase = null
            onDone(ok)
        }
    }

    /** 管线模式决策结果:stages + 日志行(两种模式各自的诊断信息)。 */
    private class StageDecision(val stages: List<HncsPipeline.Stage>, val log: String)

    /**
     * 按设置解析本次处理的 stage 序列(处理开始时读一次 [HncsPrefs] 快照):
     * look —— RAW 风格(2026-09-28 多品牌扩容):默认 hasselblad_hncs;非哈苏 look
     *         走该 look 的静态 JSON(adaptive 适配层仅哈苏校准,自动回退,日志注明)。
     * faithful —— HNCS 原始方案:纯静态 pipeline JSON,跳过百分位统计;hifi 关闭时
     *             为位级对拍闭环路径,hifi 开启时 JSON 折叠 FloatTone(三段/两段)。
     * adaptive —— 调优方案(默认,仅哈苏 look):buildAdaptiveStages 场景自适应
     *             (日间渐退 + 暗场提升 + ChromaComp 彩度补偿)。
     *             统计源 = [HncsPipeline.canonicalProxyL](长边 2400)，预览与导出同源
     *             (2026-11-06 B2)，不再各算各的直方图。
     * hifi —— 浮点画质开关:两种模式通用,L 通道浮点链消除色带环。
     */
    private fun resolveStages(bgr: Mat, isRaster: Boolean): StageDecision =
        resolveStages(bgr, null, isRaster, bgr.cols(), bgr.rows())

    /** 本次 stage 序列是否可能含 sat_pre(决定能否走零拷贝平面入口)。 */
    private fun stagesMayContainSatPre(): Boolean {
        val lookId = HncsPrefs.look(context)
        val adaptive = HncsPrefs.mode(context) != HncsPrefs.MODE_FAITHFUL &&
            lookId == HncsPipeline.DEFAULT_LOOK
        // adaptive 路径由 buildAdaptiveStages 生成,永远不含 sat_pre;其余走静态 JSON
        if (adaptive) return false
        return HncsPipeline.loadSpecs(context)[lookId]?.stages?.any {
            it is HncsPipeline.Stage.SatPre
        } == true
    }

    /**
     * [bgr] 与 [l8] 二选一:前者是 BGR 入口(RAW / 含 sat_pre 的 RASTER),
     * 后者是零拷贝入口已经拆好的 L 平面(统计可直接在平面上做,不必再经 BGR→Lab)。
     */
    private fun resolveStages(
        bgr: Mat?,
        l8: Mat?,
        isRaster: Boolean,
        fullW: Int,
        fullH: Int,
    ): StageDecision {
        val hifi = HncsPrefs.hifi(context)
        val lookId = HncsPrefs.look(context)
        val isHasselblad = lookId == HncsPipeline.DEFAULT_LOOK
        val faithful = HncsPrefs.mode(context) == HncsPrefs.MODE_FAITHFUL
        return if (faithful || !isHasselblad) {
            val spec = HncsPipeline.loadSpecs(context)[lookId]
                ?: throw IllegalStateException("管线 JSON 缺失：$lookId")
            val stages = if (hifi) HncsPipeline.buildFaithfulHifiStages(spec.stages) else spec.stages
            val prefix = when {
                faithful -> if (hifi) "faithful-hifi: " else "faithful: "
                else -> "adaptive-静态回退(适配层仅哈苏校准): "
            }
            val suffix = when {
                !faithful -> ""
                hifi -> " (浮点折叠)"
                else -> " (静态 JSON)"
            }
            StageDecision(
                stages,
                "$prefix look=${spec.name} stages=${stages.size}$suffix",
            )
        } else {
            // 场景统计统一在「长边 2400 基准代理图」上做(2026-11-06 B2)：
            // 预览本来就是 2400 → 代理 == 自身统计，决策与旧版逐位相同(预览输出不变)；
            // 导出是 50MP → 不再用全幅直方图，gamma/clip/lift 与预览必然一致。
            // 旧实现在两条路上各自统计，同一张 RAW 会得出两套参数——这是「预览好看、
            // 导出翻车(或反之)」的真因，不是 CLAHE 网格差异。
            val proxyL = if (l8 != null) {
                HncsPipeline.canonicalProxyLOfL(l8)
            } else {
                HncsPipeline.canonicalProxyL(requireNotNull(bgr) { "bgr 与 l8 至少给一个" })
            }
            val p50 = HncsPipeline.percentileLOfL(proxyL, 0.5f)
            val p75 = HncsPipeline.percentileLOfL(proxyL, 0.75f)
            val proxyW = proxyL.cols()
            val proxyH = proxyL.rows()
            proxyL.release()
            val stages = HncsPipeline.buildAdaptiveStages(p50, p75, hifi, isRaster)
            StageDecision(
                stages,
                (if (hifi) "adaptive-hifi: " else "adaptive: ") + "look=$lookId " +
                    "p50L=$p50 p75L=$p75 " +
                    "lift=${"%.2f".format(HncsPipeline.darkLiftGamma(p50))} " +
                    "isRaster=$isRaster " +
                    "stages=${stages.size} " +
                    "stats=${proxyW}x$proxyH(${fullW}x$fullH)",
            )
        }

    }

    /** 解码 → 管线，全程 IO 线程。缓存文件治理在 [HncsSource](唯一名+必删)。 */
    private fun processInternal(uri: Uri, kind: HncsSource.Kind): Bitmap {
        val t0 = android.os.SystemClock.elapsedRealtime()
        // OpenCV 本地库幂等初始化(GalleryAI 首个 OpenCV 消费点)
        org.opencv.android.OpenCVLoader.initLocal()
        // 1. 统一解码:RAW=libraw(native 降采样长边 2400,与 PC 基准链路一致);
        //    RASTER=BitmapFactory 采样 + EXIF 转正 + 不透明化
        phase = "解码中(${if (kind == HncsSource.Kind.RAW) "RAW" else "照片"})…"
        val dims = IntArray(2)
        val rgba = HncsSource.decodeScaled(context, uri, kind, 2400, dims)
            ?: throw IllegalStateException("解码失败(kind=${kind.name};RAW 家族依赖 LibRaw 解码器)")
        // 2. RGBA → BGR Mat → HNCS 管线(模式按设置) → Bitmap
        val bgr = HncsPipeline.rgbaBytesToBgrMat(rgba, dims[0], dims[1])
        val decision = resolveStages(bgr, kind == HncsSource.Kind.RASTER)
        android.util.Log.i("HncsViewer", decision.log)
        phase = "管线处理中…"
        // 预览只展示 SDR 基础层,Gainmap 不参与(故不传)——HDR 保真只作用于导出。
        val outMat = HncsPipeline.apply(bgr, decision.stages, kind == HncsSource.Kind.RASTER)
        val bmp = HncsPipeline.bgrMatToBitmap(outMat)
        bgr.release()
        outMat.release()
        phase = null
        lastElapsedMs = android.os.SystemClock.elapsedRealtime() - t0
        android.util.Log.i("HncsViewer", "e2e done ${dims[0]}x${dims[1]} in ${lastElapsedMs}ms")
        return bmp
    }
}
