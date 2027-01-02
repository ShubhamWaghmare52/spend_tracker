package com.shubham.spendtracker.data

import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.ParsedTxn
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType

/** A stored payment from a Bank of Baroda account ending 1319. */
internal fun bobTxn(
    paise: Long = 50_000, type: TxnType = TxnType.DEBIT, merchant: String? = "Shop", ts: Long = 1_000_000L, category: String = Categorizer.OTHER,
    source: TxnSource = TxnSource.SMS, app: String = "JD-BOBSMS-S", ref: String? = null, raw: String = "raw $ts $merchant", last4: String? = "1319",
    note: String? = null, tags: String? = null, id: Long = 0,
) = Transaction(id, paise, type, merchant, last4, source, app, ts, ref, category, raw, note, tags)

/** The same payment as its message would be read. */
internal fun parsed(r: Transaction) = ParsedTxn(r.amountPaise, r.type, r.merchant, r.accountLast4, r.upiRef, r.timestamp, r.source, r.sourceApp, r.rawText)

/** A message just read, from an HDFC account ending 1234 unless told otherwise. */
internal fun parsed(
    amountPaise: Long,
    type: TxnType = TxnType.DEBIT,
    merchant: String? = "SWIGGY",
    last4: String? = "1234",
    upiRef: String? = null,
    ts: Long = 1_760_000_000_000L,
    source: TxnSource = TxnSource.SMS,
    sourceApp: String = "AD-HDFCBK-S",
) = ParsedTxn(amountPaise, type, merchant, last4, upiRef, ts, source, sourceApp, "raw $ts $merchant")

internal const val TOP_UP_TEXT = "Balance added successfully. Rs 491.00 added to Amazon Pay Wallet. Updated Balance: 1270.99."
