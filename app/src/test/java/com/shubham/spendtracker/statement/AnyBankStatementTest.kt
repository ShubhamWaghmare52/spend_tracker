package com.shubham.spendtracker.statement

import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Statements laid out the ways other banks export them. Every name, number and amount is made up. */
class AnyBankStatementTest {
    private fun csv(text: String, name: String? = null) = StatementParser.parse(SheetFile.read(text.trimIndent().toByteArray()), name)

    @Test fun sbiStyleCsvWithDebitAndCreditColumns() {
        val s = csv(
            """
            Account Name       :,Mr. ASHA RAVI KULKARNI
            Account Number     :,_00000012345678901
            IFSC Code          :,SBIN0001234
            Txn Date,Value Date,Description,Ref No./Cheque No.,Debit,Credit,Balance
            1 Nov 2026,1 Nov 2026,TO TRANSFER-UPI/DR/123456789012/TEA STALL/YESB/q123@ybl/UPI--,TRANSFER TO 4897,30.00,,970.00
            2 Nov 2026,2 Nov 2026,"BY TRANSFER-UPI/CR/210987654321/RAVI SHARMA/SBIN/ravi@oksbi/UPI--",TRANSFER FROM 1234,,"1,500.50","2,470.50"
            3 Nov 2026,3 Nov 2026,ATM WDL-ATM CASH 1234 PUNE,,500.00,,"1,970.50"
            ,,,,,,
            Total,,,,530.00,1500.50,
            """,
        )
        assertEquals("SBI", s.bank)
        assertEquals("8901", s.last4)
        assertEquals("ASHA RAVI KULKARNI", s.holder)
        assertEquals(3, s.lines.size)
        with(s.lines[0]) { assertEquals(LocalDate.of(2026, 11, 1), date); assertEquals(3000L, amountPaise); assertEquals(TxnType.DEBIT, type) }
        with(s.lines[1]) { assertEquals(150050L, amountPaise); assertEquals(TxnType.CREDIT, type); assertEquals(247050L, balancePaise) }
        with(Narration.read(s.lines[0], s.holder, s.bank)) { assertEquals("TEA STALL", payee); assertEquals("123456789012", upiRef) }
        assertEquals("RAVI SHARMA", Narration.read(s.lines[1], s.holder, s.bank).payee)
        assertEquals(Categorizer.CASH, Narration.read(s.lines[2], s.holder, s.bank).category)
    }

