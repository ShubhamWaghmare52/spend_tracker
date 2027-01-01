package com.shubham.spendtracker.insights

import com.shubham.spendtracker.data.ManualPayment
import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.Deduper
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import com.shubham.spendtracker.parser.bankName
import kotlin.math.abs

/**
 * An account's balance from its bank's SMS. When later payments on the account came without a balance
 * (HDFC's UPI alerts don't carry one), they're applied to the last reported figure and [exact] is false.
 */
data class AccountBalance(
    val bank: String,
    val last4: String?,
    val balancePaise: Long,
    /** Time of the latest payment the figure accounts for. */
    val asOf: Long,
    val exact: Boolean,
) {
    val key: String get() = "$bank:${last4.orEmpty()}"
}

/**
 * Money that moved on an account between two balance SMS without any record of it:
 * negative when the balance is lower than expected (a payment out is missing).
 */
data class BalanceGap(
    val bank: String,
    val last4: String?,
    val from: Long,
    val to: Long,
    val amountPaise: Long,
    /**
     * Payments in the window that the app couldn't tie to an account (a UPI app's notification alone),
     * already counted into [amountPaise]: a ₹2,000 Google Pay credit turns "₹1,850 more" into "₹150 less".
     */
    val counted: List<Transaction> = emptyList(),
) {
    val key: String get() = "$bank:${last4.orEmpty()}:$from:$to"

    /**
     * Whether [dismissedKey] is the [key] of this gap. An inbox re-scan records the time the phone received
     * an SMS rather than the time the bank sent it, so the same gap can come back with slightly different times.
     */
    fun sameAs(dismissedKey: String): Boolean {
        val parts = dismissedKey.split(':')
        if (parts.size < 4) return false
        val keyTo = parts[parts.size - 1].toLongOrNull() ?: return false
        val keyFrom = parts[parts.size - 2].toLongOrNull() ?: return false
        return parts.dropLast(2).joinToString(":") == "$bank:${last4.orEmpty()}" &&
            abs(keyFrom - from) <= Deduper.WINDOW_MS && abs(keyTo - to) <= Deduper.WINDOW_MS
    }
}

object Balances {
    // "AvlBal:Rs512.40", "Avl bal:INR 21,500.25", "Avlbl Amt:Rs.4321.50", "Available Balance is Rs. 1,234".
    private val available = Regex(
        """\b(?:avl\.?\s*bal(?:ance)?|avlbal|avlbl\.?\s*amt|avail(?:able)?\.?\s*bal(?:ance)?)\b\s*(?:is\s*)?[:.\-]?\s*""" +
            """(?:rs\.?|inr|₹)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""",
        RegexOption.IGNORE_CASE,
    )

    // Fallback for "Bal Rs.1.8" and "Total Bal:Rs.4321.50CR".
    private val anyBalance = Regex(
        """\b(?:total\s*)?bal(?:ance)?\b\s*(?:is\s*)?[:.\-]?\s*(?:rs\.?|inr|₹)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""",
        RegexOption.IGNORE_CASE,
    )

    // A credit card's "available" figure is a spending limit, not money in the bank.
    private val creditCard = Regex("""\bcredit\s*card\b""", RegexOption.IGNORE_CASE)

    private val accountWord = Regex("""\b(?:a/?c|acct|account)\b""", RegexOption.IGNORE_CASE)

    /** A purchase or refund on a credit card, which moves no bank balance. Paying the card's bill from an account does. */
    private fun onCreditCard(t: Transaction) = creditCard.containsMatchIn(t.rawText) &&
        !accountWord.containsMatchIn(t.rawText) && !Categorizer.isCardBillPayment(t.type, t.rawText)

    // "From HDFC Bank Card x1234": a debit card, which draws on one of the bank's accounts.
    private val viaCard = Regex("""\bcard\b[^.]{0,20}?[xX*]+\d{3,4}""", RegexOption.IGNORE_CASE)

    /** The balance an SMS reports after its payment, in paise. */
    fun parse(rawText: String): Long? {
        if (creditCard.containsMatchIn(rawText)) return null
        val m = available.find(rawText) ?: anyBalance.find(rawText) ?: return null
        return m.groupValues[1].replace(",", "").trimEnd('.').toBigDecimalOrNull()?.movePointRight(2)?.toLong()
    }

