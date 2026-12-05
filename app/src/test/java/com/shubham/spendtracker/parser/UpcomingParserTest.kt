package com.shubham.spendtracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** Notices of coming debits, in the formats a real phone received (values changed). */
class UpcomingParserTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atStartOfDay(zone).toInstant().toEpochMilli()
    private fun parse(sender: String, body: String, received: Long) = UpcomingParser.parse(sender, body, received, zone)

    @Test fun bobCardAutopay() {
        val n = parse(
            "JX-BOBSMS-S",
            "Dear Customer, the payment of Rs. 1999.00 for StreamFlix will be auto debited via Debit Card XX2207 by 06/12/2026. If you wish to deactivate the Auto-Pay facility against ID Abc123, please login https://www.sihub.in/managesi/bankofbaroda. T&C apply -Bank of Baroda",
            at(2026, 12, 5) + 3_600_000,
        )!!
        assertEquals(199900L, n.amountPaise)
        assertEquals("StreamFlix", n.payee)
        assertEquals(at(2026, 12, 6), n.dueAt)
        assertEquals("2207", n.accountLast4)
    }

    @Test fun hdfcEMandate() {
        val n = parse(
            "JX-HDFCBK-S",
            "E-Mandate!\nRs.1450.00 will be deducted on 02/12/26, 00:00:00\nFor ACME FINANCE LTD mandate\nUMN abc@okhdfcbank\nMaintain Balance\n-HDFC Bank",
            at(2026, 11, 29),
        )!!
        assertEquals(145000L, n.amountPaise)
        assertEquals("ACME FINANCE LTD", n.payee)
        assertEquals(at(2026, 12, 2), n.dueAt)
    }

    @Test fun bobUpiMandate() {
        val n = parse(
            "JK-BOBSMS-S",
            "For upcoming mandate set for 2026-11-09 12:00:00 AM ,your A/C will be debited with 500.00 towards ACME AUTOPAY for the UPI Mandate, RRN 112233445566 -BOB",
            at(2026, 11, 7),
        )!!
        assertEquals(50000L, n.amountPaise)
        assertEquals("ACME AUTOPAY", n.payee)
        assertEquals(at(2026, 11, 9), n.dueAt)
    }

    @Test fun hdfcCardAutopay() {
        val n = parse(
            "AX-HDFCBK-S",
            "Alert: INR.1999.00 will be debited on 06/11/2026 from HDFC Bank Card 4410 for StreamFlix ID:Abc123 Act:https://1.hdfc.bank.in/x",
            at(2026, 11, 5),
        )!!
        assertEquals(199900L, n.amountPaise)
        assertEquals("StreamFlix", n.payee)
        assertEquals(at(2026, 11, 6), n.dueAt)
    }

    @Test fun loanEmiDue() {
        val n = parse(
            "AD-LNTFIN-S",
            "Dear Customer, EMI of Rs.4120.0/- for your ACME Finance loan is due on 03-Oct-2026. Click here https://crdg.in/x to pay on due date and avoid adverse impact on credit rating and additional charges.",
            at(2026, 9, 26),
        )!!
        assertEquals(412000L, n.amountPaise)
        assertEquals("ACME Finance", n.payee)
        assertEquals(at(2026, 10, 3), n.dueAt)
    }

    @Test fun billsRequestsAndPlansAreNotAutomaticDebits() {
        val day = at(2026, 10, 21)
        assertNull(parse("AD-AIRTEL-S", "Dear Customer, Your Airtel Black Bill of Rs 1439.02 is due for payment on 22-OCT-26 . Pay instantly using Airtel Thanks App. Ignore if already paid.", day))
        assertNull(parse("VM-AXISBK-S", "SHOP has requested money from you on Google Pay. On approving the request, INR 2798.00 will be debited from your A/c - Axis Bank", day))
        assertNull(parse("JZ-JIOPAY-S", "Your current plan Rs 799_84D for Jio number 9800000000 will expire on 29-Oct-26 10:58 Hrs. You have an upcoming plan of Rs 799", day))
        assertNull(parse("VM-HDFCBK-P", "Rs.1450.00 will be deducted on 02/12/26 For ACME mandate", day))
        assertNull(parse("JX-HDFCBK-S", "Rs.1,450.00 was debited from A/c XX7316 on 02/12/26", day))
    }

    @Test fun aDueDateFarFromTheNoticeIsAMisread() {
        assertNull(parse("JX-HDFCBK-S", "E-Mandate! Rs.100.00 will be deducted on 02/12/24 For ACME mandate", at(2026, 11, 29)))
    }

    @Test fun noticesAreNotPayments() {
        assertNull(SmsParser.parse("JK-BOBSMS-S", "For upcoming mandate set for 2026-11-09 12:00:00 AM ,your A/C will be debited with 500.00 towards ACME AUTOPAY for the UPI Mandate, RRN 112233445566 -BOB", 0L))
        assertNull(SmsParser.parse("AX-HDFCBK-S", "Alert: INR.1999.00 will be debited on 06/11/2026 from HDFC Bank Card 4410 for StreamFlix ID:Abc123", 0L))
    }
}
