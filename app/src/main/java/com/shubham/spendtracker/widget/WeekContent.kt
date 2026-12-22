package com.shubham.spendtracker.widget

import com.shubham.spendtracker.data.DailyLimit
import com.shubham.spendtracker.ui.AmountMask
import com.shubham.spendtracker.ui.formatRupeesShort

/**
 * What the 2×2 "This week" widget shows: the week's total and a bar for each day, Sunday first
 * (the Overview's week). Kept free of Android types so it can be unit-tested.
 */
data class WeekContent(
    val amount: String,
    val detail: String,
    /** Each day's bar height, 0..1 of the busiest day; empty when amounts are hidden. */
    val bars: List<Float>,
    /** Each day's colour level against the daily limit (OK when there's no limit). */
    val levels: List<DailyLimit.Level>,
    /** Which bar is today, 0 = Sunday. */
    val today: Int,
    /** Each day's amount for above its bar on a big widget; blank for no spending or when hidden. */
    val labels: List<String> = List(DAYS) { "" },
) {
    companion object {
        const val DAYS = 7

        /** [daySpent] holds this week's seven days, Sunday first; days after today are 0. */
        fun of(daySpent: List<Long>, today: Int, limitPaise: Long, appLock: Boolean, hideAmounts: Boolean): WeekContent {
            require(daySpent.size == DAYS)
            val flat = List(DAYS) { 0f }
            val ok = List(DAYS) { DailyLimit.Level.OK }
            // Bar heights would give the pattern away just as amounts would.
            if (appLock) return WeekContent(AmountMask.MASKED, "Unlock the app to see this week", flat, ok, today)
            if (hideAmounts) return WeekContent(AmountMask.MASKED, "Amounts hidden", flat, ok, today)

            fun rupees(p: Long) = formatRupeesShort(p, maskable = false)
            val max = daySpent.max()
            val bars = daySpent.map { if (max > 0) it.toFloat() / max else 0f }
            val levels = daySpent.map { DailyLimit.level(it, limitPaise) }
            val todaySpent = daySpent[today]
            val detail = when {
                limitPaise <= 0 -> "Today ${rupees(todaySpent)}"
                todaySpent == limitPaise -> "Today ${rupees(todaySpent)} · limit reached"
                levels[today] == DailyLimit.Level.OVER -> "Today ${rupees(todaySpent)} · over limit"
                else -> "Today ${rupees(todaySpent)} · ${rupees(limitPaise - todaySpent)} left"
            }
            val labels = daySpent.map { if (it > 0) rupees(it) else "" }
            return WeekContent(rupees(daySpent.sum()), detail, bars, levels, today, labels)
        }
    }
}
