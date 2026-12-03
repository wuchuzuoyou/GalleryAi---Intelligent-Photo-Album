package com.galleryai.film

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmExportProgressTest {
    @Test
    fun parallelUpdatesNeverGoBackOrReachCompletionBeforeSaving() {
        val progress = FilmExportProgress().rendered(0.5f)
        assertEquals(49, progress.percent)
        assertEquals(progress, progress.rendered(0.2f))
        assertEquals(progress, progress.rendered(Float.NaN))
        assertEquals(94, progress.rendered(1f).percent)
        val saving = progress.rendered(1f).saving()
        assertEquals(95, saving.percent)
        assertFalse(saving.canCancel)
        assertEquals(saving, saving.rendered(1f))
    }

    @Test
    fun cancellationKeepsLateWorkerUpdatesFromRestartingProgress() {
        val progress = FilmExportProgress().rendered(0.25f)
        assertTrue(progress.canCancel)
        val stopping = progress.copy(phase = FilmExportProgress.Phase.CANCELLING)
        assertFalse(stopping.canCancel)
        assertEquals(stopping, stopping.rendered(1f))
    }
}
