package com.galleryai.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatDurationTest {

    @Test
    fun zero() = assertEquals("0:00", formatDuration(0))

    @Test
    fun secondsOnly() = assertEquals("0:59", formatDuration(59_000))

    @Test
    fun oneMinute() = assertEquals("1:00", formatDuration(60_000))

    @Test
    fun minuteAndSeconds() = assertEquals("1:01", formatDuration(61_000))

    @Test
    fun hours() = assertEquals("1:00:05", formatDuration(3_605_000))
}
