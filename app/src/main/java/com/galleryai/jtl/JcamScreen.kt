package com.galleryai.jtl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.galleryai.film.BackgroundFilmSaveFooter
import com.galleryai.film.FilmEditorLayout
import com.galleryai.film.FilmEngines
import com.galleryai.film.FilmLookCards
import com.galleryai.film.FilmPanel
import com.galleryai.film.FilmPreviewDetails
import com.galleryai.film.FilmPreviewFrame
import com.galleryai.film.FilmProject
import com.galleryai.film.FilmProjectLink
import com.galleryai.film.FilmExportController
import com.galleryai.film.FilmExportService
import com.galleryai.film.FilmSlider
import com.galleryai.film.FilmTag
import com.galleryai.film.SegmentedRow
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private data class DevelopCommand(val operation: String, val profile: String, val edge: Int, val grade: JSONObject, val options: JSONObject)
private data class GradeControl(val key: String, val label: String, val range: IntRange, val initial: Int = 0)

private val toneControls = listOf(
    GradeControl("ev", "曝光", -300..300), GradeControl("shoulder", "高光压缩", 0..100),
    GradeControl("brightness", "亮度", -100..100), GradeControl("contrast", "对比度", -100..100),
)
private val colorControls = listOf(
    GradeControl("saturation", "饱和度", -100..100), GradeControl("vibrance", "自然饱和度", -100..100),
    GradeControl("chroma", "降彩噪", 0..100, 30), GradeControl("grain", "M9 颗粒", 0..140, 100),
)
private val jtlLooks = FilmEngines.JTL.looks
private val previewEdges = listOf(256, 512, 1024, 1600)
private val grainIsos = listOf(0, 80, 160, 400, 800, 1600, 2500)
private val startingCurve = listOf(0, 156, 625, 1842, 4000, 7200, 10000)
private val inspectionModes = listOf("regions" to "调色分区", "features" to "特征回声", "guide" to "局部引导", "routing" to "通道交互", "portrait" to "人物与边界", "light" to "明暗变化")
private val inspectionCounts = intArrayOf(5, 4, 13, 3, 2, 1)

