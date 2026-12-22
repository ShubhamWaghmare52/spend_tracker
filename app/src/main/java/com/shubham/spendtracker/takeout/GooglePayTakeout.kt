package com.shubham.spendtracker.takeout

import com.shubham.spendtracker.parser.TxnType
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.zip.ZipInputStream

/**
 * Reads Google Pay's payment history from a Google Takeout export: the .zip as Google sends it, or the
 * My Activity HTML/JSON or Transactions CSV file inside it. Supports English, Hindi and Marathi Takeout
 * exports, including Devanagari digits and localized dates.
 *
 * Only completed payments in or out with an amount are read; failed, cancelled and pending ones are left out.
 * Exports from 2026 carry no UPI reference, but one is picked up when an entry has it.
 */
object GooglePayTakeout {
    /** One Google Pay payment. [name] is who Google Pay says it was paid to or received from, if it says. */
    data class Entry(
        val timestamp: Long,
        val amountPaise: Long,
        val type: TxnType,
        val name: String?,
        val accountLast4: String?,
        val upiRef: String?,
    )

    private val IST: ZoneId = ZoneId.of("Asia/Kolkata")

    /** A file bigger than this unpacked isn't Google Pay's activity (years of it are a few megabytes). */
    private const val MAX_FILE_BYTES = 64L * 1024 * 1024

    /**
     * Every Google Pay payment in [bytes], oldest first. Throws [IllegalArgumentException] with a short
     * message for the user when the file has no Google Pay activity.
     */
    fun read(bytes: ByteArray, fileName: String?): List<Entry> = read(ByteArrayInputStream(bytes), fileName)

    /**
     * Streams a Google Takeout `.zip`, HTML or JSON file without buffering the whole archive in memory.
     * Throws [IllegalArgumentException] with a short message for the user when the file has no Google Pay activity.
     */
    fun read(input: InputStream, fileName: String?): List<Entry> {
        val stream = BufferedInputStream(input)
        stream.mark(4)
        val header = ByteArray(4)
        var read = 0
        while (read < header.size) {
            val k = stream.read(header, read, header.size - read)
            if (k < 0) break
            read += k
        }
        stream.reset()
        val isZip = read >= 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()
        val entries = if (isZip) {
            readZip(stream)
        } else {
            val data = stream.readBounded()
                ?: throw IllegalArgumentException("That file is too large to be Google Pay activity")
            parse(String(data, Charsets.UTF_8), fileName)
        }
        if (entries == null) throw IllegalArgumentException("No Google Pay activity in that file")
        return entries.sortedBy { it.timestamp }
    }

