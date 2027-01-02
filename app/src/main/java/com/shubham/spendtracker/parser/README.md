# parser

## Overview

Turns bank SMS and UPI-app notification text into structured payments, decides when two reports are the same
payment, and picks a category. The code is plain Kotlin with no Android imports, no I/O and no database access.
Callers pass in everything it needs, and `data/TransactionRepository.kt` stores the results.

It is not dependency-free: `Deduper` and `Categorizer` read `data.Transaction`, and `BankLabels` uses the constants
in `statement.BankStatement`.

Typical flow: `SmsParser.parse` or `NotificationParser.parse` -> `ParsedTxn` -> `Deduper.findDuplicate` ->
`Deduper.merge` for a known payment, or `Categorizer.categorize` for a new one.

## Interface

### Models (`ParsedTxn.kt`, `UpcomingParser.kt`)

- `TxnType`: `DEBIT`, `CREDIT`.
- `TxnSource`: `SMS`, `NOTIFICATION`, `MANUAL`, `STATEMENT`.
- `ParsedTxn`: a payment before it is stored. `merchant`, `accountLast4` and `upiRef` are nullable.
- `ParsedUpcoming`: a debit a bank says is coming, with `dueAt` (start of the due day) and `noticeAt`.

### Reading messages

| Symbol | Contract |
| --- | --- |
| `SmsParser.parse(sender, body, timestamp)` | A payment, or null when the SMS is not one |
| `SmsParser.skipReason(sender, body)` | Why `parse` returned null, for the capture log |
| `NotificationParser.supportedApps` | Package name to display name; other packages are never parsed |
| `NotificationParser.parse(packageName, title, text, timestamp)` | Joins title and text, then calls `parseText` |
| `NotificationParser.parseText(app, combined, timestamp)` | Re-reads a notification from its stored raw text |
| `NotificationParser.skipReason(title, text)` | Why the notification was skipped |
| `UpcomingParser.parse(sender, body, timestamp, zone)` | An announced automatic debit, or null |

`ParseUtils` (internal, in `ParsedTxn.kt`) holds the shared amount, payee and reference regexes.

### Matching and merging (`Deduper.kt`)

- `findDuplicate`, `windowFor`, `merge`: match an incoming `ParsedTxn` to stored rows and fill gaps.
- `sameRecord`, `copies`: find copies among rows that are already stored.
- `selfTransferPair`, `AccountBook`: find a debit and credit that moved money between the user's own accounts.
- `isStandingDebit`, `isMergedWithApp`, `keepsAppDetails`: row checks, the last two used around an SMS re-scan.
- `learnedName`, `payeePair`: link a UPI ID to the name a UPI app shows for it.

### Payees, categories and labels

- `Categorizer.categorize`, `ruleCategory`: category from the message and payee, or from keywords alone.
- `Categorizer.all` and the constants `INCOME`, `TRANSFERS`, `OTHER`, `CASH`, `SELF`.
- `Categorizer.merchantKey`: the key under which a merchant's category is remembered.
- `Categorizer.payeeKey`, `clusterKeys`, `isAnonymousShop`: grouping used by `ui/SortScreen.kt`.
- `Categorizer.looksLikePerson`, `ownPayees`, `isOwnPayee`: people and the user's own payees.
- `Categorizer.isCardBillPayment`, `isWalletTopUpPayee`, `isWalletTopUpCredit`: money moved, not spent.
- `HandleNames.nameFor`: the one known name that a personal UPI ID spells.
- `TruncatedPayee.expand`: the one known UPI ID that a cut-off statement payee starts.
- `sourceLabel`, `bankName` (`BankLabels.kt`): display label and bank for a stored `sourceApp`.

## Invariants

- Amounts are `Long` paise. The parsers return only amounts above zero.
- `SmsParser.parse` rejects phone-number senders and promotional (`-P`) senders. `UpcomingParser` applies the
  same rule through `SmsParser.isServiceSender`.
- Each `skipReason` follows the same checks in the same order as its parser. Change them together. A reason may
  quote the matched `ignore` keyword, but no other message text.
- Setting up or ending a mandate is not a payment, except for an "initial amount" already debited
  (`SmsParser.initialCharge`). A mandate "received for processing" isn't either (`isMandateNotice`).
- An "EMI of …" message counts only from a bank's sender ID and when it says the EMI has been debited.
- A message about a "beneficiary" is skipped unless it says the user's account was debited (`debitedToBeneficiary`).
- "of" ends a payee name only before an amount or a bank or account (`ParseUtils.OF_STOP`).
- `UpcomingParser` accepts due dates from one day before the notice to `MAX_AHEAD_DAYS` (45) after it.
- In `NotificationParser`, the credit group comes first in `ParseUtils.earliest`, so "paid you" reads as a credit.
- `Deduper.findDuplicate` never merges opposite directions. A shared UPI ref with the opposite type is the other
  half of a self transfer.
- The same UPI ref and direction always match, whatever the time gap or amount.
- Without a shared ref, the normal match window is `WINDOW_MS` (3 minutes). When both rows are standing debits
  (ACH, mandate, autopay, EMI) it is `STANDING_WINDOW_MS` (24 hours). Both need the same amount and direction,
  and two different UPI refs never match. Within 3 minutes, two rows from one source match only on identical text,
  or when a UPI app reposts a notification already merged with its SMS (`isRepost`). When several rows fit, one the
  same app has already named comes last, unless it has this payee. The 24-hour match also rejects two different
  account numbers and two SMS naming different companies (`payeesDiffer`).
- Account numbers are compared with `Deduper.accountsDiffer`: "908" and "4908" are the same account.
- `Deduper.merge` keeps the stored row's category, timestamp and source; when an SMS merges into a
  notification row, `rawText` becomes the SMS text. It joins source names with `" + "`,
  and `isMergedWithApp`, `sourceLabel` and `bankName` rely on that separator.
- `Deduper.sameRecord` needs the same amount and direction, and no conflicting account number or UPI ref. Identical
  timestamps then match, and so does a shared UPI ref at any distance. Within `WINDOW_MS`, identical text matches unless
  either row is `MANUAL` or `STATEMENT`.
- The order of `Categorizer.rules` matters because the first match wins. Keywords of four letters or fewer must
  match whole words.
- A credit is always `INCOME`, or `SELF` for a wallet top-up receipt.
- `HandleNames.nameFor` and `TruncatedPayee.expand` return null when more than one candidate fits.
- Changes here don't reach stored rows until a version in `MainActivity.kt` is raised. `PARSER_VERSION` re-reads
  the last 90 days of SMS and stored notifications, `NOTIF_PARSER_VERSION` re-reads notifications only, and
  `OTHER_RECHECK` refiles debits still in "Other" with the current category rules.

## Side Effects

None. Nothing here writes to disk, logs or uses the network. The only ambient input is the default
`ZoneId.systemDefault()` in `UpcomingParser.parse`; tests pass a fixed zone.

## Verification

Run from the repository root:

```sh
./gradlew :app:testDebugUnitTest --tests 'com.shubham.spendtracker.parser.*'
```

Add new bank formats to `BankCorpusTest`. Other coverage is in `SmsParserTest`, `NotificationParserTest`,
`DeduperTest`, `CategorizerTest`, `HandleNamesTest`, `UpcomingParserTest`,
`DuplicateCopiesTest`, `CategorizerSortTest`, `SkipReasonTest` and `TruncatedPayeeTest`, plus
`ui/BankLabelTest.kt` for labels.
