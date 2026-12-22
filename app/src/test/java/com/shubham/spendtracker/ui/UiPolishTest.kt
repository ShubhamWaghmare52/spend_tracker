package com.shubham.spendtracker.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.shubham.spendtracker.data.AppSettings
import com.shubham.spendtracker.data.AutoBackup
import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class UiPolishTest {
    @get:Rule
    val rule = createComposeRule()

    private fun emptyActions() = TxnActions(
        setCategory = { _, _ -> },
        delete = {},
        saveNote = { _, _, _ -> },
        split = { _, _, _ -> },
        removeSplits = {},
        setSettled = { _, _ -> },
        addPayment = {},
    )

    private fun sampleTxn(id: Long = 1L, merchant: String = "Swiggy", type: TxnType = TxnType.DEBIT) = Transaction(
        id = id,
        amountPaise = 25000,
        type = type,
        merchant = merchant,
        accountLast4 = "1234",
        source = TxnSource.SMS,
        sourceApp = "AD-HDFCBK-S",
        timestamp = 1_760_000_000_000L,
        upiRef = "123456789012",
        category = "Food",
        rawText = "Paid Rs 250 to Swiggy",
    )

    @Test fun emptyStatesShowHelpfulGuidance() {
        rule.setContent {
            SpendTheme {
                BudgetsScreen(txns = emptyList(), budgets = emptyMap(), onSetBudget = { _, _ -> })
            }
        }
        rule.onNodeWithText("No budgets yet").assertIsDisplayed()
        rule.onNodeWithText("Pick a category you'd like to keep an eye on.").assertIsDisplayed()
    }

    @Test fun wrappedEmptyStateShowsTitleAndSubtitle() {
        rule.setContent {
            SpendTheme {
                WrappedScreen(txns = emptyList())
            }
        }
        rule.onNodeWithText("No recap for this month").assertIsDisplayed()
        rule.onNodeWithText("Track a few payments here and your monthly summary will appear.").assertIsDisplayed()
    }

    @Test fun transactionsEmptyFilterShowsFilterSpecificMessage() {
        rule.setContent {
            SpendTheme {
                TransactionsScreen(
                    txns = listOf(sampleTxn(type = TxnType.DEBIT)),
                    splits = emptyList(),
                    actions = emptyActions(),
                )
            }
        }
        rule.onNodeWithText("Received").performClick()
        rule.onNodeWithText("No payments match the active filters.").assertIsDisplayed()
    }

    @Test fun accessibilityLabelsAndHeadingsArePresent() {
        rule.setContent {
            SpendTheme {
                HeroCard(
                    label = "Spent this week",
                    spent = 50000,
                    previous = 40000,
                    previousNoun = "last week",
                    payments = 2,
                    received = 0,
                    limitPeriod = Period.WEEK,
                    ringLimit = 70000,
                    ringPace = 0.5f,
                    fill = { 1f },
                    onEditLimit = {},
                    amountsHidden = false,
                    onToggleHidden = {},
                )
            }
        }
        rule.onNodeWithContentDescription("Hide amounts").assertIsDisplayed()
        rule.onNodeWithContentDescription("₹500 spent of a ₹700 limit, ₹200 left").assertIsDisplayed()
    }

    @Test fun settingsHasSectionHeadingsAndInfoLabels() {
        rule.setContent {
            SpendTheme {
                SettingsScreen(
                    settings = AppSettings.Values(),
                    versionName = "1.17.1",
                    onToggleLock = {},
                    onToggleHideAmounts = {},
                    onToggleShowBalances = {},
                    onToggleUnusualAlerts = {},
                    onThemeChange = {},
                    onPaletteChange = {},
                    onReportProblem = {},
                    backup = AutoBackup.State(),
                    onChooseBackupFolder = {},
                    onBackUpNow = {},
                    onTurnOffBackup = {},
                    lastStatementImport = 0L,
                    onImportStatement = {},
                    onImportGooglePay = {},
                )
            }
        }
        rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Heading, Unit)).onFirst().assertExists()
        rule.onNodeWithContentDescription("About App lock").assertExists()
    }

    @Test fun transactionsUsesSinglePaneOnPhoneAndTwoPaneOnFoldableOrTablet() {
        val txns = listOf(sampleTxn())
        rule.setContent {
            SpendTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TransactionsScreen(txns = txns, splits = emptyList(), actions = emptyActions())
                }
            }
        }
        rule.onNodeWithText("Pick a payment to see its details").assertDoesNotExist()
    }

    @Config(qualifiers = "w900dp-h900dp")
    @Test fun transactionsShowsTwoPanesOnWideScreenAndOpensSelectionInline() {
        val txns = listOf(sampleTxn())
        rule.setContent {
            SpendTheme {
                TransactionsScreen(txns = txns, splits = emptyList(), actions = emptyActions())
            }
        }
        rule.onNodeWithText("Pick a payment to see its details").assertIsDisplayed()
        rule.onNodeWithText("Swiggy").performClick()
        rule.onNodeWithText("Show original message").performScrollTo().assertIsDisplayed()
    }

    @Test fun eyeToggleStaysClickableAndLabelled() {
        var clicks = 0
        rule.setContent { SpendTheme { EyeToggle(hidden = false, onClick = { clicks++ }) } }
        rule.onNodeWithContentDescription("Hide amounts").assertHasClickAction().performClick()
        assertEquals(1, clicks)
    }

    @Test fun settingsInfoButtonOpensItsDialogInsteadOfTogglingTheRow() {
        var lock = false
        rule.setContent {
            SpendTheme {
                SettingsScreen(
                    settings = AppSettings.Values(),
                    versionName = "1.17.1",
                    onToggleLock = { lock = !lock },
                    onToggleHideAmounts = {},
                    onToggleShowBalances = {},
                    onToggleUnusualAlerts = {},
                    onThemeChange = {},
                    onPaletteChange = {},
                    onReportProblem = {},
                    backup = AutoBackup.State(),
                    onChooseBackupFolder = {},
                    onBackUpNow = {},
                    onTurnOffBackup = {},
                    lastStatementImport = 0L,
                    onImportStatement = {},
                    onImportGooglePay = {},
                )
            }
        }
        rule.onNodeWithContentDescription("About App lock").performScrollTo().performClick()
        org.junit.Assert.assertFalse("info click toggled the row", lock)
        rule.onNodeWithText("OK").assertExists()
    }

    @Test fun largestFirstOnlyDrawsTheRowsOnScreen() {
        val day = 24 * 60 * 60 * 1000L
        val txns = (1L..400L).map { sampleTxn(it, "Shop $it").copy(amountPaise = 1_000_000 - it, timestamp = 1_760_000_000_000L + it * day) }
        rule.setContent {
            SpendTheme {
                Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                    TransactionsScreen(txns = txns, splits = emptyList(), actions = emptyActions())
                }
            }
        }
        rule.onNodeWithText("Filters").performClick()
        rule.onNodeWithText("Largest first").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        rule.onNodeWithText("Largest").assertExists() // the filter chip shows the sort is on
        rule.onNodeWithText("Shop 1").assertExists()
        rule.onNodeWithText("Shop 400").assertDoesNotExist()
    }
}
