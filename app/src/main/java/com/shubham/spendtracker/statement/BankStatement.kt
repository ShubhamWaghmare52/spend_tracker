package com.shubham.spendtracker.statement

import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnType
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** One line of a bank statement: a payment in or out of the account. */
data class StatementLine(
    val date: LocalDate,
    val narration: String,
    /** The bank's reference ("Chq./Ref.No."), leading zeros removed. */
    val ref: String?,
    val amountPaise: Long,
    val type: TxnType,
    val balancePaise: Long?,
)

/**
 * A statement's payments and just enough about the account to file them: the bank (null when the file
 * doesn't say), the account's last four digits and the holder's name (to recognise transfers to the
 * user's own accounts). Nothing else from the statement's header (address, customer ID, full account
 * number) is kept.
 */
data class BankStatement(
    val bank: String?,
    val last4: String?,
    val holder: String?,
    val lines: List<StatementLine>,
) {
    /** What the app records as the payment's source, e.g. "Statement: HDFC Bank". */
    val sourceApp: String get() = SOURCE_PREFIX + (bank ?: UNKNOWN_BANK)

    companion object {
        const val SOURCE_PREFIX = "Statement: "
        const val UNKNOWN_BANK = "Bank"
    }
}

open class NotAStatement(message: String) : IllegalArgumentException(message)

/**
 * Reads any bank's statement table: finds the header row by its column names (Date, Narration /
 * Description / Particulars, Withdrawal / Debit, Deposit / Credit, or one Amount with a Dr/Cr column,
 * Balance, Ref), then reads every dated row under it. Works for HDFC, SBI, ICICI, Axis, Kotak and the
 * other usual net banking exports without knowing each one.
 */
object StatementParser {
    private enum class Role { DATE, VALUE_DATE, NARRATION, REF, DEBIT, CREDIT, AMOUNT, TYPE, BALANCE }

    /** [balanceSide]: a second Dr/Cr column, right after the balance, that says whether the account is overdrawn. */
    private class Columns(val map: Map<Role, Int>, val balanceSide: Int? = null) {
        operator fun get(r: Role) = map[r]
        val date get() = map[Role.DATE] ?: map[Role.VALUE_DATE]
        val usable get() = date != null && ((Role.DEBIT in map && Role.CREDIT in map) || Role.AMOUNT in map)
    }