// v5.1.7 起默认 JPEG；键名换掉，旧版本记住的 TIFF/DNG 不再生效（一次性迁移）。
private const val EXPORT_FORMAT_PREF = "export_format_v2"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun JcamScreen(
    uri: Uri,
    displayName: String,
    onDismiss: () -> Unit,
    onChooseEngine: (() -> Unit)? = null,
    restore: FilmTag.Info? = null,
) {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { context.getSharedPreferences("jtl_prefs", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val export by FilmExportController.state.collectAsState()
    var previewGeneration by remember(uri) { mutableStateOf(0) }
    val commands = remember(uri, previewGeneration) { Channel<DevelopCommand>(Channel.CONFLATED) }
    val running = remember(uri, previewGeneration) { AtomicReference<JcamRuntime.Session?>() }
    val disposed = remember(uri, previewGeneration) { AtomicBoolean() }
    val exactJob = remember(uri, previewGeneration) { AtomicReference<Job?>(null) }
    var styled by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var source by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var response by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var playback by remember(uri) { mutableStateOf<List<Bitmap>>(emptyList()) }
    var playingFrame by remember(uri) { mutableStateOf(0) }
    var comparing by remember(uri) { mutableStateOf(false) }
    var busy by remember(uri) { mutableStateOf(true) }
    var failed by remember(uri) { mutableStateOf(false) }
    var message by remember(uri) { mutableStateOf("正在打开照片…") }
    var profile by remember(uri, restore) {
        mutableStateOf(jtlLooks.firstOrNull { it.id == restore?.lookId }?.id ?: jtlLooks.first().id)
    }
    var edge by remember(uri) { mutableStateOf(512) }
    var exportFormat by remember(prefs) {
        val savedKey = prefs.getString(EXPORT_FORMAT_PREF, null)
        mutableStateOf(JtlExportFormat.entries.firstOrNull { it.key == savedKey } ?: JtlExportFormat.JPEG)
    }
    var panel by rememberSaveable(uri) { mutableStateOf(FilmPanel.TONE) }
    val thumbnails = remember(uri) { mutableStateMapOf<String, Bitmap>() }
    var curveChannel by remember(uri) { mutableStateOf(0) }
    var inspection by remember(uri) { mutableStateOf(0) }
    var variant by remember(uri) { mutableStateOf(0) }
    val savedGrade = remember(restore) {
        restore?.params?.takeIf { it.length <= 8192 }?.let { runCatching { JSONObject(it) }.getOrNull() }
    }
    var grade by remember(uri, restore) {
        val controls = toneControls + colorControls
        val values = controls.associate { control ->
            control.key to (savedGrade?.optInt(control.key, control.initial) ?: control.initial).coerceIn(control.range)
        }
        val iso = savedGrade?.optInt("grain_iso")?.takeIf { it in grainIsos } ?: 0
        mutableStateOf(values + ("grain_iso" to iso))
    }
    var curves by remember(uri, restore) {
        val savedCurves = savedGrade?.optJSONArray("curves")
        mutableStateOf(List(4) { channel ->
            val entries = savedCurves?.optJSONArray(channel)
            val values = List(startingCurve.size) { entries?.optInt(it, -1) ?: -1 }
            if (values.first() == 0 && values.last() == 10000 && values.zipWithNext().all { it.first <= it.second }) values
            else startingCurve
        })
    }

    fun gradeSnapshot() = JSONObject(grade).put("curves", JSONArray(curves.map(::JSONArray)))

    fun submit(op: String, options: JSONObject = JSONObject()) {
        if (op != "exact") {
            exactJob.getAndSet(null)?.cancel()
        }
        if (busy) {
            running.get()?.requestCancel()
        }
        if (commands.trySend(DevelopCommand(op, profile, edge, gradeSnapshot(), options)).isSuccess) {
            busy = true
            response = null
            playback = emptyList()
            message = if (op == "exact") "正在精修原片…" else "正在显影…"
        }
    }

    fun startExport() {
        if (busy || failed || styled == null) return
        exactJob.getAndSet(null)?.cancel()
        if (busy) {
            running.get()?.requestCancel()
        }
        val request = JtlExportRequest(uri, displayName, profile, edge, gradeSnapshot().toString(), exportFormat)
        val session = running.getAndSet(null) ?: return
        try {
            FilmExportService.startJtl(context, request, session)
        } catch (error: Exception) {
            running.set(session)
            message = error.message ?: "无法开始后台导出"
            return
        }
        // The service now owns this renderer. Keep the current bitmap and reopen preview when it finishes.
        commands.close()
        busy = true
        previewGeneration++
    }

    DisposableEffect(uri, previewGeneration) {
        onDispose {
            disposed.set(true)
            exactJob.getAndSet(null)?.cancel()
            running.get()?.interrupt()
            commands.close()
        }
    }

    LaunchedEffect(uri, previewGeneration) {
        FilmExportController.state.first { !it.running }
        submit("preview")
        try {
            withContext(Dispatchers.IO) {
                val suffix = displayName.substringAfterLast('.', "jpg").lowercase()
                val session = JcamRuntime.open(context, uri, suffix)
                running.set(session)
                var lastSourcePath: String? = null
                try {
                    if (disposed.get()) return@withContext
                    for (request in commands) {
                        var hasQueuedFollowUp = false
                        try {
                            val event = session.run(request.operation, request.profile, request.edge, request.grade, request.options) { progress ->
                                when (progress.optString("event")) {
                                    "source" -> {
                                        val path = session.file(progress, "file").path
                                        if (path != lastSourcePath) {
                                            lastSourcePath = path
                                            val original = BitmapFactory.decodeFile(path)
                                            scope.launch { source = original }
                                        }
                                    }
                                }
                            }
                            when (event.getString("event")) {
                                "view" -> {
                                    val result = BitmapFactory.decodeFile(session.file(event, "file").path)
                                    val srcPath = session.file(event, "source").path
                                    val original = if (srcPath != lastSourcePath) {
                                        lastSourcePath = srcPath
                                        BitmapFactory.decodeFile(srcPath)
                                    } else {
                                        null
                                    }
                                    val thumbnail = result?.toLookThumbnail()
                                    val isQuick = event.optBoolean("quick")
                                    withContext(Dispatchers.Main) {
                                        styled = result
                                        if (original != null) source = original
                                        if (thumbnail != null) thumbnails[request.profile] = thumbnail
                                        message = if (isQuick) "快速预览" else "精确预览"
                                        if (isQuick && request.operation == "preview" && !disposed.get()) {
                                            exactJob.getAndSet(
                                                scope.launch {
                                                    delay(900)
                                                    if (!disposed.get() && !export.running) {
                                                        submit("exact")
                                                    }
                                                },
                                            )?.cancel()
                                        }
                                    }
                                }
                                else -> {
                                    val image = BitmapFactory.decodeFile(session.file(event, "file").path)
                                        ?: error("无法读取显影输出图像")
                                    val frames = event.optInt("count", 0)
                                    val images = if (frames > 0) List(frames) { index ->
                                        val height = (image.height / frames).coerceAtLeast(1)
                                        Bitmap.createBitmap(image, 0, index * height, image.width, height)
                                    } else emptyList()
                                    withContext(Dispatchers.Main) {
                                        response = if (frames == 0) image else null
                                        playback = images
                                        playingFrame = 0
                                        message = if (frames > 0) "显影回放" else "显影分析"
                                    }
                                }
                            }
                        } catch (_: JcamRuntime.CommandCancelledException) {
                            currentCoroutineContext().ensureActive()
                            hasQueuedFollowUp = true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Throwable) {
                            val msg = if (error is OutOfMemoryError) "内存不足，请切换较小预览尺寸" else (error.message ?: "显影失败")
                            withContext(Dispatchers.Main) { message = msg }
                        } finally {
                            if (!hasQueuedFollowUp) {
                                withContext(Dispatchers.Main) { busy = false }
                            }
                        }
                    }
                } finally {
                    if (running.compareAndSet(session, null)) session.close()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            message = if (error is OutOfMemoryError) "内存不足，无法打开显影" else (error.message ?: "显影运行环境无法打开")
            failed = true
            busy = false
        }
    }

    LaunchedEffect(playback) {
        if (playback.isNotEmpty()) while (true) {
            delay(350)
            playingFrame = (playingFrame + 1) % playback.size
        }
    }

    val preview = playback.getOrNull(playingFrame) ?: response ?: styled ?: source
    val enabled = styled != null && !failed && !export.running
    val exportEnabled = !busy && enabled
    FilmEditorLayout(
        engine = FilmEngines.JTL,
        panel = panel,
        onPanelChange = { panel = it },
        onClose = onDismiss,
        onChooseEngine = onChooseEngine,
        hint = FilmEngines.JTL.tagline,
        preview = { modifier ->
            Column(modifier.fillMaxWidth()) {
                FilmPreviewFrame(
                    preview = preview,
                    baseline = source,
                    comparing = comparing,
                    onCompareChange = { comparing = it },
                    placeholder = message,
                    modifier = Modifier.weight(1f),
                )
                FilmPreviewDetails(
                    label = displayName,
                    description = styled?.let { "${it.width}×${it.height} · sRGB" },
                    status = if (preview != null) message else "",
                )
            }
        },
        looks = {
            FilmLookCards(jtlLooks, profile, thumbnails, enabled = enabled, onSelect = { look ->
                if (profile != look) {
                    profile = look
                    submit("preview")
                }
            })
        },
        footer = {
            BackgroundFilmSaveFooter(
                enabled = exportEnabled,
                exporting = export.running,
                exportText = export.progressText,
                progress = export.progress,
                onStartExport = ::startExport,
            )
        },
    ) {
        when (panel) {
            FilmPanel.TONE, FilmPanel.COLOR -> {
                val tone = panel == FilmPanel.TONE
                val controls = if (tone) toneControls else colorControls
                for (control in controls) {
                    val value = grade.getValue(control.key)
                    val valueText = if (control.key == "ev") String.format(Locale.ROOT, "%+.2f EV", value / 100f) else value.toString()
                    FilmSlider(
                        title = control.label,
                        value = value.toFloat(),
                        valueRange = control.range.first.toFloat()..control.range.last.toFloat(),
                        valueText = valueText,
                        resetValue = control.initial.toFloat(),
                        enabled = enabled,
                        onValueChangeFinished = { submit("preview") },
                        onValueChange = { grade = grade + (control.key to it.roundToInt()) },
                    )
                }
                if (!tone) {
                    SegmentedRow(
                        label = "颗粒 ISO",
                        options = grainIsos.map { if (it == 0) "跟随原片" else it.toString() },
                        selectedIndex = grainIsos.indexOf(grade.getValue("grain_iso")),
                        enabled = enabled,
                        stacked = true,
                        onSelect = {
                            grade = grade + ("grain_iso" to grainIsos[it])
                            submit("preview")
                        },
                    )
                    SegmentedRow(
                        label = "曲线",
                        options = listOf("明度", "红", "绿", "蓝"),
                        selectedIndex = curveChannel,
                        onSelect = { curveChannel = it },
                    )
                    val channel = curveChannel
                    val curve = curves[channel]
                    for (i in 1..5) {
                        val range = curve[i - 1].toFloat()..curve[i + 1].toFloat()
                        if (range.start == range.endInclusive) continue
                        FilmSlider(
                            title = "节点 $i",
                            value = curve[i].toFloat(),
                            valueRange = range,
                            valueText = "${curve[i] / 100f}%",
                            resetValue = startingCurve[i].toFloat().takeIf { it in range },
                            enabled = enabled,
                            onValueChangeFinished = { submit("preview") },
                            onValueChange = { value ->
                                curves = curves.toMutableList().apply {
                                    this[channel] = curve.toMutableList().apply { this[i] = value.roundToInt() }
                                }
                            },
                        )
                    }
                }
                TextButton(
                    modifier = Modifier.padding(horizontal = 8.dp),
                    enabled = enabled,
                    onClick = {
                        grade = grade + controls.associate { it.key to it.initial }
                        if (!tone) {
                            grade = grade + ("grain_iso" to 0)
                            curves = List(4) { startingCurve }
                        }
                        submit("preview")
                    },
                ) { Text(if (tone) "重置影调" else "重置色彩") }
            }
            FilmPanel.CAMERA -> {
                SegmentedRow(
                    label = "显影分析",
                    options = inspectionModes.map { it.second },
                    selectedIndex = inspection,
                    enabled = enabled,
                    stacked = true,
                    onSelect = { inspection = it; variant = 0 },
                )
                FlowRow(Modifier.padding(horizontal = 8.dp)) {
                    TextButton(onClick = {
                        submit("scope", JSONObject().put("layer", inspectionModes[inspection].first).put("variant", variant))
                        variant = (variant + 1) % inspectionCounts[inspection]
                    }, enabled = enabled) { Text("查看图层") }
                    TextButton(onClick = { submit("motion") }, enabled = enabled) { Text("显影回放") }
                    if (response != null || playback.isNotEmpty()) {
                        TextButton(onClick = {
                            response = null
                            playback = emptyList()
                            message = "精确预览"
                        }, enabled = enabled) { Text("返回预览") }
                    }
                }
            }
            FilmPanel.OUTPUT -> {
                SegmentedRow(
                    label = "预览清晰度",
                    options = previewEdges.map(Int::toString),
                    selectedIndex = previewEdges.indexOf(edge),
                    summary = "保存成片时使用原尺寸",
                    enabled = enabled,
                    onSelect = {
                        val size = previewEdges[it]
                        if (edge != size) {
                            edge = size
                            submit("preview")
                        }
                    },
                )
                SegmentedRow(
                    label = "保存格式",
                    options = JtlExportFormat.entries.map { it.name },
                    selectedIndex = exportFormat.ordinal,
                    summary = exportFormat.title,
                    enabled = enabled,
                    onSelect = { index ->
                        val format = JtlExportFormat.entries[index]
                        if (exportFormat != format) {
                            exportFormat = format
                            prefs.edit().putString(EXPORT_FORMAT_PREF, format.key).apply()
                        }
                    },
                )
                FilmProjectLink(FilmProject.JTL)
            }
        }
    }
}

private fun Bitmap.toLookThumbnail(): Bitmap {
    val scale = 256f / maxOf(width, height)
    if (scale >= 1f) return this
    return Bitmap.createScaledBitmap(this, (width * scale).roundToInt().coerceAtLeast(1),
        (height * scale).roundToInt().coerceAtLeast(1), true)
}
