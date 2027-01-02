package com.shubham.spendtracker.data

import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** Shares friends owe, and the payments that settle them. */
class SplitsAndPaybacksTest : RepositoryTest() {
    private val hour = 3_600_000L

    private suspend fun dinnerOwedBy(vararg people: String): Transaction {
        val dinner = repo.ingest(parsed(100_000, merchant = "Cafe Leopold", ts = 1_000_000L))!!
        repo.split(dinner, people.toList())
        return dinner
    }

    @Test fun splitCanExcludePayer() = runBlocking {
        val txn = repo.ingest(parsed(90000, TxnType.DEBIT, "Dinner"))!!
        repo.split(txn, listOf("Rahul", "Amit"), includeSelf = false)
        assertEquals(listOf(45000L, 45000L), db.transactions().splitsFor(txn.id).map { it.sharePaise })

        repo.split(txn, listOf("Rahul", "Amit"), includeSelf = true)
        assertEquals(listOf(30000L, 30000L), db.transactions().splitsFor(txn.id).map { it.sharePaise })
    }

    @Test fun recordingPaidBackSharesSettlesThemAndLeavesTheRestToTheUser() = runBlocking {
        val bill = repo.ingest(parsed(147_576, TxnType.DEBIT, "district.movies@hdfcbank", ts = 1_000_000L))!!
        repo.addPaidBackShares(bill, listOf(Triple("Vajresh", 49_167L, 2_000_000L), Triple("Pranav", 49_167L, 3_000_000L)))
        // A second call (a double tap) adds nothing.
        repo.addPaidBackShares(bill, listOf(Triple("Vajresh", 49_167L, 2_000_000L)))
        val shares = db.transactions().splitsFor(bill.id)
        assertEquals(listOf("Vajresh", "Pranav"), shares.map { it.person })
        assertEquals(listOf(2_000_000L, 3_000_000L), shares.map { it.settledAt })
        assertEquals(0L, shares.filter { it.settledAt == null }.sumOf { it.sharePaise })
    }

    // Bank of Baroda's credit SMS doesn't say who paid; Google Pay's notification, seconds later, does.
    @Test fun aFriendsShareIsSettledWhenTheirNameArrivesAfterTheBanksSms() = runBlocking {
        val dinner = dinnerOwedBy("Rahul")
        val sms = parsed(50_000, TxnType.CREDIT, null, upiRef = "650000000222", ts = 9_000_000L, sourceApp = "JK-BOBSMS-S")
        val app = parsed(50_000, TxnType.CREDIT, "Rahul Sharma", last4 = null, ts = 9_002_000L, source = TxnSource.NOTIFICATION, sourceApp = "Google Pay")
        repo.ingest(sms)
        assertEquals(null, db.transactions().splitsFor(dinner.id).single().settledAt)
        assertEquals(null, repo.ingest(app)) // merged
        assertEquals(9_000_000L, db.transactions().splitsFor(dinner.id).single().settledAt)
    }

    @Test fun oneCreditSettlesOneShareEvenWhenItsReportedTwice() = runBlocking {
        val dinner = dinnerOwedBy("Rahul")
        val lunch = repo.ingest(parsed(100_000, merchant = "Vaishali", ts = 2_000_000L))!!
        repo.split(lunch, listOf("Rahul"))
        repo.ingest(parsed(50_000, TxnType.CREDIT, "rahul.s@okaxis", upiRef = "650000000223", ts = 9_000_000L))
        repo.ingest(parsed(50_000, TxnType.CREDIT, "Rahul Sharma", last4 = null, ts = 9_002_000L, source = TxnSource.NOTIFICATION, sourceApp = "Google Pay"))
        assertEquals(1, (db.transactions().splitsFor(dinner.id) + db.transactions().splitsFor(lunch.id)).count { it.settledAt != null })
    }

