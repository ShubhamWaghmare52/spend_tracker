package com.shubham.spendtracker.statement

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.LocalDate
import java.time.YearMonth

/**
 * When the last statement was imported, and whether this month's reminder was put off. Banks don't send
 * an SMS for small UPI payments, so a statement every month or so fills in what the app couldn't see.
 */
object StatementReminder {
    data class State(val lastImportAt: Long = 0L, val putOffMonth: String? = null)

    private const val PREFS = "statement"
    private val _state = MutableStateFlow<State?>(null)

    fun state(context: Context): StateFlow<State?> {
        if (_state.value == null) _state.value = read(context)
        return _state
    }

    fun imported(context: Context, at: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong("last_import", at).apply()
        _state.value = read(context)
    }

    fun putOff(context: Context, today: LocalDate = LocalDate.now()) {
        prefs(context).edit().putString("put_off", YearMonth.from(today).toString()).apply()
        _state.value = read(context)
    }

    /**
     * Whether to suggest importing: in the first ten days of a month (last month's statement is complete),
     * when nothing was imported in the last [MIN_DAYS] days and the reminder wasn't put off this month.
     */
    fun due(state: State, today: LocalDate, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Boolean {
        if (today.dayOfMonth > 10) return false
        if (state.putOffMonth == YearMonth.from(today).toString()) return false
        if (state.lastImportAt == 0L) return true
        return java.time.Instant.ofEpochMilli(state.lastImportAt).atZone(zone).toLocalDate().plusDays(MIN_DAYS) <= today
    }

    private const val MIN_DAYS = 20L

    private fun read(context: Context) = State(prefs(context).getLong("last_import", 0L), prefs(context).getString("put_off", null))
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
