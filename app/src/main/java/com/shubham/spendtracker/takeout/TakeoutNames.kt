package com.shubham.spendtracker.takeout

import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.statement.Narration
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/**
 * Works out which names Google Pay's history gives to payments recorded here only by a UPI ID, such as
 * statement lines "paytm.d17285514079@" or "gpay-12190447978@ok". Nothing is added or removed: the bank is
 * the record of money, and Google Pay only names who it went to.
 *
 * An entry is the same payment as a recorded one when it has its UPI reference, or failing that the same
 * direction and amount within [WINDOW_MS] (closest pair first), on the same account when both say. A
 * statement line with no time in its narration may also match on its day when it and the entry are the only
 * such payment that day. Each payment answers for one entry only.
 */
object TakeoutNames {
    const val WINDOW_MS = 10 * 60 * 1000L

    /** [names]: UPI ID (lowercase, as the payment stores it) → the name to show. */
    data class Plan(val matched: Int, val names: Map<String, String>, val entries: Int)

    /**
     * [known]: UPI IDs that already have a name (learned from a UPI app or set on the Sort screen); those are
     * never renamed.
     */
    fun plan(
        entries: List<GooglePayTakeout.Entry>,
        existing: List<Transaction>,
        known: Set<String>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Plan {
        val pairs = match(entries, existing, zone)
        // Every name Google Pay gave each ID; the most common one wins, and an ID with a tie is left alone.
        val votes = HashMap<String, MutableMap<String, Pair<String, Int>>>()
        for ((e, t) in pairs) {
            val id = upiIdOf(t) ?: continue
            if (id in known) continue
            val name = usableName(e.name, id) ?: continue
            val byKey = votes.getOrPut(id) { LinkedHashMap() }
            val key = name.lowercase()
            byKey[key] = (byKey[key]?.first ?: name) to ((byKey[key]?.second ?: 0) + 1)
        }
        val names = votes.mapNotNull { (id, byKey) ->
            val ranked = byKey.values.sortedByDescending { it.second }
            if (ranked.size > 1 && ranked[0].second == ranked[1].second) null else id to ranked[0].first
        }.toMap()
        return Plan(matched = pairs.size, names = names, entries = entries.size)
    }

    /** Whether [s] is a statement UPI handle cut short before the `@` (e.g. `rushikeshkumbhar.r1`). */
    internal fun isTruncatedHandle(s: String): Boolean =
        ' ' !in s && s.length >= 10 && ('.' in s || '_' in s || s.count(Char::isDigit) >= 3 || s.startsWith("gpay-", ignoreCase = true))

    /**
     * The payment's stored UPI ID, lowercase, when it's still named by one (whole or cut short before/after `@`).
     */
    fun upiIdOf(t: Transaction): String? =
        t.merchant?.trim()?.takeIf { s -> ' ' !in s && ('@' in s || isTruncatedHandle(s)) }?.lowercase()

    private fun usableName(raw: String?, id: String): String? {
        val name = raw?.replace(Regex("""\s+"""), " ")?.trim()?.takeIf { it.length >= 2 } ?: return null
        if ('@' in name || name.equals(id, ignoreCase = true)) return null
        return name
    }

    /** Pairs of the same payment, each entry and each recorded payment used once. */
    fun match(
        entries: List<GooglePayTakeout.Entry>,
        existing: List<Transaction>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<Pair<GooglePayTakeout.Entry, Transaction>> {
        val out = mutableListOf<Pair<GooglePayTakeout.Entry, Transaction>>()
        val usedTxn = HashSet<Long>()
        val usedEntry = HashSet<Int>()

        // 1. The UPI reference, when the entry has one.
        val byRef = existing.filter { it.upiRef != null }.groupBy { it.upiRef }
        entries.forEachIndexed { i, e ->
            val t = e.upiRef?.let { byRef[it] }?.firstOrNull { it.id !in usedTxn && it.type == e.type && it.amountPaise == e.amountPaise }
                ?: return@forEachIndexed
            usedTxn += t.id; usedEntry += i; out += e to t
        }

        // 2. Same direction and amount within the window, closest pair first.
        val byAmount = existing.groupBy { it.type to it.amountPaise }
        val close = buildList {
            entries.forEachIndexed { i, e ->
                if (i in usedEntry) return@forEachIndexed
                for (t in byAmount[e.type to e.amountPaise].orEmpty()) {
                    val gap = abs(t.timestamp - e.timestamp)
                    if (gap <= WINDOW_MS && !timeIsMadeUp(t) && sameAccount(e, t)) add(Triple(gap, i, t))
                }
            }
        }.sortedBy { it.first }
        for ((_, i, t) in close) {
            if (i in usedEntry || t.id in usedTxn) continue
            usedTxn += t.id; usedEntry += i; out += entries[i] to t
        }

        // 3. Statement lines whose narration has no time (theirs is made up) on the same day, when both sides have just one.
        fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val openEntries = entries.withIndex().filter { it.index !in usedEntry }
            .groupBy { Triple(it.value.type, it.value.amountPaise, day(it.value.timestamp)) }
        val openTxns = existing.filter { it.id !in usedTxn }.groupBy { Triple(it.type, it.amountPaise, day(it.timestamp)) }
        for ((key, es) in openEntries) {
            val ts = openTxns[key] ?: continue
            if (es.size != 1 || ts.size != 1) continue
            val e = es[0].value
            val t = ts[0]
            if (!timeIsMadeUp(t) || !sameAccount(e, t)) continue
            usedTxn += t.id; usedEntry += es[0].index; out += e to t
        }
        return out
    }

    /** A statement line whose narration has no time: its stored time only keeps the day's order. */
    private fun timeIsMadeUp(t: Transaction) = t.source == TxnSource.STATEMENT && Narration.timeOf(t.rawText) == null

    private fun sameAccount(e: GooglePayTakeout.Entry, t: Transaction): Boolean {
        val a = e.accountLast4 ?: return true
        val b = t.accountLast4?.filter(Char::isDigit)?.takeLast(4)?.takeIf { it.length == 4 } ?: return true
        return a == b
    }
}
