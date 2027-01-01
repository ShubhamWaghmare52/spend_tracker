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

    private val dueDay = java.time.LocalDate.of(2026, 12, 10).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val hour = 3_600_000L

    private fun notice(payee: String?, app: String = "JD-BOBSMS-S", due: Long = dueDay, paise: Long = 50_000) =
        com.shubham.spendtracker.parser.ParsedUpcoming(paise, payee, due, "1319", app, due - 24 * hour, "notice $payee")

    private suspend fun saved() = db.transactions().sameUpcoming(50_000, dueDay, "JD-BOBSMS-S") + db.transactions().sameUpcoming(50_000, dueDay, "AX-HDFCBK-S")

    @Test fun equalDebitsToDifferentPayeesAreBothComing() = runBlocking {
        val now = System.currentTimeMillis()
        val due = now + 24 * hour
        repo.saveUpcoming(notice("ACME SIP", due = due))
        assertEquals(true, repo.saveUpcoming(notice("STREAMFLIX", due = due)))
        assertEquals(false, repo.saveUpcoming(notice("ACME SIP", due = due)))
        val stored = db.transactions().sameUpcoming(50_000, due, "JD-BOBSMS-S")
        assertEquals(2, com.shubham.spendtracker.insights.Upcoming.pending(stored, emptyList(), emptyList(), now).size)
    }

    @Test fun twoNamesForOneDebitAreStillOne() {
        val stored = listOf("ACME", "ACME HOME LOANS", null).mapIndexed { i, p ->
            UpcomingDebit(i + 1L, 50_000, p, dueDay, "1319", "JD-BOBSMS-S", dueDay - i * hour, "x")
        }
        assertEquals(1, com.shubham.spendtracker.insights.Upcoming.pending(stored, emptyList(), emptyList(), dueDay - hour).size)
    }

    @Test fun oneDebitPaysOneNotice() {
        val stored = listOf(0, 1).map { UpcomingDebit(it + 1L, 50_000, null, dueDay + it * 24 * hour, "1319", "JD-BOBSMS-S", dueDay - 24 * hour, "x") }
        val paid = row(merchant = "ACH", ts = dueDay + 14 * hour)
        val left = com.shubham.spendtracker.insights.Upcoming.pending(stored, listOf(paid), emptyList(), dueDay + 15 * hour)
        assertEquals(listOf(2L), left.map { it.notice.id })
    }

    @Test fun hidingOneNoticeLeavesTheOtherBanks() = runBlocking {
        db.transactions().insertUpcoming(UpcomingDebit(0, 50_000, "ACME", dueDay, "1319", "JD-BOBSMS-S", dueDay, "a"))
        db.transactions().insertUpcoming(UpcomingDebit(0, 50_000, "ACME", dueDay, "4410", "AX-HDFCBK-S", dueDay, "b"))
        repo.dismissUpcoming(saved().first { it.sourceApp == "JD-BOBSMS-S" })
        assertEquals(listOf("AX-HDFCBK-S"), saved().map { it.sourceApp })
    }

    @Test fun aSettledCreditStaysUsedWhenAReScanShiftsItsTime() {
        val now = 1_800_000_000_000L
        val bill = row(paise = 20_000, merchant = "Cafe Leopold", ts = now - 1_000_000, category = "Food", id = 1)
        val credit = row(10_000, TxnType.CREDIT, "Asha Rao", now - 900_000, Categorizer.INCOME, id = 2)
        val used = Split(txnId = 99, person = "Asha Rao", sharePaise = 10_000, settledAt = credit.timestamp - 7_000)
        assertTrue(SplitSuggestions.find(listOf(bill, credit), listOf(used), now).isEmpty())
    }

    @Test fun clearlyNotAPaymentWordings() {
        val p = { t: String -> com.shubham.spendtracker.parser.SmsParser.parse("JD-HDFCBK-S", t, 1_000L) }
        assertEquals(null, p("Rs.500 will be automatically debited from your A/c XX1234 on 05-12-26 for ACME"))
        assertEquals(null, p("Your Credit Card XX1234 has been credited with 500 reward points"))
        assertEquals(null, p("Your Credit Card XX1234 has been credited with 500.00 bonus points"))
        assertEquals("Haldiram’s", NotificationParser.parseText("Google Pay", "Paid ₹250 to Haldiram’s", 1_000L)!!.merchant)
        assertEquals(50_000L, p("Your A/c XX1234 has been credited with 500.00 on 05-12-26")!!.amountPaise)
    }

    @Test fun aLateSmsIsRecognisedByItsSentTimeInAReScan() = runBlocking {
        val sent = 1_000_000L
        val sms = row(ts = sent, raw = "Rs.500 debited from A/c XX1319")
        val live = repo.ingest(parsed(sms))!!
        repo.saveNote(live, "keep me", null)
        val received = parsed(sms.copy(timestamp = sent + hour))
        assertEquals(null, repo.ingest(received, settleSplits = false, sentAt = sent))
        assertEquals(1, repo.allOnce().size)
        // Another payment of the same amount, sent then too, is still its own.
        assertTrue(repo.ingest(received.copy(rawText = "Rs.500 debited from A/c XX1319 for tea"), settleSplits = false, sentAt = sent) != null)
        // The same words sent at another time are another payment.
        assertTrue(repo.ingest(received.copy(timestamp = sent + 5 * hour), settleSplits = false, sentAt = sent + 5 * hour) != null)
    }

    private val day = java.time.LocalDate.of(2026, 11, 2)
    private fun line(narration: String, paise: Long, type: TxnType = TxnType.DEBIT) =
        com.shubham.spendtracker.statement.StatementLine(day, narration, null, paise, type, null)
    private fun statement(vararg lines: com.shubham.spendtracker.statement.StatementLine) =
        com.shubham.spendtracker.statement.BankStatement("Bank of Baroda", "1319", null, lines.toList())

    @Test fun aPickedSelfTransferWithAReferenceSurvivesAStatementCleanup() = runBlocking {
        val own = repo.ingest(parsed(row(paise = 49_000, type = TxnType.CREDIT, merchant = "Asha Rao", ref = "650000000601")))!!
        repo.setCategory(own, Categorizer.SELF)
        repo.importStatement(statement(line("PRCR/CAFE LEOPOLD/MUMBAI", 100_000)))
        assertEquals(1, repo.importStatement(statement(line("PRCR/CAFE LEOPOLD/MUMBAI", 100_500))).stale.size)
        repo.repairStatementSelfTransfers()
        assertEquals(Categorizer.SELF, repo.allOnce().first { it.id == own.id }.category)
    }

    @Test fun aCreditPairedWithARemovedMisreadRowGoesBackToIncome() = runBlocking {
        val ts = day.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val dao = db.transactions()
        val credit = dao.insert(row(paise = 49_000, type = TxnType.CREDIT, merchant = "Asha Rao", ref = "650000000602", ts = ts, category = Categorizer.SELF))
        dao.insert(row(paise = 49_000, merchant = "Asha Rao", ref = "650000000602", ts = ts, category = Categorizer.SELF, source = TxnSource.STATEMENT, app = "Statement: Bank of Baroda"))
        repo.importStatement(statement(line("PRCR/CAFE LEOPOLD/MUMBAI", 100_000)))
        assertEquals(Categorizer.INCOME, repo.allOnce().first { it.id == credit }.category)
    }

    @Test fun aSplitStatementRowTakesItsLinesNewReading() = runBlocking {
        repo.importStatement(statement(line("PRCR/CAFE LEOPOLD/MUMBAI", 100_000)))
        val old = repo.allOnce().single()
        repo.split(old, listOf("Asha"))
        val plan = repo.importStatement(statement(line("PRCR/CAFE LEOPOLD/MUMBAI", 100_500)))
        assertEquals(0 to 1, plan.add.size to plan.alreadyHere)
        val now = repo.allOnce().single()
        assertEquals(old.id to 100_500L, now.id to now.amountPaise)
        assertEquals(old.id, db.transactions().allSplits().single().txnId)
    }

    @Test fun aSplitRowWithTwoPossibleLinesOrTooSmallAnAmountIsLeftAlone() = runBlocking {
        repo.importStatement(statement(line("PRCR/CAFE LEOPOLD/MUMBAI", 100_000)))
        repo.split(repo.allOnce().single(), listOf("Asha"))
        repo.importStatement(statement(line("PRCR/CAFE LEOPOLD/MUMBAI", 1_000)))
        assertEquals(setOf(100_000L, 1_000L), repo.allOnce().map { it.amountPaise }.toSet())
        repo.importStatement(statement(line("PRCR/CAFE LEOPOLD/MUMBAI", 200_000), line("PRCR/CAFE LEOPOLD/MUMBAI", 300_000)))
        assertEquals(setOf(100_000L, 200_000L, 300_000L), repo.allOnce().map { it.amountPaise }.toSet())
    }

    @Test fun ofInsideANameDoesntEndIt() {
        val app = { t: String -> NotificationParser.parseText("Google Pay", t, 1_000L)!!.merchant }
        assertEquals("House of Candy", app("Paid ₹250 to House of Candy"))
        assertEquals("House of Candy", app("Paid ₹250 to House of Candy using HDFC Bank"))
        assertEquals("Asha Rao", app("Payment to Asha Rao of ₹250 is successful"))
        val sms = { t: String -> com.shubham.spendtracker.parser.SmsParser.parse("JD-HDFCBK-S", t, 1_000L)!!.merchant }
        assertEquals("ASHA RAO", sms("Rs.500 sent from A/c XX1234 to ASHA RAO of HDFC Bank on 02-11-26"))
        for (amount in listOf("Rs.500", "Rs500", "INR500", "INR 500", "₹500", "amount Rs 500")) {
            assertEquals(amount, "ASHA RAO", sms("A/c XX1234 debited, sent to ASHA RAO of $amount on 02-11-26"))
        }
    }

    @Test fun aNameCutAtOfInABackupIsNotARename() = runBlocking {
        val old = row(merchant = "House", source = TxnSource.NOTIFICATION, app = "Google Pay", raw = "Paid ₹500 to House of Candy")
        repo.importBackup(listOf(CsvBackup.Row(old)))
        assertEquals(emptyList<MerchantAlias>(), db.transactions().merchantAliases())
    }

    @Test fun aDebitCreditedToABeneficiaryIsAPayment() {
        val parser = com.shubham.spendtracker.parser.SmsParser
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

    // ---- 1.19.0: removed payments, paybacks, whole backups

    private fun freshRepo(block: suspend (TransactionRepository, AppDatabase) -> Unit) = runBlocking {
        val other = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java).allowMainThreadQueries().build()
        try { block(TransactionRepository(other.transactions()), other) } finally { other.close() }
    }

    @Test fun aRemovedPaymentStaysRemovedAfterAReScan() = runBlocking {
        val sms = parsed(row(raw = "Rs.500 debited from A/c XX1319"))
        repo.delete(repo.ingest(sms)!!)
        assertEquals(null, repo.ingest(sms, settleSplits = false))
        assertEquals(null, repo.ingest(sms.copy(timestamp = sms.timestamp + hour), settleSplits = false, sentAt = sms.timestamp))
        assertEquals(0, repo.allOnce().size)
        // The bank uses the same words for next week's payment.
        assertTrue(repo.ingest(sms.copy(timestamp = sms.timestamp + 7 * 24 * hour)) != null)
    }

    @Test fun undoingARemovalForgetsIt() = runBlocking {
        val sms = parsed(row(ref = "650000000701"))
        val saved = repo.ingest(sms)!!
        repo.restore(saved, repo.delete(saved))
        repo.clearSmsImports(0, repo.allOnce().map { TransactionRepository.messageKey(it.rawText) }.toSet())
        assertTrue(repo.ingest(sms, settleSplits = false) != null)
    }

    @Test fun removingADuplicateDoesntLoseThePayment() = runBlocking {
        val sms = row(ref = "650000000702")
        db.transactions().insert(sms)
        val copy = db.transactions().insert(sms.copy(source = TxnSource.STATEMENT, sourceApp = "Statement: Bank of Baroda", rawText = "line"))
        repo.delete(repo.allOnce().first { it.id == copy })
        repo.clearSmsImports(0, repo.allOnce().map { TransactionRepository.messageKey(it.rawText) }.toSet())
        assertTrue(repo.ingest(parsed(sms), settleSplits = false) != null)
        // The same message stored twice, hours apart.
        val text = row(paise = 7_000, raw = "Rs.70 debited from A/c XX1319")
        db.transactions().insert(text)
        val late = db.transactions().insert(text.copy(timestamp = text.timestamp + 2 * hour))
        repo.delete(repo.allOnce().first { it.id == late })
        repo.clearSmsImports(0, repo.allOnce().map { TransactionRepository.messageKey(it.rawText) }.toSet())
        assertTrue(repo.ingest(parsed(text.copy(timestamp = text.timestamp + 2 * hour)), settleSplits = false, sentAt = text.timestamp) != null)
    }

    @Test fun aRemovedStatementLineIsntImportedAgain() = runBlocking {
        val s = statement(line("PRCR/CAFE LEOPOLD/MUMBAI", 100_000), line("PRCR/TEA/PUNE", 2_000))
        repo.importStatement(s)
        repo.delete(repo.allOnce().first { it.amountPaise == 2_000L })
        val plan = repo.importStatement(s)
        assertEquals(0 to 2, plan.add.size to plan.alreadyHere)
        assertEquals(1, repo.allOnce().size)
    }

    @Test fun restoringABackupBringsBackARemovedPayment() = runBlocking {
        val r = row(ref = "650000000703")
        repo.delete(repo.ingest(parsed(r))!!)
        assertEquals(1, repo.importBackup(listOf(CsvBackup.Row(r))))
        assertEquals(0, db.transactions().allRemoved().size)
    }

    @Test fun aSharePaidBackIsNeitherSpendingNorIncome() = runBlocking {
        val bill = repo.ingest(parsed(row(paise = 100_000, merchant = "Cafe Leopold", ref = "1")))!!
        repo.split(bill, listOf("Asha", "Ravi"))
        repo.ingest(parsed(row(paise = 33_333, type = TxnType.CREDIT, merchant = "ASHA RAO", ts = 2_000_000L, ref = "2")))
        repo.ingest(parsed(row(paise = 50_000, type = TxnType.CREDIT, merchant = "ACME SALARY", ts = 3_000_000L, ref = "3")))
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
        val bill = row(paise = 20_000, ts = 100 * hour, id = 1)
        val back = row(paise = 10_000, type = TxnType.CREDIT, merchant = "ASHA RAO", ts = 101 * hour, id = 2)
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
        val bill = row(paise = 20_000, ts = 100 * hour, id = 1)
        fun share(person: String) = listOf(Split(txnId = 1, person = person, sharePaise = 10_000, settledAt = 101 * hour))
        for (payer in listOf("Flatmate", "9876543210@ybl", null)) {
            val back = row(paise = 10_000, type = TxnType.CREDIT, merchant = payer, ts = 101 * hour, id = 2)
            assertEquals(setOf(2L), Paybacks.credits(listOf(bill, back), share("Asha")))
        }
        // Seconds apart, the name has to agree; at the same time, the matching name wins.
        val stranger = row(paise = 10_000, type = TxnType.CREDIT, merchant = "RAVI JAIN", ts = 101 * hour + 5_000, id = 3)
        assertEquals(emptySet<Long>(), Paybacks.credits(listOf(bill, stranger), share("Asha")))
        val both = listOf(stranger.copy(timestamp = 101 * hour), stranger.copy(id = 4, merchant = "ASHA RAO", timestamp = 101 * hour))
        assertEquals(setOf(4L), Paybacks.credits(both + bill, share("Asha")))
    }

    @Test fun aRemovalSavedFromANotificationAlsoDropsItsSms() = runBlocking {
        val sms = parsed(row(merchant = "tea@okaxis", ts = 1_005_000L, raw = "Rs.500 sent from A/c XX1319 to tea@okaxis"))
        repo.ingest(parsed(row(merchant = "Tea Stall", source = TxnSource.NOTIFICATION, app = "Google Pay", last4 = null, raw = "Paid ₹500 to Tea Stall")))
        repo.ingest(sms)
        repo.delete(repo.allOnce().single())
        val backup = CsvBackup.readAll(repo.backupCsv().first)
        freshRepo { there, _ ->
            there.ingest(sms)
            there.importBackup(backup.rows, backup.extras)
            assertEquals(0, there.allOnce().size)
        }
    }

    @Test fun aBackupCarriesNamesCategoriesAndRemovals() = runBlocking {
        val shop = repo.ingest(parsed(row(merchant = "SHRI GANESH TRAVELS", ref = "11")))!!
        repo.setCategory(shop, "Travel")
        repo.renamePayee(repo.allOnce().single(), "Ganesh, \"Travels\"")
        val id = repo.ingest(parsed(row(paise = 900, merchant = "tea.stall@okaxis", ts = 5 * hour, ref = "12")))!!
        repo.renamePayee(id, "Tea Stall")
        val gone = parsed(row(paise = 70_000, merchant = "Not Real", ts = 9 * hour, raw = "Rs.700 debited,\nA/c XX1319"))
        repo.delete(repo.ingest(gone)!!)
        val backup = CsvBackup.readAll(repo.backupCsv(listOf(CsvBackup.Extra("setting", "daily_limit", "50000"))).first)
        assertEquals(2, backup.rows.size)
        assertEquals("50000", backup.extras.first { it.key == "daily_limit" }.value)

        freshRepo { there, d ->
            // The new phone has already read the inbox: the removed payment is back, and there's a newer one.
            there.ingest(gone)
            there.ingest(parsed(row(merchant = "SHRI GANESH TRAVELS", ts = 40 * hour, ref = "13")))
            there.importBackup(backup.rows, backup.extras)
            val rows = there.allOnce()
            assertEquals(3, rows.size)
            assertEquals(emptyList<Transaction>(), rows.filter { it.amountPaise == 70_000L })
            assertEquals(null, there.ingest(gone, settleSplits = false))
            val newer = rows.first { it.upiRef == "13" }
            assertEquals("Ganesh, \"Travels\"" to "Travel", newer.merchant to newer.category)
            assertEquals("Tea Stall", there.ingest(parsed(row(paise = 901, merchant = "tea.stall@okaxis", ts = 60 * hour, ref = "14")))!!.merchant)
            // Restoring again changes nothing.
            assertEquals(0, there.importBackup(backup.rows, backup.extras))
            assertEquals(1, d.transactions().allRemoved().size)
        }
    }

    @Test fun aBackupThatListsTheChoicesIsntGuessedFrom() = runBlocking {
        val r = CsvBackup.Row(row(merchant = "Corner Shop", category = "Health", raw = "Rs.500 debited from A/c XX1319 to CORNER on 02-11-26"))
        repo.importBackup(listOf(r), listOf(CsvBackup.Extra("category", "teastall", "Food")))
        assertEquals(listOf("teastall"), db.transactions().merchantCategories().map { it.merchantKey })
        assertEquals(emptyList<MerchantAlias>(), db.transactions().merchantAliases())
        // An older backup lists none, so they're worked out from its payments.
        freshRepo { there, d ->
            there.importBackup(listOf(r))
            assertEquals("Health", d.transactions().merchantCategory("cornershop"))
            assertEquals("Corner Shop", d.transactions().merchantAlias("corner"))
        }
    }

    @Test fun aRestoreFillsInWhatAReadSmsLacks() = runBlocking {
        val sms = row(merchant = null, last4 = null, raw = "Rs.500 debited")
        repo.ingest(parsed(sms))
        val full = sms.copy(merchant = "Swiggy", accountLast4 = "1319", upiRef = "650000000801", category = "Food", sourceApp = "JD-BOBSMS-S + Google Pay")
        repo.importBackup(listOf(CsvBackup.Row(full)))
        assertEquals(full, repo.allOnce().single().copy(id = 0))
        // What's known here stays.
        repo.importBackup(listOf(CsvBackup.Row(full.copy(merchant = "Zomato", category = "Shopping", sourceApp = "JD-BOBSMS-S"))))
        assertEquals("Swiggy" to "JD-BOBSMS-S + Google Pay", repo.allOnce().single().let { it.merchant to it.sourceApp })
    }

    @Test fun aBackupNeverReplacesNamesAndCategoriesPickedHere() = runBlocking {
        repo.setCategory(repo.ingest(parsed(row(merchant = "Corner Shop")))!!, "Food")
        repo.importBackup(emptyList(), listOf(CsvBackup.Extra("category", "cornershop", "Health"), CsvBackup.Extra("from the future", "x", "y")))
        assertEquals("Food", db.transactions().merchantCategory("cornershop"))
        assertEquals("Food", repo.allOnce().single().category)
    }

    @Test fun settingsComeBackOnlyWhereThePhoneHasTheDefault() {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>()
        DailyLimit.setLimit(c, 50_000); Budgets.set(c, "Food", 300_000); Budgets.set(c, "Fuel", 100_000)
        AppSettings.update(c) { it.copy(theme = AppSettings.ThemeMode.DARK, upiId = "asha@okaxis", appLock = true) }
        DismissedGaps.dismiss(c, "gap")
        val saved = CsvBackup.readAll(CsvBackup.write(emptyList(), extras = SettingsBackup.read(c))).extras
        // A new phone where only the Food budget and the theme were picked.
        DailyLimit.setLimit(c, 0); Budgets.set(c, "Food", 200_000); Budgets.set(c, "Fuel", 0)
        AppSettings.update(c) { AppSettings.Values(theme = AppSettings.ThemeMode.LIGHT) }
        assertEquals(3, SettingsBackup.restore(c, saved))
        assertEquals(50_000L, DailyLimit.limit(c).value)
        assertEquals(mapOf("Food" to 200_000L, "Fuel" to 100_000L), Budgets.current(c))
        val now = AppSettings.current(c)
        assertEquals(listOf(AppSettings.ThemeMode.LIGHT, "asha@okaxis", false), listOf(now.theme, now.upiId, now.appLock))
        assertEquals(0, SettingsBackup.restore(c, saved))
        DailyLimit.setLimit(c, 0); Budgets.set(c, "Food", 0); Budgets.set(c, "Fuel", 0); AppSettings.update(c) { AppSettings.Values() }
    }

    private val cardSms = "Spent Rs.2399 From HDFC Bank Card x5555 At CLOUDTOOL* PRO PLAN On 2026-10-06:21:35:33 Bal Rs.878.01"
    private val posLine = "HDFC Bank statement, 2026-10-06: POS 652100XXXXXX5555 627900000001 06OCT26 21:35:33 SAN FRANCISC CLOUDTOOL* PRO PLAN"
    private fun at(day: Int, hour: Int) = java.time.LocalDate.of(2026, 10, day).atTime(hour, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun cardRow(raw: String = cardSms, card: String = "5555", merchant: String = "CLOUDTOOL* PRO PLAN", app: String = "AD-HDFCBK-S") =
        row(239_900, merchant = merchant, ts = at(6, 21), app = app, raw = raw, last4 = card)
    private fun posRow(raw: String = posLine, app: String = "Statement: HDFC Bank", merchant: String = "CLOUDTOOL* PRO PLAN") =
        row(239_900, merchant = merchant, ts = at(6, 17), source = TxnSource.STATEMENT, app = app, raw = raw, last4 = "1234")

    @Test fun aCardPaymentAndItsStatementLineAreOne() = runBlocking {
        db.transactions().insert(cardRow())
        db.transactions().insert(posRow())
        assertEquals(1, repo.removeStatementCopies())
        assertEquals(TxnSource.SMS, repo.allOnce().single().source)
    }

    @Test fun aStatementLineWithoutACardNumberNeedsTheSameShop() = runBlocking {
        val sms = "auto pay facility has been successfully activated on your Debit Card XX6666. An initial amount of Rs. 2399.00 has been debited from your account. Cloudtool can initiate"
        db.transactions().insert(cardRow(sms, "6666", "Cloudtool", "JD-BOBSMS-S"))
        db.transactions().insert(posRow("Bank of Baroda statement, 2026-10-06: PRCR/CLOUDTOOL* PRO PLAN/+140000000", "Statement: Bank of Baroda"))
        db.transactions().insert(posRow("Bank of Baroda statement, 2026-10-06: PRCR/BOOK CORNER/PUNE", "Statement: Bank of Baroda", "BOOK CORNER"))
        assertEquals(1, repo.removeStatementCopies())
        assertEquals(setOf("Cloudtool", "BOOK CORNER"), repo.allOnce().map { it.merchant }.toSet())
    }

    @Test fun anotherCardsOrASecondEqualPaymentStays() = runBlocking {
        db.transactions().insert(cardRow(card = "7777", raw = cardSms.replace("x5555", "x7777")))
        db.transactions().insert(posRow())
        assertEquals(0, repo.removeStatementCopies())
        db.transactions().insert(cardRow())
        db.transactions().insert(posRow(posLine.replace("627900000001", "627900000002")))
        assertEquals(1, repo.removeStatementCopies())
        assertEquals(3, repo.allOnce().size)
    }

    @Test fun importingAStatementDoesntAddACardPaymentAgain() = runBlocking {
        db.transactions().insert(cardRow())
        val line = com.shubham.spendtracker.statement.StatementLine(java.time.LocalDate.of(2026, 10, 6), posLine.substringAfter(": "), null, 239_900, TxnType.DEBIT, null)
        val plan = repo.importStatement(com.shubham.spendtracker.statement.BankStatement("HDFC Bank", "1234", null, listOf(line)))
        assertEquals(0 to 1, plan.add.size to plan.alreadyHere)
    }

    @Test fun oldSmsAreReadAgainWithoutTouchingTheUsersOwnDetails() = runBlocking {
        val notice = "Auto Pay HDFC Bank NACH Mandate : Rs. 500.00 UMRN:HDFC7000000000001234 To:NORTHSTAR FINANCE LTD Freq MNTH received today for processing."
        val imps = "Received! INR 500.00 in HDFC Bank A/c xx1234 On 08-12-26 For IMPS -ACME STUDIO- 650000000902 Avl bal INR 25,785.09"
        val credit = { ts: Long, raw: String, name: String?, note: String? -> row(type = TxnType.CREDIT, merchant = name, ts = ts, app = "JM-HDFCBK-S", raw = raw, note = note, category = Categorizer.INCOME) }
        db.transactions().insert(credit(1_000L, notice, null, null))
        db.transactions().insert(credit(2_000L, notice, null, "keep"))
        db.transactions().insert(credit(3_000L, imps, null, null))
        db.transactions().insert(credit(4_000L, imps.replace("902", "903"), "My client", null))
        db.transactions().insert(row(merchant = "paytm.d90000001@pty", ts = 5_000L, category = Categorizer.TRANSFERS))
        assertEquals(0, repo.rereadStoredSms { false }.removed)
        repo.rereadStoredSms { true }
        val now = repo.allOnce().sortedBy { it.timestamp }
        assertEquals(listOf(null, "ACME STUDIO", "My client", "paytm.d90000001@pty"), now.map { it.merchant })
        assertEquals("650000000902", now[1].upiRef)
        assertEquals(Categorizer.OTHER, now[3].category)
    }

    @Test fun aReScanKeepsPaymentsTheInboxNoLongerHolds() = runBlocking {
        db.transactions().insert(row(ts = 1_000L, raw = "still\nthere"))
        db.transactions().insert(row(ts = 900_000_000L, raw = "deleted from the inbox"))
        repo.clearSmsImports(0, setOf("still there"))
        assertEquals("deleted from the inbox", repo.allOnce().single().rawText)
    }

    @Test fun aLateSmsWithTheSameReferenceIsNotRestoredTwice() = runBlocking {
        val sent = row(ref = "650000000910")
        repo.ingest(parsed(sent.copy(timestamp = sent.timestamp + 40 * 60_000)), settleSplits = false, sentAt = sent.timestamp)
        assertEquals(0, repo.importBackup(listOf(CsvBackup.Row(sent))))
        assertEquals(1, repo.allOnce().size)
    }

    @Test fun twoFriendsPayingTheSameAmountAreBothKept() = runBlocking {
        fun sms(ref: String, ts: Long) = parsed(row(25_000, TxnType.CREDIT, null, ts, ref = ref, last4 = null, raw = "Dear BOB UPI User: Your account is credited with INR 250.00 by UPI Ref No $ref"))
        fun app(name: String, ts: Long) = NotificationParser.parseText("Google Pay", "$name paid you ₹250.00", ts)!!
        repo.ingest(sms("650000000911", 1_000_000)); repo.ingest(app("Rahul Desai", 1_002_000))
        repo.ingest(app("Rahul Desai", 1_003_000)) // shown again
        repo.ingest(sms("650000000912", 1_060_000)); repo.ingest(app("Neha Joshi", 1_062_000))
        assertEquals(listOf("Rahul Desai", "Neha Joshi"), repo.allOnce().sortedBy { it.timestamp }.map { it.merchant })
    }

    @Test fun readingAnSmsAgainNeverMovesItToAnotherPayment() = runBlocking {
        val sms = parsed(row(25_000, TxnType.CREDIT, null, 1_002_000, last4 = "1234", raw = "Rs.250 credited to A/c XX1234"))
        fun app(name: String, ts: Long) = NotificationParser.parseText("Google Pay", "$name paid you ₹250.00", ts)!!
        repo.ingest(app("Rahul Desai", 1_000_000)); repo.ingest(sms)
        db.transactions().insert(row(25_000, TxnType.CREDIT, "Neha Joshi", 1_060_000, last4 = null, raw = "Neha Joshi paid you ₹250.00").copy(source = TxnSource.NOTIFICATION, sourceApp = "Google Pay"))
        val before = repo.allOnce()
        repo.ingest(sms, settleSplits = false)
        assertEquals(before, repo.allOnce())
    }
}
