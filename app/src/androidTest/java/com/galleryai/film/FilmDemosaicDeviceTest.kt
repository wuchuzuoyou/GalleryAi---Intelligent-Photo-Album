package com.galleryai.film

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galleryai.dcp.DcpParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.sqrt

@RunWith(AndroidJUnit4::class)
class FilmDemosaicDeviceTest {
    @Test
    fun suppressesChromaSpecklesInLowLightPortraitDng() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.getExternalFilesDir(null), "film_color_regression")
        val raw = File(directory, "indoor.dng")
        assumeTrue("Place the indoor DNG at ${raw.path}", raw.isFile)
        val profile = context.assets.open("dcp/xiaomi14u_tele.dcp").use {
            DcpParser.parse(it.readBytes(), "tele")
        }
        val look = context.assets.open("film/x100vi_provia.bin").use {
            X100Look.decode(it.readBytes(), "provia")
        }
        val session = FilmSession(raw.path, profile)
        try {
            session.prepare(4096)
            val bitmap = session.render(look, FilmEngineParams(dr = 200, ev = 0.5f, fast = false))
            try {
                assertEquals(3072, bitmap.width)
                assertEquals(4096, bitmap.height)
                val row = IntArray(340)
                var chromaEnergy = 0.0
                var lumaEnergy = 0.0
                val rows = 215
                for (y in 2600 until 2600 + rows) {
                    bitmap.getPixels(row, 0, row.size, 1120, y, row.size, 1)
                    for (x in 1 until row.size) {
                        val a = row[x]
                        val b = row[x - 1]
                        val r = (a shr 16 and 255) - (b shr 16 and 255)
                        val g = (a shr 8 and 255) - (b shr 8 and 255)
                        val blue = (a and 255) - (b and 255)
                        chromaEnergy += (r - g).toDouble() * (r - g) + (blue - g).toDouble() * (blue - g)
                        val luma = 0.2126 * r + 0.7152 * g + 0.0722 * blue
                        lumaEnergy += luma * luma
                    }
                }
                val count = rows * (row.size - 1)
                val chromaRms = sqrt(chromaEnergy / (count * 2))
                val lumaRms = sqrt(lumaEnergy / count)
                assertTrue("Unexpected chroma speckles: RMS $chromaRms", chromaRms < 5.5)
                assertTrue("Tile luminance detail changed: RMS $lumaRms", lumaRms in 7.0..11.0)
            } finally {
                bitmap.recycle()
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun rendersHighContrastDngsAndAllFourLenses() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.getExternalFilesDir(null), "film_color_regression")
        val shots = listOf(
            Shot("reflection", "tele", 4096, 1840, 1590, 648, 520),
            Shot("sky", "wide", 4096, 810, 1224, 684, 544),
            Shot("wide", "wide", 1024),
            Shot("ultra", "ultrawide", 1024),
            Shot("tele", "tele", 1024),
            Shot("super", "supertele", 1024),
        )
        assumeTrue("Place the six DNG fixtures in ${directory.path}", shots.all {
            File(directory, "${it.name}.dng").isFile
        })
        val look = context.assets.open("film/x100vi_provia.bin").use { X100Look.decode(it.readBytes(), "provia") }
        for (shot in shots) {
            val profile = context.assets.open("dcp/xiaomi14u_${shot.lens}.dcp").use {
                DcpParser.parse(it.readBytes(), shot.lens)
            }
            val raw = File(directory, "${shot.name}.dng")
            val session = FilmSession(raw.path, profile)
            try {
                val source = session.prepare(shot.longEdge)
                val bitmap = session.render(look, FilmEngineParams(fast = false))
                try {
                    assertEquals(shot.longEdge, maxOf(bitmap.width, bitmap.height))
                    assertEquals(source.width, bitmap.width)
                    assertEquals(source.height, bitmap.height)
                    val crop = if (shot.w > 0) {
                        Bitmap.createBitmap(bitmap, shot.x, shot.y, shot.w, shot.h)
                    } else bitmap
                    try {
                        when (shot.name) {
                            "reflection" -> assertCastLimit(crop, 250) { r, g, b ->
                                minOf(r, b) >= 126 && minOf(r, b) - g >= 12
                            }
                            "sky" -> assertCastLimit(crop, 4500) { r, g, b ->
                                g >= 135 && g - r >= 17 && b >= 80
                            }
                        }
                        File(directory, "${shot.name}.png").outputStream().use {
                            assertTrue(crop.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                    } finally {
                        if (crop !== bitmap) crop.recycle()
                    }
                } finally {
                    bitmap.recycle()
                }
            } finally {
                session.close()
            }
        }
    }

    private inline fun assertCastLimit(
        image: Bitmap,
        limit: Int,
        matches: (red: Int, green: Int, blue: Int) -> Boolean,
    ) {
        val row = IntArray(image.width)
        var count = 0
        for (y in 0 until image.height) {
            image.getPixels(row, 0, image.width, 0, y, image.width, 1)
            for (argb in row) {
                if (matches(argb shr 16 and 255, argb shr 8 and 255, argb and 255)) count++
            }
        }
        assertTrue("Strong color cast in regression crop: $count pixels (limit $limit)", count < limit)
    }

    private data class Shot(
        val name: String,
        val lens: String,
        val longEdge: Int,
        val x: Int = 0,
        val y: Int = 0,
        val w: Int = 0,
        val h: Int = 0,
    )
}
