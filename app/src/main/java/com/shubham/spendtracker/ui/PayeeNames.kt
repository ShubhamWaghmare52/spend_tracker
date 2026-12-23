package com.shubham.spendtracker.ui

import com.shubham.spendtracker.parser.Categorizer

/**
 * How a payee reads on screen. Banks send names in capitals, cut short and with company endings
 * ("AIRTEL PAYMENTS BANK LIMI", "L&TFINANCELIMITED"); UPI apps often give only a UPI ID. The stored
 * name is untouched (categories, matching and search use it); the payment's details show it too.
 */
object PayeeNames {
    // Company endings, including ones cut off by the bank's character limit ("LIMI", "LIMITE").
    // LIMITED/LTD may be glued to the name ("FINANCELIMITED"); the short cut-offs need a space before them.
    private val companyEnding = Regex(
        """(?:[\s,.]*\b(?:pvt|private)\.?)?(?:[\s,.]*(?:(?<!un)limited|ltd\.?)|\s+(?:limite|limi|lim))\.?$""",
        RegexOption.IGNORE_CASE,
    )
    private val trailingPrivate = Regex("""[\s,.]+(?:pvt|private)\.?$""", RegexOption.IGNORE_CASE)

    // Card networks write "MERCHANT* PRODUCT"; the star is noise.
    private val star = Regex("""\s*\*\s*""")
    private val spaces = Regex("""\s+""")

    // "L&TFINANCE" → "L&T FINANCE": an ampersand initialism glued to the next word.
    private val gluedInitialism = Regex("""\b([A-Z]&[A-Z])(?=[A-Z]{3,})""")

    // Kept in capitals when the rest of a name is title-cased.
    private val acronyms = setOf(
        "HDFC", "ICICI", "SBI", "LIC", "IRCTC", "BSNL", "UPI", "NPCI", "ATM", "EMI", "BPCL", "HPCL", "IOCL",
        "NACH", "IMPS", "NEFT", "RTGS", "PNB", "BOB", "IDFC", "IDBI", "KFC", "IPO", "OTT", "DTH", "TV", "UK",
        "USA", "IT", "HP", "LG", "ITC", "MRF", "ACT", "JIO", "BHIM", "NSDL", "CDSL", "SIP", "GST", "PVR", "DMART",
    )
    private val upperWords = setOf("AU", "BP", "JK")

    // Lower-case handles: personal UPI IDs ("rahul.k@okaxis") and phone-number ones ("9876543210@ybl").
    private val handleSplit = Regex("""[._\-\d]+""")

    fun display(raw: String?): String? {
        val name = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if ('@' in name && ' ' !in name) return fromUpiId(name)

        var s = name.replace(star, " ").replace(spaces, " ").trim()
        s = gluedInitialism.replace(s) { "${it.groupValues[1]} " }
        // "JASON LIM": a surname, not a cut-off "Limited". Longer names and known shops are companies.
        val surname = s.endsWith(" lim", ignoreCase = true) && s.count { it == ' ' } == 1 &&
            Categorizer.looksLikePerson(s) && Categorizer.ruleCategory(s) == null
        val stripped = (if (surname) s else s.replace(companyEnding, "")).replace(trailingPrivate, "").trim(' ', ',', '.', '-')
        if (stripped.length >= 2) s = stripped
        return if (s.none { it.isLowerCase() } || s.none { it.isUpperCase() }) titleCase(s) else s
    }

    // Payment gateways issue business IDs as "<shop><number>.<gateway>@bank" ("yogabar876531.rzp@rxairtel").
    private val gatewayId = Regex("""^([a-z][a-z0-9]*?)\d*\.(?:rzp|razorpay|payu|eazypay|bd|billdesk|cf|cashfree|ccavenue|bpay)$""")

    // Shops whose IDs are run-together words, so title-casing alone can't read them.
    private val brands = listOf(
        "districtbyzomato" to "District by Zomato", "districtbyzomat" to "District by Zomato",
        "districtmovies" to "District Movies", "zomato" to "Zomato", "swiggy" to "Swiggy", "blinkit" to "Blinkit",
        "zepto" to "Zepto", "bigbasket" to "BigBasket", "playstore" to "Google Play", "googleplay" to "Google Play",
        "dmartavenue" to "DMart", "netflix" to "Netflix", "spotify" to "Spotify", "irctc" to "IRCTC",
        "bookmyshow" to "BookMyShow", "olacabs" to "Ola", "makemytrip" to "MakeMyTrip",
    )

    // A shop name this long, run together, can't be told apart from noise: keep the ID.
    private const val MAX_GLUED_NAME = 14

    private fun business(user: String): String? {
        val base = gatewayId.matchEntire(user)?.groupValues?.get(1) ?: user.takeIf { b -> brands.any { it.first in b } }
            ?: return null
        val letters = base.trimEnd { it.isDigit() }
        brands.firstOrNull { letters.startsWith(it.first) || it.first in letters }?.let { return it.second }
        return if (gatewayId.matches(user) && letters.length in 3..MAX_GLUED_NAME) titleCase(letters) else null
    }

    private fun fromUpiId(vpa: String): String {
        val user = vpa.substringBefore('@').lowercase()
        business(user)?.let { return it }
        if (gatewayId.matches(user)) return vpa
        val digits = user.filter(Char::isDigit)
        if (user.length >= 10 && digits.length == user.length) return "UPI ••${digits.takeLast(4)}"
        val words = user.split(handleSplit).filter { it.isNotEmpty() }
        // Too little to read as a name ("q12345@ybl", "paytmqr2810@paytm"): keep the ID.
        if (words.none { it.length >= 3 } || user.count(Char::isDigit) >= 6) return vpa
        return titleCase(words.joinToString(" "))
    }

    private fun titleCase(s: String): String = s.split(' ').joinToString(" ") { word ->
        val up = word.uppercase()
        when {
            up in acronyms || up in upperWords -> up
            '&' in word -> up // L&T, M&M
            word.length <= 2 && word.all(Char::isLetter) && word.length == word.count { it.isUpperCase() } && word.length > 1 -> up
            else -> word.lowercase().replaceFirstChar(Char::uppercase)
        }
    }
}

/** Shorthand for [PayeeNames.display]. */
fun payeeName(raw: String?): String? = PayeeNames.display(raw)
