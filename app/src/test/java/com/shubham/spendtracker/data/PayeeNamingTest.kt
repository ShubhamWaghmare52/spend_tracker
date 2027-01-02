package com.shubham.spendtracker.data

import com.shubham.spendtracker.parser.NotificationParser
import com.shubham.spendtracker.parser.ParsedTxn
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import com.shubham.spendtracker.takeout.GooglePayTakeout
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** Names the user gives payees, and names learned from history and Google Pay. */
class PayeeNamingTest : RepositoryTest() {
    @Test fun namingAShopRenamesPastPaymentsAndNewOnes() = runBlocking {
        val first = repo.ingest(parsed(2000, merchant = "q673238055@ybl", ts = 1_000L, sourceApp = "JD-BOBSMS-S"))!!
        repo.ingest(parsed(3000, merchant = "q673238055@ybl", ts = 10_000_000L, sourceApp = "JD-BOBSMS-S"))
        repo.sortPayee(first, "Food", "Shree Tea Stall")
        assertEquals(listOf("Shree Tea Stall", "Shree Tea Stall"), repo.allOnce().map { it.merchant })
        assertEquals(listOf("Food", "Food"), repo.allOnce().map { it.category })
        val next = repo.ingest(parsed(2500, merchant = "q673238055@ybl", ts = 20_000_000L, sourceApp = "JD-BOBSMS-S"))!!
        assertEquals("Shree Tea Stall", next.merchant)
        assertEquals("Food", next.category)
    }

    @Test fun sortingAPayeeRenamesItsSpellingVariantsToo() = runBlocking {
        val a = repo.ingest(parsed(3000, merchant = "SHREE-TEA", ts = 1_000L, sourceApp = "JD-BOBSMS-S"))!!
        repo.ingest(parsed(4000, merchant = "Shree Tea", ts = 2_000_000L, sourceApp = "JD-BOBSMS-S"))
        repo.sortPayee(a, "Food", "Shree Tea Stall")
        assertEquals(listOf("Shree Tea Stall", "Shree Tea Stall"), repo.allOnce().sortedBy { it.timestamp }.map { it.merchant })
    }

    @Test fun multiWordMerchantRenamePersistsAcrossFuturePayments() = runBlocking {
        val first = repo.ingest(parsed(50000, merchant = "SHRI GANESH TRAVELS", ts = 1_000L, sourceApp = "JD-BOBSMS-S"))!!
        repo.renamePayee(first, "Ganesh Travels")
        assertEquals("Ganesh Travels", repo.allOnce().single().merchant)

        // Future payment with spaces (or different casing/punctuation) gets the alias automatically.
        val second = repo.ingest(parsed(60000, merchant = "Shri Ganesh Travels", ts = 2_000_000L, sourceApp = "JD-BOBSMS-S"))!!
        assertEquals("Ganesh Travels", second.merchant)

        // Updating the display name updates the alias for subsequent payments too.
        repo.renamePayee(second, "Ganesh Bus")
        val third = repo.ingest(parsed(70000, merchant = "SHRI GANESH TRAVELS", ts = 3_000_000L, sourceApp = "JD-BOBSMS-S"))!!
        assertEquals("Ganesh Bus", third.merchant)

        // Multi-word rename via Sort screen persists too.
        val sorted = repo.ingest(parsed(25000, merchant = "NEW BOMBAY BAKERY", ts = 4_000_000L, sourceApp = "JD-BOBSMS-S"))!!
        repo.sortPayee(sorted, "Food", "Bombay Bakery")
        val fourth = repo.ingest(parsed(30000, merchant = "New Bombay Bakery", ts = 5_000_000L, sourceApp = "JD-BOBSMS-S"))!!
        assertEquals("Bombay Bakery", fourth.merchant)
        assertEquals("Food", fourth.category)
    }

