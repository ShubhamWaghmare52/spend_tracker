package com.shubham.spendtracker.parser

import com.shubham.spendtracker.data.Transaction

object Categorizer {
    const val INCOME = "Income"
    const val TRANSFERS = "Transfers"
    const val OTHER = "Other"
    const val CASH = "Cash"

    /** Money moved between the user's own accounts; excluded from spent/received totals. */
    const val SELF = "Self transfer"

    private val rules: List<Pair<String, List<String>>> = listOf(
        "Food" to listOf("swiggy", "upiswiggy", "zomato", "eatsure", "eatclub", "domino", "pizza", "mcdonald", "kfc", "burger", "starbucks",
            "cafe", "restaurant", "hotel", "chai", "bakery", "bekery", "dhaba", "biryani", "briya", "breakfast", "lunch", "dinner", "snacks",
            "coffee", "haldiram", "tea", "latte", "icecream", "ice cream", "sweet",
            "foods", "food", "oven", "pannakotta", "pannacotta", "yogabar", "thali", "juice", "sandwich",
            "pohe", "momos", "chicken", "chiken", "bhelpuri", "bhellpuri", "wadewale", "misal", "vadapav", "foodmood", "avenuefood"),
        "Groceries" to listOf("blinkit", "zepto", "instamart", "bigbasket", "dmart", "pinedmart", "innovdmart", "jiomart", "grofers", "kirana",
            "reliance fresh", "more retail", "nature", "milk", "dairy", "vegetable", "dudh",
            "supermart", "star bazaar", "starbazaar", "amazonpaygrocery"),
        "Shopping" to listOf("amazon", "flipkart", "myntra", "ajio", "meesho", "nykaa", "tata cliq", "croma",
            "reliance digital", "relianceretail", "decathlon", "ikea", "lifestyle", "landmarkmaxretail", "westside", "zara", "h&m", "zudio", "mrdiy", "mr diy",
            "ekart", "instakart", "xpressbees", "delhivery", "reliance retail", "trends", "furniture"),
        "Travel" to listOf("uber", "ola", "rapido", "irctc", "redbus", "makemytrip", "goibibo", "indigo", "air india",
            "metro", "punemetro", "cleartrip", "ixigo", "fastag", "yatra", "railway", "airport"),
        "Fuel" to listOf("petrol", "petrolpump", "fuel", "hpcl", "bpcl", "indian oil", "iocl", "shell", "nayara"),
        "Bills & Recharge" to listOf("airtel", "jio", "vodafone", "vi prepaid", "vil.payu", "bsnl", "electricity", "mseb", "mahadiscom",
            "bescom", "tata power", "adani", "gas", "broadband", "act fibernet", "recharge", "dth", "tatasky", "bill", "resident.uidai", "myjio", "jiobusiness", "annual fee", "dcchg"),
        "Entertainment" to listOf("netflix", "hotstar", "prime video", "spotify", "bookmyshow", "pvr", "inox",
            "youtube", "sonyliv", "zee5", "steam", "playstation", "district"),
        // Software and AI plans; streaming stays under Entertainment above.
        "Subscriptions" to listOf("anthropic", "claude", "openai", "chatgpt", "google one", "google play", "playstore", "apple.com",
            "icloud", "microsoft", "github", "notion", "canva", "adobe", "linkedin", "zoom.us"),
        "Health" to listOf("pharma", "medical", "chemist", "apollo", "1mg", "netmeds", "pharmeasy", "hospital", "ashwineehospital",
            "clinic", "diagnostic", "lab", "medplus"),
        "Education" to listOf("udemy", "coursera", "byju", "unacademy", "school", "college", "university", "fees"),
        // "CMS/LANDTTW" is L&T's two-wheeler loan collection account.
        "Loans & EMI" to listOf("l&tfinance", "l&t finance", "landt", "landttw", "bajaj fin", "hdb fin", "tvs credit", "home credit",
            "muthoot", "loan", "emi", "lending"),
        "Investments" to listOf("zerodha", "groww", "upstox", "mutual fund", "sip", "indmoney", "kuvera", "coin",
            "mfautopay", "jioblackrock", "kfintech", "iccl", "bsestar"),
        "Rent" to listOf("rent", "nobroker", "housing", "maintenance", "society"),
        // Bike or car: servicing, showroom, registration. After the rules above so fuel and loans keep theirs.
        "Vehicle" to listOf("automotive", "automotives", "automobile", "automobiles", "yamaha", "royal enfield", "hero motocorp",
            "bajaj auto", "tvs motor", "honda motorcycle", "service station", "tyres", "parivahan"),
        "Donations" to listOf("donation", "charity", "church", "ministries", "temple", "gurudwara", "masjid", "devasthan"),
        // Payments for the user's business; nothing names those reliably, so the user files them.
        "Business" to emptyList(),
    )

