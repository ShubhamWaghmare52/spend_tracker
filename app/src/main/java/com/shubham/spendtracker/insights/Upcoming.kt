package com.shubham.spendtracker.insights

import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.data.UpcomingDebit
import com.shubham.spendtracker.parser.TxnType
import com.shubham.spendtracker.parser.bankName
import kotlin.math.abs

/**
 * A coming debit still to be seen. [shortfallPaise] is how much more the account needs, counting the
 * debits due before it, when its balance is known and too low; null otherwise.
 */
data class UpcomingPayment(
    val notice: UpcomingDebit,
    val bank: String?,
    val balance: AccountBalance?,
    val shortfallPaise: Long?,
)

object Upcoming {
    private const val DAY_MS = 24L * 60 * 60 * 1000

    // Debits can land a little before the due day (HDFC e-mandates at midnight) or a couple of days late.
    private const val EARLY_MS = 12L * 60 * 60 * 1000
    private const val LATE_MS = 3 * DAY_MS

    // A debit not seen by the end of the day after it was due is left to the gap check.
    private const val SHOW_AFTER_DUE_MS = 2 * DAY_MS

    // Bank figures and our sums can differ by paise.
    private const val TOLERANCE_PAISE = 100L

    /** Notices whose debit hasn't been recorded yet and isn't long overdue, soonest first. */
    fun pending(notices: List<UpcomingDebit>, txns: List<Transaction>, balances: List<AccountBalance>, now: Long): List<UpcomingPayment> {
        val debits = txns.filter { it.type == TxnType.DEBIT }
        val open = notices
            .filter { now < it.dueAt + SHOW_AFTER_DUE_MS }
            // A bank resending the notice, or a second notice for one debit: keep the latest.
            .groupBy { Triple(it.amountPaise, it.dueAt, bankName(it.sourceApp) ?: it.sourceApp) }
            .flatMap { (_, same) ->
                same.sortedByDescending { it.noticeAt }
                    .fold(listOf<UpcomingDebit>()) { kept, n -> if (kept.any { samePayee(it.payee, n.payee) }) kept else kept + n }
            }
            .sortedWith(compareBy({ it.dueAt }, { it.noticeAt }))
            .let { all ->
                // Each recorded debit pays one notice, the earliest due first.
                val used = mutableSetOf<Transaction>()
                all.filterNot { n -> paidBy(n, debits.filter { it !in used })?.let(used::add) ?: false }
            }

        // Each account's balance has to cover every debit due on it in turn.
        val owed = mutableMapOf<String, Long>()
        return open.map { n ->
            val bank = bankName(n.sourceApp)
            val balance = balanceFor(n, bank, balances)
            val shortfall = balance?.let { b ->
                val total = (owed[b.key] ?: 0L) + n.amountPaise
                owed[b.key] = total
                (total - b.balancePaise).takeIf { it > 0 }
            }
            UpcomingPayment(n, bank, balance, shortfall)
        }
    }

    /**
     * Whether two notices of one amount, day and bank are about one debit. Banks word a payee differently between
     * notices ("ACME", "ACME HOME LOANS") or leave it out, so only clearly different names are two debits.
     */
    fun samePayee(a: String?, b: String?): Boolean {
        val x = com.shubham.spendtracker.parser.Categorizer.merchantKey(a) ?: return true
        val y = com.shubham.spendtracker.parser.Categorizer.merchantKey(b) ?: return true
        return x in y || y in x
    }

    /** The debit of the notice's amount, from the same bank, recorded around its due day: one naming its payee first. */
    private fun paidBy(n: UpcomingDebit, debits: List<Transaction>): Transaction? {
        val bank = bankName(n.sourceApp)
        val from = maxOf(n.noticeAt, n.dueAt - EARLY_MS)
        val to = n.dueAt + LATE_MS
        val payeeKey = com.shubham.spendtracker.parser.Categorizer.merchantKey(n.payee)
        fun namesPayee(t: Transaction) =
            payeeKey != null && com.shubham.spendtracker.parser.Categorizer.merchantKey(t.merchant)?.contains(payeeKey) == true
        return debits.filter { t ->
            val amountOk = abs(t.amountPaise - n.amountPaise) < TOLERANCE_PAISE
            val bankOk = bank == null || bankName(t.sourceApp) == null || bankName(t.sourceApp) == bank
            if (!amountOk || !bankOk) return@filter false
            if (namesPayee(t)) t.timestamp in (n.dueAt - LATE_MS)..to else t.timestamp in from..to
        }.minWithOrNull(compareBy({ !namesPayee(it) }, { it.timestamp }))
    }

    /**
     * Repeating payments the bank hasn't announced: one whose amount is close to a notice's and whose
     * next date is within [ANNOUNCED_DAYS] of the notice's due date is that notice, so it's shown once.
     */
    fun unannounced(recurring: List<RecurringPayment>, coming: List<UpcomingPayment>, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): List<RecurringPayment> {
        val left = recurring.toMutableList()
        // Each notice stands for one repeating payment: the one naming its payee, or else the nearest in time.
        for (c in coming) {
            val due = java.time.Instant.ofEpochMilli(c.notice.dueAt).atZone(zone).toLocalDate()
            fun daysOff(r: RecurringPayment) = abs(java.time.temporal.ChronoUnit.DAYS.between(due, r.nextDue))
            left.filter { daysOff(it) <= ANNOUNCED_DAYS && abs(c.notice.amountPaise - it.typicalPaise) <= it.typicalPaise / 10 }
                .minWithOrNull(compareBy({ c.notice.payee == null || !samePayee(c.notice.payee, it.merchant) }, ::daysOff))
                ?.let { left -= it }
        }
        return left
    }

    private const val ANNOUNCED_DAYS = 5

    /** The account the debit comes from: the one numbered in the notice, or the bank's only account. */
    private fun balanceFor(n: UpcomingDebit, bank: String?, balances: List<AccountBalance>): AccountBalance? {
        if (bank == null) return null
        val atBank = balances.filter { it.bank == bank }
        return atBank.firstOrNull { it.last4 != null && it.last4 == n.accountLast4 } ?: atBank.singleOrNull()
    }
}
