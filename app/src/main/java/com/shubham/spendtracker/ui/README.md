# UI (`com.shubham.spendtracker.ui`)

## Overview

All Jetpack Compose screens, shared components, theme and display formatting for the app. Screens hold
only UI state, such as filters, open sheets and the selected period. `MainActivity` collects the flows,
passes in data and callbacks, and decides which screen is shown. Writes leave through those callbacks
and through `TxnActions`.

`Theme.kt` is also used outside the UI. The `data`, `insights` and `widget` packages import `formatRupees`, `formatRupeesShort`, `formatTime` and `AmountMask` from here.

## Interface

### Screens

| Symbol | File | Role |
| --- | --- | --- |
| `HomeScreen` | `HomeScreen.kt` | Overview tab: hero, balances, "Coming up", gaps, nudges, charts, categories, top places |
| `TransactionsScreen` | `TransactionsScreen.kt` | Payments tab: search, `DateFilter`, filter chips, sort; list and details side by side from `TwoPaneMinWidth` (internal, 640 dp) |
| `SplitsScreen` | `SplitsScreen.kt` | Money friends owe, reminders, recently settled shares |
| `BudgetsScreen` | `BudgetsScreen.kt` | Monthly budget per category |
| `SortScreen` | `SortScreen.kt` | Categorises debits still in `Categorizer.OTHER`, grouped by payee |
| `WrappedScreen` | `WrappedScreen.kt` | Month in review, from `Wrapped.compute` |
| `SettingsScreen` | `SettingsScreen.kt` | Appearance, privacy, alerts, statements, backup, help |
| `LockScreen` | `LockScreen.kt` | Full-screen cover while the app is locked |

### State and actions

- `OverviewViewModel.insights`: `StateFlow<OverviewInsights>` with balances, upcoming debits, gaps, savings,
  recurring payments, the monthly review and the unsorted count.
- `TxnActions` (`Components.kt`): callbacks for changing payments, from payment details, the Splits
  screen and the add-payment dialog, such as `setCategory`,
  `delete`, `saveNote`, `split`, `setSettled`, `renamePayee` and `addPayment`.
- `LocalAppLocked` (`LockScreen.kt`): whether the app is locked. `MainActivity` provides it.
- `Period` (`HomeScreen.kt`): `TODAY`, `WEEK`, `MONTH`.
- `DateFilter` (`DateFilter.kt`): `AllTime`, `Month` or `Range`, with `window`, `label`, `encode` and `decode`.

### Shared components

- `Components.kt`: `TxnRow`, `TxnDetailSheet`, `TxnDetailContent`, `PaymentListSheet` with `PaymentQuery`,
  `AmountDialog`, `CategoryAvatar`, `MerchantAvatar`, `amountText`, `amountColor`, `payeeLabel`.
- `HeroCard.kt`: `HeroCard`, `EyeToggle` (internal).
- `AddPayment.kt`: `AddPaymentDialog`, `BalanceCheckCard`.
- `Motion.kt`: `Entrance`, `CountUpRupees`, `rememberGrowth`, `EaseOutEmphasized`.
- `AppIcons.kt`: `AppIcons.Group`, `PieChart`, `FilterList`.

### Theme and formatting

- `SpendTheme(dark, palette)` picks one of three brands by `AppSettings.Palette`. `paletteSwatch` returns
  a palette's gradient for the picker in Settings.
- `BrandGradientStart`, `BrandGradientEnd`, `CreditGreen`, `SpendCoral` and `WarnAmber` follow the active theme.
- `categoryColor` and `categoryEmoji` look up by category name, with a fallback for unknown names.
- `formatRupees`, `formatRupeesShort` (whole rupees), `formatDay`, `formatTime`, `formatDateTime`, `relativeDay`.

### Pure helpers

- `payeeName` / `PayeeNames.display`: a readable payee from a raw bank name or UPI ID.
- `monogram`: avatar initials. `monogramSlot` has no caller in main code.
- `uncategorisedCount` (`SortScreen.kt`).
- Internal (all but `gapWindow` have tests): `ringTarget`, `previousWindow`, `cleanAmount`, `isPastOrToday`, `paymentFor`,
  `gapWindow`, `budgetCategoryOrder`.

## Invariants

- **Nothing above the lock screen.** Sheets, dialogs and menus are separate windows, so they must not be
  composed while `LocalAppLocked.current` is true. Put them in `WhenUnlocked`, which also brings back what was
  typed. Windows opened
  inside `TxnDetailContent`, such as `SplitDialog`, rely on the host leaving that content out.
- **Anything typed is `rememberSaveable`**, so it outlives a lock or a turn of the screen (not the PDF password).
  A sheet has its own saved state, so `TxnDetailSheet` hands its content the screen's.
- **Amounts are paise in a `Long`.** Format them with `formatRupees` or `formatRupeesShort`, which honour
  `AmountMask.hidden`. Pass `maskable = false` only where the real value is needed, such as notifications,
  or widget content that has already applied the privacy rules. Show an original message through `shownMessage`. Payment search compares raw amounts instead.
- **Sums use `counted`** (`data/Paybacks.kt`), where paid-back shares are taken off; lists show the real rows.
- **Self transfers are not spending.** Totals exclude `Categorizer.SELF`. `PaymentQuery.matches` does not
  exclude it, so lists can show self transfers that the totals leave out.
- **Weeks start on Sunday** (`startDate` in `HomeScreen.kt`).
- **`previousWindow` never runs past the start of the current period**, even when the previous month is shorter.
- **`DateFilter.Range` includes both end dates.** `decode` falls back to `AllTime` for text it can't read.
- **Material date pickers work in UTC midnights.** Convert at the edges, as `RangePickerDialog` and
  `AddPaymentDialog` do.
- **`payeeName` never changes the stored merchant.** Matching uses `Categorizer.merchantKey`
  or `payeeKey`.
- **`budgetCategoryOrder` compares `Long` with `Long`** (`0L`, not `0`). Mixed types throw `ClassCastException`.
- **Budgets exclude `Categorizer.INCOME` and `Categorizer.SELF`.**

## Side Effects

- No direct database, preference or network access in the composables. Changes go through callbacks.
- `OverviewViewModel` reads `repository.transactions`, `repository.splits`, `repository.upcoming`, `DismissedGaps` and
  `DismissedRecurring`. It computes on `Dispatchers.Default`, checks the date every minute while collected,
  and stops 5 seconds after the last collector leaves.
- `SplitsScreen` opens the system share chooser with the text from `Reminder.text`.
- `SetupCard` in `HomeScreen.kt` opens the system App info page.
- `AmountMask.hidden` is process-wide Compose state. `AppSettings` sets it; changing it redraws masked amounts.

## Verification

Run from the repository root:

```sh
./gradlew :app:testDebugUnitTest --tests 'com.shubham.spendtracker.ui.*'
```

Tests are in `app/src/test/java/com/shubham/spendtracker/ui`. `UiPolishTest` covers the composables; the
others cover the pure helpers. `BankLabelTest` is in the same package but tests `parser` functions.