    val all: List<String> = rules.map { it.first } + listOf(CASH, TRANSFERS, SELF, INCOME, OTHER)

    // VPAs like 9876543210@ybl, 7620174431@pz, rahul.sharma@okaxis (or truncated BoB handles like @ok, @o, @ptys) are usually people.
    private val personVpaLocal = Regex("""^(?:\d{10}|[a-z][a-z0-9._-]*)$""")
    private val merchantQrLocal = Regex("""^(?:q\d{4,}|gpay-|paytmqr|paytm\.s[a-z0-9]{4,}|paytm\.d\d{5,}|amznpl|vyapar\.|bharatpe\.|getepay\.|mswipe\.|mab\.|ezetap\.|pinelabs\.)""")
    private val personalVpaDomain = Regex(
        """^(?:ybl|ibl|axl|paytm|apl|upi|pz|p|o|ok|ok(?:axis|hdfcbank|icici|sbi|hdf|a|i|s)|""" +
            """pt(?:yes|hdfc|axis|sbi|ys|y|yb|ybl)|hdfcba(?:nk)?|ici(?:ci)?|kotakban(?:k)?|""" +
            """barodam(?:pay)?|hsbc|fbl|jsb|superyes|naviaxis|sliceaxis|idfcbank|mahb|timecosm|)$""",
    )

