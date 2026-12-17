package com.shubham.spendtracker.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Nudges the user when their data isn't safely backed up: automatic backup was never set up, the last
 * backup failed, or it is more than [STALE_DAYS] days old (it should run weekly). Put off for a week.
 */
object BackupReminder {
    enum class Kind { NOT_SET_UP, FAILED, STALE }

    const val STALE_DAYS = 10L
    const val PUT_OFF_DAYS = 7L

    /** Nothing worth protecting yet: a handful of payments isn't worth a reminder. */
    const val MIN_PAYMENTS = 20

    private const val DAY_MS = 24 * 60 * 60 * 1000L
    private const val PREFS = "backup_reminder"
    private val _putOffUntil = MutableStateFlow<Long?>(null)

    fun putOffUntil(context: Context): StateFlow<Long?> {
        if (_putOffUntil.value == null) _putOffUntil.value = prefs(context).getLong("put_off_until", 0L)
        return _putOffUntil
    }

    fun putOff(context: Context, now: Long = System.currentTimeMillis()) {
        val until = now + PUT_OFF_DAYS * DAY_MS
        prefs(context).edit().putLong("put_off_until", until).apply()
        _putOffUntil.value = until
    }

    /** Which reminder to show, or null when backups are healthy, there is little to lose or it was put off. */
    fun due(backup: AutoBackup.State, payments: Int, putOffUntil: Long, now: Long): Kind? {
        if (payments < MIN_PAYMENTS || now < putOffUntil) return null
        return when {
            !backup.on -> Kind.NOT_SET_UP
            !backup.lastOk -> Kind.FAILED
            backup.lastAt == 0L || now - backup.lastAt > STALE_DAYS * DAY_MS -> Kind.STALE
            else -> null
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
