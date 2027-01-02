package com.shubham.spendtracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How SMS wordings are read. One plain example per bank format belongs in [BankCorpusTest]. */
class SmsParserTest {
    private fun sms(body: String, sender: String = "VM-HDFCBK") = SmsParser.parse(sender, body, 1_000L)

    @Test fun cardSpentAt() {
        val t = sms("Rs.2,340.50 spent on your SBI Credit Card ending 9876 at AMAZON on 12/01/25. Avl Lmt Rs.45,000.00", "VK-SBICRD")!!
        assertEquals(234050L, t.amountPaise)
        assertEquals("AMAZON", t.merchant)
        assertEquals("9876", t.accountLast4)
    }

    @Test fun creditFromVpa() {
        val t = sms("Rs.500.00 credited to A/c XX1234 by VPA friend@oksbi on 12-01-25 (UPI Ref No 501234567893)")!!
        assertEquals(TxnType.CREDIT, t.type)
        assertEquals("friend@oksbi", t.merchant)
        assertEquals("501234567893", t.upiRef)
    }

    @Test fun balanceBeforeAmountIsSkipped() {
        val t = sms("Avl Bal Rs 10,000.00. Your A/c XX1234 is debited with INR 75.00 towards CHAI POINT")!!
        assertEquals(7500L, t.amountPaise)
        assertEquals("CHAI POINT", t.merchant)
    }

    @Test fun upiInfoFormat() {
        val t = sms("Rs 349.00 debited from A/c no. XX3456 on 12-01-25. Info: UPI/P2M/501234567894/BLINKIT. Avl bal Rs 2,000")!!
        assertEquals("BLINKIT", t.merchant)
        assertEquals("501234567894", t.upiRef)
    }

    // Formats seen on a real phone (numbers replaced).
    @Test fun jioPaymentsBankStripsNotYou() {
        val t = sms("Rs. 1200.00 Sent from x4321 on 12-Aug-2026 Info: UPI/DR/612345678901/R K SHARMA  Not you? Call 18008907070 - JPBL", "JX-JIOPBS-S")!!
        assertEquals("R K SHARMA", t.merchant)
        assertEquals("612345678901", t.upiRef)
    }

    @Test fun hdfcInfoAndForFields() {
        assertEquals("CHAITANYA TRADING PRIVATE LIMITED", sms("UPDATE: INR 8,000.00 debited from HDFC Bank XX4321 on 12-SEP-26. Info: CHAITANYA TRADING PRIVATE LIMITED Dr - XXXXXXXXXX4321 - CHAITANYA TRADING PRIVATE LIMITED. Avl bal:INR 2,000.00", "JM-HDFCBK-S")!!.merchant)
        assertEquals("ACMEFINANCELIMITED", sms("UPDATE: INR 2,000.00 debited from HDFC Bank XX4321 on 05-OCT-26. Info: ACH D- ACMEFINANCELIMITED-TXXXXXXXXXX1234. Avl bal:INR 9,000.00", "JM-HDFCBK-S")!!.merchant)
        assertEquals("DEBIT CARD ANNUAL FEE-Aug-2026-EPR1234567890123", sms("UPDATE: INR 500 debited from HDFC Bank A/c XX123456 on 01-AUG-26. For: DEBIT CARD ANNUAL FEE-Aug-2026-EPR1234567890123", "VM-HDFCBK-S")!!.merchant)
    }

    @Test fun cardSpendWithStarAndHelplineNumber() {
        val t = sms("Spent Rs.1999 From HDFC Bank Card x4321 At SPOTIFY* PREMIUM On 2026-10-01:10:00:00 Bal Rs.5000.00 Not You? Call 18002586161/SMS BLOCK DC 4321 to 7308080808", "AD-HDFCBK-S")!!
        assertEquals(199900L, t.amountPaise)
        assertEquals("SPOTIFY* PREMIUM", t.merchant)
    }

