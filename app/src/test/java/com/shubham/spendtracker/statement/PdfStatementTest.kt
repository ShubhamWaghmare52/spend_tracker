package com.shubham.spendtracker.statement

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnType
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.zip.Deflater

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PdfStatementTest {
    @Before fun setupPdfBox() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        PDFBoxResourceLoader.init(ctx)
        PdfReader.register(ctx)
    }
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
            appendLine("BT /F1 9 Tf 30 600 Td (Sr no) Tj 40 0 Td (Transaction date) Tj 75 0 Td (Value date) Tj 80 0 Td (Description) Tj 220 0 Td (Cheque number) Tj 70 0 Td (Debit) Tj 50 0 Td (Credit) Tj 50 0 Td (Balance) Tj ET")

            // Row 1: normal single-line BoB UPI payment
            appendLine("BT /F1 8 Tf 30 570 Td (1) Tj 40 0 Td (06 Dec 2025) Tj 75 0 Td (06 Dec 2025) Tj 80 0 Td (UPI/570664712951/15:24:27/UPI/q897630098@ybl/UPI) Tj 220 0 Td (-) Tj 70 0 Td (100.00) Tj 50 0 Td (-) Tj 50 0 Td (5,326.94 CR) Tj ET")

            // Row 2: vertically-centered Date/Amount/Balance with 2-line wrapped VPA description
            appendLine("BT /F1 8 Tf 225 545 Td (UPI/570646115458/17:49:28/UPI/9309054408@timecos) Tj ET")
            appendLine("BT /F1 8 Tf 30 540 Td (2) Tj 40 0 Td (06 Dec 2025) Tj 75 0 Td (06 Dec 2025) Tj 300 0 Td (-) Tj 70 0 Td (382.00) Tj 50 0 Td (-) Tj 50 0 Td (4,944.94 CR) Tj ET")
            appendLine("BT /F1 8 Tf 225 535 Td (m) Tj ET")

            // Row 3: NEFT credit with wrapped company name
            appendLine("BT /F1 8 Tf 225 510 Td (NEFT-IN22534043171949-NEXTBILLION TECHNOLOGY) Tj ET")
            appendLine("BT /F1 8 Tf 30 505 Td (3) Tj 40 0 Td (06 Dec 2025) Tj 75 0 Td (06 Dec 2025) Tj 300 0 Td (-) Tj 70 0 Td (-) Tj 50 0 Td (1.00) Tj 50 0 Td (4,945.94 CR) Tj ET")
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
        assertEquals("Food", food.category)

        // Personal truncated/new handles become Transfers, whereas QR merchant handles remain Other.
        assertEquals(Categorizer.TRANSFERS, Categorizer.categorize(TxnType.DEBIT, "7620174431@pz", ""))
        assertEquals(Categorizer.TRANSFERS, Categorizer.categorize(TxnType.DEBIT, "vijaywaghmare2002@o", ""))
        assertEquals(Categorizer.TRANSFERS, Categorizer.categorize(TxnType.DEBIT, "9876543210@ptys", ""))
        assertEquals(Categorizer.OTHER, Categorizer.categorize(TxnType.DEBIT, "q897630098@ybl", ""))
        assertEquals(Categorizer.OTHER, Categorizer.categorize(TxnType.DEBIT, "paytmqr281005@ptys", ""))
        assertEquals(Categorizer.OTHER, Categorizer.categorize(TxnType.DEBIT, "vyapar.123456@hdfc", ""))
        assertEquals(Categorizer.OTHER, Categorizer.categorize(TxnType.DEBIT, "gpay-11111111111@okbizaxi", ""))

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

    @Test fun ruledTableGridPdfExtractsMultiLineCellsAndSkipsPage2Headers() {
        val pdf = PDDocument().use { doc ->
            val colX = floatArrayOf(30f, 100f, 340f, 415f, 490f, 565f)
            val headers = listOf("Txn Date", "Description", "Debit", "Credit", "Balance")

            fun drawTableRow(cs: PDPageContentStream, yTop: Float, rowH: Float, cells: List<List<String>>, bold: Boolean = false) {
                val yBot = yTop - rowH
                for (c in 0 until colX.lastIndex) {
                    cs.addRect(colX[c], yBot, colX[c + 1] - colX[c], rowH)
                    cs.stroke()
                    val lines = cells.getOrElse(c) { emptyList() }
                    lines.forEachIndexed { i, text ->
                        cs.beginText()
                        cs.setFont(if (bold) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA, 8f)
                        cs.newLineAtOffset(colX[c] + 4f, yTop - 11f - i * 10f)
                        cs.showText(text)
                        cs.endText()
                    }
                }
            }

            // Page 1: header details + table header + 1 row with 3-line wrapped description inside one cell.
            val p1 = PDPage(PDRectangle.A4)
            doc.addPage(p1)
            PDPageContentStream(doc, p1).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 10f)
                cs.newLineAtOffset(30f, 780f)
                cs.showText("STATE BANK OF INDIA  A/C No: 000012349876  IFSC: SBIN0001234")
                cs.endText()

                drawTableRow(cs, 750f, 20f, headers.map { listOf(it) }, bold = true)
                drawTableRow(
                    cs, 730f, 40f,
                    listOf(
                        listOf("06-12-2025"),
                        listOf("TO TRANSFER-", "UPI/DR/570664712951/TEA STALL/", "SBIN/teastall@okicici/Chai"),
                        listOf("45.00"),
                        emptyList(),
                        listOf("9,955.00 CR"),
                    ),
                )
            }

            // Page 2: repeated table header + another row.
            val p2 = PDPage(PDRectangle.A4)
            doc.addPage(p2)
            PDPageContentStream(doc, p2).use { cs ->
                drawTableRow(cs, 780f, 20f, headers.map { listOf(it) }, bold = true)
                drawTableRow(
                    cs, 760f, 24f,
                    listOf(
                        listOf("07-12-2025"),
                        listOf("BY TRANSFER-NEFT-HDFC0001234-ACME CORP"),
                        emptyList(),
                        listOf("500.00"),
                        listOf("10,455.00 CR"),
                    ),
                )
            }

            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }

        val stmt = StatementParser.parse(SheetFile.read(pdf))
        assertEquals("SBI", stmt.bank)
        assertEquals("9876", stmt.last4)
        assertEquals(2, stmt.lines.size)
        assertEquals("TO TRANSFER- UPI/DR/570664712951/TEA STALL/ SBIN/teastall@okicici/Chai", stmt.lines[0].narration)
        assertEquals(4500L, stmt.lines[0].amountPaise)
        assertEquals(TxnType.DEBIT, stmt.lines[0].type)
        assertEquals(50000L, stmt.lines[1].amountPaise)
        assertEquals(TxnType.CREDIT, stmt.lines[1].type)
    }

    @Test fun borderlessMultiLinePdfMergesThreeLineNarrations() {
        val pdf = PDDocument().use { doc ->
            val p = PDPage(PDRectangle.A4)
            doc.addPage(p)
            PDPageContentStream(doc, p).use { cs ->
                fun text(x: Float, y: Float, s: String) {
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 9f)
                    cs.newLineAtOffset(x, y)
                    cs.showText(s)
                    cs.endText()
                }
                text(30f, 780f, "AXIS BANK LTD   Account Number: 918010012345678")
                text(30f, 740f, "Tran Date")
                text(110f, 740f, "Particulars")
                text(350f, 740f, "Debit")
                text(430f, 740f, "Credit")
                text(500f, 740f, "Balance")

                text(30f, 710f, "10-12-2025")
                text(110f, 710f, "UPI/P2A/612345678901/SWIGGY INSTAMART/")
                text(350f, 710f, "250.00")
                text(500f, 710f, "1,750.00")
                text(110f, 699f, "ORDER PAYMENT/HDFC BANK/")
                text(110f, 688f, "swiggy@hdfc")
            }
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }

        val stmt = StatementParser.parse(SheetFile.read(pdf))
        assertEquals("Axis Bank", stmt.bank)
        assertEquals("5678", stmt.last4)
        assertEquals(1, stmt.lines.size)
        assertEquals("UPI/P2A/612345678901/SWIGGY INSTAMART/ ORDER PAYMENT/HDFC BANK/ swiggy@hdfc", stmt.lines[0].narration)
        assertEquals(25000L, stmt.lines[0].amountPaise)
        assertEquals(TxnType.DEBIT, stmt.lines[0].type)
    }

    @Test fun encryptedPdfPromptsForPasswordAndUnlocksWithRightPassword() {
        val encryptedPdf = PDDocument().use { doc ->
            val p = PDPage(PDRectangle.A4)
            doc.addPage(p)
            PDPageContentStream(doc, p).use { cs ->
                fun text(x: Float, y: Float, s: String) {
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 9f)
                    cs.newLineAtOffset(x, y)
                    cs.showText(s)
                    cs.endText()
                }
                text(30f, 780f, "HDFC BANK  Account No: 50100123456789")
                text(30f, 740f, "Date")
                text(110f, 740f, "Narration")
                text(350f, 740f, "Withdrawal Amt.")
                text(450f, 740f, "Deposit Amt.")
                text(520f, 740f, "Closing Balance")
                text(30f, 715f, "15/12/2025")
                text(110f, 715f, "UPI-ZOMATO-zomato@ybl-123456789012")
                text(350f, 715f, "180.00")
                text(520f, 715f, "3,820.00")
            }
            val policy = StandardProtectionPolicy("ownerSecret", "dob1999", AccessPermission()).apply {
                encryptionKeyLength = 128
            }
            doc.protect(policy)
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }

        val noPass = assertThrows(PdfPasswordRequired::class.java) { SheetFile.read(encryptedPdf) }
        assertFalse(noPass.wrongPassword)

        val wrong = assertThrows(PdfPasswordRequired::class.java) { SheetFile.read(encryptedPdf, "wrongpass") }
        assertTrue(wrong.wrongPassword)

        val stmt = StatementParser.parse(SheetFile.read(encryptedPdf, "dob1999"))
        assertEquals("HDFC Bank", stmt.bank)
        assertEquals("6789", stmt.last4)
        assertEquals(18000L, stmt.lines.single().amountPaise)
        assertEquals("ZOMATO", Narration.read(stmt.lines.single(), null, stmt.bank).payee)
    }

    @Test fun parsesAlternatingShadedAndUnshadedBobPdfWithFooterIfsc() {
        val pdf = PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                fun rect(x: Float, y: Float, w: Float, h: Float) {
                    cs.addRect(x, y, w, h)
                    cs.stroke()
                }
                fun hLine(x0: Float, x1: Float, y: Float) {
                    cs.moveTo(x0, y)
                    cs.lineTo(x1, y)
                    cs.stroke()
                }
                fun text(x: Float, y: Float, s: String) {
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 8f)
                    cs.newLineAtOffset(x, y)
                    cs.showText(s)
                    cs.endText()
                }
                // Account holder & account number above table, without bank name in header.
                text(31f, 790f, "MR. ASHA RAVI KULKARNI")
                text(31f, 720f, "Statement of transactions in Savings Account 04350100021319 in INR")

                // Ruled header row (y=680..700 in PDF coords, top-down ~142..162)
                val cols = floatArrayOf(28f, 77f, 250f, 286f, 380f, 473f, 566f)
                for (c in 0 until cols.lastIndex) rect(cols[c], 680f, cols[c + 1] - cols[c], 20f)
                text(32f, 687f, "DATE")
                text(80f, 687f, "NARRATION")
                text(252f, 687f, "CHQ.NO.")
                text(292f, 687f, "WITHDRAWAL (DR)")
                text(392f, 687f, "DEPOSIT (CR)")
                text(495f, 687f, "BALANCE")

                // Row 1 (shaded/ruled): Opening Balance
                for (c in 0 until cols.lastIndex) rect(cols[c], 660f, cols[c + 1] - cols[c], 20f)
                text(32f, 667f, "01-11-2026")
                text(80f, 667f, "Opening Balance")
                text(520f, 667f, "244.09 Cr")

                // Row 2 (unshaded, hLines only, wrapped VPA, right-aligned Deposit near Balance boundary)
                hLine(28f, 566f, 660f)
                hLine(28f, 566f, 636f)
                text(32f, 648f, "01-11-2026")
                text(80f, 650f, "UPI/667179276674/18:42:55/UPI/vijaywaghmar")
                text(80f, 640f, "e2002@o")
                text(448f, 648f, "500.00")
                text(520f, 648f, "744.09 Cr")

                // Row 3 (shaded/ruled): Withdrawal
                for (c in 0 until cols.lastIndex) rect(cols[c], 616f, cols[c + 1] - cols[c], 20f)
                text(32f, 623f, "02-11-2026")
                text(80f, 623f, "UPI/667226617028/17:36:12/UPI/mcdonalds.27")
                text(350f, 623f, "181.64")
                text(520f, 623f, "562.45 Cr")

                // Row 4 (unshaded, hLines only, right-aligned Withdrawal near Deposit boundary + split domain/UPI)
                hLine(28f, 566f, 616f)
                hLine(28f, 566f, 592f)
                text(32f, 604f, "02-11-2026")
                text(80f, 606f, "UPI/667212912312/17:37:20/UPI/pranjoti@oksb")
                text(80f, 596f, "i/UPI")
                text(354f, 604f, "156.44")
                text(520f, 604f, "406.01 Cr")

                // Row 5 (unshaded below last hLine, fallback to stream + alignRows)
                text(32f, 578f, "13-11-2026")
                text(80f, 580f, "UPI/631745846441/18:51:18/UPI/friend@okaxis")
                text(354f, 578f, "50.00")
                text(520f, 578f, "356.01 Cr")

                // Footer IFSC table below main table
                text(450f, 120f, "IFSC")
                text(450f, 108f, "BARB0SHAHUP")
            }
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }

        val stmt = StatementParser.parse(SheetFile.read(pdf), "statement.pdf")
        assertEquals("Bank of Baroda", stmt.bank)
        assertEquals("1319", stmt.last4)
        assertEquals("ASHA RAVI KULKARNI", stmt.holder)
        assertEquals(4, stmt.lines.size)

        assertEquals(TxnType.CREDIT, stmt.lines[0].type)
        assertEquals(50000L, stmt.lines[0].amountPaise)
        assertEquals("UPI/667179276674/18:42:55/UPI/vijaywaghmare2002@o", stmt.lines[0].narration)

        assertEquals(TxnType.DEBIT, stmt.lines[1].type)
        assertEquals(18164L, stmt.lines[1].amountPaise)

        assertEquals(TxnType.DEBIT, stmt.lines[2].type)
        assertEquals(15644L, stmt.lines[2].amountPaise)
        assertEquals("UPI/667212912312/17:37:20/UPI/pranjoti@oksbi/UPI", stmt.lines[2].narration)

        assertEquals(TxnType.DEBIT, stmt.lines[3].type)
        assertEquals(5000L, stmt.lines[3].amountPaise)
    }

    @Test fun malformedOrBlankPdfExplainsWhyItCantBeRead() {
        val invalid = assertThrows(NotAStatement::class.java) { SheetFile.read("%PDF-1.7 ...".toByteArray()) }
        assertTrue(invalid.message!!.contains("PDF", ignoreCase = true))

        val blank = PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        val err = assertThrows(NotAStatement::class.java) { SheetFile.read(blank) }
        assertTrue(err.message!!.contains("scanned", ignoreCase = true))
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
