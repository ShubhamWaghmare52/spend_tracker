package com.shubham.spendtracker.parser

/**
 * Bank statements cut long UPI IDs short: Bank of Baroda prints about 20 characters, so
 * "gpay-12190447978@okbizaxis" becomes "gpay-12190447978@ok" and "rushikeshkumbhar.r1@okaxis" becomes
 * "rushikeshkumbhar.r1". When exactly one UPI ID the app already knows (from an SMS or a UPI app) starts
 * with the cut-off text, that's the payee, so its name and category carry over.
 */
object TruncatedPayee {
    /** Shorter cut-off text matches too many IDs to be sure of any. */
    private const val MIN_LENGTH = 10

    /** The one full UPI ID in [known] that [payee] is a cut-off start of, or null when none or several fit. */
    fun expand(payee: String?, known: Collection<String>): String? {
        val p = payee?.trim()?.lowercase()?.takeIf { it.length >= MIN_LENGTH } ?: return null
        if (' ' in p) return null
        val fits = known.asSequence()
            .map { it.trim().lowercase() }
            .filter { '@' in it && it.length > p.length && it.startsWith(p) }
            .distinct()
            .take(2)
            .toList()
        if (known.any { it.trim().equals(p, ignoreCase = true) }) return null
        return fits.singleOrNull()
    }
}
