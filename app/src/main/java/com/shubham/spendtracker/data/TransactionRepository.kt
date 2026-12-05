package com.shubham.spendtracker.data

import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.Deduper
import com.shubham.spendtracker.parser.NotificationParser
import com.shubham.spendtracker.parser.ParsedTxn
import com.shubham.spendtracker.parser.ParsedUpcoming
import com.shubham.spendtracker.parser.SmsParser
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import com.shubham.spendtracker.statement.BankStatement
import com.shubham.spendtracker.statement.StatementImport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class TransactionRepository(private val dao: TransactionDao) {
    // SMS receiver, notification listener and backfill can all fire at once.
    private val ingestLock = Mutex()

    val transactions: Flow<List<Transaction>> = dao.observeAll()
    val splits: Flow<List<Split>> = dao.observeSplits()
    val upcoming: Flow<List<UpcomingDebit>> = dao.observeUpcoming()

    /**
     * Stores a bank's notice of a coming debit, unless the same notice is already stored. Returns whether
     * it was new. Notices for debits due more than [UPCOMING_KEEP_MS] ago are dropped.
     */
    suspend fun saveUpcoming(p: ParsedUpcoming): Boolean = ingestLock.withLock {
        val keepFrom = System.currentTimeMillis() - UPCOMING_KEEP_MS
        dao.deleteUpcomingBefore(keepFrom)
        if (p.dueAt < keepFrom) return@withLock false
        if (dao.sameUpcoming(p.amountPaise, p.dueAt, p.sourceApp).isNotEmpty()) return@withLock false
        dao.insertUpcoming(
            UpcomingDebit(
                amountPaise = p.amountPaise, payee = p.payee, dueAt = p.dueAt, accountLast4 = p.accountLast4,
                sourceApp = p.sourceApp, noticeAt = p.noticeAt, rawText = p.rawText,
            ),
        )
        true
    }

    /**
     * Stores a parsed payment. Returns the new row, or null when it was merged into an existing one.
     * Re-reading old messages passes [settleSplits] false: only a payment arriving now pays a friend's
     * share back, so a re-scan can't settle a share again after the user marked it unpaid.
     */
    suspend fun ingest(parsed: ParsedTxn, settleSplits: Boolean = true): Transaction? = ingestLock.withLock {
        val window = Deduper.windowFor(parsed)
        val candidates = dao.candidates(
            from = parsed.timestamp - window,
            to = parsed.timestamp + window,
            upiRef = parsed.upiRef,
        )
        val dup = Deduper.findDuplicate(parsed, candidates)
        val inserted = if (dup != null) {
            val merged = Deduper.merge(dup, parsed)
            if (merged != dup) dao.update(merged)
            Deduper.learnedName(dup, parsed)?.let { (vpa, name) -> learnPayee(vpa, name) }
            null
        } else {
            insertNew(parsed)
        }
        linkSelfTransfer(parsed.upiRef)
        if (settleSplits && inserted?.type == TxnType.CREDIT) settleFromCredit(inserted)
        inserted
    }

    /** A friend paying back by UPI settles their outstanding share(s) of payments made before it. */
    private suspend fun settleFromCredit(credit: Transaction) {
        SplitMatcher.settledBy(credit, dao.outstandingSplits(until = credit.timestamp))
            .forEach { dao.updateSplit(it.copy(settledAt = credit.timestamp)) }
    }

    suspend fun saveNote(txn: Transaction, note: String?, tags: String?) =
        dao.updateNote(txn.id, note?.trim()?.ifEmpty { null }, Tags.join(Tags.parse(tags)))

    /** Splits [txn] equally between the user and [people]; any rounding remainder stays with the user. */
    suspend fun split(txn: Transaction, people: List<String>) {
        val names = people.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        // Friends who already paid back stay paid back when the split is edited.
        val paidBack = dao.splitsFor(txn.id).filter { it.settledAt != null }.associate { it.person.lowercase() to it.settledAt }
        dao.deleteSplitsFor(txn.id)
        if (names.isEmpty()) return
        val share = txn.amountPaise / (names.size + 1)
        dao.insertSplits(names.map { Split(txnId = txn.id, person = it, sharePaise = share, settledAt = paidBack[it.lowercase()]) })
    }

    suspend fun removeSplits(txn: Transaction) = dao.deleteSplitsFor(txn.id)

    suspend fun setSettled(split: Split, settled: Boolean) =
        dao.updateSplit(split.copy(settledAt = if (settled) System.currentTimeMillis() else null))

    /** Debit in one of the user's accounts + credit in another with the same UPI ref → both are self transfers. */
    private suspend fun linkSelfTransfer(upiRef: String?) {
        if (upiRef == null) return
        val linked = Deduper.selfTransferPair(dao.byUpiRef(upiRef)).filter { it.category != Categorizer.SELF }
        if (linked.isEmpty()) return
        linked.forEach { dao.update(it.copy(category = Categorizer.SELF)) }
        markPaymentsToOwnPayees()
    }

    /**
     * Earlier payments to a payee now known to be the user's own (e.g. their Jio Payments Bank VPA, which
     * sends no credit SMS to pair with) become self transfers too, unless the user picked a category.
     */
    private suspend fun markPaymentsToOwnPayees() {
        val own = ownPayees()
        dao.debitsNotIn(Categorizer.SELF)
            .filter { Categorizer.isOwnPayee(it.merchant, own) }
            .filter { row -> Categorizer.merchantKey(row.merchant)?.let { dao.merchantCategory(it) } == null }
            .forEach { dao.update(it.copy(category = Categorizer.SELF)) }
    }

    private suspend fun ownPayees(): List<String> = Categorizer.ownPayees(dao.inCategory(Categorizer.SELF))

    private suspend fun insertNew(parsed: ParsedTxn, category: String? = null): Transaction {
        // A UPI ID a UPI app has named before shows that name; a category picked under either is kept.
        val known = parsed.merchant?.takeIf { '@' in it }?.let { dao.payeeName(it.trim().lowercase()) }
        val merchant = known ?: parsed.merchant
        val remembered = Categorizer.merchantKey(merchant)?.let { dao.merchantCategory(it) }
            ?: Categorizer.merchantKey(parsed.merchant)?.let { dao.merchantCategory(it) }
        val row =
            Transaction(
                amountPaise = parsed.amountPaise,
                type = parsed.type,
                merchant = merchant,
                accountLast4 = parsed.accountLast4,
                source = parsed.source,
                sourceApp = parsed.sourceApp,
                timestamp = parsed.timestamp,
                upiRef = parsed.upiRef,
                category = remembered ?: category
                    ?: Categorizer.categorize(parsed.type, merchant, parsed.rawText, ownPayees()),
                rawText = parsed.rawText,
            )
        return row.copy(id = dao.insert(row))
    }

    /** Records a payment the user entered. It isn't merged with others: the user knows it's a separate one. */
    suspend fun addManual(p: ManualPayment): Transaction = ingestLock.withLock {
        insertNew(
            ParsedTxn(
                amountPaise = p.amountPaise,
                type = p.type,
                merchant = p.name?.trim()?.ifEmpty { null },
                accountLast4 = p.last4,
                upiRef = null,
                timestamp = p.timestamp,
                source = TxnSource.MANUAL,
                sourceApp = p.bank ?: ManualPayment.SOURCE,
                rawText = ManualPayment.RAW_TEXT,
            ),
        )
    }

    /** Re-categorizes this payment and every past/future payment to the same merchant. */
    suspend fun setCategory(txn: Transaction, category: String) {
        val key = Categorizer.merchantKey(txn.merchant)
        if (txn.merchant != null && key != null) {
            dao.saveMerchantCategory(MerchantCategory(key, category))
            dao.setCategoryForMerchant(txn.merchant, category)
        } else {
            dao.update(txn.copy(category = category))
        }
    }

    /** Removes a payment and its splits; returns the splits so [restore] can put both back. */
    suspend fun delete(txn: Transaction): List<Split> {
        val splits = dao.splitsFor(txn.id)
        dao.deleteSplitsFor(txn.id)
        dao.delete(txn)
        return splits
    }

    /** Undoes [delete]: the payment comes back with its id, so its splits still point at it. */
    suspend fun restore(txn: Transaction, splits: List<Split>) {
        dao.insert(txn)
        if (splits.isNotEmpty()) dao.insertSplits(splits)
    }

    /** Money spent since [from], not counting transfers between the user's own accounts. */
    suspend fun spentSince(from: Long): Long = dao.spentSince(from, Categorizer.SELF)

    /**
     * Drops SMS-derived rows inside the re-import window so an improved parser can re-read them.
     * Older rows (e.g. restored from a backup) are kept, since the inbox scan can't bring them back.
     * So are rows whose category only the row itself remembers; the re-scan merges into those.
     * So are rows merged with a UPI app's notification whose SMS still reads as the same payment: the inbox
     * holds only the SMS, so re-reading would lose the app's payee name, and the re-scan merges into them.
     */
    suspend fun clearSmsImports(since: Long) = ingestLock.withLock {
        dao.deleteAll(dao.smsImportsSince(since).filterNot { hasPickedCategoryOfItsOwn(it) || Deduper.keepsAppDetails(it) })
    }

    /**
     * A category the user picked for a payment with no usable payee name isn't remembered per merchant
     * (see [setCategory]), so a re-import would put the payment back in its automatic category.
     */
    private fun hasPickedCategoryOfItsOwn(row: Transaction) =
        Categorizer.merchantKey(row.merchant) == null &&
            row.category != Categorizer.categorize(row.type, row.merchant, row.rawText)

    /**
     * Re-reads payments recorded from UPI app notifications with the current parser, since the SMS re-scan
     * can't bring them back: ones it now skips (reminders) are removed, and ones it reads differently are
     * recorded again, merging with their bank SMS. Payments with the user's notes, tags or splits stay as they are.
     */
    suspend fun reparseNotifications(): Int {
        var changed = 0
        // Rows already merged with an SMS carry the bank's reading; leave those.
        for (row in dao.all().filter { it.source == TxnSource.NOTIFICATION && " + " !in it.sourceApp }) {
            if (row.note != null || row.tags != null || dao.splitsFor(row.id).isNotEmpty()) continue
            val parsed = NotificationParser.parseText(row.sourceApp, row.rawText, row.timestamp)
            if (parsed != null && parsed.type == row.type && parsed.amountPaise == row.amountPaise && parsed.merchant == row.merchant) continue
            ingestLock.withLock { dao.delete(row) }
            parsed?.let { ingest(it, settleSplits = false) }
            changed++
        }
        return changed
    }

    /**
     * Removes copies of the same payment (see [Deduper.copies]), keeping the user's notes, tags, splits and
     * categories with the copy that stays. Restoring a backup after the inbox re-scan used to create them.
     */
    suspend fun removeCopies(): Int = ingestLock.withLock {
        val withSplits = dao.all().filter { dao.splitsFor(it.id).isNotEmpty() }.map { it.id }.toSet()
        val pairs = Deduper.copies(dao.all()) { it.id in withSplits }
        var count = 0
        for ((kept, removed) in pairs) {
            if (removed.id in withSplits) continue
            // A copy without the user's details may still hold the friendlier merchant or the account.
            val filled = kept.copy(
                merchant = kept.merchant ?: removed.merchant,
                accountLast4 = kept.accountLast4 ?: removed.accountLast4,
                upiRef = kept.upiRef ?: removed.upiRef,
                note = kept.note ?: removed.note,
                tags = kept.tags ?: removed.tags,
            )
            if (filled != kept) dao.update(filled)
            dao.delete(removed)
            count++
        }
        count
    }

    /** Remembers [name] for the UPI ID [vpa] and shows it on past payments still named by the ID. */
    private suspend fun learnPayee(vpa: String, name: String) {
        if (dao.payeeName(vpa) != name) dao.savePayeeName(PayeeName(vpa, name))
        dao.renamePayee(vpa, name)
    }

    /**
     * Learns payee names from payments already merged with a UPI app's notification, which the SMS names
     * by UPI ID, and names every other payment to those IDs. For history recorded before names were learned.
     * Returns how many names are known.
     */
    suspend fun learnPayeeNamesFromHistory(): Int = ingestLock.withLock {
        for (row in dao.all()) {
            if (" + " !in row.sourceApp || row.merchant == null || '@' in row.merchant) continue
            // The merged row keeps the bank's SMS text; read the UPI ID back from it.
            val vpa = row.sourceApp.split(" + ").firstNotNullOfOrNull { sender ->
                SmsParser.parse(sender, row.rawText, row.timestamp)
                    ?.takeIf { it.type == row.type && it.amountPaise == row.amountPaise }?.merchant
            }
            Deduper.payeePair(vpa, row.merchant)?.let { (id, name) -> if (dao.payeeName(id) == null) dao.savePayeeName(PayeeName(id, name)) }
        }
        val names = dao.payeeNames()
        names.forEach { dao.renamePayee(it.vpa, it.name) }
        names.size
    }

    suspend fun allOnce(): List<Transaction> = dao.all()

    /**
     * Adds a bank statement's payments that aren't recorded yet (see [StatementImport]): the ones with no SMS
     * or notification, such as small UPI payments banks no longer send an SMS for. Returns how many were
     * added and how many were already here.
     */
    suspend fun importStatement(statement: BankStatement): StatementImport.Plan = ingestLock.withLock {
        val plan = StatementImport.plan(statement, dao.all())
        for (row in plan.add) {
            insertNew(row.parsed, row.category)
            linkSelfTransfer(row.parsed.upiRef)
        }
        plan
    }

    /** Every payment and every split, for a backup. */
    suspend fun backupCsv(): Pair<String, Int> {
        val rows = dao.all()
        return CsvBackup.write(rows, dao.allSplits()) to rows.size
    }

    suspend fun spentInCategorySince(category: String, from: Long): Long = dao.spentInCategorySince(category, from)

    /**
     * Restores rows from a backup, skipping ones already present: the same payment, even when the inbox
     * re-scan recorded it with the phone's receive time and the backup has the bank's send time.
     * Categories the user picked are remembered for their merchants. Returns how many were added.
     */
    suspend fun importBackup(backup: List<CsvBackup.Row>): Int = ingestLock.withLock {
        var added = 0
        for ((row, splits) in backup) {
            val near = dao.candidates(row.timestamp - Deduper.WINDOW_MS, row.timestamp + Deduper.WINDOW_MS, row.upiRef)
            val existing = near.firstOrNull { it.timestamp == row.timestamp && it.amountPaise == row.amountPaise && it.type == row.type }
                ?: near.firstOrNull { Deduper.sameRecord(it, row) }
            if (existing != null) {
                // Already here: bring back its splits if it has none (backups before 1.8 didn't keep them).
                if (splits.isNotEmpty() && dao.splitsFor(existing.id).isEmpty()) dao.insertSplits(splits.map { it.copy(txnId = existing.id) })
                continue
            }
            val id = dao.insert(row.copy(id = 0))
            if (splits.isNotEmpty()) dao.insertSplits(splits.map { it.copy(txnId = id) })
            added++
            val key = Categorizer.merchantKey(row.merchant) ?: continue
            if (row.category != Categorizer.categorize(row.type, row.merchant, row.rawText)) {
                dao.saveMerchantCategory(MerchantCategory(key, row.category))
            }
        }
        added
    }

    companion object {
        /** How long past its due day a notice is kept (the Overview shows it for a day or two after). */
        const val UPCOMING_KEEP_MS = 30L * 24 * 60 * 60 * 1000
    }
}
