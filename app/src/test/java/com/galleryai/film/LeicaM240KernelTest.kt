package com.galleryai.film

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LeicaM240KernelTest {
    private fun asset(): ByteArray = File("src/main/assets", LeicaM240Look.ASSET).readBytes()

    @Test
    fun matchesAnyCamKernelAcrossFilmModesAndFourDngs() {
        val look = LeicaM240Look.decode(asset())
        val rgb = FloatArray(3)
        val rendered = FloatArray(3)
        val cases = mutableSetOf<String>()
        var sampleCount = 0
        val fixture = javaClass.getResourceAsStream("/film/anycam_m240_kernel.tsv")
            ?: error("Missing AnyCam kernel fixture")
        fixture.bufferedReader().useLines { lines ->
            for (line in lines.drop(1)) {
                val fields = line.split('\t')
                val mode = LeicaM240Mode.valueOf(fields[0].uppercase(java.util.Locale.ROOT))
                val contrast = fields[1].toInt()
                val saturation = fields[2].toInt()
                val monochrome = fields[3].toBooleanStrict()
                for (channel in 0..2) rgb[channel] = fields[4 + channel].toFloat()
                LeicaM240Kernel(look, mode, contrast, saturation, monochrome).render(rgb, 1, rendered)
                for (channel in 0..2) {
                    assertEquals(line, fields[7 + channel].toFloat(), rendered[channel], 2e-5f)
                }
                cases += fields.take(4).joinToString(",")
                sampleCount++
            }
        }
        assertEquals(30, cases.size)
        assertEquals(2250, sampleCount)
    }

    @Test
    fun validatesAssetAndReadsBothHueSatMaps() {
        val bytes = asset()
        val mapping = LeicaM240Look.decode(bytes).adobe
        assertEquals(90, mapping.hueDivisions)
        assertEquals(30, mapping.satDivisions)
        assertEquals(2856f, mapping.illuminant1Kelvin, 0f)
        assertEquals(6504f, mapping.illuminant2Kelvin, 0f)
        assertEquals(8100, mapping.hueSat1.size)
        assertEquals(8100, mapping.hueSat2.size)
        assertTrue(runCatching { LeicaM240Look.decode(bytes.copyOf(bytes.size - 1)) }
            .exceptionOrNull() is IllegalArgumentException)
        bytes[0] = 0
        assertTrue(runCatching { LeicaM240Look.decode(bytes) }.exceptionOrNull() is IllegalArgumentException)
    }
}
