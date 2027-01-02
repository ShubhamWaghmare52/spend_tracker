package com.shubham.spendtracker.data

import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.Deduper
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import com.shubham.spendtracker.statement.BankStatement
import com.shubham.spendtracker.statement.StatementImport
import com.shubham.spendtracker.statement.StatementLine
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** Importing statements over what is already recorded, and cleaning up what older imports got wrong. */
class StatementRepositoryTest : RepositoryTest() {
    private val day = LocalDate.of(2026, 11, 2)

    private fun line(narration: String, paise: Long, type: TxnType = TxnType.DEBIT) =
        StatementLine(day, narration, null, paise, type, null)

    private fun statement(vararg lines: StatementLine) =
        BankStatement("Bank of Baroda", "1319", null, lines.toList())

    private fun storedRow(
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
        dao.insert(storedRow(100, TxnType.DEBIT, "rushikeshkumbhar.r1@okaxis", null, TxnSource.SMS, "JD-BOBSMS-S", ts))
        dao.insert(storedRow(100, TxnType.DEBIT, "rushikeshkumbhar.r1@ybl", null, TxnSource.SMS, "JD-BOBSMS-S", ts + 1))
        dao.insert(storedRow(100, TxnType.DEBIT, "rushikeshkumbhar.r1", "1319", TxnSource.STATEMENT, "Statement: Bank of Baroda", ts + 2))
        repo.resolveTruncatedPayees()
        assertEquals("rushikeshkumbhar.r1", repo.allOnce().single { it.timestamp == ts + 2 }.merchant)
    }

    @Test fun sameBankTransferPairsWhenUserHasTwoAccountsThere() = runBlocking {
        val dao = db.transactions()
        // Two Bank of Baroda accounts are known (1319 and 7788).
        dao.insert(storedRow(1000, TxnType.DEBIT, "Shop", "7788", TxnSource.SMS, "JD-BOBSMS-S", 1_000L))
        // Statement of ••1319 sends 5,000 out; the other account's SMS (no digits in it) receives it.
        val out = storedRow(500000, TxnType.DEBIT, "me-3@ok", "1319", TxnSource.STATEMENT, "Statement: Bank of Baroda", 2_000L, "640000000001")
        val inn = storedRow(500000, TxnType.CREDIT, "me", null, TxnSource.SMS, "JD-BOBSMS-S", 2_500L, "640000000001", Categorizer.INCOME)
        dao.insert(out)
        repo.ingest(parsed(500000, TxnType.CREDIT, "me", last4 = null, upiRef = "640000000001", ts = 2_500L, sourceApp = "JD-BOBSMS-S"))
        val pair = repo.allOnce().filter { it.upiRef == "640000000001" }
        assertEquals(2, pair.size)
        assertEquals(listOf(Categorizer.SELF, Categorizer.SELF), pair.map { it.category })
        // With a single account at the bank, the same rows are one account seen twice: no self transfer.
        val single = Deduper.AccountBook(listOf("Bank of Baroda" to "1319"))
        assertEquals(emptyList<Transaction>(), Deduper.selfTransferPair(listOf(out, inn), single))
    }

    @Test fun reimportClearsMisreadStatementRowsForItsAccountAndDatesOnly() = runBlocking {
        val dao = db.transactions()
        val day = LocalDate.of(2026, 11, 28)
        val line = StatementLine(day, "UPI/633294667431/11:03:31/UPI/neshasonuly@oksbi/U", null, 1000, TxnType.DEBIT, 118956)
        val statement = BankStatement(bank = "Bank of Baroda", last4 = "1319", holder = null, lines = listOf(line))
        val text = StatementImport.rawText(statement, line)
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
        assertEquals(emptyList<Transaction>(), Deduper.selfTransferPair(listOf(novSms, brokenStmtCredit)))
    }

    @Test fun repairBacksUpRemovedRowsAndKeepsSecondEqualPayment() = runBlocking {
        val dao = db.transactions()
        val day = LocalDate.of(2026, 11, 2).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        // The named statement has one 20-rupee tea; an older unknown-bank import has two of them that day.
        dao.insert(storedRow(2000, TxnType.DEBIT, "Tea", "1319", TxnSource.STATEMENT, "Statement: Bank of Baroda", day))
        dao.insert(storedRow(2000, TxnType.DEBIT, "Tea", "1319", TxnSource.STATEMENT, "Statement: Bank", day + 1_000))
        dao.insert(storedRow(2000, TxnType.DEBIT, "Tea", "1319", TxnSource.STATEMENT, "Statement: Bank", day + 2_000))
        var backedUp: List<Transaction> = emptyList()
        repo.repairStatementSelfTransfers { backedUp = it; true }
        assertEquals(1, backedUp.size)
        assertEquals(2, repo.allOnce().size)
    }