    @Test fun bobFormats() {
        assertEquals("CHAITANYA TRADING P", sms("Rs.12000 Debited to A/c ...4321 for NEFT to CHAITANYA TRADING P UTR BARBV00000000000. Total Bal:Rs.100.00CR. Avlbl Amt:Rs.100.00(12-09-2026 10:00:00). Not you? Call 18005700-BOB", "JK-BOBTXN-S")!!.merchant)
        assertEquals("CMS/ACMELN/1234", sms("Rs.2000 transferred from A/c ...4321 to:CMS/ACMELN/1234. Total Bal:Rs.100.00CR. Avlbl Amt:Rs.100.00(12-09-2026 10:00:00) - Bank of Baroda", "JK-BOBTXN-S")!!.merchant)
        val credit = sms("Dear BOB UPI User: Your account is credited with INR 500.00 on 2026-09-12 10:00:00 AM by UPI Ref No 612345678901; AvlBal: Rs1000.00 - BOB", "JK-BOBSMS-S")!!
        assertEquals(TxnType.CREDIT, credit.type)
        assertEquals(50000L, credit.amountPaise)
        assertNull(credit.merchant)
    }

    @Test fun bobDrCrSelfTransfer() {
        val t = sms("Rs.2.00 Dr. from A/C XXXXXX5678 and Cr. to someone-3@okaxis. Ref:666111000000. AvlBal:Rs1000.00(2026:01:15 10:00:00). Not you? Call 18005700/5000-BOB", "JK-BOBTXN-S")!!
        assertEquals(200L, t.amountPaise)
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals("someone-3@okaxis", t.merchant)
        assertEquals("5678", t.accountLast4)
        assertEquals("666111000000", t.upiRef)
    }

    @Test fun hdfcCreditAlertUpiRef() {
        val t = sms("Credit Alert!\nRs.2.00 credited to HDFC Bank A/c XX9012 on 15-01-26 from VPA *xy99@okaxis (UPI 666111000000)", "VD-HDFCBK-S")!!
        assertEquals(TxnType.CREDIT, t.type)
        assertEquals("666111000000", t.upiRef)
        assertEquals("*xy99@okaxis", t.merchant)
        assertEquals("9012", t.accountLast4)
    }

    @Test fun balanceSuffixCrIsNotCredit() {
        val t = sms("Rs.2000 transferred from A/c ...4321 to:CMS/ACMELN/1234. Total Bal:Rs.100.00CR. Avlbl Amt:Rs.100.00 - Bank of Baroda", "JK-BOBTXN-S")!!
        assertEquals(TxnType.DEBIT, t.type)
    }

    @Test fun stripsVpaPrefix() {
        assertEquals("*77-1@okaxis", ParseUtils.cleanParty("VPA *77-1@okaxis"))
    }

    @Test fun ignoresPromosAndEmiReminders() {
        assertNull(sms("Dear Customer, Claim your Lifetime Free HDFC Bank Credit Card+Upto Rs.1000 Amazon Voucher. Hurry: https://x.hdfc.bank.in T&C", "VM-HDFCBN-P"))
        assertNull(sms("Your Freedom Credit Card is FREE + Get upto Rs.1000 Voucher Apply https://x HDFC Bank", "VD-HDFCBK-S"))
        assertNull(sms("Amount of Rs. 35000.00 is CREDITED to Beneficiary A/c on 12-09-2026 10:00:00 through NEFT for your UTR No. BARBV00000000000 -Bank of Baroda", "JK-BOBSMS-S"))
        assertEquals("Amazon Pay", sms("Your Apay Wallet balance is debited for INR 250.50. Reference Number is 612345678901. If not you? call 18001234567 - SMS via Juspay", "JK-JUSPAY-S")!!.merchant)
        assertNull(sms("Dear Customer, EMI debit of Rs.2000/- against your loan account T123 will be processed on 05-AUG-2026. Ensure sufficient balance in your bank account XX4321 to avoid penal charges", "JM-ACMEFN-S"))
    }

