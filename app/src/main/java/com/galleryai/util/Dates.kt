package com.galleryai.util

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 照片流按天分组的日期标签(谷歌相册风格:今天/昨天/M月d日/yyyy年M月d日)。 */
object Dates {

    fun dayLabel(epochSeconds: Long): String {
        val date = Instant.ofEpochSecond(epochSeconds).atZone(ZoneId.systemDefault()).toLocalDate()
        val today = LocalDate.now()
        return when {
            date == today -> "今天"
            date == today.minusDays(1) -> "昨天"
            date.year == today.year -> date.format(CHINESE_MD)
            else -> date.format(CHINESE_YMD)
        }
    }

    /** 查看器顶部的时间说明,比分组标签更精确。 */
    fun fullLabel(epochSeconds: Long): String {
        val date = Instant.ofEpochSecond(epochSeconds).atZone(ZoneId.systemDefault())
        return date.format(DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm"))
    }

    /** 查看器顶栏大日期(yyyy年M月d日)。 */
    fun viewerDateLabel(epochSeconds: Long): String =
        Instant.ofEpochSecond(epochSeconds).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy年M月d日"))

    /** 查看器顶栏小时间(HH:mm)。 */
    fun viewerTimeLabel(epochSeconds: Long): String =
        Instant.ofEpochSecond(epochSeconds).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("HH:mm"))

    /** 快速滚动条气泡日期(不含时间)。 */
    fun tooltipLabel(epochSeconds: Long): String = viewerDateLabel(epochSeconds)

    /** 同一天的判定(本地时区)。 */
    fun sameDay(aSec: Long, bSec: Long): Boolean =
        Instant.ofEpochSecond(aSec).atZone(ZoneId.systemDefault()).toLocalDate() ==
            Instant.ofEpochSecond(bSec).atZone(ZoneId.systemDefault()).toLocalDate()

    private val CHINESE_MD = DateTimeFormatter.ofPattern("M月d日")
    private val CHINESE_YMD = DateTimeFormatter.ofPattern("yyyy年M月d日")
}
