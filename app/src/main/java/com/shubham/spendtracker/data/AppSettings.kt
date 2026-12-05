package com.shubham.spendtracker.data

import android.content.Context
import com.shubham.spendtracker.ui.AmountMask
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** User preferences that aren't tied to one screen. */
object AppSettings {
    enum class ThemeMode { SYSTEM, LIGHT, DARK }

    /** The app's colours: ink and mint (indigo), the original teal, or warm charcoal with amber. */
    enum class Palette(val label: String) { INK("Ink and mint"), TEAL("Teal"), CHARCOAL("Warm charcoal") }

    data class Values(
        /** Ask for fingerprint / face / screen lock when opening the app. */
        val appLock: Boolean = false,
        /** Privacy mode: show amounts as ₹•••• in the app and widget. */
        val hideAmounts: Boolean = false,
        /** Show the bank balances card on the Overview. */
        val showBalances: Boolean = true,
        /** Notify about payments that look out of character. */
        val unusualAlerts: Boolean = true,
        /** Follow the phone's dark mode, or force light / dark. */
        val theme: ThemeMode = ThemeMode.SYSTEM,
        /** The user's own UPI ID, added to split reminders so friends can pay straight back. */
        val upiId: String = "",
        /** Colour scheme, applied at once across the app and widget. */
        val palette: Palette = Palette.INK,
    )

    private const val PREFS = "settings"
    private val _values = MutableStateFlow<Values?>(null)

    fun values(context: Context): StateFlow<Values?> {
        if (_values.value == null) publish(load(context))
        return _values
    }

    fun current(context: Context): Values = values(context).value ?: Values()

    fun update(context: Context, change: (Values) -> Values) {
        val next = change(current(context))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("app_lock", next.appLock)
            .putBoolean("hide_amounts", next.hideAmounts)
            .putBoolean("show_balances", next.showBalances)
            .putBoolean("unusual_alerts", next.unusualAlerts)
            .putString("theme", next.theme.name)
            .putString("upi_id", next.upiId)
            .putString("palette", next.palette.name)
            .apply()
        publish(next)
    }

    private fun publish(v: Values) {
        _values.value = v
        AmountMask.hidden = v.hideAmounts
    }

    private fun load(context: Context): Values {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Values(
            appLock = p.getBoolean("app_lock", false),
            hideAmounts = p.getBoolean("hide_amounts", false),
            showBalances = p.getBoolean("show_balances", true),
            unusualAlerts = p.getBoolean("unusual_alerts", true),
            theme = runCatching { ThemeMode.valueOf(p.getString("theme", null) ?: "") }.getOrDefault(ThemeMode.SYSTEM),
            upiId = p.getString("upi_id", null).orEmpty(),
            palette = runCatching { Palette.valueOf(p.getString("palette", null) ?: "") }.getOrDefault(Palette.INK),
        )
    }
}
