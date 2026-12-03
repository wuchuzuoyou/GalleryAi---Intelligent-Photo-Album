package com.galleryai.film

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.galleryai.composition.util.ImageUtils
import com.galleryai.dcp.DcpParser
import com.galleryai.jtl.JcamExport
import com.galleryai.jtl.JcamRuntime
import com.galleryai.jtl.JtlExportRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.EmptyCoroutineContext
import org.json.JSONObject

/** Continues a user-initiated film export while the app is in the background. */
class FilmExportService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifications by lazy { FilmExportNotifications(this) }
    private var active: Task? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private class Task(
        val title: String,
        val deleteSnapshot: () -> Unit = {},
        val interrupt: () -> Unit = {},
    ) {
        val id = UUID.randomUUID().toString()
        // Keep the ID stable within one export and fresh for the next island.
        val notificationId = (id.hashCode() and Int.MAX_VALUE) or 1
        @Volatile var cancelled = false
        var progress = FilmExportProgress()
        var lastUpdate = 0L
        var focusVersion = 0
    }

    private class JtlHandoff(val request: JtlExportRequest, val session: JcamRuntime.Session) {
        val id = UUID.randomUUID().toString()

        fun discard() {
            session.interrupt()
            Dispatchers.IO.dispatch(EmptyCoroutineContext) { runCatching { session.close() } }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                val task = active ?: run {
                    stopSelf()
                    return START_NOT_STICKY
                }
                val requestedId = intent.data?.schemeSpecificPart
                if ((requestedId == null || task.id == requestedId) && task.progress.canCancel) {
                    task.cancelled = true
                    update(task, task.progress.copy(phase = FilmExportProgress.Phase.CANCELLING))
                    task.interrupt()
                }
            }
            ACTION_START -> {
                val request = Request.from(intent) ?: run {
                    if (active == null) stopSelf()
                    return START_NOT_STICKY
                }
                if (active != null) {
                    request.deleteSnapshot()
                    return START_NOT_STICKY
                }
                val task = Task("${request.engine.displayName} · ${request.look.label}", request::deleteSnapshot)
                startTask(task) { exportNative(task, request) }
            }
            ACTION_START_JTL -> {
                val handoff = takeJtl(intent.data?.schemeSpecificPart) ?: run {
                    if (active == null) stopSelf()
                    return START_NOT_STICKY
                }
                if (active != null) {
                    handoff.discard()
                    return START_NOT_STICKY
                }
                val task = Task(handoff.request.title, interrupt = handoff.session::interrupt)
                startTask(task, onStartFailure = handoff::discard) { exportJtl(task, handoff) }
            }
        }
        return START_NOT_STICKY
    }

    private fun startTask(task: Task, onStartFailure: () -> Unit = {}, export: suspend () -> Unit) {
        active = task
        try {
            startForeground(
                task.notificationId,
                notifications.running(task.title, task.progress, task.id, focusVersion = 0),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (e: RuntimeException) {
            android.util.Log.e("FilmExport", "Cannot start foreground export", e)
            onStartFailure()
            finish(task, "无法开始后台导出")
            return
        }
        runCatching { notifications.clearPreviousResult() }
        holdWakeLock()
        scope.launch {
            val version = withContext(Dispatchers.IO) { HyperIsland.supportedVersion(this@FilmExportService) }
            if (active === task && version >= 2) {
                task.focusVersion = version
                post(task)
            }
        }
        scope.launch { export() }
    }

    private suspend fun exportJtl(task: Task, handoff: JtlHandoff) {
        val session = handoff.session
        val request = handoff.request
        try {
            val saved = try {
                withContext(Dispatchers.IO) {
                    if (task.cancelled) throw CancellationException()
                    val event = session.run(
                        "export", request.profile, edge = request.previewEdge, grade = JSONObject(request.grade),
                        options = JSONObject().put("format", request.format.key),
                    ) { progress ->
                        if (progress.optString("event") == "progress") {
                            reportRender(task, progress.optInt("value") / 100f)
                        }
                    }
                    withContext(Dispatchers.Main) {
                        if (task.cancelled || active !== task) throw CancellationException()
                        update(task, task.progress.saving())
                    }
                    JcamExport.saveRender(applicationContext, session, event, request) {
                        if (task.cancelled) throw CancellationException()
                    }
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { runCatching { session.close() } }
            }
            finish(task, "已保存到相册", saved)
        } catch (_: CancellationException) {
            finish(task, "已取消", showResult = false)
        } catch (e: Exception) {
            if (task.cancelled) finish(task, "已取消", showResult = false)
            else {
                android.util.Log.e("FilmExport", "JTL export failed", e)
                finish(task, "导出失败")
            }
        }
    }

    private suspend fun exportNative(task: Task, req: Request) {
        var bitmap: Bitmap? = null
        try {
            if (task.cancelled) throw CancellationException()

            val output = withContext(Dispatchers.Default) {
                val file = req.snapshotFile() ?: req.dcpSource.takeIf { it.startsWith("file:") }
                    ?.removePrefix("file:")?.let(::File)
                val profile = if (file != null) {
                    DcpParser.parse(file.readBytes(), "user_${file.nameWithoutExtension}")
                } else {
                    DcpParser.parseAsset(applicationContext, req.dcpSource.removePrefix("asset:"), req.engineId)
                }
                val session = FilmSession(req.rawPath, profile)
                try {
                    // 与预览同一口径：DNG 镜头增益表默认不应用（AnyCam 电脑端如此），
                    // 否则导出会比预览/电脑端整体偏亮。
                    val lensCorrection = applicationContext
                        .getSharedPreferences("film_prefs", Context.MODE_PRIVATE)
                        .getBoolean("lens_correction", false)
                    session.prepare(req.longEdge,
                        sampleM9 = req.engine.body == FilmEngines.Body.M9 && req.params.wb == "auto",
                        sampleTyp240 = req.engine.body == FilmEngines.Body.TYP240 && req.params.wb == "auto",
                        correctDng = lensCorrection)
                    // 末段色度降噪档位与预览共用同一个偏好，保证所见即所得
                    session.chromaDenoiseRadius = FilmChromaDenoise.readLevel(
                        applicationContext.getSharedPreferences("film_prefs", Context.MODE_PRIVATE),
                    )
                    if (task.cancelled) throw CancellationException()
                    reportRender(task, 0f)
                    session.renderSelected(
                        context = applicationContext,
                        engine = req.engine,
                        look = req.look,
                        params = req.params,
                        onProgress = { reportRender(task, it) },
                        isCancelled = { task.cancelled || !scope.isActive },
                    )
                } finally {
                    session.close()
                }
            }
            bitmap = output
            if (task.cancelled || active !== task) throw CancellationException()
            update(task, task.progress.saving())
            val saved = withContext(Dispatchers.IO) {
                FilmExport.saveJpeg444(applicationContext, output, req.fileName())?.also { uri ->
                    // Metadata failure must not mark a committed photo as unsaved.
                    runCatching {
                        val source = Uri.parse(req.sourceUri)
                        ImageUtils.inheritExif(applicationContext, source, uri, output.width, output.height)
                        if (req.params.mark) {
                            FilmTag.write(applicationContext, uri, req.engine, req.look, req.params, source)
                        }
                    }.onFailure { android.util.Log.w("FilmExport", "Cannot save export metadata", it) }
                }
            }
            finish(task, if (saved != null) "已保存到相册" else "保存失败", saved)
        } catch (_: CancellationException) {
            finish(task, "已取消", showResult = false)
        } catch (e: Exception) {
            android.util.Log.e("FilmExport", "Export failed", e)
            finish(task, "导出失败")
        } finally {
            bitmap?.recycle()
        }
    }

    /** Render workers report concurrently. Notification updates are serialized on the main thread. */
    private fun reportRender(task: Task, fraction: Float) {
        scope.launch {
            if (active === task && !task.cancelled) update(task, task.progress.rendered(fraction))
        }
    }

    private fun update(task: Task, progress: FilmExportProgress) {
        if (active !== task || progress == task.progress) return
        val phaseChanged = progress.phase != task.progress.phase
        task.progress = progress
        FilmExportController.onProgress(progress)
        if (phaseChanged || SystemClock.elapsedRealtime() - task.lastUpdate >= 350) post(task)
    }

    private fun post(task: Task) {
        task.lastUpdate = SystemClock.elapsedRealtime()
        runCatching {
            notifications.update(
                task.notificationId,
                notifications.running(task.title, task.progress, task.id, task.focusVersion),
            )
        }.onFailure { android.util.Log.w("FilmExport", "Cannot update progress notification", it) }
    }

    private fun finish(task: Task, message: String, saved: Uri? = null, showResult: Boolean = true) {
        if (active !== task) return
        task.deleteSnapshot()
        active = null
        FilmExportController.onFinish(saved != null, message)
        // Removing the ongoing notification also clears the Xiaomi island.
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (showResult) runCatching { notifications.result(task.title, message, saved) }
        releaseWakeLock()
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        active?.let { task ->
            task.cancelled = true
            task.interrupt()
            finish(task, "后台导出超时")
        } ?: stopSelf()
    }

    private fun holdWakeLock() {
        runCatching {
            wakeLock = getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "galleryai:film-export")
                ?.apply { acquire(10 * 60 * 1000L) }
        }.onFailure { android.util.Log.w("FilmExport", "Cannot hold wake lock", it) }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        active?.let {
            it.cancelled = true
            it.interrupt()
            it.deleteSnapshot()
            FilmExportController.onFinish(false, "导出已停止")
        }
        active = null
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    /** 服务入参（只含可序列化字段）。 */
    data class Request(
        val rawPath: String,
        /** 内置资源、配置库文件或本次导出专用副本。 */
        val dcpSource: String,
        val engineId: String,
        val lookId: String,
        val params: FilmEngineParams,
        val sourceUri: String,
        val longEdge: Int = 4096,
    ) {
        val engine: FilmEngines.FilmEngine get() = FilmEngines.byId(engineId)
        val look: FilmEngines.FilmLook
            get() = engine.looks.firstOrNull { it.asset == lookId } ?: engine.looks.first()

        fun fileName(): String = "galleryai_film_${System.currentTimeMillis()}.jpg"

        fun snapshotFile(): File? =
            dcpSource.takeIf { it.startsWith("snapshot:") }?.removePrefix("snapshot:")?.let(::File)

        fun deleteSnapshot() {
            snapshotFile()?.delete()
        }

        fun toIntent(context: Context): Intent = Intent(context, FilmExportService::class.java)
            .setAction(ACTION_START)
            .putExtra(K_RAW, rawPath)
            .putExtra(K_DCP, dcpSource)
            .putExtra(K_ENGINE, engineId)
            .putExtra(K_LOOK, lookId)
            .putExtra(K_PARAMS, params.encode())
            .putExtra(K_SOURCE, sourceUri)
            .putExtra(K_EDGE, longEdge)
            .putExtra(K_MARK, params.mark)
            .putExtra(K_FAST, params.fast)

        companion object {
            fun from(intent: Intent): Request? {
                val raw = intent.getStringExtra(K_RAW) ?: return null
                val engine = intent.getStringExtra(K_ENGINE) ?: return null
                val look = intent.getStringExtra(K_LOOK) ?: return null
                if (FilmEngines.find(engine)?.looks?.any { it.asset == look } != true) return null
                val src = intent.getStringExtra(K_SOURCE) ?: return null
                val params = FilmEngineParams.decode(
                    intent.getStringExtra(K_PARAMS).orEmpty(),
                    lookId = look,
                    fast = intent.getBooleanExtra(K_FAST, true),
                    engineId = engine,
                ).copy(mark = intent.getBooleanExtra(K_MARK, true))
                return Request(
                    rawPath = raw,
                    dcpSource = intent.getStringExtra(K_DCP) ?: "asset:dcp/xiaomi14u_wide.dcp",
                    engineId = engine,
                    lookId = look,
                    params = params,
                    sourceUri = src,
                    longEdge = intent.getIntExtra(K_EDGE, 4096),
                )
            }
        }
    }

    companion object {
        const val ACTION_START = "com.galleryai.film.EXPORT_START"
        const val ACTION_CANCEL = "com.galleryai.film.EXPORT_CANCEL"
        private const val ACTION_START_JTL = "com.galleryai.film.EXPORT_START_JTL"
        private var pendingJtl: JtlHandoff? = null

        private const val K_RAW = "raw"
        private const val K_DCP = "dcp"
        private const val K_ENGINE = "engine"
        private const val K_LOOK = "look"
        private const val K_PARAMS = "params"
        private const val K_SOURCE = "source"
        private const val K_EDGE = "edge"
        private const val K_MARK = "mark"
        private const val K_FAST = "fast"

        fun start(context: Context, req: Request) {
            val pending = if (req.dcpSource.startsWith("file:")) {
                val source = File(req.dcpSource.removePrefix("file:"))
                val copy = File.createTempFile("film-dcp-", ".dcp", context.cacheDir)
                try {
                    source.copyTo(copy, overwrite = true)
                } catch (e: Exception) {
                    copy.delete()
                    throw e
                }
                req.copy(dcpSource = "snapshot:${copy.absolutePath}")
            } else req
            try {
                startInForeground(context, pending.toIntent(context))
            } catch (e: Exception) {
                pending.deleteSnapshot()
                throw e
            }
        }

        // The app and its service share a process. The intent identifies the transfer rather than trying
        // to serialize the live renderer. On failure the preview remains its owner.
        @Synchronized
        internal fun startJtl(context: Context, request: JtlExportRequest, session: JcamRuntime.Session) {
            check(pendingJtl == null && !FilmExportController.state.value.running) { "已有显影任务正在导出" }
            val handoff = JtlHandoff(request, session)
            pendingJtl = handoff
            try {
                startInForeground(context, Intent(context, FilmExportService::class.java)
                    .setAction(ACTION_START_JTL)
                    .setData(Uri.fromParts("jtl-export", handoff.id, null)))
            } catch (e: Exception) {
                pendingJtl = null
                throw e
            }
        }

        @Synchronized
        private fun takeJtl(id: String?): JtlHandoff? = pendingJtl?.takeIf { it.id == id }?.also { pendingJtl = null }

        @Synchronized
        private fun startInForeground(context: Context, intent: Intent) {
            check(!FilmExportController.state.value.running) { "已有显影任务正在导出" }
            FilmExportController.onStart()
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                FilmExportController.onFinish(false, "无法开始后台导出")
                throw e
            }
        }

        fun cancel(context: Context) {
            context.startService(
                Intent(context, FilmExportService::class.java).setAction(ACTION_CANCEL),
            )
        }
    }
}
