package com.shubham.spendtracker.parser

import com.shubham.spendtracker.data.TOP_UP_TEXT
import com.shubham.spendtracker.data.Transaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CategorizerTest {
    @Test fun peopleVsBusinesses() {
        assertEquals(true, Categorizer.looksLikePerson("RAHUL KUMAR SHARMA"))
        assertEquals(true, Categorizer.looksLikePerson("rahul.k@okaxis"))
        assertEquals(true, Categorizer.looksLikePerson("9876543210@ybl"))
        assertEquals(false, Categorizer.looksLikePerson("CHAITANYA TRADING PRIVATE LIMITED"))
        assertEquals(false, Categorizer.looksLikePerson("DELUX BAKERY AND CAFE"))
        assertEquals(false, Categorizer.looksLikePerson("swiggy@icici"))
        assertEquals(false, Categorizer.looksLikePerson(null))
    }

    @Test fun categories() {
        assertEquals("Food", Categorizer.categorize(TxnType.DEBIT, "SWIGGY", ""))
        assertEquals("Travel", Categorizer.categorize(TxnType.DEBIT, "uber.rides@icici", ""))
        assertEquals("Transfers", Categorizer.categorize(TxnType.DEBIT, "9876543210@ybl", ""))
        assertEquals("Other", Categorizer.categorize(TxnType.DEBIT, "Coca-Cola Store", "current account"))
        assertEquals("Other", Categorizer.categorize(TxnType.DEBIT, "CHAITANYA TRADING P", ""))
        assertEquals("Food", Categorizer.categorize(TxnType.DEBIT, "Chai Point", ""))
        assertEquals("Other", Categorizer.categorize(TxnType.DEBIT, null, "paid at hotel swiggy"))
        assertEquals("Income", Categorizer.categorize(TxnType.CREDIT, "anyone", ""))
    }

    @Test fun atmWithdrawalIsCash() {
        val raw = "Withdrawn Rs.500 From HDFC Bank Card x6621 At PUNE BR On 2026-09-24:16:02:32 Bal Rs.1.8 Not You? Call 18002586161/SMS BLOCK DC 6621 to 7308080808"
        val t = SmsParser.parse("AD-HDFCBK-S", raw, 0L)!!
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals("Cash", Categorizer.categorize(t.type, t.merchant, t.rawText))
        assertEquals("Cash", Categorizer.categorize(TxnType.DEBIT, null, "Rs 2000 debited from A/c XX12 for ATM withdrawal at SBI"))
        assertEquals("Groceries", Categorizer.categorize(TxnType.DEBIT, "STAR BAZAAR", "Sent Rs.300 From HDFC Bank A/C *3156 To STAR BAZAAR"))
    }

    @Test fun personNamesAreTransfers() {
        assertEquals("Transfers", Categorizer.categorize(TxnType.DEBIT, "PAWAR MEENA RAMESH", ""))
        assertEquals("Transfers", Categorizer.categorize(TxnType.DEBIT, "Mr NITIN RAVI JADHAV", ""))
        assertEquals("Transfers", Categorizer.categorize(TxnType.DEBIT, "rohitpawar7-3@okaxis", ""))
        assertEquals("Food", Categorizer.categorize(TxnType.DEBIT, "Ganesh sweets", ""))
        assertEquals("Other", Categorizer.categorize(TxnType.DEBIT, "Shree Ram Auto Corner", ""))
        assertEquals("Other", Categorizer.categorize(TxnType.DEBIT, "M S RAJ KIRAN MINISTRI", ""))
        assertEquals("Other", Categorizer.categorize(TxnType.DEBIT, "OM SAI ENTERPRISES", ""))
        assertEquals("Other", Categorizer.categorize(TxnType.DEBIT, "gpay-11111111111@okbizaxis", ""))
        // Shops whose names look like people's, often cut short by the bank.
        assertEquals("Other", Categorizer.categorize(TxnType.DEBIT, "SHREE GAJANAN SWEE", ""))
        assertEquals("Other", Categorizer.categorize(TxnType.DEBIT, "Soundbox Upfront Collecti", ""))
        assertEquals("Other", Categorizer.categorize(TxnType.DEBIT, "Sunil Shope", ""))
        assertEquals("Other", Categorizer.categorize(TxnType.DEBIT, "UNIT WELFARE FUND NASHIK", ""))
        assertEquals("Groceries", Categorizer.categorize(TxnType.DEBIT, "LAXMI BHAJI DUDH KENDR", ""))
        assertEquals("Food", Categorizer.categorize(TxnType.DEBIT, "Krishna Tea Stall", ""))
        assertEquals("Food", Categorizer.categorize(TxnType.DEBIT, "Shri ganesh bhellpuri", ""))
        assertEquals("Entertainment", Categorizer.categorize(TxnType.DEBIT, "District Movies", ""))
        assertEquals("Transfers", Categorizer.categorize(TxnType.DEBIT, "SURESH MADHAV KULK", ""))
    }

    @Test fun paymentsToOwnPayeesAreSelfTransfers() {
        val own = listOf("rahulsharma52-3@okaxis", "*am52@okaxis", "RAHUL VIJAY SHARMA")
        // Same user, other Google Pay handle, cut short by the bank.
        assertTrue(Categorizer.isOwnPayee("rahulsharma52-2@okaxi", own))
        assertTrue(Categorizer.isOwnPayee("RahulSharma52@okaxis", own))
        assertTrue(Categorizer.isOwnPayee("Rahul Vijay Sharma", own))
        assertFalse(Categorizer.isOwnPayee("rahulsharma@okaxis", own))
        assertFalse(Categorizer.isOwnPayee("rahulsharma52@ybl", own))
        assertFalse(Categorizer.isOwnPayee("*am52@okaxis", own))
        assertFalse(Categorizer.isOwnPayee("RAHUL SHARMA", own))
        assertFalse(Categorizer.isOwnPayee("rahulsharma52-2@okaxis", emptyList()))
        assertEquals("Self transfer", Categorizer.categorize(TxnType.DEBIT, "rahulsharma52-2@okaxi", "Sent Rs.5000.00", own))
        assertEquals("Income", Categorizer.categorize(TxnType.CREDIT, "rahulsharma52-2@okaxis", "", own))
    }

    @Test fun ownPayeesSkipShopsAndReversals() {
        fun self(id: Long, type: TxnType, merchant: String?, ref: String?, raw: String) = Transaction(
            id = id, amountPaise = 20000, type = type, merchant = merchant, accountLast4 = null, source = TxnSource.SMS,
            sourceApp = "AD-HDFCBK-S", timestamp = 0L, upiRef = ref, category = Categorizer.SELF, rawText = raw,
        )
        val rows = listOf(
            self(1, TxnType.DEBIT, "rahulsharma52-3@okaxis", "111", "Rs.200.00 Dr. from A/C XXXXXX7421 and Cr. to rahulsharma52-3@okaxis"),
            self(2, TxnType.CREDIT, "rahulsharma52-2@okaxis", "111", "Credit Alert! Rs.200.00 credited from VPA rahulsharma52-2@okaxis"),
            // A failed payment to a friend and its reversal share a ref.
            self(3, TxnType.DEBIT, "ROHAN KUMAR DESAI", "222", "Sent Rs.200.00 To ROHAN KUMAR DESAI Ref 222"),
            self(4, TxnType.CREDIT, null, "222", "Rs.200.00 credited to A/c XX3156 towards reversal of UPI Ref 222"),
            // Same for a shop.
            self(5, TxnType.DEBIT, "SWIGGY", "333", "Sent Rs.200.00 To SWIGGY Ref 333"),
            self(6, TxnType.CREDIT, "SWIGGY", "333", "Refund of Rs.200.00 credited, UPI Ref 333"),
            // Card bill payment.
            self(7, TxnType.DEBIT, "HDFC Bank Credit Card", null, "Rs.5000 paid towards HDFC Bank Credit Card"),
        )
        assertEquals(listOf("rahulsharma52-3@okaxis", "rahulsharma52-2@okaxis"), Categorizer.ownPayees(rows))
    }

    @Test fun loansSipsAndSubscriptions() {
        val emi = SmsParser.parse(
            "AD-HDFCBK-S",
            "UPDATE: INR 4,100.00 debited from HDFC Bank XX3156 on 03-SEP-26. Info: ACH D- L&TFINANCELIMITED-TXXXXXXXXXX1234. Avl bal:INR 21,500.25",
            0L,
        )!!
        assertEquals("Loans & EMI", Categorizer.categorize(emi.type, emi.merchant, emi.rawText))
        assertEquals("Loans & EMI", Categorizer.categorize(TxnType.DEBIT, "CMS/LANDTTW/2026", ""))
        assertEquals("Loans & EMI", Categorizer.categorize(TxnType.DEBIT, "BAJAJ FINANCE LTD", ""))
        assertEquals("Investments", Categorizer.categorize(TxnType.DEBIT, "mfautopay.elements@hdfcbank", ""))
        assertEquals("Subscriptions", Categorizer.categorize(TxnType.DEBIT, "ANTHROPIC* CLAUDE SUB", ""))
        assertEquals("Subscriptions", Categorizer.categorize(TxnType.DEBIT, "GOOGLE PLAY", ""))
        assertEquals("Entertainment", Categorizer.categorize(TxnType.DEBIT, "NETFLIX.COM", ""))
        assertEquals("Shopping", Categorizer.categorize(TxnType.DEBIT, "mrdiy.42916221@hdfcbank", ""))
        // Short keys stay whole words: "emi" must not match a name like "EMILY".
        assertEquals("Transfers", Categorizer.categorize(TxnType.DEBIT, "EMILY ROSE DSOUZA", ""))
    }

    @Test fun paytmSoundboxIdsAreShopsNotPeople() {
        assertEquals(false, Categorizer.looksLikePerson("paytm.s3f07rx@pty"))
        assertEquals(false, Categorizer.looksLikePerson("paytm.s22qrl8@pty"))
        assertEquals(true, Categorizer.looksLikePerson("paytm.rahul@ptys"))
    }

    @Test fun vehicleDonationsAndBusinessCategories() {
        assertEquals("Vehicle", Categorizer.categorize(TxnType.DEBIT, "YAMAHA SERVICE CENTRE", ""))
        assertEquals("Vehicle", Categorizer.categorize(TxnType.DEBIT, "Kale Automotives", ""))
        assertEquals("Donations", Categorizer.categorize(TxnType.DEBIT, "ST MARY CHURCH", ""))
        assertEquals("Fuel", Categorizer.categorize(TxnType.DEBIT, "INDIAN OIL PETROL PUMP", ""))
        assertEquals(true, "Business" in Categorizer.all)
    }

    @Test fun shopTerminalIdsAreNotPeople() {
        for (id in listOf("paytm.d90000001@pty", "amznplshop100001@apl")) assertEquals(Categorizer.OTHER, Categorizer.categorize(TxnType.DEBIT, id, ""))
        assertEquals(Categorizer.TRANSFERS, Categorizer.categorize(TxnType.DEBIT, "paytm.dinesh@ptys", ""))
    }

    @Test fun walletCashbackIsStillIncome() {
        val cashback = "Cashback Rs 10 added to Amazon Pay Wallet"
        assertEquals(Categorizer.INCOME, Categorizer.categorize(TxnType.CREDIT, null, cashback))
        assertEquals(Categorizer.SELF, Categorizer.categorize(TxnType.CREDIT, null, TOP_UP_TEXT))
        assertEquals(Categorizer.SELF, Categorizer.categorize(TxnType.DEBIT, "Amazonpaybalanceload", "debited"))
        assertEquals("Shopping", Categorizer.categorize(TxnType.DEBIT, "Amazon", "debited"))
    }
}
