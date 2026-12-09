package com.galleryai.film

import android.content.ContentUris
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galleryai.MainActivity
import com.galleryai.ui.theme.GalleryAiTheme
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

@RunWith(AndroidJUnit4::class)
class AnyCamIntegrationDeviceTest {
    @Test
    fun visibleCameraSwitcherOpensAndSelectsTyp240(): Unit = runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val raw = File(context.filesDir, "anycam-device-fixtures/IMG_20261127_120713.dng")
        assertTrue(raw.isFile)
        val vm = FilmViewModel(context)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                scenario.onActivity { activity ->
                    activity.setContent {
                        val controller = remember { ThemeController(ColorSchemeMode.System) }
                        MiuixTheme(controller = controller) {
                            GalleryAiTheme { FilmScreen(vm, onClose = {}) }
                        }
                    }
                    vm.open(Uri.fromFile(raw))
                }
                withTimeout(45_000L) { vm.state.first { it.phase == FilmViewModel.Phase.READY } }
                val automation = inst.uiAutomation
                automation.serviceInfo = automation.serviceInfo.apply {
                    flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                        AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                }
                fun capture(name: String) {
                    val image = checkNotNull(automation.takeScreenshot())
                    try {
                        File(raw.parentFile, name).outputStream().use {
                            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                    } finally {
                        image.recycle()
                    }
                }
                fun tap(x: Float, y: Float) {
                    val now = android.os.SystemClock.uptimeMillis()
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val event = MotionEvent.obtain(now, android.os.SystemClock.uptimeMillis(), action, x, y, 0)
                        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                        try {
                            assertTrue(automation.injectInputEvent(event, true))
                        } finally {
                            event.recycle()
                        }
                    }
                }
                fun press(tag: String, label: String, fallback: (() -> Unit)? = null) {
                    val deadline = android.os.SystemClock.uptimeMillis() + 4_000L
                    while (android.os.SystemClock.uptimeMillis() < deadline) {
                        val roots = (automation.windows.mapNotNull { it.root } + listOfNotNull(automation.rootInActiveWindow))
                            .filter { it.packageName?.toString() == context.packageName }
                        val matches = roots.flatMap {
                            it.findAccessibilityNodeInfosByViewId(tag) + it.findAccessibilityNodeInfosByText(label)
                        }
                        for (match in matches) {
                            var candidate: AccessibilityNodeInfo? = match
                            while (candidate != null) {
                                if (candidate.isEnabled && candidate.isClickable &&
                                    candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
                                candidate = candidate.parent
                            }
                        }
                        android.os.SystemClock.sleep(150)
                    }
                    if (fallback != null) {
                        fallback()
                        return
                    }
                    capture("engine-switch-error.png")
                    error("Could not click $tag in the AnyCam test screen")
                }
                press("anycam_camera_style", "切换机型风格") {
                    // The 14 Ultra test device uses its 1440 × 3200 portrait display.
                    val size = context.resources.displayMetrics
                    check(size.widthPixels == 1440 && size.heightPixels in 3000..3200)
                    tap(720f, 1620f)
                }
                android.os.SystemClock.sleep(400)
                capture("engine-switch-menu.png")
                press("anycam_style_leica_m240p", "Leica M (Typ 240)显影") {
                    val size = context.resources.displayMetrics
                    check(size.widthPixels == 1440 && size.heightPixels in 3000..3200)
                    tap(720f, 2495f)
                }
                withTimeout(40_000L) {
                    vm.state.first {
                        it.engine == FilmEngines.LEICA_M240 && it.phase == FilmViewModel.Phase.READY
                    }
                }
                inst.waitForIdleSync()
                capture("engine-switch-phone.png")
            } finally {
                inst.runOnMainSync { vm.reset() }
            }
        }
    }

    @Test
    fun switchesCameraKeepsParametersAndExportsAllLeicas(): Unit = runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val rawFile = File(context.filesDir, "anycam-device-fixtures/IMG_20261127_120713.dng")
        assertTrue(rawFile.isFile)
        val source = Uri.fromFile(rawFile)
        val model = FilmViewModel(context)
        val exportCollection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val id = MediaStore.Images.Media._ID
        val owner = MediaStore.Images.Media.OWNER_PACKAGE_NAME
        val resolver = context.contentResolver
        fun exports() = resolver.query(exportCollection, arrayOf(id), "$owner = ?", arrayOf(context.packageName), null)
            ?.use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getLong(0)) } }.orEmpty()
        val before = exports()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            inst.runOnMainSync { model.open(source) }
            suspend fun ready(engine: FilmEngines.FilmEngine): FilmViewModel.State {
                val state = withTimeout(60_000L) {
                    model.state.first {
                        it.engine == engine && (it.phase == FilmViewModel.Phase.READY || it.phase == FilmViewModel.Phase.FAILED)
                    }
                }
                assertEquals(state.error, FilmViewModel.Phase.READY, state.phase)
                assertNotNull(state.preview)
                return state
            }
            ready(FilmEngines.FUJI_X100VI)
            val typ240 = FilmEngines.LEICA_M240
            val vivid = typ240.looks.single { it.asset == "vivid" }
            inst.runOnMainSync {
                model.selectEngine(typ240.id)
                model.selectLook(vivid)
                model.updateParams(model.state.value.params.copy(wb = "5100K,-0.003", ev = 0.25f))
            }
            ready(typ240)
            for (engine in listOf(FilmEngines.LEICA_M10R, FilmEngines.LEICA_M9, typ240)) {
                inst.runOnMainSync { model.selectEngine(engine.id) }
                val selection = ready(engine)
                if (engine == FilmEngines.LEICA_M9) assertEquals("auto", selection.params.wb)
            }
            val restoredSelection = model.state.value
            assertEquals(vivid, restoredSelection.look)
            assertEquals("5100K,-0.003", restoredSelection.params.wb)
            assertEquals(0.25f, restoredSelection.params.ev, 0f)

            for ((engine, wb) in listOf(
                typ240 to "5100K,-0.003",
                FilmEngines.LEICA_M10R to "4800K,0.003",
                FilmEngines.LEICA_M9 to "auto",
            )) {
                inst.runOnMainSync {
                    model.selectEngine(engine.id)
                    model.updateParams(model.state.value.params.copy(wb = wb))
                }
                val expectedLook = ready(engine).look
                val existing = exports()
                val exportStart = System.currentTimeMillis()
                inst.runOnMainSync {
                    model.save { started -> Log.i("AnyCamPortTest", "${engine.displayName} export started=$started") }
                }
                val done = withTimeout(120_000L) {
                    FilmExportController.state.first { it.finishedAt >= exportStart }
                }
                assertEquals(done.message, true, done.lastOk)
                val newId = (exports() - existing).single()
                val jpeg = ContentUris.withAppendedId(exportCollection, newId)
                val exif = resolver.openInputStream(jpeg)!!.use { androidx.exifinterface.media.ExifInterface(it) }
                assertEquals(4096, exif.getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_IMAGE_WIDTH, 0))
                assertEquals(3072, exif.getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_IMAGE_LENGTH, 0))
                val metadata = checkNotNull(FilmTag.read(context, jpeg))
                assertEquals(engine.id, metadata.engineId)
                assertEquals(expectedLook.asset, metadata.lookId)
                assertEquals(wb, metadata.toParams().wb)
                inst.runOnMainSync { model.open(source, metadata.toParams()) }
                assertEquals(expectedLook, ready(engine).look)
                Log.i("AnyCamPortTest", "${engine.displayName} full export 4096x3072 and recipe reload verified")
            }
        } finally {
            (exports() - before).forEach { created ->
                resolver.delete(ContentUris.withAppendedId(exportCollection, created), null, null)
            }
            inst.runOnMainSync { model.reset() }
            scenario.close()
        }
    }
}
