# Spend Tracker

An Android app that tracks your spending automatically. Pay with any app (Google Pay, PhonePe, Paytm, a card, netbanking) and the payment shows up here on its own, with no manual entry.

It reads the payment trail every transaction already leaves on your phone:

- **Bank SMS alerts**, such as "Rs.250 debited from A/c XX1234 to swiggy@icici", for every bank, whichever app you paid with.
- **UPI app notifications**, such as "Paid ₹250 to Swiggy", from Google Pay, PhonePe, Paytm, BHIM, CRED and others.

One payment usually produces both an SMS and a notification. They are merged into a single entry.

## Features

- **Overview**: spending for today, this week or this month, compared with the same point in the previous period.
- **Tappable charts**: tap a day's bar, a category or a merchant to see the payments behind it.
- **Payment details**: merchant, time, bank or app, account, UPI reference and the original SMS. Changing a category is remembered for that merchant.
- **Daily limit**: a ring on the Overview, scaled to today, this week or this month, plus a notification at 80% and when you reach it.
- **Monthly budgets per category**: alerts at 80% and when you reach it, and the Overview's category bars track each budget in the Month view.
- **Month-end summary**: a notification on the 1st with total spent, the change from the month before, your top category and any budgets you went over.
- **Coming up**: autopays, mandates and EMIs your bank has announced, with a warning when the balance won't cover them, plus weekly, monthly and yearly repeats the app finds itself. It still matches a payee when the bank changes its name.
- **Bank balances**: read from your bank's SMS, with a low-balance alert, and a check for money that moved without any record of it.
- **Statement import**: adds the payments banks send no SMS for from a PDF (password-protected too), Excel, CSV or HTML statement, skipping ones already here.
- **Google Pay names**: reads a Google Takeout export to name payees known only by a UPI ID. It adds no payments.
- **Home screen widget**: today's spending against your daily limit, shown as a ring that turns amber at 80% and coral when you reach it.
- **This week widget (2×2)**: the week's total with a bar for each day; today's bar turns amber or coral as you near or pass your daily limit.
- **Foldables and tablets**: on a wide screen the tabs move to a side rail, and Payments shows the list and the open payment side by side.
- **Sort payments**: works through uncategorised spending merchant by merchant, biggest first. People are detected and suggested as Transfers.
- **CSV backup**: export to a spreadsheet-friendly file and import it later, skipping payments that are already there. It also holds your settings, limits, budgets, and the names and categories the app has learned. Automatic backup can write one weekly into a folder you choose and keeps the last four.
- **Split expenses**: split a payment with friends and track who owes you. Their UPI payback is matched by name and amount and ticked off automatically, and the app suggests a split when friends' payments look like equal shares.
- **Tags and notes**: tag payments, e.g. "Goa trip", then filter and search by tag or note.
- **Savings view**: income against spending for the last six months, with your savings rate. A share a friend paid back comes off the payment instead of counting as income.
- **Month in review**: a one-page recap of any month: the total against the month before, then the facts worth knowing.
- **Unusual payment alerts**: a notification when a payment is much bigger than usual for that merchant, a large first payment to someone new, or late at night.
- **App lock and privacy mode**: fingerprint or face protection (or your screen lock, on Android 11 and newer), and a one-tap switch that shows every amount as ₹••••.
- **Self-transfer detection**: a debit in one of your accounts and a credit in another with the same UPI reference are marked automatically and left out of totals.
- **Auto-categorisation**: Food, Groceries, Shopping, Travel, Bills, and more.
- **Search and filters** on the Payments tab.
- **Material 3 UI**: dark mode, an adaptive and themed launcher icon, an animated splash screen, and motion throughout.

## Privacy

- All data stays on the device in a local Room database.
- The app **does not request the `INTERNET` permission**, so it cannot send anything anywhere.
- Backups are disabled (`allowBackup="false"`), so your transactions aren't copied to cloud backups. Data leaves the app only when you ask: a CSV export or automatic backup into a place you choose, a split reminder you share, or a problem report you send from your own email app. When a cleanup removes duplicate statement rows, it first saves a copy of them to Downloads (on Android 8 and 9, to the app's own files folder).

## Requirements

- Android 8.0 (API 26) or newer. Tested on Android 17.
- Indian bank SMS formats. Parsers cover HDFC, SBI, ICICI, Axis, Kotak, Bank of Baroda, Jio Payments Bank, card spends and UPI apps.

iOS isn't supported, because iOS doesn't allow apps to read SMS or other apps' notifications.

## Download

Each version tag (`v*`) builds a ready-to-install APK on the repository's **Releases** page via GitHub Actions. A tag is published only when the repository has the release key in its secrets (`SPEND_KEYSTORE_*`); otherwise the build uses the debug key and the release is signed and uploaded by hand. Android only updates an app signed with the same key, so a copy you built yourself must be uninstalled before installing one from Releases, which deletes its data: export a backup first.

## Build and install

You'll need JDK 17+ and the Android SDK (platform 36).

