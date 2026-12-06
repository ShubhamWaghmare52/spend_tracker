package com.shubham.spendtracker.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.ParsedTxn
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import com.shubham.spendtracker.statement.BankStatement
import com.shubham.spendtracker.statement.StatementLine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TransactionRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = TransactionRepository(db.transactions())
    }

    @After fun tearDown() {
        db.close()
    }

    private fun parsed(
        amountPaise: Long,
        type: TxnType = TxnType.DEBIT,
        merchant: String? = "SWIGGY",
        last4: String? = "1234",
        upiRef: String? = null,
        ts: Long = 1_760_000_000_000L,
        source: TxnSource = TxnSource.SMS,
        sourceApp: String = "AD-HDFCBK-S",
    ) = ParsedTxn(amountPaise, type, merchant, last4, upiRef, ts, source, sourceApp, "raw $ts $merchant")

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

    @Test fun splitCanExcludePayer() = runBlocking {
        val txn = repo.ingest(parsed(90000, TxnType.DEBIT, "Dinner"))!!
        repo.split(txn, listOf("Rahul", "Amit"), includeSelf = false)
        assertEquals(listOf(45000L, 45000L), db.transactions().splitsFor(txn.id).map { it.sharePaise })

        repo.split(txn, listOf("Rahul", "Amit"), includeSelf = true)
        assertEquals(listOf(30000L, 30000L), db.transactions().splitsFor(txn.id).map { it.sharePaise })
    }

    @Test fun statementImportEnrichesMatchedNotificationRow() = runBlocking {
        val ts = LocalDate.of(2026, 11, 1).atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val gpay = repo.ingest(
            parsed(20000, TxnType.DEBIT, "Cafe", last4 = null, upiRef = null, ts = ts, source = TxnSource.NOTIFICATION, sourceApp = "Google Pay"),
        )!!
        val statement = BankStatement(
            bank = "HDFC Bank",
            last4 = "4321",
            holder = null,
            lines = listOf(StatementLine(LocalDate.of(2026, 11, 1), "UPI-CAFE-cafe@icici-ICIC0-987654321012-COFFEE", "987654321012", 20000, TxnType.DEBIT, null)),
        )
        val plan = repo.importStatement(statement)
        assertEquals(0, plan.add.size)
        assertEquals(1, plan.enrich.size)
        val updated = repo.allOnce().single { it.id == gpay.id }
        assertEquals("4321", updated.accountLast4)
        assertEquals("987654321012", updated.upiRef)
    }

    @Test fun backupImportLinksSelfTransfers() = runBlocking {
        val debit = Transaction(
            amountPaise = 50000, type = TxnType.DEBIT, merchant = "me@okaxis", accountLast4 = "1111",
            source = TxnSource.SMS, sourceApp = "JD-BOBSMS-S", timestamp = 1_000_000L,
            upiRef = "999888777666", category = Categorizer.TRANSFERS, rawText = "debit",
        )
        val credit = Transaction(
            amountPaise = 50000, type = TxnType.CREDIT, merchant = "me@okaxis", accountLast4 = "2222",
            source = TxnSource.SMS, sourceApp = "AD-HDFCBK-S", timestamp = 1_005_000L,
            upiRef = "999888777666", category = Categorizer.INCOME, rawText = "credit",
        )
        val added = repo.importBackup(listOf(CsvBackup.Row(debit), CsvBackup.Row(credit)))
        assertEquals(2, added)
        assertEquals(listOf(Categorizer.SELF, Categorizer.SELF), repo.allOnce().map { it.category })
    }
}
