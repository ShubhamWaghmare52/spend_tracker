# data

## Overview

Stores payments and everything the user attaches to them. `TransactionRepository` is the only path to the Room
database; the other files hold preferences, spending alerts, split matching and backups. Text is read elsewhere
([parser](../parser/README.md), [statement](../statement/README.md), [takeout](../takeout/README.md)); figures are derived in [insights](../insights/README.md).

## Interface

### Database

- `Transaction`, `MerchantCategory`, `Split`, `UpcomingDebit`, `PayeeName`, `MerchantAlias`, `RemovedPayment` (`Transaction.kt`):
  the seven Room entities. `Tags` parses and joins the comma-separated tag column.
- `TransactionDao`, `AppDatabase` (`AppDatabase.kt`): queries, version 6 of the schema and the migrations from 1 up.
- `TransactionRepository` (`TransactionRepository.kt`), built once in `SpendApp.repository`:

| Purpose | Functions |
| --- | --- |
| Observe | `transactions`, `splits`, `upcoming` |
| Record | `ingest` (null when merged into an existing row, or when the user removed that payment), `addManual`, `saveUpcoming`, `dismissUpcoming` |
| Edit | `setCategory`, `saveNote`, `renamePayee`, `sortPayee`, `delete`, `restore` |
| Split | `split`, `addPaidBackShares`, `removeSplits`, `setSettled` |
| Import and export | `importStatement`, `importGooglePayNames`, `importBackup`, `backupCsv` |
| Query | `spentSince`, `debitsSince`, `spentInCategorySince`, `allOnce` |
| Re-read and repair | `clearSmsImports`, `rereadStoredSms`, `reparseNotifications`, `removeCopies`, `removeStatementCopies`, `repairStatementSelfTransfers`, `recategoriseOther`, `markWalletTopUps`, `resolveTruncatedPayees`, `learnPayeeNamesFromHistory` |

- `ManualPayment` (`ManualPayment.kt`): a payment typed in by the user.

### Splits

- `SplitMatcher` (`SplitMatcher.kt`): which outstanding shares an incoming credit pays back, by first name and amount.
- `SplitSuggestions`, `DismissedSplitSuggestions` (`SplitSuggestions.kt`): payments that look shared, and the ones waved away
  (remembered by amount and time, since a re-scan gives rows new ids).
- `Paybacks` (`Paybacks.kt`): what payments count as in totals: shares paid back come off the payment, and the friend's
  payment isn't income. Use `counted` for sums and the real rows for lists.
- `Reminder` (`Reminder.kt`): the reminder text and `upi://pay` link for a friend who owes.

### Settings and alerts

- `AppSettings` (`AppSettings.kt`): app lock, privacy mode, balances card, unusual-payment alerts, theme,
  palette, UPI ID. `update` saves and publishes.
- `DailyLimit`, `Budgets`, `LowBalance`: each keeps its threshold and has a `checkAndNotify`.
- `Notifier` (`Notifier.kt`): every notification, one `Channel` per kind. Call `afterNewPayment` after live
  payments, and with an empty list after one the user added (no unusual-payment check), not after an inbox import.
- `DismissedGaps`, `DismissedRecurring`: suggestions the user hid.

### Backups

- `CsvBackup` (`CsvBackup.kt`): writes and reads the CSV format. `Extra` rows (type `SETTING`) hold everything that isn't
  a payment; `read` returns only the payments, `readAll` both. Versions before 1.19.0 can't import a file with them.
- `SettingsBackup` (`SettingsBackup.kt`): settings, limits, budgets and hidden suggestions as `Extra`s. The repository adds
  learned names, categories and removed payments.
- `AutoBackup` (`AutoBackup.kt`): the weekly backup to a chosen folder; keeps the newest `KEEP` (4) files.
  `write` removes the day's earlier file only once the new one is written, and removes nothing while the folder holds
  a backup more than twice the new one's size (the app was reinstalled and not restored yet).
- `BackupReminder` (`BackupReminder.kt`): `due` says whether to nudge the user about backups.
- `RemovedRowsBackup` (`RemovedRowsBackup.kt`): saves rows a statement cleanup is about to delete; null if it couldn't.

## Invariants

