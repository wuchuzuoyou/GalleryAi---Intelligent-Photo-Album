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
}
