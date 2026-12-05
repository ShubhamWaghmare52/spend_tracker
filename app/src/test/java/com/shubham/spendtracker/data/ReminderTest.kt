package com.shubham.spendtracker.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ReminderTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(d: Int) = LocalDate.of(2026, 11, d).atStartOfDay(zone).toInstant().toEpochMilli() + 3_600_000

    @Test fun listsEachShareAndAddsAPayLink() {
        val text = Reminder.text("Rahul Kumar", listOf(Reminder.Owed("Dominos", at(4), 25000), Reminder.Owed(null, at(2), 10050)), "me@okaxis", zone)
        assertEquals(
            "Hi Rahul, a quick reminder about ₹100.50 for a payment (2 Nov), ₹250 for Dominos (4 Nov). That's ₹350.50 in all." +
                "\n\nYou can pay by UPI to me@okaxis, or tap: upi://pay?pa=me@okaxis&am=350.50&cu=INR&tn=Split\n\nThanks!",
            text,
        )
    }

    @Test fun noLinkWithoutAValidUpiId() {
        val text = Reminder.text("Amit", listOf(Reminder.Owed("Uber", at(3), 20000)), "not an id", zone)
        assertEquals("Hi Amit, a quick reminder about ₹200 for Uber (3 Nov).\n\nThanks!", text)
        assertTrue(Reminder.isUpiId("name.s-1@okhdfcbank"))
        assertFalse(Reminder.isUpiId("name@"))
        assertFalse(Reminder.isUpiId("name@ok axis"))
    }
}
