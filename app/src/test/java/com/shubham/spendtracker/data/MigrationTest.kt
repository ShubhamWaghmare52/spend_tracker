package com.shubham.spendtracker.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Upgrades a database from every earlier version with an exported schema (2 onwards; 1 predates
 * exporting) with the app's migrations, checks the result matches the schema Room expects, and that
 * payments and splits survive. A mismatch here would crash the app on update.
 */
@RunWith(RobolectricTestRunner::class)
// A plain Application: the app's own one schedules background work, which tests don't need.
@Config(sdk = [34], application = android.app.Application::class)
class MigrationTest {
    private val name = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test fun fromVersion2() {
        helper.createDatabase(name, 2).use { db ->
            db.execSQL(
                "INSERT INTO transactions (id, amountPaise, type, merchant, accountLast4, source, sourceApp, timestamp, upiRef, category, rawText, note, tags) " +
                    "VALUES (1, 25000, 'DEBIT', 'Swiggy', '1234', 'SMS', 'AD-HDFCBK-S', 1760000000000, NULL, 'Food', 'Sent Rs.250', 'lunch', 'Work')",
            )
            db.execSQL("INSERT INTO splits (txnId, person, sharePaise, settledAt) VALUES (1, 'Rahul', 12500, NULL)")
        }
        helper.runMigrationsAndValidate(name, 6, true, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5, AppDatabase.MIGRATION_5_6).close()
        assertSurvives()
    }

    @Test fun fromVersion3() {
        helper.createDatabase(name, 3).use { db ->
            db.execSQL(
                "INSERT INTO transactions (id, amountPaise, type, merchant, accountLast4, source, sourceApp, timestamp, upiRef, category, rawText, note, tags) " +
                    "VALUES (1, 25000, 'DEBIT', 'Swiggy', '1234', 'SMS', 'AD-HDFCBK-S', 1760000000000, NULL, 'Food', 'Sent Rs.250', 'lunch', 'Work')",
            )
            db.execSQL("INSERT INTO splits (txnId, person, sharePaise, settledAt) VALUES (1, 'Rahul', 12500, NULL)")
        }
        helper.runMigrationsAndValidate(name, 6, true, AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5, AppDatabase.MIGRATION_5_6).close()
        assertSurvives()
    }

    @Test fun fromVersion4() {
        helper.createDatabase(name, 4).use { db ->
            db.execSQL(
                "INSERT INTO transactions (id, amountPaise, type, merchant, accountLast4, source, sourceApp, timestamp, upiRef, category, rawText, note, tags) " +
                    "VALUES (1, 25000, 'DEBIT', 'Swiggy', '1234', 'SMS', 'AD-HDFCBK-S', 1760000000000, NULL, 'Food', 'Sent Rs.250', 'lunch', 'Work')",
            )
            db.execSQL("INSERT INTO splits (txnId, person, sharePaise, settledAt) VALUES (1, 'Rahul', 12500, NULL)")
        }
        helper.runMigrationsAndValidate(name, 6, true, AppDatabase.MIGRATION_4_5, AppDatabase.MIGRATION_5_6).close()
        assertSurvives()
    }

    @Test fun fromVersion5() {
        helper.createDatabase(name, 5).use { db ->
            db.execSQL(
                "INSERT INTO transactions (id, amountPaise, type, merchant, accountLast4, source, sourceApp, timestamp, upiRef, category, rawText, note, tags) " +
                    "VALUES (1, 25000, 'DEBIT', 'Swiggy', '1234', 'SMS', 'AD-HDFCBK-S', 1760000000000, NULL, 'Food', 'Sent Rs.250', 'lunch', 'Work')",
            )
            db.execSQL("INSERT INTO splits (txnId, person, sharePaise, settledAt) VALUES (1, 'Rahul', 12500, NULL)")
        }
        helper.runMigrationsAndValidate(name, 6, true, AppDatabase.MIGRATION_5_6).close()
        assertSurvives()
    }

    private fun assertSurvives() = runBlocking {
        val db = Room.databaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5, AppDatabase.MIGRATION_5_6)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.transactions()
            assertEquals("Swiggy", dao.all().single().merchant)
            assertEquals("Rahul", dao.allSplits().single().person)
            dao.savePayeeName(PayeeName("meera@okaxis", "Meera S"))
            assertEquals("Meera S", dao.payeeName("meera@okaxis"))
            dao.saveMerchantAlias(MerchantAlias("shriganeshtravels", "Ganesh Travels"))
            assertEquals("Ganesh Travels", dao.merchantAlias("shriganeshtravels"))
            assertEquals(0, dao.allRemoved().size)
        } finally {
            db.close()
        }
    }
}
