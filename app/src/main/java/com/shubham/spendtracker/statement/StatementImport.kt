package com.shubham.spendtracker.statement

import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.Deduper
import com.shubham.spendtracker.parser.ParsedTxn
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import com.shubham.spendtracker.parser.bankName
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/**
 * Decides which statement lines are new. A line is already recorded when a payment has its UPI
 * reference, or failing that the same amount and direction within a day either side, on this account
 * or with no bank known (a UPI app's notification); each recorded payment answers for one line only.
 */
object StatementImport {
    /** A line to add, with the category the narration settles (cash, interest, own transfers), if any. */
    data class NewRow(val parsed: ParsedTxn, val category: String?)

    /**
     * An existing payment missing its account, UPI ref or payee that the matching statement line fills in.
     * Bank credit SMS don't name the sender; the statement does.
     */
    data class Enrichment(val id: Long, val accountLast4: String?, val upiRef: String?, val merchant: String? = null)

    /** [bank]: the statement's bank, or the one its already-recorded payments are from when the file didn't say. */
    data class Plan(
        val add: List<NewRow>,
        val alreadyHere: Int,
        val bank: String?,
        val enrich: List<Enrichment> = emptyList(),
        /** Statement rows found to repeat an SMS or UPI-app payment and removed after the import. */
        val removedCopies: Int = 0,
        /** Rows earlier imports added for this account and these dates that this statement doesn't have. */
        val stale: List<Transaction> = emptyList(),
    )

