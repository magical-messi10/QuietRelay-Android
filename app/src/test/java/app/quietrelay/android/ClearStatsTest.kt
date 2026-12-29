package app.quietrelay.android

import org.junit.Assert.*
import org.junit.Test

class ClearStatsTest {
    @Test fun midnightAndRangesShareOneBoundary() {
        val midnight = java.time.LocalDate.of(2026,12,27).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val last = midnight - 1
        assertEquals(midnight,statsRange(StatsPeriod.TODAY,last,-1).second)
        assertEquals(midnight,statsRange(StatsPeriod.TODAY,midnight,-1).first)
        val data = mapOf(midnight / HOUR to 7, (midnight / HOUR - 1) to 2)
        assertEquals(7,statsBins(StatsPeriod.TODAY,data,midnight).first())
        assertEquals(9,statsBins(StatsPeriod.WEEK,data,midnight).sum())
        assertEquals(9,statsBins(StatsPeriod.MONTH,data,midnight).sum())
        assertEquals(0, statsDefaultIndex(StatsPeriod.TODAY, midnight))
        assertEquals(0, statsBins(StatsPeriod.TODAY,emptyMap(),midnight).sum())
    }

    @Test fun chartCountsOnlyAcceptedNotifications() {
        val sent = ActivityEntry("example.app", 0, "已提交", "", success = true)
        assertTrue(sent.forwarded)
        assertFalse(sent.copy(source = "", result = "测试已提交").forwarded)
        assertFalse(sent.copy(success = false, result = "重复通知").forwarded)
    }

    @Test fun eachEventBelongsToOneRollingHour() {
        val now = 24 * HOUR
        for (hours in listOf(6,12,24)) {
            for (age in listOf(-1L,0L,1L,HOUR-1,HOUR,hours*HOUR-1,hours*HOUR)) {
                val item = ActivityEntry("example.app", now-age, "已提交", "")
                val buckets = (0 until hours).filter { item.inPeriod(now,hours,it) }
                assertEquals(if (age in 0 until hours*HOUR) 1 else 0, buckets.size)
                assertEquals(item.inPeriod(now,hours,-1), buckets.isNotEmpty())
                if (age == 0L) assertEquals(hours-1,buckets.single())
            }
        }
    }
}
