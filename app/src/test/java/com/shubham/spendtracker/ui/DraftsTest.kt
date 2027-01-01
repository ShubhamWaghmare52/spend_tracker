package com.shubham.spendtracker.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.shubham.spendtracker.data.ManualPayment
import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** What the user typed must outlive the app lock coming on and the screen being turned. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DraftsTest {
    @get:Rule val rule = createComposeRule()
    private var locked by mutableStateOf(false)
    private val actions = TxnActions({ _, _ -> }, {}, { _, _, _ -> }, { _, _, _ -> }, {}, { _, _ -> }, {})
    private val now = System.currentTimeMillis()
    private val txn = Transaction(
        1, 25_000, TxnType.DEBIT, "Swiggy", "1234", TxnSource.SMS, "AD-HDFCBK-S", now, null, "Food", "Paid Rs 250 to Swiggy, Avl bal Rs.9,000",
    )

    private fun relock() {
        locked = true
        rule.waitForIdle()
        locked = false
        rule.waitForIdle()
    }

    @Test fun aNoteBeingTypedSurvivesALockAndATurn() {
        val turn = StateRestorationTester(rule)
        turn.setContent { CompositionLocalProvider(LocalAppLocked provides locked) { SpendTheme { TransactionsScreen(listOf(txn), emptyList(), actions) } } }
        rule.onNodeWithText("Swiggy").performClick()
        rule.onNodeWithText("Note").performScrollTo().performTextInput("office lunch")
        relock()
        rule.onNodeWithText("office lunch").assertExists()
        turn.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("office lunch").assertExists()
    }

    @Test fun aPaymentBeingAddedSurvivesALockAndATurn() {
        val turn = StateRestorationTester(rule)
        turn.setContent {
            CompositionLocalProvider(LocalAppLocked provides locked) {
                SpendTheme { WhenUnlocked { AddPaymentDialog(ManualPayment(TxnType.DEBIT, 0, null, now), emptyList(), {}, {}) } }
            }
        }
        rule.onNodeWithText("Paid to").performTextInput("Corner shop")
        relock()
        rule.onNodeWithText("Corner shop").assertExists()
        turn.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("Corner shop").assertExists()
    }

    @Test fun hiddenAmountsStayHiddenInTheOriginalMessage() {
        AmountMask.hidden = true
        rule.setContent { SpendTheme { TxnDetailContent(txn, emptyList(), actions, {}) } }
        rule.onNodeWithText("Show original message").performScrollTo().performClick()
        rule.onNodeWithText("Paid ₹•••• to Swiggy, Avl bal ₹••••").assertExists()
        assertEquals("A/c X1234 debited by ₹•••• on 05Oct26", shownMessage("A/c X1234 debited by 120.0 on 05Oct26"))
    }

    @Test fun theDayHeadingFollowsTheDay() {
        var today by mutableStateOf(LocalDate.now())
        rule.setContent { SpendTheme { TransactionsScreen(listOf(txn), emptyList(), actions, today = today) } }
        rule.onNodeWithText("Today").assertIsDisplayed()
        today = today.plusDays(1)
        rule.onNodeWithText("Yesterday").assertIsDisplayed()
    }

    @After fun showAmounts() { AmountMask.hidden = false }
}
