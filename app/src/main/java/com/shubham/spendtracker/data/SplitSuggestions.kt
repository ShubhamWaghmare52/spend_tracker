package com.shubham.spendtracker.data

import android.content.Context
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs

/**
 * Spots payments the user probably split with friends: a payment followed (or just preceded) by credits from
 * different people, each close to an equal share of it. "District Movies ₹1,475.76" then ₹491.67 from two
 * friends is a three-way split. Only a suggestion; the user confirms it.
 */
object SplitSuggestions {
    /** One friend's repayment that looks like their share. */
    data class Payer(val credit: Transaction)

    data class Suggestion(val payment: Transaction, val payers: List<Payer>, val ways: Int)

    private const val DAY_MS = 24 * 60 * 60 * 1000L

    /** Payments older than this are left alone: the friends settled or the user forgot. */
    private const val LOOK_BACK_DAYS = 30L

    /** Friends often pay a little before the bill is paid, or up to a week after. */
    private const val EARLY_DAYS = 2L
    private const val LATE_DAYS = 7L

    /** UPI amounts get rounded; ₹491.67 is a third of ₹1,475.76 for this purpose. */
    private const val TOLERANCE_PAISE = 300L

    private const val MIN_PAYMENT_PAISE = 20_000L
    private const val MAX_WAYS = 8

    /** One repayer is only convincing for a small group; a big one needs a second. */
    private const val MAX_WAYS_FOR_ONE_PAYER = 4

    // Money that is never a bill shared with friends.
    private val never = setOf(Categorizer.SELF, Categorizer.CASH, "Investments", "Loans & EMI")

    fun find(txns: List<Transaction>, splits: List<Split>, now: Long, dismissed: Set<Long> = emptySet()): List<Suggestion> {
        val alreadySplit = splits.map { it.txnId }.toSet()
        // A credit that already paid a share back can't be someone's share of another payment too.
        val spentOn = splits.mapNotNull { it.settledAt }.toSet()
        val credits = txns.filter {
            it.type == TxnType.CREDIT && it.category == Categorizer.INCOME && !it.merchant.isNullOrBlank() && it.timestamp !in spentOn
        }
        val used = mutableSetOf<Long>()
        val payments = txns
            .filter {
                it.type == TxnType.DEBIT && it.category !in never && it.amountPaise >= MIN_PAYMENT_PAISE &&
                    it.timestamp >= now - LOOK_BACK_DAYS * DAY_MS && it.id !in alreadySplit && it.id !in dismissed &&
                    // Paying a person back or lending is not a group bill.
                    !Categorizer.looksLikePerson(it.merchant)
            }
            .sortedBy { it.timestamp }
        return payments.mapNotNull { payment ->
            val nearby = credits.filter {
                it.id !in used && it.timestamp in (payment.timestamp - EARLY_DAYS * DAY_MS)..(payment.timestamp + LATE_DAYS * DAY_MS)
            }
            val best = (2..MAX_WAYS).map { ways ->
                val share = payment.amountPaise.toDouble() / ways
                val matches = nearby.filter { abs(it.amountPaise - share) <= TOLERANCE_PAISE }
                    .distinctBy { payerKey(it.merchant) }
                ways to matches
            }
                .filter { (ways, matches) -> matches.size <= ways }
                .filter { (ways, matches) -> matches.size >= 2 || (matches.size == 1 && ways <= MAX_WAYS_FOR_ONE_PAYER) }
                .maxWithOrNull(compareBy({ it.second.size }, { -it.first }))
                ?: return@mapNotNull null
            best.second.forEach { used += it.id }
            Suggestion(payment, best.second.map(::Payer), best.first)
        }
    }

    private fun payerKey(merchant: String?) = Categorizer.merchantKey(merchant) ?: merchant.orEmpty()
}

/** Split suggestions the user waved away, by payment id. */
object DismissedSplitSuggestions {
    private const val PREFS = "spend"
    private const val KEY = "dismissed_split_suggestions"

    private val _ids = MutableStateFlow<Set<Long>?>(null)

    fun ids(context: Context): StateFlow<Set<Long>?> {
        if (_ids.value == null) _ids.value = read(context)
        return _ids
    }

    fun dismiss(context: Context, paymentId: Long) {
        val next = ids(context).value.orEmpty() + paymentId
        prefs(context).edit().putStringSet(KEY, next.map { it.toString() }.toSet()).apply()
        _ids.value = next
    }

    private fun read(context: Context): Set<Long> =
        prefs(context).getStringSet(KEY, emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
