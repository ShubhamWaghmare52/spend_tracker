package com.shubham.spendtracker.ui

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shubham.spendtracker.data.DailyLimit
import com.shubham.spendtracker.insights.AccountBalance
import com.shubham.spendtracker.insights.Balances
import com.shubham.spendtracker.insights.Cadence
import com.shubham.spendtracker.insights.Upcoming
import com.shubham.spendtracker.insights.UpcomingPayment
import com.shubham.spendtracker.insights.MonthFlow
import com.shubham.spendtracker.insights.Savings
import com.shubham.spendtracker.insights.RecurringPayment
import com.shubham.spendtracker.insights.WrapStats
import com.shubham.spendtracker.insights.Wrapped
import com.shubham.spendtracker.data.ManualPayment
import com.shubham.spendtracker.data.Split
import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnType
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs

enum class Period(val label: String, val noun: String) {
    TODAY("Today", "yesterday"),
    WEEK("Week", "last week"),
    MONTH("Month", "last month"),
}

private val zone: ZoneId get() = ZoneId.systemDefault()
private fun LocalDate.millis() = atStartOfDay(zone).toInstant().toEpochMilli()
private fun Long.toDate() = Instant.ofEpochMilli(this).atZone(zone).toLocalDate()

private fun startDate(period: Period, today: LocalDate = LocalDate.now()) = when (period) {
    Period.TODAY -> today
    Period.WEEK -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
    Period.MONTH -> today.withDayOfMonth(1)
}

private fun startOf(period: Period) = startDate(period).millis()

/**
 * What the hero ring measures for [period]: the daily limit scaled to the whole period, and for Week/Month
 * the pace, i.e. the share of that limit you'd have used by the end of [today] spending exactly the daily limit.
 */
internal data class RingTarget(val limit: Long, val pace: Float?)

internal fun ringTarget(period: Period, dailyLimit: Long, today: LocalDate = LocalDate.now()): RingTarget {
    val days = when (period) {
        Period.TODAY -> return RingTarget(dailyLimit, null)
        Period.WEEK -> 7
        Period.MONTH -> today.lengthOfMonth()
    }
    val elapsed = ChronoUnit.DAYS.between(startDate(period, today), today).toInt() + 1
    return RingTarget(dailyLimit * days, elapsed.toFloat() / days)
}

/** The same stretch of time one period earlier, e.g. Sunday–now of last week. Ends where [period] starts: February is shorter than March. */
internal fun previousWindow(period: Period, today: LocalDate, now: Long = System.currentTimeMillis()): Pair<Long, Long> {
    val start = startDate(period, today)
    val prev = when (period) {
        Period.TODAY -> start.minusDays(1)
        Period.WEEK -> start.minusWeeks(1)
        Period.MONTH -> start.minusMonths(1)
    }.millis()
    return prev to minOf(prev + (now - start.millis()), start.millis())
}

private val longDayFmt = DateTimeFormatter.ofPattern("EEEE, d MMM")

