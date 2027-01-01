# widget

## Overview

The app's two home screen widgets, built with `AppWidgetProvider` and `RemoteViews`:

- `SpendWidget`: today's spending against the daily limit, drawn as a ring.
- `SpendWeekWidget`: this week's total with one bar per day, Sunday first.

What each widget says is decided in plain Kotlin classes (`WidgetContent`, `WeekContent`) that use no Android
types, so the wording, levels and privacy rules can be unit-tested. The provider classes load data and draw.

## Interface

| Symbol | File | Role |
| --- | --- | --- |
| `SpendWidget.refresh(context)` | `SpendWidget.kt` | Redraws every placed widget of both kinds; the call to use from outside |
| `SpendWeekWidget.refresh(context)` | `SpendWeekWidget.kt` | Redraws the week widgets; called by `SpendWidget.refresh` |
| `WidgetContent.of(spentPaise, limitPaise, appLock, hideAmounts)` | `WidgetContent.kt` | Amount, detail line, ring fraction and level for today |
| `WeekContent.of(daySpent, today, limitPaise, appLock, hideAmounts)` | `WeekContent.kt` | Week total, detail line, bars, levels and labels |
| `SpendWidget.levelColor(level)` | `SpendWidget.kt` | Colour for a `DailyLimit.Level`; internal, shared by both widgets |
| `SpendWidget.background(context)` | `SpendWidget.kt` | Card drawable for the chosen palette; internal, shared by both widgets |

Both providers are registered in `app/src/main/AndroidManifest.xml`. Their sizes and update period are in
`res/xml/spend_widget_info.xml` and `res/xml/spend_week_widget_info.xml`, and their layouts are
`res/layout/widget_spend.xml` and `res/layout/widget_week.xml`.

### When widgets redraw

- `SpendApp.onCreate` collects payments, splits, the daily limit and app settings, and calls `SpendWidget.refresh`
  after a 150 ms debounce.
- `MainActivity` calls `SpendWidget.refresh` directly in several places.
- The system calls `onUpdate` on the 30-minute `updatePeriodMillis`, which mainly moves "today" past midnight.
- `SpendWeekWidget.onAppWidgetOptionsChanged` redraws when the widget is resized.

## Invariants

- With app lock on or amounts hidden, no amount, ring progress, bar height, label or limit level may show:
  `WidgetContent.of` and `WeekContent.of` return `AmountMask.MASKED`, zero values and `Level.OK`. App lock is
  checked first.
- Content classes format amounts with `maskable = false`, because they have already applied the privacy rules.
- `WeekContent.of` requires exactly `WeekContent.DAYS` (7) values, Sunday first; `today` is 0 for Sunday.
- `WeekContent.bars` are fractions of the busiest day, not of the limit. `WidgetContent.fraction` is the share
  of the limit, held between 0 and 1.
- Totals leave out transfers between the user's own accounts (`TransactionRepository.spentSince` and
  `debitsSince`).
- Each placed week widget is drawn at its own size. When short, it drops the "Today" line first and then the
  bars (`SpendWeekWidget.build`).
- `onUpdate` and `onAppWidgetOptionsChanged` run on `SpendApp.appScope` and must call `finish()` on their
  `goAsync` result, which they do in a `finally` block.

## Side Effects

- Reads payments through `TransactionRepository`, plus `DailyLimit` and `AppSettings`. Writes no stored data.
- Pushes `RemoteViews` through `AppWidgetManager.updateAppWidget`, including bitmaps drawn for the ring and
  bars.
- Sets a tap action on each widget that opens `MainActivity` (request code 0 for today, 1 for the week).
- `refresh` returns before querying payments for a widget kind that has none placed.

## Dependencies

- `data.DailyLimit`, `data.AppSettings`, `data.TransactionRepository`
- `ui.AmountMask`, `ui.formatRupeesShort`
- `SpendApp` (`repository`, `appScope`) and `MainActivity`

## Verification

Run from the repository root:

```sh
./gradlew :app:testDebugUnitTest --tests 'com.shubham.spendtracker.widget.*'
```

The tests cover `WidgetContent` and `WeekContent`; the provider classes and drawing have no tests in this
package.