    fun parse(sheet: XlsSheet, fileName: String? = null): BankStatement {
        val (headerRow, cols) = findHeader(sheet) ?: throw NotAStatement(
            "Couldn't find the list of payments in this file. Download the statement from net banking as Excel, CSV or PDF.",
        )
        // Each header row read as one line, plus vertical label/value pairs (PDF boxes put values below labels).
        val rowHeaderTexts = (0 until headerRow).map { r -> rowTexts(sheet, r).joinToString("  ") }.filter { it.isNotBlank() }
        val verticalHeaderTexts = (0 until headerRow - 1).flatMap { r ->
            (sheet.rows[r]?.keys ?: emptySet()).mapNotNull { c ->
                val label = sheet.text(r, c)?.trim()
                val value = sheet.text(r + 1, c)?.trim()
                if (!label.isNullOrBlank() && !value.isNullOrBlank()) "$label $value" else null
            }
        }
        val headerTexts = rowHeaderTexts + verticalHeaderTexts
        val dateCol = cols.date!!
        val dayFirst = dayFirst(sheet, headerRow, dateCol)
        data class Raw(val date: LocalDate, val narration: String, val ref: String?, val amount: Long, val type: TxnType?, val negative: Boolean, val balance: Long?, val sourceRow: Int)
        val raws = mutableListOf<Raw>()
        val nonTxnRows = mutableListOf<Int>()
        var openingBalance: Long? = null
        var lastUsed = -10
        for (r in headerRow + 1..sheet.lastRow) {
            val cells = sheet.rows[r] ?: continue
            val first = sheet.text(r, cells.keys.min())?.trim().orEmpty()
            // A payee wrapped onto its own row can start with "Total" ("TOTAL GAS AGENCY").
            val wrappedPayee = r == lastUsed + 1 && cells.keys.all { it == cols[Role.NARRATION] } && wrappedTotal.containsMatchIn(first)
            if (raws.isNotEmpty() && tableEnd.containsMatchIn(first) && !wrappedPayee) {
                nonTxnRows += (r..sheet.lastRow).filter { sheet.rows[it] != null }
                break
            }
            val rowJoined = rowTexts(sheet, r).joinToString(" ")
            if (pageChrome.containsMatchIn(rowJoined)) {
                nonTxnRows += r
                continue
            }
            val date = Dates.parse(cells[dateCol], dayFirst)
            if (date == null) {
                // A narration wrapped onto the next row, with nothing else on it.
                val narrationCol = cols[Role.NARRATION]
                if (raws.isNotEmpty() && r == lastUsed + 1 && narrationCol != null && cells.keys.all { it == narrationCol || it == cols[Role.REF] }) {
                    val more = sheet.text(r, narrationCol)?.trim().orEmpty()
                    if (more.isNotEmpty()) raws[raws.lastIndex] = raws.last().copy(narration = PdfReader.joinWrapped(raws.last().narration, more))
                    lastUsed = r
                } else {
                    nonTxnRows += r
                }
                continue
            }
            val narration = cols[Role.NARRATION]?.let { sheet.text(r, it)?.trim() }.orEmpty()
            val ref = cols[Role.REF]?.let { sheet.text(r, it)?.trim() }?.trimStart('0')?.takeIf { it.any(Char::isLetterOrDigit) }
            val balance = cols[Role.BALANCE]?.let { Amounts.parse(cells[it]) }?.let { (v, hint) ->
                val side = hint ?: cols.balanceSide?.let { Amounts.typeWord(sheet.text(r, it)) }
                if (side == TxnType.DEBIT) -abs(v) else v
            }
            val raw = if (cols[Role.DEBIT] != null && cols[Role.CREDIT] != null) {
                val out = Amounts.parse(cells[cols[Role.DEBIT]!!])?.first?.let(::abs)?.takeIf { it > 0 }
                val inn = Amounts.parse(cells[cols[Role.CREDIT]!!])?.first?.let(::abs)?.takeIf { it > 0 }
                when {
                    out != null -> Raw(date, narration, ref, out, TxnType.DEBIT, false, balance, r)
                    inn != null -> Raw(date, narration, ref, inn, TxnType.CREDIT, false, balance, r)
                    else -> null
                }
            } else {
                val (value, hint) = Amounts.parse(cells[cols[Role.AMOUNT]!!]) ?: (0L to null)
                val type = cols[Role.TYPE]?.let { Amounts.typeWord(sheet.text(r, it)) } ?: hint
                if (value == 0L) null else Raw(date, narration, ref, abs(value), type, value < 0, balance, r)
            }
            if (raw != null) {
                raws += raw
                lastUsed = r
            } else if (raws.isEmpty() && balance != null && narration.contains("opening", ignoreCase = true)) {
                openingBalance = balance
            }
        }
        if (raws.isEmpty()) throw NotAStatement("This statement has no payments in it")

        val bank = BankNames.find(headerTexts, fileName) ?: run {
            val nonTxnSet = nonTxnRows.toSet()
            val footerRows = nonTxnRows.map { r -> rowTexts(sheet, r).joinToString("  ") }.filter { it.isNotBlank() }
            val footerPairs = nonTxnRows.flatMap { r ->
                if ((r + 1) !in nonTxnSet) emptyList()
                else (sheet.rows[r]?.keys ?: emptySet()).mapNotNull { c ->
                    val label = sheet.text(r, c)?.trim()
                    val value = sheet.text(r + 1, c)?.trim()
                    if (!label.isNullOrBlank() && !value.isNullOrBlank()) "$label $value" else null
                }
            }
            val ifscAdjacent = footerRows.zipWithNext { a, b -> if (a.contains("IFSC", ignoreCase = true)) "$a $b" else "" }.filter { it.isNotEmpty() }
            BankNames.find(footerRows + footerPairs + ifscAdjacent, fileName)
        }
        val last4 = headerTexts.firstNotNullOfOrNull { accountNo.find(it)?.groupValues?.get(1)?.filter(Char::isDigit)?.takeIf { d -> d.length >= 4 }?.takeLast(4) }
        val holder = holderName(sheet, headerRow)

        // A total or a footer read as a date lands far from the rest: keep the run of dates around the middle that
        // has no gap of over a year in it. A statement covering several years is one such run.
        val dates = raws.map { it.date }.distinct().sorted()
        val at = dates.indexOf(raws.map { it.date }.sorted()[raws.size / 2])
        fun near(a: LocalDate, b: LocalDate) = abs(ChronoUnit.DAYS.between(a, b)) <= 400
        var from = at
        while (from > 0 && near(dates[from - 1], dates[from])) from--
        var to = at
        while (to < dates.lastIndex && near(dates[to], dates[to + 1])) to++
        val inRange = raws.filter { it.date in dates[from]..dates[to] }


        // Oldest first, whichever way the bank lists them.
        // On a one-day statement only the balances tell.
        fun fits(rows: List<Raw>) = rows.zipWithNext().count { (a, b) ->
            a.balance != null && b.balance != null && b.type != null &&
                a.balance + (if (b.type == TxnType.CREDIT) b.amount else -b.amount) == b.balance
        }
        val reversed = inRange.first().date > inRange.last().date ||
            (inRange.first().date == inRange.last().date && fits(inRange.reversed()) > fits(inRange))
        val kept = if (reversed) inRange.reversed() else inRange

        val anyNegative = kept.any { it.negative }
        val lines = kept.mapIndexed { i, l ->
            val prevBal = if (i == 0 && !reversed) openingBalance else kept.getOrNull(i - 1)?.balance
            val balType = prevBal?.let { prev ->
                l.balance?.let { bal ->
                    when {
                        prev + l.amount == bal && prev - l.amount != bal -> TxnType.CREDIT
                        prev - l.amount == bal && prev + l.amount != bal -> TxnType.DEBIT
                        else -> null
                    }
                }
            }
            val type = balType
                ?: l.type
                ?: if (anyNegative) (if (l.negative) TxnType.DEBIT else TxnType.CREDIT) else TxnType.DEBIT
            StatementLine(l.date, l.narration, l.ref, l.amount, type, l.balance)
        }
        return BankStatement(bank, last4, holder, lines)
    }

