package com.shubham.spendtracker.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.shubham.spendtracker.insights.Balances
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.Deduper
import com.shubham.spendtracker.parser.NotificationParser
import com.shubham.spendtracker.parser.ParsedTxn
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DataEdgeCasesTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java).allowMainThreadQueries().build()
        repo = TransactionRepository(db.transactions())
    }

    @After fun tearDown() = db.close()

    private fun row(
        paise: Long = 50_000, type: TxnType = TxnType.DEBIT, merchant: String? = "Shop", ts: Long = 1_000_000L, category: String = Categorizer.OTHER,
        source: TxnSource = TxnSource.SMS, app: String = "JD-BOBSMS-S", ref: String? = null, raw: String = "raw $ts $merchant", last4: String? = "1319",
        note: String? = null, tags: String? = null, id: Long = 0,
    ) = Transaction(id, paise, type, merchant, last4, source, app, ts, ref, category, raw, note, tags)

    private fun parsed(r: Transaction) = ParsedTxn(r.amountPaise, r.type, r.merchant, r.accountLast4, r.upiRef, r.timestamp, r.source, r.sourceApp, r.rawText)

    @Test fun restoringOverAFreshImportBringsBackNotesTagsAndCategories() = runBlocking {
        repo.ingest(parsed(row(type = TxnType.CREDIT, merchant = "Asha Rao")))
        repo.importBackup(listOf(CsvBackup.Row(row(type = TxnType.CREDIT, merchant = "Asha Rao", category = "Rent", note = "deposit", tags = "Home"))))
        val now = repo.allOnce().single()
        assertEquals(listOf("Rent", "deposit", "Home"), listOf(now.category, now.note, now.tags))
    }

    @Test fun restoringNeverReplacesWhatTheUserHasNow() = runBlocking {
        val here = repo.ingest(parsed(row()))!!
        repo.setCategory(here, "Food")
        repo.saveNote(repo.allOnce().single(), "new", null)
        repo.importBackup(listOf(CsvBackup.Row(row(category = "Health", note = "old")), CsvBackup.Row(row(ts = 900_000_000L, category = "Health"))))
        assertEquals("new", repo.allOnce().first { it.id == here.id }.note)
        assertEquals("Food", repo.allOnce().first { it.id == here.id }.category)
        assertEquals("Food", db.transactions().merchantCategory("shop"))
    }

    @Test fun anOldOtherInABackupIsNotTheUsersChoice() = runBlocking {
        repo.importBackup(listOf(CsvBackup.Row(row(merchant = "Swiggy", category = Categorizer.OTHER))))
        assertEquals(null, db.transactions().merchantCategory("swiggy"))
    }

    @Test fun nothingIsRemovedWhenItsSafetyCopyFails() = runBlocking {
        db.transactions().insert(row(ref = "650000000111"))
        db.transactions().insert(row(ref = "650000000111", source = TxnSource.STATEMENT, app = "Statement: Bank of Baroda"))
        assertEquals(0, repo.removeStatementCopies { false })
        assertEquals(2, repo.allOnce().size)
    }

    @Test fun reReadingANotificationKeepsThePickedCategoryAndAccount() = runBlocking {
        val note = NotificationParser.parseText("Google Pay", "Asha Rao sent you ₹500", 1_000L)!!
        val id = db.transactions().insert(row(type = TxnType.CREDIT, merchant = "Asha (flat)", ts = 1_000L, category = "Rent", source = TxnSource.NOTIFICATION, app = "Google Pay", raw = note.rawText, last4 = "1319", ref = "650000000112"))
        repo.reparseNotifications()
        val now = repo.allOnce().single()
        assertEquals(listOf("Rent", "1319", "650000000112"), listOf(now.category, now.accountLast4, now.upiRef))
        assertTrue(id > 0)
    }

    @Test fun threeCopiesPoolTheirDetails() = runBlocking {
        db.transactions().insert(row(merchant = "Shop", last4 = null, raw = "same"))
        db.transactions().insert(row(merchant = null, last4 = "1319", raw = "same"))
        db.transactions().insert(row(merchant = null, last4 = null, raw = "same", note = "mine"))
        repo.removeCopies()
        val now = repo.allOnce().single()
        assertEquals(listOf("Shop", "1319", "mine"), listOf(now.merchant, now.accountLast4, now.note))
    }

    @Test fun aHandAddedPaymentStaysOnItsBankAfterItsSmsArrives() {
        val sms = row(ts = 1_000L, raw = "Rs.500 debited from A/c XX1319. Avl Bal: Rs.1000.00")
        val manual = row(ts = 100_000L, source = TxnSource.MANUAL, app = "${ManualPayment.SOURCE} + JD-BOBSMS-S", raw = ManualPayment.RAW_TEXT)
        val b = Balances.latest(listOf(sms, manual)).single()
        assertEquals("Bank of Baroda" to 50_000L, b.bank to b.balancePaise)
    }

    @Test fun aSplitNeverHasMorePayersThanShares() {
        val now = 1_800_000_000_000L
        val bill = row(paise = 20_000, merchant = "Cafe Leopold", ts = now - 1000_000, category = "Food", id = 1)
        val credits = listOf("Asha Rao", "Ravi Jain", "Neha Shah").mapIndexed { i, n -> row(10_000, TxnType.CREDIT, n, now - 900_000 + i, Categorizer.INCOME, id = 10L + i) }
        val found = SplitSuggestions.find(listOf(bill) + credits, emptyList(), now)
        assertTrue(found.all { it.payers.size <= it.ways })
    }

    @Test fun equalMandatesWithTheirOwnReferencesAreTwoPayments() = runBlocking {
        repo.ingest(parsed(row(ref = "650000000301", merchant = "ACME SIP", raw = "UPI Mandate: Sent Rs.500 to ACME SIP")))
        repo.ingest(parsed(row(ref = "650000000302", merchant = "OTHER SIP", ts = 9_000_000L, raw = "UPI Mandate: Sent Rs.500 to OTHER SIP")))
        assertEquals(2, repo.allOnce().size)
    }

    @Test fun aRepostedNotificationIsCountedOnce() = runBlocking {
        val app = row(merchant = "Tea Stall", source = TxnSource.NOTIFICATION, app = "Google Pay", last4 = null, raw = "Paid ₹500 to Tea Stall")
        repo.ingest(parsed(app))
        repo.ingest(parsed(row(merchant = "tea@okaxis", ts = 1_005_000L, ref = "650000000401")))
        repo.ingest(parsed(app.copy(timestamp = 1_020_000L)))
        assertEquals(1, repo.allOnce().size)
    }

    @Test fun twoIdenticalStatementLinesAreTwoPayments() {
        val a = row(source = TxnSource.STATEMENT, app = "Statement: SBI", raw = "same line")
        assertEquals(false, Deduper.sameRecord(a, a.copy(id = 2, timestamp = a.timestamp + 1000)))
        assertEquals(true, Deduper.sameRecord(a, a.copy(id = 2)))
    }

    @Test fun reportsMaskEveryAccountEndingAndReference() {
        val m = com.shubham.spendtracker.ingest.CrashReporter::maskMessage
        for (secret in listOf("Card ending 4410 used", "account no. ending with 4410 debited", "UTR HDFCN52026110244107788", "A/c 4410 debited")) {
            assertTrue(m(secret), "4410" !in m(secret))
        }
        assertEquals("Rs.4410.00 paid on 02-11-2026", m("Rs.4410.00 paid on 02-11-2026"))
    }

    @Test fun aRefundedPaymentInABackupDoesntHideTheShopsLaterSpending() = runBlocking {
        val failed = row(merchant = "Vaishali Stores", category = Categorizer.SELF, ref = "650000000501")
        repo.importBackup(listOf(CsvBackup.Row(failed)))
        val later = repo.ingest(parsed(row(merchant = "Vaishali Stores", ts = 900_000_000L, ref = "650000000502")))!!
        assertEquals(Categorizer.OTHER, later.category)
    }

    @Test fun equalPaymentsAtTheSameMomentOnTwoAccountsAreBothRestored() = runBlocking {
        val a = row(source = TxnSource.STATEMENT, app = "Statement: SBI", last4 = "1111")
        assertEquals(2, repo.importBackup(listOf(CsvBackup.Row(a), CsvBackup.Row(a.copy(accountLast4 = "2222")))))
    }
}