    /** Latest balance of every account that has reported one, by bank. */
    fun latest(txns: List<Transaction>): List<AccountBalance> =
        byAccount(txns).mapNotNull { (account, rows) ->
            val readingAt = rows.indexOfLast { parse(it.rawText) != null }
            if (readingAt < 0) return@mapNotNull null
            val later = rows.drop(readingAt + 1)
            AccountBalance(
                bank = account.first,
                last4 = account.second,
                balancePaise = parse(rows[readingAt].rawText)!! + later.sumOf(::signed),
                asOf = rows.last().timestamp,
                exact = later.isEmpty(),
            )
        }.sortedWith(compareBy({ it.bank }, { it.last4 }))

    /**
     * Places where a bank's reported balance doesn't follow from the one before it and the payments
     * recorded in between, i.e. money moved without an SMS or notification. Gaps that payments the app
     * couldn't tie to an account (a UPI app's notification alone) account for are left out. Newest first.
     */
    fun gaps(txns: List<Transaction>, since: Long = 0L): List<BalanceGap> {
        val bankFor = banksFor(txns)
        val unattributed = txns.filter { bankFor(it) == null }
        return byAccount(txns, bankFor).flatMap { (account, rows) ->
            val found = mutableListOf<BalanceGap>()
            var previous: Pair<Long, Long>? = null // time and balance of the last reading
            // The last reading plus its own payment, in case that SMS gave the balance from before the payment
            // (BOB's around midnight): kept until the next reading shows which of the two was right.
            var alternative: Long? = null
            var lastGapAt = -1 // index in [found] of the gap ending at the last reading, if any
            var moved = 0L
            for (t in rows) {
                if (previous != null) moved += signed(t)
                var reading = parse(t.rawText) ?: continue
                var gapAt = -1
                previous?.let { (from, balance) ->
                    var expected = balance + moved
                    // The four readings of the last SMS and this one, as-is or as "the balance before its own
                    // payment"; the first pair that adds up says which SMS were stale.
                    val ownBefore = reading + signed(t)
                    val alt = alternative?.plus(moved)
                    val fit = listOf(
                        Triple(expected, reading, false), Triple(expected, ownBefore, false),
                        Triple(alt, reading, true), Triple(alt, ownBefore, true),
                    ).firstOrNull { (e, r, _) -> e != null && abs(r - e) < TOLERANCE_PAISE }
                    if (fit != null) {
                        reading = fit.second
                        if (fit.third) {
                            // The previous SMS was the stale one: its gap was off by its own payment.
                            if (lastGapAt >= 0) {
                                val g = found[lastGapAt]
                                val fixed = g.amountPaise + (alternative!! - balance)
                                if (abs(fixed) >= MIN_GAP_PAISE) found[lastGapAt] = g.copy(amountPaise = fixed) else found.removeAt(lastGapAt)
                            }
                            expected = fit.first!!
                        }
                    }
                    val gap = reading - expected
                    if (abs(gap) >= MIN_GAP_PAISE && t.timestamp >= since) {
                        val (left, counted) = unexplained(gap, unattributed, from, t.timestamp)
                        if (abs(left) >= MIN_GAP_PAISE) {
                            found += BalanceGap(account.first, account.second, from, t.timestamp, left, counted)
                            gapAt = found.lastIndex
                        }
                    }
                }
                val unexplainedHere = gapAt >= 0 || (previous != null && t.timestamp < since && abs(previous!!.second + moved - reading) >= TOLERANCE_PAISE)
                alternative = if (unexplainedHere && t.type == TxnType.DEBIT) reading + signed(t) else null
                lastGapAt = gapAt
                previous = t.timestamp to reading
                moved = 0L
            }
            withoutCancellingPairs(found)
        }.sortedByDescending { it.to }
    }

    /**
     * Drops back-to-back gaps that cancel out. The balances either side of them agree with the payments
     * recorded, so nothing is missing: the reading in the middle was off. BOB reported "AvlBal: Rs812.40"
     * after a ₹2,000 credit and again 40 seconds later after sending the ₹2,000 on, which read as ₹2,000
     * missing before the credit and ₹2,000 extra after it.
     */
    private fun withoutCancellingPairs(gaps: List<BalanceGap>): List<BalanceGap> {
        val kept = mutableListOf<BalanceGap>()
        var i = 0
        while (i < gaps.size) {
            val next = gaps.getOrNull(i + 1)
            if (next != null && next.from == gaps[i].to && abs(gaps[i].amountPaise + next.amountPaise) < TOLERANCE_PAISE) {
                i += 2
            } else {
                kept += gaps[i]
                i++
            }
        }
        return kept
    }