    @Test fun renameByNormalizedKeyCoversSpellingVariantsWithoutMergingVpas() = runBlocking {
        val a = repo.ingest(parsed(3000, merchant = "SHREE-TEA", ts = 1_000L, sourceApp = "JD-BOBSMS-S"))!!
        repo.ingest(parsed(4000, merchant = "Shree Tea", ts = 2_000_000L, sourceApp = "JD-BOBSMS-S"))
        repo.ingest(parsed(5000, merchant = "shree.tea", ts = 3_000_000L, sourceApp = "JD-BOBSMS-S"))
        repo.ingest(parsed(6000, merchant = "a.b@ybl", ts = 4_000_000L, sourceApp = "JD-BOBSMS-S"))
        repo.ingest(parsed(7000, merchant = "ab@ybl", ts = 5_000_000L, sourceApp = "JD-BOBSMS-S"))

        repo.renamePayee(a, "Shree Tea Stall")
        repo.renamePayee(repo.allOnce().single { it.timestamp == 4_000_000L }, "A B Shop")

        val byTs = repo.allOnce().associateBy { it.timestamp }
        assertEquals("Shree Tea Stall", byTs[1_000L]!!.merchant)
        assertEquals("Shree Tea Stall", byTs[2_000_000L]!!.merchant)
        assertEquals("Shree Tea Stall", byTs[3_000_000L]!!.merchant)
        assertEquals("A B Shop", byTs[4_000_000L]!!.merchant)
        // Distinct VPAs that only differ by a dot are not merged.
        assertEquals("ab@ybl", byTs[5_000_000L]!!.merchant)
    }

    @Test fun renamingBackToUpiIdClearsLearnedNameSoTakeoutCanNameItAgain() = runBlocking {
        val ts = 10_000_000L
        val sms = repo.ingest(parsed(5000, merchant = "q888999@ybl", ts = ts, sourceApp = "JD-BOBSMS-S"))!!
        repo.renamePayee(sms, "Temp Name")
        repo.renamePayee(repo.allOnce().single(), "q888999@ybl")
        assertEquals(null, db.transactions().payeeName("q888999@ybl"))
        assertEquals(emptyList<MerchantAlias>(), db.transactions().merchantAliases())
        val r = repo.importGooglePayNames(listOf(GooglePayTakeout.Entry(ts, 5000, TxnType.DEBIT, "Real Shop", null, null)))
        assertEquals(1, r.named)
        assertEquals("Real Shop", repo.allOnce().single().merchant)
    }

    @Test fun googlePayHistoryNamesUpiIdsWithoutAddingPayments() = runBlocking {
        val bob = "JD-BOBSMS-S"
        // The user already filed this shop's name under Food, and named another ID on the Sort screen.
        repo.ingest(parsed(1000, merchant = "Demo Tea Stall", ts = 1_000L, sourceApp = bob))!!.let { repo.setCategory(it, "Food") }
        val sorted = repo.ingest(parsed(2000, merchant = "q999@ybl", ts = 2_000_000L, sourceApp = bob))!!
        repo.sortPayee(sorted, "Groceries", "My Grocer")
        repo.ingest(parsed(4550, merchant = "gpay-12190447978@ok", ts = 10_000_000L, sourceApp = bob))
        repo.ingest(parsed(9000, merchant = "gpay-12190447978@ok", ts = 50_000_000L, sourceApp = bob))
        repo.ingest(parsed(3000, merchant = "q999@ybl", ts = 20_000_000L, sourceApp = bob))
        val before = repo.allOnce().size

        val entries = listOf(
            GooglePayTakeout.Entry(10_000_000L + 30_000, 4550, TxnType.DEBIT, "Demo Tea Stall", "1234", null),
            GooglePayTakeout.Entry(20_000_000L, 3000, TxnType.DEBIT, "Google's Grocer Name", null, null),
            GooglePayTakeout.Entry(90_000_000L, 77700, TxnType.DEBIT, "A Payment Not Here", null, null),
        )
        val r = repo.importGooglePayNames(entries)

        assertEquals(before, repo.allOnce().size)
        assertEquals(2, r.matched)
        assertEquals(1, r.payees)
        assertEquals(2, r.named)
        assertEquals(2, r.categorized)
        val byTs = repo.allOnce().associateBy { it.timestamp }
        assertEquals("Demo Tea Stall", byTs[10_000_000L]!!.merchant)
        assertEquals("Food", byTs[10_000_000L]!!.category)
        assertEquals("Demo Tea Stall", byTs[50_000_000L]!!.merchant)
        assertEquals("My Grocer", byTs[20_000_000L]!!.merchant)
        // Later payments to the ID show the name too.
        assertEquals("Demo Tea Stall", repo.ingest(parsed(100, merchant = "gpay-12190447978@ok", ts = 99_000_000L, sourceApp = bob))!!.merchant)
    }