    @Test fun statementCopyOfSmsPaymentIsRemovedAndBackedUp() = runBlocking {
        val dao = db.transactions()
        val sms = storedRow(11067, TxnType.CREDIT, null, "1319", TxnSource.SMS, "VM-BOBSMS-S", 5_000L, "657568605135", Categorizer.INCOME)
        val copy = storedRow(11067, TxnType.CREDIT, "vajreshbhiku@okicic", "1319", TxnSource.STATEMENT, "Statement: Bank of Baroda", 2_000L, "657568605135", Categorizer.INCOME)
        // Same ref, other direction: the other half of a self transfer, which stays.
        val otherHalf = storedRow(11067, TxnType.DEBIT, "me", "4842", TxnSource.STATEMENT, "Statement: HDFC Bank", 2_500L, "657568605135", Categorizer.SELF)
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

    @Test fun aPickedSelfTransferWithAReferenceSurvivesAStatementCleanup() = runBlocking {
        val own = repo.ingest(parsed(bobTxn(paise = 49_000, type = TxnType.CREDIT, merchant = "Asha Rao", ref = "650000000601")))!!
        repo.setCategory(own, Categorizer.SELF)
        repo.importStatement(statement(line("PRCR/CAFE LEOPOLD/MUMBAI", 100_000)))
        assertEquals(1, repo.importStatement(statement(line("PRCR/CAFE LEOPOLD/MUMBAI", 100_500))).stale.size)
        repo.repairStatementSelfTransfers()
        assertEquals(Categorizer.SELF, repo.allOnce().first { it.id == own.id }.category)
    }

    @Test fun aCreditPairedWithARemovedMisreadRowGoesBackToIncome() = runBlocking {
        val ts = day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val dao = db.transactions()
        val credit = dao.insert(bobTxn(paise = 49_000, type = TxnType.CREDIT, merchant = "Asha Rao", ref = "650000000602", ts = ts, category = Categorizer.SELF))
        dao.insert(bobTxn(paise = 49_000, merchant = "Asha Rao", ref = "650000000602", ts = ts, category = Categorizer.SELF, source = TxnSource.STATEMENT, app = "Statement: Bank of Baroda"))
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

    @Test fun aRemovedStatementLineIsntImportedAgain() = runBlocking {
        val s = statement(line("PRCR/CAFE LEOPOLD/MUMBAI", 100_000), line("PRCR/TEA/PUNE", 2_000))
        repo.importStatement(s)
        repo.delete(repo.allOnce().first { it.amountPaise == 2_000L })
        val plan = repo.importStatement(s)
        assertEquals(0 to 2, plan.add.size to plan.alreadyHere)
        assertEquals(1, repo.allOnce().size)
    }

    @Test fun nothingIsRemovedWhenItsSafetyCopyFails() = runBlocking {
        db.transactions().insert(bobTxn(ref = "650000000111"))
        db.transactions().insert(bobTxn(ref = "650000000111", source = TxnSource.STATEMENT, app = "Statement: Bank of Baroda"))
        assertEquals(0, repo.removeStatementCopies { false })
        assertEquals(2, repo.allOnce().size)
    }

    private val cardSms = "Spent Rs.2399 From HDFC Bank Card x5555 At CLOUDTOOL* PRO PLAN On 2026-10-06:21:35:33 Bal Rs.878.01"

    private val posLine = "HDFC Bank statement, 2026-10-06: POS 652100XXXXXX5555 627900000001 06OCT26 21:35:33 SAN FRANCISC CLOUDTOOL* PRO PLAN"

    private fun at(day: Int, hour: Int) = LocalDate.of(2026, 10, day).atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun cardRow(raw: String = cardSms, card: String = "5555", merchant: String = "CLOUDTOOL* PRO PLAN", app: String = "AD-HDFCBK-S") =
        bobTxn(239_900, merchant = merchant, ts = at(6, 21), app = app, raw = raw, last4 = card)

    private fun posRow(raw: String = posLine, app: String = "Statement: HDFC Bank", merchant: String = "CLOUDTOOL* PRO PLAN") =
        bobTxn(239_900, merchant = merchant, ts = at(6, 17), source = TxnSource.STATEMENT, app = app, raw = raw, last4 = "1234")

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
        val line = StatementLine(LocalDate.of(2026, 10, 6), posLine.substringAfter(": "), null, 239_900, TxnType.DEBIT, null)
        val plan = repo.importStatement(BankStatement("HDFC Bank", "1234", null, listOf(line)))
        assertEquals(0 to 1, plan.add.size to plan.alreadyHere)
    }
}
