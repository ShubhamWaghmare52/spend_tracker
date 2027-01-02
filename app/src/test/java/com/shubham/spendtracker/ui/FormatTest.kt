package com.shubham.spendtracker.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatTest {
    @Test fun shortAmountsRoundToWholeRupees() {
        assertEquals("₹2,758", formatRupeesShort(275807))
        assertEquals("₹1,440", formatRupeesShort(143950))
        assertEquals("₹0", formatRupeesShort(0))
    }
}
