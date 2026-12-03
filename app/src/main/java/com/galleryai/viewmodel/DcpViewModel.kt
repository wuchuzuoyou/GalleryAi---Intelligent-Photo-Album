package com.galleryai.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galleryai.composition.util.ImageUtils
import com.galleryai.dcp.DcpCatalog
import com.galleryai.dcp.DcpLens
import com.galleryai.dcp.DcpParser
import com.galleryai.dcp.DcpProfile
import com.galleryai.dcp.DcpRenderer
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import javax.inject.Inject

/**
 * 查看器「DCP 相机外观」模式的状态载体。
 *
 * 与 LUT 影调面板同构：底图按屏幕长边解码一次 → 选镜头/调强度只重渲染预览覆盖层 →
 * 导出时全图重算。差别在渲染器（[DcpRenderer]）与参数（镜头 profile / 双光源 / 强度）。
 *
 * 关键取舍：
 *  - **预览与导出一致**：预览也走 [DcpRenderer.render] 全图重算，不做抽点近似，
 *    避免"预览好看、导出不一样"（LUT 线踩过的坑）。
 *  - **滑杆节流**：强度拖动 60ms 合并一次；渲染在 Dispatchers.Default，UI 线程零阻塞。
 *  - **不主动 recycle 预览位图**：Compose 可能仍持有上一帧，recycle 会炸
 *    "trying to use a recycled bitmap"；Bitmap 由 GC 回收。
 *  - **P3 预览/导出同口径**：v4.11.1 起预览也按 `isWideGamutP3` 解码并按 P3 矩阵渲染。
 *    此前预览固定 sRGB，导致 Display P3 照片「预览一色、成片另一色」——与本类
 *    "预览与导出一致"的承诺自相矛盾（LUT 线遗留的同类问题，这里不复制）。
 *  - **旧帧让位**：强度/光源变化时取消上一帧并传给 [DcpRenderer] 一个取消谓词，
 *    worker 线程按条带检查后立即退出；否则拖动滑杆时旧帧会占满线程池、新帧排队。
 */
