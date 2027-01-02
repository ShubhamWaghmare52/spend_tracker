package com.shubham.spendtracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationParserTest {
    @Test fun rewardPromotionsAreNotPayments() {
        val bhim = "in.org.npci.upiapp"
        assertNull(NotificationParser.parse(bhim, "Earn Rewards on UPI Payment!", "Pay via UPI using your credit card and earn 5 POPcoins on every ₹100 spent!", 1L))
        assertNull(NotificationParser.parse(bhim, "Get 2 coins", "Earned on your last ₹100 spent", 1L))
        assertNotNull(NotificationParser.parse(bhim, "Paid ₹100 to Swiggy", null, 1L))
    }

    private val gpay = "com.google.android.apps.nbu.paisa.user"

    @Test fun gpayPaid() {
        val t = NotificationParser.parse(gpay, "₹250 paid to Swiggy", "Payment successful", 1L)!!
        assertEquals(25000L, t.amountPaise)
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals("Swiggy", t.merchant)
        assertEquals("Google Pay", t.sourceApp)
    }

    @Test fun phonepePaid() {
        val t = NotificationParser.parse("com.phonepe.app", "Paid ₹1,200 to Uber India", null, 1L)!!
        assertEquals(120000L, t.amountPaise)
        assertEquals("Uber India", t.merchant)
    }

    @Test fun newHdfcAppSupported() {
        val t = NotificationParser.parse("com.hdfcbank.android.now", "Paid ₹250 to Swiggy", null, 1L)!!
        assertEquals("HDFC Bank", t.sourceApp)
        assertEquals(25000L, t.amountPaise)
        assertEquals("Swiggy", t.merchant)
    }

    @Test fun receivedMoney() {
        val t = NotificationParser.parse(gpay, "Rahul Sharma sent you ₹500", "Tap to view", 1L)!!
        assertEquals(TxnType.CREDIT, t.type)
        assertEquals("Rahul Sharma", t.merchant)
    }

    @Test fun paidYouIsMoneyReceived() {
        // Google Pay's current wording: "paid" here is the sender paying the user.
        val t = NotificationParser.parse(gpay, "RAHUL ANIL DESHMUKH paid you ₹500.00", "Tap to view.", 1L)!!
        assertEquals(TxnType.CREDIT, t.type)
        assertEquals(50000L, t.amountPaise)
        assertEquals("RAHUL ANIL DESHMUKH", t.merchant)

        val older = NotificationParser.parse(gpay, "You've received a payment", "Neha Ravi Kulkarni has paid you ₹33.33", 1L)!!
        assertEquals(TxnType.CREDIT, older.type)
        assertEquals("Neha Ravi Kulkarni", older.merchant)

        // The stored raw text re-parses the same way.
        assertEquals(TxnType.CREDIT, NotificationParser.parseText("Google Pay", "RAHUL ANIL DESHMUKH paid you ₹300.00. Tap to view.", 1L)!!.type)
    }

    @Test fun tapToViewIsNotAPayee() {
        val t = NotificationParser.parse(gpay, "Paid ₹250 to Swiggy", "Tap to view details", 1L)!!
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals("Swiggy", t.merchant)
    }

    @Test fun upcomingAutopayIsOnlyAReminder() {
        assertNull(
            NotificationParser.parse(
                gpay, "Upcoming Autopay payment to Google Play",
                "Autopay payment of ₹149.00 to Google Play is scheduled for Oct 28, 2026. Make sure to have sufficient balance in your bank account. Tap to view details.",
                1L,
            ),
        )
    }

    @Test fun ignoresRequestsAndUnknownApps() {
        assertNull(NotificationParser.parse(gpay, "Rahul requested ₹200", "Pay now", 1L))
        assertNull(NotificationParser.parse(gpay, "You won ₹25 cashback", null, 1L))
        assertNull(NotificationParser.parse("com.whatsapp", "Paid ₹250 to Swiggy", null, 1L))
    }

    @Test fun namesWithBalOrLimitInThemKeepTheirAmount() {
        for (name in listOf("MOHAMMED IQBAL", "ACME LIMITED")) {
            val p = NotificationParser.parseText("Google Pay", "$name paid you ₹500.00", 0L)
            assertEquals(name to 50_000L, p?.merchant to p?.amountPaise)
        }
        for (balance in listOf("Avl limit", "AvlBal:", "Avlbl Amt:", "ClrBal", "A/c Bal", "Bal", "Available balance is")) {
            assertEquals(balance, null, NotificationParser.parseText("Google Pay", "Money received. $balance ₹500.00", 0L))
        }
    }
}
