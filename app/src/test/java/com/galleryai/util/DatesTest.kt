package com.galleryai.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class DatesTest {

    /** 取某天上午 10 点的 epoch 秒,避开时区/午夜边界 */
    private fun epochOf(date: LocalDate): Long =
        date.atTime(10, 0).atZone(ZoneId.systemDefault()).toEpochSecond()

    @Test
    fun todayLabel() {
        assertEquals("今天", Dates.dayLabel(epochOf(LocalDate.now())))
    }

    @Test
    fun yesterdayLabel() {
        assertEquals("昨天", Dates.dayLabel(epochOf(LocalDate.now().minusDays(1))))
    }

    @Test
    fun thisYearUsesShortChineseDate() {
        val today = LocalDate.now()
        val date = today.minusDays(3)
        if (date.year == today.year) {
            val expected = "${date.monthValue}月${date.dayOfMonth}日"
            assertEquals(expected, Dates.dayLabel(epochOf(date)))
        }
    }

    @Test
    fun previousYearsIncludeYear() {
        val date = LocalDate.now().minusYears(2)
        val label = Dates.dayLabel(epochOf(date))
        assertTrue("应包含年份: $label", label.startsWith("${date.year}年"))
        assertTrue("应包含月份: $label", label.contains("月"))
    }

    @Test
    fun sameDayMatchesSameLocalDay() {
        val base = epochOf(LocalDate.now().minusDays(5))
        val laterSameDay = LocalDate.now().minusDays(5).atTime(23, 30)
            .atZone(ZoneId.systemDefault()).toEpochSecond()
        assertTrue(Dates.sameDay(base, laterSameDay))
    }

    @Test
    fun sameDayRejectsNextDay() {
        val base = epochOf(LocalDate.now().minusDays(5))
        val nextDayEarly = LocalDate.now().minusDays(4).atTime(0, 30)
            .atZone(ZoneId.systemDefault()).toEpochSecond()
        assertFalse(Dates.sameDay(base, nextDayEarly))
    }
}