    private fun rowTexts(sheet: XlsSheet, r: Int): List<String> = (sheet.rows[r]?.keys ?: emptySet()).mapNotNull { c -> sheet.text(r, c) }

    private val accountNo = Regex("""(?:account|a/c|acct)\.?\s*(?:no|number|num|#)?\.?\s*[:\-]?\s*[_'"]?\s*([0-9Xx*]{2,}[0-9Xx*\s]*\d{4})""", RegexOption.IGNORE_CASE)
    private val title = Regex("""^(?:MR|MRS|MS|MISS|DR|M/S|SHRI|SMT|KUM)\.?\s+""", RegexOption.IGNORE_CASE)
    private val nameLabel = Regex("""^(?:account\s*holder(?:'?s)?\s*name|account\s*holder|account\s*name|a/c\s*name|customer\s*name|name)\s*[:\-]?\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val tableEnd = Regex("""^\*{3,}|statement\s+summary|^opening\s+balance|^closing\s+balance|^total\b|^grand\s+total|end\s+of\s+statement""", RegexOption.IGNORE_CASE)
    private val wrappedTotal = Regex("""^total\s+(?!debit|credit|withdraw|deposit|amount|balance|transaction|no\b|number|count|paid|in\b|out\b)[a-z]""", RegexOption.IGNORE_CASE)
    private val pageChrome = Regex("""\bpage\s+\d+\s+of\s+\d+\b|computer[- ]generated\s+statement|\b(?:tran(?:saction)?|txn|value|post(?:ing)?)?\s*date\b.*\b(?:debit|withdrawal|amount|credit|deposit)\b.*\bbalance\b""", RegexOption.IGNORE_CASE)

    private val fieldLabelWords = Regex("""\b(?:number|type|date|branch|address|ifsc|micr|nominee|scheme|account|holder|details|mobile|email|ckyc|helpline|code|flag)\b""", RegexOption.IGNORE_CASE)

    private fun holderName(sheet: XlsSheet, headerRow: Int): String? {
        for (r in 0 until headerRow) {
            val cols = sheet.rows[r]?.keys?.sorted() ?: continue
            for ((k, c) in cols.withIndex()) {
                val t = sheet.text(r, c)?.trim() ?: continue
                nameLabel.find(t)?.let { m ->
                    val inline = m.groupValues[1].trim().ifBlank { null }
                    val below = sheet.text(r + 1, c)?.trim()?.takeIf { !fieldLabelWords.containsMatchIn(it) }
                    val right = cols.getOrNull(k + 1)?.let { sheet.text(r, it)?.trim() }?.takeIf { !fieldLabelWords.containsMatchIn(it) }
                    tidyName(inline ?: below ?: right)?.let { return it }
                }
            }
        }
        // HDFC and some others print the holder alone on a line, with a title.
        return (0 until headerRow).firstNotNullOfOrNull { r ->
            sheet.rows[r]?.keys?.minOrNull()?.let { c -> sheet.text(r, c)?.trim() }?.takeIf { title.containsMatchIn(it) }?.let(::tidyName)
        }
    }

    private fun tidyName(v: String?): String? =
        v?.replace(title, "")?.replace(Regex("""\s+"""), " ")?.trim()
            ?.takeIf { it.length in 3..60 && it.count(Char::isLetter) >= 3 && it.none(Char::isDigit) && !fieldLabelWords.containsMatchIn(it) }

    private fun findHeader(sheet: XlsSheet): Pair<Int, Columns>? {
        var best: Pair<Int, Columns>? = null
        for (r in 0..minOf(sheet.lastRow, 150)) {
            val cells = sheet.rows[r] ?: continue
            val map = mutableMapOf<Role, Int>()
            for ((c, v) in cells.entries.sortedBy { it.key }) {
                if (v !is String || v.length > 50) continue
                val role = role(v) ?: continue
                if (role !in map) map[role] = c
            }
            val side = map[Role.BALANCE]?.plus(1)?.takeIf { it != map[Role.TYPE] && (cells[it] as? String)?.let(::role) == Role.TYPE }
            val cols = Columns(map, side)
            if (cols.usable && (best == null || map.size > best.second.map.size)) best = r to cols
            if (best != null && r > best.first + 5) break
        }
        return best
    }

    private fun role(label: String): Role? {
        val l = label.lowercase().replace(Regex("""[^a-z/ ]"""), " ").replace(Regex("""\s+"""), " ").trim()
        val words = l.split(' ', '/').filter { it.isNotEmpty() }.toSet()
        fun has(vararg w: String) = w.any { it in words }
        return when {
            "value" in words && (has("date", "dt")) -> Role.VALUE_DATE
            has("balance", "bal") -> Role.BALANCE
            has("date", "dt") -> Role.DATE
            // "Withdrawal (Dr)/ Deposit (Cr)", "Amount (Dr/Cr)": one column of amounts, each marked Dr or Cr.
            has("dr", "debit") && has("cr", "credit") && has("amount", "amt", "withdrawal", "withdrawals", "deposit", "deposits") -> Role.AMOUNT
            (has("dr", "debit") && has("cr", "credit")) || l == "type" || l == "transaction type" || l == "txn type" || l == "cr dr" || l == "dr cr" -> Role.TYPE
            has("withdrawal", "withdrawals", "debit", "debits", "dr") || l.startsWith("paid out") || l.startsWith("money out") -> Role.DEBIT
            has("deposit", "deposits", "credit", "credits", "cr") || l.startsWith("paid in") || l.startsWith("money in") -> Role.CREDIT
            has("amount", "amt") -> Role.AMOUNT
            has("narration", "description", "particulars", "remarks", "details", "naration") -> Role.NARRATION
            has("ref", "reference", "chq", "cheque", "utr") -> Role.REF
            else -> null
        }
    }

    /** Whether the date column reads day-first (31/01) rather than month-first (01/31); Indian banks write day-first. */
    private fun dayFirst(sheet: XlsSheet, headerRow: Int, col: Int): Boolean {
        var dayFirst = 0
        var monthFirst = 0
        for (r in headerRow + 1..minOf(sheet.lastRow, headerRow + 2000)) {
            val t = (sheet.rows[r]?.get(col) as? String) ?: continue
            val m = Dates.numeric.find(t) ?: continue
            if (m.groupValues[1].toInt() > 12) dayFirst++
            if (m.groupValues[2].toInt() > 12) monthFirst++
        }
        return monthFirst == 0 || dayFirst > 0
    }
}

internal object Dates {
    val numeric = Regex("""^\s*(\d{1,2})[/\-. ](\d{1,2})[/\-. ](\d{2,4})\b""")
    private val iso = Regex("""^\s*(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})\b""")
    private val dayMonthName = Regex("""^\s*(\d{1,2})(?:st|nd|rd|th)?[\-/ .,]*([A-Za-z]{3,9})[\-/ .,']*(\d{2,4})\b""")
    private val monthNameDay = Regex("""^\s*([A-Za-z]{3,9})[\-/ .]+(\d{1,2}),?[\-/ ,]+(\d{2,4})\b""")
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    fun parse(v: Any?, dayFirst: Boolean = true): LocalDate? = when (v) {
        // Excel keeps dates as days since 30 Dec 1899; only 1970–2099 counts as a date here.
        is Double -> if (v in 25569.0..73050.0) LocalDate.of(1899, 12, 30).plusDays(v.toLong()) else null
        is String -> text(v, dayFirst)
        else -> null
    }

    private fun text(s: String, dayFirst: Boolean): LocalDate? = runCatching {
        iso.find(s)?.let { m -> return LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }
        numeric.find(s)?.let { m ->
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2].toInt()
            return if (dayFirst) LocalDate.of(year(m.groupValues[3]), b, a) else LocalDate.of(year(m.groupValues[3]), a, b)
        }
        dayMonthName.find(s)?.let { m -> month(m.groupValues[2])?.let { mo -> return LocalDate.of(year(m.groupValues[3]), mo, m.groupValues[1].toInt()) } }
        monthNameDay.find(s)?.let { m -> month(m.groupValues[1])?.let { mo -> return LocalDate.of(year(m.groupValues[3]), mo, m.groupValues[2].toInt()) } }
        null
    }.getOrNull()

