package com.shubham.spendtracker.data

import com.shubham.spendtracker.insights.Upcoming
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.NotificationParser
import com.shubham.spendtracker.parser.ParsedUpcoming
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** Recording payments, their categories, and the debits a bank says are coming. */
class TransactionRepositoryTest : RepositoryTest() {
    @Test fun setCategoryMatchesCaseInsensitivelyAndLeavesCreditsAsIncome() = runBlocking {
        val debitUpper = repo.ingest(parsed(25000, TxnType.DEBIT, "LOCAL CAFE", ts = 1_000L))!!
        repo.ingest(parsed(15000, TxnType.DEBIT, "Local Cafe", ts = 200_000L))!!
        val refundBefore = repo.ingest(parsed(10000, TxnType.CREDIT, "Local Cafe", ts = 300_000L))!!

        repo.setCategory(debitUpper, "Food")

        val refundAfter = repo.ingest(parsed(5000, TxnType.CREDIT, "LOCAL CAFE", ts = 400_000L))!!
        val debitFuture = repo.ingest(parsed(30000, TxnType.DEBIT, "local cafe", ts = 500_000L))!!

        val all = repo.allOnce().sortedBy { it.timestamp }
        assertEquals(listOf("Food", "Food", Categorizer.INCOME, Categorizer.INCOME, "Food"), all.map { it.category })
        assertEquals(Categorizer.INCOME, all.first { it.id == refundBefore.id }.category)
        assertEquals(Categorizer.INCOME, refundAfter.category)
        assertEquals("Food", debitFuture.category)
    }

    @Test fun walletTopUpPairIsASelfTransferButAFriendsPaymentIsNot() = runBlocking {
        val load = repo.ingest(parsed(49100, TxnType.DEBIT, "amazonpaybalanceload@yapl", ts = 1_000_000L))!!
        val credit = repo.ingest(
            parsed(49100, TxnType.CREDIT, null, last4 = null, ts = 1_060_000L, source = TxnSource.NOTIFICATION, sourceApp = "Amazon Pay")
                .copy(rawText = TOP_UP_TEXT),
        )!!
        val friend = repo.ingest(parsed(49000, TxnType.CREDIT, "Pranav Amar Bhosale", ts = 900_000L, source = TxnSource.NOTIFICATION, sourceApp = "Google Pay"))!!
        val walletSpend = repo.ingest(parsed(49192, TxnType.DEBIT, "Amazon Pay", last4 = null, ts = 800_000L, source = TxnSource.NOTIFICATION, sourceApp = "Amazon Pay"))!!

        assertEquals(Categorizer.SELF, load.category)
        assertEquals(Categorizer.SELF, credit.category)
        assertEquals(Categorizer.INCOME, friend.category)
        assertEquals("Shopping", walletSpend.category)
    }

    @Test fun repairMarksOldWalletTopUpsButKeepsTheUsersOwnChoices() = runBlocking {
        fun row(type: TxnType, merchant: String?, raw: String, ts: Long, category: String, note: String? = null) = Transaction(
            amountPaise = 49100, type = type, merchant = merchant, accountLast4 = null, source = TxnSource.SMS, sourceApp = "AD-BOBSMS-S",
            timestamp = ts, upiRef = null, category = category, rawText = raw, note = note,
        )
        db.transactions().insert(row(TxnType.DEBIT, "amazonpaybalanceload@yapl", "debit", 1_000L, "Shopping"))
        db.transactions().insert(row(TxnType.CREDIT, null, TOP_UP_TEXT, 2_000L, Categorizer.INCOME))
        db.transactions().insert(row(TxnType.DEBIT, "amazonpaybalanceload@yapl", "debit", 3_000L, "Shopping", note = "gift card"))
        db.transactions().insert(row(TxnType.CREDIT, "Rahul", "Rs 491 credited", 4_000L, Categorizer.INCOME))

        assertEquals(2, repo.markWalletTopUps())
        assertEquals(0, repo.markWalletTopUps())

        assertEquals(
            listOf(Categorizer.SELF, Categorizer.SELF, "Shopping", Categorizer.INCOME),
            repo.allOnce().sortedBy { it.timestamp }.map { it.category },
        )
    }

    @Test fun recheckFilesOldOtherPaymentsTheRulesNowKnow() = runBlocking {
        fun row(merchant: String, ts: Long, type: TxnType = TxnType.DEBIT, category: String = Categorizer.OTHER) = Transaction(
            amountPaise = 28000, type = type, merchant = merchant, accountLast4 = null, source = TxnSource.SMS, sourceApp = "AD-BOBSMS-S",
            timestamp = ts, upiRef = null, category = category, rawText = "debited",
        )
        db.transactions().insert(row("M S SHEETAL FOODS", 1_000L))
        db.transactions().insert(row("Unknown Shop Xyz", 2_000L))
        db.transactions().insert(row("M S SHEETAL FOODS", 3_000L, category = "Business"))

        assertEquals(1, repo.recategoriseOther())
        assertEquals(0, repo.recategoriseOther())
        assertEquals(listOf("Food", Categorizer.OTHER, "Business"), repo.allOnce().sortedBy { it.timestamp }.map { it.category })
    }

