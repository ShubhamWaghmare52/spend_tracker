package com.shubham.spendtracker.ui

import androidx.compose.runtime.saveable.listSaver
import com.shubham.spendtracker.parser.sourceLabel
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shubham.spendtracker.data.ManualPayment
import com.shubham.spendtracker.insights.AccountBalance
import com.shubham.spendtracker.insights.BalanceGap
import com.shubham.spendtracker.parser.TxnType
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs

/** Keeps a typed amount to digits and at most one decimal point with two places ("240", "33.33"). */
internal fun cleanAmount(input: String): String {
    val kept = StringBuilder()
    for (c in input) {
        if (c.isDigit()) {
            val dot = kept.indexOf(".")
            if (dot >= 0 && kept.length - dot > 2) continue
            kept.append(c)
        } else if (c == '.' && '.' !in kept) {
            kept.append(if (kept.isEmpty()) "0." else ".")
        }
    }
    return kept.take(10).toString()
}

/** Whether the date picker's day ([utcMidnight], a UTC midnight) is today or earlier where the user is. */
internal fun isPastOrToday(utcMidnight: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Boolean =
    Instant.ofEpochMilli(utcMidnight).atZone(ZoneOffset.UTC).toLocalDate() <= Instant.ofEpochMilli(now).atZone(zone).toLocalDate()

/** What the form starts with when filling in a [gap]: the missing amount, just before the bank's SMS. */
internal fun paymentFor(gap: BalanceGap): ManualPayment {
    val at = if (gap.to - gap.from > 2 * 60_000) gap.to - 60_000 else (gap.from + gap.to) / 2
    return ManualPayment(
        type = if (gap.amountPaise < 0) TxnType.DEBIT else TxnType.CREDIT,
        amountPaise = abs(gap.amountPaise),
        name = null,
        timestamp = at,
        bank = gap.bank,
        last4 = gap.last4,
    )
}

/** Keeps the payment being filled in when the screen is turned. */
internal val ManualPaymentSaver = listSaver<ManualPayment?, Any?>(
    save = { p -> p?.let { listOf(it.type.name, it.amountPaise, it.name, it.timestamp, it.bank, it.last4) }.orEmpty() },
    restore = { v ->
        if (v.isEmpty()) null
        else ManualPayment(TxnType.valueOf(v[0] as String), v[1] as Long, v[2] as String?, v[3] as Long, v[4] as String?, v[5] as String?)
    },
)

private fun accountLabel(bank: String, last4: String?) = bank + (last4?.let { " ••$it" } ?: "")

/** Form for a payment no SMS or notification announced. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AddPaymentDialog(
    initial: ManualPayment,
    accounts: List<AccountBalance>,
    onDismiss: () -> Unit,
    onSave: (ManualPayment) -> Unit,
) {
    var type by rememberSaveable { mutableStateOf(initial.type) }
    var amount by rememberSaveable {
        mutableStateOf(
            if (initial.amountPaise > 0) initial.amountPaise.toBigDecimal().movePointLeft(2).stripTrailingZeros().toPlainString() else "",
        )
    }
    var name by rememberSaveable { mutableStateOf(initial.name.orEmpty()) }
    var timestamp by rememberSaveable { mutableStateOf(initial.timestamp) }
    var account by rememberSaveable { mutableStateOf(initial.bank?.let { it to initial.last4 }) }
    var pickingDate by rememberSaveable { mutableStateOf(false) }
    val paise = amount.toBigDecimalOrNull()?.movePointRight(2)?.toLong()?.takeIf { it > 0 }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add payment") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(TxnType.DEBIT to "Paid", TxnType.CREDIT to "Received").forEachIndexed { i, (t, label) ->
                        SegmentedButton(
                            selected = type == t,
                            onClick = { type = t },
                            shape = SegmentedButtonDefaults.itemShape(i, 2),
                            icon = {},
                        ) { Text(label) }
                    }
                }
                OutlinedTextField(
                    value = amount,
                    onValueChange = { amount = cleanAmount(it) },
                    label = { Text("Amount") },
                    prefix = { Text("₹") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(40) },
                    label = { Text(if (type == TxnType.DEBIT) "Paid to" else "Received from") },
                    singleLine = true,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Date", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { pickingDate = true }) { Text(formatDay(timestamp)) }
                }
                if (accounts.isNotEmpty()) {
                    Text("Account", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(account == null, { account = null }, label = { Text("Not sure") })
                        accounts.forEach { a ->
                            val key = a.bank to a.last4
                            FilterChip(account == key, { account = key }, label = { Text(accountLabel(a.bank, a.last4)) })
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { paise?.let { onSave(ManualPayment(type, it, name, timestamp, account?.first, account?.second)) } },
                enabled = paise != null,
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )

    if (pickingDate) {
        val zone = ZoneId.systemDefault()
        val current = Instant.ofEpochMilli(timestamp).atZone(zone)
        // The picker works in UTC midnights; the payment keeps its time of day on the new date.
        val state = rememberDatePickerState(
            initialSelectedDateMillis = current.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = isPastOrToday(utcTimeMillis)
            },
        )
        DatePickerDialog(
            onDismissRequest = { pickingDate = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { utc ->
                        val day = Instant.ofEpochMilli(utc).atZone(ZoneOffset.UTC).toLocalDate()
                        timestamp = minOf(day.atTime(current.toLocalTime()).atZone(zone).toInstant().toEpochMilli(), System.currentTimeMillis())
                    }
                    pickingDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickingDate = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}

/** A balance that doesn't add up, offered as a payment to fill in. */
/**
 * Balances the bank reported that the recorded payments don't explain, as one compact card: the amount
 * first, then the account and a short window, with Add and Ignore on each.
 */
@Composable
fun BalanceCheckCard(gaps: List<BalanceGap>, onAdd: (BalanceGap) -> Unit, onDismiss: (BalanceGap) -> Unit) {
    // One line until opened: the gaps matter, but not more than the rest of the Overview.
    var open by rememberSaveable { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(bottom = if (open) 8.dp else 0.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { open = !open }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("⚖️", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "${gaps.size} balance ${if (gaps.size == 1) "gap" else "gaps"} to check",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "Your balance moved with no SMS or notification for it",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (open) "Hide gaps" else "Show gaps",
                )
            }
            if (open) gaps.forEachIndexed { i, gap ->
                if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                GapRow(gap, onAdd = { onAdd(gap) }, onDismiss = { onDismiss(gap) })
            }
        }
    }
}