    // Paying the card bill from the bank: the card purchases were already counted when made.
    // Paying the card *bill*: "bill"/"dues" next to the card, or money sent "towards" the card.
    // A bare "payment ... on your credit card at X" is a purchase, so "payment" alone doesn't count.
    private val cardBill = Regex(
        """(credit card|\bcc\b)[^.]{0,30}\b(bill|dues)\b|\b(bill|dues)\b[^.]{0,30}(credit card|\bcc\b)|""" +
            """\btowards\b[^.]{0,40}(credit card|\bcc\b)""",
        RegexOption.IGNORE_CASE,
    )
    // ATM/cash withdrawals: "Withdrawn Rs.500 From HDFC Bank Card x6621 At PUNE BR".
    private val cashWithdrawal = Regex(
        """\bwithdrawn\b.{0,60}?\b(card|atm)\b|\b(atm|cash)\s+(withdrawal|wdl)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val cardSpend = Regex("""\b(spent|purchase|using|used)\b""", RegexOption.IGNORE_CASE)

    /** A bank debit that pays off a credit card bill (counted as moving money, not spending). */
    fun isCardBillPayment(type: TxnType, rawText: String): Boolean =
        type == TxnType.DEBIT && cardBill.containsMatchIn(rawText) && !cardSpend.containsMatchIn(rawText)

    // Amazon Pay's UPI payee for adding money to its wallet is "amazonpaybalanceload@yapl"; other wallets name theirs alike.
    private val walletTopUpPayee = Regex("""balanceload|walletload|wallettopup|walletrecharge|loadwallet|addtowallet""")

    // The wallet's own receipt for a top-up ("Balance added successfully. Rs 491.00 added to Amazon Pay Wallet.").
    private val walletTopUpText = Regex(
        """\bbalance added successfully\b|\badded to (?:your )?(?:amazon pay|paytm|phonepe|mobikwik|freecharge|jio ?money) wallet\b""",
        RegexOption.IGNORE_CASE,
    )
    private val walletBonus = Regex("""\b(cashback|reward\w*|refund\w*|revers\w*|bonus|gift)\b""", RegexOption.IGNORE_CASE)

    /** A bank debit that loads the user's own UPI wallet: money moving to themselves, not spending. */
    fun isWalletTopUpPayee(merchant: String?): Boolean {
        val key = merchantKey(merchant) ?: return false
        return walletTopUpPayee.containsMatchIn(key)
    }

    /** The wallet's receipt for money the user added to it. Cashback and refunds credited to a wallet are real income. */
    fun isWalletTopUpCredit(rawText: String): Boolean =
        walletTopUpText.containsMatchIn(rawText) && !walletBonus.containsMatchIn(rawText)

    /**
     * [ownPayees] are payees already seen in the user's own self transfers; paying one of them again
     * is a self transfer even when the receiving account sends no credit SMS to pair it with.
     */
    fun categorize(type: TxnType, merchant: String?, rawText: String, ownPayees: Collection<String> = emptyList()): String {
        if (type == TxnType.CREDIT) return if (isWalletTopUpCredit(rawText)) SELF else INCOME
        if (isCardBillPayment(type, rawText)) return SELF
        if (isWalletTopUpPayee(merchant)) return SELF
        if (cashWithdrawal.containsMatchIn(rawText)) return CASH
        if (isOwnPayee(merchant, ownPayees)) return SELF
        // Match the payee only; raw SMS text has words like "current" or "bill" that mislead.
        val haystack = merchant?.lowercase() ?: return OTHER
        ruleCategory(haystack)?.let { return it }
        return if (looksLikePerson(merchant)) TRANSFERS else OTHER
    }

    /** Category from merchant/remark keywords alone, or null when nothing matches. */
    fun ruleCategory(text: String?): String? {
        val haystack = text?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        rules.firstOrNull { (_, keys) -> keys.any { keyMatches(it, haystack) } }?.let { return it.first }
        // A UPI ID runs words together ("policepetrolpumpkol"): a long keyword inside one counts, a short one could be anything.
        if (' ' in haystack) return null
        return rules.firstOrNull { (_, keys) -> keys.any { it.length >= GLUED_MIN_KEY && ' ' !in it && it in haystack } }?.first
    }

    private const val GLUED_MIN_KEY = 8

    // Short keys must be whole words ("chai" must not match "CHAITANYA"); longer ones may prefix ("olacabs").
    private fun keyMatches(key: String, haystack: String): Boolean {
        val k = Regex.escape(key.trim())
        val re = if (key.trim().length <= 4) """\b$k\b""" else """\b$k"""
        return Regex(re).containsMatchIn(haystack)
    }

    private val personName = Regex("""^[A-Za-z]+(?: [A-Za-z]+){1,3}$""")
    private val businessWords = setOf(
        "ltd", "limited", "pvt", "private", "llp", "store", "stores", "mart", "enterprise", "enterprises", "trader",
        "traders", "trading", "services", "solutions", "agency", "agencies", "hotel", "cafe", "restaurant", "medical",
        "pharma", "bank", "finance", "payment", "payments", "india", "technologies", "tech", "food", "foods", "super",
        "bazaar", "shop", "shope", "shoppe", "centre", "center", "co", "university", "school", "college", "sweets",
        "auto", "corner", "motors", "garage", "general", "provision", "provisions", "jewellers", "jewelers",
        "electrical", "electricals", "hardware", "mobile", "mobiles", "collection", "emporium", "works", "industries",
        "trust", "ministries", "bhandar", "kendra", "seva", "studio", "salon", "br", "branch", "agro", "movies",
        "stall", "hub", "king", "fund", "welfare", "mahila", "sahakari",
    )

    // "M S SHEETAL FOODS", "M/S ANKIT …": Messrs, i.e. a firm.
    private val messrs = Regex("""^m\s*/?\s*s\b""", RegexOption.IGNORE_CASE)

    /** Whether a payee looks like a person ("RAHUL SHARMA", rahul.s@okaxis) rather than a business. */
    fun looksLikePerson(merchant: String?): Boolean {
        val m = merchant?.trim() ?: return false
        if ('@' in m) {
            val lower = m.lowercase()
            val at = lower.indexOf('@')
            if (at <= 0) return false
            val local = lower.substring(0, at)
            val domain = lower.substring(at + 1)
            if (domain.startsWith("okbiz") || merchantQrLocal.containsMatchIn(local)) return false
            if (ruleCategory(local) != null) return false
            if (businessWords.any { w -> keyMatches(w, local) }) return false
            if (!personalVpaDomain.matches(domain)) return false
            return personVpaLocal.matches(local)
        }
        if (!personName.matches(m) || messrs.containsMatchIn(m)) return false
        val words = m.lowercase().split(' ')
        if (words.any { it in businessWords }) return false
        // Banks cut long payee names short ("SHREE GAJANAN SWEE", "… DUDH KENDR"): a last word that
        // starts a business word is taken as one.
        val last = words.last()
        return last.length < 4 || businessWords.none { it.length > last.length && it.startsWith(last) }
    }

    // A failed UPI payment's reversal reuses the original ref, so it pairs up like a self transfer.
    private val reversal = Regex("""\b(revers\w*|refund\w*)\b""", RegexOption.IGNORE_CASE)

    /**
     * Payees of the user's own self transfers. Only person-like payees count, and reversal pairs are
     * skipped, so a shop or friend whose failed payment was refunded isn't taken for the user.
     */
    fun ownPayees(selfRows: List<Transaction>): List<String> {
        val reversedRefs = selfRows.filter { it.upiRef != null && reversal.containsMatchIn(it.rawText) }.mapNotNull { it.upiRef }.toSet()
        return selfRows.filter { it.upiRef !in reversedRefs && looksLikePerson(it.merchant) }.mapNotNull { it.merchant }.distinct()
    }

    /**
     * Whether [merchant] is one of [ownPayees]. VPAs match across Google Pay's "-2"/"-3" handles for the
     * same user and across banks cutting the handle short ("name-2@okaxi"); names must match exactly.
     */
    fun isOwnPayee(merchant: String?, ownPayees: Collection<String>): Boolean {
        if (merchant == null || ownPayees.isEmpty()) return false
        val vpa = vpaParts(merchant)
        if (vpa == null) {
            val key = merchantKey(merchant) ?: return false
            return ownPayees.any { '@' !in it && merchantKey(it) == key }
        }
        return ownPayees.any { own ->
            val (user, handle) = vpaParts(own) ?: return@any false
            user == vpa.first && (handle.startsWith(vpa.second) || vpa.second.startsWith(handle))
        }
    }

    // "name-2@okaxis" → ("name", "okaxis"). Masked VPAs ("*am52@okaxis") can't be matched.
    private fun vpaParts(vpa: String): Pair<String, String>? {
        val m = vpa.trim().lowercase()
        val at = m.indexOf('@')
        if (at <= 0 || at == m.lastIndex || '*' in m || ' ' in m) return null
        return m.substring(0, at).replace(Regex("""-\d+$"""), "") to m.substring(at + 1)
    }

    // Payment gateways issue shop IDs as "<shop><number>.<gateway>@bank": the shop's name is the part before the number.
    private val gatewayShop = Regex("""^([a-z][a-z0-9]*?)\d*\.(?:rzp|razorpay|payu|eazypay|bd|billdesk|cf|cashfree|ccavenue|bpay)$""")

    // QR-code IDs that name no shop: phone-number-like or terminal numbers issued by a payment app or POS machine.
    private val anonymousShopLocal = Regex(
        """^(?:q\d{4,}|gpay-\d+|paytmqr[a-z0-9]+|paytm\.s[a-z0-9]{4,}|vyapar\.\d+|bharatpe\.[a-z0-9]+|getepay\.[a-z0-9]+|""" +
            """mswipe\.\d+|mab\.\d+|ezetap\.\d+|pinelabs\.\d+|boim-\d+|sbipmopad\.[a-z0-9.-]+)$""",
    )

    /** Whether [merchant] is a shop's QR-code UPI ID that says nothing about the shop ("q123456789@ybl"). */
    fun isAnonymousShop(merchant: String?): Boolean {
        val m = merchant?.trim()?.lowercase() ?: return false
        if (' ' in m) return false
        // Bank statements print these IDs without the "@bank" part.
        val at = m.indexOf('@')
        return anonymousShopLocal.matches(if (at > 0) m.substring(0, at) else m)
    }

    /**
     * What identifies one payee for sorting: like [merchantKey], but a gateway shop ID ("yogabar876531.rzp@rxairtel")
     * is keyed by its shop name, so it joins the same shop's other spellings.
     */
    fun payeeKey(merchant: String?): String? {
        val m = merchant?.trim()?.lowercase()
        val shop = m?.takeIf { '@' in it && ' ' !in it }?.substringBefore('@')?.let { gatewayShop.matchEntire(it)?.groupValues?.get(1) }
        return merchantKey(shop ?: merchant)
    }

    /** Banks cut long names short, so a key this long that starts another is the same payee, cut off. */
    private const val MIN_CUT_OFF_KEY = 7

    /**
     * Maps each payee key to the one it stands for: a key that is the start of a longer one is that payee cut short
     * ("msankit" and "msankitsajwanmin" are "msankitsajwanministri…"). Keys that start no other stay as they are.
     */
    fun clusterKeys(keys: Collection<String>): Map<String, String> {
        val sorted = keys.distinct().sortedByDescending { it.length }
        return keys.distinct().associateWith { key ->
            if (key.length < MIN_CUT_OFF_KEY || '@' in key) key
            else sorted.firstOrNull { it.length > key.length && '@' !in it && it.startsWith(key) } ?: key
        }
    }

    /** Key used to remember a user's category choice for a merchant. */
    fun merchantKey(merchant: String?): String? =
        merchant?.lowercase()?.replace(Regex("""[^a-z0-9@]"""), "")?.takeIf { it.length >= 2 }
}