private fun isSpend(t: Transaction) = t.type == TxnType.DEBIT && t.category != Categorizer.SELF

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    txns: List<Transaction>,
    /** [txns] as they count towards totals (see Paybacks). Sums use these; lists show the real rows. */
    counted: List<Transaction>,
    playIntro: Boolean,
    onIntroStarted: () -> Unit,
    amountsHidden: Boolean,
    onToggleHidden: () -> Unit,
    showBalances: Boolean,
    budgets: Map<String, Long>,
    onOpenSort: () -> Unit,
    smsGranted: Boolean,
    smsBlocked: Boolean,
    notifEnabled: Boolean,
    onGrantSms: () -> Unit,
    onEnableNotif: () -> Unit,
    alertsBlocked: Boolean,
    onAllowAlerts: () -> Unit,
    dailyLimit: Long,
    onSetLimit: (Long) -> Unit,
    lowBalance: Long,
    onSetLowBalance: (Long) -> Unit,
    onDismissGap: (String) -> Unit,
    onDismissUpcoming: (com.shubham.spendtracker.data.UpcomingDebit) -> Unit = {},
    onDismissRecurring: (RecurringPayment) -> Unit = {},
    splits: List<Split>,
    insights: OverviewInsights,
    actions: TxnActions,
    onOpenSplits: () -> Unit,
    onOpenReview: () -> Unit,
    statementDue: Boolean = false,
    onImportStatement: () -> Unit = {},
    onPutOffStatement: () -> Unit = {},
    splitSuggestion: com.shubham.spendtracker.data.SplitSuggestions.Suggestion? = null,
    onAcceptSplit: (com.shubham.spendtracker.data.SplitSuggestions.Suggestion) -> Unit = {},
    onDismissSplit: (com.shubham.spendtracker.data.SplitSuggestions.Suggestion) -> Unit = {},
    backupReminder: com.shubham.spendtracker.data.BackupReminder.Kind? = null,
    onFixBackup: () -> Unit = {},
    onPutOffBackup: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var period by rememberSaveable { mutableStateOf(Period.WEEK) }
    var editingLimit by rememberSaveable { mutableStateOf(false) }
    var editingLowBalance by rememberSaveable { mutableStateOf(false) }
    var addingPayment by rememberSaveable(stateSaver = ManualPaymentSaver) { mutableStateOf<ManualPayment?>(null) }
    var dismissingUpcoming by remember { mutableStateOf<com.shubham.spendtracker.data.UpcomingDebit?>(null) }
    var listQuery by remember { mutableStateOf<PaymentQuery?>(null) }
    var selectedBar by remember { mutableStateOf<Int?>(null) }
    var detailId by rememberSaveable { mutableStateOf<Long?>(null) }

    val today = insights.today
    val periodStart = startDate(period, today).millis()
    val inPeriod = remember(counted, periodStart) { counted.filter { it.timestamp >= periodStart && it.category != Categorizer.SELF } }
    val spent = inPeriod.filter(::isSpend)
    val spentTotal = spent.sumOf { it.amountPaise }
    val receivedTotal = inPeriod.filter { it.type == TxnType.CREDIT }.sumOf { it.amountPaise }
    // Coming back to the app moves the point of the day it compares up to.
    var openedAt by remember { mutableStateOf(System.currentTimeMillis()) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { openedAt = System.currentTimeMillis() }
    // Keyed by period too: on a Sunday "Today" and "Week" start at the same time.
    val prevTotal = remember(counted, period, periodStart, today, openedAt) {
        val (from, to) = previousWindow(period, today)
        counted.filter { it.timestamp in from until to && isSpend(it) }.sumOf { it.amountPaise }
    }
    val ring = ringTarget(period, dailyLimit, today)
    LaunchedEffect(Unit) { if (playIntro) onIntroStarted() }
    // Meters fill and bars grow again whenever the period changes.
    val growth = rememberGrowth(period, delayMs = if (playIntro) 200 else 0)

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        if (!smsGranted || !notifEnabled) SetupCard(smsGranted, smsBlocked, notifEnabled, onGrantSms, onEnableNotif)
        if (alertsBlocked) AlertsOffCard(onAllowAlerts)

        Entrance(0, playIntro) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            Period.entries.forEachIndexed { i, p ->
                SegmentedButton(
                    selected = p == period,
                    onClick = { period = p; selectedBar = null },
                    shape = SegmentedButtonDefaults.itemShape(i, Period.entries.size),
                    icon = {},
                ) { Text(p.label) }
            }
        }
        }

        // Hero: period total on the brand gradient, with the limit for the same period as the icon's ring
        Entrance(1, playIntro) {
            HeroCard(
                label = when (period) {
                    Period.TODAY -> "Spent today"
                    Period.WEEK -> "Spent this week"
                    Period.MONTH -> "Spent this month"
                },
                spent = spentTotal,
                previous = prevTotal,
                previousNoun = period.noun,
                payments = spent.size,
                received = receivedTotal,
                limitPeriod = period,
                ringLimit = ring.limit,
                ringPace = ring.pace,
                fill = growth::value,
                onEditLimit = { editingLimit = true },
                amountsHidden = amountsHidden,
                onToggleHidden = onToggleHidden,
            )
        }

        // Friends who owe the user from split payments
        val owedSplits = splits.filter { it.settledAt == null }
        if (owedSplits.isNotEmpty()) {
            Entrance(2, playIntro) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenSplits),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("🤝", style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Friends owe you ${formatRupeesShort(owedSplits.sumOf { it.sharePaise })}", fontWeight = FontWeight.SemiBold)
                            val people = owedSplits.map { it.person.lowercase() }.distinct().size
                            Text(
                                "$people ${if (people == 1) "person" else "people"} · tap to see who",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        // Bank balances from the SMS, with the low-balance alert amount
        val balances = insights.balances
        if (showBalances && balances.isNotEmpty()) {
            Entrance(2, playIntro) {
                BalancesCard(balances, lowBalance, onEditAlert = { editingLowBalance = true })
            }
        }

        // One "Coming up" list: autopays, mandates and EMIs the bank announced (with a warning when the
        // balance won't cover them), then repeating payments it hasn't announced.
        val coming = insights.upcoming
        val repeating = remember(insights) { Upcoming.unannounced(insights.recurring, coming) }
        if (coming.isNotEmpty() || repeating.isNotEmpty()) {
            Entrance(2, playIntro) {
                UpcomingCard(
                    coming, repeating, insights.recurring.sumOf { it.monthlyEquivalentPaise }, showBalances,
                    onTapNotice = { dismissingUpcoming = it.notice },
                    onOpenRepeating = { r ->
                        listQuery = PaymentQuery(
                            title = payeeName(r.merchant) ?: r.merchant,
                            from = 0,
                            to = Long.MAX_VALUE,
                            merchant = r.merchant,
                            merchantKey = Categorizer.merchantKey(r.merchant),
                            notRecurringAction = { onDismissRecurring(r) },
                        )
                    },
                )
            }
        }

        // Balances that don't add up: money that moved without an SMS or notification (last 30 days)
        val gaps = insights.gaps
        if (gaps.isNotEmpty()) {
            Entrance(2, playIntro) {
                BalanceCheckCard(gaps, onAdd = { addingPayment = paymentFor(it) }, onDismiss = { onDismissGap(it.key) })
            }
        }

        // A payment that friends seem to have paid their shares of
        if (splitSuggestion != null) {
            Entrance(2, playIntro) { SplitNudge(splitSuggestion, { onAcceptSplit(splitSuggestion) }, { onDismissSplit(splitSuggestion) }) }
        }

        // Data that isn't safely backed up: no automatic backup, or the last one failed or is old
        if (backupReminder != null) {
            Entrance(2, playIntro) { BackupNudge(backupReminder, onFixBackup, onPutOffBackup) }
        }

        // Once a month: import last month's statement for the small payments banks don't send an SMS for
        if (statementDue) {
            Entrance(2, playIntro) { StatementNudge(onImportStatement, onPutOffStatement) }
        }

        // Chart, or today's list
        Entrance(3, playIntro) {
        when (period) {
            Period.TODAY -> {
                val today = txns.filter { it.timestamp >= periodStart && it.category != Categorizer.SELF }.sortedByDescending { it.timestamp }
                val all = txns.count { it.timestamp >= periodStart } // the full list shows self transfers too
                SectionCard("Today's payments", trailing = if (today.size > 5) "See all $all" else null, onTrailing = {
                    listQuery = PaymentQuery("Today", periodStart, Long.MAX_VALUE)
                }) {
                    if (today.isEmpty()) {
                        EmptyLine("No payments yet today.")
                    } else {
                        Column(Modifier.padding(horizontal = 0.dp)) {
                            today.take(5).forEach { t -> TxnRow(t, onClick = { detailId = t.id }) }
                        }
                    }
                }
            }
            // Nothing spent yet (a Sunday morning, the 1st): one line instead of an empty chart.
            Period.WEEK, Period.MONTH -> if (spentTotal == 0L) {
                SectionCard(
                    if (period == Period.WEEK) "No spending yet this week" else "No spending yet this month",
                    subtitle = if (prevTotal > 0) "By this time ${period.noun} you'd spent ${formatRupeesShort(prevTotal)}" else null,
                ) {}
            } else {
                val start = startDate(period, today)
                val days = if (period == Period.WEEK) 7 else start.lengthOfMonth()
                val perDay = LongArray(days)
                spent.forEach {
                    val idx = ChronoUnit.DAYS.between(start, it.timestamp.toDate()).toInt()
                    if (idx in 0 until days) perDay[idx] += it.amountPaise
                }
                val todayIdx = ChronoUnit.DAYS.between(start, today).toInt()
                val openDay = { i: Int ->
                    selectedBar = i
                    val day = start.plusDays(i.toLong())
                    listQuery = PaymentQuery(day.format(longDayFmt), day.millis(), day.plusDays(1).millis())
                }
                SectionCard("Daily spending", subtitle = if (period == Period.WEEK) "Tap a bar to see that day" else "Tap a day to see its payments") {
                    if (period == Period.WEEK) {
                        val labels = List(days) { i -> start.plusDays(i.toLong()).dayOfWeek.name.take(3).lowercase().replaceFirstChar(Char::uppercase) }
                        BarChart(perDay, labels, todayIdx, selectedBar, growth::value, openDay)
                    } else {
                        CalendarHeatmap(perDay, start, todayIdx, selectedBar, growth::value, openDay)
                    }
                    val avgDays = (todayIdx + 1).coerceAtLeast(1)
                    Row(Modifier.fillMaxWidth()) {
                        Stat("Daily average", formatRupeesShort(spentTotal / avgDays), Modifier.weight(1f))
                        val best = perDay.withIndex().maxByOrNull { it.value }
                        if (best != null && best.value > 0) {
                            Stat(
                                "Biggest day",
                                "${formatRupeesShort(best.value)} · ${start.plusDays(best.index.toLong()).format(DateTimeFormatter.ofPattern("EEE d"))}",
                                Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
        }

        // Savings: money in vs out over six months (Month view only)
        if (period == Period.MONTH) {
            val flows = insights.savings
            val now = flows.lastOrNull()
            if (now != null && flows.any { it.incomePaise > 0 || it.spentPaise > 0 }) {
                Entrance(4, playIntro) {
                    SectionCard(
                        "Savings",
                        subtitle = when {
                            now.savedPaise >= 0 && now.savingsRate != null ->
                                "Saved ${formatRupeesShort(now.savedPaise)} this month · ${now.savingsRate}% of income"
                            now.savedPaise < 0 -> "Spent ${formatRupeesShort(-now.savedPaise)} more than came in this month"
                            else -> "No income recorded this month yet"
                        },
                    ) {
                        SavingsChart(flows, growth::value)
                    }
                }
            }
        }

        // Categories
        val byCategory = spent.groupBy { it.category }
            .mapValues { (_, v) -> v.sumOf { it.amountPaise } }
            .entries.sortedByDescending { it.value }
        val unsorted = insights.unsorted
        if (byCategory.isNotEmpty()) Entrance(4, playIntro) {
        SectionCard(
            "Where it went",
            subtitle = if (period == Period.MONTH && budgets.isNotEmpty()) "Bars show your monthly budgets" else null,
        ) {
            byCategory.forEach { (cat, amt) ->
                BreakdownRow(
                    category = cat,
                    title = cat,
                    subtitle = spent.count { it.category == cat }.let { n -> "$n ${if (n == 1) "payment" else "payments"}" },
                    amount = amt,
                    share = amt.toFloat() / spentTotal.coerceAtLeast(1),
                    budget = if (period == Period.MONTH) budgets[cat] ?: 0L else 0L,
                    fill = growth::value,
                    onClick = { listQuery = PaymentQuery("${categoryEmoji(cat)} $cat", periodStart, Long.MAX_VALUE, category = cat) },
                )
            }
            if (unsorted > 0) SortPrompt(unsorted, onOpenSort)
        }
        } else if (unsorted > 0) {
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) { SortPrompt(unsorted, onOpenSort) }
        }

        // Top merchants
        val byMerchant = spent.filter { it.merchant != null }
            .groupBy { Categorizer.merchantKey(it.merchant) ?: it.merchant!! }
            .values.sortedByDescending { list -> list.sumOf { it.amountPaise } }.take(5)
        if (byMerchant.isNotEmpty()) {
            Entrance(5, playIntro) {
            SectionCard("Top places") {
                byMerchant.forEach { list ->
                    val latest = list.maxBy { it.timestamp }
                    val merchant = latest.merchant!!
                    val amt = list.sumOf { it.amountPaise }
                    val title = payeeName(merchant) ?: merchant
                    BreakdownRow(
                        category = latest.category,
                        merchant = merchant,
                        title = title,
                        subtitle = "${list.size} ${if (list.size == 1) "payment" else "payments"} · ${latest.category}",
                        amount = amt,
                        share = amt.toFloat() / spentTotal.coerceAtLeast(1),
                        fill = growth::value,
                        onClick = { listQuery = PaymentQuery(title, periodStart, Long.MAX_VALUE, merchant = merchant, merchantKey = Categorizer.merchantKey(merchant)) },
                    )
                }
            }
            }
        }

        // The month's recap, one tap away
        val review = insights.review
        if (review != null) {
            Entrance(5, playIntro) { ReviewCard(review, onOpenReview) }
        }
        Spacer(Modifier.height(8.dp))
    }

    // Sheets and dialogs are separate windows above the lock screen: leave them out while locked.
    WhenUnlocked {
        listQuery?.let { q ->
            PaymentListSheet(q, txns, counted, onDismiss = { listQuery = null; selectedBar = null }, onOpen = { detailId = it.id })
        }
        txns.find { it.id == detailId }?.let { t ->
            TxnDetailSheet(
                t, splits, actions,
                onDismiss = { detailId = null },
                // The list sheet would cover the "Undo" message.
                onRemoved = { detailId = null; listQuery = null; selectedBar = null },
            )
        }
        addingPayment?.let { initial ->
            AddPaymentDialog(
                initial,
                accounts = insights.balances,
                onDismiss = { addingPayment = null },
                onSave = { actions.addPayment(it); addingPayment = null },
            )
        }
        if (editingLowBalance) {
            AmountDialog(
                "Alert when a balance drops below",
                lowBalance,
                "Turn off alert",
                onDismiss = { editingLowBalance = false },
                onSave = { onSetLowBalance(it); editingLowBalance = false },
            )
        }
        if (editingLimit) {
            LimitDialog(dailyLimit, onDismiss = { editingLimit = false }, onSave = { onSetLimit(it); editingLimit = false })
        }
        dismissingUpcoming?.let { notice ->
            AlertDialog(
                onDismissRequest = { dismissingUpcoming = null },
                title = { Text(payeeName(notice.payee) ?: "Automatic debit") },
                text = { Text("Hide this ${formatRupees(notice.amountPaise)} notice if it was already paid or cancelled.") },
                confirmButton = {
                    TextButton(onClick = { onDismissUpcoming(notice); dismissingUpcoming = null }) { Text("Already paid / hide") }
                },
                dismissButton = { TextButton(onClick = { dismissingUpcoming = null }) { Text("Keep") } },
            )
        }
    }
}

@Composable
private fun BarChart(
    values: LongArray,
    labels: List<String>,
    todayIndex: Int,
    selected: Int?,
    growth: () -> Float,
    onTap: (Int) -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    val future = MaterialTheme.colorScheme.surfaceContainerHighest
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val selectedStyle = labelStyle.copy(color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
    val max = (values.maxOrNull() ?: 0L).coerceAtLeast(1L)
    val spoken = "Spending by day. " + labels.take(todayIndex + 1).mapIndexed { i, l -> "$l ${formatRupeesShort(values[i])}" }.joinToString(", ")

    Canvas(
        Modifier
            .fillMaxWidth()
            .height(170.dp)
            .semantics { contentDescription = spoken }
            .pointerInput(values.size, todayIndex) {
                detectTapGestures { o ->
                    val i = (o.x / (size.width.toFloat() / values.size)).toInt().coerceIn(0, values.size - 1)
                    if (i <= todayIndex) onTap(i)
                }
            },
    ) {
        val labelH = 20.dp.toPx()
        val valueH = 18.dp.toPx()
        val chartH = size.height - labelH - valueH
        val slot = size.width / values.size
        val barW = slot * if (values.size <= 7) 0.55f else 0.62f
        val minH = 4.dp.toPx()
        // Bars rise in a left-to-right wave: each starts a little after its neighbour.
        val g = growth()
        val spread = values.size / 2f + 3f
        values.forEachIndexed { i, v ->
            val p = ((g * (values.size + spread) - i) / spread).coerceIn(0f, 1f)
            val eased = 1f - (1f - p) * (1f - p) * (1f - p)
            val full = if (v == 0L) minH else (chartH * v / max).coerceAtLeast(minH)
            val h = (full * eased).coerceAtLeast(minOf(minH, full))
            val color = when {
                i > todayIndex -> future
                selected != null && selected != i -> primary.copy(alpha = 0.35f)
                else -> primary
            }
            val x = i * slot + (slot - barW) / 2
            drawRoundRect(
                color,
                Offset(x, valueH + chartH - h),
                Size(barW, h),
                CornerRadius(minOf(barW / 2, 8.dp.toPx())),
            )
            if (i == selected && v > 0) {
                val m = measurer.measure(formatRupeesShort(v), selectedStyle)
                val tx = (i * slot + slot / 2 - m.size.width / 2).coerceIn(0f, size.width - m.size.width)
                drawText(m, topLeft = Offset(tx, valueH + chartH - h - m.size.height - 2.dp.toPx()))
            }
            if (labels[i].isNotEmpty()) {
                val m = measurer.measure(labels[i], if (i == selected || (selected == null && i == todayIndex)) selectedStyle else labelStyle)
                val tx = (i * slot + slot / 2 - m.size.width / 2).coerceIn(0f, size.width - m.size.width)
                drawText(m, topLeft = Offset(tx, size.height - labelH + 4.dp.toPx()))
            }
        }
    }
}

/** Calendar cells are wider than tall so a whole month fits without dominating the screen. */
private const val CellHeight = 0.62f

/**
 * A month as a Sunday-first calendar, each day shaded by how much was spent. Square-root scaling keeps
 * one big day from washing out the rest; today is ringed and days still to come are left blank.
 */
@Composable
private fun CalendarHeatmap(
    values: LongArray,
    start: LocalDate,
    todayIndex: Int,
    selected: Int?,
    growth: () -> Float,
    onTap: (Int) -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val empty = MaterialTheme.colorScheme.surfaceContainerHighest
    val onSurface = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val measurer = rememberTextMeasurer()
    val dayStyle = MaterialTheme.typography.labelSmall
    val offset = start.dayOfWeek.value % 7 // Sunday = 0
    val rows = (offset + values.size + 6) / 7
    val max = (values.maxOrNull() ?: 0L).coerceAtLeast(1L)
    fun shade(v: Long) = if (v == 0L) 0f else 0.25f + 0.75f * kotlin.math.sqrt(v.toFloat() / max)
    val upToToday = values.take(todayIndex + 1)
    val busiest = upToToday.withIndex().maxByOrNull { it.value }
    val spoken = buildString {
        append("Spending calendar. ${formatRupeesShort(upToToday.sum())} so far")
        if (busiest != null && busiest.value > 0) append(", most on the ${busiest.index + 1}${ordinal(busiest.index + 1)}, ${formatRupeesShort(busiest.value)}")
        append(". ${upToToday.count { it == 0L }} days with no spending.")
    }

    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth()) {
            listOf("S", "M", "T", "W", "T", "F", "S").forEach {
                Text(it, Modifier.weight(1f), style = dayStyle, color = muted, textAlign = TextAlign.Center)
            }
        }
        Canvas(
            Modifier
                .fillMaxWidth()
                .aspectRatio(7f / (rows * CellHeight))
                .semantics { contentDescription = spoken }
                .pointerInput(values.size, todayIndex, offset) {
                    detectTapGestures { o ->
                        val cell = size.width / 7f
                        val col = (o.x / cell).toInt().coerceIn(0, 6)
                        val row = (o.y / (cell * CellHeight)).toInt().coerceIn(0, rows - 1)
                        val i = row * 7 + col - offset
                        if (i in 0..minOf(todayIndex, values.size - 1)) onTap(i)
                    }
                },
        ) {
            val cell = size.width / 7f
            val gap = 4.dp.toPx()
            val rowH = cell * CellHeight
            val cellSize = Size(cell - gap, rowH - gap)
            val radius = CornerRadius(8.dp.toPx())
            // Days fade in down the calendar, each a little after the one before.
            val g = growth()
            val spread = 10f
            values.forEachIndexed { i, v ->
                val slot = i + offset
                val topLeft = Offset((slot % 7) * cell + gap / 2, (slot / 7) * rowH + gap / 2)
                val p = ((g * (values.size + spread) - i) / spread).coerceIn(0f, 1f)
                val future = i > todayIndex
                val s = shade(v)
                val fill = when {
                    future -> empty.copy(alpha = 0.35f)
                    s == 0f -> empty
                    selected != null && selected != i -> primary.copy(alpha = s * 0.45f)
                    else -> primary.copy(alpha = s)
                }
                drawRoundRect(fill.copy(alpha = fill.alpha * p), topLeft, cellSize, radius)
                if (i == todayIndex || i == selected) {
                    drawRoundRect(onSurface, topLeft, cellSize, radius, style = Stroke(2.dp.toPx()))
                }
                val textColor = when {
                    future -> muted.copy(alpha = 0.5f)
                    s > 0.6f && (selected == null || selected == i) -> onPrimary
                    else -> onSurface
                }
                val m = measurer.measure("${i + 1}", dayStyle.copy(color = textColor))
                drawText(m, topLeft = Offset(topLeft.x + (cellSize.width - m.size.width) / 2, topLeft.y + (cellSize.height - m.size.height) / 2))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Less", style = dayStyle, color = muted)
            listOf(0f, 0.4f, 0.7f, 1f).forEach { a ->
                Box(Modifier.size(10.dp).background(if (a == 0f) empty else primary.copy(alpha = a), RoundedCornerShape(3.dp)))
            }
            Text("More", style = dayStyle, color = muted)
        }
    }
}

@Composable
private fun BreakdownRow(
    category: String,
    title: String,
    subtitle: String,
    amount: Long,
    share: Float,
    fill: () -> Float,
    onClick: () -> Unit,
    budget: Long = 0,
    merchant: String? = null,
) {
    // With a budget, the bar measures spend against the budget instead of share of total.
    val level = DailyLimit.level(amount, budget)
    val barShare = if (budget > 0) amount.toFloat() / budget else share
    val barColor = when {
        budget <= 0 || level == DailyLimit.Level.OK -> categoryColor(category)
        level == DailyLimit.Level.NEAR -> WarnAmber
        else -> MaterialTheme.colorScheme.error
    }
    val detail = when {
        budget <= 0 -> "$subtitle · ${(share * 100).toInt()}%"
        amount > budget -> "${formatRupeesShort(amount - budget)} over ${formatRupeesShort(budget)} budget"
        else -> "${formatRupeesShort(budget - amount)} left of ${formatRupeesShort(budget)}"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (merchant != null) MerchantAvatar(merchant, category, 40.dp) else CategoryAvatar(category, 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(formatRupeesShort(amount), fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(50)),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(barShare.coerceIn(0.02f, 1f))
                        .graphicsLayer {
                            scaleX = fill()
                            transformOrigin = TransformOrigin(0f, 0.5f)
                        }
                        .height(5.dp)
                        .background(barColor, RoundedCornerShape(50)),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = if (budget > 0 && level != DailyLimit.Level.OK) barColor else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RecurringRow(r: RecurringPayment, onClick: () -> Unit) {
    val days = r.daysUntilDue(LocalDate.now())
    val (due, dueColor) = when {
        days < 0 -> "${-days} ${if (days == -1) "day" else "days"} late" to MaterialTheme.colorScheme.error
        days == 0 -> "Due today" to WarnAmber
        days == 1 -> "Tomorrow" to WarnAmber
        days <= 7 -> "In $days days" to WarnAmber
        else -> r.nextDue.format(DateTimeFormatter.ofPattern("d MMM")) to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MerchantAvatar(r.merchant, r.category, 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(payeeName(r.merchant) ?: r.merchant, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val cadenceLabel = when (r.cadence) {
                Cadence.WEEKLY -> "Every ${r.nextDue.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)}"
                Cadence.MONTHLY -> "Usually around the ${r.nextDue.dayOfMonth}${ordinal(r.nextDue.dayOfMonth)}"
                Cadence.YEARLY -> "Once a year · ${r.nextDue.format(DateTimeFormatter.ofPattern("d MMM"))}"
            }
            Text(
                cadenceLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text("~${formatRupeesShort(r.typicalPaise)}", fontWeight = FontWeight.SemiBold)
            Text(due, style = MaterialTheme.typography.labelMedium, color = dueColor, fontWeight = FontWeight.Medium)
        }
    }
}

/** Paired bars per month: income (green) beside spending (coral). */
@Composable
private fun SavingsChart(flows: List<MonthFlow>, growth: () -> Float) {
    val income = CreditGreen
    val spend = SpendCoral // warm against the green "money in" so the pair reads at a glance
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val max = flows.maxOf { maxOf(it.incomePaise, it.spentPaise) }.coerceAtLeast(1L)
    val spoken = "Money in and spending by month. " + flows.joinToString(". ") { f ->
        "${f.month.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)}: ${formatRupeesShort(f.incomePaise)} in, ${formatRupeesShort(f.spentPaise)} spent"
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        Canvas(Modifier.fillMaxWidth().height(140.dp).semantics { contentDescription = spoken }) {
            val labelH = 20.dp.toPx()
            val chartH = size.height - labelH
            val slot = size.width / flows.size
            val barW = slot * 0.28f
            val gap = slot * 0.06f
            val g = growth()
            flows.forEachIndexed { i, f ->
                val x0 = i * slot + (slot - barW * 2 - gap) / 2
                listOf(f.incomePaise to income, f.spentPaise to spend).forEachIndexed { j, (v, c) ->
                    val h = (chartH * v / max * g).coerceAtLeast(if (v > 0) 3.dp.toPx() else 0f)
                    drawRoundRect(
                        c, Offset(x0 + j * (barW + gap), chartH - h), Size(barW, h),
                        CornerRadius(minOf(barW / 2, 6.dp.toPx())),
                    )
                }
                val m = measurer.measure(f.month.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH), labelStyle)
                drawText(m, topLeft = Offset(i * slot + slot / 2 - m.size.width / 2, chartH + 4.dp.toPx()))
            }
        }
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Legend(income, "Money in")
            Legend(spend, "Spent")
        }
    }
}

@Composable
private fun Legend(color: androidx.compose.ui.graphics.Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(color, RoundedCornerShape(50)))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal = 16.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun EmptyLine(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SectionCard(
    title: String,
    subtitle: String? = null,
    trailing: String? = null,
    onTrailing: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    subtitle?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                trailing?.let { TextButton(onClick = onTrailing) { Text(it) } }
            }
            content()
        }
    }
}

@Composable
private fun AlertsOffCard(onAllow: () -> Unit) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Your alerts can't reach you", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "You've set a limit or budget, but notifications are turned off for Spend Tracker, so its alerts won't show.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = onAllow) { Text("Turn on notifications") }
        }
    }
}

@Composable
private fun SetupCard(smsGranted: Boolean, smsBlocked: Boolean, notifEnabled: Boolean, onGrantSms: () -> Unit, onEnableNotif: () -> Unit) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Turn on auto-tracking", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "Payments are read from bank SMS alerts and from GPay / PhonePe / Paytm notifications. Everything stays on this phone.",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (!smsGranted) {
                Button(onClick = onGrantSms) { Text(if (smsBlocked) "Allow SMS in Settings" else "Allow SMS access") }
                if (smsBlocked) {
                    Text(
                        "Android has stopped asking. In Settings, open Permissions, then SMS, and choose Allow.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (!notifEnabled) OutlinedButton(onClick = onEnableNotif) { Text("Allow notification access") }
            // Android 13+ greys these out for apps installed from a file until the user allows it.
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                val context = androidx.compose.ui.platform.LocalContext.current
                Text(
                    "Option greyed out? Open App info, tap ⋮ (top right), choose \"Allow restricted settings\", then come back and try again.",
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = {
                    context.startActivity(
                        android.content.Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.fromParts("package", context.packageName, null),
                        ),
                    )
                }) { Text("Open App info") }
            }
        }
    }
}

