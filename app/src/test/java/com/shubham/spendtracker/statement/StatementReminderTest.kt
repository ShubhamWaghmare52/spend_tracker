package com.shubham.spendtracker.statement

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class StatementReminderTest {
    private val zone = ZoneOffset.UTC
    private fun ms(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
    private val dec3 = LocalDate.of(2026, 12, 3)

    @Test fun suggestedEarlyInTheMonthUntilImportedOrPutOff() {
        assertTrue(StatementReminder.due(StatementReminder.State(), dec3, zone))
        assertFalse(StatementReminder.due(StatementReminder.State(), LocalDate.of(2026, 12, 11), zone))
        assertFalse(StatementReminder.due(StatementReminder.State(putOffMonth = "2026-12"), dec3, zone))
        assertTrue(StatementReminder.due(StatementReminder.State(putOffMonth = "2026-11"), dec3, zone))
        assertFalse(StatementReminder.due(StatementReminder.State(lastImportAt = ms(dec3.minusDays(5))), dec3, zone))
        assertTrue(StatementReminder.due(StatementReminder.State(lastImportAt = ms(dec3.minusDays(25))), dec3, zone))
    }
}
