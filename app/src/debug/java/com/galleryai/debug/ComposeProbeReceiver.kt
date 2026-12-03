package com.galleryai.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.galleryai.composition.ai.VisionEnhancer
import com.galleryai.composition.engine.ComposeEngine
import com.galleryai.composition.engine.EngineLog
import com.galleryai.composition.util.ImageUtils
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/**
 * 仅 debug 生效的构图引擎探针(广播触发)。
 *
 * 为什么需要它:性能测量此前必须"点亮屏幕 → 进查看器 → 点构图",设备一息屏或
 * 锁屏就全线失效(tap 无效、截图全黑),而且每一步都可能被布局变化打断。
 * 直接调引擎可以把测量变成一条命令,能批量跑基准集,也不受锁屏影响。
 *
 * 用法:
 *   adb shell am broadcast -a com.galleryai.DEBUG_COMPOSE_PROBE \
 *       --es path /sdcard/Pictures/x.jpg [--ez vision true]
 * 结果:logcat 的 ComposeProbe / ComposeEngine 标签,以及 files/metrics 下的
 *     指标 JSONL。(块注释里不要写"斜杠紧跟星号"——Kotlin 块注释可嵌套,会吞掉本体)
 *
 * 安全:[EngineLog].enabled 只有 debug 包才为 true,release 包收到广播直接忽略;
 * 该广播只读本机文件并做本地分析,不上传、不改文件。
 */
@AndroidEntryPoint
class ComposeProbeReceiver : BroadcastReceiver() {

    @Inject
    lateinit var engine: ComposeEngine

    @Inject
    lateinit var visionEnhancer: VisionEnhancer

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        if (!EngineLog.enabled) {
            Log.w(TAG, "ignored: probe is debug-only")
            return
        }
        val path = intent.getStringExtra("path")
        if (path.isNullOrBlank()) {
            Log.w(TAG, "missing --es path")
            return
        }
        val file = File(path)
        if (!file.exists()) {
            Log.w(TAG, "file not found: $path")
            return
        }
        val withVision = intent.getBooleanExtra("vision", false)
        val appContext = context.applicationContext
        val pending = goAsync()
        @Suppress("UNUSED_VARIABLE") val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        scope.launch {
            val started = System.currentTimeMillis()
            try {
                val bitmap = ImageUtils.loadBitmap(appContext, Uri.fromFile(file), 2048)
                if (bitmap == null) {
                    Log.e(TAG, "decode failed: $path")
                    return@launch
                }
                val result = engine.analyze(bitmap, imageId = path)
                Log.i(
                    TAG,
                    "probe ok file=${file.name} wall=${System.currentTimeMillis() - started}ms " +
                        "engine=${result.durationMs}ms candidates=${result.candidateCount} " +
                        "scored=${result.scoredCount} overall=${result.overallScore}"
                )
                if (withVision) {
                    val v = visionEnhancer.enhance(bitmap)
                    Log.i(
                        TAG,
                        "probe vision score=${v?.score ?: "n/a"} crops=${v?.crops?.size ?: 0} " +
                            "wall=${System.currentTimeMillis() - started}ms"
                    )
                }
            } catch (t: Throwable) {
                Log.e(TAG, "probe failed: $path", t)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION = "com.galleryai.DEBUG_COMPOSE_PROBE"
        private const val TAG = "ComposeProbe"
    }
}
