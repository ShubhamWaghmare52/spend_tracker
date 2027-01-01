# takeout

## Overview

Reads Google Pay history from a Google Takeout export and uses it to name payments that are recorded only by
a UPI ID. It never supplies new payments: the bank's records decide what was paid, and Google Pay only says
who it went to.

- `GooglePayTakeout` (`GooglePayTakeout.kt`) turns an export into a list of entries.
- `TakeoutNames` (`TakeoutNames.kt`) pairs entries with recorded payments and picks a name for each UPI ID.

`MainActivity.importGooglePayHistory` opens the file. `TransactionRepository.importGooglePayNames`
(`data/TransactionRepository.kt`) runs the plan and saves the names.

## Interface

### `GooglePayTakeout`

- `read(input: InputStream, fileName)` and `read(bytes: ByteArray, fileName)`: every payment found, oldest
  first. Accepts the Takeout `.zip` or a single HTML, JSON or CSV file.
- `parse(text, fileName)`: the same for text already in memory; null when the format is not recognised.
- `parseTime(line)`: a My Activity time as epoch milliseconds, or null.
- `Entry(timestamp, amountPaise, type, name, accountLast4, upiRef)`: one payment. `name`, `accountLast4` and
  `upiRef` are null when the export does not give them.

Entry wording is read in English, Hindi and Marathi, including Devanagari digits (`action`, `indicAction`,
`indicBareAction`, `normalizeDigits`).

### `TakeoutNames`

- `plan(entries, existing, known, zone)`: returns `Plan(matched, names, entries)`, where `names` maps a
  lowercase UPI ID to the name to show.
- `match(entries, existing, zone)`: the entry and payment pairs behind the plan.
- `upiIdOf(transaction)`: the payment's UPI ID in lowercase when its merchant is still one, whole or
  cut short, else null.
- `isTruncatedHandle(text)` (internal): whether text looks like a UPI ID cut short before the `@`. Also used
  by `TransactionRepository`.
- `WINDOW_MS`: how far apart an entry and a payment may be in the time-based match (10 minutes).

## Matching order

`TakeoutNames.match` runs three passes, and later passes see only what is still unpaired:

1. Same UPI reference, direction and amount.
2. Same direction and amount within `WINDOW_MS`, closest pair first. `TxnSource.STATEMENT` rows for which
   `Narration.timeOf` finds no time are skipped, because their stored time is made up.
3. Same direction, amount and day, when each side has exactly one candidate. This applies only to
   `TxnSource.STATEMENT` rows for which `Narration.timeOf` finds no time.

Passes 2 and 3 also require matching last four digits when both sides have them (`sameAccount`).

## Invariants

- `Entry.amountPaise` is always positive; direction is in `type`.
- Entries whose status says failed, cancelled, pending or similar are left out (`notDone`).
- Times with no zone are read as `Asia/Kolkata` (`zoneOf`); an unrecognised zone makes `parseTime` return null.
- When a zip holds both My Activity files and a transactions CSV, only My Activity is used, so payments are
  not read twice (`readZip`).
- Zip entries are read only when `isActivityFile` accepts their path.
- Each entry and each recorded payment is used in at most one pair (`usedEntry`, `usedTxn`).
- UPI IDs in `known` are never renamed.
- When an ID gets several names, the most common wins; a tie for first leaves the ID unnamed
  (`TakeoutNames.plan`).
- A file over `MAX_FILE_BYTES` (64 MB unpacked) is refused when opened directly and skipped inside a zip.

## Side Effects

- None on stored data. `GooglePayTakeout.read` consumes the given stream, and for a zip closes it.
- `read` throws `IllegalArgumentException` with a message for the user when a file opened directly is
  too large, or when no recognised Google Pay file is found. A recognised file with no completed payments
  returns an empty list, but a CSV with only its header row isn't recognised and throws.
- Saving names and categories happens in `TransactionRepository.importGooglePayNames`.

## Dependencies

- `parser.TxnType`, `parser.TxnSource` and `data.Transaction`.
- `statement.Narration.timeOf`, to tell real statement times from made-up ones.
- `org.json` for JSON exports; HTML and CSV are read with local code.

## Verification

Run from the repository root:

```sh
./gradlew :app:testDebugUnitTest --tests 'com.shubham.spendtracker.takeout.*'
```

Fixtures are in `app/src/test/resources/takeout`.
