package com.galleryai.film

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galleryai.dcp.DcpCatalog
import com.galleryai.dcp.DcpLens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.UUID
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel

@RunWith(AndroidJUnit4::class)
class FilmSettingsDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun keepsMultipleDcpFilesAndPersistsThePreferredCalibration() {
        val base = instrumentation.targetContext
        val dir = Files.createTempDirectory(base.cacheDir.toPath(), "film-dcp-test").toFile()
        val isolated = object : ContextWrapper(base) {
            override fun getFilesDir(): File = dir
        }
        fun bytes(lens: String) = base.assets.open("dcp/xiaomi14u_$lens.dcp").use { it.readBytes() }
        try {
            val wide = bytes("wide")
            val tele = bytes("tele")
            assertEquals(FilmDcpStore.ImportResult.ADDED, FilmDcpStore.importBytes(isolated, wide, "wide.dcp"))
            assertEquals(FilmDcpStore.ImportResult.ADDED, FilmDcpStore.importBytes(isolated, tele, "tele.dcp"))
            assertEquals(FilmDcpStore.ImportResult.DUPLICATE, FilmDcpStore.importBytes(isolated, wide, "copy.dcp"))
            val items = FilmDcpStore.list(isolated)
            assertEquals(2, items.size)
            val first = items.single { it.fileName == "wide.dcp" }
            val second = items.single { it.fileName == "tele.dcp" }
            FilmDcpStore.assign(isolated, second.id, "24031PN0DC", DcpLens.WIDE)
            FilmDcpStore.prefer(isolated, first.id)
            val guess = DcpCatalog.LensGuess(DcpLens.WIDE, 23f, "Xiaomi 24031PN0DC", "Xiaomi 14 Ultra", true)
            assertEquals(first.id, FilmDcpStore.find(isolated, guess)?.item?.id)
            assertEquals(2, FilmDcpStore.list(isolated).size)
            FilmDcpStore.delete(isolated, first.id)
            assertEquals(second.id, FilmDcpStore.find(isolated, guess)?.item?.id)
            assertFalse(File(first.filePath).exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun remembersPreviewQualityAfterResetAndViewModelRecreation() {
        val base = instrumentation.targetContext
        val prefName = "film-quality-test-${UUID.randomUUID()}"
        val isolated = object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                base.getSharedPreferences(prefName, mode)
        }
        try {
            instrumentation.runOnMainSync {
                val original = FilmViewModel(isolated)
                try {
                    assertFalse(original.state.value.hiRes)
                    original.setHiRes(true)
                    original.reset()
                    assertTrue(original.state.value.hiRes)
                    val reopened = FilmViewModel(isolated)
                    try {
                        assertTrue(reopened.state.value.hiRes)
                        reopened.setHiRes(false)
                        reopened.reset()
                        assertFalse(reopened.state.value.hiRes)
                    } finally {
                        reopened.viewModelScope.cancel()
                    }
                } finally {
                    original.viewModelScope.cancel()
                }
            }
        } finally {
            base.deleteSharedPreferences(prefName)
        }
    }
}
