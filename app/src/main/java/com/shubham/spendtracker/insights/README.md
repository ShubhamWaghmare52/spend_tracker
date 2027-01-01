# insights

## Overview

Works out what recorded payments mean: account balances, missing payments, repeating and coming debits, savings
and monthly recaps. Everything is a pure function over lists from [data](../data/README.md), except
`MonthlySummaryWorker`. `OverviewViewModel` in [ui](../ui/README.md) runs most of it.

## Interface

- `Balances` (`Balances.kt`)
  - `parse(rawText)`: the balance an SMS reports, in paise; null for credit cards. Payments on a credit card don't move an account's balance either.
  - `latest(txns)`: one `AccountBalance` per account that has reported a balance.
  - `gaps(txns, since)`: `BalanceGap`s, where two reported balances don't agree with the payments between them.
- `RecurringDetector.detect` (`Recurring.kt`): weekly, monthly and yearly `RecurringPayment`s, soonest first.
  `Cadence` holds each rhythm's day range, minimum count and how late it may run before it is dropped.
- `Upcoming` (`Upcoming.kt`)
  - `pending(notices, txns, balances, now)`: announced debits not yet seen, each with any `shortfallPaise`.
  - `unannounced(recurring, coming)`: repeats that no bank notice already covers; one notice covers one repeat.
- `Savings.lastMonths` (`Savings.kt`): a `MonthFlow` of income and spending per month, oldest first.
- `UnusualPayments.check` (`UnusualPayments.kt`): an `Unusual` reason (`BigForMerchant`, `LargeToNewPayee`,
  `LateNight`), or null.
- `MonthlySummary.summarize` (`MonthlySummary.kt`): the `MonthSummary` behind the month-end notification.
- `MonthlySummaryWorker` (`MonthlySummaryWorker.kt`): sends that notification. `schedule` is called by `SpendApp`.
- `Wrapped` (`Wrapped.kt`): `compute` gives the `WrapStats` for the month in review, or null with no spending;
  `monthFor` picks the month and `spentBefore` gives the figure to compare with (up to the same hour for the current month).

## Invariants

- `Savings`, `Wrapped` and `MonthlySummary` expect payments from `Paybacks.counted`, so paid-back shares are neither spending
  nor income. `Balances`, `Upcoming`, `RecurringDetector` and `UnusualPayments` need the real rows.
- Transfers between the user's own accounts (`Categorizer.SELF`) are left out of spending, income, repeats and
  unusual payments. `Balances` counts them, because they do change an account's balance, except
  ones whose source names no bank, such as a wallet's top-up receipt.
- Amounts are `Long` paise. `Balances` applies the sign from `type`.
- Month and day boundaries use the `zone` argument. Pass `now`, `today` and `zone` in rather than reading the
  clock, so tests stay fixed; only `MonthlySummaryWorker` reads it.
- `AccountBalance.exact` is false when payments after the last reported balance were added to it.
- `BalanceGap.amountPaise` is negative when a payment out is missing. Gaps under `MIN_GAP_PAISE` (₹10) are ignored.
- Compare a dismissed gap with `BalanceGap.sameAs`, not `key`: an inbox re-scan can shift its times slightly.
- `RecurringPayment.dismissKey` is stored in preferences by `DismissedRecurring`. Changing its format brings
  hidden items back.
- A repeat needs at least four weekly payments, or two monthly or yearly ones. Every interval must be in the
  cadence's range and the largest amount at most 1.25 times the smallest. Shops are grouped by first word, people by two.
- `Upcoming.pending` takes each account's debits in due order, so a later one can fall short because of an
  earlier one.
- "Other" is named as the top category only when there is no other spending (`MonthlySummary`, `Wrapped`).

## Side Effects

- `MonthlySummaryWorker.schedule` enqueues the unique WorkManager job `monthly-summary`, every 12 hours.
- `MonthlySummaryWorker.doWork` reads all payments and budgets, stores the month it has handled as
  `summary_sent_for` in the `spend` preferences, and posts through `Notifier`. The first run after install only
  stores the month.
- Nothing else here reads or writes storage.

## Verification

- Run from the repository root: `./gradlew :app:testDebugUnitTest --tests 'com.shubham.spendtracker.insights.*'`
- Every calculation here has a test; `MonthlySummaryWorker` has none.
