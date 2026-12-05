package com.shubham.spendtracker.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// Ink and mint: an indigo brand, so green only ever means money in and coral only means trouble.
private val Light = lightColorScheme(
    primary = Color(0xFF3D47A0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE0FF),
    onPrimaryContainer = Color(0xFF0E1452),
    secondaryContainer = Color(0xFFE7E8F4),
    // A touch deeper than the white cards so card edges read clearly in light mode.
    background = Color(0xFFEFF0F5),
    surface = Color(0xFFEFF0F5),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F4F8),
    surfaceContainerHigh = Color(0xFFECEDF3),
    surfaceContainerHighest = Color(0xFFE3E5EE),
    surfaceVariant = Color(0xFFDEE0EB),
    outlineVariant = Color(0xFFD5D8E4),
    error = Color(0xFFB3261E),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFB4BCF5),
    onPrimary = Color(0xFF1A2060),
    primaryContainer = Color(0xFF2E3570),
    onPrimaryContainer = Color(0xFFDDE0FF),
    secondaryContainer = Color(0xFF262838),
    background = Color(0xFF111218),
    surface = Color(0xFF111218),
    surfaceContainer = Color(0xFF1B1D26),
    surfaceContainerLow = Color(0xFF16171F),
    surfaceContainerHigh = Color(0xFF22252F),
    surfaceContainerHighest = Color(0xFF2A2D3A),
    surfaceVariant = Color(0xFF2A2D3A),
    outlineVariant = Color(0xFF343849),
    error = Color(0xFFFF8A80),
)

@Composable
fun SpendTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (dark) Dark else Light,
        typography = TabularTypography,
        content = content,
    )
}

// Fixed-width digits everywhere: amounts line up in lists and counting animations don't jitter.
private val TabularTypography = Typography().let { t ->
    fun TextStyle.tnum() = copy(fontFeatureSettings = "tnum")
    t.copy(
        displayLarge = t.displayLarge.tnum(), displayMedium = t.displayMedium.tnum(), displaySmall = t.displaySmall.tnum(),
        headlineLarge = t.headlineLarge.tnum(), headlineMedium = t.headlineMedium.tnum(), headlineSmall = t.headlineSmall.tnum(),
        titleLarge = t.titleLarge.tnum(), titleMedium = t.titleMedium.tnum(), titleSmall = t.titleSmall.tnum(),
        bodyLarge = t.bodyLarge.tnum(), bodyMedium = t.bodyMedium.tnum(), bodySmall = t.bodySmall.tnum(),
        labelLarge = t.labelLarge.tnum(), labelMedium = t.labelMedium.tnum(), labelSmall = t.labelSmall.tnum(),
    )
}

/** Brand gradient shared by the hero card, launcher icon, splash and widget. */
val BrandGradientStart = Color(0xFF3D4485)
val BrandGradientEnd = Color(0xFF1E2250)

/** The hero card near and over the spending limit: deep amber and deep red, dark enough for white text. */
val NearGradientStart = Color(0xFF8A5A12)
val NearGradientEnd = Color(0xFF4A2F06)
val OverGradientStart = Color(0xFF8E2F2A)
val OverGradientEnd = Color(0xFF4A1512)
val BrandMint = Color(0xFF9BF2CF)
val BrandCoral = Color(0xFFFF8A80)
val BrandAmber = Color(0xFFFFC86B)

// Text colours that must stay readable on both themes (WCAG-ish 4.5:1 on cards):
// a deeper shade on light backgrounds, a brighter one on dark.
private val isLightTheme: Boolean
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.background.luminance() > 0.5f

val CreditGreen: Color
    @Composable @ReadOnlyComposable get() = if (isLightTheme) Color(0xFF1E7A46) else Color(0xFF5BC88E)

/** Coral for "spent" bars: the pastel reads on dark cards, a deeper shade keeps 3:1+ on white. */
val SpendCoral: Color
    @Composable @ReadOnlyComposable get() = if (isLightTheme) Color(0xFFD35A3E) else BrandCoral

val WarnAmber: Color
    @Composable @ReadOnlyComposable get() = if (isLightTheme) Color(0xFF9A5B00) else Color(0xFFE09A1A)

