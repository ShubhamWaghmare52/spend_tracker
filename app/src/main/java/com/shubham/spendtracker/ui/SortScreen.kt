package com.shubham.spendtracker.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnType

private data class MerchantGroup(
    val key: String,
    val merchant: String?,
    val txns: List<Transaction>,
    /** For the bundle of unnamed QR-code shops: the shops it stands for. */
    val members: List<MerchantGroup>? = null,
) {
    val total = txns.sumOf { it.amountPaise }

    /** The middle amount paid, e.g. ₹20 for a tea stall. */
    val usual = txns.map { it.amountPaise }.sorted()[txns.size / 2]
}

private const val QR_BUNDLE = "__qr_shops__"

/** QR shops with no name are bundled into one card once there are this many: sorting them one by one is a chore. */
private const val MIN_QR_BUNDLE = 3

private const val MAX_BUNDLED_PAYMENTS = 3

private fun uncategorised(txns: List<Transaction>): List<MerchantGroup> {
    val unsorted = txns.filter { it.type == TxnType.DEBIT && it.category == Categorizer.OTHER }
    // One payee often arrives under several spellings (cut short by the bank, or as a gateway shop ID).
    val keyOf = { t: Transaction -> Categorizer.payeeKey(t.merchant) ?: t.merchant.orEmpty() }
    val canonical = Categorizer.clusterKeys(unsorted.map(keyOf))
    val groups = unsorted
        .groupBy { canonical.getValue(keyOf(it)) }
        .map { (key, list) ->
            // The fullest spelling names the group: the longest name, not a UPI ID.
            val shown = list.map { it.merchant }.filterNotNull().maxByOrNull { m -> (if ('@' in m) 0 else 1_000) + m.length }
            MerchantGroup(key, shown, list)
        }
    // A shop paid often is worth sorting on its own; only the occasional ones go in the bundle.
    val (qr, named) = groups.partition { Categorizer.isAnonymousShop(it.merchant) && it.txns.size <= MAX_BUNDLED_PAYMENTS }
    val bundle = qr.takeIf { it.size >= MIN_QR_BUNDLE }?.let { shops ->
        MerchantGroup(QR_BUNDLE, null, shops.flatMap { it.txns }, members = shops)
    }
    return ((if (bundle != null) named else groups) + listOfNotNull(bundle)).sortedByDescending { it.total }
}

/** Spending still in "Other", for the Overview's "Sort" shortcut. */
fun uncategorisedCount(txns: List<Transaction>) = txns.count { it.type == TxnType.DEBIT && it.category == Categorizer.OTHER }

