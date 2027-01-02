package com.shubham.spendtracker.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DailyLimitTest {
    @Test fun dailyLimitLevels() {
        assertEquals(DailyLimit.Level.OK, DailyLimit.level(79_900, 100_000))
        assertEquals(DailyLimit.Level.NEAR, DailyLimit.level(80_000, 100_000))
        assertEquals(DailyLimit.Level.OVER, DailyLimit.level(100_000, 100_000))
        assertEquals(DailyLimit.Level.OK, DailyLimit.level(500_000, 0))
    }
}
