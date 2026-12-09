package com.galleryai.film

import com.galleryai.dcp.DcpCatalog
import com.galleryai.dcp.DcpLens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmDcpLibraryMatchTest {
    @Test
    fun exactLensMatchesBeforeCameraFallbackAndNeverUsesAnotherCamera() {
        val guess = guess(DcpLens.TELE)
        val entries = listOf(
            imported("global", "Xiaomi 14 Ultra", DcpLens.UNKNOWN, preferred = true),
            imported("other-body", "Xiaomi 17 Ultra", DcpLens.TELE, preferred = true),
            imported("other-lens", "Xiaomi 14 Ultra", DcpLens.WIDE, preferred = true),
            imported("newer", "Xiaomi 14 Ultra Rear Telephoto Camera", DcpLens.TELE, at = 30),
            imported("preferred", "24031PN0DC", DcpLens.TELE, at = 5, preferred = true),
            imported("unbound", "", DcpLens.TELE, preferred = true),
        )

        assertEquals(
            listOf("preferred", "newer", "global"),
            FilmDcpStore.rankedCandidates(entries, guess).map { it.id },
        )
        assertTrue(FilmDcpStore.sameBinding(entries[3], entries[4]))
    }

    @Test
    fun unreliableLensGuessUsesCameraWideDcpOnly() {
        val guess = guess(DcpLens.WIDE).copy(focal35 = null)
        val entries = listOf(
            imported("wide", "Xiaomi 14 Ultra", DcpLens.WIDE),
            imported("global", "XIAOMI-14 ULTRA", DcpLens.UNKNOWN),
        )

        assertEquals(listOf("global"), FilmDcpStore.rankedCandidates(entries, guess).map { it.id })
        assertTrue(FilmDcpStore.rankedCandidates(entries, guess.copy(camera = "", bodyLabel = null)).isEmpty())
    }

    @Test
    fun matchesDngUniqueCameraModelForOtherBrands() {
        val guess = DcpCatalog.LensGuess(
            lens = DcpLens.WIDE,
            focal35 = 35f,
            camera = "Canon EOS R5",
            bodyLabel = null,
            profileSourceBody = false,
            uniqueCameraModel = "Canon EOS R5m2",
        )
        val entry = imported("r5m2", "CANON EOS R5m2", DcpLens.UNKNOWN)

        assertEquals(listOf(entry), FilmDcpStore.rankedCandidates(listOf(entry), guess))
        assertTrue(FilmDcpStore.rankedCandidates(listOf(entry), guess.copy(uniqueCameraModel = "")).isEmpty())
    }

    @Test
    fun seventeenUltraSuperTeleFallsBackToTeleDcpBeforeGlobal() {
        val guess17 = DcpCatalog.LensGuess(
            lens = DcpLens.SUPER_TELE,
            focal35 = 120f,
            camera = "Xiaomi 25128PNA1C",
            bodyLabel = "Xiaomi 17 Ultra",
            profileSourceBody = false,
            uniqueCameraModel = "25128PNA1C-Xiaomi-Xiaomi",
        )
        val tele17 = imported("17u-tele", "25128PNA1C-Xiaomi-Xiaomi", DcpLens.TELE, at = 20)
        val global17 = imported("17u-global", "Xiaomi 17 Ultra", DcpLens.UNKNOWN, at = 30, preferred = true)

        assertEquals(
            listOf("17u-tele", "17u-global"),
            FilmDcpStore.rankedCandidates(listOf(global17, tele17), guess17).map { it.id },
        )

        val guess14 = guess(DcpLens.SUPER_TELE).copy(focal35 = 120f)
        val tele14 = imported("14u-tele", "Xiaomi 14 Ultra", DcpLens.TELE, at = 20)
        val global14 = imported("14u-global", "Xiaomi 14 Ultra", DcpLens.UNKNOWN, at = 10)
        assertEquals(
            listOf("14u-global"),
            FilmDcpStore.rankedCandidates(listOf(global14, tele14), guess14).map { it.id },
        )
    }

    private fun guess(lens: DcpLens) = DcpCatalog.LensGuess(
        lens, 75f, "Xiaomi 24031PN0DC", "Xiaomi 14 Ultra", true,
    )

    private fun imported(
        id: String,
        camera: String,
        lens: DcpLens,
        at: Long = 10,
        preferred: Boolean = false,
    ) = FilmDcpStore.Imported(id, "DCP", camera, lens, "", "", "", at, preferred)
}
