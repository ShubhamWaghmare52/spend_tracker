package com.shubham.spendtracker.ui

import java.time.LocalDate
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.shubham.spendtracker.parser.sourceLabel
import androidx.compose.runtime.key
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import com.shubham.spendtracker.data.ManualPayment
import com.shubham.spendtracker.data.Split
import com.shubham.spendtracker.data.Tags
import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType

@Composable
fun CategoryAvatar(category: String, size: Dp = 42.dp) {
    Box(
        Modifier
            .size(size)
            .clearAndSetSemantics {}
            .background(categoryColor(category).copy(alpha = 0.18f), RoundedCornerShape(size * 0.32f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(categoryEmoji(category), fontSize = (size.value * 0.45f).sp)
    }
}

/**
 * A payee's initials on one quiet brand tone, with the category emoji as a small badge: the badge carries
 * the colour, so lists don't turn into a rainbow.
 * Falls back to the plain category tile when there's no payee name.
 */
@Composable
fun MerchantAvatar(merchant: String?, category: String, size: Dp = 42.dp, modifier: Modifier = Modifier) {
    if (merchant.isNullOrBlank()) {
        Box(modifier) { CategoryAvatar(category, size) }
        return
    }
    val badge = size * 0.46f
    Box(modifier.size(size + badge * 0.25f).clearAndSetSemantics {}) {
        Box(
            Modifier
                .size(size)
                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                monogram(merchant),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontWeight = FontWeight.SemiBold,
                fontSize = (size.value * 0.36f).sp,
            )
        }
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .size(badge)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                .border(1.5.dp, MaterialTheme.colorScheme.surfaceContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(categoryEmoji(category), fontSize = (badge.value * 0.55f).sp)
        }
    }
}

/** "+₹500" for money in, "−₹500" for money out: the sign carries the meaning, not only the colour. */
fun amountText(t: Transaction): String =
    (if (t.type == TxnType.CREDIT) "+" else "−") + formatRupees(t.amountPaise)

/** The payee as it reads in lists: a tidied name, or what the money was when there's none. */
fun payeeLabel(t: Transaction): String =
    payeeName(t.merchant) ?: if (t.type == TxnType.CREDIT) "Money received" else t.category

@Composable
fun amountColor(t: Transaction) =
    if (t.type == TxnType.CREDIT) CreditGreen else MaterialTheme.colorScheme.onSurface

@Composable
fun TxnRow(t: Transaction, onClick: () -> Unit, showDay: Boolean = false, selected: Boolean = false, today: LocalDate = LocalDate.now()) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { if (selected) this.selected = true }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MerchantAvatar(t.merchant, t.category)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                payeeLabel(t),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                buildString {
                    append(t.category)
                    append(" · ")
                    if (showDay) append(relativeDay(t.timestamp, today)).append(", ")
                    // A statement gives the day, not the time.
                    if (t.source == TxnSource.STATEMENT) append("from statement") else append(formatTime(t.timestamp))
                    t.tagList.firstOrNull()?.let { append(" · #").append(it) }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(amountText(t), color = amountColor(t), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyLarge)
            Text(
                sourceLabel(t.sourceApp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/** Asks for a rupee amount. Saving 0 (via [removeLabel]) clears it. */
@Composable
fun AmountDialog(title: String, current: Long, removeLabel: String, onDismiss: () -> Unit, onSave: (Long) -> Unit) {
    var text by rememberSaveable { mutableStateOf(if (current > 0) (current / 100).toString() else "") }
    val rupees = text.toLongOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { v -> text = v.filter(Char::isDigit).take(7) },
                prefix = { Text("₹") },
                placeholder = { Text("1000") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave((rupees ?: 0) * 100) }, enabled = rupees != null && rupees > 0) { Text("Save") }
        },
        dismissButton = {
            if (current > 0) TextButton(onClick = { onSave(0) }) { Text(removeLabel) }
            else TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

/** Which payments a list sheet shows: a day, a category or a merchant within a time range. */
data class PaymentQuery(
    val title: String,
    val from: Long,
    val to: Long,
    val category: String? = null,
    val merchant: String? = null,
    val merchantKey: String? = null,
    val notRecurringAction: (() -> Unit)? = null,
) {
    fun matches(t: Transaction): Boolean {
        if (t.timestamp !in from until to) return false
        if (category != null && t.category != category) return false
        return when {
            merchantKey != null -> Categorizer.merchantKey(t.merchant) == merchantKey
            merchant != null -> t.merchant == merchant
            else -> true
        }
    }

    val multiDay get() = to - from > 24 * 60 * 60 * 1000L
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaymentListSheet(
    query: PaymentQuery,
    txns: List<Transaction>,
    counted: List<Transaction>,
    onDismiss: () -> Unit,
    onOpen: (Transaction) -> Unit,
) {
    val list = remember(txns, query) { txns.filter(query::matches) }
    val sums = remember(counted, list) { list.map { it.id }.toSet().let { ids -> counted.filter { it.id in ids } } }
    val spent = sums.filter { it.type == TxnType.DEBIT && it.category != Categorizer.SELF }.sumOf { it.amountPaise }
    val received = sums.filter { it.type == TxnType.CREDIT && it.category != Categorizer.SELF }.sumOf { it.amountPaise }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(query.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                query.notRecurringAction?.let { dismiss ->
                    TextButton(onClick = { dismiss(); onDismiss() }) { Text("Not recurring") }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                buildString {
                    append("${formatRupeesShort(spent)} spent")
                    if (received > 0) append(" · ${formatRupeesShort(received)} received")
                    append(" · ${list.size} ${if (list.size == 1) "payment" else "payments"}")
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))
        if (list.isEmpty()) {
            Text(
                "No payments here.",
                Modifier.padding(20.dp).padding(bottom = 24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
                items(list, key = { it.id }) { TxnRow(it, onClick = { onOpen(it) }, showDay = query.multiDay) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun TxnDetailSheet(
    txn: Transaction,
    splits: List<Split>,
    actions: TxnActions,
    onDismiss: () -> Unit,
    onRemoved: () -> Unit = onDismiss,
) {
    // The sheet is a window of its own, which forgets what was typed in it when it's taken down for the app
    // lock. Keeping that with the screen instead brings it back (see WhenUnlocked).
    val screenState = LocalSaveableStateRegistry.current
    // Open fully expanded: a half-open sheet snaps back down whenever its content grows
    // (e.g. revealing the original message), which loses the user's scroll position.
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        CompositionLocalProvider(LocalSaveableStateRegistry provides screenState) {
            TxnDetailContent(txn, splits, actions, onRemoved)
        }
    }
}

/**
 * A payment's details: the body of the detail sheet on phones, and the right-hand pane of the
 * Payments tab on wide screens. [onRemoved] runs after the payment is removed.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun TxnDetailContent(
    txn: Transaction,
    splits: List<Split>,
    actions: TxnActions,
    onRemoved: () -> Unit,
    modifier: Modifier = Modifier,
) = key(txn.id) {
    var showRaw by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    val credit = txn.type == TxnType.CREDIT
    val rawMessage = remember { BringIntoViewRequester() }
    LaunchedEffect(showRaw) { if (showRaw) rawMessage.bringIntoView() }
        Column(
            modifier
                .fillMaxWidth()
                .imePadding() // keep the note/tags fields above the keyboard
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Less common actions sit in a menu, so the sheet ends with what people change most.
            Box(Modifier.fillMaxWidth()) {
                MerchantAvatar(txn.merchant, txn.category, 64.dp, Modifier.align(Alignment.Center))
                Box(Modifier.align(Alignment.TopEnd)) {
                    var menuOpen by remember { mutableStateOf(false) }
                    IconButton(onClick = { menuOpen = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More actions") }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(if (txn.merchant == null) "Name payee" else "Rename payee") },
                            onClick = { menuOpen = false; renaming = true },
                        )
                        if (txn.source != TxnSource.MANUAL) {
                            DropdownMenuItem(
                                text = { Text("Wrong amount or payee? Report it") },
                                onClick = { menuOpen = false; actions.reportWrongReading(txn) },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Not a payment — remove", color = MaterialTheme.colorScheme.error) },
                            onClick = { menuOpen = false; actions.delete(txn); onRemoved() },
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            val shown = payeeName(txn.merchant)
            Text(
                shown ?: if (credit) "Money received" else "Unknown payee",
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            // The name as the bank or UPI app sent it, when the tidy one differs.
            if (txn.merchant != null && shown != txn.merchant) {
                Text(
                    txn.merchant,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Text(
                amountText(txn),
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.SemiBold,
                color = amountColor(txn),
            )
            Text(
                if (txn.source == TxnSource.STATEMENT) "${relativeDay(txn.timestamp)} · time not in the statement" else formatDateTime(txn.timestamp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(20.dp))
            val rows = buildList {
                add("Category" to "${categoryEmoji(txn.category)}  ${txn.category}")
                add((if (credit) "Received in" else "Paid via") to sourceLabel(txn.sourceApp))
                txn.accountLast4?.let { add("Account" to "•• $it") }
                txn.upiRef?.let { add("Reference" to it) }
                add("Type" to if (credit) "Money in" else "Money out")
                val paidBack = splits.filter { it.txnId == txn.id && it.settledAt != null }.sumOf { it.sharePaise }
                if (!credit && paidBack > 0) add("Counts as" to "${formatRupees((txn.amountPaise - paidBack).coerceAtLeast(0))} spent")
                if (credit && actions.isPayback(txn)) add("Counts as" to "Paid back, not income")
            }
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column {
                    rows.forEachIndexed { i, (label, value) ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                            Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(value, fontWeight = FontWeight.Medium, textAlign = TextAlign.End)
                        }
                        if (i < rows.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            Column(Modifier.fillMaxWidth()) {
                Text("Category", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    if (!credit && txn.merchant != null) "Also applies to other payments to this merchant" else "Applies to this payment only",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                // The current category and the five used most, then the rest on request.
                var showAll by remember { mutableStateOf(false) }
                val order = remember { actions.categoryOrder() }
                val shortList = remember(txn.category) { (listOf(txn.category) + order).distinct().take(6) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    (if (showAll) (shortList + order + Categorizer.all).distinct() else shortList).forEach { cat ->
                        FilterChip(
                            selected = cat == txn.category,
                            onClick = { if (cat != txn.category) actions.setCategory(txn, cat) },
                            label = { Text("${categoryEmoji(cat)} $cat") },
                        )
                    }
                    if (!showAll) {
                        FilterChip(selected = false, onClick = { showAll = true }, label = { Text("More…") })
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            NoteAndTags(txn, actions)

            if (txn.type == TxnType.DEBIT) {
                Spacer(Modifier.height(24.dp))
                val knownFriends = remember(splits) {
                    splits.groupingBy { it.person.trim() }.eachCount().entries
                        .sortedByDescending { it.value }.map { it.key }.take(8)
                }
                SplitSection(txn, splits.filter { it.txnId == txn.id }, knownFriends, actions)
            }

            Spacer(Modifier.height(16.dp))
            TextButton(onClick = { showRaw = !showRaw }) {
                Text(if (showRaw) "Hide original message" else "Show original message")
            }
            if (showRaw) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.bringIntoViewRequester(rawMessage),
                ) {
                    Text(shownMessage(txn.rawText), Modifier.padding(14.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    if (renaming) {
        RenamePayeeDialog(
            current = payeeName(txn.merchant) ?: txn.merchant.orEmpty(),
            rawMerchant = txn.merchant,
            onDismiss = { renaming = false },
            onSave = { name -> actions.renamePayee(txn, name); renaming = false },
        )
    }
}

@Composable
private fun RenamePayeeDialog(
    current: String,
    rawMerchant: String?,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(current) }
    val trimmed = text.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (rawMerchant == null) "Name payee" else "Rename payee") },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(80) },
                    label = { Text("Payee name") },
                    placeholder = { Text("e.g. Shree Tea Stall") },
                    supportingText = {
                        Text(
                            if (rawMerchant == null) "Shown on this payment"
                            else "Applies to past and future payments to $rawMerchant",
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(trimmed) }, enabled = trimmed.isNotEmpty() && trimmed != rawMerchant?.trim()) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Everything the payment detail sheet can change. */
class TxnActions(
    val setCategory: (Transaction, String) -> Unit,
    val delete: (Transaction) -> Unit,
    val saveNote: (Transaction, String?, String?) -> Unit,
    val split: (Transaction, List<String>, Boolean) -> Unit,
    val removeSplits: (Transaction) -> Unit,
    val setSettled: (Split, Boolean) -> Unit,
    val addPayment: (ManualPayment) -> Unit,
    val renamePayee: (Transaction, String) -> Unit = { _, _ -> },
    val reportWrongReading: (Transaction) -> Unit = {},
    /** Categories, most used first, for the short list in the payment details. */
    val categoryOrder: () -> List<String> = { Categorizer.all },
    /** Whether this money received paid back a split share (see Paybacks), so it isn't income. */
    val isPayback: (Transaction) -> Boolean = { false },
)

@Composable
private fun SectionTitle(title: String, subtitle: String? = null) {
    Column(Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun NoteAndTags(txn: Transaction, actions: TxnActions) {
    var note by rememberSaveable(txn.id) { mutableStateOf(txn.note.orEmpty()) }
    var tags by rememberSaveable(txn.id) { mutableStateOf(txn.tags.orEmpty().replace(",", ", ")) }
    val changed = note.trim() != txn.note.orEmpty() || Tags.join(Tags.parse(tags)) != txn.tags
    Column(Modifier.fillMaxWidth()) {
        SectionTitle("Note and tags", "Tags group payments across categories, e.g. a trip or an event")
        OutlinedTextField(
            value = note,
            onValueChange = { note = it.take(200) },
            label = { Text("Note") },
            modifier = Modifier.fillMaxWidth(),
            maxLines = 3,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = tags,
            onValueChange = { tags = it.take(120) },
            label = { Text("Tags") },
            placeholder = { Text("Goa trip, Work") },
            supportingText = { Text("Separate with commas") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (changed) {
            Button(onClick = { actions.saveNote(txn, note, tags) }, modifier = Modifier.align(Alignment.End)) { Text("Save") }
        }
    }
}

@Composable
private fun SplitSection(txn: Transaction, splits: List<Split>, knownFriends: List<String>, actions: TxnActions) {
    var asking by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        if (splits.isEmpty()) {
            SectionTitle("Split", "Paid for friends? Track who owes you. Their UPI payback is matched automatically.")
            OutlinedButton(onClick = { asking = true }) { Text("Split this payment") }
        } else {
            val owed = splits.filter { it.settledAt == null }.sumOf { it.sharePaise }
            SectionTitle(
                "Split",
                if (owed > 0) "${formatRupees(owed)} still to come back" else "Everyone has paid back 🎉",
            )
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column {
                    splits.forEachIndexed { i, sp ->
                        Row(
                            Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MerchantAvatar(sp.person, Categorizer.TRANSFERS, 36.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(sp.person, fontWeight = FontWeight.Medium)
                                Text(
                                    if (sp.settledAt != null) "Paid back ${relativeDay(sp.settledAt)}" else "Owes ${formatRupees(sp.sharePaise)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (sp.settledAt != null) CreditGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Checkbox(checked = sp.settledAt != null, onCheckedChange = { actions.setSettled(sp, it) })
                        }
                        if (i < splits.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
            TextButton(onClick = { asking = true }) { Text("Change split") }
        }
    }
    if (asking) {
        SplitDialog(
            txn, splits, knownFriends,
            onDismiss = { asking = false },
            onSave = { people, includeSelf ->
                if (people.isEmpty()) actions.removeSplits(txn) else actions.split(txn, people, includeSelf)
                asking = false
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SplitDialog(
    txn: Transaction,
    current: List<Split>,
    knownFriends: List<String>,
    onDismiss: () -> Unit,
    onSave: (List<String>, Boolean) -> Unit,
) {
    val currentNames = remember(current) { current.map { it.person } }
    // Infer whether the existing split excluded the user (their shares add up to ~the whole payment).
    val initiallyIncludesSelf = remember(current, txn.amountPaise) {
        current.isEmpty() || current.sumOf { it.sharePaise } < txn.amountPaise - current.size
    }
    var names by rememberSaveable { mutableStateOf(currentNames.joinToString(", ")) }
    var includeSelf by rememberSaveable { mutableStateOf(initiallyIncludesSelf) }
    val people = names.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
    val divisor = if (includeSelf) people.size + 1 else people.size.coerceAtLeast(1)
    val share = if (people.isEmpty()) 0 else txn.amountPaise / divisor
    val otherFriends = knownFriends.filter { f -> people.none { it.equals(f, ignoreCase = true) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Split ${formatRupees(txn.amountPaise)}") },
        text = {
            Column {
                Text(
                    if (includeSelf) "Split equally between you and:" else "Split equally between (excluding you):",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = names,
                    onValueChange = { names = it },
                    placeholder = { Text("Rahul, Amit") },
                    supportingText = { Text("Names, separated by commas") },
                    singleLine = true,
                )
                if (otherFriends.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        otherFriends.forEach { friend ->
                            FilterChip(
                                selected = false,
                                onClick = { names = (people + friend).joinToString(", ") },
                                label = { Text("+ $friend") },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth().clickable { includeSelf = !includeSelf },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = includeSelf, onCheckedChange = { includeSelf = it })
                    Text("Include my share", style = MaterialTheme.typography.bodyMedium)
                }
                if (people.isNotEmpty()) {
                    val tail = if (includeSelf) " · your share ${formatRupees(txn.amountPaise - share * people.size)}" else " · paid on their behalf"
                    Text(
                        "${formatRupees(share)} each from ${people.size} ${if (people.size == 1) "person" else "people"}$tail",
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(people, includeSelf) }, enabled = people.isNotEmpty() || current.isNotEmpty()) {
                Text(if (people.isEmpty()) "Remove split" else "Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
