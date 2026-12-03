package com.galleryai.viewmodel

import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galleryai.composition.engine.CompositionRules
import com.galleryai.composition.engine.SceneType
import com.galleryai.composition.engine.lut.LutApply
import com.galleryai.composition.engine.lut.LutAssets
import com.galleryai.composition.engine.lut.LutProfile
import com.galleryai.composition.engine.lut.LutRecommendation
import com.galleryai.composition.engine.lut.LutRecommendationService
import com.galleryai.hncs.HncsPipeline
import com.galleryai.composition.util.ImageUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.math.roundToInt

/**
 * 查看器「LUT 影调推荐」面板的状态载体(独立于裁剪页 CropViewModel):
 *
 * - 分析:当前照片 1024px 解码 → 一次全幅构图评分(作为重评 delta 的基线) →
 *   LutRecommendationService.recommend(统计→推荐→重评)。查看器路径没有主体/人脸
 *   先验,评分按"主体居中"兜底——推荐主要由色彩统计与 delta 驱动,可接受。
 * - 预览:1024px 全图应用当前 LUT+强度,60ms 节流(与裁剪页画布同模式);
 *   产物交给 PhotoViewerScreen 替换主图 model,关闭面板即恢复原图。
 * - 保存:全图应用 LUT 导出(不裁剪),按源格式 PNG/JPEG,埋点 source="viewer"。
 *   注:全幅导出的像素缓冲与裁剪导出同水平(P0-1 分条带治理后统一收益)。
 */
