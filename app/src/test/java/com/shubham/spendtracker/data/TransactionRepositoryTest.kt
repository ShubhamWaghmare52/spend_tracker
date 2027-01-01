package com.shubham.spendtracker.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.ParsedTxn
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import com.shubham.spendtracker.statement.BankStatement
import com.shubham.spendtracker.statement.StatementLine
import com.shubham.spendtracker.takeout.GooglePayTakeout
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

    private val topUpText = "Balance added successfully. Rs 491.00 added to Amazon Pay Wallet. Updated Balance: 1270.99."

    @Test fun walletTopUpPairIsASelfTransferButAFriendsPaymentIsNot() = runBlocking {
        val load = repo.ingest(parsed(49100, TxnType.DEBIT, "amazonpaybalanceload@yapl", ts = 1_000_000L))!!
        val credit = repo.ingest(
            parsed(49100, TxnType.CREDIT, null, last4 = null, ts = 1_060_000L, source = TxnSource.NOTIFICATION, sourceApp = "Amazon Pay")
                .copy(rawText = topUpText),
        )!!
        val friend = repo.ingest(parsed(49000, TxnType.CREDIT, "Pranav Amar Bhosale", ts = 900_000L, source = TxnSource.NOTIFICATION, sourceApp = "Google Pay"))!!
        val walletSpend = repo.ingest(parsed(49192, TxnType.DEBIT, "Amazon Pay", last4 = null, ts = 800_000L, source = TxnSource.NOTIFICATION, sourceApp = "Amazon Pay"))!!

        assertEquals(Categorizer.SELF, load.category)
        assertEquals(Categorizer.SELF, credit.category)
        assertEquals(Categorizer.INCOME, friend.category)
        assertEquals("Shopping", walletSpend.category)
    }

    @Test fun walletCashbackIsStillIncome() {
        val cashback = "Cashback Rs 10 added to Amazon Pay Wallet"
        assertEquals(Categorizer.INCOME, Categorizer.categorize(TxnType.CREDIT, null, cashback))
        assertEquals(Categorizer.SELF, Categorizer.categorize(TxnType.CREDIT, null, topUpText))
        assertEquals(Categorizer.SELF, Categorizer.categorize(TxnType.DEBIT, "Amazonpaybalanceload", "debited"))
        assertEquals("Shopping", Categorizer.categorize(TxnType.DEBIT, "Amazon", "debited"))
    }

    @Test fun repairMarksOldWalletTopUpsButKeepsTheUsersOwnChoices() = runBlocking {
        fun row(type: TxnType, merchant: String?, raw: String, ts: Long, category: String, note: String? = null) = Transaction(
            amountPaise = 49100, type = type, merchant = merchant, accountLast4 = null, source = TxnSource.SMS, sourceApp = "AD-BOBSMS-S",
            timestamp = ts, upiRef = null, category = category, rawText = raw, note = note,
        )
        db.transactions().insert(row(TxnType.DEBIT, "amazonpaybalanceload@yapl", "debit", 1_000L, "Shopping"))
        db.transactions().insert(row(TxnType.CREDIT, null, topUpText, 2_000L, Categorizer.INCOME))
        db.transactions().insert(row(TxnType.DEBIT, "amazonpaybalanceload@yapl", "debit", 3_000L, "Shopping", note = "gift card"))
        db.transactions().insert(row(TxnType.CREDIT, "Rahul", "Rs 491 credited", 4_000L, Categorizer.INCOME))

        assertEquals(2, repo.markWalletTopUps())
        assertEquals(0, repo.markWalletTopUps())

        assertEquals(
            listOf(Categorizer.SELF, Categorizer.SELF, "Shopping", Categorizer.INCOME),
            repo.allOnce().sortedBy { it.timestamp }.map { it.category },
        )
    }

    @Test fun personalIdJoinsTheNamedPersonWhenTheNameIsUnambiguous() {
        val names = listOf("Pranav Amar Bhosale", "PRANAV AMAR BHOSALE", "Rahul Sharma", "Pranav Joshi")
        assertEquals("Pranav Amar Bhosale", com.shubham.spendtracker.parser.HandleNames.nameFor("pranavbhosale2001@oksbi", names))
        assertEquals("Rahul Sharma", com.shubham.spendtracker.parser.HandleNames.nameFor("sharma.rahul-2@okaxis", names))
        // Two different people could spell it, or the ID is too short or masked: no guess.
        assertEquals(null, com.shubham.spendtracker.parser.HandleNames.nameFor("pranavbhosale@oksbi", names + "Pranav K Bhosale"))
        assertEquals(null, com.shubham.spendtracker.parser.HandleNames.nameFor("rs@okaxis", names))
        assertEquals(null, com.shubham.spendtracker.parser.HandleNames.nameFor("*vi77@okaxis", names))
    }

    @Test fun historyNamesAPersonalIdAfterTheirFullName() = runBlocking {
        repo.ingest(parsed(5000, TxnType.DEBIT, "pranavbhosale2001@oksbi", ts = 1_000_000L))!!
        repo.ingest(parsed(49000, TxnType.CREDIT, "Pranav Amar Bhosale", ts = 5_000_000L, source = TxnSource.NOTIFICATION, sourceApp = "Google Pay"))!!

        repo.learnPayeeNamesFromHistory()

        assertEquals(listOf("Pranav Amar Bhosale", "Pranav Amar Bhosale"), repo.allOnce().sortedBy { it.timestamp }.map { it.merchant })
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

    @Test fun importingAStatementNamesBlankCreditsAndExpandsCutOffIds() = runBlocking {
        // The full ID is known from an earlier payment, so the statement's cut-off one expands to it.
        repo.ingest(parsed(1000, TxnType.DEBIT, merchant = "vijaywaghmare2002-1@okaxis", ts = 500_000L, upiRef = "999999999999"))
        val credit = repo.ingest(
            parsed(300000, TxnType.CREDIT, merchant = null, last4 = null, upiRef = "123456789012", ts = 1_000_000L, sourceApp = "JX-BOBSMS-S"),
        )!!
        val statement = BankStatement(
            bank = "Bank of Baroda", last4 = "1319", holder = null,
            lines = listOf(StatementLine(LocalDate.of(2026, 1, 12), "UPI/123456789012/09:33:17/UPI/vijaywaghmare2002-1", "123456789012", 300000, TxnType.CREDIT, null)),
        )
        repo.importStatement(statement)
        assertEquals("vijaywaghmare2002-1@okaxis", repo.allOnce().single { it.id == credit.id }.merchant)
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

    @Test fun repairRemovesFlippedStatementRowsAndRestoresFalseSelfTransfers() = runBlocking {
        // Real BoB debit on Nov 13 + broken pre-fix flipped CREDIT statement row on same account & ref.
        val novSms = Transaction(
            amountPaise = 500000, type = TxnType.DEBIT, merchant = "Neetawaghmare", accountLast4 = "1319",
            source = TxnSource.SMS, sourceApp = "JD-BOBSMS-S", timestamp = 1_794_576_678_000L,
            upiRef = "631745846441", category = Categorizer.SELF, rawText = "bob debit",
        )
        val brokenStmtCredit = Transaction(
            amountPaise = 500000, type = TxnType.CREDIT, merchant = "neetawaghma", accountLast4 = "1319",
            source = TxnSource.STATEMENT, sourceApp = "Statement: Bank", timestamp = 1_794_576_678_000L,
            upiRef = "631745846441", category = Categorizer.SELF, rawText = "Bank statement, 2026-11-13: UPI/631745846441/...",
        )
        // Dec 7 debit to Neetawaghmare that got poisoned as Self transfer by markPaymentsToOwnPayees.
        val dec7Debit = Transaction(
            amountPaise = 330000, type = TxnType.DEBIT, merchant = "Neetawaghmare", accountLast4 = "1319",
            source = TxnSource.SMS, sourceApp = "JD-BOBSMS-S", timestamp = 1_796_657_220_000L,
            upiRef = "634120000001", category = Categorizer.SELF, rawText = "bob debit dec 7",
        )
        // Real cross-account self transfer (BoB -> HDFC) on Dec 3 must remain Self transfer.
        val realOut = Transaction(
            amountPaise = 330000, type = TxnType.DEBIT, merchant = "Waghmareshubham", accountLast4 = "1319",
            source = TxnSource.SMS, sourceApp = "JD-BOBSMS-S", timestamp = 1_796_237_940_000L,
            upiRef = "633700000001", category = Categorizer.SELF, rawText = "bob to hdfc",
        )
        val realIn = Transaction(
            amountPaise = 330000, type = TxnType.CREDIT, merchant = "*am", accountLast4 = "4842",
            source = TxnSource.SMS, sourceApp = "AD-HDFCBK-S", timestamp = 1_796_237_945_000L,
            upiRef = "633700000001", category = Categorizer.SELF, rawText = "hdfc from bob",
        )

        val dao = db.transactions()
        listOf(novSms, brokenStmtCredit, dec7Debit, realOut, realIn).forEach { dao.insert(it) }

        val fixed = repo.repairStatementSelfTransfers()
        assertEquals(3, fixed) // 1 broken statement row deleted + 2 false Self transfers restored

        val rows = repo.allOnce().sortedBy { it.timestamp }
        assertEquals(4, rows.size)
        assertEquals(Categorizer.OTHER, rows.first { it.upiRef == "631745846441" }.category)
        assertEquals(Categorizer.OTHER, rows.first { it.upiRef == "634120000001" }.category)
        assertEquals(listOf(Categorizer.SELF, Categorizer.SELF), rows.filter { it.upiRef == "633700000001" }.map { it.category })

        // Re-ingesting a same-account opposite-type row must not pair as Self transfer anymore.
        assertEquals(emptyList<Transaction>(), com.shubham.spendtracker.parser.Deduper.selfTransferPair(listOf(novSms, brokenStmtCredit)))
    }

    private fun row(
        amountPaise: Long,
        type: TxnType,
        merchant: String?,
        last4: String?,
        source: TxnSource,
        sourceApp: String,
        ts: Long,
        upiRef: String? = null,
        category: String = Categorizer.OTHER,
    ) = Transaction(
        amountPaise = amountPaise, type = type, merchant = merchant, accountLast4 = last4, source = source,
        sourceApp = sourceApp, timestamp = ts, upiRef = upiRef, category = category, rawText = "raw $ts",
    )

    @Test fun sameBankTransferPairsWhenUserHasTwoAccountsThere() = runBlocking {
        val dao = db.transactions()
        // Two Bank of Baroda accounts are known (1319 and 7788).
        dao.insert(row(1000, TxnType.DEBIT, "Shop", "7788", TxnSource.SMS, "JD-BOBSMS-S", 1_000L))
        // Statement of ••1319 sends 5,000 out; the other account's SMS (no digits in it) receives it.
        val out = row(500000, TxnType.DEBIT, "me-3@ok", "1319", TxnSource.STATEMENT, "Statement: Bank of Baroda", 2_000L, "640000000001")
        val inn = row(500000, TxnType.CREDIT, "me", null, TxnSource.SMS, "JD-BOBSMS-S", 2_500L, "640000000001", Categorizer.INCOME)
        dao.insert(out)
        repo.ingest(parsed(500000, TxnType.CREDIT, "me", last4 = null, upiRef = "640000000001", ts = 2_500L, sourceApp = "JD-BOBSMS-S"))
        val pair = repo.allOnce().filter { it.upiRef == "640000000001" }
        assertEquals(2, pair.size)
        assertEquals(listOf(Categorizer.SELF, Categorizer.SELF), pair.map { it.category })
        // With a single account at the bank, the same rows are one account seen twice: no self transfer.
        val single = com.shubham.spendtracker.parser.Deduper.AccountBook(listOf("Bank of Baroda" to "1319"))
        assertEquals(emptyList<Transaction>(), com.shubham.spendtracker.parser.Deduper.selfTransferPair(listOf(out, inn), single))
    }

    @Test fun repairBacksUpRemovedRowsAndKeepsSecondEqualPayment() = runBlocking {
        val dao = db.transactions()
        val day = LocalDate.of(2026, 11, 2).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        // The named statement has one 20-rupee tea; an older unknown-bank import has two of them that day.
        dao.insert(row(2000, TxnType.DEBIT, "Tea", "1319", TxnSource.STATEMENT, "Statement: Bank of Baroda", day))
        dao.insert(row(2000, TxnType.DEBIT, "Tea", "1319", TxnSource.STATEMENT, "Statement: Bank", day + 1_000))
        dao.insert(row(2000, TxnType.DEBIT, "Tea", "1319", TxnSource.STATEMENT, "Statement: Bank", day + 2_000))
        var backedUp: List<Transaction> = emptyList()
        repo.repairStatementSelfTransfers { backedUp = it; true }
        assertEquals(1, backedUp.size)
        assertEquals(2, repo.allOnce().size)
    }

    @Test fun truncatedStatementVpaTakesKnownNameAndCategory() = runBlocking {
        val dao = db.transactions()
        val sms = repo.ingest(parsed(15000, TxnType.DEBIT, "gpay-12190447978@okbizaxis", upiRef = "650000000001", ts = 1_000L, sourceApp = "JD-BOBSMS-S"))!!
        repo.setCategory(sms, "Food")
        val ts = LocalDate.of(2026, 11, 3).atTime(9, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val statement = BankStatement(
            bank = "Bank of Baroda", last4 = "1319", holder = null,
            lines = listOf(StatementLine(LocalDate.of(2026, 11, 3), "UPI/650000000777/09:00:00/UPI/gpay-12190447978@ok/UPI", null, 12000, TxnType.DEBIT, null)),
        )
        val plan = repo.importStatement(statement)
        assertEquals(1, plan.add.size)
        val added = repo.allOnce().single { it.source == TxnSource.STATEMENT }
        assertEquals("gpay-12190447978@okbizaxis", added.merchant)
        assertEquals("Food", added.category)
        // An ID that several known ones start with stays as the statement printed it.
        dao.insert(row(100, TxnType.DEBIT, "rushikeshkumbhar.r1@okaxis", null, TxnSource.SMS, "JD-BOBSMS-S", ts))
        dao.insert(row(100, TxnType.DEBIT, "rushikeshkumbhar.r1@ybl", null, TxnSource.SMS, "JD-BOBSMS-S", ts + 1))
        dao.insert(row(100, TxnType.DEBIT, "rushikeshkumbhar.r1", "1319", TxnSource.STATEMENT, "Statement: Bank of Baroda", ts + 2))
        repo.resolveTruncatedPayees()
        assertEquals("rushikeshkumbhar.r1", repo.allOnce().single { it.timestamp == ts + 2 }.merchant)
    }

    @Test fun statementCopyOfSmsPaymentIsRemovedAndBackedUp() = runBlocking {
        val dao = db.transactions()
        val sms = row(11067, TxnType.CREDIT, null, "1319", TxnSource.SMS, "VM-BOBSMS-S", 5_000L, "657568605135", Categorizer.INCOME)
        val copy = row(11067, TxnType.CREDIT, "vajreshbhiku@okicic", "1319", TxnSource.STATEMENT, "Statement: Bank of Baroda", 2_000L, "657568605135", Categorizer.INCOME)
        // Same ref, other direction: the other half of a self transfer, which stays.
        val otherHalf = row(11067, TxnType.DEBIT, "me", "4842", TxnSource.STATEMENT, "Statement: HDFC Bank", 2_500L, "657568605135", Categorizer.SELF)
        dao.insert(sms); val copyId = dao.insert(copy); dao.insert(otherHalf)
        dao.updateNote(copyId, "from Vajresh", null)
        var backedUp: List<Transaction> = emptyList()
        assertEquals(1, repo.removeStatementCopies { backedUp = it; true })
        assertEquals(listOf(copyId), backedUp.map { it.id })
        val left = repo.allOnce()
        assertEquals(2, left.size)
        assertEquals("from Vajresh", left.single { it.source == TxnSource.SMS }.note)
        assertEquals(0, repo.removeStatementCopies())
    }

    @Test fun reimportClearsMisreadStatementRowsForItsAccountAndDatesOnly() = runBlocking {
        val dao = db.transactions()
        val day = LocalDate.of(2026, 11, 28)
        val line = StatementLine(day, "UPI/633294667431/11:03:31/UPI/neshasonuly@oksbi/U", null, 1000, TxnType.DEBIT, 118956)
        val statement = BankStatement(bank = "Bank of Baroda", last4 = "1319", holder = null, lines = listOf(line))
        val text = com.shubham.spendtracker.statement.StatementImport.rawText(statement, line)
        val ts = day.atTime(11, 3, 31).toInstant(ZoneOffset.UTC).toEpochMilli()
        fun stmtRow(type: TxnType, last4: String, at: Long) = Transaction(
            amountPaise = 1000, type = type, merchant = "neshasonuly@oksbi", accountLast4 = last4, source = TxnSource.STATEMENT,
            sourceApp = "Statement: Bank of Baroda", timestamp = at, upiRef = "633294667431", category = Categorizer.SELF, rawText = text,
        )
        val phantom = dao.insert(stmtRow(TxnType.CREDIT, "1319", ts)) // an older reader got the direction wrong
        val real = dao.insert(stmtRow(TxnType.DEBIT, "1319", ts).copy(category = Categorizer.TRANSFERS))
        val otherAccount = dao.insert(stmtRow(TxnType.CREDIT, "4842", ts).copy(upiRef = "1", sourceApp = "Statement: HDFC Bank"))
        val otherDay = dao.insert(stmtRow(TxnType.CREDIT, "1319", ts + 3 * 86_400_000L).copy(upiRef = "2"))
        var backedUp: List<Transaction> = emptyList()
        val plan = repo.importStatement(statement) { backedUp = it; true }
        assertEquals(0, plan.add.size)
        assertEquals(listOf(phantom), plan.stale.map { it.id })
        assertEquals(listOf(phantom), backedUp.map { it.id })
        assertEquals(setOf(real, otherAccount, otherDay), repo.allOnce().map { it.id }.toSet())
    }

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

    @Test fun renamingPayeeUpdatesPastFutureAndBackupRestore() = runBlocking {
        val rawSms = "Rs.120.00 debited from A/C XXXXXX1319 and credited to q777888@ybl on 03-11-26. Ref 650000000888."
        val sms = repo.ingest(
            ParsedTxn(12000, TxnType.DEBIT, "q777888@ybl", "1319", "650000000888", 10_000_000L, TxnSource.SMS, "JD-BOBSMS-S", rawSms),
        )!!
        repo.renamePayee(sms, "Corner Chai")
        assertEquals("Corner Chai", repo.allOnce().single().merchant)
        // Fix a typo after it was already renamed from the VPA.
        repo.renamePayee(repo.allOnce().single(), "Corner Tea")
        assertEquals("Corner Tea", repo.allOnce().single().merchant)
        // Backup and restore into a fresh repository keeps the VPA->name mapping for future SMS.
        val csv = repo.backupCsv().first
        val freshDb = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val freshRepo = TransactionRepository(freshDb.transactions())
            assertEquals(1, freshRepo.importBackup(CsvBackup.read(csv)))
            val later = freshRepo.ingest(parsed(15000, merchant = "q777888@ybl", ts = 20_000_000L, sourceApp = "JD-BOBSMS-S"))!!
            assertEquals("Corner Tea", later.merchant)
        } finally {
            freshDb.close()
        }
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

    @Test fun multiWordRenameSurvivesBackupRestore() = runBlocking {
        val rawSms = "Rs.500.00 debited from A/C XXXXXX1319 and credited to SHRI GANESH TRAVELS on 03-11-26. Ref 650000000889."
        val first = repo.ingest(
            ParsedTxn(50000, TxnType.DEBIT, "SHRI GANESH TRAVELS", "1319", "650000000889", 1_000L, TxnSource.SMS, "JD-BOBSMS-S", rawSms),
        )!!
        repo.renamePayee(first, "Ganesh Travels")
        val csv = repo.backupCsv().first
        val freshDb = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val freshRepo = TransactionRepository(freshDb.transactions())
            assertEquals(1, freshRepo.importBackup(CsvBackup.read(csv)))
            val later = freshRepo.ingest(parsed(60000, merchant = "SHRI GANESH TRAVELS", ts = 2_000_000L, sourceApp = "JD-BOBSMS-S"))!!
            assertEquals("Ganesh Travels", later.merchant)
        } finally {
            freshDb.close()
        }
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

    @Test fun sortingAPayeeRenamesItsSpellingVariantsToo() = runBlocking {
        val a = repo.ingest(parsed(3000, merchant = "SHREE-TEA", ts = 1_000L, sourceApp = "JD-BOBSMS-S"))!!
        repo.ingest(parsed(4000, merchant = "Shree Tea", ts = 2_000_000L, sourceApp = "JD-BOBSMS-S"))
        repo.sortPayee(a, "Food", "Shree Tea Stall")
        assertEquals(listOf("Shree Tea Stall", "Shree Tea Stall"), repo.allOnce().sortedBy { it.timestamp }.map { it.merchant })
    }

    @Test fun notificationOnlyRenameSurvivesBackupRestore() = runBlocking {
        val note = com.shubham.spendtracker.parser.NotificationParser.parseText("Google Pay", "Paid ₹500 to SHRI GANESH TRAVELS", 1_000L)!!
        val first = repo.ingest(note)!!
        repo.renamePayee(first, "Ganesh Travels")
        val csv = repo.backupCsv().first
        val freshDb = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val freshRepo = TransactionRepository(freshDb.transactions())
            assertEquals(1, freshRepo.importBackup(CsvBackup.read(csv)))
            val later = com.shubham.spendtracker.parser.NotificationParser.parseText("Google Pay", "Paid ₹700 to SHRI GANESH TRAVELS", 2_000_000L)!!
            assertEquals("Ganesh Travels", freshRepo.ingest(later)!!.merchant)
        } finally {
            freshDb.close()
        }
    }

    private suspend fun dinnerOwedBy(vararg people: String): Transaction {
        val dinner = repo.ingest(parsed(100_000, merchant = "Cafe Leopold", ts = 1_000_000L))!!
        repo.split(dinner, people.toList())
        return dinner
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

    @Test fun aSecondEqualPaymentWithItsOwnReferenceIsKept() = runBlocking {
        // Two ₹20 teas in a minute, the app's notification for the first one only.
        repo.ingest(parsed(2_000, merchant = "Tea Stall", last4 = null, ts = 1_000_000L, source = TxnSource.NOTIFICATION, sourceApp = "Google Pay"))
        repo.ingest(parsed(2_000, merchant = "tea@okaxis", upiRef = "650000000331", ts = 1_005_000L))
        repo.ingest(parsed(2_000, merchant = "tea@okaxis", upiRef = "650000000332", ts = 1_060_000L))
        assertEquals(listOf("650000000331", "650000000332"), repo.allOnce().map { it.upiRef })
    }

    @Test fun aCategoryPickedForANamedCreditSurvivesAReScan() = runBlocking {
        val gift = repo.ingest(parsed(50_000, TxnType.CREDIT, "Rahul Sharma", ts = 9_000_000L))!!
        repo.setCategory(gift, Categorizer.SELF)
        repo.clearSmsImports(0L, repo.allOnce().map { TransactionRepository.messageKey(it.rawText) }.toSet())
        assertEquals(Categorizer.SELF, repo.allOnce().single().category)
    }

    @Test fun otherPickedByTheUserIsLeftAlone() = runBlocking {
        val shop = repo.ingest(parsed(50_000, merchant = "Swiggy", ts = 9_000_000L))!!
        repo.setCategory(shop, Categorizer.OTHER)
        assertEquals(0, repo.recategoriseOther())
        assertEquals(Categorizer.OTHER, repo.allOnce().single().category)
    }

    @Test fun reimportingAStatementNeverLeavesASplitWithoutItsPayment() = runBlocking {
        val day = LocalDate.of(2026, 11, 2)
        fun statement(vararg lines: StatementLine) = BankStatement("Bank of Baroda", "1319", null, lines.toList())
        val dinner = StatementLine(day, "PRCR/CAFE LEOPOLD/MUMBAI", null, 100_000, TxnType.DEBIT, null)
        val other = StatementLine(day, "PRCR/DMART/PUNE", null, 70_000, TxnType.DEBIT, null)
        repo.importStatement(statement(dinner, other))
        val row = repo.allOnce().first { it.amountPaise == 100_000L }
        repo.split(row, listOf("Rahul"))
        // A later export words the same line differently and with another amount, so it no longer matches.
        repo.importStatement(statement(dinner.copy(narration = "PRCR/CAFE LEO/MUM", amountPaise = 100_500), other))
        val ids = repo.allOnce().map { it.id }.toSet()
        assertEquals(emptyList<Split>(), db.transactions().allSplits().filter { it.txnId !in ids })
        assertEquals(1, db.transactions().allSplits().size)
    }

    @Test fun aBetterParsersNameIsntTakenForAnOldRename() = runBlocking {
        val note = com.shubham.spendtracker.parser.NotificationParser.parseText("Google Pay", "Paid ₹500 to SHRI GANESH TRAVELS", 1_000L)!!
        db.transactions().insert(repo.ingest(note)!!.copy(id = 0, timestamp = 500_000_000L, merchant = "GANESH misread"))
        repo.learnPayeeNamesFromHistory()
        assertEquals(emptyList<MerchantAlias>(), db.transactions().merchantAliases())
    }

    @Test fun aSelfTransferPickedForANamedCreditSurvivesAStatementCleanup() = runBlocking {
        val day = LocalDate.of(2026, 11, 2)
        fun statement(line: StatementLine) = BankStatement("Bank of Baroda", "1319", null, listOf(line))
        val own = repo.ingest(parsed(49_000, TxnType.CREDIT, "Asha Rao", last4 = null, source = TxnSource.NOTIFICATION, sourceApp = "Google Pay"))!!
        repo.setCategory(own, Categorizer.SELF)
        val line = StatementLine(day, "PRCR/CAFE LEOPOLD/MUMBAI", null, 100_000, TxnType.DEBIT, null)
        repo.importStatement(statement(line))
        val plan = repo.importStatement(statement(line.copy(amountPaise = 100_500))) // the first row is now stale
        assertEquals(1, plan.stale.size)
        assertEquals(Categorizer.SELF, repo.allOnce().first { it.id == own.id }.category)
    }
}