@Composable
private fun UpcomingCard(
    coming: List<UpcomingPayment>,
    repeating: List<RecurringPayment>,
    monthlyRepeating: Long,
    showBalances: Boolean,
    onTapNotice: (UpcomingPayment) -> Unit,
    onOpenRepeating: (RecurringPayment) -> Unit,
) {
    SectionCard(
        "Coming up",
        subtitle = if (monthlyRepeating > 0) "${formatRupeesShort(monthlyRepeating)} a month in repeating payments" else "Announced by your bank",
    ) {
        coming.forEach { c ->
            val n = c.notice
            Column(Modifier.fillMaxWidth().clickable { onTapNotice(c) }.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MerchantAvatar(n.payee, Categorizer.OTHER, 40.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(payeeName(n.payee) ?: "Automatic debit", fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull("Bank notice", c.bank).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(formatRupees(n.amountPaise), fontWeight = FontWeight.SemiBold)
                        Text(dueLabel(n.dueAt), style = MaterialTheme.typography.labelMedium, color = WarnAmber, fontWeight = FontWeight.Medium)
                    }
                }
                val short = c.shortfallPaise
                if (showBalances && short != null && c.balance != null) {
                    Text(
                        "Short by ${formatRupeesShort(short)}: ${c.balance.bank}${c.balance.last4?.let { " ••$it" } ?: ""} has " +
                            "${if (c.balance.exact) "" else "≈ "}${formatRupeesShort(c.balance.balancePaise)}",
                        Modifier.padding(start = 52.dp, top = 2.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
        repeating.take(5).forEach { r -> RecurringRow(r) { onOpenRepeating(r) } }
    }
}

@Composable
private fun SplitNudge(s: com.shubham.spendtracker.data.SplitSuggestions.Suggestion, onAccept: () -> Unit, onDismiss: () -> Unit) {
    val names = s.payers.map { payeeName(it.credit.merchant) ?: "Someone" }
    val who = when (names.size) {
        1 -> names[0]
        2 -> "${names[0]} and ${names[1]}"
        else -> "${names.dropLast(1).joinToString(", ")} and ${names.last()}"
    }
    val share = s.payers.first().credit.amountPaise
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🤝", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Did you split ${payeeName(s.payment.merchant) ?: "this payment"}?", fontWeight = FontWeight.SemiBold)
                    Text(
                        "$who sent about ${formatRupeesShort(share)} each, a ${s.ways}-way share of ${formatRupees(s.payment.amountPaise)}. " +
                            "Record it as a split, already paid back.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Not a split") }
                TextButton(onClick = onAccept, modifier = Modifier.heightIn(min = 48.dp)) { Text("Record split") }
            }
        }
    }
}

