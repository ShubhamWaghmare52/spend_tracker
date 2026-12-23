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
}