    @Test fun otherPickedByTheUserIsLeftAlone() = runBlocking {
        val shop = repo.ingest(parsed(50_000, merchant = "Swiggy", ts = 9_000_000L))!!
        repo.setCategory(shop, Categorizer.OTHER)
        assertEquals(0, repo.recategoriseOther())
        assertEquals(Categorizer.OTHER, repo.allOnce().single().category)
    }

    @Test fun aSecondEqualPaymentWithItsOwnReferenceIsKept() = runBlocking {
        // Two ₹20 teas in a minute, the app's notification for the first one only.
        repo.ingest(parsed(2_000, merchant = "Tea Stall", last4 = null, ts = 1_000_000L, source = TxnSource.NOTIFICATION, sourceApp = "Google Pay"))
        repo.ingest(parsed(2_000, merchant = "tea@okaxis", upiRef = "650000000331", ts = 1_005_000L))
        repo.ingest(parsed(2_000, merchant = "tea@okaxis", upiRef = "650000000332", ts = 1_060_000L))
        assertEquals(listOf("650000000331", "650000000332"), repo.allOnce().map { it.upiRef })
    }

    @Test fun equalMandatesWithTheirOwnReferencesAreTwoPayments() = runBlocking {
        repo.ingest(parsed(bobTxn(ref = "650000000301", merchant = "ACME SIP", raw = "UPI Mandate: Sent Rs.500 to ACME SIP")))
        repo.ingest(parsed(bobTxn(ref = "650000000302", merchant = "OTHER SIP", ts = 9_000_000L, raw = "UPI Mandate: Sent Rs.500 to OTHER SIP")))
        assertEquals(2, repo.allOnce().size)
    }

    @Test fun aRepostedNotificationIsCountedOnce() = runBlocking {
        val app = bobTxn(merchant = "Tea Stall", source = TxnSource.NOTIFICATION, app = "Google Pay", last4 = null, raw = "Paid ₹500 to Tea Stall")
        repo.ingest(parsed(app))
        repo.ingest(parsed(bobTxn(merchant = "tea@okaxis", ts = 1_005_000L, ref = "650000000401")))
        repo.ingest(parsed(app.copy(timestamp = 1_020_000L)))
        assertEquals(1, repo.allOnce().size)
    }

    @Test fun twoFriendsPayingTheSameAmountAreBothKept() = runBlocking {
        fun sms(ref: String, ts: Long) = parsed(bobTxn(25_000, TxnType.CREDIT, null, ts, ref = ref, last4 = null, raw = "Dear BOB UPI User: Your account is credited with INR 250.00 by UPI Ref No $ref"))
        fun app(name: String, ts: Long) = NotificationParser.parseText("Google Pay", "$name paid you ₹250.00", ts)!!
        repo.ingest(sms("650000000911", 1_000_000)); repo.ingest(app("Rahul Desai", 1_002_000))
        repo.ingest(app("Rahul Desai", 1_003_000)) // shown again
        repo.ingest(sms("650000000912", 1_060_000)); repo.ingest(app("Neha Joshi", 1_062_000))
        assertEquals(listOf("Rahul Desai", "Neha Joshi"), repo.allOnce().sortedBy { it.timestamp }.map { it.merchant })
    }

    private val dueDay = LocalDate.of(2026, 12, 10).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private val hour = 3_600_000L

    private fun notice(payee: String?, app: String = "JD-BOBSMS-S", due: Long = dueDay, paise: Long = 50_000) =
        ParsedUpcoming(paise, payee, due, "1319", app, due - 24 * hour, "notice $payee")

    private suspend fun saved() = db.transactions().sameUpcoming(50_000, dueDay, "JD-BOBSMS-S") + db.transactions().sameUpcoming(50_000, dueDay, "AX-HDFCBK-S")

    @Test fun equalDebitsToDifferentPayeesAreBothComing() = runBlocking {
        val now = System.currentTimeMillis()
        val due = now + 24 * hour
        repo.saveUpcoming(notice("ACME SIP", due = due))
        assertEquals(true, repo.saveUpcoming(notice("STREAMFLIX", due = due)))
        assertEquals(false, repo.saveUpcoming(notice("ACME SIP", due = due)))
        val stored = db.transactions().sameUpcoming(50_000, due, "JD-BOBSMS-S")
        assertEquals(2, Upcoming.pending(stored, emptyList(), emptyList(), now).size)
    }

    @Test fun hidingOneNoticeLeavesTheOtherBanks() = runBlocking {
        db.transactions().insertUpcoming(UpcomingDebit(0, 50_000, "ACME", dueDay, "1319", "JD-BOBSMS-S", dueDay, "a"))
        db.transactions().insertUpcoming(UpcomingDebit(0, 50_000, "ACME", dueDay, "4410", "AX-HDFCBK-S", dueDay, "b"))
        repo.dismissUpcoming(saved().first { it.sourceApp == "JD-BOBSMS-S" })
        assertEquals(listOf("AX-HDFCBK-S"), saved().map { it.sourceApp })
    }
}
