package com.shubham.spendtracker.statement

import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class HdfcStatementTest {
    // Laid out like HDFC's net banking export; every name, number and amount is made up.
    private fun sheet(lines: List<List<Any?>>, bank: String = "HDFC BANK Ltd.        Page No .:   1"): XlsSheet {
        val rows = sortedMapOf<Int, Map<Int, Any>>()
        rows[0] = mapOf(0 to bank)
        rows[4] = mapOf(4 to "Account Branch :SOMEWHERE")
        rows[5] = mapOf(0 to "MR      ASHA RAVI KULKARNI", 4 to "Address :1 TEST ROAD")
        rows[14] = mapOf(0 to "Nomination  :  Registered", 4 to "Account No :50100000001234   OTHER")
        rows[20] = mapOf(0 to "Date", 1 to "Narration", 2 to "Chq./Ref.No.", 3 to "Value Dt", 4 to "Withdrawal Amt.", 5 to "Deposit Amt.", 6 to "Closing Balance")
        rows[21] = mapOf(0 to "********", 1 to "**********")
        lines.forEachIndexed { i, l -> rows[22 + i] = l.withIndex().filter { it.value != null }.associate { it.index to it.value!! } }
        rows[22 + lines.size] = mapOf(0 to "********")
        rows[25 + lines.size] = mapOf(0 to "STATEMENT SUMMARY  :-")
        rows[27 + lines.size] = mapOf(0 to 4883.92, 4 to 100.0)
        return XlsSheet(rows)
    }

    private fun line(date: String, narration: String, ref: String, out: Double?, inn: Double?, bal: Double) =
        listOf(date, narration, ref, date, out, inn, bal)

    @Test fun readsThePaymentsAndOnlyThem() {
        val s = StatementParser.parse(
            sheet(
                listOf(
                    line("01/11/26", "UPI-TEA STALL-********9876@YBL-YESB0YBLUPI-123456789012-UPI", "0000123456789012", 30.0, null, 970.0),
                    line("02/11/26", "UPI-RAVI SHARMA-ravi@okaxis-SBIN0000001-210987654321-UPI", "0000210987654321", null, 1500.5, 2470.5),
                ),
            ),
        )
        assertEquals("HDFC Bank", s.bank)
        assertEquals("1234", s.last4)
        assertEquals("ASHA RAVI KULKARNI", s.holder)
        assertEquals(2, s.lines.size)
        with(s.lines[0]) {
            assertEquals(LocalDate.of(2026, 11, 1), date)
            assertEquals(3000L, amountPaise)
            assertEquals(TxnType.DEBIT, type)
            assertEquals("123456789012", ref)
            assertEquals(97000L, balancePaise)
        }
        assertEquals(150050L, s.lines[1].amountPaise)
        assertEquals(TxnType.CREDIT, s.lines[1].type)
    }

    @Test fun refusesEmptyStatements() {
        assertThrows(NotAStatement::class.java) { StatementParser.parse(sheet(emptyList())) }
        assertThrows(NotAStatement::class.java) { StatementParser.parse(XlsSheet(mapOf(0 to mapOf(0 to "Hello", 1 to "World")))) }
    }

    private fun read(narration: String, ref: String? = null, holder: String? = "ASHA RAVI KULKARNI", type: TxnType = TxnType.DEBIT) =
        Narration.read(StatementLine(LocalDate.of(2026, 11, 1), narration, ref, 100, type, null), holder, "HDFC Bank")

    @Test fun readsPayeesFromEachKindOfLine() {
        with(read("UPI-TEA STALL-********9876@YBL-YESB0YBLUPI-123456789012-UPI")) {
            assertEquals("TEA STALL", payee); assertEquals("123456789012", upiRef); assertNull(category)
        }
        assertEquals("EASY LOANS LTD", read("UPI-AUTOPAY-EASY LOANS LTD-******OPAY@HDFCBANK-HDFC0MERUPI-104363184372-AUTOPAY").payee)
        assertEquals("ACME FINANCE LIMITED", read("ACH D- ACME FINANCE LIMITED-T0544016").payee)
        assertNull(read("ACH C- 1805096-NTARFND-01-12345").payee)
        with(read("IMPS-630813704682-WIDGET WORKS-BKID-XXXXXXX0803-SALARY")) { assertEquals("WIDGET WORKS", payee); assertEquals("630813704682", upiRef) }
        assertEquals("STREAMCO SUB", read("POS 652166XXXXXX1111 123456 06OCT26 21:35:33 STREAMCO SUB").payee)
        with(read("ATW-652166XXXXXX1111-S1ANKH03-PUNE")) { assertEquals(Categorizer.CASH, category) }
        with(read("CASH DEPOSIT-652166XXXXXX1111-PUNE", type = TxnType.CREDIT)) { assertEquals(Categorizer.SELF, category) }
        with(read("INTEREST PAID TILL 30-SEP-2026", type = TxnType.CREDIT)) { assertEquals(Categorizer.INCOME, category) }
        with(read("OCTOCT26 INSTAALERTCHG 1 SMS-EPR2731640888940")) { assertEquals("HDFC Bank charges", payee) }
        assertEquals("GREEN AGRO PRIVATE LIMITED", read("GREEN AGRO PRIVATE LIMITED DR - 12345 - GREEN AGRO PRIVATE LIMITED").payee)
    }

    @Test fun transfersInTheHoldersOwnNameAreSelfTransfers() {
        // Banks cut names to 20 characters.
        assertEquals(Categorizer.SELF, read("UPI-ASHA RAVI KULKARN-asha@okaxis-BARB0X-645708111291-UPI").category)
        assertEquals(Categorizer.SELF, read("UPI-ASHA KULKARNI-asha-2@okaxis-JIOP0000001-645708111292-UPI").category)
        assertEquals(Categorizer.SELF, read("NEFT CR-IBKL0NEFT01-SOME BANK LTD-ASHA RAVI KULKARNI-IBKLN123", type = TxnType.CREDIT).category)
        // Family with the same surname are not the holder.
        assertNull(read("UPI-MEERA RAVI KULKARNI-meera@okicici-BARB0X-667250556839-UPI").category)
        assertNull(read("UPI-ASHA RAVI KULKARNI-a@okaxis-BARB0X-1-UPI", holder = null).category)
        assertFalse(Narration.isHolder("ASHA", "ASHA RAVI KULKARNI"))
        assertTrue(Narration.isHolder("ASHA RAVI KULK", "ASHA RAVI KULKARNI"))
    }
}