```bash
./gradlew :app:testDebugUnitTest   # unit tests
./gradlew :app:assembleRelease     # app/build/outputs/apk/release/app-release.apk
adb install -r app/build/outputs/apk/release/app-release.apk
```

Without a `keystore.properties` file or `SPEND_KEYSTORE_*` environment variables (see `app/build.gradle.kts`), the release build is signed with the debug key, which is fine for sideloading onto your own phone. Add your own release key before distributing it.

When you first open the app, grant:

1. **SMS access**: imports the last 90 days of bank alerts and catches new ones.
2. **Notification access**: reads payment notifications from UPI apps.
3. **Notifications** (optional): for daily-limit, budget, low-balance and unusual-payment alerts, and the monthly summary. Each has its own notification channel, so you can mute them separately.

On Android 13+, a sideloaded APK may show these as *Restricted settings*. To allow them, go to **Settings → Apps → Spend Tracker → ⋮ → Allow restricted settings**.

## How it works

```
app/src/main/java/com/shubham/spendtracker/
├── parser/    SmsParser, NotificationParser, UpcomingParser → ParsedTxn
│              Deduper                          → merges SMS + notification, pairs self transfers
│              Categorizer                      → merchant → category
├── ingest/    SmsReceiver (live SMS), InboxBackfill (past 90 days),
│              PaymentNotificationListener (UPI apps), IngestLog, CrashReporter
├── data/      Room database (v6), TransactionRepository, DailyLimit, LowBalance,
│              Budgets, CsvBackup, AutoBackup, SplitMatcher, SplitSuggestions, Reminder, Notifier
├── statement/ StatementParser, StatementImport, SheetReaders, PdfReader (.pdf/.xls/.xlsx/.csv), StatementReminder
├── takeout/   GooglePayTakeout, TakeoutNames   → payee names from a Google Pay export
├── insights/  Balances, RecurringDetector, Upcoming, Savings, UnusualPayments,
│              Wrapped, MonthlySummary (+ WorkManager job for the 1st of the month)
├── widget/    SpendWidget (daily ring), SpendWeekWidget (2×2 weekly bars)
└── ui/        Jetpack Compose screens: Overview (+ OverviewViewModel), Payments, Splits,
               Budgets, Sort, Month in review, Settings, LockScreen, detail sheets, motion
```

Each package has its own README describing its interface, invariants and side effects:
[parser](app/src/main/java/com/shubham/spendtracker/parser/README.md),
[ingest](app/src/main/java/com/shubham/spendtracker/ingest/README.md),
[data](app/src/main/java/com/shubham/spendtracker/data/README.md),
[statement](app/src/main/java/com/shubham/spendtracker/statement/README.md),
[takeout](app/src/main/java/com/shubham/spendtracker/takeout/README.md),
[insights](app/src/main/java/com/shubham/spendtracker/insights/README.md),
[widget](app/src/main/java/com/shubham/spendtracker/widget/README.md),
[ui](app/src/main/java/com/shubham/spendtracker/ui/README.md).
The root package ([README](app/src/main/java/com/shubham/spendtracker/README.md)) holds the app itself: `MainActivity`, `SpendApp`, `AppLock` and `LockTimer`.

Parsing, recurring-payment detection, the monthly summary and the CSV format are plain Kotlin with no Android dependencies (statement PDFs use PdfBox-Android), and they are covered by unit tests in `app/src/test`. To support a new bank format, add an example message (with the numbers changed) to `BankCorpusTest.kt`, make it pass, and bump `PARSER_VERSION` in `MainActivity` so existing installs re-scan their SMS.

## Diagnostics and problem reports

The app keeps a short log of what it captured (sender, amount, merchant, UPI reference, outcome; never message text) that survives reboots. Over USB:

```bash
adb shell dumpsys activity service com.shubham.spendtracker/.ingest.PaymentNotificationListener
```

Without USB, users tap **Settings → Help → Report a problem**, or **Send report** on the prompt shown after a crash. Either opens their email app with the app version, phone model, Android version, permission status, crash details if any and recent log (merchant names, refs and phone numbers hidden), addressed to `CrashReporter.REPORT_EMAIL`. **Wrong amount or payee? Report it** in a payment's ⋮ menu prepares an email with that payment's original message; UPI IDs, account digits and long numbers are masked, but names are not. The app has no internet permission, so nothing is sent unless the user sends that email.

## Limitations

- Cash payments aren't tracked automatically (use **Add payment** on the Payments tab to log them by hand).
- CSV and automatic backups cover payments, categories, notes, tags, splits, settings (not app lock), budgets, learned names and removed payments, and are saved as plain (unencrypted) CSV files.
- Bank SMS formats change over time, and unusual ones may be missed or misread. Tap a payment and choose **Not a payment — remove** to drop a wrong entry.
- Transfers between your own accounts are detected when both sides share a UPI reference, the payee is already known as yours, or a statement line names you as the other party. Card bill payments, wallet top-ups and cash deposits on a statement are marked too. Mark others as **Self transfer** by hand.

## License

[MIT](LICENSE)
