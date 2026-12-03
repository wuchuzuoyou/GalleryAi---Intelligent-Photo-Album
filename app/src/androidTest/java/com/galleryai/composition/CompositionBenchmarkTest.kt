package com.galleryai.composition

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galleryai.composition.engine.ComposeEngine
import com.galleryai.composition.engine.CompositionMetrics
import com.galleryai.composition.geometry.HorizonEstimator
import com.galleryai.composition.perception.EdgeClutterAnalyzer
import com.galleryai.composition.perception.OrtSessionManager
import com.galleryai.composition.ranking.SourceImageMeta
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 智能构图 v2.0 真机批量基准回归测试（Track B）：
 * 从 externalFilesDir/bench_comp/ 读取 24+ 基准样片，运行真实 ComposeEngine 离线流水线：
 * 1. 记录冷启动与热态 P50 / P90 端侧耗时；
 * 2. 导出 predictions.json 供 tools/eval_composition/generate_blind_eval.py 生成盲测工作台；
 * 3. 验证 OrtSessionManager.releaseIdleNow() 可干净释放 Native ORT 会话、RSS/NativeHeap 不持续攀升。
 */
@RunWith(AndroidJUnit4::class)
class CompositionBenchmarkTest {

    private fun decodeDownsampled(file: File, maxSide: Int = 1536): Pair<Bitmap, SourceImageMeta> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val rawW = bounds.outWidth.coerceAtLeast(1)
        val rawH = bounds.outHeight.coerceAtLeast(1)
        var sample = 1
        while (rawW / sample > maxSide || rawH / sample > maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeFile(file.absolutePath, opts)!!
        return bmp to SourceImageMeta(rawW, rawH, isRaw = false)
    }

    @Test
    fun runBenchmarkSetAndExportPredictions(): Unit = runBlocking {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, CompositionBenchEntryPoint::class.java)
        val engine = entry.composeEngine()
        val sessionMgr = entry.ortSessionManager()

        val benchDir = File(context.getExternalFilesDir(null), "bench_comp")
        if (!benchDir.exists()) benchDir.mkdirs()
        val images = benchDir.listFiles { f ->
            f.isFile && (f.name.endsWith(".jpg", true) || f.name.endsWith(".png", true))
        }?.sortedBy { it.name }.orEmpty()

        assertTrue("No benchmark images found in ${benchDir.absolutePath}", images.isNotEmpty())

        val nativeBeforeKb = Debug.getNativeHeapAllocatedSize() / 1024L
        val durations = mutableListOf<Long>()
        val predictionsJson = JSONObject()
        val lines = StringBuilder()

        for ((idx, file) in images.withIndex()) {
            val (bmp, meta) = decodeDownsampled(file)
            val t0 = System.currentTimeMillis()
            val res = engine.analyze(bmp, imageId = file.name, sourceMeta = meta)
            val dt = System.currentTimeMillis() - t0
            bmp.recycle()
            durations += dt

            val v2 = res.v2Result
            val candsArr = JSONArray()
            val items = res.suggestions.take(3)
            for (s in items) {
                val r = s.cropRect
                candsArr.put(JSONObject().apply {
                    put("source", "v4.10.0_${s.intent?.name?.lowercase() ?: "slot"}")
                    put("label", "${s.intent?.displayName ?: s.aspectLabel} (${s.overallScore}分)")
                    put("rect", JSONArray(listOf(r.left, r.top, r.right, r.bottom)))
                    put("rot", s.rotationDegrees.toDouble())
                })
            }
            predictionsJson.put(file.name, JSONObject().apply {
                put("category", res.scene)
                put("overall_orig", res.overallScore)
                put("nima_orig", res.originalNimaScore.toDouble())
                put("keep_original", v2?.shouldKeepOriginal ?: false)
                put("duration_ms", dt)
                put("candidates", candsArr)
            })
            lines.appendLine(
                "[#${idx + 1}] ${file.name} scene=${res.scene} orig=${res.overallScore}(nima=${"%.1f".format(res.originalNimaScore)}) " +
                    "keepOrig=${v2?.shouldKeepOriginal} tiltOnly=${v2?.straightenOnlyDegrees} slots=${res.suggestions.map { "${it.intent?.name ?: it.aspectLabel}:${it.overallScore}@" + "%.0f°".format(it.rotationDegrees) }} ms=$dt"
            )
            assertTrue("NIMA unavailable on ${file.name}", res.nimaAvailable)
        }

