package com.shubham.spendtracker.parser

import com.shubham.spendtracker.data.Transaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Telling one payment reported twice from two payments. */
class DeduperTest {
    private fun stored(source: TxnSource, merchant: String?, ts: Long = 0L, ref: String? = null) = Transaction(
        id = 1, amountPaise = 25000, type = TxnType.DEBIT, merchant = merchant, accountLast4 = "1234",
        source = source, sourceApp = "VM-HDFCBK", timestamp = ts, upiRef = ref, category = "Food", rawText = "x",
    )

    private fun parsed(source: TxnSource, merchant: String?, ts: Long, raw: String = "y") = ParsedTxn(
        25000, TxnType.DEBIT, merchant, null, null, ts, source, "Google Pay", raw,
    )

    @Test fun smsAndNotificationMerge() {
        val old = stored(TxnSource.SMS, "swiggy@icici")
        val new = parsed(TxnSource.NOTIFICATION, "Swiggy", 60_000)
        val dup = Deduper.findDuplicate(new, listOf(old))
        assertNotNull(dup)
        val merged = Deduper.merge(dup!!, new)
        assertEquals("Swiggy", merged.merchant)
        assertEquals("Food", merged.category)
        assertEquals("VM-HDFCBK + Google Pay", merged.sourceApp)
    }

    @Test fun sameRefOppositeDirectionIsNotMergedButIsSelfTransfer() {
        val credit = stored(TxnSource.SMS, "*xy99@okaxis", ref = "666111000000").copy(type = TxnType.CREDIT, amountPaise = 200)
        val debitParsed = ParsedTxn(200, TxnType.DEBIT, "x@okaxis", "5678", "666111000000", 0, TxnSource.SMS, "JK-BOBTXN-S", "z")
        assertNull(Deduper.findDuplicate(debitParsed, listOf(credit)))

        val debit = credit.copy(id = 2, type = TxnType.DEBIT)
        assertEquals(2, Deduper.selfTransferPair(listOf(credit, debit)).size)
        assertEquals(0, Deduper.selfTransferPair(listOf(credit)).size)
        assertEquals(0, Deduper.selfTransferPair(listOf(credit, debit.copy(amountPaise = 999))).size)
    }

    @Test fun twoRealSmsPaymentsAreKept() {
        assertNull(Deduper.findDuplicate(parsed(TxnSource.SMS, "X", 30_000), listOf(stored(TxnSource.SMS, "X"))))
    }

    @Test fun outsideWindowIsNotDuplicate() {
        assertNull(Deduper.findDuplicate(parsed(TxnSource.NOTIFICATION, "X", 10 * 60_000), listOf(stored(TxnSource.SMS, "X"))))
    }

    private val hour = 60 * 60 * 1000L

    private val ach = "UPDATE: INR 3,180.00 debited from HDFC Bank XXXX7316 on 05-OCT-26. Info: ACH D- NORTHSTARFINANCE-T0000000000088."

    private val alert = "PAYMENT ALERT! INR 3180.00 deducted from HDFC Bank A/C No XX7316 towards NORTHSTAR FINANCE LTD UMRN: HDFC0000000000000099"

    private fun storedEmi(text: String, at: Long, amount: Long = 318000) = Transaction(
        id = 1, amountPaise = amount, type = TxnType.DEBIT, merchant = "NORTHSTARFINANCE", accountLast4 = null,
        source = TxnSource.SMS, sourceApp = "JD-HDFCBK-S", timestamp = at, upiRef = null, category = "Loans & EMI", rawText = text,
    )

    @Test fun oneEmiReportedTwiceIsOnePayment() {
        val later = SmsParser.parse("JX-HDFCBK-S", alert, 10 * hour)!!
        assertEquals(Deduper.STANDING_WINDOW_MS, Deduper.windowFor(later))
        assertNotNull(Deduper.findDuplicate(later, listOf(storedEmi(ach, 0))))
    }

    @Test fun ordinaryPaymentsHoursApartStayApart() {
        val upi = SmsParser.parse("VM-HDFCBK-S", "Sent Rs.3180.00 From HDFC Bank A/C *7316 To RAVI On 05/10/26 Ref 630100000001", 10 * hour)!!
        assertEquals(Deduper.WINDOW_MS, Deduper.windowFor(upi))
        assertNull(Deduper.findDuplicate(upi, listOf(storedEmi("Sent Rs.3180.00 From HDFC Bank A/C *7316 To RAVI", 0))))
    }

    @Test fun differentAmountsOrDaysStayApart() {
        val later = SmsParser.parse("JX-HDFCBK-S", alert, 10 * hour)!!
        assertNull(Deduper.findDuplicate(later, listOf(storedEmi(ach, 0, amount = 318001))))
        assertNull(Deduper.findDuplicate(later, listOf(storedEmi(ach, -15 * hour))))
    }

    @Test fun twoLendersEqualEmisOnOneDayAreTwoDebits() {
        fun ach(lender: String) = "UPDATE: INR 5,000.00 debited from HDFC Bank XXXX7316 on 05-OCT-26. Info: ACH D- $lender-T0000000000088."
        val first = SmsParser.parse("JD-HDFCBK-S", ach("FUNDONE"), 1_000L)!!
        val stored = Transaction(1, first.amountPaise, first.type, first.merchant, first.accountLast4, first.source, first.sourceApp, first.timestamp, null, "Other", first.rawText)
        val hour = 3_600_000L
        assertEquals(null, Deduper.findDuplicate(SmsParser.parse("JD-HDFCBK-S", ach("FUNDTWO"), hour)!!, listOf(stored)))
        assertEquals(stored, Deduper.findDuplicate(SmsParser.parse("JD-HDFCBK-S", ach("FUNDONE"), hour)!!, listOf(stored)))
        // The bank's other wording for one debit may spell the lender differently.
        val alert = "PAYMENT ALERT! INR 5000.00 deducted from HDFC Bank A/C No XX7316 towards FUNDONE FINANCE LTD UMRN: HDFC0000000000000099"
        assertEquals(stored, Deduper.findDuplicate(SmsParser.parse("JD-HDFCBK-S", alert, hour)!!, listOf(stored)))
    }

    @Test fun hyphenatedAutoPayIsAStandingDebit() {
        assertTrue(Deduper.isStandingDebit(TxnType.DEBIT, "Rs 1999 debited via Debit Card XX2207 for Auto-Pay ID Abc123"))
    }
}