    private fun readZip(stream: InputStream): List<Entry>? {
        var activity: MutableList<Entry>? = null
        var csv: MutableList<Entry>? = null
        ZipInputStream(stream).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val path = e.name.replace('\\', '/').lowercase()
                if (e.isDirectory || !isActivityFile(path)) continue
                val data = zip.readBounded() ?: continue
                val parsed = parse(String(data, Charsets.UTF_8), path) ?: continue
                if (path.endsWith(".csv")) {
                    (csv ?: mutableListOf<Entry>().also { csv = it }).addAll(parsed)
                } else {
                    (activity ?: mutableListOf<Entry>().also { activity = it }).addAll(parsed)
                }
            }
        }
        // An export can carry both My Activity and a transactions CSV for the same payments: use one, not both.
        return activity?.takeIf { it.isNotEmpty() } ?: csv ?: activity
    }

    /** "Takeout/Google Pay/My Activity/My Activity.html", Transactions CSV, or Google Pay's page of a whole My Activity export. */
    private fun isActivityFile(path: String): Boolean {
        val name = path.substringAfterLast('/')
        val compact = path.replace(" ", "")
        val gpay = "googlepay" in compact || "gpay" in compact || "गूगलपे" in compact || "गुगलपे" in compact
        if (!gpay) return false
        if (name.endsWith(".csv")) return "transaction" in compact || "history" in compact || "payment" in compact
        if (!(name.endsWith(".html") || name.endsWith(".htm") || name.endsWith(".json"))) return false
        return "myactivity" in compact || "activity" in compact
    }

    private fun InputStream.readBounded(): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_FILE_BYTES) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Null when [text] isn't a recognised Google Pay Takeout HTML, JSON or CSV file. */
    fun parse(text: String, fileName: String? = null): List<Entry>? {
        val body = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        val lowerName = fileName?.lowercase()
        val json = lowerName?.endsWith(".json") == true || body.startsWith("[") || body.startsWith("{")
        if (json) return parseJson(body)
        if (lowerName?.endsWith(".csv") == true || looksLikeCsv(body)) return parseCsv(body)
        return parseHtml(body)
    }

    // ---- HTML -------------------------------------------------------------------------------------------

    private fun cellRegex(cls: String) =
        Regex("""<(div|p)\s+class="[^"]*${Regex.escape(cls)}[^"]*"[^>]*>(.*?)</\1>""", RegexOption.DOT_MATCHES_ALL)

    private val outerCell = Regex("""<div class="[^"]*\bouter-cell\b""")
    private val titleCell = cellRegex("mdl-typography--title")
    private val bodyCell = cellRegex("mdl-typography--body-1")
    private val captionCell = cellRegex("mdl-typography--caption")
    private val brTag = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val htmlTag = Regex("<[^>]+>")
    private val htmlEntity = Regex("""&#(x?)([0-9a-fA-F]+);""")

    private fun parseHtml(html: String): List<Entry>? {
        if (!outerCell.containsMatchIn(html)) return null
        return html.split(outerCell).drop(1).mapNotNull { chunk ->
            val product = lines(titleCell.find(chunk)?.groupValues?.get(2).orEmpty()).firstOrNull()
            if (product != null && !isGooglePay(product)) return@mapNotNull null
            val body = lines(bodyCell.find(chunk)?.groupValues?.get(2).orEmpty())
            val caption = lines(captionCell.find(chunk)?.groupValues?.get(2).orEmpty())
            val time = body.firstNotNullOfOrNull(::parseTime) ?: return@mapNotNull null
            entry(body.filter { parseTime(it) == null }, caption, time)
        }
    }

    private fun lines(fragment: String): List<String> =
        unescape(fragment.replace(brTag, "\n").replace(htmlTag, ""))
            .split('\n').map(::clean).filter { it.isNotEmpty() }

    private fun unescape(s: String): String =
        s.replace(htmlEntity) { m ->
            val code = m.groupValues[2].toIntOrNull(if (m.groupValues[1].isEmpty()) 10 else 16)
            code?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) } ?: m.value
        }
            .replace("&emsp;", " ").replace("&nbsp;", " ").replace("&quot;", "\"").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    // ---- JSON -------------------------------------------------------------------------------------------

    private fun parseJson(text: String): List<Entry>? {
        val stripped = text.removePrefix(")]}'").trim()
        val items: JSONArray = runCatching { JSONArray(stripped) }.getOrNull()
            ?: runCatching { JSONObject(stripped).let { o -> o.keys().asSequence().mapNotNull { o.optJSONArray(it) }.firstOrNull() } }.getOrNull()
            ?: return null
        return (0 until items.length()).mapNotNull { i ->
            val item = items.optJSONObject(i) ?: return@mapNotNull null
            val products = item.optJSONArray("products")?.let { a -> (0 until a.length()).map { a.optString(it) } }
                ?: listOfNotNull(item.optString("header").takeIf { it.isNotEmpty() })
            if (products.isNotEmpty() && products.none(::isGooglePay)) return@mapNotNull null
            val time = runCatching { Instant.parse(item.optString("time")).toEpochMilli() }.getOrNull()
                ?: parseTime(item.optString("time")) ?: return@mapNotNull null
            val title = listOf(clean(item.optString("title"))) + names(item.optJSONArray("subtitles"))
            entry(title.filter { it.isNotEmpty() }, listOf("Details:") + names(item.optJSONArray("details")), time)
        }
    }

    private fun names(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name")?.let(::clean) }.filter { it.isNotEmpty() }

    private fun isGooglePay(product: String) =
        product.lowercase().replace(" ", "").let {
            "googlepay" in it || "gpay" in it || "गूगलपे" in it || "गुगलपे" in it
        }

    // ---- CSV --------------------------------------------------------------------------------------------

    private fun looksLikeCsv(body: String): Boolean {
        if (outerCell.containsMatchIn(body) || body.startsWith("<")) return false
        val firstLine = body.lineSequence().firstOrNull { it.isNotBlank() } ?: return false
        return ',' in firstLine && (firstLine.contains("amount", ignoreCase = true) || firstLine.contains("time", ignoreCase = true))
    }

    private fun parseCsv(text: String): List<Entry>? {
        val rows = parseCsvRows(text).filter { r -> r.any { it.isNotBlank() } }
        if (rows.size < 2) return null
        val headers = rows.first().map { clean(it).lowercase() }
        // Short names must match a whole header: "to" is inside "total", "ref" inside "preferred".
        fun col(vararg names: String): Int? = headers.indexOfFirst { h -> names.any { h == it || (it.length > 3 && it in h) } }.takeIf { it >= 0 }

        val timeCol = col("time", "date") ?: return null
        val amountCol = col("amount") ?: return null
        val typeCol = col("transaction type", "type", "direction")
        val statusCol = col("status", "state")
        val partyCol = col("counterparty", "recipient", "merchant", "payee", "to", "description", "title", "details")
        val productCol = col("product")
        val methodCol = col("payment method", "account", "method")
        val refCol = col("upi", "reference", "transaction id", "txn id", "ref")

        return rows.drop(1).mapNotNull { row ->
            val timeRaw = row.getOrNull(timeCol)?.let(::clean) ?: return@mapNotNull null
            val ts = runCatching { Instant.parse(normalizeDigits(timeRaw)).toEpochMilli() }.getOrNull()
                ?: parseTime(timeRaw) ?: return@mapNotNull null
            val product = productCol?.let { row.getOrNull(it) }.orEmpty()
            if (otherGoogleProduct.containsMatchIn(product)) return@mapNotNull null
            val status = statusCol?.let { row.getOrNull(it) }.orEmpty()
            if (status.isNotBlank() && notDone.containsMatchIn(status)) return@mapNotNull null

            val amountRaw = normalizeDigits(row.getOrNull(amountCol).orEmpty())
            val numStr = Regex("""-?\d[\d,]*(?:\.\d{1,2})?""").find(amountRaw)?.value?.replace(",", "") ?: return@mapNotNull null
            val amountVal = numStr.toBigDecimalOrNull() ?: return@mapNotNull null
            val signedPaise = amountVal.movePointRight(2).toLong()
            if (signedPaise == 0L) return@mapNotNull null

            val typeWord = typeCol?.let { row.getOrNull(it) }.orEmpty()
            val partyRaw = partyCol?.let { row.getOrNull(it) }?.let(::clean)?.takeIf { it.isNotEmpty() }
            val type = when {
                receivedWord.containsMatchIn(typeWord) || signedPaise > 0 && typeCol == null && partyRaw?.contains("from", ignoreCase = true) == true -> TxnType.CREDIT
                sentWord.containsMatchIn(typeWord) || signedPaise < 0 -> TxnType.DEBIT
                // The verb, not any "in" or "received" in the payee's name ("Paid ₹250 to Drive In Cafe").
                else -> if (partyRaw != null && action.find(partyRaw)?.groupValues?.get(1).equals("received", ignoreCase = true)) TxnType.CREDIT else TxnType.DEBIT
            }
            val name = partyRaw?.let { raw ->
                // Description column may hold a full phrase ("Paid ₹250 to Swiggy") or just the payee ("Swiggy").
                entry(listOf(raw), emptyList(), ts)?.name ?: partyPhrase.find(raw)?.groupValues?.get(1)?.let(::clean)?.takeIf { it.isNotEmpty() }
                    ?: raw.takeUnless(::isGenericDescription)
            }
            val method = methodCol?.let { row.getOrNull(it) }
            val last4 = method?.let { Regex("""(\d{4})\D*$""").find(normalizeDigits(it))?.groupValues?.get(1) }
            val ref = refCol?.let { row.getOrNull(it) }?.let(::normalizeDigits)?.let { Regex("""\b(\d{12})\b""").find(it)?.groupValues?.get(1) }
            Entry(ts, kotlin.math.abs(signedPaise), type, name, last4, ref)
        }
    }

    // A description like "Bill payment" says what happened, not who was paid, so it must not name anyone.
    // Play, YouTube and other Google purchases can sit in the same file; they are not UPI payments.
    private val otherGoogleProduct = Regex("""\b(play|youtube|google one|store|workspace|cloud|ads|fi)\b""", RegexOption.IGNORE_CASE)

    private val genericWords = setOf(
        "payment", "payments", "transaction", "transactions", "transfer", "transfers", "bill", "bills", "recharge", "upi",
        "money", "paid", "sent", "received", "refund", "refunds", "cashback", "reward", "rewards", "wallet", "balance",
        "to", "from", "for", "of", "via", "on", "online", "mobile", "the", "a",
    )

    /** True when every word only says what happened ("Bill payment"); "Airtel Payments Bank" still names someone. */
    private fun isGenericDescription(text: String) =
        text.lowercase().split(Regex("[^a-z]+")).filter { it.isNotEmpty() }.all { it in genericWords }

    // "Paid to Chai Point", "Received from Raj": the words before the name are not part of it.
    private val partyPhrase = Regex("""^(?:paid|sent|received|payment|money)?\s*(?:to|from|for)\s+(.+)$""", RegexOption.IGNORE_CASE)

    private fun parseCsvRows(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> { field.append('"'); i++ }
                quoted && c == '"' -> quoted = false
                quoted -> field.append(c)
                c == '"' -> quoted = true
                c == ',' -> { row.add(field.toString()); field.clear() }
                c == '\n' || c == '\r' -> {
                    if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    row.add(field.toString()); field.clear()
                    rows.add(row); row = mutableListOf()
                }
                else -> field.append(c)
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) { row.add(field.toString()); rows.add(row) }
        return rows
    }

    // ---- one entry --------------------------------------------------------------------------------------

    // "Paid ₹1,250.00 to Swiggy using Bank Account XXXXXX1234", "Received ₹500.00 from Raj", "Sent ₹20.00"
    private val action = Regex(
        """\b(paid|sent|received)\s+(?:₹|rs\.?|inr)\s*([\d,]+(?:\.\d{1,2})?)(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    // Hindi / Marathi: "Swiggy को ₹250.00 का भुगतान किया", "Raj से ₹500.00 मिले", "Swiggy ला ₹250.00 दिले", "Raj कडून ₹500.00 मिळाले"
    private val indicAction = Regex(
        """^(?:.*?उपयोग करके|.*?वापरून)?\s*(.+?)\s+(को|से|ला|कडून)\s+(?:₹|rs\.?|inr)\s*([\d,]+(?:\.\d{1,2})?)(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val indicBareAction = Regex(
        """(?:₹|rs\.?|inr)\s*([\d,]+(?:\.\d{1,2})?)\s+(?:का भुगतान किया|भुगतान किया|भेजे|प्राप्त हुए|मिले|दिले|पाठवले|मिळाले|प्राप्त झाले)""",
        RegexOption.IGNORE_CASE,
    )
    private val indicUsing = Regex("""^(?:बैंक\s+खाते|बँक\s+खाते|bank\s+account)\s+\S+\s+(?:का\s+उपयोग\s+करके|वापरून)\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val using = Regex("""\s+using\s+(.+?)\s*$""", RegexOption.IGNORE_CASE)
    private val party = Regex("""^\s*(?:to|from|for)\s+(.+?)\s*$""", RegexOption.IGNORE_CASE)
    private val upiRef = Regex("""\bUPI\b[^\d\n]{0,30}?(\d{12})\b""", RegexOption.IGNORE_CASE)
    private val notDone = Regex(
        """\b(failed|failure|cancel+ed|declined|pending|expired|reversed|refunded|in progress)\b|विफल|असफल|अयशस्वी|रद्द|प्रलंबित|लंबित|कालबाह्य|परतावा""",
        RegexOption.IGNORE_CASE,
    )
    private val receivedWord = Regex("""\b(received|credit(?:ed)?|in)\b|प्राप्त|मिले|मिळाले""", RegexOption.IGNORE_CASE)
    private val sentWord = Regex("""\b(paid|sent|debit(?:ed)?|out)\b""", RegexOption.IGNORE_CASE)

    private fun entry(lines: List<String>, caption: List<String>, timestamp: Long): Entry? {
        val status = caption.dropWhile {
            val l = it.lowercase()
            !l.startsWith("details") && !l.startsWith("विवरण") && !l.startsWith("तपशील")
        }.joinToString(" ")
        if (notDone.containsMatchIn(status)) return null

        val normLines = lines.map(::normalizeDigits)
        val joined = (normLines + caption.map(::normalizeDigits)).joinToString("\n")
        val ref = upiRef.find(joined)?.groupValues?.get(1)

        normLines.firstNotNullOfOrNull { action.find(it) }?.let { m ->
            val amountPaise = m.groupValues[2].replace(",", "").toBigDecimalOrNull()?.movePointRight(2)?.toLong() ?: return null
            if (amountPaise <= 0) return null
            var rest = m.groupValues[3]
            var method: String? = null
            using.find(rest)?.let { method = it.groupValues[1]; rest = rest.substring(0, it.range.first) }
            val name = party.find(rest)?.groupValues?.get(1)?.let(::clean)?.takeIf { it.isNotEmpty() }
            val last4 = method?.takeIf { it.contains("account", ignoreCase = true) || it.contains("bank", ignoreCase = true) }
                ?.let { Regex("""(\d{4})\D*$""").find(it)?.groupValues?.get(1) }
            return Entry(
                timestamp = timestamp,
                amountPaise = amountPaise,
                type = if (m.groupValues[1].equals("received", ignoreCase = true)) TxnType.CREDIT else TxnType.DEBIT,
                name = name,
                accountLast4 = last4,
                upiRef = ref,
            )
        }

        // Localized Hindi / Marathi action phrasing.
        for (line in normLines) {
            val cleanedLine = indicUsing.find(line)?.let { it.groupValues[1] } ?: line
            val m = indicAction.find(cleanedLine)
            if (m != null) {
                val amountPaise = m.groupValues[3].replace(",", "").toBigDecimalOrNull()?.movePointRight(2)?.toLong() ?: continue
                if (amountPaise <= 0) continue
                val post = m.groupValues[2]
                val isCredit = post == "से" || post == "कडून" || receivedWord.containsMatchIn(m.groupValues[4])
                val rawName = clean(m.groupValues[1]).takeIf { it.isNotEmpty() }
                val last4 = Regex("""(\d{4})""").find(line)?.groupValues?.get(1)?.takeIf { "खाते" in line || "account" in line.lowercase() }
                return Entry(timestamp, amountPaise, if (isCredit) TxnType.CREDIT else TxnType.DEBIT, rawName, last4, ref)
            }
            val bare = indicBareAction.find(cleanedLine) ?: continue
            val amountPaise = bare.groupValues[1].replace(",", "").toBigDecimalOrNull()?.movePointRight(2)?.toLong() ?: continue
            if (amountPaise <= 0) continue
            val isCredit = receivedWord.containsMatchIn(bare.value)
            val last4 = Regex("""(\d{4})""").find(line)?.groupValues?.get(1)?.takeIf { "खाते" in line || "account" in line.lowercase() }
            return Entry(timestamp, amountPaise, if (isCredit) TxnType.CREDIT else TxnType.DEBIT, null, last4, ref)
        }
        return null
    }

    private fun clean(s: String) = s.replace(Regex("""[\s     ]+"""), " ").trim()

    private fun normalizeDigits(s: String): String {
        if (s.none { it in '\u0966'..'\u096F' }) return s
        val sb = StringBuilder(s.length)
        for (c in s) {
            sb.append(if (c in '\u0966'..'\u096F') ('0' + (c - '\u0966')) else c)
        }
        return sb.toString()
    }

    // ---- times ------------------------------------------------------------------------------------------

    private val months = mapOf(
        // English
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5, "jun" to 6,
        "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
        // Hindi (Devanagari full + Takeout short prefixes)
        "जनवरी" to 1, "जन" to 1,
        "फ़रवरी" to 2, "फरवरी" to 2, "फ़र" to 2, "फर" to 2,
        "मार्च" to 3, "मार" to 3,
        "अप्रैल" to 4, "अप्रै" to 4,
        "मई" to 5,
        "जून" to 6,
        "जुलाई" to 7, "जुल" to 7,
        "अगस्त" to 8, "अग" to 8,
        "सितंबर" to 9, "सितम्बर" to 9, "सित" to 9, "सितं" to 9,
        "अक्तूबर" to 10, "अक्टूबर" to 10, "अक्टू" to 10, "अक्तू" to 10,
        "नवंबर" to 11, "नवम्बर" to 11, "नव" to 11, "नवं" to 11,
        "दिसंबर" to 12, "दिसम्बर" to 12, "दिस" to 12, "दिसं" to 12,
        // Marathi (Devanagari full + Takeout short prefixes)
        "जानेवारी" to 1, "जाने" to 1,
        "फेब्रुवारी" to 2, "फेब्रु" to 2,
        "एप्रिल" to 4, "एप्रि" to 4,
        "मे" to 5,
        "जुलै" to 7,
        "ऑगस्ट" to 8, "ऑग" to 8,
        "सप्टेंबर" to 9, "सप्टें" to 9,
        "ऑक्टोबर" to 10, "ऑक्टो" to 10,
        "नोव्हेंबर" to 11, "नोव्हें" to 11,
        "डिसेंबर" to 12, "डिसें" to 12,
    )
    // "12 Nov 2025, 19:45:12 IST", "12 नवंबर 2025, अपराह्न 7:45:12 IST", "१२ नोव्हेंबर २०२५, संध्याकाळी ७:४५:१२ भा.मा.वे."
    private val dayFirst = Regex("""^(\d{1,2})\s+([^\s\d.,/:-]+)[.\u0970]?,?\s+(\d{4})(?:,?\s*(?:को|रोजी|ला))?,?\s+(.+)$""")
    // "Nov 12, 2025, 7:45:12 PM IST"
    private val monthFirst = Regex("""^([^\s\d.,/:-]+)[.\u0970]?\s+(\d{1,2}),?\s+(\d{4}),?\s+(.+)$""")
    // "2025-11-12 19:45:12 IST", "2025-11-12T19:45:12+05:30"
    private val isoLike = Regex("""^(\d{4})-(\d{1,2})-(\d{1,2})[T\s](\d{1,2}:\d{2}(?::\d{2})?(?:\.\d+)?)\s*(.*)$""")
    // "12/11/2025, 19:45:12 IST" (day-first, Indian Takeout CSV/HTML)
    private val slashDate = Regex("""^(\d{1,2})/(\d{1,2})/(\d{4}),?\s+(.+)$""")
    private val clock = Regex(
        """^(?:(पूर्वाह्न|अपराह्न|सकाळी|दुपारी|संध्याकाळी|रात्री)\s+)?(\d{1,2}):(\d{2})(?::(\d{2}))?(?:\.\d+)?\s*(पूर्वाह्न|अपराह्न|सकाळी|दुपारी|संध्याकाळी|रात्री|[AaPp]\.?[Mm]\.?)?\s*(.*)$""",
    )

    /** A My Activity time line as epoch millis, or null when [line] isn't one. Times with no zone are IST. */
    fun parseTime(line: String): Long? {
        val s = normalizeDigits(clean(line))
        isoLike.find(s)?.let { m ->
            val y = m.groupValues[1].toInt()
            val mo = m.groupValues[2].toInt()
            val d = m.groupValues[3].toInt()
            return buildEpoch(d, mo, y, "${m.groupValues[4]} ${m.groupValues[5]}")
        }
        slashDate.find(s)?.let { m ->
            val d = m.groupValues[1].toInt()
            val mo = m.groupValues[2].toInt()
            val y = m.groupValues[3].toInt()
            return buildEpoch(d, mo, y, m.groupValues[4])
        }
        val parts = dayFirst.find(s)?.groupValues?.drop(1)
            ?: monthFirst.find(s)?.groupValues?.drop(1)?.let { (mon, d, y, r) -> listOf(d, mon, y, r) }
            ?: return null
        val (day, monthName, year, rest) = parts
        val month = resolveMonth(monthName) ?: return null
        return buildEpoch(day.toInt(), month, year.toInt(), rest)
    }

    private fun resolveMonth(raw: String): Int? {
        val cleanName = raw.trimEnd('.', '॰').lowercase()
        return months[cleanName] ?: months[cleanName.take(3)]
    }

    private fun buildEpoch(day: Int, month: Int, year: Int, rest: String): Long? {
        val c = clock.find(rest.trim()) ?: return null
        var hour = c.groupValues[2].toInt()
        val minute = c.groupValues[3].toInt()
        val second = c.groupValues[4].toIntOrNull() ?: 0
        val marker = (c.groupValues[1].ifEmpty { c.groupValues[5] }).lowercase().replace(".", "")
        val isPm = marker == "pm" || marker == "अपराह्न" || marker == "दुपारी" || marker == "संध्याकाळी"
        val isAm = marker == "am" || marker == "पूर्वाह्न" || marker == "सकाळी"
        if (isPm && hour < 12) hour += 12
        if (isAm && hour == 12) hour = 0
        // Marathi "रात्री" (night) spans 8 pm to about 3 am: 12 is midnight and 1 to 3 are after it.
        if (marker == "रात्री") {
            if (hour == 12) hour = 0 else if (hour >= 4 && hour < 12) hour += 12
        }
        val zone = zoneOf(c.groupValues[6]) ?: return null
        return runCatching {
            LocalDate.of(year, month, day).atTime(LocalTime.of(hour, minute, second)).atZone(zone).toInstant().toEpochMilli()
        }.getOrNull()
    }

    private fun zoneOf(text: String): ZoneId? {
        val z = text.trim().uppercase()
        if (z.isEmpty() || z == "IST" || z == "भा.मा.वे." || z == "भामावे") return IST
        if (z == "UTC" || z == "GMT" || z == "Z") return ZoneOffset.UTC
        val m = Regex("""^(?:GMT|UTC)?\s*([+-])(\d{1,2}):?(\d{2})?$""").find(z) ?: return null
        val sign = if (m.groupValues[1] == "-") -1 else 1
        return runCatching { ZoneOffset.ofHoursMinutes(sign * m.groupValues[2].toInt(), sign * (m.groupValues[3].toIntOrNull() ?: 0)) }.getOrNull()
    }
}