@Composable
private fun BackupNudge(kind: com.shubham.spendtracker.data.BackupReminder.Kind, onFix: () -> Unit, onPutOff: () -> Unit) {
    val (title, body, action) = when (kind) {
        com.shubham.spendtracker.data.BackupReminder.Kind.NOT_SET_UP ->
            Triple("Back up your payments", "Your history lives only on this phone. A weekly copy into a synced folder protects it.", "Set up")
        com.shubham.spendtracker.data.BackupReminder.Kind.FAILED ->
            Triple("Your last backup failed", "Choose the backup folder again so your history stays safe.", "Fix")
        com.shubham.spendtracker.data.BackupReminder.Kind.STALE ->
            Triple("Your backup is out of date", "It should run every week. Back up now to bring it up to date.", "Back up now")
    }
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("💾", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.SemiBold)
                    Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onPutOff, modifier = Modifier.heightIn(min = 48.dp)) { Text("Not now") }
                TextButton(onClick = onFix, modifier = Modifier.heightIn(min = 48.dp)) { Text(action) }
            }
        }
    }
}

@Composable
private fun StatementNudge(onImport: () -> Unit, onPutOff: () -> Unit) {
    val lastMonth = java.time.YearMonth.now().minusMonths(1).month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🧾", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Import $lastMonth's bank statement", fontWeight = FontWeight.SemiBold)
                    Text(
                        "UPI payments of ₹500 or less don't get an SMS. The statement fills them in.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onPutOff, modifier = Modifier.heightIn(min = 48.dp)) { Text("Not now") }
                TextButton(onClick = onImport, modifier = Modifier.heightIn(min = 48.dp)) { Text("Import") }
            }
        }
    }
}

