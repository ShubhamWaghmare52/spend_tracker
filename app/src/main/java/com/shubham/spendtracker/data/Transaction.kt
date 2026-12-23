package com.shubham.spendtracker.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType

@Entity(
    tableName = "transactions",
    indices = [Index("timestamp"), Index("upiRef"), Index("type", "category", "timestamp")],
)
data class Transaction(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val amountPaise: Long,
    val type: TxnType,
    val merchant: String?,
    val accountLast4: String?,
    val source: TxnSource,
    val sourceApp: String,
    val timestamp: Long,
    val upiRef: String?,
    val category: String,
    val rawText: String,
    /** The user's own note, e.g. "dinner with college friends". */
    val note: String? = null,
    /** Comma-separated tags, e.g. "Goa trip,Work". */
    val tags: String? = null,
) {
    val tagList: List<String> get() = Tags.parse(tags)
}

/** Category the user picked for a merchant; applied to that merchant's future payments. */
@Entity(tableName = "merchant_categories")
data class MerchantCategory(
    @PrimaryKey val merchantKey: String,
    val category: String,
)

/**
 * One friend's share of a payment the user made for a group. Settled when the friend pays
 * back (matched automatically from an incoming UPI credit, or marked by hand).
 */
@Entity(tableName = "splits", indices = [Index("txnId")])
data class Split(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val txnId: Long,
    val person: String,
    val sharePaise: Long,
    /** When it was paid back; null while outstanding. Stored as a time, not a row id, so re-imports can't break it. */
    val settledAt: Long? = null,
)

/** A debit the bank said is coming (autopay, mandate, EMI), from its notice SMS. See UpcomingParser. */
@Entity(tableName = "upcoming_debits", indices = [Index("dueAt")])
data class UpcomingDebit(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val amountPaise: Long,
    val payee: String?,
    /** Start of the day the money is due to leave. */
    val dueAt: Long,
    val accountLast4: String?,
    val sourceApp: String,
    val noticeAt: Long,
    val rawText: String,
)

/**
 * The name a UPI app showed for a UPI ID ("meera@okaxis" → "Meera S"), learned when its notification
 * and the bank's SMS for one payment were merged. Payments the bank names only by UPI ID show this name.
 */
@Entity(tableName = "payee_names")
data class PayeeName(
    /** The UPI ID, lowercased. */
    @PrimaryKey val vpa: String,
    val name: String,
)

/**
 * Display name the user picked for a multi-word or punctuated merchant ("SHRI GANESH TRAVELS" →
 * "Ganesh Travels"), keyed by normalized merchant key so future payments inherit it.
 */
@Entity(tableName = "merchant_aliases")
data class MerchantAlias(
    @PrimaryKey val aliasKey: String,
    val name: String,
)

/**
 * A payment the user removed, so reading its message or statement line again doesn't bring it back.
 * See TransactionRepository.delete.
 */
@Entity(tableName = "removed_payments", indices = [Index("amountPaise")])
data class RemovedPayment(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val amountPaise: Long,
    val type: TxnType,
    val source: TxnSource,
    val timestamp: Long,
    val upiRef: String?,
    val rawText: String,
)

object Tags {
    fun parse(raw: String?): List<String> =
        raw.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }

    fun join(tags: List<String>): String? = parse(tags.joinToString(",")).joinToString(",").ifEmpty { null }
}
