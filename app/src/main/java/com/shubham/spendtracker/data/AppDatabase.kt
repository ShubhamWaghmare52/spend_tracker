package com.shubham.spendtracker.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.shubham.spendtracker.parser.TxnType
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionDao {
    @Query("SELECT * FROM transactions ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<Transaction>>

    @Query("SELECT * FROM transactions WHERE timestamp BETWEEN :from AND :to OR (upiRef IS NOT NULL AND upiRef = :upiRef)")
    suspend fun candidates(from: Long, to: Long, upiRef: String?): List<Transaction>

    @Query("SELECT * FROM transactions WHERE upiRef = :upiRef")
    suspend fun byUpiRef(upiRef: String): List<Transaction>

    @Insert
    suspend fun insert(txn: Transaction): Long

    @Update
    suspend fun update(txn: Transaction)

    @Delete
    suspend fun delete(txn: Transaction)

    @Query("SELECT * FROM transactions WHERE type = 'DEBIT' AND category != :excluded AND timestamp >= :from")
    suspend fun debitsSince(from: Long, excluded: String): List<Transaction>

    // Rows the user has added a note, tags or a split to are left out: they're kept, and the re-scan merges into them.
    @Query(
        "SELECT * FROM transactions WHERE source = 'SMS' AND timestamp >= :since AND note IS NULL AND tags IS NULL " +
            "AND id NOT IN (SELECT txnId FROM splits)",
    )
    suspend fun smsImportsSince(since: Long): List<Transaction>

    @Delete
    suspend fun deleteAll(txns: List<Transaction>)

    @Query("UPDATE transactions SET note = :note, tags = :tags WHERE id = :id")
    suspend fun updateNote(id: Long, note: String?, tags: String?)

    @Query("SELECT * FROM splits ORDER BY id")
    fun observeSplits(): Flow<List<Split>>

    @Query("SELECT * FROM splits")
    suspend fun allSplits(): List<Split>

    @Query("SELECT * FROM splits WHERE txnId = :txnId")
    suspend fun splitsFor(txnId: Long): List<Split>

    /** Unpaid shares of payments made up to [until]. */
    @Query(
        "SELECT s.* FROM splits s JOIN transactions t ON t.id = s.txnId " +
            "WHERE s.settledAt IS NULL AND t.timestamp <= :until",
    )
    suspend fun outstandingSplits(until: Long): List<Split>

    @Insert
    suspend fun insertSplits(splits: List<Split>)

    @Update
    suspend fun updateSplit(split: Split)

    @Query("DELETE FROM splits WHERE txnId = :txnId")
    suspend fun deleteSplitsFor(txnId: Long)

    @Query("SELECT * FROM transactions ORDER BY timestamp")
    suspend fun all(): List<Transaction>

    @Query("SELECT * FROM transactions WHERE category = :category")
    suspend fun inCategory(category: String): List<Transaction>

    @Query("SELECT * FROM transactions WHERE type = 'DEBIT' AND category != :excluded AND merchant IS NOT NULL")
    suspend fun debitsNotIn(excluded: String): List<Transaction>

    @Query("SELECT * FROM transactions WHERE type = 'DEBIT' AND merchant IS NOT NULL")
    suspend fun debitsWithMerchant(): List<Transaction>

    @Query("SELECT * FROM transactions WHERE merchant IS NOT NULL")
    suspend fun withMerchant(): List<Transaction>

    @Query("UPDATE transactions SET category = :category WHERE id IN (:ids)")
    suspend fun setCategoryForIds(ids: List<Long>, category: String)

    @Query("UPDATE transactions SET merchant = :name WHERE id IN (:ids)")
    suspend fun setMerchantForIds(ids: List<Long>, name: String)

    /** Each source and account number seen, to tell how many accounts the user has at each bank. */
    @Query("SELECT DISTINCT sourceApp, accountLast4 FROM transactions WHERE accountLast4 IS NOT NULL")
    suspend fun accountSources(): List<AccountSource>

    @Query(
        "UPDATE transactions SET accountLast4 = COALESCE(accountLast4, :accountLast4), upiRef = COALESCE(upiRef, :upiRef), " +
            "merchant = COALESCE(NULLIF(merchant, ''), :merchant) WHERE id = :id",
    )
    suspend fun enrichDetails(id: Long, accountLast4: String?, upiRef: String?, merchant: String? = null)

    @Query("SELECT category FROM merchant_categories WHERE merchantKey = :key")
    suspend fun merchantCategory(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMerchantCategory(mc: MerchantCategory)

    @Query("SELECT * FROM upcoming_debits ORDER BY dueAt")
    fun observeUpcoming(): Flow<List<UpcomingDebit>>

    @Query("SELECT * FROM upcoming_debits WHERE amountPaise = :amountPaise AND dueAt = :dueAt AND sourceApp = :sourceApp")
    suspend fun sameUpcoming(amountPaise: Long, dueAt: Long, sourceApp: String): List<UpcomingDebit>

    @Insert
    suspend fun insertUpcoming(u: UpcomingDebit): Long

    @Query("DELETE FROM upcoming_debits WHERE dueAt < :before")
    suspend fun deleteUpcomingBefore(before: Long)

    @Query("SELECT * FROM upcoming_debits WHERE amountPaise = :amountPaise AND dueAt = :dueAt")
    suspend fun upcomingOn(amountPaise: Long, dueAt: Long): List<UpcomingDebit>

    @Query("DELETE FROM upcoming_debits WHERE id = :id")
    suspend fun deleteUpcoming(id: Long)

    @Query("SELECT name FROM payee_names WHERE vpa = :vpa")
    suspend fun payeeName(vpa: String): String?

    @Query("SELECT * FROM payee_names")
    suspend fun payeeNames(): List<PayeeName>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePayeeName(p: PayeeName)

    @Query("DELETE FROM payee_names WHERE vpa = :vpa")
    suspend fun deletePayeeName(vpa: String)

    /** Gives every payment to [vpa] that's still named by the UPI ID its UPI app's name. */
    @Query("UPDATE transactions SET merchant = :name WHERE LOWER(merchant) = :vpa")
    suspend fun renamePayee(vpa: String, name: String)

    @Query("SELECT name FROM merchant_aliases WHERE aliasKey = :key")
    suspend fun merchantAlias(key: String): String?

    @Query("SELECT * FROM merchant_aliases")
    suspend fun merchantAliases(): List<MerchantAlias>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMerchantAlias(alias: MerchantAlias)

    @Query("DELETE FROM merchant_aliases WHERE aliasKey = :key")
    suspend fun deleteMerchantAlias(key: String)

    @Query("SELECT * FROM merchant_categories")
    suspend fun merchantCategories(): List<MerchantCategory>

    @Insert
    suspend fun insertRemoved(r: RemovedPayment)

    @Query("SELECT * FROM removed_payments WHERE amountPaise = :amountPaise AND type = :type")
    suspend fun removedOf(amountPaise: Long, type: TxnType): List<RemovedPayment>

    @Query("SELECT * FROM removed_payments")
    suspend fun allRemoved(): List<RemovedPayment>

    @Query("DELETE FROM removed_payments WHERE id = :id")
    suspend fun deleteRemoved(id: Long)
}

data class AccountSource(val sourceApp: String, val accountLast4: String?)

@Database(
    entities = [Transaction::class, MerchantCategory::class, Split::class, UpcomingDebit::class, PayeeName::class, MerchantAlias::class, RemovedPayment::class],
    version = 6,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun transactions(): TransactionDao

    companion object {
        /** v2: notes and tags on payments, and split expenses. SQL copied from Room's exported schema. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `transactions` ADD COLUMN `note` TEXT")
                db.execSQL("ALTER TABLE `transactions` ADD COLUMN `tags` TEXT")
                db.execSQL(SPLITS_TABLE)
                db.execSQL(SPLITS_INDEX)
            }
        }

        /** v3: upcoming debits from bank notices, and payee names learned from UPI apps. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `upcoming_debits` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`amountPaise` INTEGER NOT NULL, `payee` TEXT, `dueAt` INTEGER NOT NULL, `accountLast4` TEXT, " +
                        "`sourceApp` TEXT NOT NULL, `noticeAt` INTEGER NOT NULL, `rawText` TEXT NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_upcoming_debits_dueAt` ON `upcoming_debits` (`dueAt`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `payee_names` (`vpa` TEXT NOT NULL, `name` TEXT NOT NULL, PRIMARY KEY(`vpa`))")
            }
        }

        /** v4: composite index for period/category spend queries. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_type_category_timestamp` ON `transactions` (`type`, `category`, `timestamp`)")
            }
        }

        /** v5: persistent aliases for renamed multi-word merchants. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `merchant_aliases` (`aliasKey` TEXT NOT NULL, `name` TEXT NOT NULL, PRIMARY KEY(`aliasKey`))")
            }
        }

        /** v6: payments the user removed, so a re-scan doesn't bring them back. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `removed_payments` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`amountPaise` INTEGER NOT NULL, `type` TEXT NOT NULL, `source` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, " +
                        "`upiRef` TEXT, `rawText` TEXT NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_removed_payments_amountPaise` ON `removed_payments` (`amountPaise`)")
            }
        }

        const val SPLITS_TABLE = "CREATE TABLE IF NOT EXISTS `splits` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
            "`txnId` INTEGER NOT NULL, `person` TEXT NOT NULL, `sharePaise` INTEGER NOT NULL, `settledAt` INTEGER)"
        const val SPLITS_INDEX = "CREATE INDEX IF NOT EXISTS `index_splits_txnId` ON `splits` (`txnId`)"

        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "spend.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .build()
    }
}
