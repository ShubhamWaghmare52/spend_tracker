package com.shubham.spendtracker.ingest

import com.shubham.spendtracker.parser.Deduper
import com.shubham.spendtracker.parser.TxnType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IngestLogTest {
    @Test fun personalNumbersAreNeverLogged() {
        assertEquals("a phone number", IngestLog.sender("919800000000"))
        assertEquals("a phone number", IngestLog.sender("+919800000000"))
        assertEquals("AX-HDFCBK-S", IngestLog.sender("AX-HDFCBK-S"))
    }

    @Test fun reportMasksNumbersInOlderLinesButKeepsDates() {
        val line = "2026-11-26 13:59:32  SMS from 919800000000: not a payment (personal number)"
        assertEquals("2026-11-26 13:59:32  SMS from a phone number: not a payment (personal number)", IngestLog.maskNumbers(line))
        val bank = "2026-12-04 09:33:23  SMS from JX-BOBSMS-S: saved #979 ₹100.00 DEBIT merchant=••• ref=•••"
        assertEquals(bank, IngestLog.maskNumbers(bank))
    }

    @Test fun aNotificationPostedTwiceIsLoggedOnce() {
        assertFalse(IngestLog.isRepeat("bhim|Win|₹50", now = 1_000))
        assertTrue(IngestLog.isRepeat("bhim|Win|₹50", now = 1_400))
        assertFalse(IngestLog.isRepeat("bhim|Other", now = 1_500))
        // Interleaved notifications don't reset each other's repeat window.
        assertTrue(IngestLog.isRepeat("bhim|Win|₹50", now = 1_600))
        assertFalse(IngestLog.isRepeat("bhim|Other", now = 60_000))
    }

    @Test fun hyphenatedAutoPayIsAStandingDebit() {
        assertTrue(Deduper.isStandingDebit(TxnType.DEBIT, "Rs 1999 debited via Debit Card XX2207 for Auto-Pay ID Abc123"))
    }
}
