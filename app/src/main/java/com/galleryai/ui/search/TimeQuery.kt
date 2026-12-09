package com.galleryai.ui.search

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * 时间表达解析(小米相册 `TimeReg` 的等价简化版,纯规则零依赖)。
 *
 * 把查询词里的时间表达("去年 / 今年3月 / 2024年 / 上个月 / 昨天 / 前天 /
 * 上周 / 夏天 / 2023年夏天")解析为 [startMs, endMs) 时间范围,供时间源过滤全量媒体;
 * 同时返回**剥离时间词后的残余查询**,让"去年 海边"这类组合词里
 * "海边"继续走其它源(与小米"时间 + 语义"组合查询同思路)。
 */
object TimeQuery {

    /** 时间范围(闭开区间,[label] 用于结果区标题)。 */
    data class TimeRange(
        val startMs: Long,
        val endMs: Long,
        val label: String,
        /** 剥离时间表达后的剩余查询词(可能为空)。 */
        val rest: String,
    )

    private val zone: ZoneId get() = ZoneId.systemDefault()

    private fun atStart(d: LocalDate): Long =
        d.atStartOfDay(zone).toInstant().toEpochMilli()

    private fun rangeOf(start: LocalDate, endExclusive: LocalDate, label: String): Pair<Long, Long> =
        atStart(start) to atStart(endExclusive)

    /** 季度 → (起始月, 结束月(含)). */
    private fun seasonMonths(word: String): Pair<Int, Int>? = when (word) {
        "春", "春天", "春季" -> 3 to 5
        "夏", "夏天", "夏季" -> 6 to 8
        "秋", "秋天", "秋季" -> 9 to 11
        "冬", "冬天", "冬季" -> 12 to 2
        else -> null
    }

    /**
     * 解析 [query] 中的时间表达。返回 null 表示没有时间表达。
     * 支持组合:解析后从 query 中移除命中的时间词,残余词放 [TimeRange.rest]。
     */
    fun parse(query: String, nowMs: Long = System.currentTimeMillis()): TimeRange? {
        val q = query.trim()
        if (q.isEmpty()) return null
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()

        // 结果收集:先匹配"最具体"的,命中即从 query 中挖掉
        var rest = q
        var found: Pair<Long, Long>? = null
        var label = ""

        fun consume(pattern: Regex, build: (MatchResult) -> Triple<Long, Long, String>?) {
            if (found != null) return
            val m = pattern.find(rest) ?: return
            val r = build(m) ?: return
            found = r.first to r.second
            label = r.third
            rest = (rest.removeRange(m.range)).trim()
        }

        // 1) 年月日 / 年月 / 年:2024年3月5日 · 2024-3-5 · 2024年3月 · 2024年 · 2024
        consume(Regex("(\\d{4})\\s*[年\\-/.]\\s*(\\d{1,2})\\s*[月\\-/.]\\s*(\\d{1,2})\\s*[日号]?")) { m ->
            val y = m.groupValues[1].toInt(); val mo = m.groupValues[2].toInt(); val d = m.groupValues[3].toInt()
            if (mo !in 1..12 || d !in 1..31) return@consume null
            val s = LocalDate.of(y, mo, 1).withDayOfMonth(d.coerceAtMost(LocalDate.of(y, mo, 1).lengthOfMonth()))
            val e = s.plusDays(1)
            rangeOf(s, e, "${y}年${mo}月${d}日").let { Triple(it.first, it.second, "${y}年${mo}月${d}日") }
        }
        consume(Regex("(\\d{4})\\s*年?\\s*(\\d{1,2})\\s*月")) { m ->
            val y = m.groupValues[1].toInt(); val mo = m.groupValues[2].toInt()
            if (mo !in 1..12) return@consume null
            val s = LocalDate.of(y, mo, 1)
            rangeOf(s, s.plusMonths(1), "${y}年${mo}月").let { Triple(it.first, it.second, "${y}年${mo}月") }
        }
        consume(Regex("(\\d{4})\\s*年")) { m ->
            val y = m.groupValues[1].toInt()
            val s = LocalDate.of(y, 1, 1)
            rangeOf(s, s.plusYears(1), "${y}年").let { Triple(it.first, it.second, "${y}年") }
        }
        // 2) YYYY年季节
        consume(Regex("(\\d{4})\\s*年\\s*(春天|夏天|秋天|冬天|春|夏|秋|冬|春季|夏季|秋季|冬季)")) { m ->
            val y = m.groupValues[1].toInt()
            val sm = seasonMonths(m.groupValues[2]) ?: return@consume null
            seasonRange(y, sm.first, sm.second, "${y}年${m.groupValues[2]}")
        }
        // 3) 相对词
        consume(Regex("近\\s*7\\s*天|最近(一)?周|最近七天")) { _ ->
            val s = today.minusDays(6)
            rangeOf(s, today.plusDays(1), "近7天").let { Triple(it.first, it.second, "近7天") }
        }
        consume(Regex("近\\s*30\\s*天|最近(一)?(个)?月|最近三十天")) { _ ->
            val s = today.minusDays(29)
            rangeOf(s, today.plusDays(1), "近30天").let { Triple(it.first, it.second, "近30天") }
        }
        consume(Regex("今天|今日")) { _ ->
            rangeOf(today, today.plusDays(1), "今天").let { Triple(it.first, it.second, "今天") }
        }
        consume(Regex("昨天|昨日")) { _ ->
            val s = today.minusDays(1)
            rangeOf(s, today, "昨天").let { Triple(it.first, it.second, "昨天") }
        }
        consume(Regex("前天")) { _ ->
            val s = today.minusDays(2)
            rangeOf(s, today.minusDays(1), "前天").let { Triple(it.first, it.second, "前天") }
        }
        consume(Regex("上(个)?(月|星期|周)")) { m ->
            when (m.groupValues[2]) {
                "月" -> {
                    val s = today.withDayOfMonth(1).minusMonths(1)
                    rangeOf(s, s.plusMonths(1), "上个月").let { Triple(it.first, it.second, "上个月") }
                }
                else -> weekRange(today.minusWeeks(1), "上周")
            }
        }
        consume(Regex("(这|本)(个)?(月|星期|周)")) { m ->
            when (m.groupValues[3]) {
                "月" -> {
                    val s = today.withDayOfMonth(1)
                    rangeOf(s, s.plusMonths(1), "本月").let { Triple(it.first, it.second, "本月") }
                }
                else -> weekRange(today, "本周")
            }
        }
        consume(Regex("去年|上一年")) { _ ->
            val s = LocalDate.of(today.year - 1, 1, 1)
            rangeOf(s, s.plusYears(1), "${today.year - 1}年").let { Triple(it.first, it.second, "${today.year - 1}年") }
        }
        consume(Regex("前年")) { _ ->
            val s = LocalDate.of(today.year - 2, 1, 1)
            rangeOf(s, s.plusYears(1), "${today.year - 2}年").let { Triple(it.first, it.second, "${today.year - 2}年") }
        }
        consume(Regex("今年|本年")) { _ ->
            val s = LocalDate.of(today.year, 1, 1)
            rangeOf(s, s.plusYears(1), "${today.year}年").let { Triple(it.first, it.second, "${today.year}年") }
        }
        // 4) 当年季节 / 单月 / 单日
        consume(Regex("(春天|夏天|秋天|冬天|春季|夏季|秋季|冬季|春|夏|秋|冬)")) { m ->
            val sm = seasonMonths(m.groupValues[1]) ?: return@consume null
            seasonRange(today.year, sm.first, sm.second, "${today.year}年${m.groupValues[1]}")
        }
        consume(Regex("(?<![0-9])(1[0-2]|[1-9])\\s*月(?![0-9])")) { m ->
            val mo = m.groupValues[1].toInt()
            val s = LocalDate.of(today.year, mo, 1)
            rangeOf(s, s.plusMonths(1), "${today.year}年${mo}月").let { Triple(it.first, it.second, "${today.year}年${mo}月") }
        }

        val f = found ?: return null
        return TimeRange(f.first, f.second, label, rest)
    }

    /** N 年 [m0, m1] 构成的季节范围(冬季跨年)。 */
    private fun seasonRange(year: Int, m0: Int, m1: Int, label: String): Triple<Long, Long, String> {
        return if (m0 <= m1) {
            val s = LocalDate.of(year, m0, 1)
            Triple(atStart(s), atStart(s.plusMonths((m1 - m0 + 1).toLong())), label)
        } else {
            // 冬季 12 月 → 次年 2 月
            val s = LocalDate.of(year, 12, 1)
            val e = LocalDate.of(year + 1, m1 + 1, 1)
            Triple(atStart(s), atStart(e), label)
        }
    }

    /** 以 [inWeek] 所在自然周(周一起)为范围。 */
    private fun weekRange(inWeek: LocalDate, label: String): Triple<Long, Long, String> {
        val s = inWeek.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return Triple(atStart(s), atStart(s.plusWeeks(1)), label)
    }
}