    @Test fun googlePayHistoryCategorizesOtherPaymentsByRevealedName() = runBlocking {
        val bob = "JD-BOBSMS-S"
        repo.ingest(parsed(45000, merchant = "q555555@ybl", ts = 10_000_000L, sourceApp = bob))
        val entries = listOf(
            GooglePayTakeout.Entry(10_000_000L, 45000, TxnType.DEBIT, "Apollo Pharmacy", null, null),
        )
        val r = repo.importGooglePayNames(entries)
        assertEquals(1, r.named)
        assertEquals(1, r.categorized)
        val updated = repo.allOnce().single()
        assertEquals("Apollo Pharmacy", updated.merchant)
        assertEquals("Health", updated.category)
    }

    @Test fun historyNamesAPersonalIdAfterTheirFullName() = runBlocking {
        repo.ingest(parsed(5000, TxnType.DEBIT, "pranavbhosale2001@oksbi", ts = 1_000_000L))!!
        repo.ingest(parsed(49000, TxnType.CREDIT, "Pranav Amar Bhosale", ts = 5_000_000L, source = TxnSource.NOTIFICATION, sourceApp = "Google Pay"))!!

        repo.learnPayeeNamesFromHistory()

        assertEquals(listOf("Pranav Amar Bhosale", "Pranav Amar Bhosale"), repo.allOnce().sortedBy { it.timestamp }.map { it.merchant })
    }

    @Test fun historyScanLearnsNoAliasesWhenNothingWasRenamed() = runBlocking {
        val ts = LocalDate.of(2026, 11, 1).atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        // A bank SMS merged with the UPI app's own (differently spelled) name for the same payment.
        val rawSms = "Rs.200.00 debited from A/C XXXXXX1319 and credited to CAFE COFFEE DAY LTD on 01-11-26. Ref 650000000111."
        repo.ingest(ParsedTxn(20000, TxnType.DEBIT, "CAFE COFFEE DAY LTD", "1319", "650000000111", ts, TxnSource.SMS, "JD-BOBSMS-S", rawSms))
        repo.ingest(parsed(20000, TxnType.DEBIT, "Cafe", last4 = null, upiRef = null, ts = ts + 5_000, source = TxnSource.NOTIFICATION, sourceApp = "Google Pay"))
        repo.ingest(parsed(9900, merchant = "SHRI SAI TRAVELS", ts = ts + 86_400_000L, sourceApp = "JD-BOBSMS-S"))
        repo.learnPayeeNamesFromHistory(inferRenames = true)
        assertEquals(emptyList<MerchantAlias>(), db.transactions().merchantAliases())
    }

    @Test fun aBetterParsersNameIsntTakenForAnOldRename() = runBlocking {
        val note = NotificationParser.parseText("Google Pay", "Paid ₹500 to SHRI GANESH TRAVELS", 1_000L)!!
        db.transactions().insert(repo.ingest(note)!!.copy(id = 0, timestamp = 500_000_000L, merchant = "GANESH misread"))
        repo.learnPayeeNamesFromHistory()
        assertEquals(emptyList<MerchantAlias>(), db.transactions().merchantAliases())
    }
}