@HiltViewModel
class DcpViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
) : ViewModel() {

    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** 三支内置 profile（按 超广角/主摄/长焦 排序）。 */
    var profiles by mutableStateOf<List<DcpProfile>>(emptyList())
        private set

    var selectedId by mutableStateOf<String?>(null)
        private set

    /** 0..1，默认 100%（profile 原貌）。 */
    var strength by mutableStateOf(1f)
        private set

    /** 0 = 表1（钨丝灯 2856K），1 = 表2（D65 日光）。 */
    var illuminantWeight by mutableStateOf(1f)
        private set

    var preview by mutableStateOf<Bitmap?>(null)
        private set

    /** 「按住对比原图」：true 时覆盖层置空，直接显示原图。 */
    var comparing by mutableStateOf(false)
        private set

    var saving by mutableStateOf(false)
        private set

    /** EXIF 推断结果（用于面板上的"自动匹配"标记与提示）。 */
    var guess by mutableStateOf<DcpCatalog.LensGuess?>(null)
        private set

    /** 上一次渲染耗时（ms），日志与真机测速用。 */
    var lastRenderMs by mutableStateOf(0L)
        private set

    private var sourceUri: Uri? = null
    private var baseBitmap: Bitmap? = null
    /** 源图是否 Display P3；预览底图解码与渲染矩阵都跟它走。 */
    private var wideGamut = false
    private var renderJob: Job? = null
    private var startJob: Job? = null

    private val profileCache = HashMap<String, DcpProfile>()

    fun start(uri: Uri) {
        // 同一张图重开面板：底图已在内存，直接补一帧预览（关面板时清过预览）
        if (sourceUri == uri && baseBitmap != null) {
            render()
            return
        }
        reset()
        sourceUri = uri
        loading = true
        startJob = viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val mime = context.contentResolver.getType(uri)
                    val p3 = ImageUtils.isWideGamutP3(context, uri, mime)
                    val bmp = ImageUtils.loadBitmap(context, uri, previewResolution(), p3 = p3)
                        ?: throw IllegalStateException("照片解码失败")
                    val guess = DcpCatalog.guessLens(context, uri)
                    val loaded = DcpCatalog.ENTRIES.map { entry ->
                        profileCache.getOrPut(entry.id) {
                            DcpParser.parseAsset(context, entry.assetPath, entry.id)
                        }
                    }
                    Triple(bmp, guess, loaded) to p3
                }
            }.onSuccess { (payload, p3) ->
                val (bmp, guess, loaded) = payload
                baseBitmap = bmp
                wideGamut = p3
                this@DcpViewModel.guess = guess
                profiles = loaded
                val auto = DcpCatalog.entryFor(guess.lens)
                selectedId = auto.id
                android.util.Log.i(
                    "Dcp",
                    "start uri=$uri lens=${guess.lens} focal35=${guess.focal35} p3=$p3 " +
                        "body=${guess.bodyLabel} srcBody=${guess.profileSourceBody} " +
                        "camera='${guess.camera}' " +
                        "profiles=${loaded.map { "${it.id}:${it.name}" }}"
                )
                loading = false
                render()
            }.onFailure {
                loading = false
                error = it.message ?: "DCP 初始化失败"
                android.util.Log.e("Dcp", "start failed", it)
            }
        }
    }

    fun select(id: String) {
        if (selectedId == id) return
        if (profiles.none { it.id == id }) return
        selectedId = id
        render()
    }

    fun updateStrength(v: Float) {
        val s = v.coerceIn(0f, 1f)
        if (s == strength) return
        strength = s
        render()
    }

    fun setIlluminant(weight: Float) {
        val w = weight.coerceIn(0f, 1f)
        if (w == illuminantWeight) return
        illuminantWeight = w
        render()
    }

    fun updateComparing(v: Boolean) {
        comparing = v
    }

    /** 面板收起：清预览，避免覆盖层继续压着照片。 */
    fun clearPreview() {
        renderJob?.cancel()
        preview = null
        comparing = false
    }

    /** 翻页/退出：清选择与底图（profile 解析结果保留，避免下次重解 3 个文件）。 */
    fun reset() {
        startJob?.cancel()
        renderJob?.cancel()
        sourceUri = null
        baseBitmap = null
        wideGamut = false
        preview = null
        comparing = false
        loading = false
        error = null
        selectedId = null
        strength = 1f
        illuminantWeight = 1f
        guess = null
    }

    private fun render() {
        val base = baseBitmap ?: return
        val profile = profiles.firstOrNull { it.id == selectedId } ?: return
        val t = strength
        val illum = illuminantWeight
        val p3 = wideGamut
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            // 滑杆拖动时合并抖动；首帧也给一帧让 Compose 先画 loading
            delay(60)
            val job = coroutineContext[Job]
            val started = System.currentTimeMillis()
            val out = withContext(Dispatchers.Default) {
                try {
                    DcpRenderer.render(
                        base, profile, t,
                        wideGamutP3 = p3,
                        illuminantWeight = illum,
                        // 本帧已被新的一帧顶掉时让 worker 尽快收手
                        isCancelled = { job?.isActive == false },
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    android.util.Log.e("Dcp", "render failed", e)
                    null
                }
            }
            if (out == null) {
                error = "DCP 渲染失败"
                return@launch
            }
            lastRenderMs = System.currentTimeMillis() - started
            preview = out
            android.util.Log.i(
                "Dcp",
                "render ${base.width}x${base.height} profile=${profile.id} p3=$p3 " +
                    "strength=$t illum=$illum in ${lastRenderMs}ms"
            )
        }
    }

    private fun previewResolution(): Int {
        val dm = context.resources.displayMetrics
        // 预览封顶 2048：DCP 全图重算在真机上约 0.1~0.3s（12MP 级），
        // 滑杆要跟手；导出走原图全分辨率，不受此处影响。
        return maxOf(dm.widthPixels, dm.heightPixels).coerceIn(1440, 2048)
    }

    /** 全图导出：解码原图（按需 P3）→ DCP 渲染 → 保存 → 继承 EXIF / gainmap。 */
    fun save(onDone: (Boolean) -> Unit) {
        val uri = sourceUri
        val profile = profiles.firstOrNull { it.id == selectedId }
        if (uri == null || profile == null || saving) {
            onDone(false)
            return
        }
        saving = true
        val t = strength
        val illum = illuminantWeight
        viewModelScope.launch {
            val ok = runCatching {
                withContext(Dispatchers.IO) {
                    val mime = context.contentResolver.getType(uri)
                    val isPng = mime == "image/png"
                    val name = "galleryai_dcp_${System.currentTimeMillis()}." +
                        if (isPng) "png" else "jpg"
                    val format =
                        if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                    val p3 = ImageUtils.isWideGamutP3(context, uri, mime)
                    val src = if (ImageUtils.exifNormal(context, uri)) {
                        ImageUtils.decodeRegion(context, uri, 0f, 0f, 1f, 1f, p3 = p3)
                            ?: ImageUtils.loadBitmap(context, uri, 8192, p3 = p3)
                    } else {
                        ImageUtils.loadBitmap(context, uri, 8192, p3 = p3)
                    } ?: throw IllegalStateException("照片解码失败")

                    val started = System.currentTimeMillis()
                    val out = DcpRenderer.render(src, profile, t, p3, illum)
                    val cost = System.currentTimeMillis() - started

                    // HDR 保留：源带 gainmap 时迁移到成片（渲染只动 SDR 底图）
                    if (src !== out && src.hasGainmap() && !out.hasGainmap()) {
                        out.gainmap = src.gainmap
                    }
                    val saved = ImageUtils.saveBitmap(context, out, name, format)
                    if (saved != null) {
                        ImageUtils.inheritExif(context, uri, saved, out.width, out.height)
                    }
                    val size = saved?.let { ImageUtils.fileSizeOf(context, it) } ?: -1L
                    android.util.Log.i(
                        "Dcp",
                        "export ${out.width}x${out.height} profile=${profile.id} " +
                            "strength=$t illum=$illum p3=$p3 cost=${cost}ms " +
                            "size=${if (size >= 0) "${size / 1024}KB" else "?"} ok=${saved != null}"
                    )
                    if (out !== src) out.recycle()
                    src.recycle()
                    saved != null
                }
            }.onFailure { android.util.Log.e("Dcp", "save failed", it) }.getOrDefault(false)
            saving = false
            onDone(ok)
        }
    }

    /** 当前 profile 的展示文案（面板标题用）。 */
    fun selectedProfile(): DcpProfile? = profiles.firstOrNull { it.id == selectedId }

    fun lensOfSelected(): DcpLens =
        DcpCatalog.ENTRIES.firstOrNull { it.id == selectedId }?.lens ?: DcpLens.WIDE

    override fun onCleared() {
        reset()
        profileCache.clear()
        super.onCleared()
    }
}