- Amounts are positive `Long` paise; `type` gives the direction. Times are epoch milliseconds.
- `ingestLock` is a non-reentrant `Mutex`. Code that already holds it must call the private helpers
  (`ingestLocked`, `learnPayeeNamesLocked`, `removeStatementCopiesLocked` and so on), never a public function that
  locks. Simple edits such as `split`, `setCategory` and `saveNote` don't take it; `delete` and `restore` do.
- `splits.txnId` has no foreign key. Code that deletes a payment must deal with its splits itself.
- An entity change needs a version bump in `AppDatabase`, a `Migration` registered in `create`, and the exported
  schema under `app/schemas`. `MigrationTest` checks migrations from version 2 up; 1 to 2 has no exported schema or test.
- Pass `settleSplits = false` to `ingest` when re-reading old messages, so a share the user marked unpaid isn't
  settled again.
- `merchant_categories` and `merchant_aliases` are keyed by `Categorizer.merchantKey`; `payee_names` by the
  lowercased UPI ID or other payee text without spaces, such as a one-word merchant or a cut-off UPI ID.
- `importStatement`, `removeStatementCopies` and `repairStatementSelfTransfers` can delete statement rows, and
  `rereadStoredSms` SMS rows that are only mandate notices. They hand
  the rows to `backUpRemoved` first and delete none if it returns false. The default callback saves nothing and
  returns true, so callers must supply one. Rows with splits are never deleted; when one line of a re-imported statement
  now reads with another amount, its split row takes that amount, unless the shares add up to more.
- Statement clean-up turns a credit back from Self transfer only when a debit with its UPI ref and amount exists or
  was just removed. Without one, the user filed it.
- `clearSmsImports` removes only rows whose message is among the inbox texts it is given (as `messageKey`s): nothing
  else could bring the others back.
- `importBackup` never replaces what is on the phone: a payment already here takes the backup's note, tags,
  splits, payee, account and UPI ref only where it has none, and its category only if none was picked. Picked debit categories are remembered
  for merchants that have none, except "Other", and Self transfer on a payment with a UPI ref (that may be automatic).
- `delete` remembers a payment in `removed_payments`, so `ingest` and `importStatement` don't add it again. It isn't
  remembered when it was added by hand or when another copy of it stays. An SMS payment with no UPI ref can still come
  back from a bank statement, as nothing ties the two together. `restore` and `importBackup` forget it.
- A backup with `Extra` rows lists the picked categories and renames; they are guessed from the payments only for older ones.
- A restore changes a setting only where the phone has the default, and never turns on app lock.
- `setCategory` on a debit with a usable merchant applies to every debit to that merchant. On a credit it changes
  that row only.
- `spentSince` and `debitsSince` leave out `Categorizer.SELF`; `spentInCategorySince` counts exactly the category given.
  All three take off shares paid back.
- Pass `inferRenames = true` to `learnPayeeNamesFromHistory` only for rows from a backup or from before renames
  were stored; otherwise an old misreading is kept as the user's choice.
- `CsvBackup.read` accepts the current header and both older ones. `timestamp` is what an import uses; `date` is
  for people. Add new columns at the end.
- `DailyLimit` and `Budgets` alert once per level per day or month. `LowBalance.due` alerts again only after the
  balance has recovered. Changing any of the thresholds resets its alerts.
- With app lock on, `Notifier.notify` hides alerts from the lock screen (`VISIBILITY_SECRET`).

## Side Effects

- Database: `spend.db`.
- Preferences: `spend` (limit, low balance, dismissed items), `settings`, `budgets`, `auto_backup`, `backup_reminder`.
- `AppSettings` also sets `AmountMask.hidden` in the `ui` package.
- `AutoBackup.enable` takes a lasting permission on the folder, schedules the `auto-backup` WorkManager job and
  runs a backup at once. Each run writes, and deletes, files in that folder and logs to `IngestLog`.
- `RemovedRowsBackup.save` writes to Downloads through MediaStore, or to the app's own folder before Android 10.
- `Notifier.notify` creates channels and posts notifications; it does nothing without permission on Android 13+.

## Verification

- Run from the repository root: `./gradlew :app:testDebugUnitTest --tests 'com.shubham.spendtracker.data.*'`
- Tests cover the repository, migrations, the CSV format, splits, `Reminder` and `BackupReminder`.
