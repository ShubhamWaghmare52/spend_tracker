package com.shubham.spendtracker.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import com.shubham.spendtracker.data.AppSettings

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

/** One colour scheme: Material colours for each mode, and the hero / lock screen gradient. */
private class Brand(val light: ColorScheme, val dark: ColorScheme, val gradientStart: Color, val gradientEnd: Color)

// Ink and mint (default): an indigo brand, so green only ever means money in and coral only means trouble.
private val Ink = Brand(
    light = lightColorScheme(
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
    ),
    dark = darkColorScheme(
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
    ),
    gradientStart = Color(0xFF3D4485),
    gradientEnd = Color(0xFF1E2250),
)

// Teal: the original green.
private val Teal = Brand(
    light = lightColorScheme(
        primary = Color(0xFF1F6F5C),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFCDEBE1),
        onPrimaryContainer = Color(0xFF00201A),
        secondaryContainer = Color(0xFFE6EEEA),
        background = Color(0xFFEEF1EE),
        surface = Color(0xFFEEF1EE),
        surfaceContainer = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF2F4F2),
        surfaceContainerHigh = Color(0xFFECEFEC),
        surfaceContainerHighest = Color(0xFFE4E8E5),
        surfaceVariant = Color(0xFFDDE5E0),
        outlineVariant = Color(0xFFD5DDD8),
        error = Color(0xFFB3261E),
    ),
    dark = darkColorScheme(
        primary = Color(0xFF8DD5BF),
        onPrimary = Color(0xFF00382D),
        primaryContainer = Color(0xFF0F5144),
        onPrimaryContainer = Color(0xFFCDEBE1),
        secondaryContainer = Color(0xFF26302D),
        background = Color(0xFF111413),
        surface = Color(0xFF111413),
        surfaceContainer = Color(0xFF1B1F1D),
        surfaceContainerLow = Color(0xFF161A18),
        surfaceContainerHigh = Color(0xFF232825),
        surfaceContainerHighest = Color(0xFF2B312E),
        surfaceVariant = Color(0xFF2B312E),
        outlineVariant = Color(0xFF353C38),
        error = Color(0xFFFF8A80),
    ),
    gradientStart = Color(0xFF2A8A72),
    gradientEnd = Color(0xFF0E4A3C),
)

// Warm charcoal: quiet warm neutrals with an amber accent.
private val Charcoal = Brand(
    light = lightColorScheme(
        primary = Color(0xFF8A5A12),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFF6E3C4),
        onPrimaryContainer = Color(0xFF2E1C02),
        secondaryContainer = Color(0xFFEFE8DE),
        background = Color(0xFFF3F0EB),
        surface = Color(0xFFF3F0EB),
        surfaceContainer = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF6F3EF),
        surfaceContainerHigh = Color(0xFFEEEAE4),
        surfaceContainerHighest = Color(0xFFE6E1D9),
        surfaceVariant = Color(0xFFE2DCD2),
        outlineVariant = Color(0xFFD9D2C7),
        error = Color(0xFFB3261E),
    ),
    dark = darkColorScheme(
        primary = Color(0xFFE8B45A),
        onPrimary = Color(0xFF3A2600),
        primaryContainer = Color(0xFF4A3518),
        onPrimaryContainer = Color(0xFFF6E3C4),
        secondaryContainer = Color(0xFF2E2924),
        background = Color(0xFF141210),
        surface = Color(0xFF141210),
        surfaceContainer = Color(0xFF1E1B18),
        surfaceContainerLow = Color(0xFF191714),
        surfaceContainerHigh = Color(0xFF26221E),
        surfaceContainerHighest = Color(0xFF2F2A25),
        surfaceVariant = Color(0xFF2F2A25),
        outlineVariant = Color(0xFF3B352E),
        error = Color(0xFFF08A6C),
    ),
    gradientStart = Color(0xFF3A332C),
    gradientEnd = Color(0xFF1F1B17),
)

private fun brandOf(palette: AppSettings.Palette) = when (palette) {
    AppSettings.Palette.INK -> Ink
    AppSettings.Palette.TEAL -> Teal
    AppSettings.Palette.CHARCOAL -> Charcoal
}

private val LocalBrand = staticCompositionLocalOf { Ink }

/** The hero card's gradient in a scheme, for the colour picker's swatches. */
fun paletteSwatch(palette: AppSettings.Palette): Pair<Color, Color> = brandOf(palette).let { it.gradientStart to it.gradientEnd }

@Composable
fun SpendTheme(
    dark: Boolean = isSystemInDarkTheme(),
    palette: AppSettings.Palette = AppSettings.Palette.INK,
    content: @Composable () -> Unit,
) {
    val brand = brandOf(palette)
    CompositionLocalProvider(LocalBrand provides brand) {
        MaterialTheme(
            colorScheme = if (dark) brand.dark else brand.light,
            typography = TabularTypography,
            content = content,
        )
    }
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

/** The chosen scheme's gradient, for the hero card, lock screen and Month in review. */
val BrandGradientStart: Color
    @Composable @ReadOnlyComposable get() = LocalBrand.current.gradientStart
val BrandGradientEnd: Color
    @Composable @ReadOnlyComposable get() = LocalBrand.current.gradientEnd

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
private const val STATEMENT_PREFIX = com.shubham.spendtracker.statement.BankStatement.SOURCE_PREFIX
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
        if (part.startsWith(STATEMENT_PREFIX)) return@firstNotNullOfOrNull part.removePrefix(STATEMENT_PREFIX)
        val code = dltSender.find(part.trim())?.groupValues?.get(1) ?: return@firstNotNullOfOrNull null
        bankCodes.firstOrNull { code.contains(it.first) }?.second
    }
fun formatTime(ts: Long): String = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).format(timeFmt)
