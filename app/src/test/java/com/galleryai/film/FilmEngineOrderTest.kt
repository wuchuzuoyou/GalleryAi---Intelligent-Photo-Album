package com.galleryai.film

import org.junit.Assert.assertEquals
import org.junit.Test

class FilmEngineOrderTest {
    private val fuji = FilmEngines.FUJI_X100VI.id
    private val m9 = FilmEngines.LEICA_M9.id
    private val jtl = FilmEngines.JTL.id
    private val builtIn = FilmEngines.ALL.map { it.id }

    @Test
    fun savedOrderKeepsKnownEntriesOnceAndAppendsNewEntries() {
        val choices = FilmEngineOrder.orderedChoices("$jtl,removed,$m9,$jtl", includeNative = true, includeJtl = true)
        assertEquals(listOf(jtl, m9) + builtIn.filter { it != m9 }, choices.map { it.id })
    }

    @Test
    fun firstEngineIsChosenFromSupportedEngines() {
        val order = "$jtl,$m9,$fuji"
        val native = FilmEngineOrder.orderedChoices(order, includeNative = true, includeJtl = false)
        val raster = FilmEngineOrder.orderedChoices("$m9,$jtl", includeNative = false, includeJtl = true)
        assertEquals(m9, native.first().id)
        assertEquals(listOf(jtl), raster.map { it.id })
        assertEquals(builtIn + jtl, FilmEngineOrder.orderedChoices(null, true, true).map { it.id })
    }

    @Test
    fun savingVisibleOrderRetainsAnUnavailableEnginePosition() {
        assertEquals(listOf(m9, jtl, fuji), FilmEngineOrder.mergeVisibleOrder(listOf(fuji, jtl, m9), listOf(m9, fuji)))
    }
}
