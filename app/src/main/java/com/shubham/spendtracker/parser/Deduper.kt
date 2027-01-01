package com.shubham.spendtracker.parser

import com.shubham.spendtracker.data.Transaction

/**
 * One payment usually shows up twice: a bank SMS and a UPI-app notification.
 * Those are merged into a single transaction.
 */
object Deduper {
    const val WINDOW_MS = 3 * 60 * 1000L

    // Banks can report one EMI or autopay debit twice, hours apart (HDFC: "UPDATE: INR 3,180.00 debited …
    // ACH D- NORTHSTARFINANCE…" in the morning, "PAYMENT ALERT! INR 3180.00 deducted … UMRN …" at night).
    const val STANDING_WINDOW_MS = 24 * 60 * 60 * 1000L
    private val standing = Regex("""\b(?:ach|nach|umrn|ecs|emi|e-?mandate|mandate|auto[- ]?pay|si)\b""", RegexOption.IGNORE_CASE)

    /**
     * Whether two account numbers can't be one account. Some banks print only three digits in an SMS ("XX908") and
     * four on the statement ("4908"), so one ending the other is the same account; a missing one says nothing.
     */
    fun accountsDiffer(a: String?, b: String?): Boolean = a != null && b != null && !a.endsWith(b) && !b.endsWith(a)

    fun isStandingDebit(type: TxnType, rawText: String) = type == TxnType.DEBIT && standing.containsMatchIn(rawText)

    /** How far either side of [new] to look for another report of the same payment. */
    fun windowFor(new: ParsedTxn) = if (isStandingDebit(new.type, new.rawText)) STANDING_WINDOW_MS else WINDOW_MS

    fun findDuplicate(new: ParsedTxn, candidates: List<Transaction>): Transaction? {
        // A shared UPI ref with the opposite direction is the other half of a self transfer, not a duplicate.
        new.upiRef?.let { ref -> candidates.firstOrNull { it.upiRef == ref && it.type == new.type }?.let { return it } }
        return candidates.filter { old ->
            old.amountPaise == new.amountPaise &&
                old.type == new.type &&
                kotlin.math.abs(old.timestamp - new.timestamp) <= WINDOW_MS &&
                // Two UPI refs are two payments: a second ₹20 tea a minute after the first.
                (old.upiRef == null || new.upiRef == null || old.upiRef == new.upiRef) &&
                // Same source twice is only a duplicate if it is literally the same message
                // (backfill re-reading an SMS, or a notification being re-posted).
                (old.source != new.source || old.rawText == new.rawText || isRepost(old, new))
        }.minByOrNull { old ->
            // Two friends can pay the same amount within minutes: a row this app already named belongs to its own
            // notification, so one naming someone else goes to a row still waiting for a name.
            when {
                old.rawText == new.rawText -> 0 // the same message read again
                " + " !in old.sourceApp || new.sourceApp !in old.sourceApp -> 1
                new.merchant != null && new.merchant.equals(old.merchant, ignoreCase = true) -> 0
                else -> 2
            }
        } ?: candidates.firstOrNull { old ->
            old.amountPaise == new.amountPaise &&
                kotlin.math.abs(old.timestamp - new.timestamp) <= STANDING_WINDOW_MS &&
                isStandingDebit(new.type, new.rawText) && isStandingDebit(old.type, old.rawText) &&
                (old.upiRef == null || new.upiRef == null || old.upiRef == new.upiRef) &&
                !accountsDiffer(old.accountLast4, new.accountLast4) && !payeesDiffer(old, new)
        }
    }

    private val and = Regex("""\band\b""")
    private val accountTail = Regex("""-\s*t?[x\d]{4,}$""")
    private val notLetters = Regex("""[^a-z0-9]""")
    private val companyEnding = Regex("""(?:private|pvt)?(?:limited|ltd)$""")

    /**
     * Whether two SMS about a standing debit name different companies: two lenders can take equal EMIs on one day.
     * The bank spells one lender in several ways ("A&BFINANCELIMITED", "A AND B FINANCE LTD"). The stored SMS
     * is read again, as the user may have renamed the payee.
     */
    private fun payeesDiffer(old: Transaction, new: ParsedTxn): Boolean {
        if (old.source != TxnSource.SMS || new.source != TxnSource.SMS) return false
        fun plain(name: String?) = name?.takeIf { '@' !in it }?.lowercase()?.replace(accountTail, "")?.replace(and, "")?.replace(notLetters, "")
            ?.replace(companyEnding, "")?.takeIf { it.length >= 3 && !it.startsWith("ach") }
        val a = plain(SmsParser.parse(old.sourceApp.substringBefore(" + "), old.rawText, old.timestamp)?.merchant) ?: return false
        val b = plain(new.merchant) ?: return false
        return !a.startsWith(b) && !b.startsWith(a)
    }

