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
