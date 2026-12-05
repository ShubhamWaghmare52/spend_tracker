package com.shubham.spendtracker.ingest

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import com.shubham.spendtracker.data.Notifier
import com.shubham.spendtracker.parser.NotificationParser
import com.shubham.spendtracker.spendApp
import kotlinx.coroutines.launch
import java.io.FileDescriptor
import java.io.PrintWriter

/** Reads "Paid ₹X to Y" notifications from UPI apps (needs Notification access). */
class PaymentNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        IngestLog.log(this, "notification listener connected")
    }

    override fun onListenerDisconnected() {
        IngestLog.log(this, "notification listener disconnected")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val appName = NotificationParser.supportedApps[sbn.packageName] ?: return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return

        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()

        val app = spendApp
        val repeat = IngestLog.isRepeat("${sbn.packageName}\u0000$title\u0000$text")
        app.appScope.launch {
            try {
                val parsed = NotificationParser.parse(sbn.packageName, title, text, sbn.postTime)
                if (parsed == null) {
                    if (!repeat) IngestLog.log(app, "Notification from $appName: not a payment (${NotificationParser.skipReason(title, text)})")
                    return@launch
                }
                val saved = app.repository.ingest(parsed)
                if (!repeat || saved != null) IngestLog.log(app, "Notification from $appName: ${IngestLog.describe(parsed, saved)}")
                Notifier.afterNewPayment(app, listOfNotNull(saved))
            } catch (e: Exception) {
                IngestLog.error(app, "PaymentNotificationListener", e)
            }
        }
    }

    /** `adb shell dumpsys activity service com.shubham.spendtracker/.ingest.PaymentNotificationListener` */
    override fun dump(fd: FileDescriptor?, writer: PrintWriter, args: Array<out String>?) {
        IngestLog.dump(this, writer)
    }

    companion object {
        fun isEnabled(context: Context): Boolean =
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
    }
}
