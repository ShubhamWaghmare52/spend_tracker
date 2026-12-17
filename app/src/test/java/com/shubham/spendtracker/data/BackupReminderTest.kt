package com.shubham.spendtracker.data

import android.net.Uri
import com.shubham.spendtracker.data.BackupReminder.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BackupReminderTest {
    private val day = 24 * 60 * 60 * 1000L
    private val now = 1_800_000_000_000L
    private val folder = Uri.EMPTY
    private fun on(lastAt: Long, ok: Boolean = true) = AutoBackup.State(folder = folder, lastAt = lastAt, lastOk = ok)

    @Test fun suggestsSettingUpOnceThereIsHistoryWorthSaving() {
        assertEquals(Kind.NOT_SET_UP, BackupReminder.due(AutoBackup.State(), 500, 0L, now))
        assertNull(BackupReminder.due(AutoBackup.State(), 5, 0L, now))
    }

    @Test fun healthyWeeklyBackupSaysNothing() {
        assertNull(BackupReminder.due(on(now - 3 * day), 500, 0L, now))
        assertNull(BackupReminder.due(on(now - 10 * day), 500, 0L, now))
    }

    @Test fun staleOrFailedBackupIsFlagged() {
        assertEquals(Kind.STALE, BackupReminder.due(on(now - 11 * day), 500, 0L, now))
        assertEquals(Kind.STALE, BackupReminder.due(on(0L), 500, 0L, now))
        assertEquals(Kind.FAILED, BackupReminder.due(on(now - day, ok = false), 500, 0L, now))
    }

    @Test fun puttingItOffSilencesItForAWeek() {
        assertNull(BackupReminder.due(AutoBackup.State(), 500, now + day, now))
        assertEquals(Kind.NOT_SET_UP, BackupReminder.due(AutoBackup.State(), 500, now - 1, now))
    }
}
