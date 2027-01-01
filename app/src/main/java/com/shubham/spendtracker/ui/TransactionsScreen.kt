package com.shubham.spendtracker.ui

import com.shubham.spendtracker.parser.bankName
import com.shubham.spendtracker.parser.sourceLabel
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.shubham.spendtracker.data.Split
import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnType
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset

private const val ALL = "All"
private const val SPENT = "Spent"
private const val RECEIVED = "Received"

@Composable
fun TransactionsScreen(
    txns: List<Transaction>,
    splits: List<Split>,
    actions: TxnActions,
    modifier: Modifier = Modifier,
    counted: List<Transaction> = txns,
    /** From the caller, so the headings change when the day does. */
    today: LocalDate = LocalDate.now(),
) {
    val countedById = remember(counted) { counted.associateBy { it.id } }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(ALL) }
    var accountFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var sortByAmount by rememberSaveable { mutableStateOf(false) }
    var detailId by rememberSaveable { mutableStateOf<Long?>(null) }
    var dateCode by rememberSaveable { mutableStateOf(DateFilter.AllTime.encode()) }
    val dateFilter = DateFilter.decode(dateCode)
    var pickingRange by remember { mutableStateOf(false) }
    val firstMonth = remember(txns) {
        txns.minOfOrNull { it.timestamp }?.let { YearMonth.from(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())) }
    }

    val categories = remember(txns) {
        txns.groupingBy { it.category }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
    }
    val accounts = remember(txns) {
        txns.mapNotNull { t -> t.accountLast4?.let { last4 -> bankName(t.sourceApp)?.let { "$it ••$last4" } ?: "••$last4" } }
            .distinct().sorted()
    }
    // Tag filters are stored as "#tag" so they can't clash with a category name.
    val tagFilters = remember(txns) { txns.flatMap { it.tagList }.distinctBy { it.lowercase() }.sorted().map { "#$it" } }
    val filtered = remember(txns, query, filter, accountFilter, sortByAmount, dateCode) {
        val q = query.trim()
        // Only a search that is an amount looks at amounts: "zepto 2" isn't every payment with a 2 in it.
        val amount = q.filterNot { it == ',' || it == '₹' || it == ' ' }.takeIf { a -> a.any(Char::isDigit) && a.all { it.isDigit() || it == '.' } }
        val window = dateFilter.window()
        val list = txns.filter { t ->
            if (window != null && t.timestamp !in window) return@filter false
            if (accountFilter != null) {
                val acct = t.accountLast4?.let { last4 -> bankName(t.sourceApp)?.let { "$it ••$last4" } ?: "••$last4" }
                if (acct != accountFilter) return@filter false
            }
            val passesFilter = when (filter) {
                ALL -> true
                SPENT -> t.type == TxnType.DEBIT
                RECEIVED -> t.type == TxnType.CREDIT
                else -> if (filter.startsWith("#")) t.tagList.any { it.equals(filter.drop(1), ignoreCase = true) } else t.category == filter
            }
            if (!passesFilter) return@filter false
            if (q.isEmpty()) return@filter true
            val textMatch = listOfNotNull(t.merchant, payeeName(t.merchant), t.category, sourceLabel(t.sourceApp), t.upiRef, t.note, t.tags, t.accountLast4)
                .any { it.contains(q, ignoreCase = true) }
            val amountMatch = amount != null &&
                t.amountPaise.toBigDecimal().movePointLeft(2).setScale(2).toPlainString().let { amount in (if ('.' in amount) it else it.substringBefore('.')) }
            textMatch || amountMatch
        }
        if (sortByAmount) list.sortedByDescending { it.amountPaise } else list
    }
    // Grouped by the actual date (not its label), so the same day in different years stays apart.
    val grouped = remember(filtered, sortByAmount) {
        if (sortByAmount) emptyMap()
        else filtered.groupBy { java.time.Instant.ofEpochMilli(it.timestamp).atZone(java.time.ZoneId.systemDefault()).toLocalDate() }
    }
    // Sums use what each payment counts as (see Paybacks); the rows show the real amounts.
    val sums = remember(filtered, countedById) { filtered.map { countedById[it.id] ?: it } }
    val spent = sums.filter { it.type == TxnType.DEBIT && it.category != Categorizer.SELF }
    val received = sums.filter { it.type == TxnType.CREDIT && it.category != Categorizer.SELF }

    var choosingFilter by remember { mutableStateOf(false) }

    // Wide screens (an unfolded foldable, a tablet): the list on the left, the open payment on the right.
    BoxWithConstraints(modifier.fillMaxSize()) {
    val twoPane = maxWidth >= TwoPaneMinWidth
    val list = @Composable { listModifier: Modifier ->
    // Bottom room for the Add payment button, so it never covers the last payment.
    LazyColumn(listModifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        item(key = "search") {
            TextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search merchant, amount, tag, ref or account") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, contentDescription = "Clear") }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        item(key = "dates") {
            DateBar(
                filter = dateFilter,
                firstMonth = firstMonth,
                thisMonth = YearMonth.from(today),
                onChange = { dateCode = it.encode() },
                onPickRange = { pickingRange = true },
            )
        }
        item(key = "filters") {
            // Spent / Received, plus one button for category, tag, account or sort; active extras show on the chip.
            val byCategory = filter !in listOf(ALL, SPENT, RECEIVED)
            val hasExtras = byCategory || accountFilter != null || sortByAmount
            val filterLabel = buildList {
                if (byCategory) add(if (filter.startsWith("#")) filter else "${categoryEmoji(filter)} $filter")
                accountFilter?.let { add(it) }
                if (sortByAmount) add("Largest")
            }.joinToString(" · ").ifEmpty { "Filters" }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(SPENT, RECEIVED).forEach { f ->
                    FilterChip(
                        selected = f == filter,
                        onClick = { filter = if (f == filter) ALL else f },
                        label = { Text(f) },
                        shape = RoundedCornerShape(50),
                    )
                }
                FilterChip(
                    selected = hasExtras,
                    onClick = { choosingFilter = true },
                    label = { Text(filterLabel, maxLines = 1) },
                    leadingIcon = { Icon(AppIcons.FilterList, contentDescription = null, Modifier.size(18.dp)) },
                    trailingIcon = if (hasExtras) {
                        {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = "Clear filters",
                                Modifier.size(18.dp).clickable {
                                    if (byCategory) filter = ALL
                                    accountFilter = null
                                    sortByAmount = false
                                },
                            )
                        }
                    } else null,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
        item(key = "summary") {
            // One line, so the payments start higher up.
            val count = filtered.size
            Text(
                buildString {
                    append("Spent ${formatRupeesShort(spent.sumOf { it.amountPaise })}")
                    append(" · Received ${formatRupeesShort(received.sumOf { it.amountPaise })}")
                    append(" · $count ${if (count == 1) "payment" else "payments"}")
                },
                Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (filtered.isEmpty()) {
            item(key = "empty") {
                Column(
                    Modifier.fillMaxWidth().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("🔍", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.displaySmall)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            txns.isEmpty() -> "No payments tracked yet. They'll appear here as soon as your bank sends an alert."
                            query.isBlank() && filter == ALL && accountFilter == null && dateFilter != DateFilter.AllTime ->
                                "No payments in ${dateFilter.label()}."
                            query.isBlank() && (filter != ALL || accountFilter != null) ->
                                "No payments match the active filters."
                            else -> "Nothing matches your search."
                        },
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (sortByAmount && filtered.isNotEmpty()) {
            // A row per item: "All time" can be thousands of payments, too many to lay out at once.
            itemsIndexed(filtered, key = { _, t -> "a${t.id}" }) { i, t ->
                val first = i == 0
                val last = i == filtered.lastIndex
                Surface(
                    shape = RoundedCornerShape(
                        topStart = if (first) 24.dp else 0.dp, topEnd = if (first) 24.dp else 0.dp,
                        bottomStart = if (last) 24.dp else 0.dp, bottomEnd = if (last) 24.dp else 0.dp,
                    ),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = if (first) 8.dp else 0.dp, bottom = if (last) 8.dp else 0.dp),
                ) {
                    Column(Modifier.padding(top = if (first) 4.dp else 0.dp, bottom = if (last) 4.dp else 0.dp)) {
                        TxnRow(t, onClick = { detailId = t.id }, showDay = true, today = today, selected = twoPane && t.id == detailId)
                        if (!last) {
                            HorizontalDivider(
                                Modifier.padding(start = 70.dp, end = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                            )
                        }
                    }
                }
            }
        }

        grouped.forEach { (date, list) ->
            val day = relativeDay(list.first().timestamp, today)
            item(key = "h$date") {
                Row(
                    Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(day, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    val daySpent = list.map { countedById[it.id] ?: it }.filter { it.type == TxnType.DEBIT && it.category != Categorizer.SELF }.sumOf { it.amountPaise }
                    if (daySpent > 0) {
                        Text(
                            formatRupeesShort(daySpent),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item(key = "g$date") {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        list.forEachIndexed { i, t ->
                            TxnRow(t, onClick = { detailId = t.id }, selected = twoPane && t.id == detailId)
                            if (i < list.lastIndex) {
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
    }

    }
    val open = txns.find { it.id == detailId }
    if (twoPane) {
        Row(Modifier.fillMaxSize()) {
            list(Modifier.weight(1f))
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.weight(1f).fillMaxSize().padding(end = 16.dp, bottom = 16.dp),
            ) {
                if (open != null) {
                    WhenUnlocked { TxnDetailContent(open, splits, actions, onRemoved = { detailId = null }, Modifier.padding(top = 12.dp, bottom = 72.dp)) }
                } else {
                    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text(
                            "Pick a payment to see its details",
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    } else {
        list(Modifier)
        // On a phone the payment opens in a sheet; folding the screen with one open moves it here.
        if (open != null) WhenUnlocked { TxnDetailSheet(open, splits, actions, onDismiss = { detailId = null }) }
    }
    }

    // Sheets and dialogs are separate windows above the lock screen: leave them out while locked.
    WhenUnlocked {
        if (choosingFilter) {
            FilterSheet(
                categories = categories,
                tags = tagFilters,
                accounts = accounts,
                current = filter,
                currentAccount = accountFilter,
                sortByAmount = sortByAmount,
                onPick = { filter = it; choosingFilter = false },
                onPickAccount = { accountFilter = it; choosingFilter = false },
                onToggleSort = { sortByAmount = !sortByAmount; choosingFilter = false },
                onDismiss = { choosingFilter = false },
            )
        }
        if (pickingRange) {
            RangePickerDialog(
                initial = dateFilter as? DateFilter.Range,
                showMonth = when (dateFilter) {
                    is DateFilter.Month -> dateFilter.month
                    is DateFilter.Range -> YearMonth.from(dateFilter.start)
                    DateFilter.AllTime -> null
                },
                onPick = { dateCode = it.encode(); pickingRange = false },
                onDismiss = { pickingRange = false },
            )
        }
    }
}

private val DateMenuWidth = 200.dp
internal val TwoPaneMinWidth = 640.dp

/**
 * ‹ November 2026 › with a menu on the label: All time, This month, Last month or a custom range.
 * The arrows step one month at a time, from the first tracked payment up to this month.
 */
@Composable
private fun DateBar(filter: DateFilter, firstMonth: YearMonth?, thisMonth: YearMonth, onChange: (DateFilter) -> Unit, onPickRange: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    var labelWidth by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    val month = (filter as? DateFilter.Month)?.month
    val canGoBack = when (filter) {
        DateFilter.AllTime -> true
        is DateFilter.Month -> firstMonth == null || filter.month > firstMonth
        is DateFilter.Range -> false
    }
    val canGoForward = month != null && month < thisMonth

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = { onChange(DateFilter.Month(month?.minusMonths(1) ?: thisMonth)) },
            enabled = canGoBack,
        ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous month") }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Box {
                Row(
                    Modifier
                        .onSizeChanged { labelWidth = it.width }
                        .clip(RoundedCornerShape(50))
                        .clickable { menuOpen = true }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(filter.label(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = "Choose dates")
                }
                // A fixed-width menu, centred under the label, with the current choice ticked.
                DropdownMenu(
                    expanded = menuOpen && !LocalAppLocked.current,
                    onDismissRequest = { menuOpen = false },
                    offset = DpOffset(with(density) { labelWidth.toDp() } / 2 - DateMenuWidth / 2, 4.dp),
                    modifier = Modifier.width(DateMenuWidth),
                ) {
                    listOf(
                        "All time" to DateFilter.AllTime,
                        "This month" to DateFilter.Month(thisMonth),
                        "Last month" to DateFilter.Month(thisMonth.minusMonths(1)),
                        "Custom range…" to null,
                    ).forEach { (label, choice) ->
                        val current = if (choice == null) filter is DateFilter.Range else filter == choice
                        DropdownMenuItem(
                            text = { Text(label, fontWeight = if (current) FontWeight.SemiBold else null) },
                            onClick = { menuOpen = false; if (choice == null) onPickRange() else onChange(choice) },
                            trailingIcon = { if (current) Icon(Icons.Filled.Check, contentDescription = "Selected") },
                        )
                    }
                }
            }
        }
        if (filter is DateFilter.Range) {
            IconButton(onClick = { onChange(DateFilter.AllTime) }) { Icon(Icons.Filled.Close, contentDescription = "Clear dates") }
        } else {
            IconButton(
                onClick = { month?.let { onChange(DateFilter.Month(it.plusMonths(1))) } },
                enabled = canGoForward,
            ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next month") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RangePickerDialog(initial: DateFilter.Range?, showMonth: YearMonth?, onPick: (DateFilter.Range) -> Unit, onDismiss: () -> Unit) {
    // The picker works in UTC midnights; convert at the edges only.
    fun LocalDate.utc() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    fun Long.date() = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()
    val today = LocalDate.now()
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = initial?.start?.utc(),
        initialSelectedEndDateMillis = initial?.end?.utc(),
        initialDisplayedMonthMillis = showMonth?.atDay(1)?.utc(),
        selectableDates = object : androidx.compose.material3.SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis.date() <= today
            override fun isSelectableYear(year: Int) = year <= today.year
        },
    )
    val start = state.selectedStartDateMillis?.date()
    val end = state.selectedEndDateMillis?.date()
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = { start?.let { onPick(DateFilter.Range(it, end ?: it)) } },
                enabled = start != null,
            ) { Text("Show") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    ) {
        DateRangePicker(
            state,
            Modifier.weight(1f),
            title = { Text("Choose dates", Modifier.padding(start = 24.dp, top = 16.dp)) },
            headline = {
                Text(
                    if (start == null) "Start date – end date" else DateFilter.Range(start, end ?: start).label(),
                    Modifier.padding(start = 24.dp, end = 12.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                )
            },
        )
    }
}

/** Categories (most used first), tags, accounts and sort order to narrow the list to. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun FilterSheet(
    categories: List<String>,
    tags: List<String>,
    accounts: List<String>,
    current: String,
    currentAccount: String?,
    sortByAmount: Boolean,
    onPick: (String) -> Unit,
    onPickAccount: (String?) -> Unit,
    onToggleSort: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
            Text("Show only", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(16.dp))
            Text("Sort", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(selected = !sortByAmount, onClick = { if (sortByAmount) onToggleSort() else onDismiss() }, label = { Text("Newest first") })
                FilterChip(selected = sortByAmount, onClick = { if (!sortByAmount) onToggleSort() else onDismiss() }, label = { Text("Largest first") })
            }
            if (accounts.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text("Account", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    accounts.forEach { a ->
                        FilterChip(selected = a == currentAccount, onClick = { onPickAccount(if (a == currentAccount) null else a) }, label = { Text(a) })
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("Category", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                categories.forEach { c ->
                    FilterChip(selected = c == current, onClick = { onPick(if (c == current) ALL else c) }, label = { Text("${categoryEmoji(c)} $c") })
                }
            }
            if (tags.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text("Tag", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    tags.forEach { t ->
                        FilterChip(selected = t == current, onClick = { onPick(if (t == current) ALL else t) }, label = { Text(t) })
                    }
                }
            }
        }
    }
}