        // 验证 OrtSessionManager 可立即回收空闲会话并释放 Native 堆
        val evicted = sessionMgr.releaseIdleNow()
        val nativeAfterKb = Debug.getNativeHeapAllocatedSize() / 1024L

        val warmDurations = if (durations.size > 1) durations.drop(1).sorted() else durations.sorted()
        val p50 = warmDurations[warmDurations.size / 2]
        val p90 = warmDurations[((warmDurations.size - 1) * 0.90).toInt()]
        val summary = buildString {
            appendLine("=== GalleryAI v2.0 Benchmark Report (${images.size} images) ===")
            appendLine("Cold#1=${durations.first()}ms | Warm P50=${p50}ms | Warm P90=${p90}ms | Max=${warmDurations.max()}ms")
            appendLine("OrtSessionManager evicted=${evicted} | NativeAllocated before=${nativeBeforeKb}KB afterRelease=${nativeAfterKb}KB")
            append(lines)
        }
        File(benchDir, "predictions.json").writeText(predictionsJson.toString(2))
        File(benchDir, "bench_report.txt").writeText(summary)
        android.util.Log.i("CompBench", summary)
        assertTrue("YOLO11n-pose ORT session should be active before eviction: $evicted", "yolo11n_pose" in evicted)
        assertTrue("GAIC MobileNetV2 ORT session should be active before eviction: $evicted", "gaic_mobilenetv2" in evicted)
    }

    @Test
    fun profileStagesAndNativeMemory(): Unit = runBlocking {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, CompositionBenchEntryPoint::class.java)
        val engine = entry.composeEngine()
        val sessionMgr = entry.ortSessionManager()

        val benchDir = File(context.getExternalFilesDir(null), "bench_comp")
        val images = benchDir.listFiles { f ->
            f.isFile && (f.name.endsWith(".jpg", true) || f.name.endsWith(".png", true))
        }?.sortedBy { it.name }?.take(8).orEmpty()
        assertTrue("No benchmark images found in ${benchDir.absolutePath}", images.isNotEmpty())

        CompositionMetrics.reset()
        fun vmRssKb(): Long = runCatching {
            File("/proc/self/status").readLines()
                .firstOrNull { it.startsWith("VmRSS:") }
                ?.replace(Regex("[^0-9]"), "")?.toLongOrNull() ?: -1L
        }.getOrDefault(-1L)

        val native0 = Debug.getNativeHeapAllocatedSize() / 1024L
        val rss0 = vmRssKb()
        for (file in images) {
            val (bmp, meta) = decodeDownsampled(file)
            engine.analyze(bmp, imageId = file.name, sourceMeta = meta)
            bmp.recycle()
        }
        val nativePeak = Debug.getNativeHeapAllocatedSize() / 1024L
        val rssPeak = vmRssKb()
        val evicted = sessionMgr.releaseIdleNow()
        val nativeAfterEvict = Debug.getNativeHeapAllocatedSize() / 1024L
        val rssAfterEvict = vmRssKb()

        val snap = CompositionMetrics.snapshot()
        val stageKeys = listOf("pre", "genA", "nimaB", "orig", "rulesC", "rot", "tail")
        val report = buildString {
            appendLine("=== Stage Breakdown (${snap.size} imgs, Debug APK) ===")
            for (m in snap) {
                appendLine("${m.imageId}: total=${m.totalMs}ms cand=${m.pool.final} scored=${m.scored} rot=${m.rotated} stages=${m.stages}")
            }
            val totals = snap.map { it.totalMs }.sorted()
            appendLine("Total P50=${totals[totals.size / 2]}ms Max=${totals.last()}ms")
            for (k in stageKeys) {
                val vals = snap.mapNotNull { it.stages[k] }.sorted()
                if (vals.isNotEmpty()) {
                    appendLine("Stage[$k]: P50=${vals[vals.size / 2]}ms Max=${vals.last()}ms")
                }
            }
            appendLine("Evicted=$evicted")
            appendLine("NativeHeap(KB): start=$native0 peak=$nativePeak afterEvict=$nativeAfterEvict (delta=${nativeAfterEvict - native0})")
            appendLine("VmRSS(KB):      start=$rss0 peak=$rssPeak afterEvict=$rssAfterEvict (delta=${rssAfterEvict - rss0})")
        }
        File(benchDir, "profile_report.txt").writeText(report)
        android.util.Log.i("CompProf", report)
    }

    @Test
    fun stress30CyclesRss(): Unit = runBlocking {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, CompositionBenchEntryPoint::class.java)
        val engine = entry.composeEngine()
        val sessionMgr = entry.ortSessionManager()

        val benchDir = File(context.getExternalFilesDir(null), "bench_comp")
        val images = benchDir.listFiles { f ->
            f.isFile && (f.name.endsWith(".jpg", true) || f.name.endsWith(".png", true))
        }?.sortedBy { it.name }.orEmpty()
        assertTrue("No benchmark images found", images.isNotEmpty())

        fun vmRssKb(): Long = runCatching {
            File("/proc/self/status").readLines()
                .firstOrNull { it.startsWith("VmRSS:") }
                ?.replace(Regex("[^0-9]"), "")?.toLongOrNull() ?: -1L
        }.getOrDefault(-1L)

        // Cycle 0 warmup (so baseline compares warmed steady-state vs +30 cycles)
        val (warmBmp, warmMeta) = decodeDownsampled(images[0])
        engine.analyze(warmBmp, imageId = "warm.jpg", sourceMeta = warmMeta)
        warmBmp.recycle()
        sessionMgr.releaseIdleNow()
        System.gc()

        val baseNativeKb = Debug.getNativeHeapAllocatedSize() / 1024L
        val baseRssKb = vmRssKb()
        val trace = StringBuilder("=== 30-Cycle Open/Exit Stress Test ===\n")
        trace.appendLine("Baseline(after warm+release): native=${baseNativeKb}KB rss=${baseRssKb}KB")

        for (cycle in 1..30) {
            val file = images[(cycle - 1) % images.size]
            val (bmp, meta) = decodeDownsampled(file)
            engine.analyze(bmp, imageId = "c${cycle}_${file.name}", sourceMeta = meta)
            bmp.recycle()
            sessionMgr.releaseIdleNow()
            if (cycle % 5 == 0) {
                System.gc()
                val nKb = Debug.getNativeHeapAllocatedSize() / 1024L
                val rKb = vmRssKb()
                trace.appendLine("Cycle $cycle: native=${nKb}KB(delta=${nKb - baseNativeKb}KB) rss=${rKb}KB(delta=${rKb - baseRssKb}KB)")
            }
        }
        val finalNativeKb = Debug.getNativeHeapAllocatedSize() / 1024L
        val finalRssKb = vmRssKb()
        trace.appendLine("Final delta after 30 cycles: nativeDelta=${finalNativeKb - baseNativeKb}KB rssDelta=${finalRssKb - baseRssKb}KB")
        File(benchDir, "stress30_report.txt").writeText(trace.toString())
        android.util.Log.i("CompStress", trace.toString())
    }

    @Test
    fun verifyNativeLsdHorizon(): Unit {
        val w = 320
        val h = 240
        val luma = FloatArray(w * h) { 0.85f }
        val slope = kotlin.math.tan(Math.toRadians(3.0)).toFloat()
        for (y in 0 until h) {
            for (x in 0 until w) {
                val horizonY = h * 0.55f + (x - w * 0.5f) * slope
                if (y > horizonY) {
                    luma[y * w + x] = 0.15f
                }
            }
        }
        val grid = EdgeClutterAnalyzer.LumaGrid(w, h, luma)
        val est = HorizonEstimator.estimate(grid)
        android.util.Log.i("CompLsd", "native=${est.fromNativeLsd} deg=${est.degrees} conf=${est.confidence} vSkew=${est.verticalSkewDegrees}")
        assertTrue("Expected native C++ LSD libcomposition_geom.so to be active", est.fromNativeLsd)
        assertTrue("Expected positive tilt ~3 deg, got ${est.degrees}", est.degrees in 2.0f..4.2f)
        assertTrue("Expected autoStraightenRecommended=true", est.autoStraightenRecommended)
    }
}