    fun plan(statement: BankStatement, existing: List<Transaction>, zone: ZoneId = ZoneId.systemDefault()): Plan {
        fun dateOf(t: Transaction) = Instant.ofEpochMilli(t.timestamp).atZone(zone).toLocalDate()
        fun bankOf(t: Transaction) = bankName(t.sourceApp)
        val onAccount = existing.filter { t ->
            val bank = bankOf(t)
            (bank == null || statement.bank == null || bank == statement.bank) && !Deduper.accountsDiffer(t.accountLast4, statement.last4)
        }
        val used = HashSet<Long>()
        val keys = statement.lines.map { lineKey(it) }

        // First pass: which lines are already recorded, and by which payment.
        val matchedAt = arrayOfNulls<Long>(statement.lines.size)
        val matchedHits = arrayOfNulls<Transaction>(statement.lines.size)
        val matched = mutableListOf<Transaction>()
        val firstReadings = statement.lines.map { Narration.read(it, statement.holder, statement.bank) }
        fun claim(find: (Int, StatementLine) -> Transaction?) = statement.lines.forEachIndexed { i, line ->
            if (matchedAt[i] != null) return@forEachIndexed
            val hit = find(i, line) ?: return@forEachIndexed
            used += hit.id
            matchedAt[i] = hit.timestamp
            matchedHits[i] = hit
            matched += hit
        }
        // Surest matches first, over all lines, so a line matched only by amount can't take a payment that a later
        // line names. This statement imported before: the same line, read the same way (a row an older reader got
        // the direction or amount of wrong doesn't count, and is cleared out as stale below).
        claim { i, line ->
            existing.firstOrNull {
                it.id !in used && it.source == TxnSource.STATEMENT && lineKey(it.rawText) == keys[i] &&
                    it.type == line.type && it.amountPaise == line.amountPaise &&
                    // Two accounts can each have the same line ("SMS CHARGES").
                    !Deduper.accountsDiffer(it.accountLast4, statement.last4)
            }
        }
        // A row an older reader stored from this account with another amount isn't claimed: it's cleared out as stale below.
        fun misread(t: Transaction, line: StatementLine) = t.source == TxnSource.STATEMENT && t.amountPaise != line.amountPaise &&
            statement.last4 != null && t.accountLast4 == statement.last4
        claim { i, line ->
            firstReadings[i].upiRef?.let { r -> existing.firstOrNull { it.id !in used && it.upiRef == r && it.type == line.type && !misread(it, line) } }
        }
        claim { i, line ->
            existing.filter { it.id !in used && isCardPurchase(it, line.narration, statement.bank, line.date, line.amountPaise, line.type, zone) }
                .minByOrNull { abs(ChronoUnit.DAYS.between(line.date, dateOf(it))) }
        }
        claim { i, line ->
            val ref = firstReadings[i].upiRef
            onAccount
                .filter { it.id !in used && it.amountPaise == line.amountPaise && it.type == line.type }
                .filter { ref == null || it.upiRef == null || it.upiRef == ref }
                // An SMS can be a day off the statement; another statement's row has the bank's own date.
                .filter { abs(ChronoUnit.DAYS.between(line.date, dateOf(it))) <= if (it.source == TxnSource.STATEMENT) 0 else 1 }
                .minByOrNull { abs(ChronoUnit.DAYS.between(line.date, dateOf(it))) }
        }

        // A file that doesn't name its bank is from the bank most of its recorded payments came by SMS from.
        val bank = statement.bank ?: matched.mapNotNull(::bankOf).groupingBy { it }.eachCount()
            .filter { it.value >= 3 }.maxByOrNull { it.value }?.key
        val filed = statement.copy(bank = bank)
        val readings = if (bank == statement.bank) firstReadings else statement.lines.map { Narration.read(it, statement.holder, bank) }

        val enrich = buildList {
            matchedHits.forEachIndexed { i, hit ->
                if (hit == null) return@forEachIndexed
                val newLast4 = if (hit.accountLast4 == null) filed.last4 else null
                val newRef = if (hit.upiRef == null) readings[i].upiRef else null
                val newMerchant = if (hit.merchant.isNullOrBlank()) readings[i].payee?.takeIf { it.isNotBlank() } else null
                if (newLast4 != null || newRef != null || newMerchant != null) add(Enrichment(hit.id, newLast4, newRef, newMerchant))
            }
        }

        // Second pass: new lines get a time next to the recorded payments around them on the same day
        // (the statement keeps their order), so balance checks see them where they happened.
        val add = mutableListOf<NewRow>()
        statement.lines.forEachIndexed { i, line ->
            if (matchedAt[i] != null) return@forEachIndexed
            val dayStart = line.date.atStartOfDay(zone).toInstant().toEpochMilli()
            val dayEnd = line.date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
            fun sameDay(j: Int) = statement.lines[j].date == line.date && matchedAt[j] != null && matchedAt[j]!! in dayStart..dayEnd
            val before = (i - 1 downTo 0).takeWhile { statement.lines[it].date == line.date }.firstOrNull(::sameDay)
            val after = (i + 1 until statement.lines.size).takeWhile { statement.lines[it].date == line.date }.firstOrNull(::sameDay)
            val embeddedTime = Narration.timeOf(line.narration)
            val ts = when {
                embeddedTime != null -> line.date.atTime(embeddedTime).atZone(zone).toInstant().toEpochMilli()
                before != null -> matchedAt[before]!! + (i - before) * 1000L
                after != null -> matchedAt[after]!! - (after - i) * 1000L
                else -> dayStart + 12 * 60 * 60 * 1000L + i * 1000L
            }.coerceIn(dayStart, dayEnd)
            add += NewRow(
                ParsedTxn(
                    amountPaise = line.amountPaise,
                    type = line.type,
                    merchant = readings[i].payee,
                    accountLast4 = filed.last4,
                    upiRef = readings[i].upiRef,
                    timestamp = ts,
                    source = TxnSource.STATEMENT,
                    sourceApp = filed.sourceApp,
                    rawText = rawText(filed, line),
                ),
                readings[i].category,
            )
        }
        // The statement is the full record of its account for the days it covers: rows earlier statement imports
        // added there that match none of its lines (misread or duplicated by an older reader) are stale.
        val stale = if (filed.last4 == null) emptyList() else {
            val first = statement.lines.minOf { it.date }
            val last = statement.lines.maxOf { it.date }
            existing.filter { t ->
                t.source == TxnSource.STATEMENT && t.id !in used && t.accountLast4 == filed.last4 &&
                    (bankOf(t) == null || bankOf(t) == bank) && dateOf(t) in first..last
            }
        }
        return Plan(add, statement.lines.size - add.size, bank, enrich, stale = stale)
    }