    @Test fun creditCardBillPaymentsAreNotIncomeOrSpend() {
        // The card company's acknowledgement: ignored entirely.
        assertNull(sms("Payment of Rs.5,000 received towards your HDFC Bank Credit Card ending 1234 on 15-Oct-26. Thank you.", "VM-HDFCBK-S"))
        // The bank's debit paying the bill: recorded, but filed as a transfer of the user's own money.
        val debit = sms("Rs.5000 debited from A/c XX4321 on 15-Oct-26 towards Credit Card bill payment. Ref 612345678901", "VM-HDFCBK-S")!!
        assertEquals(TxnType.DEBIT, debit.type)
        assertEquals("Self transfer", Categorizer.categorize(debit.type, debit.merchant, debit.rawText))
        // A purchase on the card is still spending.
        val spend = sms("Rs.1,200 spent on your SBI Credit Card ending 9876 at AMAZON on 12/01/26.", "VK-SBICRD")!!
        assertEquals("Shopping", Categorizer.categorize(spend.type, spend.merchant, spend.rawText))
    }

    @Test fun cardPurchasesWorded_payment_onYourCard_areStillSpending() {
        for (body in listOf(
            "Rs.1,500 debited: Payment of INR 1,500.00 on your HDFC Bank Credit Card XX1234 at RELIANCE DIGITAL is successful.",
            "Thank you for using your ICICI Credit Card for Rs 350 at PVR CINEMAS. Debited on 12-Oct-26.",
        )) {
            assertFalse(body, Categorizer.isCardBillPayment(TxnType.DEBIT, body))
        }
        assertTrue(Categorizer.isCardBillPayment(TxnType.DEBIT, "Rs 8,000 debited from A/c XX4321 towards your Credit Card ending 1234"))
        assertTrue(Categorizer.isCardBillPayment(TxnType.DEBIT, "INR 3,000 debited for HDFC credit card dues via NetBanking"))
    }

    @Test fun bareDebitCreditWithoutAnAmountStayIgnored() {
        assertNull(sms("Upgrade your Debit Card today and enjoy Credit benefits on your account", "AX-IPPBMB-S"))
    }

    @Test fun futureRefundsAreIgnoredUntilTheyArrive() {
        assertNull(sms("Refund of Rs 499 will be credited to your A/c XX1234 in 3-5 working days", "AD-HDFCBK-S"))
    }

    @Test fun ignoresOtpPromoAndPersonal() {
        assertNull(sms("123456 is your OTP for txn of Rs 500 at AMAZON on card XX1234"))
        assertNull(sms("Get a pre-approved loan of Rs 5,00,000 on your account. Apply now!"))
        assertNull(sms("Your bill of Rs 799 is due on 15-01-25 for card XX1234"))
        assertNull(sms("Rs 500 sent to you via UPI bro", sender = "+919876543210"))
        assertNull(sms("rahul@okaxis has requested Rs 200 from your A/c via UPI"))
    }

    @Test fun longDottedMerchantVpa() {
        val t = SmsParser.parse(
            "JK-BOBSMS-S",
            "Rs.200.00 Dr. from A/C XXXXXX7421 and Cr. to someshoptrustministries.eazypay@icici. Ref:600000000189. AvlBal:Rs2210.00(2026:08:10 09:21:06). Not you? Call 18005700/5000-BOB",
            0L,
        )!!
        assertEquals("someshoptrustministries.eazypay@icici", t.merchant)
        assertEquals("600000000189", t.upiRef)
    }

    @Test fun anEmiAlreadyDebitedIsAPayment() {
        assertEquals(412_000L, SmsParser.parse("AX-HDFCBK-S", "EMI of Rs.4,120 due on 05-11-26 has been debited from A/c XX1234", 0L)?.amountPaise)
        assertEquals(null, SmsParser.parse("AX-HDFCBK-S", "Your EMI of Rs.4,120 is due on 05-11-26. Keep A/c XX1234 funded", 0L))
        assertEquals(null, SmsParser.parse("AX-HDFCBK-S", "EMI of Rs.4,120 due on 05-11-26 will be debited from A/c XX1234", 0L))
    }

    @Test fun aMandateReceivedForProcessingIsNotIncome() {
        val sms = "Auto Pay HDFC Bank NACH Mandate : Rs. 15000.00 UMRN:HDFC7000000000001234 To:NORTHSTAR FINANCE LTD Freq MNTH received today for processing."
        assertEquals(null, SmsParser.parse("VM-HDFCBK-S", sms, 0L))
        assertEquals(true, SmsParser.isMandateNotice(sms))
        assertEquals(false, SmsParser.isMandateNotice("UPDATE: INR 5,000.00 debited from HDFC Bank XX1234 on 03-DEC-26. Info: ACH D- NORTHSTAR-X. Avl bal:INR 354.75"))
    }

