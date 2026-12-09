package com.galleryai.composition.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galleryai.composition.model.CompositionScore
import com.galleryai.composition.engine.CompositionRules
import com.galleryai.composition.util.ImageUtils
import com.galleryai.composition.util.rethrowIfCancellation
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class CropViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val compositionRules: CompositionRules,
    private val nimaScorer: com.galleryai.composition.engine.NimaScorer,
    private val session: com.galleryai.composition.engine.CompositionSession,
    private val adoptionEventDao: com.galleryai.composition.data.AdoptionEventDao,
    private val lutAssets: com.galleryai.composition.engine.lut.LutAssets,
    private val lutLibrary: com.galleryai.composition.engine.lut.LutLibraryManager,
    private val advisor: com.galleryai.composition.engine.CompositionAdvisor,
    private val personalPreferenceStore: com.galleryai.composition.ranking.PersonalPreferenceStore,
) : ViewModel() {

    var bitmap by mutableStateOf<Bitmap?>(null)
        private set
    var currentScore by mutableStateOf(CompositionScore())
        private set

    // ---- LUT 色彩通道(S6/S7):裁剪页选 LUT + 强度,导出时应用 ----
    /** 当前推荐列表:初值 = 分析会话产物;裁剪框变化后在**裁剪区域统计**上重排
     *  (P1-2:裁掉大片天空等场景下原推荐失配的根治)。 */
    var lutRecommendations by mutableStateOf(
        session.current?.lutRecommendations.orEmpty()
    )
        private set

    /** 「全部影调」候选池(P1-3:裁剪页自选入口;与推荐同源,应用管理状态)。 */
    var allLutPool by mutableStateOf<List<com.galleryai.composition.engine.lut.LutProfile>>(emptyList())
        private set

    /** 无 LUT 原貌(「对比」按住时显示;displayBase ≤1024px,退位到全图)。 */
    val originalBase: Bitmap?
        get() = displayBase ?: bitmap

    /** 当前选中的 LUT 档案;null = 关闭(不应用)。 */
    var selectedProfile by mutableStateOf<com.galleryai.composition.engine.lut.LutProfile?>(null)
        private set
    val selectedLutId: String? get() = selectedProfile?.id

    /** 应用强度 0..1;0 = 位级不改动(导出与未启用 LUT 逐像素一致)。 */
    var lutStrength by mutableStateOf(0f)
        private set

    /** 全图色调预览小图(应用当前 LUT+强度;仅色彩示意,非裁剪区域精确预览)。 */
    var lutPreview by mutableStateOf<Bitmap?>(null)
        private set

    // ---- 画布实时预览(S6 体验补全):切换影调/拖强度时,主画布直接变色 ----
    /** 画布显示位图 = 显示基础图(≤1024px) 应用当前影调;未选/强度 0 即基础图。 */
    var displayBitmap by mutableStateOf<Bitmap?>(null)
        private set

    /** 显示基础图(无 LUT 原貌,≤1024px;导出仍是全分辨率,预览分辨率不影响成品)。 */
    private var displayBase: Bitmap? = null
    private var lutThumbBase: Bitmap? = null
    private val lutThumbCache = android.util.LruCache<Pair<String, Float>, Bitmap>(64)
    private val lutThumbDispatcher = Dispatchers.Default.limitedParallelism(2)
    private var lutJob: kotlinx.coroutines.Job? = null

    /** 切换影调/拖动强度后调度画布刷新(60ms 节流:滑杆高频回调合并成一次)。 */
    private fun scheduleCanvasPreview() {
        val base = displayBase ?: bitmap?.let { downscale(it, 1024) }?.also { displayBase = it } ?: return
        lutJob?.cancel()
        lutJob = viewModelScope.launch {
            kotlinx.coroutines.delay(60)
            val profile = selectedProfile
            val out = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                if (profile == null || lutStrength <= 0f) {
                    base   // 关闭/强度 0:画布回原貌
                } else {
                    val lut = lutAssets.get(profile)
                    try {
                        if (lut == null) base
                        else {
                            // copy 恒 mutable,setPixels 安全(immutable 坑见 applyLutForExport)
                            val outB = base.copy(Bitmap.Config.ARGB_8888, true)
                            val px = IntArray(outB.width * outB.height)
                            outB.getPixels(px, 0, outB.width, 0, 0, outB.width, outB.height)
                            com.galleryai.composition.engine.lut.LutApply.applyArgbInPlace(
                                px, lut, lutStrength
                            )
                            outB.setPixels(px, 0, outB.width, 0, 0, outB.width, outB.height)
                            outB
                        }
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        android.util.Log.e("CropVM", "canvas LUT preview failed", t)
                        base
                    }
                }
            }
            displayBitmap = out
        }
    }

    /** 选择/关闭 LUT。选择推荐位时强度自动设为该条的建议强度。 */
    fun selectLut(profile: com.galleryai.composition.engine.lut.LutProfile?, suggestedStrength: Float = -1f) {
        selectedProfile = profile
        lutStrength = if (profile == null) 0f
        else if (suggestedStrength >= 0f) suggestedStrength.coerceIn(0f, 1f) else lutStrength
        scheduleCanvasPreview()
        refreshLutPreview()
    }

    /** 调整强度(滑杆);LUT 未选时仅记录值。上限钳到所选影调的 maxStrength
     *  (重口味防线:用户手动拉满不得越过画像定标的安全上限)。 */
    fun updateLutStrength(v: Float) {
        val max = selectedProfile?.maxStrength ?: 1f
        lutStrength = v.coerceIn(0f, max)
        if (selectedProfile != null) {
            scheduleCanvasPreview()
            refreshLutPreview()
        }
    }

    /** 重新生成色调预览小图(长边 ≤256px,后台线程,毫秒级)。 */
    private fun refreshLutPreview() {
        val profile = selectedProfile
        val src = analysisBitmap
        viewModelScope.launch {
            if (profile == null || src == null) {
                lutPreview = null
                return@launch
            }
            val lut = lutAssets.get(profile) ?: run { lutPreview = null; return@launch }
            lutPreview = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val maxSide = maxOf(src.width, src.height)
                val f = if (maxSide > 256) 256f / maxSide else 1f
                val w = (src.width * f).toInt().coerceAtLeast(1)
                val h = (src.height * f).toInt().coerceAtLeast(1)
                val small0 = Bitmap.createScaledBitmap(src, w, h, true)
                // createScaledBitmap 在"尺寸未变"等情形会原样返回 immutable 源
                val small = if (small0.isMutable) small0
                else small0.copy(Bitmap.Config.ARGB_8888, true)
                val px = IntArray(w * h)
                small.getPixels(px, 0, w, 0, 0, w, h)
                com.galleryai.composition.engine.lut.LutApply.applyArgbInPlace(px, lut, lutStrength)
                small.setPixels(px, 0, w, 0, 0, w, h)
                small
            }
        }
    }

    /** 全部影调网格缩略图渲染（360px 长边并按 profileId+strength 缓存）。 */
    suspend fun loadLutThumbnail(
        profile: com.galleryai.composition.engine.lut.LutProfile,
        startStrength: Float,
    ): Bitmap? {
        val base = lutThumbBase ?: return null
        val amount = startStrength.coerceIn(0f, profile.maxStrength)
        val key = profile.id to amount
        lutThumbCache.get(key)?.let { return it }
        val lut = lutAssets.get(profile) ?: return null
        val rendered = withContext(lutThumbDispatcher) {
            runCatching {
                com.galleryai.composition.engine.lut.LutApply.applyToBitmap(base, lut, amount)
            }.getOrNull()
        } ?: return null
        if (lutThumbBase !== base) return null
        lutThumbCache.put(key, rendered)
        return rendered
    }

    /** 导出前应用选中的 LUT(S7)。t=0 或未选择时不触碰位图——位级一致约束。
     *  分条带应用(P0-1):整图缓冲 24MP≈96MB → 256px 行带 <3MB 峰值;
     *  含耗时日志(P0-3 基线);immutable 输入在 applyToBitmap 内统一 copy。
     *  任何异常降级为原图返回:保存永远不能因 LUT 崩掉。
     *  [p3] = 源图是 Display P3 宽色域:LUT 前后做 P3↔sRGB 矩阵变换(见 LutApply 口径)。 */
    private fun applyLutForExport(bmp: Bitmap, p3: Boolean = false): Bitmap {
        val profile = selectedProfile ?: return bmp
        if (lutStrength <= 0f) return bmp
        val lut = lutAssets.get(profile) ?: return bmp
        val t0 = android.os.SystemClock.elapsedRealtime()
        return try {
            val out = com.galleryai.composition.engine.lut.LutApply.applyToBitmap(bmp, lut, lutStrength, p3 = p3)
            android.util.Log.i(
                "CropVM",
                "lut apply: ${bmp.width}x${bmp.height} strength=$lutStrength " +
                    "${android.os.SystemClock.elapsedRealtime() - t0}ms"
            )
            out
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            android.util.Log.e("CropVM", "LUT 应用失败，按原图导出", t)
            bmp
        }
    }

    /** 首次真实评分是否已产出。默认 CompositionScore(技术=0.5 其余 0)只是占位,
     *  直接展示会让用户看到"总分 1、各项 0"的假分数(真机反馈),就绪前不显示。 */
    var scoreReady by mutableStateOf(false)
        private set

    /** M4:拖动中当前裁剪的实时 NIMA(与规则分合成"综合分随动")。 */
    var liveNima by mutableStateOf<Float?>(null)
        private set

    /**
     * 实时综合分,**与推荐胶囊同一口径的 0-100**。
     *
     * vc167 修:此前面板顶部自己算 `(0.5*live/10 + 0.5*composite) * 10` —— 量纲是 0-10、
     * 构图分未校准、NIMA 权重 50%,而旁边推荐胶囊走
     * [CompositionAdvisor.overallScore] 的 0-100(55% 权重 + S 曲线校准 +
     * NIMA 分段锚定)。两个数字描述同一件事却不可比,用户读成"68 被截断成 6"。
     * 现在统一到 advisor,量纲与算法都对齐;`live` 为空时退化为纯规则分。
     *
     * 注意:返回值仍可能**略不同于**某个推荐胶囊上的分数——胶囊是分析那一刻的
     * 静态快照,这里是对当前裁切框的实时重算。同量纲不等于必须相等。
     */
    fun liveOverall(): Int =
        advisor.overallScore(liveNima ?: 5f, currentScore, liveNima != null)

    /** 热力图(分析阶段产出),裁剪页叠加层渲染。 */
    val heatmap: FloatArray? get() = session.current?.heatmap

    /**
     * 本次分析的推荐构图方案(裁剪页「推荐构图」一栏的数据源)。
     *
     * 只认**同一张图**的快照:手动裁剪入口允许在没有分析的情况下进入,若此时
     * session 里还留着上一张图的快照,把它的裁切框标成"推荐"就是误导。
     * 手动裁剪但已经分析过本图时,照常给出方案——那正是用户想要的对比基准。
     */
    fun suggestionsFor(imageUri: String): List<com.galleryai.composition.model.CropSuggestion> =
        session.current
            ?.takeIf { it.imageUri == imageUri }
            ?.suggestions
            .orEmpty()

    /**
     * M5 拉直旋转角(顺时针,°)。框固定、画面转:0 = 不旋转;
     * 微调滑杆 ±30°,快捷按钮按 90° 累加,合计范围 -360..360。
     */
    var angle by mutableStateOf(0f)
        private set

    fun setRotation(degrees: Float) {
        angle = ((degrees % 360f) + 360f) % 360f   // 归一到 [0,360)
    }

    /**
     * 实时评分专用小图(长边 384,与 CompositionRules 内部上限一致)。
     * 评分所需的全部特征都是归一化的,任何分辨率结果一致;
     * 384px 上单次评分 ~几毫秒,而全尺寸位图(2048)每次要做 10MB 级
     * 位图拷贝 + 缩放——拖动时每秒 5 次的分配抖动引发 GC 停顿,
     * 表现为主线程卡顿,这是原实现的性能根因。
     */
    private var analysisBitmap: Bitmap? = null

    private data class CropRequest(
        val rect: RectF,
        val subjectX: Float,
        val subjectY: Float,
        val angle: Float,   // M5:评分时的旋转角(°)
    )

    private val cropRequests = MutableStateFlow<CropRequest?>(null)

    init {
        viewModelScope.launch {
            cropRequests
                .filterNotNull()
                .debounce(120)
                .collectLatest { req ->
                    // collectLatest:新请求到来即放弃在飞的旧评分——
                    // 只评最新裁剪框,任务不堆积,也不会发生过期结果覆盖新结果
                    var small = analysisBitmap ?: return@collectLatest
                    // M5:拉直旋转——先取"旋转等效图"(384px,毫秒级,按角度缓存),
                    // 主体中心/框/mask 同步旋转,与显示层所见即所得
                    if (kotlin.math.abs(req.angle) >= 0.05f) {
                        if (rotCacheAngle != req.angle || rotCacheBitmap == null) {
                            rotCacheBitmap?.recycle()
                            rotCacheBitmap =
                                com.galleryai.composition.util.ImageUtils.rotateScaleFill(small, req.angle)
                            rotCacheAngle = req.angle
                        }
                        small = rotCacheBitmap!!
                    }
                    // 取一次快照:整段实时评分用同一份主体/mask/朝向
                    val snap = session.current
                    var sx = req.subjectX
                    var sy = req.subjectY
                    var bbox = snap?.subjectBBox
                    var mask = snap?.mask
                    var faceBox = snap?.faceBox
                    if (kotlin.math.abs(req.angle) >= 0.05f) {
                        val (rx, ry) = com.galleryai.composition.engine.RotationMath.rotatePointNorm(
                            req.subjectX, req.subjectY, req.angle,
                            small.width.toFloat(), small.height.toFloat(),
                        )
                        sx = rx; sy = ry
                        bbox = bbox?.let { b ->
                            val r = com.galleryai.composition.engine.RotationMath.rotateRectNorm(
                                b.left, b.top, b.right, b.bottom, req.angle,
                                small.width.toFloat(), small.height.toFloat(),
                            )
                            RectF(r[0], r[1], r[2], r[3])
                        }
                        // M6:主脸框同步旋转(角度 ≤30°,朝向不变)
                        faceBox = faceBox?.let { b ->
                            val r = com.galleryai.composition.engine.RotationMath.rotateRectNorm(
                                b.left, b.top, b.right, b.bottom, req.angle,
                                small.width.toFloat(), small.height.toFloat(),
                            )
                            RectF(r[0], r[1], r[2], r[3])
                        }
                        mask = mask?.let {
                            com.galleryai.composition.engine.RotationMath.rotateMask(it, snap?.maskSize ?: 0, req.angle)
                        }
                    }
                    currentScore = withContext(Dispatchers.Default) {
                        // P1/Q5:裁剪实时评分同样使用分析阶段得出的主体框与 mask
                        compositionRules.scoreWithCrop(
                            small, req.rect, sx, sy,
                            bbox, mask, snap?.maskSize ?: 0,
                            faceBox, snap?.faceDir ?: 0,
                        )
                    }
                    scoreReady = true
                    // M4:实时 NIMA——从(旋转后的)384 分析图裁出当前框直接推理
                    liveNima = withContext(Dispatchers.Default) {
                        val bmp = small
                        try {
                            val r = req.rect
                            val cx = (r.left * bmp.width).toInt().coerceIn(0, bmp.width - 2)
                            val cy = (r.top * bmp.height).toInt().coerceIn(0, bmp.height - 2)
                            val cw = ((r.right - r.left) * bmp.width).toInt().coerceIn(1, bmp.width - cx)
                            val ch = ((r.bottom - r.top) * bmp.height).toInt().coerceIn(1, bmp.height - cy)
                            val cropped = Bitmap.createBitmap(bmp, cx, cy, cw, ch)
                            val s = nimaScorer.score(cropped)
                            if (cropped !== bmp) cropped.recycle()
                            s
                        } catch (t: Throwable) {
                            t.rethrowIfCancellation()
                            null
                        }
                    }

                    // P1-2:裁剪区域统计重排(评分后 400ms 防抖,拖框停止才触发;
                    // 裁掉大片天空等场景下,原"全幅统计"的推荐会失配)
                    if (session.current?.lutRecommendations.orEmpty().isNotEmpty()) {
                        kotlinx.coroutines.delay(400)
                        rerankForCrop(small, req.rect)
                    }
                }
        }
    }

    /** P1-2:裁剪区域重排——用裁剪框内像素的统计(而非分析时全幅统计)重算推荐。
     *  无重评 delta(排序纯 match,算力友好);极小区域跳过;候选池与 manager 同源
     *  (管理状态/采纳率权重照常生效)。失败静默保留原推荐。 */
    private suspend fun rerankForCrop(source: Bitmap, rect: RectF) {
        if (rect.width() < 0.06f || rect.height() < 0.06f) return
        runCatching {
            withContext(Dispatchers.Default) {
                val cropped = com.galleryai.composition.util.ImageUtils.cropBitmap(
                    source, rect.left, rect.top, rect.right, rect.bottom
                )
                val px = IntArray(cropped.width * cropped.height)
                cropped.getPixels(px, 0, cropped.width, 0, 0, cropped.width, cropped.height)
                val stats = com.galleryai.composition.engine.lut.ColorStatsCalculator
                    .computeFromArgb(px, cropped.width, cropped.height)
                val pool = lutLibrary.recommendPool()
                if (pool.isEmpty()) {
                    if (cropped !== source) cropped.recycle()
                    return@withContext
                }
                val reranked = com.galleryai.composition.engine.lut.LutRecommender().recommend(
                    stats,
                    com.galleryai.composition.engine.SceneType.GENERAL,
                    profiles = pool,
                    lutOf = { lutAssets.get(it) },
                )
                if (reranked.isNotEmpty()) lutRecommendations = reranked
                if (cropped !== source) cropped.recycle()
            }
        }.onFailure { t ->
            if (t is kotlinx.coroutines.CancellationException) throw t
            android.util.Log.w("CropVM", "crop rerank failed: ${t.message}")
        }
    }

    /** 源图 uri:保存时按源格式选择 PNG(无损)/JPEG。 */
    private var sourceUri: Uri? = null

    /** 分析小图就绪前收到的评分请求——加载完成后补发,避免大图首入页面时
     *  CropScreen 的 100ms 延迟请求被静默丢弃、评分永远停在默认占位值。 */
    private var pendingRequest: CropRequest? = null

    /** 旋转等效图缓存(M5):按角度缓存 384px 旋转结果,换图时失效。 */
    private var rotCacheAngle = Float.NaN
    private var rotCacheBitmap: Bitmap? = null

    fun loadBitmap(uri: Uri, initialLutId: String? = null) {
        sourceUri = uri
        lowResNotice = null   // 换图清掉上一张的低清提示
        viewModelScope.launch {
            // 全部影调池(P1-3 自选入口;与推荐同源)
            runCatching { allLutPool = lutLibrary.recommendPool() }
            val full = withContext(Dispatchers.IO) { ImageUtils.loadBitmap(context, uri) }
            bitmap = full
            displayBase = full?.let { withContext(Dispatchers.Default) { downscale(it, 1024) } }
            lutThumbBase = full?.let {
                withContext(Dispatchers.Default) { downscale(it, 360).copy(Bitmap.Config.ARGB_8888, false) }
            }
            lutThumbCache.evictAll()
            displayBitmap = displayBase
            analysisBitmap = full?.let {
                withContext(Dispatchers.Default) { downscale(it, 384) }
            }
            // 换图:旋转缓存作废
            rotCacheBitmap?.recycle()
            rotCacheBitmap = null
            rotCacheAngle = Float.NaN
            // 小图就绪:补发加载期间被挂起的评分请求
            pendingRequest?.let { pendingRequest = null; cropRequests.value = it }
            // Phase 4.2 意图×影调联动预选：若入口携带协同 LUT 且用户尚未手动改动，自动预选对应影调
            if (!initialLutId.isNullOrBlank() && selectedProfile == null) {
                val matchedRec = lutRecommendations.firstOrNull { it.profile.id == initialLutId }
                if (matchedRec != null) {
                    selectLut(matchedRec.profile, matchedRec.strength)
                } else {
                    allLutPool.firstOrNull { it.id == initialLutId }?.let { profile ->
                        selectLut(profile, profile.defaultStrength)
                    }
                }
            }
        }
    }

    fun updateScore(
        left: Float, top: Float, right: Float, bottom: Float,
        subjectX: Float, subjectY: Float,
        rotationDegrees: Float = 0f,
    ) {
        val req = CropRequest(
            RectF(left, top, right, bottom),
            subjectX.coerceIn(0f, 1f),
            subjectY.coerceIn(0f, 1f),
            rotationDegrees,
        )
        if (analysisBitmap == null) {
            pendingRequest = req   // 大图未加载完,挂起而不是丢弃
            return
        }
        cropRequests.value = req
    }

    /** 保存中:✓ 按钮转圈并防双击。保存含 24MP 级区域解码 + LUT 全图像素变换,
     *  此前在主线程直跑,大照片冻结数秒——用户感知即"对号没反应"。 */
    var saving by mutableStateOf(false)
        private set

    /** 导出低清提示(小成片防线):源图本身分辨率不足时,保存后明示原因,
     *  避免"像是用了预览图导出"的误会(2026-09-20 用户反馈 784×441 成片)。
     *  由 VM 在主线程直接 Toast——保存成功即导航离页,Compose 侧提示会随组合销毁丢失。 */
    var lowResNotice by mutableStateOf<String?>(null)
        private set

    /** 导出完成后按"源图尺寸 × 裁切占比"自查成片分辨率,异常即提示。
     *  规则:① 源图长边 ≤1280(聊天图/截图常见)= 源图有限,如实告知;
     *  ② 成片长边 < 期望的 60%(inSampleSize 2 的幂降采样最多到 50%,0.6 阈值
     *  不误伤)= 管线异常,提示用户反馈并附日志。 */
    private fun notifyLowResIfNeeded(
        src: Uri, outW: Int, outH: Int,
        l: Float, t: Float, r: Float, b: Float,
    ) {
        try {
            val dim = ImageUtils.sourceDimensions(context, src) ?: return
            // 文件坐标 → 显示坐标:EXIF 未归一时宽高互换(区域解码路径要求归一,
            // 回退路径 loadBitmap 内部已 rotateIfNeeded)
            val normal = ImageUtils.exifNormal(context, src)
            val ew = if (normal) dim[0] else dim[1]
            val eh = if (normal) dim[1] else dim[0]
            val expectW = ((r - l) * ew).toInt().coerceAtLeast(1)
            val expectH = ((b - t) * eh).toInt().coerceAtLeast(1)
            val srcMax = maxOf(ew, eh)
            val outMax = maxOf(outW, outH)
            val expectMax = maxOf(expectW, expectH)
            val notice = when {
                srcMax <= 1280 ->
                    "源图分辨率仅 ${ew}×${eh}，成片 ${outW}×${outH}——导出不放大原图，非预览图问题"
                outMax < expectMax * 0.6f ->
                    "成片 ${outW}×${outH} 低于期望 ${expectW}×${expectH}，请反馈(日志已记录)"
                else -> null
            }
            if (notice != null) {
                android.util.Log.w("CropVM", "low-res export: src=${ew}x${eh} " +
                    "expect=${expectW}x${expectH} out=${outW}x${outH}")
                lowResNotice = notice
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(context, notice, android.widget.Toast.LENGTH_LONG).show()
                }
            }
        } catch (t: Throwable) {
            android.util.Log.w("CropVM", "low-res check failed: ${t.message}")
        }
    }

    /** 异步保存:工作在 IO 线程,回调回到主线程;保存中忽略重复点击。 */
    fun saveCroppedAsync(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        onSaved: (Uri?) -> Unit,
    ) {
        if (saving) return
        saving = true
        viewModelScope.launch {
            val uri = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                saveCropped(left, top, right, bottom)
            }
            saving = false
            onSaved(uri)
        }
    }

    fun saveCropped(left: Float, top: Float, right: Float, bottom: Float): Uri? {
        val src = sourceUri
        // 导出参数日志(ΔE 对拍/复现的唯一凭据:源 + 框 + 旋转 + 影调选择)
        android.util.Log.i(
            "CropVM",
            "export: src=$src rect=[$left,$top,$right,$bottom] rot=$angle " +
                "lut=${selectedProfile?.id ?: "off"} strength=$lutStrength"
        )
        // 按源图格式保存:PNG 源保留透明通道无损输出,其余 JPEG 98
        val isPng = src?.let { context.contentResolver.getType(it) } == "image/png"
        val name = "galleryai_${System.currentTimeMillis()}.${if (isPng) "png" else "jpg"}"
        val format = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG

        // ── 首选:BitmapRegionDecoder 只解码裁切区域(原始分辨率) ──────────
        // 旧实现"全图降采样(4096 上限)后再裁切":50MP 裁 70% 只剩 ~2MP(实测
        // 2867×2150,用户反馈"裁切后内存大幅降低")。区域解码让结果分辨率 =
        // 原图 × 裁切占比(50MP 裁 70% ≈ 24MP),且内存只占裁切区域(≤24MP≈96MB)。
        // 条件:无拉直角度 + EXIF 已归一(此时文件坐标系与显示坐标系一致)。
        if (src != null && kotlin.math.abs(angle) < 0.05f &&
            ImageUtils.exifNormal(context, src)
        ) {
            // 宽色域判定(P3 导出):区域解码保持 P3 + LUT 前后色域矩阵变换;
            // 旋转几何在 sRGB 域,回退路径(下方)保持 p3=false 不变
            val p3 = ImageUtils.isWideGamutP3(context, src, context.contentResolver.getType(src))
            val region = ImageUtils.decodeRegion(context, src, left, top, right, bottom, p3 = p3)
            if (region != null) {
                // S7:导出应用选中的 LUT(未选/强度 0 时不触碰,位级一致)
                val out = applyLutForExport(region, p3)
                // HDR 保留:裁切区域对应的 gainmap 子区域迁移(仅无旋转路径;旋转路径
                // 像素与增益层错位,宁缺勿歪)。LUT 在主图像素上做,gainmap 挂到 out 不受影响
                ImageUtils.attachCroppedGainmap(context, src, out, left, top, right, bottom)
                val outW = out.width
                val outH = out.height
                // HDR 状态必须在 recycle 前取值:Bitmap.hasGainmap() 首行 checkRecycled,
                // 对已回收位图求值会抛 IllegalStateException(QA 复现的崩溃级缺陷)
                val hdr = out.hasGainmap()
                val saved = ImageUtils.saveBitmap(context, out, name, format)
                // EXIF 继承(小米同款):拍摄时间/机型/参数/GPS 等随片保留,
                // 方向与宽高按导出结果覆写;失败静默(不影响保存结果)
                if (saved != null) {
                    ImageUtils.inheritExif(context, src, saved, outW, outH)
                }
                // 导出体积观测(P0-3):读 MediaStore _size,排查"成片体积偏小"
                val sz = saved?.let { ImageUtils.fileSizeOf(context, it) } ?: -1L
                // 保存完成即可释放位图(尺寸已留存,日志与自查不再触碰位图)
                region.recycle()
                if (out !== region) out.recycle()
                // 成品分辨率自查(小成片防线):两条路径都要有 export done 日志,
                // 此前区域路径无尺寸日志,排查 784×441 时是盲区
                android.util.Log.i(
                    "CropVM",
                    "export done(region): ${outW}x${outH} file=$name " +
                        "size=${if (sz >= 0) "${sz / 1024}KB" else "unknown"} " +
                        "hdr=$hdr saved=${saved != null} p3=$p3"
                )
                if (saved != null) {
                    notifyLowResIfNeeded(src, outW, outH, left, top, right, bottom)
                    recordAdoption(src, left, top, right, bottom)
                    return saved
                }
            }
            // 区域解码失败 → 落到下面的全图回退路径
        }

        // ── 回退:全图降采样(有拉直角度 / EXIF 旋转 / 区域解码不可用) ──────
        // 上限由 4096 提到 5120(20MP,解码峰值 ~80MB):虽仍受降采样限制,
        // 但已显著高于旧值;此路径只覆盖少数场景(拉直/EXIF 旋转)。
        val bmp0 = if (src != null) {
            ImageUtils.loadBitmap(context, src, maxSize = 5120)
                ?: bitmap
        } else {
            bitmap
        } ?: return null
        // 保存时先做与裁剪页预览同口径的"旋转+铺满",再按归一化框裁切
        val bmp = if (kotlin.math.abs(angle) >= 0.05f)
            ImageUtils.rotateScaleFill(bmp0, angle) else bmp0
        val cropped = ImageUtils.cropBitmap(bmp, left, top, right, bottom)
        // S7:回退路径同样应用 LUT(未选/强度 0 时返回原实例)
        val out = applyLutForExport(cropped)
        // 高分辨率中间位图立即释放(身份去重:createBitmap 全帧裁剪可能返回原实例,
        // LUT immutable 情形又会换新副本——互相 !== 的才回收;out 是保存对象不回收)
        if (bmp0 !== out && bmp0 !== bmp) bmp0.recycle()
        if (bmp !== out && bmp !== bmp0) bmp.recycle()
        if (cropped !== out && cropped !== bmp && cropped !== bmp0) cropped.recycle()
        val saved = ImageUtils.saveBitmap(context, out, name, format)
        // EXIF 继承(小米同款):拍摄时间/机型/参数/GPS 等随片保留,
        // 方向与宽高按导出结果覆写;失败静默(不影响保存结果)
        if (saved != null && src != null) {
            ImageUtils.inheritExif(context, src, saved, out.width, out.height)
        }
        // 导出体积观测(P0-3):读 MediaStore _size,排查"成片体积偏小"
        val sz = saved?.let { ImageUtils.fileSizeOf(context, it) } ?: -1L
        // 成品分辨率自查:远小于"裁切区域应有分辨率"时大声记录(小成片问题排查)
        // 回退路径(有旋转/EXIF 旋转/区域解码失败)不做宽色域:旋转几何在 sRGB 域,p3=false
        android.util.Log.i(
            "CropVM",
            "export done: ${out.width}x${out.height} file=$name " +
                "size=${if (sz >= 0) "${sz / 1024}KB" else "unknown"} saved=${saved != null} p3=false"
        )
        // A1 采纳闭环:保存成功才算采纳(用户可能进裁剪页又放弃),异步入库不阻塞返回
        if (saved != null && sourceUri != null) {
            notifyLowResIfNeeded(sourceUri!!, out.width, out.height, left, top, right, bottom)
            recordAdoption(sourceUri!!, left, top, right, bottom)
        }
        return saved
    }

    /**
     * 采纳事件入库:按"角度一致 + 框相近"匹配最近一次分析的建议列表——
     * 命中 → source=local/ai 且带建议元数据;未命中 → source=manual(用户手调)。
     * 匹配容差 0.08:用户微调后保存仍算"采纳了该建议"(modified 标记区分原样/微调)。
     */
    private fun recordAdoption(uri: Uri, l: Float, t: Float, r: Float, b: Float) {
        val savedRect = RectF(l, t, r, b)
        val matched = session.current?.suggestions.orEmpty().firstOrNull { s ->
            angleDelta(s.rotationDegrees, angle) < 0.6f &&
                kotlin.math.abs(s.cropRect.left - l) < 0.08f &&
                kotlin.math.abs(s.cropRect.top - t) < 0.08f &&
                kotlin.math.abs(s.cropRect.right - r) < 0.08f &&
                kotlin.math.abs(s.cropRect.bottom - b) < 0.08f
        }
        val unmodified = matched?.let { m ->
            kotlin.math.abs(m.cropRect.left - l) < 0.02f &&
                kotlin.math.abs(m.cropRect.top - t) < 0.02f &&
                kotlin.math.abs(m.cropRect.right - r) < 0.02f &&
                kotlin.math.abs(m.cropRect.bottom - b) < 0.02f
        } ?: false
        viewModelScope.launch {
            try {
                adoptionEventDao.insert(
                    com.galleryai.composition.data.AdoptionEventEntity(
                        analysisId = session.current?.analysisEventId ?: -1L,
                        imageUri = uri.toString(),
                        source = matched?.source ?: "manual",
                        aspectLabel = matched?.aspectLabel.orEmpty(),
                        rotationDegrees = angle,
                        cropLeft = l, cropTop = t, cropRight = r, cropBottom = b,
                        nimaScore = matched?.nimaScore ?: 0f,
                        composite = matched?.compositionScore?.composite ?: 0f,
                        overallScore = matched?.overallScore ?: 0,
                        modified = if (matched != null) !unmodified else false,
                        // S8 埋点:保存时的影调选择
                        lutId = selectedProfile?.id,
                        lutStrength = if (selectedProfile != null) lutStrength else null,
                        savedAt = System.currentTimeMillis(),
                    )
                )
                // Phase 4 §5.4：离线偏好成对学习 (c^+ ≻ c^-)，纯本地 Bradley-Terry 更新
                val allSugs = session.current?.suggestions.orEmpty()
                if (allSugs.isNotEmpty()) {
                    val imgW = bitmap?.width ?: 1000
                    val imgH = bitmap?.height ?: 1000
                    val winAspect = com.galleryai.composition.engine.CropGeometry.pixelAspectRatio(
                        l, t, r, b, imgW, imgH
                    )
                    val winFeat = com.galleryai.composition.ranking.BradleyTerryModel.featureVector(
                        rect = com.galleryai.composition.api.NormalizedRect(l, t, r, b),
                        pixelAspect = winAspect,
                        rotationDegrees = angle,
                        score = currentScore,
                        intent = matched?.intent,
                    )
                    val losers = allSugs
                        .filter { it !== matched || !unmodified }
                        .map { s ->
                            val sr = s.cropRect
                            val lAspect = com.galleryai.composition.engine.CropGeometry.pixelAspectRatio(
                                sr.left, sr.top, sr.right, sr.bottom, imgW, imgH
                            )
                            com.galleryai.composition.ranking.BradleyTerryModel.featureVector(
                                rect = com.galleryai.composition.api.NormalizedRect(
                                    sr.left, sr.top, sr.right, sr.bottom
                                ),
                                pixelAspect = lAspect,
                                rotationDegrees = s.rotationDegrees,
                                score = s.compositionScore,
                                intent = s.intent,
                            )
                        }
                    val importance = if (matched == null || !unmodified) 2.0f else 1.0f
                    personalPreferenceStore.recordAdoptedPair(winFeat, losers, importance = importance)
                }
            } catch (e: Exception) {
                android.util.Log.w("CropVM", "adoption event insert failed: ${e.message}")
            }
        }
    }

    /** 两个角度的最小差(°):约定不同([0,360) vs [-180,180])统一到圆周比较。 */
    private fun angleDelta(a: Float, b: Float): Float {
        val d = kotlin.math.abs(((a - b) % 360f + 360f) % 360f)
        return minOf(d, 360f - d)
    }

    private fun downscale(bitmap: Bitmap, maxSide: Int): Bitmap {
        val current = maxOf(bitmap.width, bitmap.height)
        if (current <= maxSide) return bitmap
        val f = maxSide.toFloat() / current
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * f).toInt().coerceAtLeast(1),
            (bitmap.height * f).toInt().coerceAtLeast(1),
            true,
        )
    }
}
