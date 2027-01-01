# ingest

## Overview

The Android entry points that capture payments: incoming SMS, UPI-app notifications and the existing SMS inbox.
Each one hands raw text to the [parser](../parser/README.md) and passes the result to `TransactionRepository`,
reached through `Context.spendApp`. The folder also holds the on-device capture log and the crash and problem
reports the user can email.

Parsing rules belong in `parser`. Merging, storage and split settlement belong in `data/TransactionRepository.kt`.

## Interface

### Capture

| Symbol | Trigger | Result |
| --- | --- | --- |
| `SmsReceiver` | `SMS_RECEIVED` broadcast | `ingest` for a payment, `saveUpcoming` for a coming debit |
| `PaymentNotificationListener` | Notification from a `NotificationParser.supportedApps` package | `ingest` for a payment |
| `InboxBackfill.run(context)` | Called by `MainActivity.backfillOnce` | Scans the last 90 days of the inbox |

- `InboxBackfill.run` returns the number of SMS that parsed as payments, including ones merged into existing rows.
- `InboxBackfill.messages(context)` is the text of every SMS in the window. It and `run` throw when the inbox can't be
  read; `backfillOnce` then clears nothing and tries again later.
- `InboxBackfill.windowStart()` is the start of the scan window. `backfillOnce` also uses it to clear old imports.
- `PaymentNotificationListener.isEnabled(context)` tells whether the user has granted notification access.

### `IngestLog`

- `log`, `error`: add a timestamped line.
- `describe`: one line for a parsed payment or an upcoming debit.
- `recent`, `dump`: read the log back.
- `sender`, `maskNumbers`: keep personal phone numbers out of new lines and out of older ones.
- `isRepeat`: whether the same notification was seen in the last 10 seconds.

### `CrashReporter`

- `install`: saves uncaught crashes. Called from `SpendApp.onCreate`.
- `pendingCrash`, `clearCrash`: the saved crash, offered to the user on the next launch.
- `send`: opens an email draft with a crash or problem report.
- `sendWrongReading`: opens an email draft about one misread payment.
- `maskMessage`: masks a bank message for that draft.
- `REPORT_EMAIL`: the address reports go to.

## Invariants

- `SmsReceiver` and `InboxBackfill` try `SmsParser` first and `UpcomingParser` only when it returns null, so one
  SMS is never both a payment and a coming debit.
- Parts of a long SMS are joined per sender before parsing (`SmsReceiver.onReceive`).
- The same SMS can carry two timestamps: `SmsReceiver` uses `timestampMillis` and `InboxBackfill` uses
  `Telephony.Sms.DATE`. Matching has to allow for the gap (see `Deduper.sameRecord`). The backfill also passes
  `DATE_SENT` as `sentAt`, so an SMS that arrived late is still matched to the row stored live.
- `InboxBackfill` passes `settleSplits = false`, so a re-scan can't settle a friend's share again.
- `InboxBackfill` doesn't call `Notifier`, so importing old messages raises no payment alerts.
- `IngestLog.isRepeat` only cuts log noise. A repeated notification is still parsed and ingested.
- Group-summary notifications are skipped (`PaymentNotificationListener.onNotificationPosted`).
- The log never holds message bodies. It does hold the sender, amount, merchant and UPI ref
  (`IngestLog.describe`), so treat it as private.
- `CrashReporter.redact` hides merchants, refs and logged phone numbers in the log lines added to a report.
- `CrashReporter.maskMessage` works from fixed patterns: UPI IDs (the bank handle stays); 3-6 digits after a
  mask such as `XX` or `*`; 4-6 digits after an account or card word, including "no." and "ending with"; and any run
  of seven or more digits, even inside a reference. Names are not masked.
- Reports leave the phone only if the user sends the draft. The app declares no `INTERNET` permission.
- `CrashReporter.install` passes the exception on to the previous handler after saving it.

## Side Effects

- **Database**: writes payments and upcoming debits through `TransactionRepository.ingest` and `saveUpcoming`.
- **Files** in `filesDir`: `ingest.log` and `last_crash.txt`. Once the log passes about 100 KB it is cut to its
  last 500 lines.
- **Logcat**: every `IngestLog` line is also written under the `SpendIngest` tag.
- **Alerts**: live capture calls `Notifier.afterNewPayment`, which can post limit, budget, low-balance and
  unusual-payment notifications.
- **Background work**: live capture runs on `SpendApp.appScope`. `SmsReceiver` holds a `goAsync()` result until
  its work ends.
- **Process-wide**: `CrashReporter.install` replaces the default uncaught exception handler.
- **Other apps**: `send` and `sendWrongReading` start an `ACTION_SENDTO` email intent, or show a toast when no
  email app is found.

Permissions (`AndroidManifest.xml`): `RECEIVE_SMS` for live SMS, `READ_SMS` for the backfill, and notification
access for the listener. The receiver requires senders to hold `BROADCAST_SMS`, and the service requires
`BIND_NOTIFICATION_LISTENER_SERVICE`.

## Verification

Run from the repository root:

```sh
./gradlew :app:testDebugUnitTest --tests 'com.shubham.spendtracker.ingest.*'
```

`IngestLogTest` covers number masking and repeat detection, and `WrongReadingMaskTest` covers `maskMessage`
(as does `DataEdgeCasesTest`, in the `data` tests).
`SmsReceiver`, `PaymentNotificationListener` and `InboxBackfill` have no unit tests in this package. To check
them on a device, read the log:

```sh
adb shell dumpsys activity service com.shubham.spendtracker/.ingest.PaymentNotificationListener
```
