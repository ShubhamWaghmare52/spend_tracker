package com.shubham.spendtracker.parser

import com.shubham.spendtracker.statement.BankStatement

// Bank names from SMS sender IDs and statement sources. Plain Kotlin, shared by parsing, insights and the UI.

private val bankCodes = listOf(
    "HDFC" to "HDFC Bank", "SBI" to "SBI", "ICICI" to "ICICI Bank", "AXIS" to "Axis Bank", "KOTAK" to "Kotak",
    "BOB" to "Bank of Baroda", "BARB" to "Bank of Baroda", "JIOPBS" to "Jio Payments Bank", "IPPB" to "India Post Payments Bank", "JUSPAY" to "Amazon Pay",
    "AIRTEL" to "Airtel Payments Bank", "PNB" to "PNB", "CANBNK" to "Canara Bank", "UNION" to "Union Bank",
    "IDFC" to "IDFC First", "INDUS" to "IndusInd", "YESB" to "Yes Bank", "PAYTM" to "Paytm", "LNTFIN" to "L&T Finance",
    "BOIIND" to "Bank of India", "INDBNK" to "Indian Bank", "IOB" to "Indian Overseas Bank", "UCO" to "UCO Bank",
    "CENTBK" to "Central Bank of India", "MAHABK" to "Bank of Maharashtra", "IDBI" to "IDBI Bank", "PSBANK" to "Punjab & Sind Bank",
    "FEDBNK" to "Federal Bank", "SIBSMS" to "South Indian Bank", "KBLBNK" to "Karnataka Bank", "KVBANK" to "Karur Vysya Bank",
    "TMBANK" to "TMB", "CUBANK" to "City Union Bank", "DHANBK" to "Dhanlaxmi Bank", "SARBNK" to "Saraswat Bank",
    "JKBANK" to "J&K Bank", "RBLBNK" to "RBL Bank", "SCBANK" to "Standard Chartered", "DBSBNK" to "DBS Bank",
    "HSBC" to "HSBC", "CITI" to "Citibank", "AUBANK" to "AU Small Finance Bank", "EQUTAS" to "Equitas",
    "UJJIVN" to "Ujjivan", "JANABK" to "Jana Bank", "BANDHN" to "Bandhan Bank", "SSFBNK" to "Suryoday Bank",
    "ESAFBK" to "ESAF Bank", "UTKSFB" to "Utkarsh Bank", "AIRBNK" to "Airtel Payments Bank", "FINOBK" to "Fino Payments Bank",
    "NSDLPB" to "NSDL Payments Bank", "DOPBNK" to "India Post", "SLICE" to "slice",
)
private const val STATEMENT_PREFIX = BankStatement.SOURCE_PREFIX
private val dltSender = Regex("""^[A-Z]{2}-([A-Z0-9]+)(?:-[A-Z])?$""")

/** Turns "AD-HDFCBK-S + Google Pay" into "HDFC Bank · Google Pay", and "Statement: HDFC Bank" into "HDFC Bank statement". */
fun sourceLabel(sourceApp: String): String =
    sourceApp.split(" + ").map { part ->
        if (part.startsWith(STATEMENT_PREFIX)) return@map part.removePrefix(STATEMENT_PREFIX) + " statement"
        val code = dltSender.find(part.trim())?.groupValues?.get(1) ?: return@map part.trim()
        bankCodes.firstOrNull { code.contains(it.first) }?.second ?: code
    }.distinct().joinToString(" · ")

/** The bank behind a source like "JK-BOBSMS-S + Google Pay" ("Bank of Baroda"); null for app-only sources. */
fun bankName(sourceApp: String): String? =
    sourceApp.split(" + ").firstNotNullOfOrNull { part ->
        if (part.startsWith(STATEMENT_PREFIX)) {
            return@firstNotNullOfOrNull part.removePrefix(STATEMENT_PREFIX).takeIf { it != BankStatement.UNKNOWN_BANK }
        }
        val code = dltSender.find(part.trim())?.groupValues?.get(1) ?: return@firstNotNullOfOrNull null
        bankCodes.firstOrNull { code.contains(it.first) }?.second
    }
