package com.shubham.spendtracker.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An empty in-memory database and a repository on it, for the tests that need both. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
abstract class RepositoryTest {
    protected lateinit var db: AppDatabase
    protected lateinit var repo: TransactionRepository

    private fun newDb() = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java).allowMainThreadQueries().build()

    @Before fun openDb() {
        db = newDb()
        repo = TransactionRepository(db.transactions())
    }

    @After fun closeDb() = db.close()

    /** A second, empty phone: for restoring a backup made on the first. */
    protected suspend fun freshRepo(block: suspend (TransactionRepository, AppDatabase) -> Unit) {
        val other = newDb()
        try { block(TransactionRepository(other.transactions()), other) } finally { other.close() }
    }
}