    /**
     * A UPI app showing a notification again after the bank's SMS was merged into it: the row now holds the
     * SMS's text, so only the app and the payee are left to recognise it by.
     */
    private fun isRepost(old: Transaction, new: ParsedTxn) =
        old.source == TxnSource.NOTIFICATION && " + " in old.sourceApp && new.sourceApp in old.sourceApp &&
            new.merchant != null && new.merchant.equals(old.merchant, ignoreCase = true)

    /**
     * Whether two stored rows are one payment. A payment SMS carries two times: when the bank sent it
     * (what a live SMS broadcast reports) and when the phone received it (what an inbox re-scan reads),
     * seconds apart, so a copy can't be recognised by its time alone. With the same amount and direction, the same
     * UPI ref, or the same message text within [WINDOW_MS], is the same payment. Payments added by hand all
     * read "Added by you", and a statement can list the same line twice, so for those only an identical time counts.
     */
    fun sameRecord(a: Transaction, b: Transaction): Boolean {
        if (a.type != b.type || a.amountPaise != b.amountPaise) return false
        // Statements without times put equal payments on two accounts at the same made-up moment.
        if (accountsDiffer(a.accountLast4, b.accountLast4)) return false
        if (a.upiRef != null && b.upiRef != null && a.upiRef != b.upiRef) return false
        if (a.timestamp == b.timestamp) return true
        // A reference names one payment, however late its SMS arrived.
        if (a.upiRef != null && a.upiRef == b.upiRef) return true
        if (kotlin.math.abs(a.timestamp - b.timestamp) > WINDOW_MS) return false
        val textIsUnique = listOf(a, b).none { it.source == TxnSource.MANUAL || it.source == TxnSource.STATEMENT }
        return textIsUnique && a.rawText == b.rawText
    }

    /**
     * Copies of the same payment among stored rows, as (kept, removed) pairs. The kept copy is the one
     * carrying the user's note, tags or splits; otherwise one already merged with a UPI app's details;
     * otherwise the one stored last (a restored backup row, with the user's own category).
     */
    fun copies(rows: List<Transaction>, hasSplits: (Transaction) -> Boolean = { false }): List<Pair<Transaction, Transaction>> {
        val rank = compareBy<Transaction>(
            { it.note != null || it.tags != null || hasSplits(it) },
            { " + " in it.sourceApp },
            { it.id },
        )
        // Group each row with the earlier copies it matches (rows are in time order, so a copy is near).
        val sorted = rows.sortedWith(compareBy({ it.timestamp }, { it.id }))
        val groups = mutableListOf<MutableList<Transaction>>()
        for (row in sorted) {
            val group = groups.lastOrNull { g -> g.any { sameRecord(it, row) } }
            if (group != null) group += row else groups += mutableListOf(row)
        }
        return groups.filter { it.size > 1 }.flatMap { group ->
            val kept = group.maxWith(rank)
            group.filter { it !== kept }.map { kept to it }
        }
    }

    /**
     * Rows sharing one UPI ref that include both a debit and a credit of the same amount are
     * money moving between the user's own accounts — provided they aren't both on the same account
     * (e.g. a statement line whose direction was misread alongside the SMS for that payment).
     * Returns those rows, or empty.
     */
    fun selfTransferPair(sameRef: List<Transaction>, accounts: AccountBook = AccountBook.EMPTY): List<Transaction> {
        val debits = sameRef.filter { it.type == TxnType.DEBIT }
        val credits = sameRef.filter { it.type == TxnType.CREDIT }
        val matched = debits.filter { d -> credits.any { c -> c.amountPaise == d.amountPaise && !sameAccount(d, c, accounts) } }
        if (matched.isEmpty()) return emptyList()
        return matched + credits.filter { c -> matched.any { d -> d.amountPaise == c.amountPaise && !sameAccount(d, c, accounts) } }
    }

