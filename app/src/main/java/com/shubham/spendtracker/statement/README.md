# statement

## Overview

Reads bank statement files the user picks (PDF, `.xls`, `.xlsx`, CSV/TSV, or HTML saved as `.xls`) and
works out which payments are not recorded yet. The pipeline is:

1. `SheetFile.read` turns file bytes into an `XlsSheet`, a sparse grid of cells.
2. `StatementParser.parse` finds the payments table in the grid and returns a `BankStatement`.
3. `StatementImport.plan` compares the statement with recorded payments and returns a `Plan`.

This package only plans. `TransactionRepository.importStatement` (`data/TransactionRepository.kt`) applies
the plan to the database, and `MainActivity.importStatementBytes` drives the whole flow.

## Interface

### File readers (all return `XlsSheet`)

| Symbol | File | Role |
| --- | --- | --- |
| `SheetFile.read(bytes, password)` | `SheetReaders.kt` | Entry point; picks a reader from the file's content, not its name |
| `CsvReader.read(text)` | `SheetReaders.kt` | Comma, semicolon, tab or pipe separated text with quoted fields |
| `XlsxReader.read(bytes)` | `SheetReaders.kt` | First worksheet of an `.xlsx` workbook |
| `HtmlTableReader.read(html)` | `SheetReaders.kt` | Rows of every HTML table, in order |
| `XlsReader.read(bytes)` | `XlsReader.kt` | First sheet of a BIFF8 (Excel 97-2003) file |
| `PdfReader.read(bytes, password)` | `PdfReader.kt` | Tables from PDFs with selectable text, using PdfBox-Android |
| `PdfReader.register(context)` | `PdfReader.kt` | Stores the app context for PdfBox resources; called in `SpendApp.onCreate` |

`XlsSheet` (`XlsReader.kt`) holds `rows` (row, then column, to `String` or `Double`) and offers
`text`, `number` and `lastRow`.

### Parsing (`BankStatement.kt`)

- `StatementParser.parse(sheet, fileName)`: locates the header row by column names and reads the dated rows
  under it.
- `BankStatement(bank, last4, holder, lines)`: the result. `sourceApp` is `SOURCE_PREFIX` plus the bank, or
  plus `UNKNOWN_BANK` when the file names none.
- `StatementLine`: one payment (`date`, `narration`, `ref`, `amountPaise`, `type`, `balancePaise`).
- `Narration.read(line, holder, bank)`: returns a `Reading` with payee, UPI reference and category, each
  null when the narration does not settle it.
- `Narration.timeOf(narration)`: a time of day written in the narration, or null.
- Internal helpers: `Dates`, `Amounts`, `BankNames`.

### Import and reminder

- `StatementImport.plan(statement, existing, zone)` (`StatementImport.kt`): returns a `Plan` with `add`
  (`NewRow`), `alreadyHere`, `bank`, `enrich` (`Enrichment`) and `stale`. `removedCopies` is filled in later
  by the repository.
- `StatementImport.rawText(statement, line)`: the text stored as a statement payment's original message.
- `StatementImport.sameLine(a, b)`: whether two such texts are the same statement line.
- `StatementImport.cardCopies(rows)`: statement rows already recorded from a card SMS.
- `StatementReminder` (`StatementReminder.kt`): `state`, `imported`, `putOff` and `due` for the monthly
  "import a statement" suggestion.

### Errors

- `NotAStatement` extends `IllegalArgumentException`; its message is written for the user.
- `PdfPasswordRequired` extends `NotAStatement`; `wrongPassword` separates a wrong password from a missing one.
- `XlsReader.NotXls` extends `IllegalArgumentException` directly, so catching `NotAStatement` misses it.

## Invariants

- Amounts are positive paise; direction is carried by `TxnType` (`StatementLine.amountPaise`, `type`).
- `BankStatement.lines` is oldest first. `StatementParser.parse` reverses files whose first date is later than
  their last, and one-day files whose running balances fit better in reverse.
- Rows separated from the statement's middle date by a gap of more than 400 days are dropped as misread totals
  or footers. A statement covering several years is kept whole.
- A usable header needs a date column plus either debit and credit columns or one amount column
  (`StatementParser.Columns.usable`).
- When consecutive balances fit only one direction, that direction overrides the column or Dr/Cr word
  (`balType` in `StatementParser.parse`).
- Of the account details, only the bank, last four digits and holder name are kept (`BankStatement`).
- `rawText` has the form `<bank> statement, <date>: <narration> (ref <ref>)`. `StatementImport.lineKey` and
  `TransactionRepository.statementPayeeFromRaw` both split on `" statement, "`, so changing the format breaks
  re-import matching.
- Each recorded payment answers for at most one line (`used` in `StatementImport.plan`). The
  passes each cover all lines before the next starts: an earlier statement row of the same account with the same text,
  direction and amount; the same UPI reference and direction; the same amount and direction within one day on a
  compatible account with no conflicting reference, nearest date first (the same date when both come from statements);
  then a card purchase line and a card SMS, whose numbers differ because one is the card's and the other the account's.
- `StatementImport.rereadings` pairs a stored row with the new reading of the same line; used for rows with splits.
- `Plan.stale` holds only `TxnSource.STATEMENT` rows of the same account inside the statement's dates, and is
  empty when the statement has no `last4`.
- New rows stay inside their own statement day; a time in the narration is preferred over a made-up one.
- XML parsing turns off external entities where the parser supports it (`XlsxReader.parse`). A single
  `.xlsx` entry over `MAX_ENTRY` (64 MB) is refused.

## Side Effects

- `StatementReminder.imported` and `putOff` write the `statement` SharedPreferences file and update its
  in-memory `StateFlow`; `state` reads it on first use.
- `PdfReader.register` keeps the application context; `PdfReader.read` initialises `PDFBoxResourceLoader`
  the first time a PDF is read.
- Everything else works on in-memory bytes: no database, file or network access in this package.

## Dependencies

- Uses `parser` (`TxnType`, `TxnSource`, `ParsedTxn`, `Categorizer`, `bankName`) and `data.Transaction`.
- `parser/BankLabels.kt` uses `BankStatement.SOURCE_PREFIX` and `UNKNOWN_BANK`, so the two packages depend on
  each other. `data/TransactionRepository.kt` uses them too. `takeout/TakeoutNames.kt` uses `Narration.timeOf`.

## Verification

Run from the repository root:

```sh
./gradlew :app:testDebugUnitTest --tests 'com.shubham.spendtracker.statement.*'
```
