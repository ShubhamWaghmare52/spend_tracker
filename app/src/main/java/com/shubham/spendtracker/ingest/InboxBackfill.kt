package com.shubham.spendtracker.ingest

import android.content.Context
import android.provider.Telephony
import com.shubham.spendtracker.data.TransactionRepository
import com.shubham.spendtracker.parser.SmsParser
import com.shubham.spendtracker.parser.UpcomingParser
import com.shubham.spendtracker.spendApp

/** Imports past bank alerts already sitting in the SMS inbox. Safe to re-run: duplicates are merged. */
object InboxBackfill {
    private const val DAYS = 90L

    /** Start of the window the inbox scan covers. */
    fun windowStart(): Long = System.currentTimeMillis() - DAYS * 24 * 60 * 60 * 1000

    /** The text of every SMS in the window, as [TransactionRepository.messageKey]s. */
    fun messages(context: Context): Set<String> =
        context.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms.BODY),
            "${Telephony.Sms.DATE} >= ?", arrayOf(windowStart().toString()), null,
        )?.use { c ->
            buildSet { while (c.moveToNext()) add(TransactionRepository.messageKey(c.getString(0).orEmpty())) }
        } ?: error("couldn't read the SMS inbox")

    suspend fun run(context: Context): Int {
        val since = windowStart()
        val repo = context.spendApp.repository
        var imported = 0
        var scanned = 0
        var added = 0
        var notices = 0
        context.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.DATE_SENT),
            "${Telephony.Sms.DATE} >= ?",
            arrayOf(since.toString()),
            "${Telephony.Sms.DATE} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                scanned++
                val sender = c.getString(0).orEmpty()
                val body = c.getString(1).orEmpty()
                val parsed = SmsParser.parse(sender, body, c.getLong(2))
                if (parsed == null) {
                    UpcomingParser.parse(sender, body, c.getLong(2))?.let { if (repo.saveUpcoming(it)) notices++ }
                } else {
                    val sentAt = c.getLong(3).takeIf { it > 0 }
                    if (repo.ingest(parsed, settleSplits = false, sentAt = sentAt) != null) added++
                    imported++
                }
            }
        } ?: error("couldn't read the SMS inbox")
        IngestLog.log(context, "Inbox backfill: scanned $scanned SMS, $imported payments, $added new, $notices upcoming debits")
        return imported
    }
}