    private fun year(y: String) = y.toInt().let { if (y.length == 2) 2000 + it else it }
    private fun month(name: String): Int? = months.indexOf(name.lowercase().take(3)).takeIf { it >= 0 }?.plus(1)
}

internal object Amounts {
    private val number = Regex("""-?\d+(?:\.\d+)?""")

    /**
     * An amount cell in paise, negative when the bank writes it so ("-250.00", "(250.00)"), with a Dr/Cr
     * written beside it ("1,000.00 Dr") as a hint. Null for an empty or non-numeric cell.
     */
    fun parse(v: Any?): Pair<Long, TxnType?>? = when (v) {
        null -> null
        is Double -> paise(v) to null
        else -> {
            val s = v.toString().trim()
            val upper = s.uppercase()
            val hint = when {
                Regex("""(?:^|[^A-Z])(?:DR|DEBIT|D)[.)\s]*$""").containsMatchIn(upper) || upper.startsWith("DR ") -> TxnType.DEBIT
                Regex("""(?:^|[^A-Z])(?:CR|CREDIT|C)[.)\s]*$""").containsMatchIn(upper) || upper.startsWith("CR ") -> TxnType.CREDIT
                else -> null
            }
            val negative = s.startsWith("-") || (s.startsWith("(") && s.endsWith(")")) || Regex("""^(?:₹|RS\.?|INR)\s*-""").containsMatchIn(upper)
            val digits = s.replace(",", "").replace(Regex("""[^\d.\-]"""), " ").trim()
            number.find(digits)?.value?.toBigDecimalOrNull()?.let { n ->
                val p = n.abs().movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).toLong()
                (if (negative) -p else p) to hint
            }
        }
    }

    /** A Dr/Cr column's word. */
    fun typeWord(s: String?): TxnType? = when (s?.trim()?.uppercase()?.trimEnd('.')) {
        "DR", "D", "DEBIT", "WITHDRAWAL", "DEB" -> TxnType.DEBIT
        "CR", "C", "CREDIT", "DEPOSIT", "CRE" -> TxnType.CREDIT
        else -> null
    }

    private fun paise(rupees: Double) = BigDecimal.valueOf(rupees).movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).toLong()
}

