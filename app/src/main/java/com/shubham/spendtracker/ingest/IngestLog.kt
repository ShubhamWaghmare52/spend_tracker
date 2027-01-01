package com.shubham.spendtracker.ingest

import android.content.Context
import android.util.Log
import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.ParsedTxn
import com.shubham.spendtracker.parser.ParsedUpcoming
import java.io.File
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A small on-device record of what the SMS / notification pipeline did, so it can be checked days later
 * (logcat only survives until the next reboot). Never stores message bodies, only sender, amount and outcome.
 *
 * Read it from a computer with:
 *   adb shell dumpsys activity service com.shubham.spendtracker/.ingest.PaymentNotificationListener
 */
object IngestLog {
    private const val TAG = "SpendIngest"
    private const val FILE = "ingest.log"
    private const val KEEP_LINES = 500

    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    fun log(context: Context, message: String) {
        Log.i(TAG, message)
        synchronized(this) {
            runCatching {
                val file = file(context)
                file.appendText("${stamp.format(Date())}  $message\n")
                // Trim occasionally rather than on every write.
                if (file.length() > KEEP_LINES * 200L) {
                    val lines = file.readLines()
                    if (lines.size > KEEP_LINES) file.writeText(lines.takeLast(KEEP_LINES).joinToString("\n", postfix = "\n"))
                }
            }
        }
    }

    // Bank and service senders are DLT ids ("AX-HDFCBK-S"); a sender made of digits is a person.
    private val phoneNumber = Regex("""\+?\d{7,15}""")
    private val loggedNumber = Regex("""(?<=SMS from )\+?\d{7,15}""")

    /** The sender as written to the log: a person's phone number is never stored. */
    fun sender(address: String): String = if (phoneNumber.matches(address.trim())) "a phone number" else address

    /** Masks the senders' phone numbers in lines written before senders were masked (1.6.3). */
    fun maskNumbers(line: String): String = line.replace(loggedNumber, "a phone number")

    private const val MAX_REPEAT_KEYS = 32
    private val recentKeys = object : LinkedHashMap<String, Long>(MAX_REPEAT_KEYS + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > MAX_REPEAT_KEYS
    }

    /**
     * True when the same notification was just seen: UPI apps (BHIM) often post two or three
     * notifications in a burst. Remembering several recent keys ensures interleaved notifications
     * still suppress repeats. Only the log skips it; the notification is still read.
     */
    fun isRepeat(key: String, now: Long = System.currentTimeMillis()): Boolean = synchronized(this) {
        val prev = recentKeys[key]
        val repeat = prev != null && now - prev < REPEAT_MS
        recentKeys[key] = now
        repeat
    }

    private const val REPEAT_MS = 10_000L

    fun error(context: Context, where: String, e: Throwable) {
        Log.e(TAG, where, e)
        log(context, "ERROR $where: ${e::class.java.simpleName}: ${e.message}")
    }

    /** One line describing what happened to a parsed payment. */
    fun describe(parsed: ParsedTxn, saved: Transaction?): String {
        val rupees = "₹%d.%02d".format(parsed.amountPaise / 100, parsed.amountPaise % 100)
        val outcome = if (saved != null) "saved #${saved.id}" else "already recorded or removed"
        return "$outcome $rupees ${parsed.type} merchant=${parsed.merchant ?: "?"} ref=${parsed.upiRef ?: "-"}"
    }

    /** One line describing a notice of a coming debit. */
    fun describe(notice: ParsedUpcoming, stored: Boolean): String {
        val rupees = "₹%d.%02d".format(notice.amountPaise / 100, notice.amountPaise % 100)
        val due = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(notice.dueAt))
        return "${if (stored) "upcoming" else "upcoming (already known)"} $rupees due $due merchant=${notice.payee ?: "?"}"
    }

    fun recent(context: Context, lines: Int): List<String> =
        synchronized(this) { runCatching { file(context).readLines().takeLast(lines) }.getOrDefault(emptyList()) }

    fun dump(context: Context, out: PrintWriter) {
        out.println("SpendTracker ingest log (newest last)")
        out.println("listener enabled: ${PaymentNotificationListener.isEnabled(context)}")
        val text = synchronized(this) { runCatching { file(context).readText() }.getOrNull() }
        out.print(if (text.isNullOrEmpty()) "(empty)\n" else text)
    }

    private fun file(context: Context) = File(context.filesDir, FILE)
}
