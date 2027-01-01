package com.shubham.spendtracker.data

import com.shubham.spendtracker.insights.Upcoming
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.Deduper
import com.shubham.spendtracker.parser.HandleNames
import com.shubham.spendtracker.parser.NotificationParser
import com.shubham.spendtracker.parser.ParsedTxn
import com.shubham.spendtracker.parser.ParsedUpcoming
import com.shubham.spendtracker.parser.SmsParser
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import com.shubham.spendtracker.parser.TruncatedPayee
import com.shubham.spendtracker.parser.bankName
import com.shubham.spendtracker.statement.BankStatement
import com.shubham.spendtracker.statement.StatementImport
import com.shubham.spendtracker.takeout.GooglePayTakeout
import com.shubham.spendtracker.takeout.TakeoutNames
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
        if (dao.sameUpcoming(p.amountPaise, p.dueAt, p.sourceApp).any { Upcoming.samePayee(it.payee, p.payee) }) return@withLock false
        dao.insertUpcoming(
            UpcomingDebit(
                amountPaise = p.amountPaise, payee = p.payee, dueAt = p.dueAt, accountLast4 = p.accountLast4,
                sourceApp = p.sourceApp, noticeAt = p.noticeAt, rawText = p.rawText,
            ),
        )
        true
    }

    /** Hides a coming debit: every notice of it, not another bank's or another payee's of the same amount and day. */
    suspend fun dismissUpcoming(notice: UpcomingDebit) = ingestLock.withLock {
        fun bank(u: UpcomingDebit) = bankName(u.sourceApp) ?: u.sourceApp
        dao.upcomingOn(notice.amountPaise, notice.dueAt)
            .filter { bank(it) == bank(notice) && Upcoming.samePayee(it.payee, notice.payee) }
            .forEach { dao.deleteUpcoming(it.id) }
    }

    /**
     * Stores a parsed payment. Returns the new row, or null when it was merged into an existing one.
     * Re-reading old messages passes [settleSplits] false: only a payment arriving now pays a friend's
     * share back, so a re-scan can't settle a share again after the user marked it unpaid.
     * [sentAt]: when the bank sent an SMS read from the inbox, if known. The payment may be stored under that
     * time (see [Deduper.sameRecord]), which is far from [ParsedTxn.timestamp] when the SMS arrived late.
     */
    suspend fun ingest(parsed: ParsedTxn, settleSplits: Boolean = true, sentAt: Long? = null): Transaction? = ingestLock.withLock {
        ingestLocked(parsed, settleSplits, sentAt)
    }

    private suspend fun ingestLocked(parsed: ParsedTxn, settleSplits: Boolean, sentAt: Long? = null): Transaction? {
        val window = Deduper.windowFor(parsed)
        val candidates = dao.candidates(
            from = parsed.timestamp - window,
            to = parsed.timestamp + window,
            upiRef = parsed.upiRef,
        )
        val dup = Deduper.findDuplicate(parsed, candidates) ?: sentAt?.let { sent ->
            dao.candidates(sent - Deduper.WINDOW_MS, sent + Deduper.WINDOW_MS, upiRef = null)
                .firstOrNull { it.type == parsed.type && it.amountPaise == parsed.amountPaise && it.rawText == parsed.rawText }
        }
        val inserted = if (dup != null) {
            val merged = Deduper.merge(dup, parsed)
            if (merged != dup) dao.update(merged)
            Deduper.learnedName(dup, parsed)?.let { (vpa, name) -> learnPayee(vpa, name) }
            // Bank of Baroda's credit SMS doesn't name the payer; the UPI app's notification merged into it does.
            if (settleSplits && merged.type == TxnType.CREDIT && merged.merchant != dup.merchant) settleFromCredit(merged)
            null
        } else if (removedLike(parsed.type, parsed.amountPaise, parsed.upiRef, parsed.rawText, parsed.timestamp, sentAt).isNotEmpty()) {
            return null
        } else {
            insertNew(parsed)
        }
        linkSelfTransfer(parsed.upiRef)
        if (settleSplits && inserted?.type == TxnType.CREDIT) settleFromCredit(inserted)
        return inserted
    }

    /** A friend paying back by UPI settles their outstanding share(s) of payments made before it. */
    private suspend fun settleFromCredit(credit: Transaction) {
        // One payment settles once, however many messages report it.
        if (dao.allSplits().any { it.settledAt == credit.timestamp }) return
        SplitMatcher.settledBy(credit, dao.outstandingSplits(until = credit.timestamp))
            .forEach { dao.updateSplit(it.copy(settledAt = credit.timestamp)) }
    }

    suspend fun saveNote(txn: Transaction, note: String?, tags: String?) =
        dao.updateNote(txn.id, note?.trim()?.ifEmpty { null }, Tags.join(Tags.parse(tags)))

    /**
     * Splits [txn] equally between [people] (plus the user when [includeSelf] is true);
     * any rounding remainder stays with the user.
     */
    suspend fun split(txn: Transaction, people: List<String>, includeSelf: Boolean = true) {
        val names = people.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        // Friends who already paid back stay paid back when the split is edited.
        val paidBack = dao.splitsFor(txn.id).filter { it.settledAt != null }.associate { it.person.lowercase() to it.settledAt }
        dao.deleteSplitsFor(txn.id)
        if (names.isEmpty()) return
        val divisor = if (includeSelf) names.size + 1 else names.size
        val share = txn.amountPaise / divisor
        dao.insertSplits(names.map { Split(txnId = txn.id, person = it, sharePaise = share, settledAt = paidBack[it.lowercase()]) })
    }

    /**
     * Records the friends who already paid their share of [txn] (see [SplitSuggestions]): each is a split share
     * for the amount they sent, settled when they sent it. The user's own share is what's left.
     */
    suspend fun addPaidBackShares(txn: Transaction, shares: List<Triple<String, Long, Long>>) = ingestLock.withLock {
        if (dao.splitsFor(txn.id).isNotEmpty()) return@withLock
        dao.insertSplits(
            shares.map { (person, paise, paidAt) -> Split(txnId = txn.id, person = person, sharePaise = paise, settledAt = paidAt) },
        )
    }

    suspend fun removeSplits(txn: Transaction) = dao.deleteSplitsFor(txn.id)

    suspend fun setSettled(split: Split, settled: Boolean) =
        dao.updateSplit(split.copy(settledAt = if (settled) System.currentTimeMillis() else null))

    /** Debit in one of the user's accounts + credit in another with the same UPI ref → both are self transfers. */
    private suspend fun linkSelfTransfer(upiRef: String?) {
        if (upiRef == null) return
        val sameRef = dao.byUpiRef(upiRef)
        if (sameRef.size < 2) return
        val accounts = Deduper.AccountBook.fromSources(dao.accountSources().map { it.sourceApp to it.accountLast4 })
        val linked = Deduper.selfTransferPair(sameRef, accounts).filter { it.category != Categorizer.SELF }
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
        // A UPI ID a UPI app has named before shows that name; a multi-word merchant renamed by the user
        // inherits its alias too; a category picked under either is kept.
        val known = parsed.merchant?.takeIf { ' ' !in it.trim() }?.let { dao.payeeName(it.trim().lowercase()) }
            ?: parsed.merchant?.takeIf { '@' !in it }?.let { Categorizer.merchantKey(it)?.let { k -> dao.merchantAlias(k) } }
        val merchant = known ?: parsed.merchant
        val remembered = if (parsed.type == TxnType.DEBIT) {
            Categorizer.merchantKey(merchant)?.let { dao.merchantCategory(it) }
                ?: Categorizer.merchantKey(parsed.merchant)?.let { dao.merchantCategory(it) }
        } else null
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

    /**
     * Re-categorizes this payment; for debits with a merchant name, remembers the choice and updates
     * every past and future debit to that merchant (matched by normalized merchant key, leaving credits untouched).
     */
    suspend fun setCategory(txn: Transaction, category: String) {
        val key = Categorizer.merchantKey(txn.merchant)
        if (txn.type == TxnType.DEBIT && txn.merchant != null && key != null) {
            dao.saveMerchantCategory(MerchantCategory(key, category))
            val matchingIds = dao.debitsWithMerchant()
                .filter { Categorizer.merchantKey(it.merchant) == key }
                .map { it.id }
            if (matchingIds.isNotEmpty()) {
                matchingIds.chunked(500).forEach { dao.setCategoryForIds(it, category) }
            }
        } else {
            // Only the category: [txn] is the screen's copy and may be older than the stored row.
            dao.setCategoryForIds(listOf(txn.id), category)
        }
    }

    /**
     * Removes a payment and its splits; returns the splits so [restore] can put both back. The payment is remembered
     * as removed, so a re-scan or statement doesn't add it again, unless another copy of it stays: then the
     * user removed a duplicate, and the payment itself must still be readable.
     */
    suspend fun delete(txn: Transaction): List<Split> = ingestLock.withLock {
        val splits = dao.splitsFor(txn.id)
        dao.deleteSplitsFor(txn.id)
        dao.delete(txn)
        val copyStays = dao.all().any { o ->
            o.type == txn.type && o.amountPaise == txn.amountPaise &&
                ((txn.upiRef != null && o.upiRef == txn.upiRef) ||
                    (o.rawText == txn.rawText && kotlin.math.abs(o.timestamp - txn.timestamp) <= Deduper.STANDING_WINDOW_MS))
        }
        if (txn.source != TxnSource.MANUAL && !copyStays) {
            dao.insertRemoved(
                RemovedPayment(
                    amountPaise = txn.amountPaise, type = txn.type, source = txn.source,
                    timestamp = txn.timestamp, upiRef = txn.upiRef, rawText = txn.rawText,
                ),
            )
        }
        splits
    }

    /** Undoes [delete]: the payment comes back with its id, so its splits still point at it. */
    suspend fun restore(txn: Transaction, splits: List<Split>) = ingestLock.withLock {
        forgetRemoved(txn)
        dao.insert(txn)
        if (splits.isNotEmpty()) dao.insertSplits(splits)
    }

    /**
     * Payments the user removed that this one is: the same UPI ref, or the same message at the same time. The words
     * alone aren't enough for a message, as banks send the same ones for equal payments; a statement line has its date.
     */
    private suspend fun removedLike(type: TxnType, amountPaise: Long, upiRef: String?, rawText: String, timestamp: Long, sentAt: Long? = null) =
        dao.removedOf(amountPaise, type).filter { r ->
            fun near(t: Long) = kotlin.math.abs(t - r.timestamp) <= Deduper.WINDOW_MS
            when {
                upiRef != null && r.upiRef != null -> upiRef == r.upiRef
                r.source == TxnSource.STATEMENT -> StatementImport.sameLine(r.rawText, rawText)
                else -> r.rawText == rawText && (near(timestamp) || sentAt?.let(::near) == true)
            }
        }

    private suspend fun forgetRemoved(t: Transaction) =
        removedLike(t.type, t.amountPaise, t.upiRef, t.rawText, t.timestamp).forEach { dao.deleteRemoved(it.id) }

    /** Money spent since [from], not counting transfers between the user's own accounts or shares friends paid back. */
    suspend fun spentSince(from: Long): Long = debitsSince(from).sumOf { it.amountPaise }

    /** Debits since [from], less what friends paid back, not counting transfers between the user's own accounts. */
    suspend fun debitsSince(from: Long): List<Transaction> = Paybacks.net(dao.debitsSince(from, Categorizer.SELF), dao.allSplits())

    /** Every payment as it counts towards spending and income (see [Paybacks.counted]). */
    suspend fun countedOnce(): List<Transaction> = Paybacks.counted(dao.all(), dao.allSplits())

    /**
     * Drops SMS-derived rows inside the re-import window so an improved parser can re-read them.
     * Older rows (e.g. restored from a backup) are kept, since the inbox scan can't bring them back.
     * So are rows whose category only the row itself remembers; the re-scan merges into those.
     * So are rows merged with a UPI app's notification whose SMS still reads as the same payment: the inbox
     * holds only the SMS, so re-reading would lose the app's payee name, and the re-scan merges into them.
     * So are rows whose message isn't among [inInbox] (see [messageKey]): the user deleted it, or it came from another phone.
     */
    suspend fun clearSmsImports(since: Long, inInbox: Set<String>) = ingestLock.withLock {
        dao.deleteAll(
            dao.smsImportsSince(since).filter { messageKey(it.rawText) in inInbox }
                .filterNot { hasPickedCategoryOfItsOwn(it) || Deduper.keepsAppDetails(it) },
        )
    }

    /**
     * A category the user picked for money received, or for a payment with no usable payee name, isn't
     * remembered per merchant (see [setCategory]), so a re-import would put it back in its automatic category.
     */
    private fun hasPickedCategoryOfItsOwn(row: Transaction) =
        (row.type == TxnType.CREDIT || Categorizer.merchantKey(row.merchant) == null) &&
            row.category != Categorizer.categorize(row.type, row.merchant, row.rawText)

    /**
     * Re-reads payments recorded from UPI app notifications with the current parser, since the SMS re-scan
     * can't bring them back: ones it now skips (reminders) are removed, and ones it reads differently are
     * recorded again, merging with their bank SMS. Payments with the user's notes, tags or splits stay as they are.
     */
    suspend fun reparseNotifications(): Int = ingestLock.withLock {
        var changed = 0
        // Rows already merged with an SMS carry the bank's reading; leave those.
        for (row in dao.all().filter { it.source == TxnSource.NOTIFICATION && " + " !in it.sourceApp }) {
            if (row.note != null || row.tags != null || dao.splitsFor(row.id).isNotEmpty()) continue
            val parsed = NotificationParser.parseText(row.sourceApp, row.rawText, row.timestamp)
            if (parsed != null && parsed.type == row.type && parsed.amountPaise == row.amountPaise && parsed.merchant == row.merchant) continue
            dao.delete(row)
            val again = parsed?.let { ingestLocked(it, settleSplits = false) }
            // What the notification can't give back: a category picked for this payment, and details a statement filled in.
            if (again != null) {
                val kept = again.copy(
                    category = if (again.type == row.type && hasPickedCategoryOfItsOwn(row)) row.category else again.category,
                    accountLast4 = again.accountLast4 ?: row.accountLast4,
                    upiRef = again.upiRef ?: row.upiRef,
                )
                if (kept != again) dao.update(kept)
            }
            changed++
        }
        changed
    }

    /**
     * Removes copies of the same payment (see [Deduper.copies]), keeping the user's notes, tags, splits and
     * categories with the copy that stays. Restoring a backup after the inbox re-scan used to create them.
     */
    suspend fun removeCopies(): Int = ingestLock.withLock {
        val withSplits = dao.all().filter { dao.splitsFor(it.id).isNotEmpty() }.map { it.id }.toSet()
        val pairs = Deduper.copies(dao.all()) { it.id in withSplits }
        var count = 0
        val pooled = mutableMapOf<Long, Transaction>() // a payment can have several copies, each with a detail to add
        for ((original, removed) in pairs) {
            if (removed.id in withSplits) continue
            val kept = pooled[original.id] ?: original
            // A copy without the user's details may still hold the friendlier merchant or the account.
            val filled = kept.copy(
                merchant = kept.merchant ?: removed.merchant,
                accountLast4 = kept.accountLast4 ?: removed.accountLast4,
                upiRef = kept.upiRef ?: removed.upiRef,
                note = kept.note ?: removed.note,
                tags = kept.tags ?: removed.tags,
            )
            if (filled != kept) dao.update(filled)
            pooled[original.id] = filled
            dao.delete(removed)
            count++
        }
        count
    }

    /** What [rereadStoredSms] did: rows removed and rows corrected, and whether the safety copy failed. */
    data class Reread(val removed: Int, val changed: Int, val copyFailed: Boolean)

    /**
     * Applies parser fixes to SMS payments already stored, whatever their age (the inbox re-scan reaches back 90 days):
     * mandate notices once read as income are removed, missing payees and references are filled in, and shops once
     * taken for people leave Transfers. Rows with a note, tags or splits aren't removed; picked categories stay.
     */
    suspend fun rereadStoredSms(backUpRemoved: suspend (List<Transaction>) -> Boolean): Reread = ingestLock.withLock {
        val withSplits = dao.allSplits().map { it.txnId }.toSet()
        val all = dao.all()
        val notices = all.filter {
            it.source == TxnSource.SMS && it.note == null && it.tags == null && it.id !in withSplits && SmsParser.isMandateNotice(it.rawText)
        }
        if (notices.isNotEmpty() && !backUpRemoved(notices)) return@withLock Reread(0, 0, copyFailed = true)
        dao.deleteAll(notices)
        var changed = 0
        val own = ownPayees()
        for (row in all - notices.toSet()) {
            var now = row
            if (row.source == TxnSource.SMS && row.merchant == null) {
                val parsed = SmsParser.parse(row.sourceApp.substringBefore(" + "), row.rawText, row.timestamp)
                    ?.takeIf { it.type == row.type && it.amountPaise == row.amountPaise }
                val name = parsed?.merchant
                if (name != null) now = now.copy(merchant = dao.payeeName(name.trim().lowercase()) ?: name, upiRef = row.upiRef ?: parsed.upiRef)
            }
            val misfiled = row.category == Categorizer.TRANSFERS && '@' in row.merchant.orEmpty() && !Categorizer.looksLikePerson(row.merchant)
            if (row.type == TxnType.DEBIT && (misfiled || (now != row && row.category == Categorizer.OTHER))) {
                val picked = Categorizer.merchantKey(now.merchant)?.let { dao.merchantCategory(it) }
                now = now.copy(category = picked ?: Categorizer.categorize(now.type, now.merchant, now.rawText, own))
            }
            if (now != row) {
                dao.update(now)
                changed++
            }
        }
        Reread(notices.size, changed, copyFailed = false)
    }

    /**
     * Files debits still in "Other" that the current rules now recognise (after the rules learned new shops).
     * Merchants the user filed under "Other" themselves stay there. Returns how many moved.
     */
    suspend fun recategoriseOther(): Int = ingestLock.withLock {
        val own = ownPayees()
        var changed = 0
        for (row in dao.inCategory(Categorizer.OTHER)) {
            if (row.type != TxnType.DEBIT) continue
            val now = Categorizer.categorize(row.type, row.merchant, row.rawText, own)
            if (now != Categorizer.OTHER) {
                if (Categorizer.merchantKey(row.merchant)?.let { dao.merchantCategory(it) } == Categorizer.OTHER) continue
                dao.update(row.copy(category = now))
                changed++
            }
        }
        changed
    }

    /**
     * Marks money the user loaded into their own UPI wallet as [Categorizer.SELF]: the bank debit to the wallet's
     * top-up payee (once shown as Shopping) and the wallet's "balance added" credit (once shown as Income).
     * Leaves rows alone that carry the user's note, tags or splits, and debits whose merchant the user
     * categorised themselves. Returns how many rows changed.
     */
    suspend fun markWalletTopUps(): Int = ingestLock.withLock {
        val withSplits = dao.allSplits().map { it.txnId }.toSet()
        val savedByUser = mutableMapOf<String, Boolean>()
        var changed = 0
        for (row in dao.all()) {
            if (row.category == Categorizer.SELF || row.note != null || row.tags != null || row.id in withSplits) continue
            val topUp = when (row.type) {
                TxnType.CREDIT -> row.category == Categorizer.INCOME && Categorizer.isWalletTopUpCredit(row.rawText)
                TxnType.DEBIT -> Categorizer.isWalletTopUpPayee(row.merchant) && !(
                    Categorizer.merchantKey(row.merchant)?.let { k -> savedByUser.getOrPut(k) { dao.merchantCategory(k) != null } } ?: false
                    )
            }
            if (topUp) {
                dao.update(row.copy(category = Categorizer.SELF))
                changed++
            }
        }
        changed
    }

    /**
     * Cleans up broken statement rows left by pre-fix PDF imports (flipped debit/credit or unknown-bank
     * duplicates sharing the same account and UPI ref) and restores categories on payments that were
     * falsely marked [Categorizer.SELF] because of them. Rows about to be removed go to [backUpRemoved] first; if it
     * returns false (no copy could be saved), none are removed. Rows split with friends always stay.
     * Returns how many rows were repaired or removed.
     */
    suspend fun repairStatementSelfTransfers(backUpRemoved: suspend (List<Transaction>) -> Boolean = { true }): Int = ingestLock.withLock {
        val all = dao.all()
        val accounts = Deduper.AccountBook.of(all)
        val toDelete = linkedSetOf<Transaction>()

        val byRef = all.filter { it.upiRef != null }.groupBy { it.upiRef!! }
        for ((_, group) in byRef) {
            if (group.size < 2) continue
            for (s in group) {
                if (s.source != TxnSource.STATEMENT || s in toDelete) continue
                val unknownBank = s.sourceApp == "${BankStatement.SOURCE_PREFIX}${BankStatement.UNKNOWN_BANK}"
                val opposite = group.firstOrNull { o ->
                    o.id != s.id && o !in toDelete && o.amountPaise == s.amountPaise && o.type != s.type && Deduper.sameAccount(s, o, accounts)
                }
                if (opposite != null) {
                    val otherUnknown = opposite.sourceApp == "${BankStatement.SOURCE_PREFIX}${BankStatement.UNKNOWN_BANK}"
                    val keepOther = opposite.source != TxnSource.STATEMENT ||
                        (unknownBank && !otherUnknown) ||
                        (s.sourceApp == opposite.sourceApp && s.id < opposite.id)
                    if (keepOther) {
                        toDelete += s
                        continue
                    }
                }
                if (unknownBank) {
                    val dup = group.firstOrNull { o ->
                        o.id != s.id && o !in toDelete && o.amountPaise == s.amountPaise && o.type == s.type && Deduper.sameAccount(s, o, accounts)
                    }
                    if (dup != null) toDelete += s
                }
            }
        }

        val unknownPrefix = "${BankStatement.SOURCE_PREFIX}${BankStatement.UNKNOWN_BANK}"
        val zone = java.time.ZoneId.systemDefault()
        fun dayOf(t: Transaction) = java.time.Instant.ofEpochMilli(t.timestamp).atZone(zone).toLocalDate()
        val namedStatements = all.filter { it.source == TxnSource.STATEMENT && it.sourceApp != unknownPrefix && it !in toDelete }
        // Each named statement line stands for one unknown-bank copy, so two equal payments on one day both survive
        // unless the named statement has both too.
        val usedNamed = mutableSetOf<Long>()
        for (s in all) {
            if (s in toDelete || s.source != TxnSource.STATEMENT || s.sourceApp != unknownPrefix) continue
            val match = namedStatements.firstOrNull { o ->
                o.id !in usedNamed && o.amountPaise == s.amountPaise && o.type == s.type &&
                    !Deduper.accountsDiffer(s.accountLast4, o.accountLast4) &&
                    (s.upiRef == null || o.upiRef == null || s.upiRef == o.upiRef) &&
                    dayOf(s) == dayOf(o)
            }
            if (match != null) {
                usedNamed += match.id
                toDelete += s
            }
        }

        val withSplits = dao.allSplits().map { it.txnId }.toSet()
        toDelete.removeAll { it.id in withSplits }
        // Saved first, so nothing this cleanup removes is lost for good.
        if (toDelete.isNotEmpty() && backUpRemoved(toDelete.toList())) dao.deleteAll(toDelete.toList()) else toDelete.clear()

        return toDelete.size + restoreFalseSelfTransfersLocked(removed = toDelete)
    }

    /**
     * Payments marked [Categorizer.SELF] with nothing left to back that up (no matching other half, card bill,
     * hand-entered row or payee the user filed as their own) get their category back. Returns how many changed.
     * [removed]: rows a clean-up has just deleted, which may be the false other half of a payment that stays.
     */
    private suspend fun restoreFalseSelfTransfersLocked(removed: Collection<Transaction>): Int {
        val remaining = dao.all()
        val accounts = Deduper.AccountBook.of(remaining)
        val remByRef = remaining.filter { it.upiRef != null }.groupBy { it.upiRef!! }
        val genuinePairs = remByRef.values.flatMap { Deduper.selfTransferPair(it, accounts) }.map { it.id }.toSet()

        val removedByRef = removed.filter { it.upiRef != null }.groupBy { it.upiRef!! }
        // A credit is only ever paired automatically by its UPI ref, with a debit of the same amount. With no such
        // debit, here or just removed, the user filed it as a self transfer.
        fun hadOtherHalf(credit: Transaction) = credit.upiRef != null &&
            (remByRef[credit.upiRef].orEmpty() + removedByRef[credit.upiRef].orEmpty())
                .any { it.type == TxnType.DEBIT && it.amountPaise == credit.amountPaise }

        val genuineSelf = mutableListOf<Transaction>()
        for (r in remaining) {
            if (r.category != Categorizer.SELF) continue
            val keep = when {
                r.id in genuinePairs -> true
                Categorizer.isCardBillPayment(r.type, r.rawText) -> true
                r.source == TxnSource.MANUAL -> true
                r.merchant == null -> true
                r.source == TxnSource.STATEMENT && r.type == TxnType.CREDIT -> true
                r.type == TxnType.CREDIT && !hadOtherHalf(r) -> true
                r.type == TxnType.DEBIT && Categorizer.merchantKey(r.merchant)?.let { dao.merchantCategory(it) } == Categorizer.SELF -> true
                else -> false
            }
            if (keep) genuineSelf += r
        }
        val genuineIds = genuineSelf.map { it.id }.toSet()
        val genuineOwn = Categorizer.ownPayees(genuineSelf)

        var fixed = 0
        for (r in remaining) {
            if (r.category != Categorizer.SELF || r.id in genuineIds) continue
            val restored = Categorizer.categorize(r.type, r.merchant, r.rawText, genuineOwn)
            if (restored != r.category) {
                dao.update(r.copy(category = restored))
                fixed++
            }
        }
        return fixed
    }

    /**
     * Files every payment to [txn]'s payee under [category] and, when [name] is given, shows that name for the
     * payee from now on: on past payments and on new ones from SMS, UPI apps and statements.
     */
    suspend fun sortPayee(txn: Transaction, category: String, name: String?) {
        setCategory(txn, category)
        val id = txn.merchant?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return
        val newName = name?.trim()?.replace(Regex("""\s+"""), " ")?.takeIf { it.isNotEmpty() && !it.equals(txn.merchant?.trim(), ignoreCase = true) } ?: return
        ingestLock.withLock { learnPayee(id, newName, byKey = true) }
        if (txn.type == TxnType.DEBIT) Categorizer.merchantKey(newName)?.let { dao.saveMerchantCategory(MerchantCategory(it, category)) }
    }

    /**
     * Gives [txn] (and other payments with the same merchant or learned VPA) [rawName], remembering any
     * VPA mapping so future payments inherit it.
     */
    suspend fun renamePayee(txn: Transaction, rawName: String) {
        val newName = rawName.trim().replace(Regex("""\s+"""), " ").takeIf { it.isNotEmpty() } ?: return
        val old = txn.merchant?.trim()?.takeIf { it.isNotEmpty() }
        if (old == newName) return
        ingestLock.withLock {
            if (old == null) {
                dao.update(txn.copy(merchant = newName))
                return@withLock
            }
            val oldLower = old.lowercase()
            val newLower = newName.lowercase()
            // Renaming back to a UPI ID clears what was learned, so a later Google Pay import can name it again.
            val revert = '@' in newName
            dao.payeeNames()
                .filter { it.name.equals(old, ignoreCase = true) || it.vpa.equals(oldLower, ignoreCase = true) }
                .forEach {
                    if (it.vpa == newLower) dao.deletePayeeName(it.vpa) else dao.savePayeeName(it.copy(name = newName))
                }
            dao.merchantAliases()
                .filter { it.name.equals(old, ignoreCase = true) }
                .forEach { if (revert) dao.deleteMerchantAlias(it.aliasKey) else dao.saveMerchantAlias(it.copy(name = newName)) }
            if (' ' !in old && oldLower != newLower) dao.savePayeeName(PayeeName(oldLower, newName))
            if (!revert && '@' !in oldLower) Categorizer.merchantKey(old)?.let { dao.saveMerchantAlias(MerchantAlias(it, newName)) }
            renameMatchingMerchant(old, newName)
            if (txn.type == TxnType.DEBIT) {
                val oldCat = Categorizer.merchantKey(old)?.let { dao.merchantCategory(it) }
                val newKey = Categorizer.merchantKey(newName)
                if (oldCat != null && newKey != null && dao.merchantCategory(newKey) == null) {
                    dao.saveMerchantCategory(MerchantCategory(newKey, oldCat))
                }
            }
        }
    }

    /** Remembers [name] for the UPI ID or merchant [vpa] and shows it on past payments. */
    private suspend fun learnPayee(vpa: String, name: String, byKey: Boolean = false) {
        if (' ' !in vpa && dao.payeeName(vpa) != name) dao.savePayeeName(PayeeName(vpa, name))
        if ('@' !in vpa) Categorizer.merchantKey(vpa)?.let { key ->
            if (dao.merchantAlias(key) != name) dao.saveMerchantAlias(MerchantAlias(key, name))
        }
        if (byKey) renameMatchingMerchant(vpa, name) else dao.renamePayee(vpa, name)
    }

    /** Renames every payment matching [old] by normalized merchant key (for names) or exact VPA. */
    private suspend fun renameMatchingMerchant(old: String, newName: String) {
        val oldLower = old.trim().lowercase()
        val key = Categorizer.merchantKey(old)
        if ('@' in oldLower || key == null) {
            dao.renamePayee(oldLower, newName)
            return
        }
        val ids = dao.withMerchant()
            .filter { it.merchant?.let { m -> '@' !in m && Categorizer.merchantKey(m) == key } == true }
            .map { it.id }
        if (ids.isNotEmpty()) ids.chunked(500).forEach { dao.setMerchantForIds(it, newName) }
    }

    /**
     * Learns payee names from payments already merged with a UPI app's notification, or renamed from a
     * UPI ID on SMS/statements, and names every other payment to those IDs. For history recorded before
     * names were learned or restored from backup. Returns how many names are known.
     *
     * [inferRenames]: also take a stored name that differs from what the message reads as now for the user's
     * rename. Only right for rows from a backup, or from before renames were remembered: otherwise a name an
     * older parser misread would be kept as if the user had chosen it.
     */
    suspend fun learnPayeeNamesFromHistory(inferRenames: Boolean = false): Int = ingestLock.withLock {
        learnPayeeNamesLocked(inferRenames)
    }

    private suspend fun learnPayeeNamesLocked(inferRenames: Boolean): Int {
        for (row in dao.all()) {
            val merchant = row.merchant ?: continue
            if ('@' in merchant) continue
            val rawPayee = when {
                " + " in row.sourceApp -> row.sourceApp.split(" + ").firstNotNullOfOrNull { sender ->
                    SmsParser.parse(sender, row.rawText, row.timestamp)
                        ?.takeIf { it.type == row.type && it.amountPaise == row.amountPaise }?.merchant
                }
                row.source == TxnSource.SMS -> SmsParser.parse(row.sourceApp, row.rawText, row.timestamp)
                    ?.takeIf { it.type == row.type && it.amountPaise == row.amountPaise }?.merchant
                row.source == TxnSource.STATEMENT -> statementPayeeFromRaw(row)
                row.source == TxnSource.NOTIFICATION -> NotificationParser.parseText(row.sourceApp, row.rawText, row.timestamp)
                    ?.takeIf { it.type == row.type && it.amountPaise == row.amountPaise }?.merchant
                else -> null
            }
            val pair = Deduper.payeePair(rawPayee, merchant)
                ?: rawPayee?.trim()?.takeIf { row.source == TxnSource.STATEMENT && !it.equals(merchant.trim(), ignoreCase = true) && TakeoutNames.isTruncatedHandle(it) && '@' !in merchant && ' ' !in it }
                    ?.lowercase()?.let { id -> id to merchant.trim() }
            pair?.let { (id, name) -> if (dao.payeeName(id) == null) dao.savePayeeName(PayeeName(id, name)) }
            // A name the user gave a merchant with no UPI ID (a backup keeps the new name, not the rule).
            // Merged rows are left out: their name comes from the UPI app's notification, not from the user.
            // Nor is a name an older parser cut at "of" ("House" for "House of Candy").
            rawPayee?.trim()?.takeIf {
                inferRenames && " + " !in row.sourceApp && '@' !in it && !it.equals(merchant.trim(), ignoreCase = true) &&
                    !it.startsWith("${merchant.trim()} of ", ignoreCase = true)
            }
                ?.let { Categorizer.merchantKey(it) }
                ?.let { key -> if (dao.merchantAlias(key) == null) dao.saveMerchantAlias(MerchantAlias(key, merchant.trim())) }
        }
        linkHandlesToNames()
        val names = dao.payeeNames()
        names.forEach { dao.renamePayee(it.vpa, it.name) }
        return names.size
    }

    /**
     * A personal UPI ID that spells a person's name ("pranavbhosale2001@oksbi") is named after them
     * when exactly one such name is on other payments, so both read as one payee.
     */
    private suspend fun linkHandlesToNames() {
        val rows = dao.withMerchant()
        val people = rows.mapNotNull { it.merchant }.filter { '@' !in it && ' ' in it }.distinct()
        if (people.isEmpty()) return
        rows.mapNotNull { it.merchant?.trim()?.lowercase() }.filter { '@' in it }.distinct().forEach { vpa ->
            if (dao.payeeName(vpa) != null) return@forEach
            HandleNames.nameFor(vpa, people)?.let { dao.savePayeeName(PayeeName(vpa, it)) }
        }
    }

    private fun statementPayeeFromRaw(row: Transaction): String? {
        val linePart = row.rawText.substringAfter(" statement, ", "").takeIf { it.isNotEmpty() } ?: return null
        val afterDate = linePart.substringAfter(": ", "").takeIf { it.isNotEmpty() } ?: return null
        val narration = afterDate.replace(REF_SUFFIX, "")
        val date = java.time.Instant.ofEpochMilli(row.timestamp).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val line = com.shubham.spendtracker.statement.StatementLine(date, narration, row.upiRef, row.amountPaise, row.type, null)
        return com.shubham.spendtracker.statement.Narration.read(line, holder = null, bank = Deduper.bankOf(row)).payee
    }

    suspend fun allOnce(): List<Transaction> = dao.all()

    /** What a Google Pay history import did: entries read, payments matched, and payments named and filed. */
    data class TakeoutResult(val entries: Int, val matched: Int, val payees: Int, val named: Int, val categorized: Int)

    /**
     * Names payments known here only by a UPI ID with the names Google Pay's history gives them (see
     * [TakeoutNames]), remembering each so later payments show it too. Payments still in "Other" take the
     * category already picked for that name. Adds no payments, and leaves names the user or a UPI app gave alone.
     */
    suspend fun importGooglePayNames(entries: List<GooglePayTakeout.Entry>): TakeoutResult = ingestLock.withLock {
        val before = dao.all()
        val known = dao.payeeNames().map { it.vpa.lowercase() }.toSet()
        val plan = TakeoutNames.plan(entries, before, known)
        var named = 0
        var categorized = 0
        var own: List<String>? = null
        for ((id, name) in plan.names) {
            val rows = before.filter { it.merchant?.trim()?.lowercase() == id }
            learnPayee(id, name)
            named += rows.size
            val remembered = Categorizer.merchantKey(name)?.let { dao.merchantCategory(it) }
                ?: Categorizer.merchantKey(id)?.let { dao.merchantCategory(it) }
            for (row in rows) {
                if (row.type != TxnType.DEBIT || row.category != Categorizer.OTHER) continue
                val category = remembered ?: Categorizer.categorize(row.type, name, row.rawText, own ?: ownPayees().also { own = it })
                if (category == row.category) continue
                dao.update(row.copy(merchant = name, category = category))
                categorized++
            }
        }
        TakeoutResult(plan.entries, plan.matched, plan.names.size, named, categorized)
    }

    /**
     * Adds a bank statement's payments that aren't recorded yet (see [StatementImport]): the ones with no SMS
     * or notification, such as small UPI payments banks no longer send an SMS for. Also fills missing account
     * or UPI ref details on matching notification-only payments. Returns how many were added and matched.
     */
    suspend fun importStatement(
        statement: BankStatement,
        backUpRemoved: suspend (List<Transaction>) -> Boolean = { true },
    ): StatementImport.Plan = ingestLock.withLock {
        // A row the user split with friends stays even when it looks stale: its shares would lose their payment.
        val shares = dao.allSplits().groupBy({ it.txnId }, { it.sharePaise })
        val plan = StatementImport.plan(statement, dao.all()).let { p ->
            val (split, stale) = p.stale.partition { it.id in shares }
            val reread = StatementImport.rereadings(split, p.add).filter { (row, new) -> shares.getValue(row.id).sum() <= new.parsed.amountPaise }
            // The row takes its line's new reading, so the line isn't added beside it. The payee and category stay: they may be the user's.
            reread.forEach { (row, new) -> dao.update(row.copy(amountPaise = new.parsed.amountPaise, upiRef = new.parsed.upiRef ?: row.upiRef)) }
            val taken = reread.map { it.second }
            val add = p.add.filter { a -> taken.none { it === a } }
                .filter { (new) -> removedLike(new.type, new.amountPaise, new.upiRef, new.rawText, new.timestamp).isEmpty() }
            p.copy(add = add, alreadyHere = p.alreadyHere + p.add.size - add.size, stale = stale)
        }
        val known = knownPayeeIds(dao.all())
        for (e in plan.enrich) {
            // A cut-off UPI ID on the statement becomes the full ID, or the name a UPI app gave it.
            val payee = e.merchant?.let { p -> (TruncatedPayee.expand(p, known) ?: p).let { full -> dao.payeeName(full.trim().lowercase()) ?: full } }
            dao.enrichDetails(e.id, e.accountLast4, e.upiRef, payee)
            linkSelfTransfer(e.upiRef)
        }
        for (row in plan.add) {
            insertNew(row.parsed, row.category)
            linkSelfTransfer(row.parsed.upiRef)
        }
        resolveTruncatedPayeesLocked()
        val copies = removeStatementCopiesLocked(backUpRemoved, alsoRemove = plan.stale)
        if (copies == 0) return@withLock plan.copy(stale = emptyList()) // nothing to clean up, or no safety copy could be saved
        if (plan.stale.isNotEmpty()) restoreFalseSelfTransfersLocked(removed = plan.stale)
        plan.copy(removedCopies = copies - plan.stale.size)
    }

    /**
     * Removes statement rows that repeat a payment already recorded from an SMS or a UPI app: the same UPI ref,
     * direction and amount on the same account, or a debit card purchase ([StatementImport.cardCopies]). The SMS/app row is kept (it has the live time and payee name)
     * and takes over the statement row's note, tags and category if it had none of its own. Statement rows with
     * splits are left alone. Rows go to [backUpRemoved] before they're deleted, and stay if it returns false.
     * Returns how many were removed.
     */
    suspend fun removeStatementCopies(backUpRemoved: suspend (List<Transaction>) -> Boolean = { true }): Int =
        ingestLock.withLock { removeStatementCopiesLocked(backUpRemoved) }

    private suspend fun removeStatementCopiesLocked(
        backUpRemoved: suspend (List<Transaction>) -> Boolean,
        alsoRemove: List<Transaction> = emptyList(),
    ): Int {
        val remove = alsoRemove.toMutableList()
        val keepUpdates = mutableMapOf<Long, Transaction>()
        val all = dao.all()
        val byId = all.associateBy { it.id }
        fun drop(s: Transaction, other: Transaction) {
            val kept = keepUpdates[other.id] ?: other
            keepUpdates[other.id] = kept.copy(
                note = kept.note ?: s.note,
                tags = kept.tags ?: s.tags,
                accountLast4 = kept.accountLast4 ?: s.accountLast4,
                category = if (kept.category == Categorizer.OTHER) s.category else kept.category,
            )
            remove += s
        }
        for (group in all.filter { it.upiRef != null }.groupBy { it.upiRef }.values) {
            if (group.size < 2) continue
            for (s in group) {
                if (s.source != TxnSource.STATEMENT || s in remove || dao.splitsFor(s.id).isNotEmpty()) continue
                val other = group.firstOrNull { o ->
                    o.source != TxnSource.STATEMENT && o.type == s.type && o.amountPaise == s.amountPaise &&
                        !Deduper.accountsDiffer(s.accountLast4, o.accountLast4)
                } ?: continue
                drop(s, other)
            }
        }
        val gone = remove.map { it.id }.toSet()
        for ((s, sms) in StatementImport.cardCopies(all.filter { it.id !in gone })) {
            if (dao.splitsFor(s.id).isEmpty()) drop(s, sms)
        }
        if (remove.isEmpty()) return 0
        if (!backUpRemoved(remove)) return 0
        keepUpdates.forEach { (id, updated) -> if (byId[id] != updated) dao.update(updated) }
        dao.deleteAll(remove)
        return remove.size
    }

    /**
     * Statement payments whose UPI ID the bank cut short ("gpay-12190447978@ok") get the full ID, or the name a
     * UPI app gave it, when exactly one known ID fits (see [TruncatedPayee]). Payments still in "Other" also take
     * the category picked for that payee. Returns how many payments changed.
     */
    suspend fun resolveTruncatedPayees(): Int = ingestLock.withLock { resolveTruncatedPayeesLocked() }

    /** The full UPI IDs the app already knows: ones a UPI app or SMS gave, and ones it learned names for. */
    private suspend fun knownPayeeIds(all: List<Transaction>): Set<String> =
        (dao.payeeNames().map { it.vpa } +
            all.filter { it.source != TxnSource.STATEMENT }.mapNotNull { t -> t.merchant?.takeIf { '@' in it } })
            .map { it.trim().lowercase() }
            .toSet()

    private suspend fun resolveTruncatedPayeesLocked(): Int {
        val all = dao.all()
        val known = knownPayeeIds(all)
        if (known.isEmpty()) return 0
        var changed = 0
        var own: List<String>? = null
        for (row in all) {
            if (row.source != TxnSource.STATEMENT) continue
            val full = TruncatedPayee.expand(row.merchant, known) ?: continue
            val merchant = dao.payeeName(full) ?: full
            val category = if (row.type == TxnType.DEBIT && row.category == Categorizer.OTHER) {
                Categorizer.merchantKey(merchant)?.let { dao.merchantCategory(it) }
                    ?: Categorizer.merchantKey(full)?.let { dao.merchantCategory(it) }
                    ?: Categorizer.categorize(row.type, merchant, row.rawText, own ?: ownPayees().also { own = it })
            } else {
                row.category
            }
            dao.update(row.copy(merchant = merchant, category = category))
            changed++
        }
        return changed
    }

    /** Every payment and split, what the app has learned and [settings], for a backup. Also returns the number of payments. */
    suspend fun backupCsv(settings: List<CsvBackup.Extra> = emptyList()): Pair<String, Int> {
        val rows = dao.all()
        return CsvBackup.write(rows, dao.allSplits(), extras = settings + backupExtras()) to rows.size
    }

    private suspend fun backupExtras(): List<CsvBackup.Extra> =
        dao.merchantCategories().map { CsvBackup.Extra(LEARNED_CATEGORY, it.merchantKey, it.category) } +
            dao.payeeNames().map { CsvBackup.Extra(LEARNED_PAYEE, it.vpa, it.name) } +
            dao.merchantAliases().map { CsvBackup.Extra(LEARNED_ALIAS, it.aliasKey, it.name) } +
            dao.allRemoved().map { r ->
                CsvBackup.Extra(REMOVED, listOf(r.type, r.amountPaise, r.source, r.timestamp, r.upiRef.orEmpty()).joinToString("|"), r.rawText)
            }

    /** Names from a backup for payees with none here, also given to their payments. */
    private suspend fun restoreNames(extras: List<CsvBackup.Extra>) {
        for (x in extras) when {
            x.kind == LEARNED_PAYEE && dao.payeeName(x.key) == null -> {
                dao.savePayeeName(PayeeName(x.key, x.value))
                dao.renamePayee(x.key, x.value)
            }
            x.kind == LEARNED_ALIAS && dao.merchantAlias(x.key) == null -> {
                dao.saveMerchantAlias(MerchantAlias(x.key, x.value))
                renameMatchingMerchant(x.key, x.value)
            }
        }
    }

    /**
     * Categories the user picked per merchant, for merchants with none in [chosenHere]. Their payments still in the
     * category the rules gave them ([unsorted]) move too: ones newer than the backup, read from the inbox before it was restored.
     */
    private suspend fun restoreCategories(extras: List<CsvBackup.Extra>, chosenHere: Set<String>, unsorted: Set<Long>) {
        val picked = extras.filter { it.kind == LEARNED_CATEGORY && it.key !in chosenHere }.associate { it.key to it.value }
        if (picked.isEmpty()) return
        picked.forEach { (key, category) -> dao.saveMerchantCategory(MerchantCategory(key, category)) }
        dao.debitsWithMerchant().filter { it.id in unsorted }
            .groupBy { picked[Categorizer.merchantKey(it.merchant)] }
            .forEach { (category, rows) -> if (category != null) rows.map { it.id }.chunked(500).forEach { dao.setCategoryForIds(it, category) } }
    }

    /**
     * Remembers payments removed before the backup. One the inbox scan has already brought back goes again, unless the
     * backup itself has it or the user has added anything to it.
     */
    private suspend fun restoreRemoved(extras: List<CsvBackup.Extra>, inBackup: Set<Long>) {
        for (x in extras) {
            if (x.kind != REMOVED) continue
            val f = x.key.split('|')
            val r = runCatching {
                RemovedPayment(
                    type = TxnType.valueOf(f[0]), amountPaise = f[1].toLong(), source = TxnSource.valueOf(f[2]),
                    timestamp = f[3].toLong(), upiRef = f[4].ifEmpty { null }, rawText = x.value,
                )
            }.getOrNull() ?: continue
            if (removedLike(r.type, r.amountPaise, r.upiRef, r.rawText, r.timestamp).isNotEmpty()) continue
            val back = dao.candidates(r.timestamp - Deduper.WINDOW_MS, r.timestamp + Deduper.WINDOW_MS, r.upiRef)
                .filter { it.type == r.type && it.amountPaise == r.amountPaise && ((r.upiRef != null && it.upiRef == r.upiRef) || it.rawText == r.rawText) }
            if (back.any { it.id in inBackup || it.note != null || it.tags != null || dao.splitsFor(it.id).isNotEmpty() }) continue
            back.forEach { dao.delete(it) }
            dao.insertRemoved(r)
        }
    }

    /** Spent in [category] since [from], less what friends paid back. */
    suspend fun spentInCategorySince(category: String, from: Long): Long =
        Paybacks.net(dao.debitsSince(from, excluded = ""), dao.allSplits()).filter { it.category == category }.sumOf { it.amountPaise }

    /**
     * Restores rows from a backup, skipping ones already present: the same payment, even when the inbox
     * re-scan recorded it with the phone's receive time and the backup has the bank's send time.
     * A payment already here takes the backup's note, tags, splits and picked category where it has none.
     * Categories picked in the backup are remembered for merchants with none now. [extras] add the names, categories and
     * removed payments the backup lists, never replacing ones here. Returns how many payments were added.
     */
    suspend fun importBackup(backup: List<CsvBackup.Row>, extras: List<CsvBackup.Extra> = emptyList()): Int = ingestLock.withLock {
        val categoriesHere = dao.merchantCategories().map { it.merchantKey }.toSet()
        val inBackup = mutableSetOf<Long>()
        var added = 0
        val restoredRefs = mutableSetOf<String>()
        val chosenNow = mutableMapOf<String, Boolean>() // merchants with a category picked on this phone before the restore
        suspend fun isChosen(key: String) = chosenNow.getOrPut(key) { dao.merchantCategory(key) != null }
        fun isPicked(t: Transaction) = t.category != Categorizer.categorize(t.type, t.merchant, t.rawText)
        // "Other" in a backup is usually a payment nobody sorted, or one the rules didn't know yet.
        suspend fun remember(row: Transaction) {
            if (extras.isNotEmpty()) return // backups from 1.19.0 on list the choices themselves
            if (row.type != TxnType.DEBIT || row.category == Categorizer.OTHER || !isPicked(row)) return
            // With a UPI ref, Self transfer may come from pairing it with its other half or its refund, not from the user.
            if (row.category == Categorizer.SELF && row.upiRef != null) return
            val key = Categorizer.merchantKey(row.merchant) ?: return
            if (!isChosen(key)) dao.saveMerchantCategory(MerchantCategory(key, row.category))
        }
        for ((row, splits) in backup) {
            val near = dao.candidates(row.timestamp - Deduper.WINDOW_MS, row.timestamp + Deduper.WINDOW_MS, row.upiRef)
            val existing = near.firstOrNull { it.timestamp == row.timestamp && Deduper.sameRecord(it, row) }
                ?: near.firstOrNull { Deduper.sameRecord(it, row) }
            if (existing != null) {
                inBackup += existing.id
                // Already here: bring back its splits if it has none (backups before 1.8 didn't keep them).
                if (splits.isNotEmpty() && dao.splitsFor(existing.id).isEmpty()) dao.insertSplits(splits.map { it.copy(txnId = existing.id) })
                val chosenHere = isPicked(existing) ||
                    (existing.type == TxnType.DEBIT && Categorizer.merchantKey(existing.merchant)?.let { isChosen(it) } == true)
                val filled = existing.copy(
                    note = existing.note ?: row.note,
                    tags = existing.tags ?: row.tags,
                    // The backup's row may have been merged with a UPI app's notification or a statement since.
                    merchant = existing.merchant ?: row.merchant,
                    accountLast4 = existing.accountLast4 ?: row.accountLast4,
                    upiRef = existing.upiRef ?: row.upiRef,
                    sourceApp = if (row.sourceApp.startsWith("${existing.sourceApp} + ")) row.sourceApp else existing.sourceApp,
                    // Nobody picked one here, and the backup's may come from a better name than the message gives.
                    category = if (!chosenHere && row.category != Categorizer.OTHER) row.category else existing.category,
                )
                if (filled != existing) dao.update(filled)
                remember(row)
                continue
            }
            forgetRemoved(row) // restoring a payment is asking for it back
            val id = dao.insert(row.copy(id = 0))
            inBackup += id
            if (splits.isNotEmpty()) dao.insertSplits(splits.map { it.copy(txnId = id) })
            row.upiRef?.let(restoredRefs::add)
            added++
            remember(row)
        }
        // Names the backup lists come first: working them out from its payments only fills in the rest.
        // A new name can change what the rules make of a payment, so which ones nobody sorted is settled before that.
        val unsorted = if (extras.isEmpty()) emptySet() else dao.debitsWithMerchant().filterNot(::isPicked).map { it.id }.toSet()
        restoreNames(extras)
        restoreCategories(extras, categoriesHere, unsorted)
        restoreRemoved(extras, inBackup)
        if (added > 0) {
            restoredRefs.forEach { linkSelfTransfer(it) }
            learnPayeeNamesLocked(inferRenames = extras.isEmpty())
        }
        added
    }

    companion object {
        private val spaces = Regex("""\s+""")

        /** An SMS's text as [clearSmsImports] compares it: a backup can change its line breaks. */
        fun messageKey(text: String): String = text.replace(spaces, " ").trim()

        /** How long past its due day a notice is kept (the Overview shows it for a day or two after). */
        const val UPCOMING_KEEP_MS = 30L * 24 * 60 * 60 * 1000

        // Kinds of rows a backup holds besides payments (CsvBackup.Extra); settings are in SettingsBackup.
        private const val LEARNED_CATEGORY = "category"
        private const val LEARNED_PAYEE = "payee name"
        private const val LEARNED_ALIAS = "merchant name"
        private const val REMOVED = "removed payment"

        private val REF_SUFFIX = Regex(""" \(ref [^)]+\)$""")
    }
}
