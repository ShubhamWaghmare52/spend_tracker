package com.shubham.spendtracker.data

import android.content.Context

/**
 * The settings, limits, budgets and hidden suggestions that go into a backup with the payments.
 * App lock is left out: turning it on needs the user to unlock the phone it's on.
 */
object SettingsBackup {
    private const val SETTING = "setting"
    private const val BUDGET = "budget"
    private const val HIDDEN_GAP = "hidden gap"
    private const val HIDDEN_REPEATING = "hidden repeating"
    private const val HIDDEN_SPLIT = "hidden split"

    /** Everything the user has changed from its default. */
    fun read(context: Context): List<CsvBackup.Extra> = buildList {
        fun setting(key: String, value: Any, default: Any) {
            if (value != default) add(CsvBackup.Extra(SETTING, key, value.toString()))
        }
        val now = AppSettings.current(context)
        val fresh = AppSettings.Values()
        setting("hide_amounts", now.hideAmounts, fresh.hideAmounts)
        setting("show_balances", now.showBalances, fresh.showBalances)
        setting("unusual_alerts", now.unusualAlerts, fresh.unusualAlerts)
        setting("theme", now.theme.name, fresh.theme.name)
        setting("palette", now.palette.name, fresh.palette.name)
        setting("upi_id", now.upiId, fresh.upiId)
        setting("daily_limit", DailyLimit.limit(context).value, 0L)
        setting("low_balance", LowBalance.threshold(context).value, LowBalance.DEFAULT_PAISE)
        Budgets.current(context).forEach { (category, paise) -> add(CsvBackup.Extra(BUDGET, category, paise.toString())) }
        DismissedGaps.keys(context).value.orEmpty().forEach { add(CsvBackup.Extra(HIDDEN_GAP, it, "")) }
        DismissedRecurring.keys(context).value.orEmpty().forEach { add(CsvBackup.Extra(HIDDEN_REPEATING, it, "")) }
        DismissedSplitSuggestions.keys(context).value.orEmpty().forEach { add(CsvBackup.Extra(HIDDEN_SPLIT, it, "")) }
    }

    /**
     * Brings settings back where this phone still has the default, so nothing the user chose here is replaced.
     * Returns how many settings and budgets changed. Values this version can't read are skipped.
     */
    fun restore(context: Context, extras: List<CsvBackup.Extra>): Int {
        var changed = 0
        val saved = extras.filter { it.kind == SETTING }.associate { it.key to it.value }
        val fresh = AppSettings.Values()
        val now = AppSettings.current(context)
        fun <T> pick(current: T, default: T, backup: T?): T = if (current == default && backup != null && backup != default) backup.also { changed++ } else current
        val next = now.copy(
            hideAmounts = pick(now.hideAmounts, fresh.hideAmounts, saved["hide_amounts"]?.toBooleanStrictOrNull()),
            showBalances = pick(now.showBalances, fresh.showBalances, saved["show_balances"]?.toBooleanStrictOrNull()),
            unusualAlerts = pick(now.unusualAlerts, fresh.unusualAlerts, saved["unusual_alerts"]?.toBooleanStrictOrNull()),
            theme = pick(now.theme, fresh.theme, AppSettings.ThemeMode.entries.find { it.name == saved["theme"] }),
            palette = pick(now.palette, fresh.palette, AppSettings.Palette.entries.find { it.name == saved["palette"] }),
            upiId = pick(now.upiId, fresh.upiId, saved["upi_id"]?.takeIf(Reminder::isUpiId)),
        )
        if (next != now) AppSettings.update(context) { next }

        val limit = DailyLimit.limit(context).value
        pick(limit, 0L, saved["daily_limit"]?.toLongOrNull()?.takeIf { it > 0 }).let { if (it != limit) DailyLimit.setLimit(context, it) }
        val low = LowBalance.threshold(context).value
        pick(low, LowBalance.DEFAULT_PAISE, saved["low_balance"]?.toLongOrNull()?.takeIf { it >= 0 }).let { if (it != low) LowBalance.setThreshold(context, it) }

        val budgets = Budgets.current(context)
        for (x in extras.filter { it.kind == BUDGET && it.key !in budgets }) {
            val paise = x.value.toLongOrNull()?.takeIf { it > 0 } ?: continue
            Budgets.set(context, x.key, paise)
            changed++
        }
        extras.forEach {
            when (it.kind) {
                HIDDEN_GAP -> DismissedGaps.dismiss(context, it.key)
                HIDDEN_REPEATING -> DismissedRecurring.dismiss(context, it.key)
                HIDDEN_SPLIT -> DismissedSplitSuggestions.dismiss(context, it.key)
            }
        }
        return changed
    }
}
