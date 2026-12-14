package com.shubham.spendtracker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shubham.spendtracker.data.AppSettings
import com.shubham.spendtracker.data.AutoBackup

@Composable
fun SettingsScreen(
    settings: AppSettings.Values,
    versionName: String,
    onToggleLock: (Boolean) -> Unit,
    onToggleHideAmounts: (Boolean) -> Unit,
    onToggleShowBalances: (Boolean) -> Unit,
    onToggleUnusualAlerts: (Boolean) -> Unit,
    onThemeChange: (AppSettings.ThemeMode) -> Unit,
    onPaletteChange: (AppSettings.Palette) -> Unit,
    onReportProblem: () -> Unit,
    backup: AutoBackup.State,
    onChooseBackupFolder: () -> Unit,
    onBackUpNow: () -> Unit,
    onTurnOffBackup: () -> Unit,
    lastStatementImport: Long,
    onImportStatement: () -> Unit,
    onImportGooglePay: () -> Unit,
    onShowHiddenRepeating: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        SettingsGroup("Appearance") {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("🎨", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.width(16.dp))
                    Text("Theme", fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(12.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    val modes = AppSettings.ThemeMode.entries
                    modes.forEachIndexed { i, mode ->
                        SegmentedButton(
                            selected = settings.theme == mode,
                            onClick = { onThemeChange(mode) },
                            shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                            icon = {},
                        ) { Text(mode.name.lowercase().replaceFirstChar(Char::uppercase)) }
                    }
                }
            }
            Divider()
            // Colour scheme: a swatch of each hero gradient; changes apply at once.
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("🖌️", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.width(16.dp))
                    Text("Colours", fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AppSettings.Palette.entries.forEach { p ->
                        val (a, b) = paletteSwatch(p)
                        val chosen = settings.palette == p
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { onPaletteChange(p) }
                                .semantics(mergeDescendants = true) { selected = chosen }
                                .padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .background(Brush.linearGradient(listOf(a, b)), CircleShape)
                                    .then(
                                        if (chosen) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape)
                                        else Modifier,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (chosen) Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White)
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                p.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (chosen) FontWeight.SemiBold else null,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        SettingsGroup("Privacy") {
            ToggleRow(
                "🔒", "App lock", "Fingerprint or screen lock to open",
                settings.appLock, onToggleLock,
                info = "Asks for your fingerprint, face or screen lock when you open the app, and again after a minute in the background.",
            )
            Divider()
            ToggleRow(
                "🙈", "Hide amounts", "Show amounts as ₹••••",
                settings.hideAmounts, onToggleHideAmounts,
                info = "Hides amounts in the app and the widget. Tap the eye on the Overview to switch quickly.",
            )
            Divider()
            ToggleRow(
                "🏦", "Show bank balances", "On the Overview",
                settings.showBalances, onToggleShowBalances,
                info = "Shows each bank account's balance from its SMS. Low-balance alerts still work when this is off.",
            )
        }
        Spacer(Modifier.height(16.dp))
        SettingsGroup("Alerts") {
            ToggleRow(
                "🚨", "Unusual payment alerts", "Payments that look out of character",
                settings.unusualAlerts, onToggleUnusualAlerts,
                info = "Notifies you about a payment much bigger than usual, a large first payment to someone new, or one late at night.",
            )
        }
        Spacer(Modifier.height(16.dp))
        SettingsGroup("Bank statements") {
            ActionRow(
                "🧾", "Import a bank statement",
                if (lastStatementImport > 0) "Last imported: ${relativeDay(lastStatementImport)}" else "PDF, Excel or CSV from any bank's net banking",
                onImportStatement,
                info = "Banks don't send an SMS for UPI payments of ₹500 or less. Import your statement now and then " +
                    "(net banking or your bank's app → Statement → download as PDF, Excel, XLS or CSV) and the payments missing here are added. " +
                    "Ones already here are skipped. Only the payments are read: not your address, customer ID or full account number.",
            )
            Divider()
            ActionRow(
                "🏷️", "Name payees from Google Pay history",
                "Google Takeout file (.zip, HTML or JSON)",
                onImportGooglePay,
                info = "Statements and SMS often show a shop only by its UPI ID. On takeout.google.com choose only Google Pay, " +
                    "export, and pick the downloaded .zip here: payments here are matched to Google Pay's and given the names it shows. " +
                    "No payments are added, and names you set yourself are kept.",
            )
            Divider()
            ActionRow(
                "🔁", "Show hidden repeating payments",
                "Bring back ones you marked \"Not recurring\"",
                onShowHiddenRepeating,
            )
        }
        Spacer(Modifier.height(16.dp))
        SettingsGroup("Backup") {
            if (!backup.on) {
                ActionRow(
                    "💾", "Automatic backup", "Off · tap to choose a folder",
                    onChooseBackupFolder,
                    info = "Saves your payments and splits as a plain (unencrypted) CSV every week into a folder you choose, such as one Google Drive syncs. The last ${AutoBackup.KEEP} are kept.",
                )
            } else {
                val last = when {
                    backup.lastAt == 0L -> "Not backed up yet"
                    backup.lastOk -> "Last backup: ${relativeDay(backup.lastAt)}, ${formatTime(backup.lastAt)}"
                    else -> "Last backup failed: ${relativeDay(backup.lastAt)}. Choose the folder again"
                }
                ActionRow("💾", "Back up now", last, onBackUpNow, warn = !backup.lastOk)
                Divider()
                ActionRow("📁", "Change folder", "Weekly into ${backup.folderName ?: "your folder"}", onChooseBackupFolder)
                Divider()
                ActionRow("⏹️", "Turn off automatic backup", "Saved backups stay in the folder", onTurnOffBackup)
            }
        }
        Spacer(Modifier.height(16.dp))
        SettingsGroup("Help") {
            ActionRow(
                "🐞", "Report a problem", "Opens your email app",
                onReportProblem,
                info = "The email has the app version and a log of recent captures. No message text or phone numbers are included and merchant names are hidden. You review it before sending.",
            )
        }
        Spacer(Modifier.height(24.dp))
        Text(
            "Spend Tracker $versionName · all data stays on this phone",
            Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    Text(
        title,
        Modifier.padding(start = 8.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
    )
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(vertical = 4.dp)) { content() }
    }
}

@Composable
private fun Divider() =
    HorizontalDivider(Modifier.padding(start = 56.dp, end = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

@Composable
private fun ActionRow(emoji: String, title: String, subtitle: String, onClick: () -> Unit, info: String? = null, warn: Boolean = false) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = if (info != null) 4.dp else 16.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(emoji, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        info?.let { InfoButton(title, it) }
    }
}

@Composable
private fun ToggleRow(emoji: String, title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit, info: String? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(emoji, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        info?.let { InfoButton(title, it) }
        Spacer(Modifier.width(4.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** ⓘ that explains a setting in full, so the row itself stays one line. */
@Composable
private fun InfoButton(title: String, text: String) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }) {
        Icon(Icons.Outlined.Info, contentDescription = "About $title", tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (open && !LocalAppLocked.current) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = { open = false }) { Text("OK") } },
        )
    }
}