/** Which bank a statement is from: by the IFSC in its header, else by the bank's name there or in the file's name. */
internal object BankNames {
    private val ifsc = Regex("""\b([A-Z]{4})0[A-Z0-9]{6}\b""")
    private val ifscBanks = mapOf(
        "HDFC" to "HDFC Bank", "SBIN" to "SBI", "ICIC" to "ICICI Bank", "UTIB" to "Axis Bank", "KKBK" to "Kotak",
        "BARB" to "Bank of Baroda", "PUNB" to "PNB", "CNRB" to "Canara Bank", "UBIN" to "Union Bank", "IDFB" to "IDFC First",
        "INDB" to "IndusInd", "YESB" to "Yes Bank", "BKID" to "Bank of India", "IDIB" to "Indian Bank", "IOBA" to "Indian Overseas Bank",
        "UCBA" to "UCO Bank", "CBIN" to "Central Bank of India", "MAHB" to "Bank of Maharashtra", "IBKL" to "IDBI Bank",
        "PSIB" to "Punjab & Sind Bank", "FDRL" to "Federal Bank", "SIBL" to "South Indian Bank", "KARB" to "Karnataka Bank",
        "KVBL" to "Karur Vysya Bank", "TMBL" to "TMB", "CIUB" to "City Union Bank", "DLXB" to "Dhanlaxmi Bank", "SRCB" to "Saraswat Bank",
        "JAKA" to "J&K Bank", "RATN" to "RBL Bank", "SCBL" to "Standard Chartered", "DBSS" to "DBS Bank", "HSBC" to "HSBC",
        "CITI" to "Citibank", "AUBL" to "AU Small Finance Bank", "ESFB" to "Equitas", "UJVN" to "Ujjivan", "JSFB" to "Jana Bank",
        "BDBL" to "Bandhan Bank", "SURY" to "Suryoday Bank", "ESMF" to "ESAF Bank", "UTKS" to "Utkarsh Bank", "AIRP" to "Airtel Payments Bank",
        "FINO" to "Fino Payments Bank", "NSPB" to "NSDL Payments Bank", "IPOS" to "India Post Payments Bank", "JIOP" to "Jio Payments Bank",
        "PYTM" to "Paytm",
    )
    // Longer names first, so "State Bank of India" isn't read as "Bank of India".
    private val names = listOf(
        "STATE BANK OF INDIA" to "SBI", "UNION BANK OF INDIA" to "Union Bank", "CENTRAL BANK OF INDIA" to "Central Bank of India",
        "INDIAN OVERSEAS BANK" to "Indian Overseas Bank", "PUNJAB NATIONAL BANK" to "PNB", "PUNJAB & SIND" to "Punjab & Sind Bank",
        "PUNJAB AND SIND" to "Punjab & Sind Bank", "BANK OF MAHARASHTRA" to "Bank of Maharashtra", "BANK OF BARODA" to "Bank of Baroda",
        "SOUTH INDIAN BANK" to "South Indian Bank", "BANK OF INDIA" to "Bank of India", "INDIAN BANK" to "Indian Bank",
        "HDFC BANK" to "HDFC Bank", "ICICI" to "ICICI Bank", "AXIS BANK" to "Axis Bank", "KOTAK" to "Kotak", "CANARA BANK" to "Canara Bank",
        "IDFC FIRST" to "IDFC First", "INDUSIND" to "IndusInd", "YES BANK" to "Yes Bank", "UCO BANK" to "UCO Bank", "IDBI" to "IDBI Bank",
        "FEDERAL BANK" to "Federal Bank", "KARNATAKA BANK" to "Karnataka Bank", "KARUR VYSYA" to "Karur Vysya Bank",
        "TAMILNAD MERCANTILE" to "TMB", "CITY UNION BANK" to "City Union Bank", "DHANLAXMI" to "Dhanlaxmi Bank", "SARASWAT" to "Saraswat Bank",
        "JAMMU AND KASHMIR BANK" to "J&K Bank", "J&K BANK" to "J&K Bank", "RBL BANK" to "RBL Bank", "STANDARD CHARTERED" to "Standard Chartered",
        "DBS BANK" to "DBS Bank", "HSBC" to "HSBC", "CITIBANK" to "Citibank", "AU SMALL FINANCE" to "AU Small Finance Bank",
        "EQUITAS" to "Equitas", "UJJIVAN" to "Ujjivan", "JANA SMALL" to "Jana Bank", "BANDHAN" to "Bandhan Bank", "SURYODAY" to "Suryoday Bank",
        "ESAF" to "ESAF Bank", "UTKARSH" to "Utkarsh Bank", "AIRTEL PAYMENTS" to "Airtel Payments Bank", "FINO PAYMENTS" to "Fino Payments Bank",
        "NSDL PAYMENTS" to "NSDL Payments Bank", "INDIA POST PAYMENTS" to "India Post Payments Bank", "JIO PAYMENTS" to "Jio Payments Bank",
        "PAYTM PAYMENTS" to "Paytm",
    )
    private val shortNames = listOf("SBI" to "SBI", "PNB" to "PNB", "HDFC" to "HDFC Bank", "AXIS" to "Axis Bank", "BOB" to "Bank of Baroda")

