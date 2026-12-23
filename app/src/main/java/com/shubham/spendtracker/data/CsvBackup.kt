package com.shubham.spendtracker.data

import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Backup format: a plain CSV that opens in any spreadsheet. `timestamp` (epoch ms) is the
 * source of truth on import; `date` is only for people reading the file.
 */
object CsvBackup {
    val HEADER = listOf(
        "date", "type", "amount", "merchant", "category", "account", "upi_ref",
        "source", "source_app", "timestamp", "message", "note", "tags", "splits",
    )

    // Backups made before notes and tags existed, and before splits were backed up (1.7 and older).
    private val HEADER_V1 = HEADER.take(11)
    private val HEADER_V2 = HEADER.take(13)

    /** A payment from a backup, with the friends' shares of it. Split txnIds are 0 until restored. */
    data class Row(val txn: Transaction, val splits: List<Split> = emptyList())

    /**
     * Something other than a payment: a setting, a budget, a learned name (see [SettingsBackup] and
     * TransactionRepository.backupExtras). Written as a row of type [EXTRA] after the payments.
     */
    data class Extra(val kind: String, val key: String, val value: String)

    data class Backup(val rows: List<Row>, val extras: List<Extra>)

    private const val EXTRA = "SETTING"

    private val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    fun write(txns: List<Transaction>, splits: List<Split> = emptyList(), zone: ZoneId = ZoneId.systemDefault(), extras: List<Extra> = emptyList()): String = buildString {
        val byTxn = splits.groupBy { it.txnId }
        appendLine(HEADER.joinToString(","))
        txns.sortedBy { it.timestamp }.forEach { t ->
            appendLine(
                listOf(
                    Instant.ofEpochMilli(t.timestamp).atZone(zone).format(dateFmt),
                    t.type.name,
                    BigDecimal.valueOf(t.amountPaise, 2).toPlainString(),
                    t.merchant.orEmpty(),
                    t.category,
                    t.accountLast4.orEmpty(),
                    t.upiRef.orEmpty(),
                    t.source.name,
                    t.sourceApp,
                    t.timestamp.toString(),
                    t.rawText,
                    t.note.orEmpty(),
                    t.tags.orEmpty(),
                    writeSplits(byTxn[t.id].orEmpty()),
                ).joinToString(",") { escape(it) },
            )
        }
        extras.forEach { x ->
            appendLine(listOf("", EXTRA, "", x.key, x.kind, "", "", "", "", "", x.value, "", "", "").joinToString(",") { escape(it) })
        }
    }

    /** The payments in a backup. Throws [IllegalArgumentException] if the file isn't one of ours. */
    fun read(text: String): List<Row> = readAll(text).rows

    /** Parses a whole backup. Throws [IllegalArgumentException] if the file isn't one of ours. */
    fun readAll(text: String): Backup {
        val rows = parse(text.removePrefix("\uFEFF")).filter { row -> row.any { it.isNotEmpty() } }
        val header = rows.firstOrNull()
        require(header == HEADER || header == HEADER_V2 || header == HEADER_V1) { "Not a Spend Tracker backup" }
        val width = header!!.size
        val extras = mutableListOf<Extra>()
        val payments = rows.drop(1).mapIndexedNotNull { i, r ->
            require(r.size == width) { "Row ${i + 2} has ${r.size} columns, expected $width" }
            if (r[1] == EXTRA) {
                extras += Extra(kind = r[4], key = r[3], value = r[10])
                return@mapIndexedNotNull null
            }
            val txn = Transaction(
                amountPaise = BigDecimal(r[2]).movePointRight(2).longValueExact(),
                type = TxnType.valueOf(r[1]),
                merchant = r[3].ifEmpty { null },
                accountLast4 = r[5].ifEmpty { null },
                source = TxnSource.valueOf(r[7]),
                sourceApp = r[8],
                timestamp = r[9].toLong(),
                upiRef = r[6].ifEmpty { null },
                category = r[4],
                rawText = r[10],
                note = r.getOrNull(11)?.ifEmpty { null },
                tags = r.getOrNull(12)?.ifEmpty { null },
            )
            Row(txn, readSplits(r.getOrNull(13).orEmpty()))
        }
        return Backup(payments, extras)
    }

    // One field per payment: "50.00@1764573000000@Rahul;50.00@@Amit" (share, when paid back, name).
    // Names come from a comma-separated list, so they hold no commas; ";" is dropped from them.
    private fun writeSplits(splits: List<Split>): String = splits.joinToString(";") { s ->
        "${BigDecimal.valueOf(s.sharePaise, 2).toPlainString()}@${s.settledAt ?: ""}@${s.person.replace(";", " ").trim()}"
    }

    private fun readSplits(field: String): List<Split> =
        field.split(';').filter { it.isNotBlank() }.map { part ->
            val (share, settled, person) = part.split('@', limit = 3).also { require(it.size == 3) { "Bad split \"$part\"" } }
            Split(txnId = 0, person = person, sharePaise = BigDecimal(share).movePointRight(2).longValueExact(), settledAt = settled.toLongOrNull())
        }

    private fun escape(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    /** RFC 4180: quoted fields may contain commas, doubled quotes and newlines. */
    private fun parse(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> { field.append('"'); i++ }
                quoted && c == '"' -> quoted = false
                quoted -> field.append(c)
                c == '"' -> quoted = true
                c == ',' -> { row.add(field.toString()); field.clear() }
                c == '\n' || c == '\r' -> {
                    if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    row.add(field.toString()); field.clear()
                    rows.add(row); row = mutableListOf()
                }
                else -> field.append(c)
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) { row.add(field.toString()); rows.add(row) }
        return rows
    }
}