@Composable
private fun SortPrompt(count: Int, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("🗂️", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.width(12.dp))
        Text(
            "$count ${if (count == 1) "payment needs" else "payments need"} a category",
            Modifier.weight(1f),
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text("›", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun ReviewCard(w: WrapStats, onOpen: () -> Unit) {
    val monthName = w.month.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("✨", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("$monthName in review", fontWeight = FontWeight.SemiBold)
                Text(
                    "${formatRupeesShort(w.spentPaise)} spent · most on ${w.topCategory}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "Due today", "Due tomorrow", "Due Mon, 8 Dec", or "Was due yesterday, not seen yet". */
private fun dueLabel(dueAt: Long): String {
    val zone = java.time.ZoneId.systemDefault()
    val due = java.time.Instant.ofEpochMilli(dueAt).atZone(zone).toLocalDate()
    val today = java.time.LocalDate.now(zone)
    return when {
        due == today -> "Due today"
        due == today.plusDays(1) -> "Due tomorrow"
        due.isBefore(today) -> "Was due ${if (due == today.minusDays(1)) "yesterday" else formatDay(dueAt)}, not seen yet"
        else -> "Due ${formatDay(dueAt)}"
    }
}

@Composable
private fun BalancesCard(balances: List<AccountBalance>, threshold: Long, onEditAlert: () -> Unit) {
    SectionCard(
        "Balances",
        subtitle = "From your bank SMS",
        trailing = if (threshold > 0) "Alert below ${formatRupeesShort(threshold)}" else "Set alert",
        onTrailing = onEditAlert,
    ) {
        balances.forEach { b ->
            val low = threshold > 0 && b.balancePaise < threshold
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(b.bank + (b.last4?.let { " ••$it" } ?: ""), fontWeight = FontWeight.Medium)
                    Text(
                        (if (b.exact) "Updated " else "Estimated from later payments · ") + formatDay(b.asOf),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    (if (b.exact) "" else "≈ ") + formatRupeesShort(b.balancePaise),
                    fontWeight = FontWeight.SemiBold,
                    color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun LimitDialog(current: Long, onDismiss: () -> Unit, onSave: (Long) -> Unit) =
    AmountDialog("Daily spending limit", current, "Remove limit", onDismiss, onSave)

private fun ordinal(n: Int) = if (n % 100 in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
