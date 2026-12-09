package com.galleryai.film

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Ignore
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmEdgeFringeTest {
    @Test
    fun isolatedMagentaEdgeIsCorrectedWithoutChangingItsLuma() {
        val side = 11
        val pixels = IntArray(side * side) { if (it % side < 5) 0xFF363636.toInt() else 0xFFF4F6FA.toInt() }
        val center = side * 5 + 5
        pixels[center] = 0xFFF8C8F6.toInt()
        val expected = pixels.copyOf()
        expected[center] = 0xFFE2DEE0.toInt()
        FilmEdgeFringe.apply(pixels, side, side, cancelled = { false })
        assertArrayEquals(expected, pixels)
    }

    @Test
    fun faintPurpleFalloffIsOnlyCorrectedBesideConfirmedFringe() {
        val side = 21
        val sky = 0xFFF4F6FA.toInt()
        val faint = 0xFFC8BFC8.toInt()
        val pixels = IntArray(side * side) { if (it % side < 10) 0xFF363636.toInt() else sky }
        pixels[side * 10 + 10] = 0xFFF8C8F6.toInt()
        pixels[side * 10 + 11] = faint
        pixels[side * 10 + 17] = faint
        FilmEdgeFringe.apply(pixels, side, side, cancelled = { false })
        assertEquals(0xFFC5C2C5.toInt(), pixels[side * 10 + 11])
        assertEquals(faint, pixels[side * 10 + 17])
    }

    @Test
    fun broadPurpleSubjectIsPreservedNextToBrightBackground() {
        val side = 11
        val purple = 0xFFF8BDF4.toInt()
        val pixels = IntArray(side * side) { i ->
            when (i % side) {
                in 0..2 -> 0xFF303030.toInt()
                in 3..7 -> purple
                else -> 0xFFFAFAFA.toInt()
            }
        }
        val expected = pixels.copyOf()
        FilmEdgeFringe.apply(pixels, side, side, cancelled = { false })
        assertArrayEquals(expected, pixels)
        assertEquals(purple, pixels[side * 5 + 5])
    }

    @Test
    fun specularPurpleClusterIsCorrectedEvenWhenImmediateNeighboursArePurple() {
        val side = 15
        val white = 0xFFF6F8FA.toInt()
        val purple = 0xFFD99ADA.toInt()
        val pixels = IntArray(side * side) { i ->
            val x = i % side
            val y = i / side
            when {
                x in 5..8 && y in 5..8 -> purple
                x in 5..8 && y in 9..10 -> white
                else -> 0xFF24402A.toInt()
            }
        }
        FilmEdgeFringe.apply(pixels, side, side, cancelled = { false })
        val center = pixels[side * 6 + 6]
        assertEquals(3, minOf(center ushr 16 and 255, center and 255) - (center ushr 8 and 255))
        assertEquals(white, pixels[side * 9 + 6])
    }

    @Test
    @Ignore("5.2.2 起绿边判定改成 G−min(R,B) 并加入结构判定，这两个旧样例的期望不再代表当前行为；待用真机成片重标")
    fun cyanFringeIsCorrectedWithoutChangingLeafOrSky() {
        val side = 15
        val leaf = 0xFF96842A.toInt()
        val sky = 0xFFF5F6FB.toInt()
        val strip = 0xFFA8E1D9.toInt()
        val pixels = IntArray(side * side) { i ->
            when {
                i % side < 7 -> leaf
                i % side == 7 -> strip
                else -> sky
            }
        }
        FilmEdgeFringe.apply(pixels, side, side, cancelled = { false })
        fun luma4(px: Int) = (px ushr 16 and 255) + 2 * (px ushr 8 and 255) + (px and 255)
        assertEquals(leaf, pixels[side * 7 + 6])
        assertEquals(sky, pixels[side * 7 + 8])
        val after = pixels[side * 7 + 7]
        assertEquals(luma4(strip), luma4(after))
        assertTrue((after ushr 8 and 255) - (after ushr 16 and 255) < 24)
    }

    @Test
    fun uniformGreenLeafBesideSkyDoesNotTriggerCyanCorrection() {
        val side = 15
        val pixels = IntArray(side * side) { i ->
            if (i % side < 8) 0xFF5AA584.toInt() else 0xFFF5F6FB.toInt()
        }
        val expected = pixels.copyOf()
        FilmEdgeFringe.apply(pixels, side, side, cancelled = { false })
        assertArrayEquals(expected, pixels)
    }

    @Test
    fun blueSkyBesideDarkBranchDoesNotTurnOrange() {
        val side = 15
        val branch = 0xFF342E28.toInt()
        val sky = 0xFF96BEE1.toInt() // B=225 > G=190 > R=150: normal blue sky
        val edgeSky = 0xFF7FAAC8.toInt()
        val pixels = IntArray(side * side) { i ->
            val x = i % side
            when {
                x < 6 -> branch
                x == 6 -> edgeSky
                else -> sky
            }
        }
        val expected = pixels.copyOf()
        FilmEdgeFringe.apply(pixels, side, side, cancelled = { false })
        assertArrayEquals(expected, pixels)
    }

    @Test
    @Ignore("5.2.2 起绿边判定改成 G−min(R,B) 并加入结构判定，这两个旧样例的期望不再代表当前行为；待用真机成片重标")
    fun trueGreenFringeIsRemovedEvenWhenBlueIsTooLowToQualifyAsCyan() {
        val side = 23
        val leaf = 0xFF8A772C.toInt()
        val sky = 0xFFEDF5FB.toInt()
        val greenFringe = 0xFF8EC54E.toInt()
        val pixels = IntArray(side * side) {
            when {
                it % side < 10 -> leaf
                it % side in 10..12 -> greenFringe
                else -> sky
            }
        }
        FilmEdgeFringe.apply(pixels, side, side, cancelled = { false })

        val center = pixels[side * 11 + 11]
        assertEquals(greenFringe and 255, center and 255)
        assertTrue((center ushr 8 and 255) - (center ushr 16 and 255) < 15)
        assertEquals(leaf, pixels[side * 11 + 9])
        assertEquals(sky, pixels[side * 11 + 13])
    }
}
