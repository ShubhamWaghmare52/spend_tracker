package com.shubham.spendtracker.data

import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.Deduper
import com.shubham.spendtracker.parser.TxnType
import kotlin.math.abs

/**
 * What split payments really cost the user. A share a friend has paid back comes off the payment it belongs to,
 * and the friend's payment isn't income. Shares still owed count as spent until they're paid back.
 */
object Paybacks {
    private const val TOLERANCE_PAISE = 100L
    private const val DAY_MS = 24 * 60 * 60 * 1000L

    /** [debits] with the shares paid back taken off their amounts. */
    fun net(debits: List<Transaction>, splits: List<Split>): List<Transaction> {
        val paidBack = splits.filter { it.settledAt != null }.groupBy { it.txnId }.mapValues { (_, s) -> s.sumOf { it.sharePaise } }
        if (paidBack.isEmpty()) return debits
        return debits.map { t ->
            val back = paidBack[t.id]
            if (t.type != TxnType.DEBIT || back == null) t else t.copy(amountPaise = (t.amountPaise - back).coerceAtLeast(0))
        }
    }

    /**
     * Ids of the friends' payments that paid shares back. A share settled automatically has its payment's time (an
     * inbox re-scan can shift that by seconds). One the user marked as paid is matched by name and amount, to
     * a payment that came before they marked it; there is none when the friend paid in cash.
     */
    fun credits(txns: List<Transaction>, splits: List<Split>): Set<Long> {
        val settled = splits.filter { it.settledAt != null }
        if (settled.isEmpty()) return emptySet()
        val credits = txns.filter { it.type == TxnType.CREDIT && it.category != Categorizer.SELF }
        val paidAt = txns.associate { it.id to it.timestamp }
        val found = mutableSetOf<Long>()
        val left = settled.groupBy { it.person.trim().lowercase() to it.settledAt!! }.entries.sortedBy { it.key.second }.filterNot { (key, shares) ->
            fun named(t: Transaction) = SplitMatcher.samePerson(shares[0].person, t.merchant)
            // At exactly the settled time the name may differ: the user can have renamed the friend since.
            credits.filter { it.id !in found && (it.timestamp == key.second || (abs(it.timestamp - key.second) <= Deduper.WINDOW_MS && named(it))) }
                .minWithOrNull(compareBy({ !named(it) }, { abs(it.timestamp - key.second) }))
                ?.let { found += it.id } != null
        }
        for ((key, shares) in left) {
            val from = shares.minOf { paidAt[it.txnId] ?: key.second } - DAY_MS
            val total = shares.sumOf { it.sharePaise }
            credits.filter {
                it.id !in found && it.timestamp in from..key.second && abs(it.amountPaise - total) <= TOLERANCE_PAISE &&
                    SplitMatcher.samePerson(shares[0].person, it.merchant)
            }.maxByOrNull { it.timestamp }?.let { found += it.id }
        }
        return found
    }

    /**
     * [txns] as they count towards spending and income: split payments at what they cost the user, and friends'
     * paybacks as [Categorizer.SELF], which every total leaves out. For sums only; show the user the real rows.
     */
    fun counted(txns: List<Transaction>, splits: List<Split>): List<Transaction> {
        val back = credits(txns, splits)
        return net(txns, splits).map { if (it.id in back) it.copy(category = Categorizer.SELF) else it }
    }
}
