package com.shubham.spendtracker.insights

import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class RecurringTest {
    private val zone = ZoneOffset.UTC

    private fun pay(merchant: String, date: String, rupees: Long, category: String = "Bills & Recharge") = Transaction(
        amountPaise = rupees * 100, type = TxnType.DEBIT, merchant = merchant, accountLast4 = null,
        source = TxnSource.SMS, sourceApp = "X", upiRef = null, category = category, rawText = "",
        timestamp = LocalDate.parse(date).atTime(10, 0).toInstant(zone).toEpochMilli(),
    )

    @Test fun monthlyRechargeIsFoundWithNextDate() {
        val txns = listOf(pay("Airtel", "2026-08-05", 399), pay("Airtel", "2026-09-04", 399), pay("Airtel", "2026-10-05", 399))
        val r = RecurringDetector.detect(txns, LocalDate.parse("2026-10-20"), zone).single()
        assertEquals("Airtel", r.merchant)
        assertEquals(39900L, r.typicalPaise)
        assertEquals(LocalDate.parse("2026-11-05"), r.nextDue)
        assertEquals(16, r.daysUntilDue(LocalDate.parse("2026-10-20")))
    }

    @Test fun billsThatVaryALittleStillCount() {
        val txns = listOf(pay("MSEB", "2026-08-10", 1200), pay("MSEB", "2026-09-10", 1350))
        assertEquals(1, RecurringDetector.detect(txns, LocalDate.parse("2026-09-20"), zone).size)
    }

    @Test fun irregularOrOneOffPaymentsAreIgnored() {
        val txns = listOf(
            pay("Swiggy", "2026-10-01", 250, "Food"), pay("Swiggy", "2026-10-03", 300, "Food"), // too close
            pay("Amazon", "2026-08-01", 500, "Shopping"), pay("Amazon", "2026-09-01", 4000, "Shopping"), // amounts differ
            pay("Zomato", "2026-10-01", 250, "Food"), // only once
        )
        assertTrue(RecurringDetector.detect(txns, LocalDate.parse("2026-10-10"), zone).isEmpty())
    }

    @Test fun stoppedSubscriptionsDropOff() {
        val txns = listOf(pay("Netflix", "2026-06-01", 199), pay("Netflix", "2026-07-01", 199))
        assertTrue(RecurringDetector.detect(txns, LocalDate.parse("2026-10-01"), zone).isEmpty())
    }

    @Test fun renamedPayeeStillCountsAsPaid() {
        val txns = listOf(
            pay("AIRTEL PAYMENTS BANK LIMI", "2026-08-21", 1439),
            pay("AIRTEL PAYMENTS BANK LIMI", "2026-09-21", 1439),
            pay("Airtel", "2026-10-21", 1439),
        )
        val r = RecurringDetector.detect(txns, LocalDate.parse("2026-10-23"), zone).single()
        assertEquals(LocalDate.parse("2026-10-21"), r.lastPaid)
        assertEquals(LocalDate.parse("2026-11-21"), r.nextDue)
    }

    @Test fun twoDifferentBillsFromOneCompanyStaySeparate() {
        val txns = listOf(
            pay("Airtel", "2026-08-05", 399), pay("Airtel", "2026-09-05", 399),
            pay("Airtel Broadband", "2026-08-10", 999), pay("Airtel Broadband", "2026-09-10", 999),
        )
        assertEquals(2, RecurringDetector.detect(txns, LocalDate.parse("2026-09-20"), zone).size)
    }

    @Test fun selfTransfersAreNotRecurringSpend() {
        val txns = listOf(pay("me@okaxis", "2026-09-01", 5000, "Self transfer"), pay("me@okaxis", "2026-10-01", 5000, "Self transfer"))
        assertTrue(RecurringDetector.detect(txns, LocalDate.parse("2026-10-05"), zone).isEmpty())
    }

    @Test fun differentShopsOnOnePaymentProviderArentOneBill() {
        // Two unrelated shops whose QR codes both come from Pine Labs; neither repeats on its own.
        val txns = listOf(
            pay("pinelabs.10502981@pineaxis", "2026-10-04", 600, "Other"),
            pay("pinelabs.10503172@p", "2026-11-04", 640, "Other"),
            pay("q111111111@ybl", "2026-10-06", 300, "Other"),
            pay("q222222222@ybl", "2026-11-06", 320, "Other"),
        )
        assertTrue(RecurringDetector.detect(txns, LocalDate.parse("2026-12-10"), zone).isEmpty())
    }

    @Test fun aShopsSeriesIsntMovedOnByAnotherShopOnTheSameProvider() {
        val txns = listOf(
            pay("pinelabs.10502981@pineaxis", "2026-09-04", 600, "Other"),
            pay("pinelabs.10502981@pineaxis", "2026-10-04", 610, "Other"),
            pay("pinelabs.10509999@pineaxis", "2026-11-03", 620, "Other"), // another shop
        )
        val r = RecurringDetector.detect(txns, LocalDate.parse("2026-11-10"), zone).single()
        assertEquals(LocalDate.parse("2026-10-04"), r.lastPaid)
    }

    @Test fun truncatedQrHandlesWithoutAtSignStaySeparate() {
        val txns = listOf(
            pay("paytmqr281005050101", "2026-10-04", 500, "Other"),
            pay("paytmqr281005050202", "2026-11-04", 510, "Other"),
            pay("bharatpe.9001112223", "2026-10-05", 400, "Other"),
            pay("bharatpe.9004445556", "2026-11-05", 410, "Other"),
        )
        assertTrue(RecurringDetector.detect(txns, LocalDate.parse("2026-11-10"), zone).isEmpty())
    }

    @Test fun differentShopsWithCommonPrefixArentMerged() {
        val txns = listOf(
            pay("SHRI RAM MEDICAL", "2026-09-04", 500, "Health"),
            pay("SHRI RAM MEDICAL", "2026-10-04", 500, "Health"),
            pay("SHRI GANESH TRAVELS", "2026-11-04", 520, "Travel"),
        )
        val r = RecurringDetector.detect(txns, LocalDate.parse("2026-11-10"), zone).single()
        assertEquals(LocalDate.parse("2026-10-04"), r.lastPaid)
        assertEquals(2, r.count)
    }

    @Test fun catchUpCountsEveryLaterMonthUnderAlias() {
        val txns = listOf(
            pay("AIRTEL PAYMENTS BANK LIMI", "2026-06-10", 399),
            pay("AIRTEL PAYMENTS BANK LIMI", "2026-07-10", 399),
            pay("Airtel", "2026-08-10", 399),
            pay("Airtel", "2026-10-10", 399),
        )
        val r = RecurringDetector.detect(txns, LocalDate.parse("2026-10-20"), zone).single()
        assertEquals(LocalDate.parse("2026-10-10"), r.lastPaid)
        assertEquals(4, r.count)
    }

    @Test fun detectsWeeklyCadenceOnlyFromFourPayments() {
        val three = listOf(
            pay("Milk Basket", "2026-10-05", 200, "Groceries"),
            pay("Milk Basket", "2026-10-12", 200, "Groceries"),
            pay("Milk Basket", "2026-10-19", 210, "Groceries"),
        )
        // Three weekly visits to a stall are a habit, not yet a bill.
        assertTrue(RecurringDetector.detect(three, LocalDate.parse("2026-10-22"), zone).isEmpty())

        val four = three + pay("Milk Basket", "2026-10-26", 200, "Groceries")
        val r = RecurringDetector.detect(four, LocalDate.parse("2026-10-29"), zone).single()
        assertEquals(Cadence.WEEKLY, r.cadence)
        assertEquals(LocalDate.parse("2026-11-02"), r.nextDue)
        assertEquals(86666L, r.monthlyEquivalentPaise)

        // Weekly bills drop off faster when overdue (> 4 days past nextDue).
        assertTrue(RecurringDetector.detect(four, LocalDate.parse("2026-11-10"), zone).isEmpty())
    }

    @Test fun detectsYearlyCadenceAndNextYearDue() {
        val txns = listOf(
            pay("Amazon Prime", "2025-11-10", 1499, "Subscriptions"),
            pay("Amazon Prime", "2026-11-10", 1499, "Subscriptions"),
        )
        val r = RecurringDetector.detect(txns, LocalDate.parse("2026-11-20"), zone).single()
        assertEquals(Cadence.YEARLY, r.cadence)
        assertEquals(LocalDate.parse("2027-11-10"), r.nextDue)
        assertEquals(149900L / 12, r.monthlyEquivalentPaise)
    }

    @Test fun dismissedRecurringItemsAreHidden() {
        val txns = listOf(
            pay("Netflix", "2026-09-05", 199, "Subscriptions"),
            pay("Netflix", "2026-10-05", 199, "Subscriptions"),
            pay("Spotify", "2026-09-08", 119, "Subscriptions"),
            pay("Spotify", "2026-10-08", 119, "Subscriptions"),
        )
        val all = RecurringDetector.detect(txns, LocalDate.parse("2026-10-20"), zone)
        assertEquals(2, all.size)
        val netflix = all.first { it.merchant == "Netflix" }
        val kept = RecurringDetector.detect(txns, LocalDate.parse("2026-10-20"), zone, dismissed = setOf(netflix.dismissKey))
        assertEquals(listOf("Spotify"), kept.map { it.merchant })
    }

    @Test fun twoPeopleSharingAFirstNameStaySeparate() {
        val txns = listOf(
            pay("RAHUL SHARMA", "2026-09-05", 5000, "Transfers"), pay("RAHUL SHARMA", "2026-10-05", 5000, "Transfers"),
            pay("RAHUL PATIL", "2026-11-02", 5200, "Transfers"),
        )
        assertEquals(LocalDate.parse("2026-11-05"), RecurringDetector.detect(txns, LocalDate.parse("2026-11-03"), zone).single().nextDue)
    }
}
