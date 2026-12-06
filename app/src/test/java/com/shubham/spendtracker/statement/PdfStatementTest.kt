package com.shubham.spendtracker.statement

import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.zip.Deflater

class PdfStatementTest {
    @Test fun parsesBobWorldPdfWithFlateStreamToUnicodeAndWrappedDescriptions() {
        val content = buildString {
            // Vertical header details (label above value), placed after table in stream to verify Y sorting.
            appendLine("BT /F1 8 Tf 40 720 Td (Account holder name) Tj ET")
            appendLine("BT /F1 10 Tf 40 706 Td (ASHA RAVI KULKARNI) Tj ET")
            appendLine("BT /F1 8 Tf 440 720 Td (Account number) Tj ET")
            appendLine("BT /F1 10 Tf 440 706 Td (04350100021319) Tj ET")
            appendLine("BT /F1 8 Tf 440 680 Td (IFSC code) Tj ET")
            appendLine("BT /F1 10 Tf 440 666 Td (BARB0CHINCH) Tj ET")

            // Table header
            appendLine("BT /F1 9 Tf 30 600 Td (Sr no) Tj 40 0 Td (Transaction date) Tj 75 0 Td (Value date) Tj 80 0 Td (Description) Tj 160 0 Td (Cheque number) Tj 70 0 Td (Debit) Tj 50 0 Td (Credit) Tj 50 0 Td (Balance) Tj ET")

            // Row 1: normal single-line BoB UPI payment
            appendLine("BT /F1 8 Tf 30 570 Td (1) Tj 40 0 Td (06 Dec 2025) Tj 75 0 Td (06 Dec 2025) Tj 80 0 Td (UPI/570664712951/15:24:27/UPI/q897630098@ybl/UPI) Tj 160 0 Td (-) Tj 70 0 Td (100.00) Tj 50 0 Td (-) Tj 50 0 Td (5,326.94 CR) Tj ET")

            // Row 2: vertically-centered Date/Amount/Balance with 2-line wrapped VPA description
            appendLine("BT /F1 8 Tf 225 545 Td (UPI/570646115458/17:49:28/UPI/9309054408@timecos) Tj ET")
            appendLine("BT /F1 8 Tf 30 540 Td (2) Tj 40 0 Td (06 Dec 2025) Tj 75 0 Td (06 Dec 2025) Tj 240 0 Td (-) Tj 70 0 Td (382.00) Tj 50 0 Td (-) Tj 50 0 Td (4,944.94 CR) Tj ET")
            appendLine("BT /F1 8 Tf 225 535 Td (m) Tj ET")

            // Row 3: NEFT credit with wrapped company name
            appendLine("BT /F1 8 Tf 225 510 Td (NEFT-IN22534043171949-NEXTBILLION TECHNOLOGY) Tj ET")
            appendLine("BT /F1 8 Tf 30 505 Td (3) Tj 40 0 Td (06 Dec 2025) Tj 75 0 Td (06 Dec 2025) Tj 240 0 Td (-) Tj 70 0 Td (-) Tj 50 0 Td (1.00) Tj 50 0 Td (4,945.94 CR) Tj ET")
            appendLine("BT /F1 8 Tf 225 500 Td (PRIVA) Tj ET")

            // Footer
            appendLine("BT /F1 8 Tf 220 30 Td (Page 1 of 43) Tj ET")
        }

        val pdf = buildFlatePdfWithToUnicode(content)
        val sheet = SheetFile.read(pdf)
        val stmt = StatementParser.parse(sheet)

        assertEquals("Bank of Baroda", stmt.bank)
        assertEquals("1319", stmt.last4)
        assertEquals("ASHA RAVI KULKARNI", stmt.holder)
        assertEquals(3, stmt.lines.size)

        assertEquals("UPI/570664712951/15:24:27/UPI/q897630098@ybl/UPI", stmt.lines[0].narration)
        assertEquals(10000L, stmt.lines[0].amountPaise)
        assertEquals(TxnType.DEBIT, stmt.lines[0].type)

        assertEquals("UPI/570646115458/17:49:28/UPI/9309054408@timecosm", stmt.lines[1].narration)
        assertEquals(38200L, stmt.lines[1].amountPaise)
        assertEquals(LocalTime.of(17, 49, 28), Narration.timeOf(stmt.lines[1].narration))

        assertEquals("NEFT-IN22534043171949-NEXTBILLION TECHNOLOGY PRIVA", stmt.lines[2].narration)
        assertEquals(TxnType.CREDIT, stmt.lines[2].type)
        assertEquals("NEXTBILLION TECHNOLOGY PRIVA", Narration.read(stmt.lines[2], stmt.holder, stmt.bank).payee)
    }