    fun find(headerTexts: List<String>, fileName: String?): String? {
        headerTexts.filter { it.contains("IFSC", true) || it.contains("RTGS", true) || it.contains("NEFT", true) }
            .firstNotNullOfOrNull { t -> ifsc.find(t.uppercase())?.groupValues?.get(1)?.let(ifscBanks::get) }?.let { return it }
        val header = headerTexts.joinToString(" | ").uppercase()
        names.firstOrNull { (n, _) -> Regex("""\b""" + Regex.escape(n) + """\b""").containsMatchIn(header) }?.let { return it.second }
        val file = fileName?.uppercase()?.replace(Regex("""[_\-.]"""), " ") ?: return null
        return (names + shortNames).firstOrNull { (n, _) -> Regex("""\b""" + Regex.escape(n) + """\b""").containsMatchIn(file) }?.second
    }
}

/** Reads payees, UPI references and obvious categories out of statement narrations, whichever bank wrote them. */
object Narration {
    /** What a line is about, as far as the narration says. */
    data class Reading(val payee: String?, val upiRef: String?, val category: String?)

    private val twelveDigits = Regex("""^\d{12}$""")
    private val twelveInside = Regex("""(?<!\d)\d{12}(?!\d)""")
    private val timeInNarration = Regex("""\b([01]\d|2[0-3]):([0-5]\d):([0-5]\d)\b""")
    private val posTime = Regex("""\d{2}:\d{2}:\d{2}\s+(.+)$""")
    private val charges = Regex("""INSTAALERTCHG|INSCHG|ANNUAL\s*FEE|DCCHG|SMS_CHARGES|\bCHG\b|\bCHRG|CHARGES|SMS ALERT|\bAMC\b|MIN BAL""", RegexOption.IGNORE_CASE)
    private val atm = Regex("""^(?:ATW-|NWD-|EAW-|ATM\b|ATM/|CASH WDL|CASH WITHDRAWAL|ATM WDL|CWDR)|\bATM WDL\b|\bATM CASH\b|/ATM/""", RegexOption.IGNORE_CASE)
    private val cashDeposit = Regex("""^(?:CASH DEPOSIT|CASH DEP\b|BY CASH|CDM\b|CASH-?DEP|BNA/CDAR\b)""", RegexOption.IGNORE_CASE)
    private val interest = Regex("""^(?:INTEREST PAID|INT\.?\s?PD|INTEREST CREDIT|CREDIT INTEREST|SB INT|INT\.CR|INTEREST)|\bINT\.?\s?PD\b|SAVINGS? (?:BANK )?INTEREST""", RegexOption.IGNORE_CASE)
    private val ifscLike = Regex("""^[A-Z]{4}0[A-Z0-9]{6}$""")
    private val neftRef = Regex("""^[A-Z]{2,6}[A-Z0-9]{8,}$""")
    private val trailingBank = Regex("""^(?:HDFC|SBI|ICICI|AXIS|KOTAK|BOB|PNB|YES|IDFC)\s*[A-Z]?$""", RegexOption.IGNORE_CASE)
    private val noise = setOf(
        "UPI", "DR", "CR", "P2A", "P2M", "P2P", "PAY", "PAYMENT", "SENT", "RECEIVED", "COLLECT", "IMPS", "NEFT", "RTGS", "MMT",
        "UPIINTENT", "UPI INTENT", "NA", "NO REMARKS", "REMARKS", "INB", "MOB", "MB", "IB", "TO", "BY", "FROM", "TRANSFER",
        "REV", "REVERSAL", "REFUND", "AUTOPAY", "MANDATE", "NULL", "PRCR", "ACHDR", "CMS", "BNA", "CDAR", "SWT",
    )
    private val bankish = Regex("""\bBANK\b|\bBANK OF\b|^STATE BANK|^(?:SBIN|HDFC|ICIC|UTIB|KKBK|YESB|PUNB|BARB|CNRB|UBIN|IDFB|INDB|PYTM|AIRP|FDRL|IBKL|BKID|PAYTM|YBL|AXL|IBL|OKAXIS|OKSBI|OKICICI|OKHDFCBANK)$""")

