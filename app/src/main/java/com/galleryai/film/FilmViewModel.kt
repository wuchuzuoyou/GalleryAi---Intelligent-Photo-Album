package com.galleryai.film

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galleryai.composition.util.ImageUtils
import com.galleryai.dcp.DcpCatalog
import com.galleryai.dcp.DcpLens
import com.galleryai.dcp.DcpParser
import com.galleryai.dcp.DcpProfile
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 「胶片显影」模式状态机（查看器作用域）。
 *
 * ```
 *  IDLE ──open(uri)──► PREPARING（拷贝 RAW + 线性解码 + 识别机型镜头）
 *        ──► RENDERING（首次成片）
 *        ──► READY（换胶片/改参数 → 再进 RENDERING）
 *        ──► FAILED
 * ```
 *
 * 三条设计约束（都是被实测逼出来的）：
 * 1. **解码只做一次**：线性解码 12.6MP 约 0.9s，而参数要改十几次，所以用 [FilmSession]
 *    把解码结果留在会话里，换参数只重跑引擎。
 * 2. **预览尺寸要克制**：Kotlin 引擎当前约 51k px/s（debug 口径），512 长边 ≈ 0.26MP
 *    约 5s。默认 512；「高清预览」才上 1024。性能优化落地后再调。
 * 3. **每次改参数都取消在途渲染**：引擎按块检查取消，旧帧让位，避免拖动参数时排队。
 */