    @Test fun bobNarrationsAndCategoriesMatchAllStatementTypes() {
        val holder = "SHUBHAM VIJAY WAGHMARE"
        fun line(n: String, type: TxnType = TxnType.DEBIT, amt: Long = 10000L) =
            StatementLine(LocalDate.of(2026, 6, 8), n, null, amt, type, null)

        // PRCR card purchase
        val dmart = Narration.read(line("PRCR/DMART Kolhapur/KOLHAPUR", amt = 756816), holder, "Bank of Baroda")
        assertEquals("DMART Kolhapur", dmart.payee)
        assertEquals("Groceries", Categorizer.categorize(TxnType.DEBIT, dmart.payee, ""))

        val claude = Narration.read(line("PRCR/ANTHROPIC* CLAUDE SUB/+141523605", amt = 239900), holder, "Bank of Baroda")
        assertEquals("ANTHROPIC* CLAUDE SUB", claude.payee)
        assertEquals("Subscriptions", Categorizer.categorize(TxnType.DEBIT, claude.payee, ""))

        // BNA cash deposit machine
        val cdm = Narration.read(line("BNA/CDAR/XXXXXXXXXXXX5941/18-02-2026 19:00:56/SWT", TxnType.CREDIT), holder, "Bank of Baroda")
        assertEquals(Categorizer.SELF, cdm.category)
        assertEquals(LocalTime.of(19, 0, 56), Narration.timeOf("BNA/CDAR/XXXXXXXXXXXX5941/18-02-2026 19:00:56/SWT"))

        // CMS & ACHDR & Bank charges
        val cms = Narration.read(line("CMS/LANDTTW/202605020129736", amt = 526300), holder, "Bank of Baroda")
        assertEquals("LANDTTW", cms.payee)
        assertEquals("Loans & EMI", Categorizer.categorize(TxnType.DEBIT, cms.payee, ""))

        val fee = Narration.read(line("DCCHG_-_ANNUALFEE_OCT26SEP27_LIEN_REV", amt = 35400), holder, "Bank of Baroda")
        assertEquals("Bills & Recharge", fee.category)

        // BoB UPI with remark vs VPA
        val food = Narration.read(line("UPI/604318635444/00:40:14/UPI/7620174431@pz/briya"), holder, "Bank of Baroda")
        assertEquals("7620174431@pz", food.payee)
        assertEquals("604318635444", food.upiRef)

        val metro = Narration.read(line("UPI/571268327374/18:49:13/UPI/punemetroccadrandro"), holder, "Bank of Baroda")
        assertEquals("Travel", Categorizer.categorize(TxnType.DEBIT, metro.payee, ""))

        val vi = Narration.read(line("UPI/394985748313/20:39:47/UPI/vil.payu@hdfcbank/U"), holder, "Bank of Baroda")
        assertEquals("Bills & Recharge", Categorizer.categorize(TxnType.DEBIT, vi.payee, ""))

        val jioSip = Narration.read(line("UPI/108847493001/09:09:19/UPI/jioblackrock.sip.mf"), holder, "Bank of Baroda")
        assertEquals("Investments", Categorizer.categorize(TxnType.DEBIT, jioSip.payee, ""))

        // Self-transfer glued VPA vs family member sharing middle/last name
        val self = Narration.read(line("UPI/571054461025/21:03:24/UPI/waghmareshubham52-3"), holder, "Bank of Baroda")
        assertEquals(Categorizer.SELF, self.category)
        val family = Narration.read(line("UPI/115296134880/07:57:00/UPI/vijaywaghmare2002@o", TxnType.CREDIT), holder, "Bank of Baroda")
        assertFalse(family.category == Categorizer.SELF)
    }

    @Test fun bobUpiEmbeddedTimeSetsExactTimestamp() {
        val stmt = BankStatement(
            "Bank of Baroda", "1319", "SHUBHAM VIJAY WAGHMARE",
            listOf(StatementLine(LocalDate.of(2025, 12, 6), "UPI/570664712951/15:24:27/UPI/q897630098@ybl/UPI", null, 10000, TxnType.DEBIT, null)),
        )
        val plan = StatementImport.plan(stmt, emptyList(), ZoneOffset.UTC)
        val expected = LocalDate.of(2025, 12, 6).atTime(15, 24, 27).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals(expected, plan.add.single().parsed.timestamp)
    }

    /** Builds a valid PDF 1.5 with Flate-compressed content stream and a ToUnicode CMap. */
    private fun buildFlatePdfWithToUnicode(contentStream: String): ByteArray {
        val compressed = deflate(contentStream.toByteArray(Charsets.ISO_8859_1))
        val cmap = """
            /CIDInit /ProcSet findresource begin
            12 dict begin
            begincmap
            1 begincodespacerange <00> <FF> endcodespacerange
            2 beginbfchar
            <28> <0028>
            <29> <0029>
            endbfchar
            1 beginbfrange
            <20> <7E> <0020>
            endbfrange
            endcmap
        """.trimIndent().toByteArray(Charsets.ISO_8859_1)

        val out = ByteArrayOutputStream()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        w("%PDF-1.5\n")
        w("1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n")
        w("2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n")
        w("3 0 obj << /Type /Page /Parent 2 0 R /Resources << /Font << /F1 4 0 R >> >> /Contents 6 0 R >> endobj\n")
        w("4 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica /ToUnicode 5 0 R >> endobj\n")
        w("5 0 obj << /Length ${cmap.size} >>\nstream\n")
        out.write(cmap)
        w("\nendstream\nendobj\n")
        w("6 0 obj << /Filter /FlateDecode /Length ${compressed.size} >>\nstream\n")
        out.write(compressed)
        w("\nendstream\nendobj\n")
        w("%%EOF\n")
        assertTrue(out.size() > 100)
        return out.toByteArray()
    }

    private fun deflate(data: ByteArray): ByteArray {
        val d = Deflater()
        d.setInput(data)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }
}
