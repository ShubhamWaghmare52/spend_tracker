package com.shubham.spendtracker.statement

import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class StatementImportTest {
    private val zone = ZoneOffset.UTC
    private val nov1 = LocalDate.of(2026, 11, 1)
    private fun at(date: LocalDate, hour: Int, minute: Int = 0) = date.atTime(hour, minute).toInstant(zone).toEpochMilli()

    private var nextId = 1L
    private fun recorded(amount: Long, ts: Long, type: TxnType = TxnType.DEBIT, ref: String? = null, sender: String = "AD-HDFCBK-S", last4: String? = "1234") =
        Transaction(
            id = nextId++, amountPaise = amount, type = type, merchant = null, accountLast4 = last4, source = TxnSource.SMS,
            sourceApp = sender, timestamp = ts, upiRef = ref, category = "Other", rawText = "sms ${nextId}",
        )

    private fun line(amount: Long, date: LocalDate = nov1, ref: String? = null, type: TxnType = TxnType.DEBIT, narration: String? = null) =
        StatementLine(date, narration ?: (if (ref != null) "UPI-SHOP-x@ybl-YESB0-$ref-UPI" else "ACH D- SOME LENDER-T1"), ref, amount, type, null)

    private fun statement(vararg lines: StatementLine) = BankStatement("HDFC Bank", "1234", "ASHA RAVI KULKARNI", lines.toList())

    @Test fun paymentsWithTheirUpiReferenceAreAlreadyHere() {
        val plan = StatementImport.plan(statement(line(3000, ref = "123456789012"), line(5000, ref = "123456789013")),
            listOf(recorded(3000, at(nov1, 9), ref = "123456789012")), zone)
        assertEquals(1, plan.alreadyHere)
        assertEquals(listOf(5000L), plan.add.map { it.parsed.amountPaise })
        with(plan.add.single().parsed) {
            assertEquals(TxnSource.STATEMENT, source)
            assertEquals("Statement: HDFC Bank", sourceApp)
            assertEquals("1234", accountLast4)
            assertEquals("123456789013", upiRef)
        }
    }

    @Test fun withoutAReferenceTheSameAmountWithinADayMatchesOnce() {
        // Two ₹985 payments on the statement, one recorded (a day later, as a late SMS): one is new.
        val plan = StatementImport.plan(statement(line(98500), line(98500)), listOf(recorded(98500, at(nov1.plusDays(1), 8))), zone)
        assertEquals(1, plan.alreadyHere)
        assertEquals(1, plan.add.size)
        // Two days away is another payment.
        assertEquals(1, StatementImport.plan(statement(line(98500)), listOf(recorded(98500, at(nov1.plusDays(2), 8))), zone).add.size)
    }

    @Test fun aUpiAppNotificationCountsButAnotherBankDoesNot() {
        val gpay = recorded(20000, at(nov1, 13), sender = "Google Pay", last4 = null).copy(source = TxnSource.NOTIFICATION)
        assertEquals(1, StatementImport.plan(statement(line(20000)), listOf(gpay), zone).alreadyHere)
        val otherBank = recorded(20000, at(nov1, 13), sender = "JK-BOBSMS-S", last4 = "9999")
        assertEquals(1, StatementImport.plan(statement(line(20000)), listOf(otherBank), zone).add.size)
        val otherHdfcAccount = recorded(20000, at(nov1, 13), last4 = "5678")
        assertEquals(1, StatementImport.plan(statement(line(20000)), listOf(otherHdfcAccount), zone).add.size)
    }

    @Test fun newPaymentsAreTimedNextToTheirNeighbours() {
        val plan = StatementImport.plan(
            statement(line(1000, ref = "111111111111"), line(2000), line(3000, ref = "333333333333"), line(4000, date = nov1.plusDays(1))),
            listOf(recorded(1000, at(nov1, 9, 30), ref = "111111111111"), recorded(3000, at(nov1, 18), ref = "333333333333")),
            zone,
        )
        val times = plan.add.associate { it.parsed.amountPaise to it.parsed.timestamp }
        assertEquals(at(nov1, 9, 30) + 1000, times[2000L])
        // Nothing recorded that day: midday.
        assertEquals(at(nov1.plusDays(1), 12) + 3000, times[4000L])
    }

    @Test fun importingTheSameStatementAgainAddsNothing() {
        val s = statement(line(1000, ref = "111111111111"), line(2000))
        val first = StatementImport.plan(s, emptyList(), zone)
        val stored = first.add.map { r ->
            recorded(r.parsed.amountPaise, r.parsed.timestamp, ref = r.parsed.upiRef, sender = r.parsed.sourceApp)
                .copy(source = TxnSource.STATEMENT, rawText = r.parsed.rawText)
        }
        val again = StatementImport.plan(s, stored, zone)
        assertTrue(again.add.isEmpty())
        assertEquals(2, again.alreadyHere)
    }

    @Test fun narrationsSettleCategories() {
        val plan = StatementImport.plan(
            statement(line(50000, narration = "CASH DEPOSIT-652166XXXXXX1111-PUNE", type = TxnType.CREDIT)),
            emptyList(), zone,
        )
        assertEquals("Self transfer", plan.add.single().category)
    }

    @Test fun matchedNotificationWithoutAccountOrRefIsQueuedForEnrichment() {
        val gpay = recorded(20000, at(nov1, 13), ref = null, sender = "Google Pay", last4 = null).copy(source = TxnSource.NOTIFICATION)
        val plan = StatementImport.plan(statement(line(20000, ref = "987654321012")), listOf(gpay), zone)
        assertTrue(plan.add.isEmpty())
        assertEquals(1, plan.enrich.size)
        assertEquals("1234", plan.enrich.single().accountLast4)
        assertEquals("987654321012", plan.enrich.single().upiRef)
    }

    @Test fun aBlankPayeeOnARecordedCreditTakesTheNameTheStatementGives() {
        val credit = recorded(300000, at(nov1, 9), TxnType.CREDIT, ref = "123456789012", sender = "JX-BOBSMS-S", last4 = null)
        val plan = StatementImport.plan(
            statement(line(300000, ref = "123456789012", type = TxnType.CREDIT, narration = "UPI-RAVI KULKARNI-ravi.k@okaxis-OKAX0-123456789012-UPI")),
            listOf(credit), zone,
        )
        assertTrue(plan.add.isEmpty())
        assertEquals("RAVI KULKARNI", plan.enrich.single().merchant)
        // A payment that already has a payee keeps it.
        val named = credit.copy(merchant = "Ravi K")
        assertTrue(StatementImport.plan(statement(line(300000, ref = "123456789012", type = TxnType.CREDIT, narration = "UPI-RAVI KULKARNI-ravi.k@okaxis-OKAX0-123456789012-UPI")), listOf(named), zone).enrich.all { it.merchant == null })
    }

    @Test fun conflictingUpiRefsDoNotMatchAcrossAdjacentDays() {
        val nov30 = LocalDate.of(2026, 11, 30)
        val dec1 = LocalDate.of(2026, 12, 1)
        val existingDec1 = recorded(1000, at(dec1, 14), ref = "633500000001")
        val stmtNov30 = statement(line(1000, date = nov30, ref = "670000632420"))

        val plan = StatementImport.plan(stmtNov30, listOf(existingDec1), zone)
        assertEquals(0, plan.alreadyHere)
        assertEquals(1, plan.add.size)
        assertTrue(plan.enrich.isEmpty())
        assertEquals("670000632420", plan.add.single().parsed.upiRef)
    }
}
