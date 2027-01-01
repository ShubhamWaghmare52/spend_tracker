# com.shubham.spendtracker

## Overview

The app's root package: the process (`SpendApp`), its one screen host (`MainActivity`) and app lock
(`AppLock`, `LockTimer`). Everything else lives in the packages below. Payments arrive through `ingest`, are
read by `parser`, stored by `data`, summarised by `insights`, and shown by `ui` and `widget`.

## Interface

- `SpendApp` (`SpendApp.kt`): the `Application`. Owns `appScope` (IO work that outlives a screen) and the single
  `repository`; reach it with `Context.spendApp`.
- `MainActivity` (`MainActivity.kt`): hosts the four tabs and the Sort, Settings and Month in review pages, the
  file pickers (backup, statement, Takeout) and the lock screen. Its companion runs the one-time data repairs.
- `MainActivity.ImportState`: the import in progress and a PDF waiting for its password, kept when the screen turns.
- `AppLock` (`AppLock.kt`): the biometric or screen-lock prompt; `RELOCK_AFTER_MS` is one minute.
- `LockTimer` (`LockTimer.kt`): decides when to ask again. `LockTimer.shared` lives as long as the process.

## Subdirectories

- [parser](./parser/README.md): bank SMS and UPI notifications to payments; duplicates; categories.
- [ingest](./ingest/README.md): live SMS, UPI app notifications, the inbox import, and the on-device log.
- [data](./data/README.md): the Room database, `TransactionRepository`, settings, limits, budgets and backups.
- [statement](./statement/README.md): bank statement files to payments.
- [takeout](./takeout/README.md): payee names from Google Pay's Takeout export.
- [insights](./insights/README.md): balances, repeating and coming payments, savings, monthly recap.
- [widget](./widget/README.md): the two home screen widgets.
- [ui](./ui/README.md): the Compose screens.

## Invariants

- Bump `MainActivity.PARSER_VERSION` only when an SMS parser change should re-read old messages: with SMS access,
  the next launch clears SMS rows from the last 90 days whose message is still in the inbox, re-reads stored notifications and imports the inbox again.
  It keeps rows with the user's note, tags, splits or own category, and rows merged with a UPI app whose SMS still
  reads as the same payment.
- Bump `NOTIF_PARSER_VERSION` when a `NotificationParser` change should re-read stored notifications.
- Each `...Once` repair records its version in the `spend` preferences only after it finishes, so an interrupted
  one runs again. Repairs must therefore be safe to repeat.
- Sheets, dialogs and menus are separate windows above `LockScreen`; screens leave them out while
  `LocalAppLocked` is true.
- A new process always starts locked when app lock is on (`LockTimer.needsUnlock`).

## Side Effects

- `SpendApp.onCreate` installs the crash handler, registers the PDF reader, schedules the monthly summary and
  redraws the widgets whenever payments, splits, the daily limit or settings change.
- `MainActivity.onCreate` starts pending repairs and, with SMS access, any inbox import that is due. Both write to
  the database.
- `onResume` starts the first inbox import when SMS access was granted in the phone's Settings.
- With app lock on, `onPause` marks the window secure so Recents shows no preview; `onResume` clears it.

## Verification

- Run from the repository root: `./gradlew :app:testDebugUnitTest`
- Lock timing only: `./gradlew :app:testDebugUnitTest --tests 'com.shubham.spendtracker.LockTimerTest'`