    private val cardLine = Regex("""^(?:POS\s|PRCR/)""", RegexOption.IGNORE_CASE)
    private val cardInLine = Regex("""\b\d{4,6}[X*]{4,}(\d{4})\b""", RegexOption.IGNORE_CASE)
    private val cardInSms = Regex("""\bcard\b[^.]{0,20}?[xX*]+\d{3,4}""", RegexOption.IGNORE_CASE)
    private val word = Regex("""[a-z]{4,}""")

    /**
     * Whether [sms] is the debit card purchase a statement line records. The SMS gives the card's number and the
     * statement the account's, so those can't be compared: the line must name the same card, or else the same shop.
     */
    private fun isCardPurchase(sms: Transaction, narration: String, bank: String?, date: LocalDate, paise: Long, type: TxnType, zone: ZoneId): Boolean {
        if (sms.source != TxnSource.SMS || sms.type != TxnType.DEBIT || type != TxnType.DEBIT || sms.amountPaise != paise) return false
        if (bank == null || bankName(sms.sourceApp) != bank || !cardLine.containsMatchIn(narration) || !cardInSms.containsMatchIn(sms.rawText)) return false
        if (abs(ChronoUnit.DAYS.between(date, Instant.ofEpochMilli(sms.timestamp).atZone(zone).toLocalDate())) > 1) return false
        val card = cardInLine.find(narration)?.groupValues?.get(1)
        if (card != null && sms.accountLast4 != null) return card == sms.accountLast4
        val shop = word.findAll(sms.merchant.orEmpty().lowercase()).map { it.value }.toSet()
        return word.findAll(narration.lowercase()).any { it.value in shop }
    }

    /** Pairs of a stored statement row and the card SMS for the same purchase, each used once. */
    fun cardCopies(rows: List<Transaction>, zone: ZoneId = ZoneId.systemDefault()): List<Pair<Transaction, Transaction>> {
        val used = HashSet<Long>()
        val sms = rows.filter { it.source == TxnSource.SMS && cardInSms.containsMatchIn(it.rawText) }
        return rows.filter { it.source == TxnSource.STATEMENT }.mapNotNull { s ->
            val narration = lineKey(s.rawText).substringAfter(": ", "")
            val date = Instant.ofEpochMilli(s.timestamp).atZone(zone).toLocalDate()
            sms.filter { it.id !in used && isCardPurchase(it, narration, bankName(s.sourceApp), date, s.amountPaise, s.type, zone) }
                .minByOrNull { abs(it.timestamp - s.timestamp) }?.let { used += it.id; s to it }
        }
    }

    /** Whether two statement payments' original texts name the same line, whatever bank they were filed under. */
    fun sameLine(a: String, b: String): Boolean = lineKey(a).let { it.isNotEmpty() && it == lineKey(b) }

    /**
     * Pairs of a recorded statement row in [rows] and the new row in [add] that is the same line, read with another
     * amount. Only lines that name one of each are paired; a changed direction isn't, as it's no longer the same payment.
     */
    fun rereadings(rows: List<Transaction>, add: List<NewRow>): List<Pair<Transaction, NewRow>> {
        val newByLine = add.groupBy { lineKey(it.parsed.rawText) }
        return rows.groupBy { lineKey(it.rawText) }.mapNotNull { (key, old) ->
            val row = old.singleOrNull() ?: return@mapNotNull null
            val new = newByLine[key]?.singleOrNull() ?: return@mapNotNull null
            if (key.isNotEmpty() && row.type == new.parsed.type) row to new else null
        }
    }

    /** The line as the payment's "original message": the statement's own words, without its balance. */
    fun rawText(statement: BankStatement, line: StatementLine): String =
        "${statement.bank ?: BankStatement.UNKNOWN_BANK} statement, " + lineKey(line)

    private fun lineKey(line: StatementLine) = "${line.date}: ${line.narration}" + (line.ref?.let { " (ref $it)" } ?: "")

    /** The part of a statement payment's original text that names the line, whatever bank it was filed under. */
    private fun lineKey(rawText: String) = rawText.substringAfter(" statement, ", "")
}
