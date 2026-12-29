package app.quietrelay.android

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal const val HOUR = 3600000L
internal val ActivityEntry.forwarded get() = success && source.isNotBlank()

internal fun ActivityEntry.inPeriod(now: Long, hours: Int, selected: Int): Boolean {
    val age = now - at
    return age in 0 until hours * HOUR && (selected < 0 || hours - 1 - age / HOUR == selected.toLong())
}

internal fun hourRange(now: Long, hours: Int, selected: Int): String {
    val start = now - (hours - selected) * HOUR
    return stamp(start) + " – " + stamp(start + HOUR)
}

private val dayShortFormatter = DateTimeFormatter.ofPattern("M/d")
private val dayChineseFormatter = DateTimeFormatter.ofPattern("M 月 d 日")

internal fun statsDefaultIndex(period: StatsPeriod, now: Long): Int = when (period) {
    StatsPeriod.TODAY -> Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).hour
    StatsPeriod.WEEK -> 6
    StatsPeriod.MONTH -> 29
}

internal fun statsBins(period: StatsPeriod, hourlyStats: Map<Long, Int>, now: Long): List<Int> {
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when (period) {
        StatsPeriod.TODAY -> {
            val startHour = today.atStartOfDay(zone).toInstant().toEpochMilli() / HOUR
            List(24) { h -> hourlyStats[startHour + h] ?: 0 }
        }
        StatsPeriod.WEEK -> List(7) { d ->
            val dayStart = today.minusDays(6L - d).atStartOfDay(zone).toInstant().toEpochMilli() / HOUR
            (0L until 24L).sumOf { h -> hourlyStats[dayStart + h] ?: 0 }
        }
        StatsPeriod.MONTH -> List(30) { d ->
            val dayStart = today.minusDays(29L - d).atStartOfDay(zone).toInstant().toEpochMilli() / HOUR
            (0L until 24L).sumOf { h -> hourlyStats[dayStart + h] ?: 0 }
        }
    }
}

internal fun statsTickLabels(period: StatsPeriod, now: Long): List<String> {
    val today = date(now)
    return when (period) {
        StatsPeriod.TODAY -> listOf("00:00", "06:00", "12:00", "18:00", "24:00")
        StatsPeriod.WEEK -> listOf(
            today.minusDays(6).format(dayShortFormatter),
            today.minusDays(4).format(dayShortFormatter),
            today.minusDays(2).format(dayShortFormatter),
            "今天"
        )
        StatsPeriod.MONTH -> listOf(
            today.minusDays(29).format(dayShortFormatter),
            today.minusDays(19).format(dayShortFormatter),
            today.minusDays(9).format(dayShortFormatter),
            "今天"
        )
    }
}

internal fun statsBucketRange(period: StatsPeriod, now: Long, selected: Int): Pair<Long, Long> {
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when (period) {
        StatsPeriod.TODAY -> {
            val h = selected.coerceIn(0, 23)
            val start = today.atStartOfDay(zone).toInstant().toEpochMilli() + h * HOUR
            start to (start + HOUR)
        }
        StatsPeriod.WEEK -> {
            val d = selected.coerceIn(0, 6)
            val day = today.minusDays(6L - d)
            day.atStartOfDay(zone).toInstant().toEpochMilli() to day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        }
        StatsPeriod.MONTH -> {
            val d = selected.coerceIn(0, 29)
            val day = today.minusDays(29L - d)
            day.atStartOfDay(zone).toInstant().toEpochMilli() to day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        }
    }
}

internal fun statsBucketLabel(period: StatsPeriod, now: Long, selected: Int): String {
    val today = date(now)
    return when (period) {
        StatsPeriod.TODAY -> {
            val h = selected.coerceIn(0, 23)
            "%02d:00 – %02d:00".format(h, h + 1)
        }
        StatsPeriod.WEEK -> {
            val day = today.minusDays(6L - selected.coerceIn(0, 6))
            when (day) { today -> "今天"; today.minusDays(1) -> "昨天"; else -> day.format(dayChineseFormatter) }
        }
        StatsPeriod.MONTH -> {
            val day = today.minusDays(29L - selected.coerceIn(0, 29))
            when (day) { today -> "今天"; today.minusDays(1) -> "昨天"; else -> day.format(dayChineseFormatter) }
        }
    }
}

internal fun statsRange(period: StatsPeriod, now: Long, selected: Int): Pair<Long, Long> {
    if (selected >= 0) return statsBucketRange(period, now, selected)
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val start = when (period) {
        StatsPeriod.TODAY -> today.atStartOfDay(zone).toInstant().toEpochMilli()
        StatsPeriod.WEEK -> today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
        StatsPeriod.MONTH -> today.minusDays(29).atStartOfDay(zone).toInstant().toEpochMilli()
    }
    return start to today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
}

private fun date(at: Long) = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
