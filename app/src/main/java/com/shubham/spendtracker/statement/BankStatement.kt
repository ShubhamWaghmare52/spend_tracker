package com.shubham.spendtracker.statement

import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnType
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter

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
 * A statement's payments and just enough about the account to file them: the bank, the account's last
 * four digits and the holder's name (to recognise transfers to the user's own accounts). Nothing else
 * from the statement's header (address, customer ID, full account number) is kept.
 */
data class BankStatement(
    val bank: String,
    val last4: String?,
    val holder: String?,
    val lines: List<StatementLine>,
) {
    /** What the app records as the payment's source, e.g. "Statement: HDFC Bank". */
    val sourceApp: String get() = SOURCE_PREFIX + bank

    companion object {
        const val SOURCE_PREFIX = "Statement: "
    }
}

class NotAStatement(message: String) : IllegalArgumentException(message)

/**
 * HDFC Bank's net banking statement (.xls): a header with the holder and account, then a table of
 * Date | Narration | Chq./Ref.No. | Value Dt | Withdrawal Amt. | Deposit Amt. | Closing Balance.
 */
object HdfcStatement {
    const val BANK = "HDFC Bank"

    private val date = DateTimeFormatter.ofPattern("dd/MM/yy")
    private val dateCell = Regex("""^\d{2}/\d{2}/\d{2}$""")
    private val accountNo = Regex("""Account\s*No\s*:\s*(\d{6,20})""", RegexOption.IGNORE_CASE)
    private val title = Regex("""^(?:MR|MRS|MS|MISS|DR|M/S)\.?\s+""", RegexOption.IGNORE_CASE)

    fun isHdfc(sheet: XlsSheet): Boolean = (0..minOf(sheet.lastRow, 5)).any { r -> sheet.text(r, 0)?.contains("HDFC BANK", true) == true }

    fun parse(sheet: XlsSheet): BankStatement {
        if (!isHdfc(sheet)) throw NotAStatement("This isn't an HDFC Bank statement")
        val header = (0..sheet.lastRow).firstOrNull { r ->
            sheet.text(r, 0)?.trim().equals("Date", true) && sheet.text(r, 1)?.trim()?.startsWith("Narration", true) == true
        } ?: throw NotAStatement("Couldn't find the list of payments in this statement")

        // Account number and holder sit in the header block above the table.
        val headerTexts = (0 until header).flatMap { r -> (sheet.rows[r]?.keys ?: emptySet()).mapNotNull { c -> sheet.text(r, c) } }
        val last4 = headerTexts.firstNotNullOfOrNull { accountNo.find(it)?.groupValues?.get(1)?.takeLast(4) }
        val holder = (0 until header).firstNotNullOfOrNull { r ->
            sheet.text(r, 0)?.trim()?.takeIf { title.containsMatchIn(it) }?.replace(title, "")?.replace(Regex("""\s+"""), " ")
        }

        val lines = mutableListOf<StatementLine>()
        for (r in header + 1..sheet.lastRow) {
            val d = sheet.text(r, 0)?.trim() ?: continue
            if (!dateCell.matches(d)) {
                // The table ends at its closing row of asterisks; the separator just under the header is skipped.
                if (lines.isNotEmpty() && d.startsWith("*")) break else continue
            }
            val out = sheet.number(r, 4)?.takeIf { it > 0 }
            val inn = sheet.number(r, 5)?.takeIf { it > 0 }
            val amount = out ?: inn ?: continue
            lines += StatementLine(
                date = LocalDate.parse(d, date),
                narration = sheet.text(r, 1)?.trim().orEmpty(),
                ref = sheet.text(r, 2)?.trim()?.trimStart('0')?.ifEmpty { null },
                amountPaise = paise(amount),
                type = if (out != null) TxnType.DEBIT else TxnType.CREDIT,
                balancePaise = sheet.number(r, 6)?.let(::paise),
            )
        }
        if (lines.isEmpty()) throw NotAStatement("This statement has no payments in it")
        return BankStatement(BANK, last4, holder, lines)
    }

