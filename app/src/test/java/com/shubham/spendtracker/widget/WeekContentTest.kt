package com.shubham.spendtracker.widget

import com.shubham.spendtracker.data.DailyLimit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeekContentTest {
    // Sunday to Saturday; today is Wednesday (3), so Thursday onwards hasn't happened.
    private val week = listOf(20_000L, 0L, 60_000L, 45_000L, 0L, 0L, 0L)

    @Test fun totalsTheWeekAndScalesBarsToTheBusiestDay() {
        val w = WeekContent.of(week, today = 3, limitPaise = 50_000, appLock = false, hideAmounts = false)
        assertEquals("₹1,250", w.amount)
        assertEquals(listOf(1f / 3, 0f, 1f, 0.75f, 0f, 0f, 0f), w.bars)
        assertEquals(DailyLimit.Level.OVER, w.levels[2])
        assertEquals(DailyLimit.Level.NEAR, w.levels[3])
        assertEquals("Today ₹450 · ₹50 left", w.detail)
        assertEquals(listOf("₹200", "", "₹600", "₹450", "", "", ""), w.labels)
    }

    @Test fun withoutALimitTheDetailIsJustToday() {
        val w = WeekContent.of(week, today = 3, limitPaise = 0, appLock = false, hideAmounts = false)
        assertEquals("Today ₹450", w.detail)
        assertTrue(w.levels.all { it == DailyLimit.Level.OK })
    }

    @Test fun overTheLimitToday() {
        val w = WeekContent.of(week, today = 2, limitPaise = 50_000, appLock = false, hideAmounts = false)
        assertEquals("Today ₹600 · over limit", w.detail)
    }

    @Test fun emptyWeekHasFlatBars() {
        val w = WeekContent.of(List(7) { 0L }, today = 0, limitPaise = 50_000, appLock = false, hideAmounts = false)
        assertEquals("₹0", w.amount)
        assertTrue(w.bars.all { it == 0f })
    }

    @Test fun appLockAndPrivacyModeHideAmountsAndTheBarPattern() {
        for ((lock, hide) in listOf(true to false, false to true)) {
            val w = WeekContent.of(week, today = 3, limitPaise = 50_000, appLock = lock, hideAmounts = hide)
            assertEquals("₹••••", w.amount)
            assertFalse(w.detail.contains("₹"))
            assertTrue(w.bars.all { it == 0f })
            assertTrue(w.labels.all { it.isEmpty() })
            assertTrue(w.levels.all { it == DailyLimit.Level.OK })
        }
    }

    @Test fun exactlyAtTheLimitIsReachedNotOver() {
        val w = WeekContent.of(listOf(50_000L, 0, 0, 0, 0, 0, 0), today = 0, limitPaise = 50_000, appLock = false, hideAmounts = false)
        assertEquals("Today ₹500 · limit reached", w.detail)
    }
}