    /** Exact time of day embedded in a narration ("UPI/ref/15:24:27/UPI/...", "BNA/CDAR/.../19:00:56/SWT"), or null. */
    fun timeOf(narration: String): java.time.LocalTime? = timeInNarration.find(narration)?.let { m ->
        runCatching { java.time.LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }.getOrNull()
    }

    fun read(line: StatementLine, holder: String?, bank: String? = null): Reading {
        val n = line.narration
        val parts = n.split('-').map { it.trim() }
        val slashTokens = n.split('/').map { it.trim().trim('-', ' ') }.filter { it.isNotEmpty() }
        val upper = n.uppercase()
        val bankLabel = bank ?: BankStatement.UNKNOWN_BANK
        val r = when {
            upper.startsWith("UPI-") -> {
                // HDFC: UPI-NAME-upi@id-IFSC-REFERENCE-NOTE; autopays put AUTOPAY before the name.
                val vpaAt = parts.indexOfFirst { '@' in it }
                val name = (if (vpaAt > 1) parts.subList(1, vpaAt) else parts.drop(1).take(1))
                    .filterNot { it.equals("AUTOPAY", true) }.joinToString("-").ifBlank { null }
                val ref = parts.firstOrNull { twelveDigits.matches(it) } ?: line.ref?.takeIf { twelveDigits.matches(it) }
                Reading(name, ref, null)
            }
            // Bank of Baroda: UPI/<12-digit-ref>/<HH:MM:SS>/UPI/<payee_or_vpa>[/<remark>]
            slashTokens.size >= 5 && slashTokens[0].equals("UPI", true) && twelveDigits.matches(slashTokens[1]) && slashTokens[3].equals("UPI", true) -> {
                val payee = slashTokens[4].ifBlank { null }
                val remark = slashTokens.drop(5).joinToString(" ").trim()
                val hint = if (line.type == TxnType.DEBIT && !isHolder(payee, holder)) Categorizer.ruleCategory(remark) else null
                Reading(payee, slashTokens[1], hint)
            }
            // Bank of Baroda card/POS: PRCR/<MERCHANT>/<CITY_OR_PHONE>
            upper.startsWith("PRCR/") -> Reading(slashTokens.getOrNull(1)?.ifBlank { null }, null, null)
            // Bank of Baroda ACH debit: ACHDR/<UMRN_OR_REF>/...
            upper.startsWith("ACHDR/") -> Reading("ACH auto-debit", slashTokens.lastOrNull { twelveDigits.matches(it) }, null)
            // Bank of Baroda CMS collection: CMS/<PAYEE>/<REF>
            upper.startsWith("CMS/") -> Reading(slashTokens.getOrNull(1)?.ifBlank { null }, null, null)
            atm.containsMatchIn(n) && line.type == TxnType.DEBIT -> Reading("ATM withdrawal", null, Categorizer.CASH)
            cashDeposit.containsMatchIn(n) && line.type == TxnType.CREDIT -> Reading("Cash deposit", null, Categorizer.SELF)
            interest.containsMatchIn(n) && line.type == TxnType.CREDIT -> Reading("$bankLabel interest", null, Categorizer.INCOME)
            upper.startsWith("ACH D") -> Reading(parts.getOrNull(1)?.ifBlank { null }, null, null)
            upper.startsWith("ACH C") -> Reading(null, null, null)
            upper.startsWith("IMPS-") -> Reading(parts.getOrNull(2)?.ifBlank { null }, parts.getOrNull(1)?.takeIf { twelveDigits.matches(it) }, null)
            upper.startsWith("NEFT") && '/' !in n -> {
                // HDFC: NEFT CR-IFSC-BANK-NAME-REF; BoB: NEFT-REF-NAME[-BANK]
                val candidate = if (parts.size >= 5 && ifscLike.matches(parts[1].uppercase())) {
                    parts.getOrNull(3)
                } else {
                    parts.drop(1).firstOrNull { p ->
                        p.isNotBlank() && !ifscLike.matches(p.uppercase()) && !neftRef.matches(p.uppercase()) && !trailingBank.matches(p)
                    }
                }
                Reading(candidate?.ifBlank { null }, null, null)
            }
            upper.startsWith("POS ") -> Reading(posTime.find(n)?.groupValues?.get(1)?.trim(), null, null)
            // A UPI payment's remark or payee may mention charges; the bank's own ones aren't UPI payments.
            !upper.startsWith("UPI/") && charges.containsMatchIn(n) && line.type == TxnType.DEBIT -> Reading("$bankLabel charges", null, "Bills & Recharge")
            upper.startsWith("DEBIT CARD PUR ADJ") -> Reading("Card purchase adjustment", null, null)
            '/' in n -> slashed(n, line)
            " DR - " in upper -> Reading(n.substringBefore(" DR -").trim().ifBlank { null }, null, null)
            parts.size >= 3 && parts[1].equals("TPT", true) -> Reading(parts.last().ifBlank { null }, null, null)
            else -> Reading(null, twelveInside.find(n)?.value ?: line.ref?.takeIf { twelveDigits.matches(it) }, null)
        }
        // A transfer to or from the user's own name is a self transfer.
        return if (r.category == null && isHolder(r.payee, holder)) r.copy(category = Categorizer.SELF) else r
    }