    @Test fun oneAmountColumnWithDrCrNewestFirstAndWrappedNarrations() {
        val s = csv(
            """
            Kotak Mahindra Bank
            Account No.,XXXXXXXX5678
            Sl. No.,Date,Description,Chq / Ref number,Amount,Dr / Cr,Balance,Dr / Cr
            1,03-11-2026,UPI/GROCER MART/312345678901/Groceries,UPI-312345678901,250.00,DR,"9,750.00",CR
            2,01-11-2026,NEFT/SALARY/WIDGET WORKS,NEFT123,"10,000.00",CR,"10,000.00",CR
            ,,for October,,,,,
            """,
        )
        assertEquals("Kotak", s.bank)
        assertEquals("5678", s.last4)
        // Oldest first, the wrapped line joined to its payment.
        assertEquals(listOf(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 3)), s.lines.map { it.date })
        assertEquals(TxnType.CREDIT, s.lines[0].type)
        assertEquals("NEFT/SALARY/WIDGET WORKS for October", s.lines[0].narration)
        assertEquals(TxnType.DEBIT, s.lines[1].type)
        with(Narration.read(s.lines[1], null, s.bank)) { assertEquals("GROCER MART", payee); assertEquals("312345678901", upiRef) }
    }

    @Test fun signedAmountsAndBalancesSettleTheDirection() {
        val signed = csv(
            """
            Date;Particulars;Amount;Balance
            2026-11-01;UPI/P2M/412345678901/BOOK SHOP/Books;-120.00;880.00
            2026-11-02;Refund;45.00;925.00
            """,
        )
        assertEquals(listOf(TxnType.DEBIT, TxnType.CREDIT), signed.lines.map { it.type })
        assertNull(signed.bank)

        // No sign and no Dr/Cr: the balance going down or up says which way.
        val unsigned = csv(
            """
            Date,Remarks,Amount,Balance
            01/11/2026,Opening,,1000.00
            02/11/2026,Payment,200.00,800.00
            03/11/2026,Received,50.00,850.00
            """,
        )
        assertEquals(listOf(TxnType.DEBIT, TxnType.CREDIT), unsigned.lines.map { it.type })
    }

    @Test fun readsDatesTheWayBanksWriteThem() {
        assertEquals(LocalDate.of(2026, 11, 5), Dates.parse("05/11/26"))
        assertEquals(LocalDate.of(2026, 11, 5), Dates.parse("05-11-2026 14:32:10"))
        assertEquals(LocalDate.of(2026, 11, 5), Dates.parse("05-Nov-2026"))
        assertEquals(LocalDate.of(2026, 11, 5), Dates.parse("5 November 2026"))
        assertEquals(LocalDate.of(2026, 11, 5), Dates.parse("Nov 5, 2026"))
        assertEquals(LocalDate.of(2026, 11, 5), Dates.parse("2026-11-05"))
        assertEquals(LocalDate.of(2026, 11, 5), Dates.parse("11/05/2026", dayFirst = false))
        assertEquals(LocalDate.of(2026, 11, 5), Dates.parse(46331.0))
        assertNull(Dates.parse(4883.92))
        assertNull(Dates.parse("Opening balance"))
    }

    @Test fun readsAmountsTheWayBanksWriteThem() {
        assertEquals(150050L to null, Amounts.parse("1,500.50"))
        assertEquals(-25000L to null, Amounts.parse("(250.00)"))
        assertEquals(-25000L to null, Amounts.parse("-250"))
        assertEquals(100000L to TxnType.DEBIT, Amounts.parse("1,000.00 Dr"))
        assertEquals(100000L to TxnType.CREDIT, Amounts.parse("₹1,000.00 CR"))
        assertNull(Amounts.parse("-"))
    }

    @Test fun xlsxWorkbooks() {
        val bytes = xlsx(
            listOf(
                listOf("ICICI Bank Limited"),
                listOf("S No.", "Value Date", "Transaction Date", "Cheque Number", "Transaction Remarks", "Withdrawal Amount (INR )", "Deposit Amount (INR )", "Balance (INR )"),
                listOf(1.0, 46327.0, 46327.0, null, "UPI/MILK DAIRY/milk@okicici/Payment/HDFC BANK/512345678901/x", 40.0, 0.0, 960.0),
            ),
        )
        val s = StatementParser.parse(SheetFile.read(bytes))
        assertEquals("ICICI Bank", s.bank)
        with(s.lines.single()) {
            assertEquals(LocalDate.of(2026, 11, 1), date)
            assertEquals(4000L, amountPaise)
            assertEquals(TxnType.DEBIT, type)
        }
        with(Narration.read(s.lines.single(), null, s.bank)) { assertEquals("MILK DAIRY", payee); assertEquals("512345678901", upiRef) }
    }

    @Test fun htmlTablesSavedAsXls() {
        val html = """
            <html><body><table>
            <tr><td colspan="3">Axis Bank Statement</td></tr>
            <tr><th>Tran Date</th><th>CHQNO</th><th>PARTICULARS</th><th>DR</th><th>CR</th><th>BAL</th></tr>
            <tr><td>01-11-2026</td><td></td><td>UPI/P2A/612345678901/RAVI&nbsp;SHARMA/UPI/HDFC Bank</td><td>300.00</td><td></td><td>700.00</td></tr>
            </table></body></html>
        """.trimIndent()
        val s = StatementParser.parse(SheetFile.read(html.toByteArray()))
        assertEquals("Axis Bank", s.bank)
        assertEquals("RAVI SHARMA", Narration.read(s.lines.single(), null, s.bank).payee)
    }

    @Test fun encryptedOrImageOnlyPdfsExplainWhyTheyCantBeRead() {
        val empty = assertThrows(NotAStatement::class.java) { SheetFile.read("%PDF-1.7 ...".toByteArray()) }
        assertEquals(true, empty.message!!.contains("scanned", ignoreCase = true))
        val locked = assertThrows(NotAStatement::class.java) { SheetFile.read("%PDF-1.7\n1 0 obj << /Encrypt 2 0 R >> endobj".toByteArray()) }
        assertEquals(true, locked.message!!.contains("password", ignoreCase = true))
    }

    @Test fun theBankComesFromTheIfscTheNameOrTheFileName() {
        assertEquals("SBI", BankNames.find(listOf("Branch: STATE BANK OF INDIA, PUNE"), null))
        assertEquals("Bank of India", BankNames.find(listOf("BANK OF INDIA - PUNE BRANCH"), null))
        assertEquals("Canara Bank", BankNames.find(listOf("IFSC: CNRB0001234"), null))
        assertEquals("Axis Bank", BankNames.find(emptyList(), "axis_statement_nov.csv"))
        assertNull(BankNames.find(listOf("Statement of account"), "statement.csv"))
    }

    @Test fun aStatementThatDoesntNameItsBankIsFiledUnderTheBankItMatches() {
        val zone = ZoneOffset.UTC
        val day = LocalDate.of(2026, 11, 1)
        val sms = (1..3).map { i ->
            Transaction(
                id = i.toLong(), amountPaise = i * 100L, type = TxnType.DEBIT, merchant = null, accountLast4 = null, source = TxnSource.SMS,
                sourceApp = "JK-BOBSMS-S", timestamp = day.atTime(9, i).toInstant(zone).toEpochMilli(), upiRef = null, category = "Other", rawText = "sms $i",
            )
        }
        val lines = (1..4).map { i -> StatementLine(day, "Payment $i", null, i * 100L, TxnType.DEBIT, null) }
        val plan = StatementImport.plan(BankStatement(null, null, null, lines), sms, zone)
        assertEquals("Bank of Baroda", plan.bank)
        assertEquals("Statement: Bank of Baroda", plan.add.single().parsed.sourceApp)
        // Imported again under no bank name, the same lines are recognised.
        val imported = sms + Transaction(
            id = 9, amountPaise = 400, type = TxnType.DEBIT, merchant = null, accountLast4 = null, source = TxnSource.STATEMENT,
            sourceApp = "Statement: Bank of Baroda", timestamp = 0, upiRef = null, category = "Other", rawText = plan.add.single().parsed.rawText,
        )
        assertEquals(0, StatementImport.plan(BankStatement(null, null, null, lines), imported, zone).add.size)
    }

    private fun xlsx(rows: List<List<Any?>>): ByteArray {
        val strings = mutableListOf<String>()
        val sheet = StringBuilder("""<?xml version="1.0"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
        rows.forEachIndexed { r, row ->
            sheet.append("""<row r="${r + 1}">""")
            row.forEachIndexed { c, v ->
                val ref = "${'A' + c}${r + 1}"
                when (v) {
                    null -> {}
                    is String -> { sheet.append("""<c r="$ref" t="s"><v>${strings.size}</v></c>"""); strings += v }
                    else -> sheet.append("""<c r="$ref"><v>$v</v></c>""")
                }
            }
            sheet.append("</row>")
        }
        sheet.append("</sheetData></worksheet>")
        val sst = strings.joinToString("", """<?xml version="1.0"?><sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""", "</sst>") {
            "<si><t>" + it.replace("&", "&amp;").replace("<", "&lt;") + "</t></si>"
        }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            fun put(name: String, text: String) { z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
            put("xl/workbook.xml", """<?xml version="1.0"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Statement" sheetId="1" r:id="rId1"/></sheets></workbook>""")
            put("xl/_rels/workbook.xml.rels", """<?xml version="1.0"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
            put("xl/sharedStrings.xml", sst)
            put("xl/worksheets/sheet1.xml", sheet.toString())
        }
        return out.toByteArray()
    }
}
