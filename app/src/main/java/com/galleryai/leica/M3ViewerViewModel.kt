package com.galleryai.leica

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galleryai.composition.util.ImageUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 徕卡一瞬 M3 二次处理（查看器作用域），三段式：
 *
 *   PREVIEW(确认页:清晰预览+横向拖动曝光,点「开始处理」才处理)
 *     → DEVELOPING(处理中:显影动画)
 *     → DONE(成片:保存成片/放弃) / FAILED
 *
 * 「后台等待」= 面板收起、DEVELOPING 继续（本 VM 挂在查看器，翻页 reset() 会取消）。
 */
@HiltViewModel
class M3ViewerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
) : ViewModel() {

    enum class Phase { PREVIEW, DEVELOPING, DONE, FAILED }

    data class State(
        val phase: Phase = Phase.PREVIEW,
        /** 确认页当前曝光(EV,-2..+2)。进入时 0,处理时随 [beginProcess] 固化。 */
        val ev: Float = 0f,
        /** 确认页清晰预览小图（长边 720）。进 State 以驱动解码完成后重组。 */
        val preview: Bitmap? = null,
        val result: Bitmap? = null,
        val elapsedMs: Long = 0,
        val error: String? = null,
        /** 源图的徕卡一瞬判定结果（含底图信息）；确认页据此决定是否提示"无底图"。 */
        val info: LeicaMomentInfo? = null,
        /** 本次处理是否真的吃到了尾部干净底图（false = 回落主图）。 */
        val usedCleanBase: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** 当前处理的源 uri（翻页 reset 用）。 */
    var sourceUri: Uri? = null
        private set

    /** 源图所在相册（MediaStore bucket）。旧版导出靠它认定，不能丢。 */
    var sourceBucket: String? = null
        private set

    /**
     * 显影动画「raw 层」：beginProcess 保留的处理输入原图（与成片同尺寸的
     * 彩色原始照片）。成片动画 = raw→jpg 转变，需要此图做底层；随
     * clearVisuals 一起释放。不手动 recycle（UI 可能还在渲染，交给 GC）。
     */
    @Volatile
    var sourceBitmap: Bitmap? = null
        private set

    private var job: Job? = null

    /**
     * 点「徕卡一瞬」胶囊再入：同一张照片若有进行中(DEVELOPING)或已完成(DONE)
     * 的会话,直接恢复面板(不丢结果);否则进确认页。
     */
    fun open(uri: Uri, bucketName: String? = null) {
        val st = _state.value
        if (sourceUri == uri &&
            (st.phase == Phase.DEVELOPING || (st.phase == Phase.DONE && st.result != null))
        ) {
            android.util.Log.i("M3Viewer", "open: resume ${st.phase}")
            return
        }
        enter(uri, bucketName)
    }

    /** 进入确认页（点「徕卡一瞬」胶囊时）：解码预览图 + 判定底图情况,不处理。 */
    fun enter(uri: Uri, bucketName: String? = null) {
        if (_state.value.phase == Phase.DEVELOPING && job?.isActive == true) return
        sourceUri = uri
        sourceBucket = bucketName
        _state.value = State()
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                // 判定走全局缓存（网格滚过就已命中），这里几乎零成本；
                // 老版本/无底图变体也会在这里被识别出来，确认页据此提示。
                val info = runCatching {
                    LeicaMomentDetector.detectInfo(
                        context, uri, displayNameOf(uri),
                        com.galleryai.data.MediaType.IMAGE, bucketName,
                    )
                }.getOrDefault(LeicaMomentInfo.NONE)
                info to runCatching { decodeScaled(uri, 720) }.getOrNull()
            }
            // 期间可能已被翻页 reset/cancel 清态——回写仅当仍是同一次进入
            if (sourceUri == uri && _state.value.phase == Phase.PREVIEW && _state.value.result == null) {
                _state.value = _state.value.copy(preview = loaded.second, info = loaded.first)
            }
        }
    }

    /** 确认页拖动曝光。 */
    fun setEv(ev: Float) {
        _state.value = _state.value.copy(ev = ev.coerceIn(-2f, 2f))
    }

    /** 「开始处理」：以当前曝光进入 DEVELOPING。 */
    fun beginProcess() {
        val uri = sourceUri ?: return
        if (_state.value.phase == Phase.DEVELOPING || job?.isActive == true) return
        val ev = _state.value.ev
        _state.value = _state.value.copy(phase = Phase.DEVELOPING, error = null)
        job = viewModelScope.launch {
            val st = runCatching {
                withContext(Dispatchers.IO) {
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    val info = _state.value.info ?: LeicaMomentDetector.detectInfo(
                        context, uri, displayNameOf(uri),
                        com.galleryai.data.MediaType.IMAGE, sourceBucket,
                    )
                    // 优先吃尾部干净底图(2026-11-08):主图是"已显影的成片",
                    // 直接拿它再跑一次 M3 = 影调/颗粒叠加两次,黑位被压死。
                    // 老版本/无底图变体没有这段尾附数据 → 回落主图,由确认页明示。
                    android.util.Log.i(
                        "M3Viewer",
                        "begin ${displayNameOf(uri)} src=${info.source} base=${info.baseBytes}",
                    )
                    val previewWide = _state.value.preview?.let { it.width > it.height }
                    val base = if (info.hasCleanBase) {
                        LeicaBaseExtractor.load(context, uri, info, M3Engine.LONG_EDGE, previewWide)
                    } else {
                        null
                    }
                    val src = base ?: decodeScaled(uri, M3Engine.LONG_EDGE)
                        ?: error("图片解码失败")
                    currentCoroutineContext().ensureActive()
                    sourceBitmap = src // 显影动画 raw 层（不 recycle,clearVisuals 释放）
                    val out = M3Engine.process(src, context, ev)
                    android.util.Log.i(
                        "M3Viewer",
                        "done ${out.width}x${out.height} ev=$ev base=${base != null} " +
                            "in ${android.os.SystemClock.elapsedRealtime() - t0}ms",
                    )
                    // 注意：此处**不落盘**——MediaStore insert 会触发媒体库刷新，
                    // pager 列表头部插入新项导致 current uri 抖动，LaunchedEffect
                    // 的 reset+hide 会把处理页关掉（真机实证）。落盘延迟到用户
                    // 点「保存成片」([save])，此时页面已关、刷新无害。
                    //
                    // phase 保持 DEVELOPING：显影动画的交叉段消费 result，
                    // 动画播完由 UI 调 [finishDevelop] 才落 DONE（动画结束=显示成片）。
                    State(
                        phase = Phase.DEVELOPING,
                        ev = ev,
                        preview = _state.value.preview,
                        result = out,
                        elapsedMs = android.os.SystemClock.elapsedRealtime() - t0,
                        info = info,
                        usedCleanBase = base != null,
                    )
                }
            }.getOrElse { t ->
                if (t is kotlinx.coroutines.CancellationException) {
                    android.util.Log.i("M3Viewer", "process cancelled")
                    State() // 回确认页
                } else {
                    android.util.Log.e("M3Viewer", "process failed", t)
                    State(phase = Phase.FAILED, error = t.message ?: "处理失败")
                }
            }
            // 期间可能已被翻页 reset 置空——回写仅当仍是同一次任务
            if (job != null && sourceUri == uri) _state.value = st
        }
    }

    /** 显影动画播完（交叉段结束）→ 落 DONE,显示「放弃/保存成片」。 */
    fun finishDevelop() {
        val st = _state.value
        if (st.phase == Phase.DEVELOPING && st.result != null) {
            _state.value = st.copy(phase = Phase.DONE)
        }
    }

    /** 保存成片到 Pictures/GalleryAI（EXIF 继承源片）。成功后清显示态。 */
    fun save(onDone: (Boolean) -> Unit) {
        val uri = sourceUri
        val bmp = _state.value.result
        if (uri == null || bmp == null) {
            onDone(false)
            return
        }
        viewModelScope.launch {
            val ok = runCatching {
                withContext(Dispatchers.IO) {
                    val name = "galleryai_m3_${System.currentTimeMillis()}.jpg"
                    val saved = ImageUtils.saveBitmap(
                        context, bmp, name, Bitmap.CompressFormat.JPEG,
                    )
                    if (saved != null) {
                        ImageUtils.inheritExif(context, uri, saved, bmp.width, bmp.height)
                    }
                    saved != null
                }
            }.onFailure {
                android.util.Log.e("M3Viewer", "save failed", it)
            }.getOrDefault(false)
            if (ok) dismissResult()
            onDone(ok)
        }
    }

    /** 「取消处理」：取消任务、清预览与显示态。 */
    fun cancel() {
        job?.cancel()
        job = null
        clearVisuals()
        _state.value = State()
    }

    /** 取消在途任务并清显示态（翻页/关闭查看器）。 */
    fun reset() {
        job?.cancel()
        job = null
        _state.value = State()
    }

    /** 「后台等待」后回到查看原图：只清显示态，不取消在途任务。 */
    fun dismissResult() {
        clearVisuals()
        _state.value = State()
    }

    private fun clearVisuals() {
        // 不手动 recycle：UI 可能还在渲染该 bitmap（同帧竞态崩溃源），交给 GC
        sourceBitmap = null
    }

    /**
     * content uri → 真实文件名。**不能拿 `uri.lastPathSegment`**：MediaStore 的
     * content uri 段是 `images/12345`，旧版导出靠 `LEICA_yyyyMMdd_HHmmss.jpg`
     * 命名认定，拿错名字就永远认不出。
     */
    private fun displayNameOf(uri: Uri): String = runCatching {
        context.contentResolver
            .query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment.orEmpty()

    /** content uri → 长边 ≤ [longEdge] 的 sRGB ARGB 位图（EXIF 转正，同 Spektra 链）。 */
    private fun decodeScaled(uri: Uri, longEdge: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, opts) }
        var sample = 1
        var le = maxOf(opts.outWidth, opts.outHeight)
        while (le / (sample * 2) >= longEdge) sample *= 2
        val decode = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredColorSpace = android.graphics.ColorSpace.get(
                android.graphics.ColorSpace.Named.SRGB,
            )
        }
        val raw = context.contentResolver.openInputStream(uri)!!.use {
            BitmapFactory.decodeStream(it, null, decode)
        } ?: return null
        val up = ImageUtils.rotateIfNeeded(context, uri, raw)
        android.util.Log.i("M3Viewer", "decode ${up.width}x${up.height} sample=$sample")
        val rawLong = maxOf(up.width, up.height)
        if (rawLong <= longEdge) return up
        val scale = longEdge.toFloat() / rawLong
        val out = Bitmap.createScaledBitmap(
            up,
            (up.width * scale).toInt().coerceAtLeast(1),
            (up.height * scale).toInt().coerceAtLeast(1),
            true,
        )
        if (out != up) up.recycle()
        return out
    }
}