    /**
     * The slash-separated narrations most banks write: "UPI/DR/123456789012/RAVI SHARMA/SBIN/ravi@oksbi/UPI" (SBI),
     * "UPI/RAVI SHARMA/ravi@okaxis/Payment/HDFC BANK/123456789012" (ICICI), "UPI/P2A/123456789012/RAVI/..." (Axis),
     * "MMT/IMPS/123456789012/RAVI SHARMA/..." (IMPS). The reference is the twelve-digit number; the payee is
     * the first part that reads as a name, else the UPI ID.
     */
    private fun slashed(n: String, line: StatementLine): Reading {
        val tokens = n.split('/').map { it.trim().trim('-', ' ') }.filter { it.isNotEmpty() }
        val ref = tokens.firstOrNull { twelveDigits.matches(it) } ?: twelveInside.find(n)?.value ?: line.ref?.takeIf { twelveDigits.matches(it) }
        val vpa = tokens.firstOrNull { '@' in it }
        val name = tokens.firstOrNull { t ->
            val u = t.uppercase()
            '@' !in t && u !in noise && !ifscLike.matches(u) && !bankish.containsMatchIn(u) &&
                t.count(Char::isLetter) >= 3 && t.count(Char::isDigit) <= 2 &&
                !u.contains("TRANSFER") && !u.endsWith("UPI") && !u.startsWith("PAYMENT") && !u.startsWith("PAID") && !u.startsWith("SENT USING")
        }
        val fromVpa = vpa?.substringBefore('@')?.takeIf { v -> v.count(Char::isLetter) >= 3 }
        return Reading(name ?: fromVpa, ref, null)
    }

    /**
     * Whether [name] is the account holder: every word of it matches one of the holder's, allowing for
     * the bank cutting names short ("SHUBHAM VIJAY WAGHMA" for "SHUBHAM VIJAY WAGHMARE").
     */
    internal fun isHolder(name: String?, holder: String?): Boolean {
        val raw = name?.trim() ?: return false
        val own = holder?.uppercase()?.split(Regex("""[^A-Z]+"""))?.filter { it.isNotEmpty() } ?: return false
        val words = raw.uppercase().split(Regex("""[^A-Z]+""")).filter { it.isNotEmpty() }
        if (words.size >= 2) {
            return words.all { w -> own.any { o -> o == w || (w.length >= 4 && o.startsWith(w)) } }
        }
        // A glued VPA handle ("waghmareshubham52-3") counts when it contains the holder's first name and another part.
        val handle = raw.substringBefore('@').uppercase().replace(Regex("""[^A-Z]"""), "")
        val first = own.firstOrNull()?.takeIf { it.length >= 4 } ?: return false
        return handle.contains(first) && own.drop(1).any { it.length >= 4 && handle.contains(it) }
    }
}
