package com.shubham.spendtracker.ingest

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.shubham.spendtracker.data.Notifier
import com.shubham.spendtracker.parser.SmsParser
import com.shubham.spendtracker.parser.UpcomingParser
import com.shubham.spendtracker.spendApp
import kotlinx.coroutines.launch

/** Picks up bank alerts the moment they arrive. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        val app = context.spendApp
        val pending = goAsync()

        // Long alerts arrive split into several parts from the same sender.
        val messages = parts.groupBy { it.originatingAddress.orEmpty() }
        app.appScope.launch {
            try {
                val added = messages.mapNotNull { (sender, pieces) ->
                    val body = pieces.joinToString("") { it.messageBody.orEmpty() }
                    val ts = pieces.first().timestampMillis
                    val parsed = SmsParser.parse(sender, body, ts)
                    val notice = if (parsed == null) UpcomingParser.parse(sender, body, ts) else null
                    if (notice != null) {
                        val stored = app.repository.saveUpcoming(notice)
                        IngestLog.log(app, "SMS from ${IngestLog.sender(sender)}: ${IngestLog.describe(notice, stored)}")
                        null
                    } else if (parsed == null) {
                        IngestLog.log(app, "SMS from ${IngestLog.sender(sender)}: not a payment (${SmsParser.skipReason(sender, body)})")
                        null
                    } else {
                        val saved = app.repository.ingest(parsed)
                        IngestLog.log(app, "SMS from ${IngestLog.sender(sender)}: ${IngestLog.describe(parsed, saved)}")
                        saved
                    }
                }
                Notifier.afterNewPayment(context, added)
            } catch (e: Exception) {
                IngestLog.error(app, "SmsReceiver", e)
            } finally {
                pending.finish()
            }
        }
    }
}
