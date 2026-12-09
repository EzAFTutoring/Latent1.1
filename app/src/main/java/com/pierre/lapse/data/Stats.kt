package com.pierre.lapse.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime

/** Pure calculations behind the stats and profile screens. */
object Stats {

    private val zone: ZoneId get() = ZoneId.systemDefault()

    fun dateOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    fun activeDays(sessions: List<Session>): Set<LocalDate> =
        sessions.filter { it.focusMs > 0 }.map { dateOf(it.startedAt) }.toSet()

    fun loggedToday(sessions: List<Session>): Boolean = LocalDate.now(zone) in activeDays(sessions)

    /** Consecutive days with a session, ending today (or yesterday if today isn't logged yet). */
    fun currentStreak(sessions: List<Session>): Int {
        val days = activeDays(sessions)
        var d = LocalDate.now(zone)
        if (d !in days) d = d.minusDays(1)
        var n = 0
        while (d in days) {
            n++
            d = d.minusDays(1)
        }
        return n
    }

    fun longestStreak(sessions: List<Session>): Int {
        val days = activeDays(sessions).sorted()
        var best = 0
        var run = 0
        var prev: LocalDate? = null
        for (d in days) {
            run = if (prev != null && prev.plusDays(1) == d) run + 1 else 1
            if (run > best) best = run
            prev = d
        }
        return best
    }

    /** Focus milliseconds per calendar day. */
    fun focusByDay(sessions: List<Session>): Map<LocalDate, Long> {
        val map = HashMap<LocalDate, Long>()
        sessions.forEach { s -> map[dateOf(s.startedAt)] = (map[dateOf(s.startedAt)] ?: 0L) + s.focusMs }
        return map
    }

    fun lastNDays(sessions: List<Session>, n: Int): List<Pair<LocalDate, Long>> {
        val byDay = focusByDay(sessions)
        val today = LocalDate.now(zone)
        return (n - 1 downTo 0).map { back ->
            val d = today.minusDays(back.toLong())
            d to (byDay[d] ?: 0L)
        }
    }

    /** Running total of focus time over the last [n] days. */
    fun cumulative(sessions: List<Session>, n: Int): List<Pair<LocalDate, Long>> {
        var total = 0L
        return lastNDays(sessions, n).map { (d, ms) ->
            total += ms
            d to total
        }
    }

    /**
     * Focus minutes by weekday (row 0 = Monday) and hour of day, spreading each session across
     * the hours it ran in.
     */
    fun heatmap(sessions: List<Session>): Array<LongArray> {
        val grid = Array(7) { LongArray(24) }
        sessions.forEach { s ->
            var t = s.startedAt
            var remaining = s.focusMs
            var guard = 0
            while (remaining > 0 && guard < 10_000) {
                guard++
                val z: ZonedDateTime = Instant.ofEpochMilli(t).atZone(zone)
                val nextHour = z.withMinute(0).withSecond(0).withNano(0).plusHours(1).toInstant().toEpochMilli()
                val chunk = minOf(remaining, (nextHour - t).coerceAtLeast(1L))
                val row = z.dayOfWeek.value - DayOfWeek.MONDAY.value
                grid[row][z.hour] += chunk
                remaining -= chunk
                t += chunk
            }
        }
        return grid
    }

    fun totalFocus(sessions: List<Session>): Long = sessions.sumOf { it.focusMs }

    fun longestSession(sessions: List<Session>): Long = sessions.maxOfOrNull { it.focusMs } ?: 0L

    fun focusInMonth(sessions: List<Session>, month: YearMonth): Long =
        sessions.filter { YearMonth.from(dateOf(it.startedAt)) == month }.sumOf { it.focusMs }

    /** Percent change in focus time from last month to this month, or null if last month was empty. */
    fun monthOverMonth(sessions: List<Session>): Int? {
        val now = YearMonth.now(zone)
        val thisMonth = focusInMonth(sessions, now)
        val lastMonth = focusInMonth(sessions, now.minusMonths(1))
        if (lastMonth <= 0L) return null
        return (((thisMonth - lastMonth) * 100.0) / lastMonth).toInt()
    }

    fun byTag(sessions: List<Session>): List<Pair<String, Long>> =
        sessions.groupBy { it.tag ?: "Untagged" }
            .map { (tag, list) -> tag to list.sumOf { it.focusMs } }
            .sortedByDescending { it.second }
}