    // Bank figures and our sums can differ by paise (rounded interest, charges); a rupee is noise.
    private const val TOLERANCE_PAISE = 100L

    // Smaller gaps (a stray ₹2 cashback) aren't worth asking about.
    private const val MIN_GAP_PAISE = 1000L

    private fun signed(t: Transaction) = if (t.type == TxnType.CREDIT) t.amountPaise else -t.amountPaise

    /**
     * What's left of [gap] once payments the app couldn't tie to an account are counted, and which ones
     * were. All of them, or the one, that leave the least unexplained; 0 when they explain it all.
     */
    private fun unexplained(gap: Long, unattributed: List<Transaction>, from: Long, to: Long): Pair<Long, List<Transaction>> {
        val inside = unattributed.filter { it.timestamp in (from + 1)..to }
        val options = listOf(gap to emptyList<Transaction>()) +
            (if (inside.size > 1) listOf(gap - inside.sumOf(::signed) to inside) else emptyList()) +
            inside.map { gap - signed(it) to listOf(it) }
        val best = options.minBy { abs(it.first) }
        return if (abs(best.first) < TOLERANCE_PAISE) 0L to best.second else best
    }

    // Payments the user added carry the account's bank by name; everything else by its SMS sender.
    private fun bankOf(t: Transaction): String? =
        if (t.source == TxnSource.MANUAL) {
            // "Added by you + JD-BOBSMS-S" once the bank's SMS for it has arrived.
            t.sourceApp.substringBefore(" + ").takeIf { it != ManualPayment.SOURCE } ?: bankName(t.sourceApp)
        } else {
            bankName(t.sourceApp)
        }

    /**
     * [bankOf], plus the bank of a payment that names only its account: a UPI app's notification that a statement
     * import tagged with "••1319" belongs to the one bank the app knows that account number at.
     */
    private fun banksFor(txns: List<Transaction>): (Transaction) -> String? {
        val byLast4 = txns.mapNotNull { t ->
            val bank = bankOf(t)
            val last4 = t.accountLast4
            if (bank != null && last4 != null && !viaCard.containsMatchIn(t.rawText)) last4 to bank else null
        }.groupBy({ it.first }, { it.second }).mapValues { (_, banks) ->
            // Nearly all of them: a UPI service's SMS about the account (SBI's for a BOB account) is a stray few.
            banks.groupingBy { it }.eachCount().maxBy { it.value }.takeIf { it.value * 10 >= banks.size * 9 }?.key
        }
        // Not the receiving half of a transfer to the user's own wallet (an Amazon Pay top-up carries the bank account too).
        return { t -> bankOf(t) ?: t.accountLast4?.takeIf { t.category != Categorizer.SELF }?.let { byLast4[it] } }
    }

    /** Each account's payments in time order, keyed by bank and account number. */
    private fun byAccount(
        txns: List<Transaction>,
        bankFor: (Transaction) -> String? = banksFor(txns),
    ): Map<Pair<String, String?>, List<Transaction>> {
        val withBank = txns.filterNot(::onCreditCard).mapNotNull { t -> bankFor(t)?.let { t to it } }

        // Accounts each bank's SMS name directly ("A/C XXXXXX5678"), as opposed to a card or no number at all.
        val named = withBank
            .filter { (t, _) -> t.accountLast4 != null && !viaCard.containsMatchIn(t.rawText) }
            .groupBy({ it.second }, { it.first.accountLast4!! })
            .mapValues { it.value.toSet() }

        // BOB's credit alerts and HDFC's debit-card alerts don't name the account: when the bank has only
        // one account on record, that's the one.
        fun accountOf(t: Transaction, bank: String): String? {
            val direct = t.accountLast4.takeIf { it != null && !viaCard.containsMatchIn(t.rawText) }
            // "XX908" in an SMS is the statement's "4908".
            val full = direct?.let { d -> named[bank]?.singleOrNull { it != d && it.endsWith(d) } ?: d }
            return full ?: named[bank]?.let { all -> all.filter { a -> all.none { it != a && it.endsWith(a) } } }?.singleOrNull() ?: t.accountLast4
        }

        return withBank
            .groupBy({ (t, bank) -> bank to accountOf(t, bank) }, { it.first })
            .filterKeys { (bank, last4) -> last4 != null || named[bank].isNullOrEmpty() }
            .mapValues { (_, rows) -> rows.sortedWith(compareBy({ it.timestamp }, { it.id })) }
    }
}
