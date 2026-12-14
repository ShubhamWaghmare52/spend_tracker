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
 * My Activity file inside it. Takeout writes it as HTML (the default) or JSON, one entry per action:
 *
 *     Paid ₹250.00 to Croma Kolhapur using Bank Account XXXXXX1234
 *     12 Nov 2025, 19:45:12 IST                     (JSON: "time": "2025-11-12T14:15:12.345Z")
 *     Details: Completed
 *
 * Only payments in or out with an amount are read; failed, cancelled and pending ones are left out. Exports
 * from 2026 carry no UPI reference, but one is picked up when an entry has it.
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
        var found: MutableList<Entry>? = null
        ZipInputStream(stream).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val path = e.name.replace('\\', '/').lowercase()
                if (e.isDirectory || !isActivityFile(path)) continue
                val data = zip.readBounded() ?: continue
                parse(String(data, Charsets.UTF_8), path)?.let { (found ?: mutableListOf<Entry>().also { found = it }).addAll(it) }
            }
        }
        return found
    }

    /** "Takeout/Google Pay/My Activity/My Activity.html", or Google Pay's page of a whole My Activity export. */
    private fun isActivityFile(path: String): Boolean {
        val name = path.substringAfterLast('/')
        if (!(name.endsWith(".html") || name.endsWith(".htm") || name.endsWith(".json"))) return false
        val compact = path.replace(" ", "")
        return "myactivity" in compact && ("googlepay" in compact || "gpay" in compact)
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

    /** Null when [text] isn't a My Activity page or JSON file at all. */
    fun parse(text: String, fileName: String? = null): List<Entry>? {
        val body = text.trimStart('﻿', ' ', '\n', '\r', '\t')
        val json = fileName?.lowercase()?.endsWith(".json") == true || body.startsWith("[") || body.startsWith("{")
        return if (json) parseJson(body) else parseHtml(body)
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
            code?.let { String(Character.toChars(it)) } ?: m.value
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

    private fun isGooglePay(product: String) = product.lowercase().replace(" ", "").let { "googlepay" in it || "gpay" in it }

    // ---- one entry --------------------------------------------------------------------------------------

    // "Paid ₹1,250.00 to Swiggy using Bank Account XXXXXX1234", "Received ₹500.00 from Raj", "Sent ₹20.00"
    private val action = Regex(
        """\b(paid|sent|received)\s+(?:₹|rs\.?|inr)\s*([\d,]+(?:\.\d{1,2})?)(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val using = Regex("""\s+using\s+(.+?)\s*$""", RegexOption.IGNORE_CASE)
    private val party = Regex("""^\s*(?:to|from|for)\s+(.+?)\s*$""", RegexOption.IGNORE_CASE)
    private val upiRef = Regex("""\bUPI\b[^\d\n]{0,30}?(\d{12})\b""", RegexOption.IGNORE_CASE)
    private val notDone = Regex("""\b(failed|failure|cancel+ed|declined|pending|expired|reversed|refunded|in progress)\b""", RegexOption.IGNORE_CASE)

    private fun entry(lines: List<String>, caption: List<String>, timestamp: Long): Entry? {
        val m = lines.firstNotNullOfOrNull { action.find(it) } ?: return null
        val status = caption.dropWhile { !it.lowercase().startsWith("details") }.joinToString(" ")
        if (notDone.containsMatchIn(status)) return null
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
            upiRef = upiRef.find((lines + caption).joinToString("\n"))?.groupValues?.get(1),
        )
    }

    private fun clean(s: String) = s.replace(Regex("""[\s     ]+"""), " ").trim()

    // ---- times ------------------------------------------------------------------------------------------

    private val months = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5, "jun" to 6,
        "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
    )
    // "12 Nov 2025, 19:45:12 IST", "4 Sept 2025, 14:30:45 GMT+05:30", "3 Aug 2026, 18:45:00 +05:30"
    private val dayFirst = Regex("""^(\d{1,2})\s+([A-Za-z]{3,9})\.?,?\s+(\d{4}),?\s+(.+)$""")
    // "Nov 12, 2025, 7:45:12 PM IST"
    private val monthFirst = Regex("""^([A-Za-z]{3,9})\.?\s+(\d{1,2}),?\s+(\d{4}),?\s+(.+)$""")
    private val clock = Regex("""^(\d{1,2}):(\d{2})(?::(\d{2}))?\s*([AaPp]\.?[Mm]\.?)?\s*(.*)$""")

    /** A My Activity time line as epoch millis, or null when [line] isn't one. Times with no zone are IST. */
    fun parseTime(line: String): Long? {
        val s = clean(line)
        val parts = dayFirst.find(s)?.groupValues?.drop(1)
            ?: monthFirst.find(s)?.groupValues?.drop(1)?.let { (mon, d, y, r) -> listOf(d, mon, y, r) }
            ?: return null
        val (day, monthName, year, rest) = parts
        val month = months[monthName.lowercase().take(3)] ?: return null
        val c = clock.find(rest.trim()) ?: return null
        var hour = c.groupValues[1].toInt()
        val minute = c.groupValues[2].toInt()
        val second = c.groupValues[3].toIntOrNull() ?: 0
        val ampm = c.groupValues[4].lowercase().replace(".", "")
        if (ampm == "pm" && hour < 12) hour += 12
        if (ampm == "am" && hour == 12) hour = 0
        val zone = zoneOf(c.groupValues[5]) ?: return null
        return runCatching {
            LocalDate.of(year.toInt(), month, day.toInt()).atTime(LocalTime.of(hour, minute, second)).atZone(zone).toInstant().toEpochMilli()
        }.getOrNull()
    }

    private fun zoneOf(text: String): ZoneId? {
        val z = text.trim().uppercase()
        if (z.isEmpty() || z == "IST") return IST
        if (z == "UTC" || z == "GMT" || z == "Z") return ZoneOffset.UTC
        val m = Regex("""^(?:GMT|UTC)?\s*([+-])(\d{1,2}):?(\d{2})?$""").find(z) ?: return null
        val sign = if (m.groupValues[1] == "-") -1 else 1
        return runCatching { ZoneOffset.ofHoursMinutes(sign * m.groupValues[2].toInt(), sign * (m.groupValues[3].toIntOrNull() ?: 0)) }.getOrNull()
    }
}
