package com.shubham.spendtracker.ingest

import org.junit.Assert.assertEquals
import org.junit.Test

class WrongReadingMaskTest {
    @Test fun hidesAccountsUpiIdsAndRefsButKeepsTheShape() {
        assertEquals(
            "Rs.85.00 Dr. from A/C XXXXXX1234 and Cr. to user@okbizaxis. Ref:999999999999. AvlBal:Rs512.40(2026:10:01 08:30:00)",
            CrashReporter.maskMessage("Rs.85.00 Dr. from A/C XXXXXX7421 and Cr. to gpay-11223344556@okbizaxis. Ref:612300000001. AvlBal:Rs512.40(2026:10:01 08:30:00)"),
        )
        assertEquals(
            "Sent Rs.270.00\nFrom HDFC Bank A/C *1234\nTo user@okaxis\nOn 04/12/26",
            CrashReporter.maskMessage("Sent Rs.270.00\nFrom HDFC Bank A/C *3156\nTo meera.s@okaxis\nOn 04/12/26"),
        )
        assertEquals("UPI Mandate: Sent Rs.149.00 from HDFC Bank A/c 1234 To Google Play", CrashReporter.maskMessage("UPI Mandate: Sent Rs.149.00 from HDFC Bank A/c 4410 To Google Play"))
        assertEquals("Spent Rs.2399 From HDFC Bank Card x1234 At SHOP On 2026-10-01", CrashReporter.maskMessage("Spent Rs.2399 From HDFC Bank Card x6608 At SHOP On 2026-10-01"))
    }
}