    /**
     * The account numbers (last four digits) the user is known to have at each bank. Two rows from one bank
     * where either lacks its account number are only taken as the same account when the bank has at most one.
     */
    class AccountBook(bankAccounts: Collection<Pair<String?, String?>>) {
        private val byBank: Map<String, Set<String>> = bankAccounts
            .mapNotNull { (bank, last4) -> if (bank != null && last4 != null) bank to last4 else null }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, all) -> all.toSet().let { set -> set.filter { a -> set.none { it != a && it.endsWith(a) } }.toSet() } }

        fun accountsAt(bank: String): Int = byBank[bank]?.size ?: 0

        companion object {
            val EMPTY = AccountBook(emptyList())

            fun of(rows: List<Transaction>) = AccountBook(rows.map { bankOf(it) to it.accountLast4 })

            fun fromSources(sources: List<Pair<String, String?>>) =
                AccountBook(sources.map { (sourceApp, last4) -> bankOfSource(sourceApp) to last4 })
        }
    }

    internal fun bankOf(t: Transaction): String? = bankOfSource(t.sourceApp)

    internal fun bankOfSource(sourceApp: String): String? = bankName(sourceApp)

    /**
     * Whether a statement row and another row are on the same account. Matching account numbers decide it;
     * without one on either side, the same bank only counts when the user has no more than one account there,
     * so a transfer between two accounts at one bank still pairs as a self transfer.
     */
    internal fun sameAccount(a: Transaction, b: Transaction, accounts: AccountBook = AccountBook.EMPTY): Boolean {
        if (a.source != TxnSource.STATEMENT && b.source != TxnSource.STATEMENT) return false
        val bankA = bankOf(a)
        val bankB = bankOf(b)
        if (bankA != null && bankB != null && bankA != bankB) return false
        if (a.accountLast4 != null && b.accountLast4 != null) return !accountsDiffer(a.accountLast4, b.accountLast4)
        return bankA != null && bankA == bankB && accounts.accountsAt(bankA) <= 1
    }

    /** A bank SMS row that a UPI app's notification was merged into ("JD-BOBSMS-S + Google Pay"). */
    fun isMergedWithApp(row: Transaction) = row.source == TxnSource.SMS && " + " in row.sourceApp

    /**
     * Whether an SMS re-scan should keep [row] rather than drop and re-read it: it carries a UPI app's
     * payee name, which the inbox can't give back, and its SMS still reads as the same payment.
     */
    fun keepsAppDetails(row: Transaction): Boolean {
        if (!isMergedWithApp(row)) return false
        val parsed = SmsParser.parse(row.sourceApp.substringBefore(" + "), row.rawText, row.timestamp) ?: return false
        return parsed.type == row.type && parsed.amountPaise == row.amountPaise
    }

    /**
     * The UPI app's name for a UPI ID, when [old] and [new] are one payment that the bank's SMS names by
     * UPI ID ("meera@okaxis") and a UPI app's notification names by person ("Meera S"). As (UPI ID, name).
     */
    fun learnedName(old: Transaction, new: ParsedTxn): Pair<String, String>? {
        val (vpa, name) = when {
            old.source == TxnSource.SMS && new.source == TxnSource.NOTIFICATION -> old.merchant to new.merchant
            old.source == TxnSource.NOTIFICATION && new.source == TxnSource.SMS -> new.merchant to old.merchant
            else -> return null
        }
        return payeePair(vpa, name)
    }

    /** (UPI ID lowercased, name) when [vpa] is a UPI ID and [name] a usable name for it. */
    fun payeePair(vpa: String?, name: String?): Pair<String, String>? {
        val id = vpa?.trim()?.lowercase()?.takeIf { '@' in it } ?: return null
        val shown = name?.trim()?.takeIf { it.length >= 2 && '@' !in it } ?: return null
        return id to shown
    }

    /** Fills gaps in [old] with details from [new]; keeps the user's category. */
    fun merge(old: Transaction, new: ParsedTxn): Transaction {
        val betterMerchant = when {
            old.merchant == null -> new.merchant
            new.merchant == null -> old.merchant
            // UPI apps show a friendly name ("Swiggy"); SMS often only has the VPA.
            new.source == TxnSource.NOTIFICATION && '@' in old.merchant -> new.merchant
            else -> old.merchant
        }
        return old.copy(
            merchant = betterMerchant,
            accountLast4 = old.accountLast4 ?: new.accountLast4,
            upiRef = old.upiRef ?: new.upiRef,
            sourceApp = if (new.sourceApp in old.sourceApp) old.sourceApp else "${old.sourceApp} + ${new.sourceApp}",
            // The bank's SMS is the fuller record (account, balance); keep it over a UPI app's notification.
            rawText = if (old.source == TxnSource.NOTIFICATION && new.source == TxnSource.SMS) new.rawText else old.rawText,
        )
    }
}