    @Test fun hdfcCreditsNameTheirSender() {
        val imps = SmsParser.parse("JM-HDFCBK-S", "Received!\nINR 24,000.00 in HDFC Bank A/c xx1234\nOn 08-12-26\nFor IMPS -ACME STUDIO THE HOUSE OF- 650000000901\nAvl bal INR 25,785.09", 0L)!!
        assertEquals(listOf("ACME STUDIO THE HOUSE OF", "650000000901", 2_400_000L), listOf(imps.merchant, imps.upiRef, imps.amountPaise))
        val tpt = SmsParser.parse("JD-HDFCBK-S", "Update! INR 50,000.00 deposited in HDFC Bank A/c XX1234 on 02-SEP-26 for XXXXXXXXXX9999-TPT-Site Project-R K DESAI AND CO.Avl bal INR 55,000.84. Cheque deposits in A/C are subject to clearing", 0L)!!
        assertEquals("R K DESAI AND CO", tpt.merchant)
        assertEquals(TxnType.CREDIT, tpt.type)
    }

    @Test fun clearlyNotAPaymentWordings() {
        val p = { t: String -> SmsParser.parse("JD-HDFCBK-S", t, 1_000L) }
        assertEquals(null, p("Rs.500 will be automatically debited from your A/c XX1234 on 05-12-26 for ACME"))
        assertEquals(null, p("Your Credit Card XX1234 has been credited with 500 reward points"))
        assertEquals(null, p("Your Credit Card XX1234 has been credited with 500.00 bonus points"))
        assertEquals("Haldiram’s", NotificationParser.parseText("Google Pay", "Paid ₹250 to Haldiram’s", 1_000L)!!.merchant)
        assertEquals(50_000L, p("Your A/c XX1234 has been credited with 500.00 on 05-12-26")!!.amountPaise)
    }

    @Test fun ofInsideANameDoesntEndIt() {
        val app = { t: String -> NotificationParser.parseText("Google Pay", t, 1_000L)!!.merchant }
        assertEquals("House of Candy", app("Paid ₹250 to House of Candy"))
        assertEquals("House of Candy", app("Paid ₹250 to House of Candy using HDFC Bank"))
        assertEquals("Asha Rao", app("Payment to Asha Rao of ₹250 is successful"))
        val sms = { t: String -> SmsParser.parse("JD-HDFCBK-S", t, 1_000L)!!.merchant }
        assertEquals("ASHA RAO", sms("Rs.500 sent from A/c XX1234 to ASHA RAO of HDFC Bank on 02-11-26"))
        for (amount in listOf("Rs.500", "Rs500", "INR500", "INR 500", "₹500", "amount Rs 500")) {
            assertEquals(amount, "ASHA RAO", sms("A/c XX1234 debited, sent to ASHA RAO of $amount on 02-11-26"))
        }
    }

    @Test fun aDebitCreditedToABeneficiaryIsAPayment() {
        val parser = SmsParser
        val t = parser.parse("JD-HDFCBK-S", "Rs 5000 debited from A/c XX1234 and credited to beneficiary ASHA RAO on 02-11-26", 1_000L)!!
        assertEquals(listOf(500_000L, TxnType.DEBIT, "ASHA RAO", "1234"), listOf(t.amountPaise, t.type, t.merchant, t.accountLast4))
        val noName = parser.parse("JD-HDFCBK-S", "Rs 5000 debited from A/c XX1234 and credited to beneficiary A/c XX9876 on 02-11-26", 1_000L)!!
        assertEquals(listOf(null, "1234"), listOf(noName.merchant, noName.accountLast4))
        for (other in listOf(
            "Beneficiary ASHA RAO added to your A/c XX1234. Rs 5000 can be sent today",
            "Rs 5000 credited to beneficiary A/c XX9876 through NEFT from your A/c XX1234",
        )) {
            assertEquals(null, parser.parse("JD-HDFCBK-S", other, 1_000L))
            assertEquals("skipped: \"beneficiary\"", parser.skipReason("JD-HDFCBK-S", other))
        }
    }
}
