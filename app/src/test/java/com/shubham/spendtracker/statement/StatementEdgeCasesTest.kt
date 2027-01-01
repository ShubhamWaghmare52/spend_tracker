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

    private fun stored(date: LocalDate, narration: String, paise: Long, last4: String? = "5519", source: TxnSource = TxnSource.STATEMENT, ref: String? = null, id: Long = 7) = Transaction(
        id = id, amountPaise = paise, type = TxnType.DEBIT, merchant = null, accountLast4 = last4, source = source,
        sourceApp = if (source == TxnSource.STATEMENT) "Statement: Bank of Baroda" else "JD-BOBSMS-S",
        timestamp = date.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), upiRef = ref, category = "Other", rawText = "Bank of Baroda statement, $date: $narration",
    )
    private fun plan(existing: Transaction, last4: String?, vararg lines: StatementLine) =
        StatementImport.plan(BankStatement("Bank of Baroda", last4, null, lines.toList()), listOf(existing), ZoneOffset.UTC)

    @Test fun theNextDaysEqualPaymentIsNotLostToAnEarlierStatement() {
        val line = StatementLine(day, "ATM/CASH/PUNE 2", null, 50_000, TxnType.DEBIT, null)
        assertEquals(1, plan(stored(day.minusDays(1), "ATM/CASH/PUNE 1", 50_000), "5519", line).add.size)
        // An SMS can be a day off the statement's date.
        assertEquals(0, plan(stored(day.minusDays(1), "x", 50_000, source = TxnSource.SMS), "5519", line).add.size)
    }

    @Test fun theSameChargeOnASecondAccountIsAdded() {
        val line = StatementLine(day, "SMS CHARGES", null, 1_770, TxnType.DEBIT, null)
        assertEquals(1, plan(stored(day, "SMS CHARGES", 1_770, last4 = "2222"), "5519", line).add.size)
        assertEquals(0, plan(stored(day, "SMS CHARGES", 1_770), "5519", line).add.size)
    }

    @Test fun aThreeDigitSmsAccountMatchesTheStatementsFour() {
        val line = StatementLine(day, "SHOP", null, 5_000, TxnType.DEBIT, null)
        assertEquals(0, plan(stored(day, "x", 5_000, last4 = "519", source = TxnSource.SMS), "5519", line).add.size)
        assertEquals(1, plan(stored(day, "x", 5_000, last4 = "518", source = TxnSource.SMS), "5519", line).add.size)
    }

    @Test fun aReimportCorrectsAMisreadAmountOnALineWithAReference() {
        val n = "UPI/650000000333/10:00:00/UPI/tea@okaxis"
        val p = plan(stored(day, n, 10_000, ref = "650000000333"), "5519", StatementLine(day, n, null, 100_000, TxnType.DEBIT, null))
        assertEquals(listOf(100_000L) to listOf(7L), p.add.map { it.parsed.amountPaise } to p.stale.map { it.id })
    }

    @Test fun anOverdrawnBalancesOwnDrColumnIsRead() {
        val s = csv("Date,Description,Amount,Dr / Cr,Balance,Dr / Cr", "01/11/2026,A,100.00,DR,1000.00,DR", "02/11/2026,B,250.00,DR,1250.00,DR", "03/11/2026,C,50.00,CR,1200.00,DR")
        assertEquals(listOf(TxnType.DEBIT, TxnType.DEBIT, TxnType.CREDIT), s.lines.map { it.type })
    }

    @Test fun anOpeningBalanceSettlesTheFirstLineOfAOneAmountStatement() {
        val s = csv("Date,Remarks,Amount,Balance", "01/11/2026,Opening,,1000.00", "02/11/2026,Received,200.00,1200.00")
        assertEquals(TxnType.CREDIT, s.lines.single().type)
    }

    @Test fun aDatedFooterDoesntTurnTheListAround() {
        val s = csv("Date,Narration,Amount,Balance", "01/11/2026,A,100.00,900.00", "02/11/2026,B,100.00,800.00", "03/11/2026,C,100.00,700.00", "01/01/1999,Footer,10.00,")
        assertEquals(listOf("A", "B", "C") to List(3) { TxnType.DEBIT }, s.lines.map { it.narration } to s.lines.map { it.type })
    }
}
