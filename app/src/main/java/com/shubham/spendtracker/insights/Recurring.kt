package com.shubham.spendtracker.insights

import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

enum class Cadence(val range: IntRange, val minCount: Int, val staleAfterDays: Long) {
    WEEKLY(6..8, minCount = 4, staleAfterDays = 4),
    MONTHLY(25..35, minCount = 2, staleAfterDays = 10),
    YEARLY(355..375, minCount = 2, staleAfterDays = 20),
    ;

    fun next(from: LocalDate): LocalDate = when (this) {
        WEEKLY -> from.plusWeeks(1)
        MONTHLY -> from.plusMonths(1)
        YEARLY -> from.plusYears(1)
    }
}

/** A payment that repeats regularly: weekly subscriptions/deliveries, monthly EMIs/bills, or yearly renewals. */
data class RecurringPayment(
    val merchant: String,
    val category: String,
    val typicalPaise: Long,
    val intervalDays: Int,
    val lastPaid: LocalDate,
    val nextDue: LocalDate,
    val count: Int,
    val cadence: Cadence = Cadence.MONTHLY,
) {
    fun daysUntilDue(today: LocalDate) = ChronoUnit.DAYS.between(today, nextDue).toInt()

    val dismissKey: String
        get() = "${Categorizer.merchantKey(merchant) ?: merchant.trim().lowercase()}:${cadence.name}"

    val monthlyEquivalentPaise: Long
        get() = when (cadence) {
            Cadence.WEEKLY -> typicalPaise * 52 / 12
            Cadence.MONTHLY -> typicalPaise
            Cadence.YEARLY -> typicalPaise / 12
        }
}

object RecurringDetector {
    // Amounts may vary a little (e.g. a bill), but not wildly.
    private const val MAX_SPREAD = 1.25

    fun detect(
        txns: List<Transaction>,
        today: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
        dismissed: Set<String> = emptySet(),
    ): List<RecurringPayment> {
        val debits = txns.filter { it.type == TxnType.DEBIT && it.category != Categorizer.SELF && it.merchant != null }
        val found = debits
            .groupBy { Categorizer.merchantKey(it.merchant) ?: it.merchant!! }
            .values
            .mapNotNull { group -> analyse(group, zone) }
            .map { catchUp(it, debits, zone) }
            .filter { ChronoUnit.DAYS.between(it.nextDue, today) <= it.cadence.staleAfterDays }
            .filterNot { it.dismissKey in dismissed }
            .sortedByDescending { it.lastPaid }
        // The same bill can appear under two series; keep the most recent one.
        val kept = mutableListOf<RecurringPayment>()
        for (r in found) if (kept.none { sameBill(it, r) }) kept += r
        return kept.sortedBy { it.nextDue }
    }

    // Banks name the same payee differently over time ("AIRTEL PAYMENTS BANK LIMI", then "Airtel"). A UPI ID
    // (including one cut off before the "@") has none: its first word is the payment provider, shared by many shops.
    private val qrHandle = Regex(
        """^(?:q\d{4,}|gpay-|paytmqr|paytm\.[a-z0-9]{4,}|vyapar\.|bharatpe\.|getepay\.|mswipe\.|mab\.|ezetap\.|pinelabs\.)""",
        RegexOption.IGNORE_CASE,
    )
    private val genericFirstWords = setOf(
        "shri", "shree", "sri", "new", "sai", "maa", "jai", "star", "royal", "super", "indian", "the", "mahalaxmi", "ganesh",
    )

    private fun alias(merchant: String): String? {
        val m = merchant.trim()
        if ('@' in m || (' ' !in m && qrHandle.containsMatchIn(m))) return null
        val words = m.lowercase().split(Regex("[^a-z]+")).filter { it.length >= 3 }
        val first = words.firstOrNull() ?: return null
        // Two people can share a first name; two spellings of one bill rarely share more than the first word.
        if (first in genericFirstWords || (Categorizer.looksLikePerson(m) && Categorizer.ruleCategory(m) == null)) {
            val second = words.getOrNull(1) ?: return null
            return "$first $second"
        }
        return first
    }

    private fun similar(a: Long, b: Long) = maxOf(a, b) <= minOf(a, b) * MAX_SPREAD

    private fun sameBill(a: RecurringPayment, b: RecurringPayment) =
        a.cadence == b.cadence && alias(a.merchant) != null && alias(a.merchant) == alias(b.merchant) && similar(a.typicalPaise, b.typicalPaise)

    /** Moves the series forward if a later payment of a similar amount went out under another name. */
    private fun catchUp(r: RecurringPayment, debits: List<Transaction>, zone: ZoneId): RecurringPayment {
        val a = alias(r.merchant) ?: return r
        val minGap = (r.cadence.range.first - 5).coerceAtLeast(1).toLong()
        val laterDays = debits
            .filter { alias(it.merchant!!) == a && similar(it.amountPaise, r.typicalPaise) }
            .map { Instant.ofEpochMilli(it.timestamp).atZone(zone).toLocalDate() }
            .filter { it.isAfter(r.lastPaid.plusDays(minGap)) }
            .distinct()
        val later = laterDays.maxOrNull() ?: return r
        return r.copy(lastPaid = later, nextDue = r.cadence.next(later), count = r.count + laterDays.size)
    }

    private fun analyse(group: List<Transaction>, zone: ZoneId): RecurringPayment? {
        // One payment per day: a split or retried payment shouldn't look like a pattern.
        val byDay = group.groupBy { Instant.ofEpochMilli(it.timestamp).atZone(zone).toLocalDate() }
            .mapValues { (_, v) -> v.sumOf { it.amountPaise } }
            .toSortedMap()
        if (byDay.size < 2) return null

        val days = byDay.keys.toList()
        val intervals = days.zipWithNext { a, b -> ChronoUnit.DAYS.between(a, b).toInt() }
        val cadence = Cadence.entries.firstOrNull { c ->
            byDay.size >= c.minCount && intervals.all { it in c.range }
        } ?: return null

        val amounts = byDay.values.sorted()
        if (amounts.last() > amounts.first() * MAX_SPREAD) return null

        val interval = intervals.sorted()[intervals.size / 2]
        val next = cadence.next(days.last())

        val latest = group.maxBy { it.timestamp }
        return RecurringPayment(
            merchant = latest.merchant!!,
            category = latest.category,
            typicalPaise = amounts[amounts.size / 2],
            intervalDays = interval,
            lastPaid = days.last(),
            nextDue = next,
            count = byDay.size,
            cadence = cadence,
        )
    }
}