// Spread around the colour wheel so neighbouring bars differ; green is kept for Income (money in).
private val categoryColors = mapOf(
    "Food" to Color(0xFFE76F51),
    "Bills & Recharge" to Color(0xFFE9A23B),
    "Groceries" to Color(0xFFB8A32A),
    "Education" to Color(0xFF7A9A3A),
    "Travel" to Color(0xFF2A9D8F),
    "Investments" to Color(0xFF1E88A8),
    "Health" to Color(0xFF4C7BD9),
    "Fuel" to Color(0xFF7C8DB5),
    "Shopping" to Color(0xFF8E6CD9),
    "Subscriptions" to Color(0xFFB45BCF),
    "Entertainment" to Color(0xFFD9488F),
    "Loans & EMI" to Color(0xFFC23B4A),
    "Rent" to Color(0xFF8D6E63),
    "Cash" to Color(0xFF6D8B74),
    "Transfers" to Color(0xFF78909C),
    "Income" to Color(0xFF2E8B57),
)

fun categoryColor(category: String): Color = categoryColors[category] ?: Color(0xFF9E9E9E)

private val inr = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("en-IN")).apply { maximumFractionDigits = 2 }

/**
 * Privacy mode. Backed by Compose state, so flipping it redraws every amount on screen.
 * Notifications pass `maskable = false`: they're the user's own alerts on their own lock screen.
 */
object AmountMask {
    var hidden by mutableStateOf(false)
    const val MASKED = "₹••••"
}

fun formatRupees(paise: Long, maskable: Boolean = true): String {
    if (maskable && AmountMask.hidden) return AmountMask.MASKED
    val s = inr.format(paise / 100.0)
    return if (paise % 100 == 0L) s.removeSuffix(".00") else s
}

/** Whole rupees (₹2,758) for totals, charts and alerts; exact amounts stay on individual payments. */
fun formatRupeesShort(paise: Long, maskable: Boolean = true): String =
    formatRupees(Math.round(paise / 100.0) * 100, maskable)

private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM")
private val timeFmt = DateTimeFormatter.ofPattern("h:mm a")

fun formatDay(ts: Long): String = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).format(dayFmt)

private val fullFmt = DateTimeFormatter.ofPattern("EEEE, d MMM yyyy · h:mm a")
fun formatDateTime(ts: Long): String = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).format(fullFmt)

/** "Today", "Yesterday", or "Tue 20 Oct". */
fun relativeDay(ts: Long): String {
    val d = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).toLocalDate()
    val today = java.time.LocalDate.now()
    return when (d) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        // Older years show the year, so "20 Oct" this year and last year never look the same.
        else -> if (d.year == today.year) d.format(dayFmt) else d.format(dayYearFmt)
    }
}

private val dayYearFmt = DateTimeFormatter.ofPattern("EEE d MMM yyyy")

private val categoryEmojis = mapOf(
    "Food" to "🍔", "Groceries" to "🛒", "Shopping" to "🛍️", "Travel" to "🚕", "Fuel" to "⛽",
    "Bills & Recharge" to "💡", "Entertainment" to "🎬", "Health" to "💊", "Education" to "🎓",
    "Subscriptions" to "🧾", "Loans & EMI" to "🏦", "Investments" to "📈", "Rent" to "🏠", "Cash" to "💵", "Transfers" to "👤", "Self transfer" to "🔁", "Income" to "💰",
)

fun categoryEmoji(category: String): String = categoryEmojis[category] ?: "💳"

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
private val dltSender = Regex("""^[A-Z]{2}-([A-Z0-9]+)(?:-[A-Z])?$""")

/** Turns "AD-HDFCBK-S + Google Pay" into "HDFC Bank · Google Pay". */
fun sourceLabel(sourceApp: String): String =
    sourceApp.split(" + ").map { part ->
        val code = dltSender.find(part.trim())?.groupValues?.get(1) ?: return@map part.trim()
        bankCodes.firstOrNull { code.contains(it.first) }?.second ?: code
    }.distinct().joinToString(" · ")

/** The bank behind a source like "JK-BOBSMS-S + Google Pay" ("Bank of Baroda"); null for app-only sources. */
fun bankName(sourceApp: String): String? =
    sourceApp.split(" + ").firstNotNullOfOrNull { part ->
        val code = dltSender.find(part.trim())?.groupValues?.get(1) ?: return@firstNotNullOfOrNull null
        bankCodes.firstOrNull { code.contains(it.first) }?.second
    }
fun formatTime(ts: Long): String = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).format(timeFmt)
