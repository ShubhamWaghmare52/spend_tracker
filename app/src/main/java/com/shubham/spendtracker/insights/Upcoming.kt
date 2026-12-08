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
            .map { (_, same) -> same.maxBy { it.noticeAt } }
            .filterNot { n -> paid(n, debits) }
            .sortedWith(compareBy({ it.dueAt }, { it.noticeAt }))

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

    /** Whether a debit of the notice's amount, from the same bank, was recorded around its due day. */
    private fun paid(n: UpcomingDebit, debits: List<Transaction>): Boolean {
        val bank = bankName(n.sourceApp)
        val from = maxOf(n.noticeAt, n.dueAt - EARLY_MS)
        val to = n.dueAt + LATE_MS
        val payeeKey = com.shubham.spendtracker.parser.Categorizer.merchantKey(n.payee)
        return debits.any { t ->
            val amountOk = abs(t.amountPaise - n.amountPaise) < TOLERANCE_PAISE
            val bankOk = bank == null || bankName(t.sourceApp) == null || bankName(t.sourceApp) == bank
            if (!amountOk || !bankOk) return@any false
            val samePayee = payeeKey != null && com.shubham.spendtracker.parser.Categorizer.merchantKey(t.merchant)?.contains(payeeKey) == true
            if (samePayee) t.timestamp in (n.dueAt - LATE_MS)..to else t.timestamp in from..to
        }
    }

    /**
     * Repeating payments the bank hasn't announced: one whose amount is close to a notice's and whose
     * next date is within [ANNOUNCED_DAYS] of the notice's due date is that notice, so it's shown once.
     */
    fun unannounced(recurring: List<RecurringPayment>, coming: List<UpcomingPayment>, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): List<RecurringPayment> =
        recurring.filterNot { r ->
            coming.any { c ->
                val due = java.time.Instant.ofEpochMilli(c.notice.dueAt).atZone(zone).toLocalDate()
                abs(java.time.temporal.ChronoUnit.DAYS.between(due, r.nextDue)) <= ANNOUNCED_DAYS &&
                    abs(c.notice.amountPaise - r.typicalPaise) <= r.typicalPaise / 10
            }
        }

    private const val ANNOUNCED_DAYS = 5

    /** The account the debit comes from: the one numbered in the notice, or the bank's only account. */
    private fun balanceFor(n: UpcomingDebit, bank: String?, balances: List<AccountBalance>): AccountBalance? {
        if (bank == null) return null
        val atBank = balances.filter { it.bank == bank }
        return atBank.firstOrNull { it.last4 != null && it.last4 == n.accountLast4 } ?: atBank.singleOrNull()
    }
}