    private fun paise(rupees: Double) = BigDecimal.valueOf(rupees).movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).toLong()
}

/** Reads payees, UPI references and obvious categories out of statement narrations. */
object Narration {
    /** What a line is about, as far as the narration says. */
    data class Reading(val payee: String?, val upiRef: String?, val category: String?)

    private val twelveDigits = Regex("""^\d{12}$""")
    private val posTime = Regex("""\d{2}:\d{2}:\d{2}\s+(.+)$""")
    private val charges = Regex("""INSTAALERTCHG|INSCHG|ANNUAL FEE|\bCHG\b|CHARGES""", RegexOption.IGNORE_CASE)

    fun read(line: StatementLine, holder: String?): Reading {
        val n = line.narration
        val parts = n.split('-').map { it.trim() }
        val upper = n.uppercase()
        val r = when {
            upper.startsWith("UPI-") -> {
                // UPI-NAME-upi@id-IFSC-REFERENCE-NOTE; autopays put AUTOPAY before the name.
                val vpaAt = parts.indexOfFirst { '@' in it }
                val name = (if (vpaAt > 1) parts.subList(1, vpaAt) else parts.drop(1).take(1))
                    .filterNot { it.equals("AUTOPAY", true) }.joinToString("-").ifBlank { null }
                val ref = parts.firstOrNull { twelveDigits.matches(it) } ?: line.ref?.takeIf { twelveDigits.matches(it) }
                Reading(name, ref, null)
            }
            upper.startsWith("ACH D") -> Reading(parts.getOrNull(1)?.ifBlank { null }, null, null)
            upper.startsWith("ACH C") -> Reading(null, null, null)
            upper.startsWith("IMPS-") -> Reading(parts.getOrNull(2)?.ifBlank { null }, parts.getOrNull(1)?.takeIf { twelveDigits.matches(it) }, null)
            upper.startsWith("NEFT") -> Reading(parts.getOrNull(3)?.ifBlank { null }, null, null)
            upper.startsWith("POS ") -> Reading(posTime.find(n)?.groupValues?.get(1)?.trim(), null, null)
            upper.startsWith("ATW-") || upper.startsWith("NWD-") || upper.startsWith("EAW-") -> Reading("ATM withdrawal", null, Categorizer.CASH)
            upper.startsWith("CASH DEPOSIT") -> Reading("Cash deposit", null, Categorizer.SELF)
            upper.startsWith("INTEREST PAID") -> Reading("HDFC Bank interest", null, Categorizer.INCOME)
            charges.containsMatchIn(n) -> Reading("HDFC Bank charges", null, "Bills & Recharge")
            upper.startsWith("DEBIT CARD PUR ADJ") -> Reading("Card purchase adjustment", null, null)
            " DR - " in upper -> Reading(n.substringBefore(" DR -").trim().ifBlank { null }, null, null)
            parts.size >= 3 && parts[1].equals("TPT", true) -> Reading(parts.last().ifBlank { null }, null, null)
            else -> Reading(null, null, null)
        }
        // A transfer to or from the user's own name is a self transfer.
        return if (r.category == null && isHolder(r.payee, holder)) r.copy(category = Categorizer.SELF) else r
    }

    /**
     * Whether [name] is the account holder: every word of it matches one of the holder's, allowing for
     * the bank cutting names short ("SHUBHAM VIJAY WAGHMA" for "SHUBHAM VIJAY WAGHMARE").
     */
    internal fun isHolder(name: String?, holder: String?): Boolean {
        val words = name?.uppercase()?.split(Regex("""[^A-Z]+"""))?.filter { it.isNotEmpty() } ?: return false
        val own = holder?.uppercase()?.split(Regex("""[^A-Z]+"""))?.filter { it.isNotEmpty() } ?: return false
        if (words.size < 2) return false
        return words.all { w -> own.any { o -> o == w || (w.length >= 4 && o.startsWith(w)) } }
    }
}
