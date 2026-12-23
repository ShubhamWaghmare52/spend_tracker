package com.shubham.spendtracker.parser

import java.time.LocalDate
import java.time.ZoneId

/** A bank telling the user an automatic debit is coming: an autopay, a UPI or e-mandate, or a loan EMI. */
data class ParsedUpcoming(
    val amountPaise: Long,
    val payee: String?,
    /** Start of the day the money is due to leave. */
    val dueAt: Long,
    val accountLast4: String?,
    val sourceApp: String,
    /** When the notice arrived. */
    val noticeAt: Long,
    val rawText: String,
)

/**
 * Reads notices of debits that haven't happened yet. These SMS are skipped as payments (they move no
 * money), but they say what is about to. Formats (from a real phone, values changed):
 * - BOB card autopay: "the payment of Rs. 1999.00 for StreamFlix will be auto debited via Debit Card XX2207 by 06/12/2026"
 * - HDFC e-mandate: "E-Mandate! Rs.1,450.00 will be deducted on 15/10/26, 00:00:00 For ACME HOME LOANS LTD mandate"
 * - BOB UPI mandate: "For upcoming mandate set for 2026-11-09 12:00:00 AM ,your A/C will be debited with 500.00 towards ACME AUTOPAY for the UPI Mandate"
 * - HDFC card autopay: "Alert: INR.1999.00 will be debited on 06/11/2026 from HDFC Bank Card 1234 for StreamFlix ID:Abc"
 * - Loan EMI: "EMI of Rs.4120.0/- for your ACME Finance loan is due on 03-Oct-2026"
 * Bills the user pays by hand and money requests waiting for approval are left out: they may never be debited.
 */
object UpcomingParser {
    private val upcoming = Regex(
        """\bwill be (?:auto(?:matically)?[- ]?)?(?:debited|deducted)\b|\bemi\b.{0,60}?\bis due on\b""",
        RegexOption.IGNORE_CASE,
    )
    private val notAutomatic = Regex(
        """\b(?:requested|request|approv\w*|bill|recharge|plan|overdue|unpaid|failed|declined|unsuccessful|reversed|refund\w*)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val amount = Regex(
        """(?:\b(?:rs|inr)\.?|₹)\s*:?\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)|\bdebited with\s+([0-9][0-9,]*(?:\.[0-9]{1,2})?)""",
        RegexOption.IGNORE_CASE,
    )

    private val isoDate = Regex("""\b(\d{4})-(\d{2})-(\d{2})\b""")
    private val numericDate = Regex("""\b(\d{1,2})[/-](\d{1,2})[/-](\d{4}|\d{2})\b""")
    private val monthDate = Regex("""\b(\d{1,2})[- ]([A-Za-z]{3})[- ](\d{4}|\d{2})\b""")
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    // Payee, most specific first. "For upcoming mandate" (BOB) must not read as a payee called "upcoming".
    private val payees = listOf(
        Regex("""\btowards\s+([A-Za-z0-9][^,;]{0,50}?)\s+for the\b""", RegexOption.IGNORE_CASE),
        Regex("""\bfor your\s+([A-Za-z0-9][^,;]{0,40}?)\s+loan\b""", RegexOption.IGNORE_CASE),
        Regex("""\bfor\s+([A-Za-z0-9][^,;]{0,40}?)\s+will be\b""", RegexOption.IGNORE_CASE),
        Regex("""\bfor\s+([A-Za-z0-9][^,;]{0,40}?)\s+ID\s*:""", RegexOption.IGNORE_CASE),
        Regex("""\bfor\s+(?!upcoming\b)([A-Za-z0-9][^,;]{0,40}?)\s+mandate\b""", RegexOption.IGNORE_CASE),
    )

    // A due date further out than this, or well before the notice, is a misread.
    private const val MAX_AHEAD_DAYS = 45L

    fun parse(sender: String, body: String, timestamp: Long, zone: ZoneId = ZoneId.systemDefault()): ParsedUpcoming? {
        if (!SmsParser.isServiceSender(sender)) return null
        val text = body.replace(Regex("""\s+"""), " ").trim()
        if (!upcoming.containsMatchIn(text) || notAutomatic.containsMatchIn(text)) return null

        val paise = amount.findAll(text).firstNotNullOfOrNull { m ->
            val raw = m.groupValues[1].ifEmpty { m.groupValues[2] }
            raw.replace(",", "").trimEnd('.').toBigDecimalOrNull()?.movePointRight(2)?.toLong()?.takeIf { it > 0 }
        } ?: return null

        val noticeDay = java.time.Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate()
        val due = dueDate(text)?.takeIf { !it.isBefore(noticeDay.minusDays(1)) && !it.isAfter(noticeDay.plusDays(MAX_AHEAD_DAYS)) }
            ?: return null

        return ParsedUpcoming(
            amountPaise = paise,
            payee = payees.firstNotNullOfOrNull { re -> re.find(text)?.groupValues?.get(1)?.let(ParseUtils::cleanParty) },
            dueAt = due.atStartOfDay(zone).toInstant().toEpochMilli(),
            accountLast4 = SmsParser.account.find(text)?.groupValues?.get(1)?.takeLast(4),
            sourceApp = sender.trim(),
            noticeAt = timestamp,
            rawText = body,
        )
    }

    private fun dueDate(text: String): LocalDate? {
        val found = listOfNotNull(
            isoDate.find(text)?.let { m -> m.range.first to date(m.groupValues[1], m.groupValues[2].toInt(), m.groupValues[3]) },
            numericDate.find(text)?.let { m -> m.range.first to date(m.groupValues[3], m.groupValues[2].toInt(), m.groupValues[1]) },
            monthDate.find(text)?.let { m ->
                val month = months.indexOf(m.groupValues[2].lowercase()) + 1
                m.range.first to if (month == 0) null else date(m.groupValues[3], month, m.groupValues[1])
            },
        )
        return found.filter { it.second != null }.minByOrNull { it.first }?.second
    }

    private fun date(year: String, month: Int, day: String): LocalDate? {
        val y = year.toInt().let { if (year.length == 2) 2000 + it else it }
        return runCatching { LocalDate.of(y, month, day.toInt()) }.getOrNull()
    }
}
