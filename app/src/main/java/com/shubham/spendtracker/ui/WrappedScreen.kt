package com.shubham.spendtracker.ui

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.insights.WrapStats
import com.shubham.spendtracker.insights.Wrapped
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

private data class Fact(val emoji: String, val label: String, val value: String, val detail: String?)

private fun factsFor(w: WrapStats): List<Fact> = buildList {
    val share = (w.topCategoryPaise * 100 / w.spentPaise.coerceAtLeast(1)).toInt()
    add(Fact(categoryEmoji(w.topCategory), "Most went on", w.topCategory, "${formatRupeesShort(w.topCategoryPaise)} · $share%"))
    w.topMerchant?.let { add(Fact("🏆", "Top place", payeeName(it) ?: it, formatRupeesShort(w.topMerchantPaise))) }
    add(
        Fact(
            "💥", "Biggest payment", formatRupeesShort(w.biggest.amountPaise),
            "${payeeName(w.biggest.merchant) ?: w.biggest.category} · ${formatDay(w.biggest.timestamp)}",
        ),
    )
    w.mostVisited?.let { add(Fact("🔁", "Paid most often", payeeName(it) ?: it, "${w.visits} times")) }
    add(
        Fact(
            "📅", "Priciest day of the week", w.priciestWeekday.getDisplayName(TextStyle.FULL, Locale.ENGLISH) + "s",
            formatRupeesShort(w.priciestWeekdayPaise),
        ),
    )
    w.savingsRate?.let { rate ->
        add(
            if (rate >= 0) Fact("🐷", "Kept from what came in", "$rate%", null)
            else Fact("📉", "Spent more than came in", "${-rate}% over", null),
        )
    }
}

/** A month's spending on one page: the total against the month before, then the few facts worth knowing. */
@Composable
fun WrappedScreen(txns: List<Transaction>, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val month = remember { Wrapped.monthFor(LocalDate.now()) }
    val stats = remember(txns) { Wrapped.compute(txns, month) }
    if (stats == null) {
        Box(modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Text("Not enough payments yet for a recap. Check back after a few days of spending.", textAlign = TextAlign.Center)
        }
        return
    }
    val isCurrent = month == YearMonth.now()
    // Compare like with like: this month so far against the same days of last month.
    val before = remember(txns) { Wrapped.spentBefore(txns, month, if (isCurrent) LocalDate.now().dayOfMonth else null) }
    val monthName = month.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    val prevName = month.minusMonths(1).month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    val facts = remember(stats) { factsFor(stats) }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(Brush.linearGradient(listOf(BrandGradientStart, BrandGradientEnd)))
                .padding(24.dp),
        ) {
            Text(if (isCurrent) "$monthName so far" else monthName, color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.titleMedium)
            Text(formatRupeesShort(stats.spentPaise), color = Color.White, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
            Text("across ${stats.payments} payments", color = Color.White.copy(alpha = 0.85f))
            if (before > 0) {
                val diff = stats.spentPaise - before
                Spacer(Modifier.height(12.dp))
                Text(
                    when {
                        diff > 0 -> "▲ ${formatRupeesShort(diff)} more than $prevName${if (isCurrent) " by this date" else ""}"
                        diff < 0 -> "▼ ${formatRupeesShort(-diff)} less than $prevName${if (isCurrent) " by this date" else ""}"
                        else -> "Same as $prevName"
                    },
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(vertical = 4.dp)) {
                facts.forEachIndexed { i, f ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(f.emoji, style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(f.value, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        f.detail?.let {
                            Spacer(Modifier.width(8.dp))
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
                        }
                    }
                    if (i < facts.lastIndex) {
                        HorizontalDivider(Modifier.padding(start = 56.dp, end = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    }
                }
            }
        }
    }
}
