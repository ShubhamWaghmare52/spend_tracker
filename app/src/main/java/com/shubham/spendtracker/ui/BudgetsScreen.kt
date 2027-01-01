package com.shubham.spendtracker.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shubham.spendtracker.data.Budgets
import com.shubham.spendtracker.data.DailyLimit
import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnType

/** Budgeted categories first, then by this month's spend. Income and self transfers can't be budgeted. */
internal fun budgetCategoryOrder(budgets: Map<String, Long>, spentByCat: Map<String, Long>): List<String> =
    (Categorizer.all - listOf(Categorizer.INCOME, Categorizer.SELF))
        // 0L, not 0: mixing Long and Int keys in one comparator throws ClassCastException at runtime.
        .sortedWith(compareByDescending<String> { it in budgets }.thenByDescending { spentByCat[it] ?: 0L })

/** Monthly budget per category, with this month's spend against each. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BudgetsScreen(
    txns: List<Transaction>,
    budgets: Map<String, Long>,
    onSetBudget: (String, Long) -> Unit,
    modifier: Modifier = Modifier,
    today: java.time.LocalDate = java.time.LocalDate.now(),
) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    val monthStart = remember(today) {
        today.withDayOfMonth(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    }
    val spentByCat = remember(txns, monthStart) {
        txns.filter { it.timestamp >= monthStart && it.type == TxnType.DEBIT && it.category != Categorizer.SELF }
            .groupBy { it.category }.mapValues { (_, v) -> v.sumOf { it.amountPaise } }
    }
    // Budgeted categories first, then by what's actually being spent.
    val categories = remember(budgets, spentByCat) { budgetCategoryOrder(budgets, spentByCat) }
    val budgetedSpent = budgets.keys.sumOf { spentByCat[it] ?: 0L }
    val budgetTotal = budgets.values.sum()

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
        item(key = "header") {
            Column(Modifier.padding(vertical = 8.dp)) {
                Text(
                    "You're notified at 80% and when you go over.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (budgetTotal > 0) {
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            formatRupeesShort(budgetedSpent),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            " of ${formatRupeesShort(budgetTotal)} budgeted this month",
                            Modifier.padding(bottom = 3.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        // Only the budgets that are set; the rest are one tap away under "Add budget".
        val budgeted = categories.filter { it in budgets }
        if (budgeted.isEmpty()) {
            item(key = "empty") {
                Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("🎯", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.displaySmall)
                    Spacer(Modifier.height(8.dp))
                    Text("No budgets yet", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Pick a category you'd like to keep an eye on.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            item(key = "list") {
                Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        budgeted.forEachIndexed { i, cat ->
                            BudgetRow(cat, spentByCat[cat] ?: 0L, budgets[cat] ?: 0L) { editing = cat }
                            if (i < budgeted.lastIndex) {
                                HorizontalDivider(
                                    Modifier.padding(start = 70.dp, end = 16.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (budgeted.size < categories.size) {
            item(key = "add") {
                Button(onClick = { adding = true }, modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Add budget")
                }
            }
        }
    }

    // Sheets and dialogs are separate windows above the lock screen: leave them out while locked.
    WhenUnlocked {
        if (adding) {
            ModalBottomSheet(onDismissRequest = { adding = false }, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
                    Text(
                        "Budget for…",
                        Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    // Biggest spending first: the categories most worth a budget.
                    categories.filter { it !in budgets }.forEach { cat ->
                        Row(
                            Modifier.fillMaxWidth().clickable { adding = false; editing = cat }.padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CategoryAvatar(cat, 36.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(cat, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                            val spent = spentByCat[cat] ?: 0L
                            if (spent > 0) {
                                Text(
                                    "${formatRupeesShort(spent)} this month",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
        editing?.let { cat ->
            AmountDialog(
                "${categoryEmoji(cat)} $cat · monthly budget",
                budgets[cat] ?: 0L,
                "Remove budget",
                onDismiss = { editing = null },
                onSave = { onSetBudget(cat, it); editing = null },
            )
        }
    }
}

@Composable
private fun BudgetRow(category: String, spent: Long, budget: Long, onClick: () -> Unit) {
    val level = DailyLimit.level(spent, budget)
    val color = when (level) {
        DailyLimit.Level.OK -> categoryColor(category)
        DailyLimit.Level.NEAR -> WarnAmber
        DailyLimit.Level.OVER -> MaterialTheme.colorScheme.error
    }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CategoryAvatar(category, 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(category, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                Text(
                    if (budget > 0) formatRupeesShort(budget) else "Set budget",
                    color = if (budget > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (budget > 0) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { (spent.toFloat() / budget).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(5.dp),
                    color = color,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    strokeCap = StrokeCap.Round,
                    drawStopIndicator = {},
                )
                Spacer(Modifier.height(4.dp))
            }
            Text(
                when {
                    budget <= 0 -> "${formatRupeesShort(spent)} spent this month"
                    spent > budget -> "${formatRupeesShort(spent)} spent · ${formatRupeesShort(spent - budget)} over"
                    else -> "${formatRupeesShort(spent)} spent · ${formatRupeesShort(budget - spent)} left"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (budget > 0 && level != DailyLimit.Level.OK) color else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