    @Test fun rereadingOldMessagesDoesntSettleSharesOnMergeEither() = runBlocking {
        val dinner = dinnerOwedBy("Rahul")
        repo.ingest(parsed(50_000, TxnType.CREDIT, null, ts = 9_000_000L), settleSplits = false)
        repo.ingest(parsed(50_000, TxnType.CREDIT, "Rahul Sharma", last4 = null, ts = 9_002_000L, source = TxnSource.NOTIFICATION, sourceApp = "Google Pay"), settleSplits = false)
        assertEquals(null, db.transactions().splitsFor(dinner.id).single().settledAt)
    }

    @Test fun aSharePaidBackIsNeitherSpendingNorIncome() = runBlocking {
        val bill = repo.ingest(parsed(bobTxn(paise = 100_000, merchant = "Cafe Leopold", ref = "1")))!!
        repo.split(bill, listOf("Asha", "Ravi"))
        repo.ingest(parsed(bobTxn(paise = 33_333, type = TxnType.CREDIT, merchant = "ASHA RAO", ts = 2_000_000L, ref = "2")))
        repo.ingest(parsed(bobTxn(paise = 50_000, type = TxnType.CREDIT, merchant = "ACME SALARY", ts = 3_000_000L, ref = "3")))
        assertEquals(66_667L, repo.spentSince(0))
        assertEquals(66_667L, repo.spentInCategorySince(bill.category, 0))
        val counted = repo.countedOnce().filter { it.category != Categorizer.SELF }
        assertEquals(50_000L, counted.filter { it.type == TxnType.CREDIT }.sumOf { it.amountPaise })
        // What's stored doesn't change.
        assertEquals(100_000L, repo.allOnce().first { it.id == bill.id }.amountPaise)
        // Undone: the whole bill counts, and the money is income again.
        repo.setSettled(db.transactions().allSplits().first { it.settledAt != null }, false)
        assertEquals(100_000L, repo.spentSince(0))
        assertEquals(emptySet<Long>(), Paybacks.credits(repo.allOnce(), db.transactions().allSplits()))
    }

    @Test fun aShareMarkedPaidByHandFindsItsPayment() {
        val bill = bobTxn(paise = 20_000, ts = 100 * hour, id = 1)
        val back = bobTxn(paise = 10_000, type = TxnType.CREDIT, merchant = "ASHA RAO", ts = 101 * hour, id = 2)
        val old = back.copy(id = 3, timestamp = 10 * hour)
        val other = back.copy(id = 4, amountPaise = 15_000)
        val stranger = back.copy(id = 5, merchant = "RAVI JAIN")
        val share = Split(txnId = 1, person = "Asha", sharePaise = 10_000, settledAt = 130 * hour)
        assertEquals(setOf(2L), Paybacks.credits(listOf(bill, old, back, other, stranger), listOf(share)))
        // Paid in cash: nothing received to leave out, but the bill still cost less.
        assertEquals(emptySet<Long>(), Paybacks.credits(listOf(bill, other), listOf(share)))
        assertEquals(10_000L, Paybacks.net(listOf(bill), listOf(share)).single().amountPaise)
    }

    @Test fun aPaybackAtTheSettledTimeCountsWhateverItsName() {
        val bill = bobTxn(paise = 20_000, ts = 100 * hour, id = 1)
        fun share(person: String) = listOf(Split(txnId = 1, person = person, sharePaise = 10_000, settledAt = 101 * hour))
        for (payer in listOf("Flatmate", "9876543210@ybl", null)) {
            val back = bobTxn(paise = 10_000, type = TxnType.CREDIT, merchant = payer, ts = 101 * hour, id = 2)
            assertEquals(setOf(2L), Paybacks.credits(listOf(bill, back), share("Asha")))
        }
        // Seconds apart, the name has to agree; at the same time, the matching name wins.
        val stranger = bobTxn(paise = 10_000, type = TxnType.CREDIT, merchant = "RAVI JAIN", ts = 101 * hour + 5_000, id = 3)
        assertEquals(emptySet<Long>(), Paybacks.credits(listOf(bill, stranger), share("Asha")))
        val both = listOf(stranger.copy(timestamp = 101 * hour), stranger.copy(id = 4, merchant = "ASHA RAO", timestamp = 101 * hour))
        assertEquals(setOf(4L), Paybacks.credits(both + bill, share("Asha")))
    }
}
