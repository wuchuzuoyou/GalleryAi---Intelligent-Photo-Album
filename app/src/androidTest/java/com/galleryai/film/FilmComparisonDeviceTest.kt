package com.galleryai.film

import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galleryai.dcp.DcpParser
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FilmComparisonDeviceTest {
    @Test
    fun portraitDngComparisonMatchesDisplayOrientation(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixtures = File(context.filesDir, "anycam-device-fixtures")
        val viewModel = FilmViewModel(context)
        val profile = DcpParser.parseAsset(context, "dcp/xiaomi14u_wide.dcp", "wide")
        for (orientation in listOf(6, 8)) {
            val f = File(fixtures, "wide-orientation-$orientation.dng")
            assertTrue("Missing DNG fixture $orientation", f.isFile)
            val decoded = checkNotNull(BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply {
                inSampleSize = 8
                inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
            }))
            val comparison = checkNotNull(viewModel.loadBaseline(Uri.fromFile(f)))
            val session = FilmSession(f.absolutePath, profile)
            try {
                val prepared = session.prepare(512)
                assertTrue(decoded.width > decoded.height)
                assertTrue(prepared.height > prepared.width)
                assertEquals(prepared.width, comparison.width)
                assertEquals(prepared.height, comparison.height)
                val x = decoded.width / 5
                val y = decoded.height / 3
                val result = if (orientation == 6) {
                    comparison.getPixel(decoded.height - 1 - y, x)
                } else {
                    comparison.getPixel(y, decoded.width - 1 - x)
                }
                assertEquals("Orientation $orientation landmark", decoded.getPixel(x, y), result)
                Log.i("AnyCamPortTest", "DNG orientation $orientation before=${decoded.width}x${decoded.height} after=${prepared.width}x${prepared.height}")
            } finally {
                decoded.recycle()
                comparison.recycle()
                session.close()
            }
        }
    }
}