@HiltViewModel
class FilmViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
) : ViewModel() {

    enum class Phase { IDLE, PREPARING, RENDERING, READY, FAILED }

    /** 识别结果：机身 / 镜头 / 用的哪支 profile。 */
    data class SourceInfo(
        val bodyLabel: String?,
        val cameraName: String,
        val lensTitle: String,
        val focal35: Float?,
        /** 当前校准是否匹配拍摄机身。 */
        val sourceBody: Boolean,
        val dcpName: String,
        val width: Int,
        val height: Int,
        val cct: Float,
    )

    data class State(
        val phase: Phase = Phase.IDLE,
        val engine: FilmEngines.FilmEngine = FilmEngines.FUJI_X100VI,
        val look: FilmEngines.FilmLook = FilmEngines.FUJI_X100VI.looks.first(),
        val params: FilmEngineParams = FilmEngineParams(),
        /** 已烧角标，直接给预览用。 */
        val preview: Bitmap? = null,
        /** 未烧角标（保存时按开关重新合成）。 */
        val clean: Bitmap? = null,
        val source: SourceInfo? = null,
        /** 当前用哪支 profile（展示名，如 "Adobe Standard"）。 */
        val dcpLabel: String = "",
        /** true = 用户导入的 profile；false = 内置。 */
        val dcpImported: Boolean = false,
        val progress: Float = 0f,
        val renderMs: Long = 0,
        val hiRes: Boolean = false,
        /** 是否应用 DNG 镜头增益表（暗角校正）。默认关闭，与 AnyCam 电脑端一致。 */
        val lensCorrection: Boolean = false,
        /** 末段色度降噪档位：0=关，1=3x3，2=5x5。 */
        val chromaDenoise: Int = FilmChromaDenoise.RADIUS_WEAK,
        val saving: Boolean = false,
        val savedPath: String? = null,
        val error: String? = null,
    )

    private val prefs = context.getSharedPreferences("film_prefs", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        State(
            hiRes = prefs.getBoolean(PREVIEW_HI_RES, false),
            chromaDenoise = FilmChromaDenoise.readLevel(prefs),
        ),
    )
    val state: StateFlow<State> = _state

    var sourceUri: Uri? = null
        private set

    private var previewSession: FilmSession? = null
    private var openedDcpRevision = -1L
    private var dcpSource: String? = null
    private var renderJob: Job? = null
    private var exportJob: Job? = null
    private val styleParams = mutableMapOf<String, FilmEngineParams>()

    private val prepareLock = Mutex()

    /**
     * 进入页面：拷贝 RAW → 按保存的预览清晰度解码 → 首次渲染。
     * 重复调用同一张照片会复用已准备好的会话（只重渲染）。
     */
    fun open(uri: Uri, restore: FilmEngineParams? = null, initialEngineId: String? = null) {
        val libraryRevision = FilmDcpStore.revision.value
        if (restore == null && sourceUri == uri && previewSession?.prepared != null &&
            openedDcpRevision == libraryRevision
        ) {
            val engine = FilmEngines.find(initialEngineId)
            if (engine != null && _state.value.engine.id != engine.id) {
                _state.value = _state.value.copy(preview = null, clean = null)
                selectEngine(engine.id)
            }
            return
        }
        if (sourceUri != uri) styleParams.clear()
        sourceUri = uri
        renderJob?.cancel()
        exportJob?.cancel()
        previewSession?.close()
        previewSession = null
        dcpSource = null
        val hiRes = prefs.getBoolean(PREVIEW_HI_RES, false)
        val edge = if (hiRes) 1024 else 512
        val fastDefault = prefs.getBoolean("fast", true)
        val lensCorrection = prefs.getBoolean(LENS_CORRECTION, false)
        val chromaDenoise = FilmChromaDenoise.readLevel(prefs)
        val engine = FilmEngines.byId(restore?.engineId ?: initialEngineId)
        val restoredLook = engine.looks.firstOrNull { it.asset == restore?.lookId } ?: engine.looks.first()
        val params = (restore ?: FilmEngineParams(wb = defaultWhiteBalance(engine))).copy(
            fast = fastDefault, engineId = engine.id, lookId = restoredLook.asset,
        )
        _state.value = State(
            phase = Phase.PREPARING,
            params = params,
            engine = engine,
            look = restoredLook,
            hiRes = hiRes,
            lensCorrection = lensCorrection,
            chromaDenoise = chromaDenoise,
        )

        renderJob = viewModelScope.launch {
            try {
                val prepared = prepareLock.withLock { prepareFilm(uri, edge, lensCorrection) }
                previewSession = prepared.session
                previewSession?.chromaDenoiseRadius = _state.value.chromaDenoise
                dcpSource = prepared.dcpSource
                openedDcpRevision = libraryRevision
                _state.value = _state.value.copy(
                    source = prepared.info,
                    dcpLabel = prepared.importedLabel ?: prepared.info.dcpName,
                    dcpImported = prepared.importedLabel != null,
                )
                renderNow()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("Film", "open failed", e)
                _state.value = _state.value.copy(phase = Phase.FAILED, error = e.message ?: "打开失败")
            }
        }
    }

    private suspend fun prepareFilm(uri: Uri, edge: Int, lensCorrection: Boolean): PreparedFilm =
        withContext(Dispatchers.IO) {
            val local = rawFileFor(uri)
            val guess = DcpCatalog.guessLens(context, uri, local)
            val entry = DcpCatalog.entryFor(guess.lens)
            val imported = runCatching { FilmDcpStore.find(context, guess) }
                .onFailure { android.util.Log.w("Film", "Cannot read DCP library", it) }
                .getOrNull()
            val prof = imported?.profile ?: profileCache.getOrPut(entry.id) {
                DcpParser.parseAsset(context, entry.assetPath, entry.id)
            }
            val src = imported?.let { "file:${it.item.filePath}" } ?: "asset:${entry.assetPath}"
            val session = FilmSession(local.absolutePath, prof)
            val p = session.prepare(edge, correctDng = lensCorrection)
            val cameraName = guess.bodyLabel ?: guess.camera.ifBlank { guess.uniqueCameraModel }
            val info = SourceInfo(
                bodyLabel = cameraName.ifBlank { null },
                cameraName = cameraName,
                lensTitle = when {
                    guess.lens != DcpLens.UNKNOWN -> guess.lens.label
                    imported != null -> "镜头未识别"
                    else -> "未识别镜头 · 使用${entry.title}校准"
                },
                focal35 = guess.focal35,
                sourceBody = guess.profileSourceBody || imported != null,
                dcpName = prof.name,
                width = p.width,
                height = p.height,
                cct = p.cct,
            )
            val importedLabel = imported?.item?.let { it.fileName.ifBlank { it.label } }
            PreparedFilm(session, src, info, importedLabel)
        }

    fun selectEngine(id: String) {
        val engine = FilmEngines.find(id) ?: return
        val st = _state.value
        if (st.engine == engine) return
        styleParams[st.engine.id] = currentParams()
        val cached = styleParams[engine.id]
        val look = engine.looks.firstOrNull { it.asset == cached?.lookId } ?: engine.looks.first()
        val params = (cached ?: FilmEngineParams(wb = defaultWhiteBalance(engine))).copy(
            engineId = engine.id, lookId = look.asset, ev = st.params.ev,
            fast = st.params.fast, mark = st.params.mark,
        )
        _state.value = st.copy(engine = engine, look = look, params = params)
        scheduleRender(debounceMs = 0)
    }

    private fun defaultWhiteBalance(engine: FilmEngines.FilmEngine) =
        if (engine.body == FilmEngines.Body.M9) "auto" else "camera"

    /** 切换胶片：立即取消在途渲染并重跑。 */
    fun selectLook(look: FilmEngines.FilmLook) {
        val st = _state.value
        if (st.look.asset == look.asset || look !in st.engine.looks) return
        _state.value = st.copy(look = look, params = st.params.copy(lookId = look.asset))
        scheduleRender(debounceMs = 0)
    }

    /**
     * 风格缩略图缓存：key = `"<engineId>:<lookAsset>"`。
     *
     * 横向风格条与「全部风格」网格共用同一份，避免两处各渲染一遍（ARRI 88 套 × 112px）。
     */
    val lookThumbnails = androidx.compose.runtime.mutableStateMapOf<String, Bitmap>()

    private var thumbnailJob: Job? = null
    private var thumbnailOwner: String? = null

    /** 幂等：同一张照片 + 同一引擎只跑一次；换照片/换引擎会重启。 */
    fun ensureLookThumbnails(engine: FilmEngines.FilmEngine, selected: FilmEngines.FilmLook) {
        val owner = "${engine.id}:${sourceUri}"
        val complete = engine.looks.all { lookThumbnails.containsKey("${engine.id}:${it.asset}") }
        if (owner == thumbnailOwner && complete) return
        if (owner == thumbnailOwner && thumbnailJob?.isActive == true) return
        thumbnailJob?.cancel()
        thumbnailOwner = owner
        thumbnailJob = viewModelScope.launch {
            renderLookThumbnails(engine, selected) { asset, bitmap ->
                lookThumbnails["${engine.id}:$asset"] = bitmap
            }
        }
    }

    internal suspend fun renderLookThumbnails(
        engine: FilmEngines.FilmEngine,
        selectedLook: FilmEngines.FilmLook,
        onThumbnail: (String, Bitmap) -> Unit,
    ) {
        if (engine.looks.size <= 1) return
        val session = previewSession?.thumbnailSession(longEdge = 112) ?: return
        try {
            val order = listOf(selectedLook) + engine.looks.filter { it != selectedLook }
            for (look in order) {
                val thumbnail = withContext(Dispatchers.Default) {
                    try {
                        session.renderSelected(
                            context, engine, look,
                            FilmEngineParams(engineId = engine.id, lookId = look.asset),
                            isCancelled = { !isActive },
                        )
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("Film", "Cannot render thumbnail for ${look.asset}", e)
                        null
                    }
                }
                if (thumbnail != null) onThumbnail(look.asset, thumbnail)
            }
        } finally {
            session.close()
        }
    }

    /** 改参数：180ms 防抖，避免连点每一步都起一次渲染。 */
    fun updateParams(params: FilmEngineParams) {
        _state.value = _state.value.copy(params = params)
        scheduleRender(debounceMs = 180)
    }

    /** 快速显影开关（用户决定是否用 8 轮伪逆换速度），持久化并立即重渲染。 */
    fun setFast(fast: Boolean) {
        if (_state.value.params.fast == fast) return
        prefs.edit().putBoolean("fast", fast).apply()
        _state.value = _state.value.copy(params = _state.value.params.copy(fast = fast))
        scheduleRender(debounceMs = 0)
    }

    /** 将本次选择保存为以后显影的默认预览清晰度。 */
    fun setHiRes(hi: Boolean) {
        if (_state.value.hiRes == hi) return
        prefs.edit().putBoolean(PREVIEW_HI_RES, hi).apply()
        val uri = sourceUri
        if (uri == null) _state.value = _state.value.copy(hiRes = hi)
        else open(uri, currentParams())
    }

    /**
     * 镜头暗角校正开关（DNG OpcodeList2 增益表）。
     *
     * 默认关闭：AnyCam 电脑端不应用 DNG opcode，开启后手机成片会比电脑端整体亮 10% 左右
     * （四角更明显，14U 广角实测右下角 +40%）。它在解码阶段生效，切换必须重建会话。
     */
    fun setLensCorrection(on: Boolean) {
        if (_state.value.lensCorrection == on) return
        prefs.edit().putBoolean(LENS_CORRECTION, on).apply()
        val uri = sourceUri
        if (uri == null) {
            _state.value = _state.value.copy(lensCorrection = on)
        } else {
            _state.value = _state.value.copy(lensCorrection = on)
            open(uri, currentParams())
        }
    }

    /**
     * 末段色度降噪档位（0=关 / 1=3x3 / 2=5x5 / 3=7x7）。
     *
     * 只作用于渲染定稿，不重建解码会话，切换后直接重渲染预览。
     */
    fun setChromaDenoise(level: Int) {
        val v = level.coerceIn(0, FilmChromaDenoise.MAX_LEVEL)
        if (_state.value.chromaDenoise == v) return
        prefs.edit().putInt(FilmChromaDenoise.PREF_KEY, v).apply()
        _state.value = _state.value.copy(chromaDenoise = v)
        previewSession?.chromaDenoiseRadius = v
        if (sourceUri != null && _state.value.phase == Phase.READY) scheduleRender(120)
    }

    private fun scheduleRender(debounceMs: Long) {
        val session = previewSession ?: return
        renderJob?.cancel()
        _state.value = _state.value.copy(phase = Phase.RENDERING, progress = 0f)
        renderJob = viewModelScope.launch {
            if (debounceMs > 0) delay(debounceMs)
            renderNow(session)
        }
    }

    private suspend fun renderNow(session: FilmSession? = previewSession) {
        val s = session ?: return
        val st = _state.value
        _state.value = st.copy(phase = Phase.RENDERING, progress = 0f, error = null)
        val t0 = System.currentTimeMillis()
        try {
            val clean = withContext(Dispatchers.Default) {
                s.renderSelected(
                    context = context,
                    engine = st.engine,
                    look = st.look,
                    params = st.params,
                    onProgress = { p -> if (isActive) _state.value = _state.value.copy(progress = p) },
                    isCancelled = { !isActive },
                )
            }
            // 不烧角标：识别点写进元数据，由相册识别后显示胶囊（见 FilmTag）
            _state.value = _state.value.copy(
                phase = Phase.READY,
                preview = clean,
                clean = clean,
                progress = 1f,
                renderMs = System.currentTimeMillis() - t0,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            // 新一帧已接手，保持静默
        } catch (e: Exception) {
            android.util.Log.e("Film", "render failed", e)
            _state.value = _state.value.copy(phase = Phase.FAILED, error = e.message ?: "渲染失败")
        }
    }

    /**
     * 导出：**另开一个全分辨率会话**（不复用预览会话，避免把 50MP 常驻内存），
     * 渲染 → 按开关烧角标 → 保存到 Pictures/GalleryAI 并继承 EXIF。
     */
    /**
     * 导出：**交给前台服务**，页面关掉/切后台也继续（12.6MP 数分钟）。
     *
     * 这里只做两件事：把源 RAW 落到 cache（首次 open 已拷过，通常直接命中）、
     * 组装 [FilmExportService.Request]。进度/完成由 [FilmExportController] 广播给 UI。
     *
     * @param onStarted false = 参数不全/启动失败（例如前台服务被系统拒）
     */
    fun save(onStarted: (Boolean) -> Unit) {
        val uri = sourceUri
        val st = _state.value
        val calibrationSource = dcpSource
        if (uri == null || calibrationSource == null || st.phase != Phase.READY || st.saving) {
            onStarted(false)
            return
        }
        _state.value = st.copy(saving = true, error = null)
        viewModelScope.launch {
            val ok = runCatching {
                withContext(Dispatchers.IO) {
                    val local = rawFileFor(uri)
                    val req = FilmExportService.Request(
                        rawPath = local.absolutePath,
                        dcpSource = calibrationSource,
                        engineId = st.engine.id,
                        lookId = st.look.asset,
                        params = st.params,
                        sourceUri = uri.toString(),
                        longEdge = 4096,
                    )
                    FilmExportService.start(context, req)
                }
                true
            }.getOrElse {
                android.util.Log.e("Film", "start export failed", it)
                false
            }
            if (!ok) _state.value = _state.value.copy(saving = false, error = "无法启动导出")
            onStarted(ok)
        }
    }

    init {
        // 导出现在跑在 Service 里，完成/失败经 controller 回到 UI 状态
        viewModelScope.launch {
            FilmExportController.state.collect { ex ->
                if (!ex.running && _state.value.saving) {
                    _state.value = _state.value.copy(saving = false)
                }
            }
        }
    }

    fun refreshDcp() {
        val uri = sourceUri ?: return
        if (openedDcpRevision != FilmDcpStore.revision.value) {
            open(uri, currentParams())
        }
    }

    private fun currentParams(): FilmEngineParams =
        _state.value.params.copy(lookId = _state.value.look.asset, engineId = _state.value.engine.id)

    private data class PreparedFilm(
        val session: FilmSession,
        val dcpSource: String,
        val info: SourceInfo,
        val importedLabel: String?,
    )


    fun reset() {
        styleParams.clear()
        renderJob?.cancel()
        exportJob?.cancel()
        previewSession?.close()
        previewSession = null
        dcpSource = null
        openedDcpRevision = -1L
        sourceUri = null
        _state.value = State(hiRes = prefs.getBoolean(PREVIEW_HI_RES, false))
    }

    // ---------------------------------------------------------------- 内部

    private val profileCache = HashMap<String, DcpProfile>()

    /**
     * content uri → 本地可由 libraw 打开的路径。
     *
     * MediaStore 的 content uri 没有稳定文件路径（分区存储下 `DATA` 已不可靠），
     * 所以拷到 cacheDir 再解；同一个 uri 复用已有副本（22MB ≈ 0.2s，不重复付）。
     */
    private fun rawFileFor(uri: Uri): File {
        val dir = File(context.cacheDir, "film_src").apply { mkdirs() }
        val key = (uri.toString() + "_" + displayNameOf(uri)).hashCode().toUInt().toString(16)
        val dst = File(dir, "$key.dng")
        if (dst.isFile && dst.length() > 0) return dst
        context.contentResolver.openInputStream(uri)?.use { input ->
            dst.outputStream().use { input.copyTo(it) }
        } ?: error("无法读取 RAW（$uri）")
        // 只保留最新一份，避免缓存目录膨胀
        dir.listFiles()?.filter { it != dst }?.forEach { runCatching { it.delete() } }
        return dst
    }

    private fun displayNameOf(uri: Uri): String = runCatching {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment.orEmpty()

    /** 原图对照，按源图 EXIF 转到与显影位图相同的显示方向。 */
    suspend fun loadBaseline(uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        decodeBaseline(uri)?.let { bitmap ->
            ImageUtils.rotateIfNeeded(context, uri, bitmap)
        }
    }

    private fun decodeBaseline(uri: Uri): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        }
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / (sample * 2) >= 512) sample *= 2
        val decode = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredColorSpace = android.graphics.ColorSpace.get(
                android.graphics.ColorSpace.Named.SRGB,
            )
        }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decode)
        }
    }.getOrNull()

    override fun onCleared() {
        previewSession?.close()
        super.onCleared()
    }

    private companion object {
        const val PREVIEW_HI_RES = "preview_hi_res"
        const val LENS_CORRECTION = "lens_correction"
    }
}
