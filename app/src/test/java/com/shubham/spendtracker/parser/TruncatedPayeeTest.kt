package com.shubham.spendtracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TruncatedPayeeTest {
    private val known = listOf("gpay-12190447978@okbizaxis", "rushikeshkumbhar.r1@okaxis", "q897630098@ybl", "abc@ybl")

    @Test fun expandsUniqueCutOffIds() {
        assertEquals("gpay-12190447978@okbizaxis", TruncatedPayee.expand("gpay-12190447978@ok", known))
        assertEquals("rushikeshkumbhar.r1@okaxis", TruncatedPayee.expand("RushikeshKumbhar.r1", known))
    }

    @Test fun leavesCompleteShortOrAmbiguousIdsAlone() {
        assertNull(TruncatedPayee.expand("q897630098@ybl", known)) // already complete
        assertNull(TruncatedPayee.expand("abc", known)) // too short to be sure
        assertNull(TruncatedPayee.expand("gpay-1219044", known + "gpay-12190440000@okbizaxis")) // two fit
        assertNull(TruncatedPayee.expand("Some Shop Name", known))
        assertNull(TruncatedPayee.expand(null, known))
    }
}