@HiltViewModel
class ViewerLutViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val lutService: LutRecommendationService,
    private val compositionRules: CompositionRules,
    private val lutAssets: LutAssets,
    private val library: com.galleryai.composition.engine.lut.LutLibraryManager,
    private val adoptionEventDao: com.galleryai.composition.data.AdoptionEventDao,
    private val visionEnhancer: com.galleryai.composition.ai.VisionEnhancer,
    private val visionCache: com.galleryai.composition.ai.VisionCache,
) : ViewModel() {

    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var recommendations by mutableStateOf<List<LutRecommendation>>(emptyList())
        private set

    /** AI 整图氛围一句话(方案 §6 说明条);null = 无 AI 建议。 */
    var aiMood by mutableStateOf<String?>(null)
        private set

    /** AI 对命中影调的一句话理由(id→why);选中项理由优先显示它。 */
    var aiWhy by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** AI 分析进行中(「AI 分析」按钮的 loading 态)。 */
    var aiLoading by mutableStateOf(false)
        private set

    /**
     * AI 分析失败提示(面板展示)。旧实现失败完全静默(enhance 降级 null →
     * return,UI 毫无变化)——用户感知就是"转完圈什么都没发生",判定"AI 失效"。
     * 现在降级/异常都落到这里;翻页/关面板的取消不算失败,不进此状态。
     */
    var aiError by mutableStateOf<String?>(null)
        private set

    /** 本张照片已完成过一次 AI 分析(含"无建议"结果)——按钮据此切换为可查看态。 */
    var aiAnalyzed by mutableStateOf(false)
        private set

    /**
     * 对比态(「按住对比原图」按钮):true 时主图显示原图而不是 LUT 预览,
     * 供用户与原图做 before/after 对照。松手即恢复。
     */
    var comparing by mutableStateOf(false)
        private set

    fun updateComparing(v: Boolean) {
        comparing = v
    }

    /** 「全部影调」页签候选池:影调库统一来源(内置+导入,应用管理状态)。 */
    var recommendationPool by mutableStateOf<List<LutProfile>>(emptyList())
        private set

    /** 当前选中影调;null = 未应用(原貌)。 */
    var selectedProfile by mutableStateOf<LutProfile?>(null)
        private set

    /** 应用强度 0..maxStrength。 */
    var strength by mutableStateOf(0f)
        private set

    /** 全图预览位图(应用当前影调后);null = 显示原 uri。 */
    var preview by mutableStateOf<Bitmap?>(null)
        private set

    var saving by mutableStateOf(false)
        private set

    private var sourceUri: Uri? = null
    private var baseBitmap: Bitmap? = null
    private var analysisJob: Job? = null
    private var previewJob: Job? = null
    private var thumbnailBase: Bitmap? = null
    private val thumbnailCache = LruCache<Pair<LutProfile, Float>, Bitmap>(24)
    private val thumbnailDispatcher = Dispatchers.Default.limitedParallelism(1)
    /**
     * HNCS look 输出缓存（快速路径，2026-09-28）：同一 look 对同一底图只算一次
     * 管线（Lab 转换 + CLAHE，开销大头），强度滑杆变化只做 mix。key = hncsLook 名；
     * baseBitmap 变化时由 [resetState] 失效并回收。
     */
    private var hncsLookCache: Pair<String, Bitmap>? = null
    /** AI 影调建议任务:翻页/关闭时取消(与 previewJob 同生命周期纪律)。 */
    private var aiJob: Job? = null
    /** 本地推荐用过的原图构图分:AI 到达后融合重跑需要同一口径。 */
    private var originalScore: com.galleryai.composition.model.CompositionScore? = null

    /** 面板打开:对当前照片跑一次推荐分析。同 uri 且已有结果则复用——
     *  但池子/管理状态必须刷新(影调库隐藏/权重变化要即时反映)。 */
    fun start(uri: Uri) {
        if (sourceUri == uri && (loading || recommendations.isNotEmpty() || error != null)) {
            viewModelScope.launch {
                recommendationPool = library.recommendPool()
                val ids = recommendationPool.map { it.id }.toSet()
                recommendations = recommendations.filter { it.profile.id in ids }
            }
            return
        }
        sourceUri = uri
        resetState()
        analyze()
    }

    /** 翻页/关闭:清选择与预览,保留分析结果(同 uri 重开面板免重算)。 */
    fun resetView() {
        previewJob?.cancel()
        selectedProfile = null
        strength = 0f
        preview = null
        comparing = false
        // AI 建议随视图重置:翻页后旧图的氛围/理由不得贴到新图
        aiJob?.cancel()
        aiMood = null
        aiWhy = emptyMap()
        aiAnalyzed = false
        aiError = null
    }

    private fun resetState() {
        analysisJob?.cancel()
        previewJob?.cancel()
        loading = false
        error = null
        recommendations = emptyList()
        selectedProfile = null
        strength = 0f
        preview = null
        comparing = false
        thumbnailBase = null
        thumbnailCache.evictAll()
        hncsLookCache?.second?.recycle()
        hncsLookCache = null
        baseBitmap?.let { if (it !== preview) it.recycle() }
        baseBitmap = null
    }

    private fun analyze() {
        val uri = sourceUri ?: return
        loading = true
        error = null
        analysisJob = viewModelScope.launch {
            runCatching {
                // 全部影调池:与推荐同源(应用管理状态)
                recommendationPool = library.recommendPool()
                val (bmp, sample) = withContext(Dispatchers.IO) {
                    // 预览底图按屏幕长边解码(封顶 4096)——旧值 1024 在全屏显示时
                    // 放大 2~3 倍,用户实测"选 LUT 后画面变糊"(2026-09-24 反馈)。
                    // loadBitmap 的 sampleSize 是 2 的幂量化,常见比例解码结果
                    // 仍 ≥ fit 显示尺寸;超长竖图(源长边>2×屏长边)最多 1.5× 软化。
                    val decoded = ImageUtils.loadBitmap(context, uri, previewResolution())
                        ?: throw IllegalStateException("照片解码失败")
                    val scale = (192f / maxOf(decoded.width, decoded.height)).coerceAtMost(1f)
                    val width = (decoded.width * scale).roundToInt().coerceAtLeast(1)
                    val height = (decoded.height * scale).roundToInt().coerceAtLeast(1)
                    val thumbnail = Bitmap.createScaledBitmap(decoded, width, height, true)
                        .copy(Bitmap.Config.ARGB_8888, false)
                    decoded to thumbnail
                }
                baseBitmap = bmp
                thumbnailBase = sample
                val recs = withContext(Dispatchers.Default) {
                    // 查看器无主体先验:居中兜底,重评 delta 主要由色彩统计驱动
                    val original = compositionRules.scoreWithCrop(
                        bmp, android.graphics.RectF(0f, 0f, 1f, 1f), 0.5f, 0.5f,
                    )
                    originalScore = original
                    lutService.recommend(
                        bmp, original, SceneType.GENERAL, 0.5f, 0.5f,
                        null, null, 0, null, 0,
                        // P1-1:曝光埋点归属(同图同 LUT 唯一索引去重)
                        imageUri = uri.toString(),
                    )
                }
                recs
            }.onSuccess { recs ->
                recommendations = recs
                loading = false
                // AI 影调建议改为**手动触发**(卡片上的「AI 分析」按钮):
                // 默认纯本地推荐——没查到 AI 缓存也不阻塞/不影响推荐;
                // 用户点按钮才请求模型(命中缓存则即时)。
            }.onFailure { e ->
                if (e is CancellationException) throw e
                error = e.message ?: "影调分析失败"
                loading = false
            }
        }
    }

    /** 屏内候选共用一张不可变的缩略底图，避免抢占全图预览和反复解码。 */
    suspend fun loadLookThumbnail(profile: LutProfile, startStrength: Float): Bitmap? {
        val source = thumbnailBase ?: return null
        val amount = startStrength.coerceIn(0f, profile.maxStrength)
        val key = profile to amount
        thumbnailCache.get(key)?.let { return it }
        val thumbnail = withContext(thumbnailDispatcher) {
            applyLut(source, profile, amount).takeUnless { it === source && amount > 0f }
        }
        if (thumbnailBase !== source || thumbnail == null) return null
        thumbnailCache.put(key, thumbnail)
        return thumbnail
    }

    /**
     * 预览底图解码上限 = 屏幕长边(封顶 4096)。全屏 fit 显示用不到比屏幕更大
     * 的位图;太高会拖慢 LUT 逐像素 pass 与内存(4096 档 ~50MB 位图+50MB 像素缓冲)。
     */
    private fun previewResolution(): Int {
        val dm = context.resources.displayMetrics
        return maxOf(dm.widthPixels, dm.heightPixels).coerceIn(1440, 4096)
    }

    /**
     * AI 影调分析是否可用:需「AI 影调建议」开关开启 **且** AI 评审已配置。
     * UI 据此置灰按钮/给出引导提示——修复"点了没反应"(此前静默 return,
     * 用户判定为按钮失效;真相是设备上开关未开)。
     */
    val aiAvailable: Boolean
        get() = com.galleryai.ui.settings.BottomBarPrefs.aiLutAdvice(context) &&
            visionEnhancer.available()

    /** AI 评审通道是否配置(isEnabled+Key)——与影调建议开关是**串联**的两道闸,
     *  哪道没开都会 ready=false;诊断日志据此区分。 */
    val aiReviewConfigured: Boolean
        get() = visionEnhancer.available()

    /**
     * 手动触发 AI 影调分析(「AI 分析」按钮):
     * ① 先查 VisionCache——构图分析/上次请求过的结果命中即零网络秒出;
     * ② 未命中才发请求(带流式无关的结构化响应),结果落缓存供复用;
     * ③ 失败/无建议 → 本地推荐原样保留(静默降级,不打扰用户)。
     */
    fun requestAiAdvice() {
        if (aiLoading) return
        val bmp = baseBitmap ?: run {
            android.util.Log.i("ViewerLut", "ai skipped: bitmap not ready")
            return
        }
        if (!com.galleryai.ui.settings.BottomBarPrefs.aiLutAdvice(context)) {
            // 早退原因必须留痕:此前静默 return,现象是"按钮失效",无从诊断
            android.util.Log.i("ViewerLut", "ai skipped: ai_lut_advice off (settings)")
            return
        }
        if (!visionEnhancer.available()) {
            android.util.Log.i("ViewerLut", "ai skipped: vision review not configured")
            return
        }
        aiJob?.cancel()
        val uriAtStart = sourceUri
        aiLoading = true
        aiError = null
        aiJob = viewModelScope.launch {
            try {
                if (uriAtStart == null || sourceUri != uriAtStart) return@launch
                // 缓存优先(用户诉求:AI 分析不应在每个入口重复请求)
                val cachedJson = runCatching {
                    withContext(Dispatchers.IO) {
                        visionCache.get(uriAtStart.toString(), visionEnhancer.modelName())
                    }
                }.getOrNull()
                val fromCache = cachedJson?.let {
                    com.galleryai.composition.ai.VisionEnhancer.fromCachedJson(it)
                }
                if (fromCache != null) {
                    android.util.Log.i("ViewerLut", "lut ai: review cache hit (reuse)")
                }
                // enhance 契约:超时/网络/解析失败一律返回 null(内部已全量兜底),
                // 只有结构性取消(CancellationException)会向上抛——不再包 runCatching,
                // 否则取消被吞成 null,与真失败无法区分。null = 降级,须给用户可见反馈。
                val enhancement = fromCache ?: visionEnhancer.enhance(
                    bmp,
                    onReviewJson = { json ->
                        // 反向复用:影调面板请求的结果也落缓存,供构图页与下次打开复用
                        viewModelScope.launch {
                            visionCache.put(
                                uriAtStart.toString(),
                                visionEnhancer.modelName(),
                                json,
                            )
                        }
                    },
                    // P0-2(C-3 选②):目录只注入推荐池内条目——AI 的 picks
                    // 反正要经 LutAiFusion 门控过滤到池内,列池外条目纯浪费
                    lutPool = recommendationPool.takeIf { it.isNotEmpty() },
                )
                if (sourceUri != uriAtStart) return@launch
                if (enhancement == null) {
                    // 降级原因已由 VisionEnhancer 记入 logcat(超时/HTTP/解析)。
                    // UI 必须有反馈——"静默回本地列表"会被判定为 AI 失效。
                    aiError = "AI 服务暂时无响应（网络波动或服务繁忙），已保留本地推荐，可稍后重试。"
                    android.util.Log.i("ViewerLut", "lut ai: degraded to null, kept local list")
                    return@launch
                }
                val boosts = com.galleryai.composition.engine.lut.LutAiFusion
                    .boostMap(enhancement.lutPicks, recommendationPool)
                android.util.Log.i(
                    "ViewerLut",
                    "lut ai: mood=${enhancement.mood ?: "-"} " +
                        "picks=${boosts.entries.joinToString { "${it.key}:${"%.2f".format(it.value)}" }.ifEmpty { "-" }} " +
                        "local=${recommendations.map { it.profile.id }.take(3)}",
                )
                if (boosts.isEmpty()) {
                    // 无有效影调建议:仍是"已分析"——按钮进入可查看态,详情区给出说明。
                    // P0 弃权归因分层(lut_ai_stats 计数,一周后读出定 prompt 策略):
                    //   abstain_raw  = AI 真没给 picks(prompt 门槛问题);
                    //   abstain_pool = 给了但 id 全部越出推荐池(目录注入/池不同步);
                    //   abstain_noise= 给了但 boost 全 < MIN_BOOST(模型凑数)。
                    //   pass         = 至少一条有效 picks 进入融合。
                    val raw = enhancement.lutPicks.size
                    val poolIds = recommendationPool.mapTo(HashSet()) { p -> p.id }
                    val inPool = enhancement.lutPicks.count { it.id in poolIds }
                    android.util.Log.i(
                        "ViewerLut",
                        "lut ai: raw picks=${enhancement.lutPicks.joinToString { "${it.id}:${it.boost}" }} " +
                            "pool=${poolIds.sorted().joinToString().take(200)}"
                    )
                    val key = when {
                        raw == 0 -> "ai_lut_abstain_raw"
                        inPool == 0 -> "ai_lut_abstain_pool"
                        else -> "ai_lut_abstain_noise"
                    }
                    val pass = prefsCounterBump("ai_lut_pass")
                    val abst = prefsCounterBump(key)
                    android.util.Log.i(
                        "ViewerLut",
                        "lut ai: no effective picks raw=$raw inPool=$inPool " +
                            "reason=$key cumulative pass=$pass abstain=$abst"
                    )
                    aiAnalyzed = true
                    aiMood = enhancement.mood
                    return@launch
                }
                prefsCounterBump("ai_lut_pass")
                val original = originalScore ?: return@launch
                val recs = withContext(Dispatchers.Default) {
                    lutService.recommend(
                        bmp, original, SceneType.GENERAL, 0.5f, 0.5f,
                        null, null, 0, null, 0,
                        aiBoost = { p -> boosts[p.id] ?: 0f },
                        // P1-1:AI 重排也是一次曝光(排序变了,曝光归属不变)
                        imageUri = uriAtStart.toString(),
                    )
                }
                if (sourceUri != uriAtStart) return@launch
                recommendations = recs
                aiMood = enhancement.mood
                aiWhy = enhancement.lutPicks
                    .filter { it.id in boosts }
                    .associate { it.id to it.why }
                aiAnalyzed = true
                android.util.Log.i(
                    "ViewerLut",
                    "lut ai reranked: ${recs.map { it.profile.id }.take(3)}",
                )
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                // 翻页/关面板/重复点击触发的取消不是失败——原样上抛(协程正常终止)
                throw e
            } catch (e: Throwable) {
                // P1-1 起此路径里有了 DAO/融合等非 AI 依赖,第二次 recommend 又不在
                // 单独 runCatching 内——异常若从此协程漏出即"未捕获协程异常"直接
                // 崩溃。这里统一接住:本地列表还在,给用户错误提示而不是闪退。
                android.util.Log.e("ViewerLut", "lut ai failed", e)
                aiError = "AI 分析失败：${e.message?.take(80) ?: "未知错误"}"
            } finally {
                aiLoading = false
            }
        }
    }

    /** 选择/清除影调(点击已选中的 chip = 清除)。suggested < 0 表示沿用当前强度。 */
    fun selectLut(profile: LutProfile?, suggestedStrength: Float = -1f) {
        android.util.Log.i("ViewerLut", "selectLut ${profile?.id} suggested=$suggestedStrength base=${baseBitmap != null}")
        selectedProfile = profile
        comparing = false
        strength = when {
            profile == null -> 0f
            suggestedStrength >= 0f -> suggestedStrength.coerceIn(0f, profile.maxStrength)
            else -> strength.coerceIn(0f, profile.maxStrength)
        }
        schedulePreview()
    }

    fun updateStrength(v: Float) {
        val max = selectedProfile?.maxStrength ?: 1f
        strength = v.coerceIn(0f, max)
        schedulePreview()
    }

    /** 60ms 节流的全图预览(屏幕长边档,Default 线程,异常回落原图)。 */
    private fun schedulePreview() {
        previewJob?.cancel()
        val base = baseBitmap ?: return
        val profile = selectedProfile
        if (profile == null || strength <= 0f) {
            preview = null   // 主图回原 uri
            return
        }
        previewJob = viewModelScope.launch {
            delay(60)
            val out = withContext(Dispatchers.Default) {
                try {
                    // HNCS 变体快速路径（2026-09-28）：走 assets/hncs_pipeline 的
                    // 1D LUT + CLAHE 管线（HncsPipeline.apply，位级闭环口径），
                    // 不走 33³ 拼图采样——实测拼图对 CLAHE look ΔE00 p95 12–19。
                    // look 输出缓存后，滑杆只重做 mix（CLAHE 不重算）。
                    profile.hncsLook?.let { lookId ->
                        return@withContext hncsPreview(base, lookId, strength)
                    }
                    val lut = lutAssets.get(profile) ?: return@withContext null
                    // copy 恒 mutable;setPixels 安全(immutable 坑见 CropViewModel.applyLutForExport)
                    val outB = base.copy(Bitmap.Config.ARGB_8888, true)
                    val px = IntArray(outB.width * outB.height)
                    outB.getPixels(px, 0, outB.width, 0, 0, outB.width, outB.height)
                    LutApply.applyArgbInPlace(px, lut, strength)
                    outB.setPixels(px, 0, outB.width, 0, 0, outB.width, outB.height)
                    outB
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    android.util.Log.e("ViewerLut", "preview failed", t)
                    null
                }
            }
            if (out != null) preview = out
        }
    }

    /**
     * HNCS look 预览：管线输出缓存（key = look 名 + 底图尺寸），
     * 输出 = mix(原图, look 输出, strength)，公式与 LutApply.applyArgbInPlace 同口径
     * （编码域线性插值，t=0 位级等于原图）。
     */
    private fun hncsPreview(base: Bitmap, lookId: String, strength: Float): Bitmap? {
        val lookBmp = hncsLookCache
            ?.takeIf { (k, b) -> k == lookId && b.width == base.width && b.height == base.height }
            ?.second
            ?: run {
                // OpenCV 本地库幂等初始化（影调面板是独立消费点，不经过 HncsViewerViewModel）
                org.opencv.android.OpenCVLoader.initLocal()
                val spec = HncsPipeline.loadSpecs(context)[lookId]
                    ?: throw IllegalStateException("hncs pipeline not found: $lookId")
                val t0 = android.os.SystemClock.elapsedRealtime()
                val bgr = HncsPipeline.rgbaBitmapToBgrMat(base)
                val outMat = HncsPipeline.apply(bgr, spec)
                bgr.release()
                val bmp = HncsPipeline.bgrMatToBitmap(outMat)
                outMat.release()
                android.util.Log.i(
                    "ViewerLut",
                    "hncs look compute: $lookId ${base.width}x${base.height} " +
                        "${android.os.SystemClock.elapsedRealtime() - t0}ms",
                )
                hncsLookCache?.second?.recycle()
                hncsLookCache = lookId to bmp
                bmp
            }
        val outB = base.copy(Bitmap.Config.ARGB_8888, true)
        val n = base.width * base.height
        val spx = IntArray(n)
        base.getPixels(spx, 0, base.width, 0, 0, base.width, base.height)
        val lpx = IntArray(n)
        lookBmp.getPixels(lpx, 0, lookBmp.width, 0, 0, lookBmp.width, lookBmp.height)
        mixArgbInPlace(spx, lpx, strength)
        outB.setPixels(spx, 0, base.width, 0, 0, base.width, base.height)
        return outB
    }

    /** out = src + (look - src) * t（0..1 编码域，与 LutApply 强度混合同口径，round 对齐）。 */
    private fun mixArgbInPlace(src: IntArray, look: IntArray, t: Float) {
        if (t <= 0f) return
        val n = minOf(src.size, look.size)
        for (i in 0 until n) {
            val s = src[i]
            val l = look[i]
            val a = s ushr 24
            if (a == 0) continue
            val r = (s shr 16) and 0xFF
            val g = (s shr 8) and 0xFF
            val b = s and 0xFF
            val lr = (l shr 16) and 0xFF
            val lg = (l shr 8) and 0xFF
            val lb = l and 0xFF
            src[i] = (a shl 24) or
                (Math.round(r + (lr - r) * t) shl 16) or
                (Math.round(g + (lg - g) * t) shl 8) or
                Math.round(b + (lb - b) * t)
        }
    }

    /** 全图应用 LUT 导出(不裁剪);成功记 source="viewer" 采纳埋点。 */
    fun save(onDone: (Boolean) -> Unit) {
        val uri = sourceUri
        val profile = selectedProfile
        if (uri == null || profile == null || strength <= 0f || saving) {
            onDone(false)
            return
        }
        saving = true
        viewModelScope.launch {
            val ok = runCatching {
                withContext(Dispatchers.IO) {
                    val isPng = context.contentResolver.getType(uri) == "image/png"
                    val name = "galleryai_${System.currentTimeMillis()}.${if (isPng) "png" else "jpg"}"
                    val format = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                    // 宽色域判定(P3 导出):小米相机原片 ICC 均为 Display P3——
                    // 默认 sRGB 解码会把 P3 色域压进 sRGB(色彩丢失),判定为 P3 时
                    // 解码保持 P3、LUT 前后做色域矩阵变换,导出 compress 自动写 P3 ICC
                    val p3 = ImageUtils.isWideGamutP3(context, uri, context.contentResolver.getType(uri))
                    // 全幅导出:EXIF 归一走区域解码(全幅 rect),否则回退 8192 解码(内部已转 EXIF)
                    val out = if (ImageUtils.exifNormal(context, uri)) {
                        ImageUtils.decodeRegion(context, uri, 0f, 0f, 1f, 1f, p3 = p3)
                            ?: ImageUtils.loadBitmap(context, uri, 8192, p3 = p3)
                    } else {
                        ImageUtils.loadBitmap(context, uri, 8192, p3 = p3)
                    } ?: throw IllegalStateException("照片解码失败")
                    val final = applyLut(out, profile, strength, p3)
                    // HDR 保留:源图带 gainmap(Ultra HDR)时迁移到导出位图——
                    // LUT 应用在 SDR 底图像素上,增益图亮度比例照常生效;
                    // API 34 compress(JPEG) 对带 gainmap 的位图自动嵌入 Ultra HDR。
                    // (applyToBitmap 重解码副本不带 gainmap,故仅跨实例迁移)
                    if (out !== final && out.hasGainmap() && !final.hasGainmap()) {
                        final.gainmap = out.gainmap
                    }
                    val saved = ImageUtils.saveBitmap(context, final, name, format)
                    // EXIF 继承(小米同款):拍摄时间/机型/参数/GPS 等随片保留,
                    // 方向与宽高按导出结果覆写;失败静默(不影响保存结果)
                    if (saved != null) {
                        ImageUtils.inheritExif(context, uri, saved, final.width, final.height)
                    }
                    // 导出体积观测(P0-3):读 MediaStore _size,排查"成片体积偏小"
                    val sz = saved?.let { ImageUtils.fileSizeOf(context, it) } ?: -1L
                    android.util.Log.i(
                        "ViewerLut",
                        "lut export done: ${final.width}x${final.height} file=$name " +
                            "size=${if (sz >= 0) "${sz / 1024}KB" else "unknown"} " +
                            "hdr=${final.hasGainmap()} saved=${saved != null} p3=$p3"
                    )
                    if (final !== out) final.recycle()
                    out.recycle()
                    saved != null
                }
            }.onFailure { e ->
                android.util.Log.e("ViewerLut", "save failed", e)
            }.getOrDefault(false)
            if (ok) recordAdoption(uri, profile)
            saving = false
            onDone(ok)
        }
    }

    /**
     * P0 弃权率观测计数器:ui_prefs.xml 里存两个 int(ai_lut_pass/ai_lut_abstain),
     * 一周后读出算弃权率,决定 prompt 是否收紧。非共享偏好文件,零隐私风险。
     */
    private fun prefsCounterBump(key: String): Int {
        val p = context.getSharedPreferences("lut_ai_stats", Context.MODE_PRIVATE)
        val v = p.getInt(key, 0) + 1
        p.edit().putInt(key, v).apply()
        return v
    }

    /** 导出前应用影调(t<=0 不触碰,位级一致;分条带 P0-1 同 CropViewModel 口径)。
     *  [p3] = 源图是 Display P3 宽色域:LUT 前后做 P3↔sRGB 矩阵变换(见 LutApply 口径)。
     *  HNCS 变体（hncsLook != null）走 assets/hncs_pipeline 管线（1D LUT + CLAHE）,
     *  管线定标域 = sRGB（OpenCV Lab 8bit）——P3 源先变换到 sRGB、处理后再变回。 */
    private fun applyLut(bmp: Bitmap, profile: LutProfile, strength: Float, p3: Boolean = false): Bitmap {
        if (strength <= 0f) return bmp
        profile.hncsLook?.let { lookId ->
            val t0 = android.os.SystemClock.elapsedRealtime()
            return try {
                org.opencv.android.OpenCVLoader.initLocal()   // 幂等（同 HncsViewerViewModel 口径）
                val spec = HncsPipeline.loadSpecs(context)[lookId]
                    ?: throw IllegalStateException("hncs pipeline not found: $lookId")
                val inBmp = if (p3) transformColorMatrix(bmp, LutApply.P3_TO_SRGB) else bmp
                val bgr = HncsPipeline.rgbaBitmapToBgrMat(inBmp)
                val outMat = HncsPipeline.apply(bgr, spec)
                bgr.release()
                var out = HncsPipeline.bgrMatToBitmap(outMat)
                outMat.release()
                if (p3) {
                    val back = transformColorMatrix(out, LutApply.SRGB_TO_P3)
                    out.recycle()
                    out = back
                }
                // 强度混合在最终色域里做（预览在 sRGB 域 mix；两端各自自洽）
                val n = out.width * out.height
                val spx = IntArray(n)
                inBmp.getPixels(spx, 0, out.width, 0, 0, out.width, out.height)
                val lpx = IntArray(n)
                out.getPixels(lpx, 0, out.width, 0, 0, out.width, out.height)
                mixArgbInPlace(spx, lpx, strength)
                out.setPixels(spx, 0, out.width, 0, 0, out.width, out.height)
                if (inBmp !== bmp) inBmp.recycle()
                android.util.Log.i(
                    "ViewerLut",
                    "hncs export: $lookId ${bmp.width}x${bmp.height} strength=$strength " +
                        "${android.os.SystemClock.elapsedRealtime() - t0}ms p3=$p3"
                )
                out
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                android.util.Log.e("ViewerLut", "hncs export failed, save as original", t)
                bmp
            }
        }
        val lut = lutAssets.get(profile) ?: return bmp
        val t0 = android.os.SystemClock.elapsedRealtime()
        return try {
            val out = com.galleryai.composition.engine.lut.LutApply.applyToBitmap(bmp, lut, strength, p3 = p3)
            android.util.Log.i(
                "ViewerLut",
                "lut apply: ${bmp.width}x${bmp.height} strength=$strength " +
                    "${android.os.SystemClock.elapsedRealtime() - t0}ms"
            )
            out
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            android.util.Log.e("ViewerLut", "LUT apply failed, save as original", t)
            bmp
        }
    }

    /** 就地对整图做 3×3 行主序色域矩阵变换（与 LutApply.transformPixel 的 m1/m2 段同口径）。 */
    private fun transformColorMatrix(bmp: Bitmap, m: FloatArray): Bitmap {
        val out = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(bmp.width * bmp.height)
        out.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        for (i in px.indices) {
            val p = px[i]
            val a = p ushr 24
            if (a == 0) continue
            val r = ((p shr 16) and 0xFF) / 255f
            val g = ((p shr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            val nr = (m[0] * r + m[1] * g + m[2] * b).coerceIn(0f, 1f)
            val ng = (m[3] * r + m[4] * g + m[5] * b).coerceIn(0f, 1f)
            val nb = (m[6] * r + m[7] * g + m[8] * b).coerceIn(0f, 1f)
            px[i] = (a shl 24) or
                ((nr * 255f + 0.5f).toInt() shl 16) or
                ((ng * 255f + 0.5f).toInt() shl 8) or
                (nb * 255f + 0.5f).toInt()
        }
        out.setPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return out
    }

    private fun recordAdoption(uri: Uri, profile: LutProfile) {
        viewModelScope.launch {
            try {
                adoptionEventDao.insert(
                    com.galleryai.composition.data.AdoptionEventEntity(
                        analysisId = -1L,   // 查看器路径无构图分析会话
                        imageUri = uri.toString(),
                        source = "viewer",
                        aspectLabel = "",
                        rotationDegrees = 0f,
                        cropLeft = 0f, cropTop = 0f, cropRight = 1f, cropBottom = 1f,
                        nimaScore = 0f,
                        composite = 0f,
                        overallScore = 0,
                        modified = false,
                        lutId = profile.id,
                        lutStrength = strength,
                        savedAt = System.currentTimeMillis(),
                    )
                )
            } catch (e: Exception) {
                android.util.Log.w("ViewerLut", "adoption insert failed: ${e.message}")
            }
        }
    }
}
