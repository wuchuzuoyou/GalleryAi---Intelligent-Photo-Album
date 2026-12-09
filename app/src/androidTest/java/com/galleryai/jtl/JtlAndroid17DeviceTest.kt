package com.galleryai.jtl

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android 17(API 37) 上 JTL 引擎是否可用的直接验证。
 *
 * 绕开 UI：直接走 JcamRuntime（真正拉起 libjtlrunner.so 的 Python 进程），
 * 只要 `import cv2` 能过，就会返回 view 事件；失败会抛 "显影进程已退出" 并带 engine.log 尾部。
 */
@RunWith(AndroidJUnit4::class)
class JtlAndroid17DeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val raw by lazy { File(context.filesDir, "anycam-device-fixtures/IMG_20261127_120713.dng") }

    @Test
    fun jtlPreviewRuns() {
        val log = StringBuilder()
        log.appendLine("platform sdk=${android.os.Build.VERSION.SDK_INT} release=${android.os.Build.VERSION.RELEASE}")
        log.appendLine("raw=${raw.path} exists=${raw.isFile} runtime=${JcamRuntime.available(context)}")
        check(raw.isFile) { "missing RAW ${raw.path}" }
        check(JcamRuntime.available(context)) { "jtl runner missing" }

        val session = JcamRuntime.open(context, Uri.fromFile(raw), "dng")
        var outcome = "no event"
        try {
            val t0 = System.currentTimeMillis()
            val event = session.run("preview", "vivid", 512)
            val ms = System.currentTimeMillis() - t0
            log.appendLine("event=${event.optString("event")} quick=${event.optBoolean("quick")} in ${ms}ms")
            val styled = BitmapFactory.decodeFile(session.file(event, "file").path)
            log.appendLine("styled=${styled?.width}x${styled?.height}")
            if (styled != null) {
                val row = IntArray(styled.width)
                styled.getPixels(row, 0, styled.width, 0, styled.height / 2, styled.width, 1)
                val distinct = row.toSet().size
                var sum = 0L
                for (p in row) sum += (p shr 16 and 0xff) + (p shr 8 and 0xff) + (p and 0xff)
                log.appendLine("center row distinct=$distinct meanChannel=${sum / (row.size * 3.0)}")
                val out = File(context.filesDir, "jtl-verify-preview.png")
                out.outputStream().use { styled.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                log.appendLine("saved=${out.path}")
                styled.recycle()
                check(distinct > 32) { "preview has no tonal detail" }
            }
            outcome = "OK"
        } catch (e: Throwable) {
            outcome = "FAILED: ${e.message}"
            log.appendLine("failure=${e.message}")
            throw e
        } finally {
            session.interrupt()
            log.appendLine("outcome=$outcome")
            File(context.filesDir, "jtl-verify.txt").writeText(log.toString())
        }
    }

    @Test
    fun jtlFastVsOriginalBenchmark() {
        check(raw.isFile) { "missing RAW ${raw.path}" }
        check(JcamRuntime.available(context)) { "jtl runner missing" }
        val log = StringBuilder()

        fun benchMode(originalEntry: Boolean, tag: String): Triple<android.graphics.Bitmap, Long, Long> {
            File(context.cacheDir, "jcam-preview-014").deleteRecursively()
            val tOpen = System.currentTimeMillis()
            val session = raw.inputStream().use {
                JcamRuntime.open(context, it, "dng", profile = "vivid", originalEntry = originalEntry)
            }
            try {
                val t0 = System.currentTimeMillis()
                val evQuick = session.run("preview", "vivid", 512)
                val tQuick = System.currentTimeMillis() - t0
                val t1 = System.currentTimeMillis()
                val evExact = session.run("exact", "vivid", 512)
                val tExact = System.currentTimeMillis() - t1
                val exactBmp = BitmapFactory.decodeFile(session.file(evExact, "file").path)!!
                val t2 = System.currentTimeMillis()
                val grainGrade = org.json.JSONObject().put("grain", 60)
                val evGrain = session.run("preview", "vivid", 512, grade = grainGrade)
                val tGrain = System.currentTimeMillis() - t2
                check(session.file(evGrain, "file").isFile)

                val t3 = System.currentTimeMillis()
                val evExp = session.run(
                    "export", "vivid", 512,
                    grade = org.json.JSONObject(),
                    options = org.json.JSONObject().put("format", "jpeg"),
                )
                val tExport = System.currentTimeMillis() - t3
                val jpegFile = session.file(evExp, "jpeg")
                val total = System.currentTimeMillis() - tOpen
                log.appendLine(
                    "[$tag] quick=${tQuick}ms exact=${tExact}ms grain=${tGrain}ms exportJpeg=${tExport}ms total=${total}ms jpegBytes=${jpegFile.length()} evQuick=${evQuick.optBoolean("quick")}",
                )
                return Triple(exactBmp, tExact, tExport)
            } finally {
                session.close()
            }
        }

        val (origBmp, _, _) = benchMode(originalEntry = true, tag = "ORIG")
        val (fastBmp, _, _) = benchMode(originalEntry = false, tag = "FAST")
        try {
            check(origBmp.width == fastBmp.width && origBmp.height == fastBmp.height) {
                "size mismatch ${origBmp.width}x${origBmp.height} vs ${fastBmp.width}x${fastBmp.height}"
            }
            val n = origBmp.width * origBmp.height
            val p0 = IntArray(n)
            val p1 = IntArray(n)
            origBmp.getPixels(p0, 0, origBmp.width, 0, 0, origBmp.width, origBmp.height)
            fastBmp.getPixels(p1, 0, fastBmp.width, 0, 0, fastBmp.width, fastBmp.height)
            var maxDiff = 0
            var sumDiff = 0L
            for (i in 0 until n) {
                val a = p0[i]; val b = p1[i]
                val dr = kotlin.math.abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF))
                val dg = kotlin.math.abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF))
                val db = kotlin.math.abs((a and 0xFF) - (b and 0xFF))
                val d = maxOf(dr, dg, db)
                if (d > maxDiff) maxDiff = d
                sumDiff += dr + dg + db
            }
            val meanDiff = sumDiff / (n * 3.0)
            log.appendLine("PARITY maxDiff=$maxDiff/255 meanDiff=${"%.4f".format(meanDiff)}/255")
            File(context.filesDir, "jtl-bench.txt").writeText(log.toString())
            android.util.Log.i("JtlBench", log.toString())
            check(maxDiff <= 3) { "Preview parity drift too large: maxDiff=$maxDiff" }
        } finally {
            origBmp.recycle()
            fastBmp.recycle()
        }
    }
}
