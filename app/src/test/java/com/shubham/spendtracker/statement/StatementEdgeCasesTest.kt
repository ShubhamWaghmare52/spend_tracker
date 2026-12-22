package com.shubham.spendtracker.statement

import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class StatementEdgeCasesTest {
    private fun csv(vararg rows: String) = StatementParser.parse(SheetFile.read(rows.joinToString("\n").toByteArray()))
    private val day = LocalDate.of(2026, 11, 2)

    @Test fun aLineNeverTakesThePaymentALaterLinesReferenceNames() {
        val recorded = Transaction(
            id = 7, amountPaise = 5_000, type = TxnType.DEBIT, merchant = "Tea", accountLast4 = "1319", source = TxnSource.SMS, sourceApp = "JD-BOBSMS-S",
            timestamp = day.atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), upiRef = "650000000111", category = "Food", rawText = "x",
        )
        val card = StatementLine(day, "PRCR/BAKERY/PUNE", null, 5_000, TxnType.DEBIT, null)
        val upi = StatementLine(day, "UPI/650000000111/10:00:00/UPI/tea@okaxis", null, 5_000, TxnType.DEBIT, null)
        val plan = StatementImport.plan(BankStatement("Bank of Baroda", "1319", null, listOf(card, upi)), listOf(recorded), ZoneOffset.UTC)
        assertEquals(listOf("BAKERY"), plan.add.map { it.parsed.merchant })
    }

    @Test fun aLongStatementKeepsItsEarlyAndLateYears() {
        val rows = (0..36).map { "${LocalDate.of(2023, 11, 5).plusMonths(it.toLong())},Shop $it,10.00,," }.map { it }
        val s = csv("Date,Narration,Debit,Credit,Balance", *rows.toTypedArray())
        assertEquals(37, s.lines.size)
    }

    @Test fun aStrayFarAwayDateIsStillDropped() {
        val s = csv("Date,Narration,Debit,Credit,Balance", "01/11/2026,A,10.00,,", "02/11/2026,B,10.00,,", "03/11/2026,C,10.00,,", "01/01/1999,Footer,10.00,,")
        assertEquals(3, s.lines.size)
    }

    @Test fun aUpiPaymentWithChargesInItsRemarkIsNotABankCharge() {
        val r = Narration.read(StatementLine(day, "UPI/DR/650000000222/CHAI POINT/SBIN/chai@oksbi/delivery charges", null, 5_000, TxnType.DEBIT, null), null, "SBI")
        assertEquals(Narration.Reading("CHAI POINT", "650000000222", null), r)
        assertEquals("Bills & Recharge", Narration.read(StatementLine(day, "SMS CHARGES/OCT", null, 1_500, TxnType.DEBIT, null), null, "SBI").category)
    }

    @Test fun oneColumnForWithdrawalsAndDepositsIsAnAmount() {
        val s = csv("Date,Narration,Withdrawal (Dr)/ Deposit (Cr),Balance", "01/11/2026,A,500.00(Cr),", "02/11/2026,B,200.00(Dr),")
        assertEquals(listOf(TxnType.CREDIT to 50_000L, TxnType.DEBIT to 20_000L), s.lines.map { it.type to it.amountPaise })
    }

    @Test fun drAndCrGluedToTheNumberAreRead() {
        assertEquals(50_000L to TxnType.CREDIT, Amounts.parse("500.00Cr"))
        assertEquals(50_000L to TxnType.DEBIT, Amounts.parse("500.00DR"))
        assertEquals(50_000L to TxnType.CREDIT, Amounts.parse("500.00 Cr"))
    }

    @Test fun aOneDayStatementListedNewestFirstKeepsItsDirections() {
        val s = csv("Date,Narration,Debit,Credit,Balance", "01/11/2026,Second,100.00,,800.00", "01/11/2026,First,100.00,,900.00")
        assertEquals(listOf(TxnType.DEBIT, TxnType.DEBIT), s.lines.map { it.type })
        assertEquals(listOf("First", "Second"), s.lines.map { it.narration })
    }

    @Test fun aHexRupeeSignInAnHtmlStatementIsNotPartOfTheAmount() {
        val html = "<table><tr><td>Date</td><td>Narration</td><td>Debit</td><td>Credit</td></tr>" +
            "<tr><td>01/11/2026</td><td>Shop</td><td>&#x20B9;1,250.00</td><td></td></tr></table>"
        assertEquals(125_000L, StatementParser.parse(SheetFile.read(html.toByteArray())).lines.single().amountPaise)
    }

    @Test fun aWrappedNameStartingWithTotalDoesNotEndTheList() {
        val s = csv("Date,Narration,Debit,Credit,Balance", "01/11/2026,UPI PAYMENT TO,10.00,,", ",TOTAL GAS AGENCY,,,", "02/11/2026,B,20.00,,", "Total,,30.00,,")
        assertEquals(listOf(1_000L, 2_000L), s.lines.map { it.amountPaise })
    }

    @Test fun anUnknownBanksStatementNamesNoBank() {
        assertEquals(null, com.shubham.spendtracker.parser.bankName("Statement: Bank"))
        assertEquals("HDFC Bank", com.shubham.spendtracker.parser.Deduper.bankOfSource("Statement: HDFC Bank + JD-HDFCBK-S"))
    }
}