/**
 * Walks through payments still in "Other", biggest merchants first. One tap categorises
 * every payment to that merchant, now and in future.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SortScreen(txns: List<Transaction>, onSort: (Transaction, String, String?) -> Unit, modifier: Modifier = Modifier) {
    val groups = remember(txns) { uncategorised(txns) }
    // Progress is measured against what was unsorted when the screen opened.
    val startTotal = remember(txns.isEmpty()) { groups.sumOf { it.total }.coerceAtLeast(1) }
    val remaining = groups.sumOf { it.total }
    val choices = remember { Categorizer.all - listOf(Categorizer.OTHER, Categorizer.INCOME) }
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    fun sort(g: MerchantGroup, cat: String, name: String? = null) {
        g.members?.let { shops -> shops.forEach { sort(it, cat) }; return }
        // Each spelling of the payee with a usable key updates all its debits in one go (and takes the name given);
        // unnamed ones go one by one.
        g.txns.groupBy { Categorizer.merchantKey(it.merchant) }.forEach { (key, list) ->
            if (key != null) onSort(list.first(), cat, name) else list.forEach { onSort(it, cat, null) }
        }
    }
    // People are usually transfers: that's the one suggestion worth a single tap.
    val suggested = groups.filter { Categorizer.looksLikePerson(it.merchant) }

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
        item(key = "header") {
            Column(Modifier.padding(vertical = 8.dp)) {
                Text(
                    "Pick a category once. Every payment to that merchant follows, now and in future.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        "${formatRupeesShort((startTotal - remaining).coerceAtLeast(0))} sorted",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "${formatRupeesShort(remaining)} left · ${groups.sumOf { it.members?.size ?: 1 }} merchants",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { 1f - remaining.toFloat() / startTotal },
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    strokeCap = StrokeCap.Round,
                    drawStopIndicator = {},
                )
                if (suggested.size > 1) {
                    Spacer(Modifier.height(8.dp))
                    FilledTonalButton(onClick = { suggested.forEach { sort(it, Categorizer.TRANSFERS) } }, modifier = Modifier.fillMaxWidth()) {
                        Text("Accept all ${suggested.size} suggestions")
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }

        if (groups.isEmpty()) {
            item(key = "done") {
                Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("🎉", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.displayMedium)
                    Spacer(Modifier.height(8.dp))
                    Text("All sorted", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Every payment has a category. New ones from known merchants are sorted automatically.",
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        items(groups, key = { it.key }) { g ->
            val person = Categorizer.looksLikePerson(g.merchant)
            val shops = g.members?.size
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.animateItem().padding(vertical = 6.dp),
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MerchantAvatar(g.merchant, if (person) Categorizer.TRANSFERS else Categorizer.OTHER)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (shops != null) "Small shops with no name" else payeeName(g.merchant) ?: "No merchant name",
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            // The raw UPI ID and the usual amount help tell which shop a QR code was.
                            // Only IDs: a name like "CHAINANI AGRO PRIVATE LIMITED" would just repeat the title.
                            if (shops != null) {
                                Text(
                                    "$shops QR-code shops, like tea stalls and street vendors",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else if (g.merchant != null && ' ' !in g.merchant.trim() && payeeName(g.merchant) != g.merchant) {
                                Text(
                                    g.merchant,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                "${g.txns.size} ${if (g.txns.size == 1) "payment" else "payments"}" +
                                    (if (g.txns.size > 1) " · usually ${formatRupeesShort(g.usual)}" else "") +
                                    " · last ${relativeDay(g.txns.maxOf { it.timestamp })}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(formatRupeesShort(g.total), fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (person) {
                            FilledTonalButton(onClick = { sort(g, Categorizer.TRANSFERS) }) {
                                Icon(Icons.Filled.Check, contentDescription = null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("${categoryEmoji(Categorizer.TRANSFERS)} ${Categorizer.TRANSFERS}")
                            }
                            TextButton(onClick = { picking = g.key }) { Text("Something else") }
                        } else {
                            OutlinedButton(onClick = { picking = g.key }) { Text("Choose category") }
                        }
                    }
                }
            }
        }
    }

    // Sheets and dialogs are separate windows above the lock screen: leave them out while locked.
    WhenUnlocked {
        groups.find { it.key == picking }?.let { g ->
            var name by rememberSaveable(g.key) { mutableStateOf("") }
            val canName = g.members == null && Categorizer.merchantKey(g.merchant) != null
            ModalBottomSheet(onDismissRequest = { picking = null }, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
                    Text(
                        if (g.members != null) "Small shops with no name" else payeeName(g.merchant) ?: "No merchant name",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        if (g.members != null) "All ${g.members.size} shops, ${g.txns.size} payments, now and in future"
                        else if (g.merchant != null) "Every payment to them, now and in future" else "These ${g.txns.size} payments",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (canName) {
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            label = { Text("Name this shop (optional)") },
                            placeholder = { Text("e.g. Shree Tea Stall") },
                            supportingText = { Text("Shown instead of ${g.merchant} on every payment") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        choices.forEach { cat ->
                            FilterChip(
                                selected = false,
                                onClick = { sort(g, cat, name.takeIf { canName }); picking = null },
                                label = { Text("${categoryEmoji(cat)} $cat") },
                            )
                        }
                    }
                }
            }
        }
    }
}
