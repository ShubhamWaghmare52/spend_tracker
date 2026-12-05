package com.shubham.spendtracker.data

import java.math.BigDecimal
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A friendly nudge for a friend who owes the user, to share in any chat app. */
object Reminder {
    private val upiIdFormat = Regex("""^[A-Za-z0-9._\-]{2,256}@[A-Za-z0-9]{2,64}$""")
    private val day = DateTimeFormatter.ofPattern("d MMM")
    private val rupees = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("en-IN")).apply { maximumFractionDigits = 2 }

    fun isUpiId(id: String) = upiIdFormat.matches(id.trim())

    /** One share: what it was for and when, and how much. */
    data class Owed(val what: String?, val at: Long, val sharePaise: Long)

    fun text(person: String, owed: List<Owed>, upiId: String?, zone: ZoneId = ZoneId.systemDefault()): String {
        val first = person.trim().substringBefore(' ')
        val total = owed.sumOf { it.sharePaise }
        val items = owed.sortedBy { it.at }.joinToString(", ") { o ->
            "${money(o.sharePaise)} for ${o.what ?: "a payment"} (${Instant.ofEpochMilli(o.at).atZone(zone).format(day)})"
        }
        return buildString {
            append("Hi $first, a quick reminder about $items.")
            if (owed.size > 1) append(" That's ${money(total)} in all.")
            val id = upiId?.trim()?.takeIf(::isUpiId)
            if (id != null) {
                append("\n\nYou can pay by UPI to $id, or tap: ")
                append(upiLink(id, total))
            }
            append("\n\nThanks!")
        }
    }

    /** A UPI payment link most UPI apps open with the amount filled in. */
    fun upiLink(upiId: String, amountPaise: Long): String =
        // A valid UPI ID (see isUpiId) has nothing that needs escaping in a URL.
        "upi://pay?pa=${upiId.trim()}&am=${BigDecimal.valueOf(amountPaise, 2).toPlainString()}&cu=INR&tn=Split"

    private fun money(paise: Long): String = rupees.format(paise / 100.0).let { if (paise % 100 == 0L) it.removeSuffix(".00") else it }
}
