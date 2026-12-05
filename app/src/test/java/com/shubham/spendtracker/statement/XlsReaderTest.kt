package com.shubham.spendtracker.statement

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream

class XlsReaderTest {
    private fun xls(fill: (org.apache.poi.ss.usermodel.Sheet) -> Unit): ByteArray {
        val wb = HSSFWorkbook()
        fill(wb.createSheet("Statement"))
        wb.createSheet("Other").createRow(0).createCell(0).setCellValue("not this sheet")
        return ByteArrayOutputStream().also { wb.write(it) }.toByteArray()
    }

    @Test fun readsTextAndNumbers() {
        val sheet = XlsReader.read(
            xls { s ->
                s.createRow(0).apply { createCell(0).setCellValue("Date"); createCell(1).setCellValue("Narration") }
                s.createRow(2).apply {
                    createCell(0).setCellValue("05/12/26")
                    createCell(1).setCellValue("UPI-CAFÉ ₹ TEST")
                    createCell(4).setCellValue(149.5)
                    createCell(5).setCellValue(20000.0) // stored compactly (RK)
                    createCell(6).cellFormula = "E3+1"
                }
            },
        )
        assertEquals("Date", sheet.text(0, 0))
        assertEquals("UPI-CAFÉ ₹ TEST", sheet.text(2, 1))
        assertEquals(149.5, sheet.number(2, 4)!!, 0.0)
        assertEquals(20000.0, sheet.number(2, 5)!!, 0.0)
        assertEquals("20000", sheet.text(2, 5))
        assertNull(sheet.text(1, 0))
        assertEquals(2, sheet.lastRow)
    }

    @Test fun readsLargeFilesWithStringsAcrossRecords() {
        // Enough distinct text to overflow one string-table record (8 KB) and leave the mini stream.
        val texts = List(600) { i -> "Payee number $i " + "x".repeat(40) + if (i % 3 == 0) " ₹" else "" }
        val sheet = XlsReader.read(xls { s -> texts.forEachIndexed { i, t -> s.createRow(i).createCell(1).setCellValue(t) } })
        texts.forEachIndexed { i, t -> assertEquals(t, sheet.text(i, 1)) }
    }

    @Test fun refusesOtherFiles() {
        assertThrows(XlsReader.NotXls::class.java) { XlsReader.read("Date,Narration\\n".toByteArray()) }
        assertThrows(XlsReader.NotXls::class.java) { XlsReader.read(ByteArray(600)) }
    }
}