@Composable
private fun GapRow(gap: BalanceGap, onAdd: () -> Unit, onDismiss: () -> Unit) {
    val out = gap.amountPaise < 0
    val amount = formatRupees(abs(gap.amountPaise))
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 8.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Text(
            if (out) "$amount went out with no record" else "$amount came in with no record",
            fontWeight = FontWeight.Medium,
            color = if (out) MaterialTheme.colorScheme.error else CreditGreen,
        )
        Text(
            "${accountLabel(gap.bank, gap.last4)} · ${gapWindow(gap.from, gap.to)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (gap.counted.isNotEmpty()) {
            val c = gap.counted
            Text(
                "Counts " + if (c.size == 1) {
                    "the ${formatRupees(c[0].amountPaise)} ${if (c[0].type == TxnType.CREDIT) "received" else "paid"} on ${sourceLabel(c[0].sourceApp)}, ${formatDay(c[0].timestamp)}"
                } else {
                    "${c.size} payments from UPI apps in this time"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Ignore") }
            TextButton(onClick = onAdd, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (out) "Add payment" else "Add money in") }
        }
    }
}

/** "Sat, 28 Nov · 10:59–11:06 am" within a day, else "Fri, 20 Nov – Tue, 24 Nov". */
internal fun gapWindow(from: Long, to: Long): String {
    val zone = ZoneId.systemDefault()
    val a = Instant.ofEpochMilli(from).atZone(zone)
    val b = Instant.ofEpochMilli(to).atZone(zone)
    if (a.toLocalDate() != b.toLocalDate()) return "${formatDay(from)} – ${formatDay(to)}"
    val sameHalf = (a.hour < 12) == (b.hour < 12)
    val start = if (sameHalf) formatTime(from).substringBeforeLast(' ') else formatTime(from)
    return "${formatDay(from)} · $start–${formatTime(to)}"
}
