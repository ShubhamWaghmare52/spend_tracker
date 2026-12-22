package com.shubham.spendtracker.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class RingTargetTest {
    private val wed = LocalDate.of(2026, 10, 21) // Wednesday

    @Test fun todayKeepsTheDailyLimitWithoutPace() {
        val t = ringTarget(Period.TODAY, 50_000, wed)
        assertEquals(50_000L, t.limit)
        assertNull(t.pace)
    }

    @Test fun weekIsSevenDailyLimitsPacedFromSunday() {
        val t = ringTarget(Period.WEEK, 50_000, wed)
        assertEquals(350_000L, t.limit)
        assertEquals(4f / 7, t.pace!!, 1e-6f)
        assertEquals(1f / 7, ringTarget(Period.WEEK, 50_000, LocalDate.of(2026, 10, 18)).pace!!, 1e-6f)
        assertEquals(1f, ringTarget(Period.WEEK, 50_000, LocalDate.of(2026, 10, 24)).pace!!, 1e-6f)
    }

    @Test fun monthUsesItsOwnLength() {
        val oct = ringTarget(Period.MONTH, 50_000, LocalDate.of(2026, 10, 25))
        assertEquals(50_000L * 31, oct.limit)
        assertEquals(25f / 31, oct.pace!!, 1e-6f)
        val feb = ringTarget(Period.MONTH, 50_000, LocalDate.of(2028, 2, 1)) // leap year
        assertEquals(50_000L * 29, feb.limit)
        assertEquals(1f / 29, feb.pace!!, 1e-6f)
    }

    @Test fun noLimitStaysZero() {
        assertEquals(0L, ringTarget(Period.MONTH, 0, wed).limit)
    }

    @Test fun lastMonthsStretchNeverRunsIntoThisMonth() {
        val zone = java.time.ZoneId.systemDefault()
        fun ms(d: LocalDate, h: Int = 0) = d.atTime(h, 0).atZone(zone).toInstant().toEpochMilli()
        // The 31st of March is further into its month than February is long.
        val today = LocalDate.of(2027, 3, 31)
        assertEquals(ms(LocalDate.of(2027, 2, 1)) to ms(LocalDate.of(2027, 3, 1)), previousWindow(Period.MONTH, today, ms(today, 18)))
        val mid = LocalDate.of(2027, 3, 10)
        assertEquals(ms(LocalDate.of(2027, 2, 1)) to ms(LocalDate.of(2027, 2, 10), 18), previousWindow(Period.MONTH, mid, ms(mid, 18)))
    }
}
