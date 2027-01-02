package com.shubham.spendtracker.data

import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitSuggestionsTest {
    private val day = 24 * 60 * 60 * 1000L
    private val now = 1_800_000_000_000L
    private var id = 1L

    private fun txn(type: TxnType, paise: Long, merchant: String?, ts: Long, category: String) = Transaction(
        id = id++, amountPaise = paise, type = type, merchant = merchant, accountLast4 = null, source = TxnSource.SMS,
        sourceApp = "AD-BOBSMS-S", timestamp = ts, upiRef = null, category = category, rawText = "x",
    )

    private fun bill(paise: Long = 147_576, ts: Long = now - 5 * day, merchant: String = "district.movies@hdfcbank", category: String = "Entertainment") =
        txn(TxnType.DEBIT, paise, merchant, ts, category)

    private fun credit(paise: Long, from: String, ts: Long) = txn(TxnType.CREDIT, paise, from, ts, Categorizer.INCOME)

    @Test fun twoFriendsPayingAThirdEachIsAThreeWaySplit() {
        val b = bill()
        val s = SplitSuggestions.find(
            listOf(b, credit(49_167, "vajreshbhiku@okaxis", b.timestamp + day), credit(49_167, "Pranav Amar Bhosale", b.timestamp + 3 * day)),
            emptyList(), now,
        ).single()
        assertEquals(b.id, s.payment.id)
        assertEquals(3, s.ways)
        assertEquals(2, s.payers.size)
    }

    @Test fun oneOddCreditForABigGroupIsNotEnough() {
        // ₹300 is an eighth of ₹2,399: a coincidence, not a split.
        val sub = bill(239_900, merchant = "ANTHROPIC* CLAUDE SUB", category = "Subscriptions")
        assertTrue(SplitSuggestions.find(listOf(sub, credit(30_000, "WAGHMARE VIJAY PATLOBA", sub.timestamp + day)), emptyList(), now).isEmpty())
    }

    @Test fun oneFriendIsEnoughForATwoWaySplit() {
        val b = bill(60_000, merchant = "Cafe Leopold")
        val s = SplitSuggestions.find(listOf(b, credit(30_000, "Rahul Sharma", b.timestamp + 1000)), emptyList(), now).single()
        assertEquals(2, s.ways)
    }

    @Test fun alreadySplitDismissedOldOrPersonalPaymentsAreLeftAlone() {
        val b = bill()
        val credits = listOf(credit(49_167, "a@okaxis", b.timestamp + day), credit(49_167, "Pranav Bhosale", b.timestamp + day))
        assertTrue(SplitSuggestions.find(listOf(b) + credits, listOf(Split(txnId = b.id, person = "A", sharePaise = 1)), now).isEmpty())
        assertTrue(SplitSuggestions.find(listOf(b) + credits, emptyList(), now, dismissed = setOf(b.id.toString())).isEmpty())
        val stored = b.copy(id = 999, timestamp = b.timestamp + 5_000) // the same payment after an inbox re-scan
        assertTrue(SplitSuggestions.find(listOf(stored) + credits, emptyList(), now, dismissed = setOf(SplitSuggestions.dismissKey(b))).isEmpty())
        val old = bill(ts = now - 40 * day)
        assertTrue(SplitSuggestions.find(listOf(old, credit(49_167, "a@okaxis", old.timestamp + day), credit(49_167, "Pranav Bhosale", old.timestamp + day)), emptyList(), now).isEmpty())
        val toAPerson = bill(merchant = "Rahul Sharma", category = "Transfers")
        assertNull(SplitSuggestions.find(listOf(toAPerson, credit(49_167, "a@okaxis", toAPerson.timestamp + day), credit(49_167, "Pranav Bhosale", toAPerson.timestamp + day)), emptyList(), now).firstOrNull())
    }

    @Test fun ownTransfersAndRepaymentsOutsideTheWindowDontCount() {
        val b = bill()
        val selfCredit = txn(TxnType.CREDIT, 49_167, "me@okaxis", b.timestamp + day, Categorizer.SELF)
        val late = credit(49_167, "Pranav Bhosale", b.timestamp + 9 * day)
        assertTrue(SplitSuggestions.find(listOf(b, selfCredit, late), emptyList(), now).isEmpty())
    }

    @Test fun oneCreditSettlesOnlyOnePayment() {
        val a = bill(147_576, ts = now - 6 * day)
        val b = bill(147_576, ts = now - 5 * day, merchant = "district.movies@icici")
        val c1 = credit(49_167, "a@okaxis", a.timestamp + day)
        val c2 = credit(49_167, "Pranav Bhosale", a.timestamp + day)
        val found = SplitSuggestions.find(listOf(a, b, c1, c2), emptyList(), now)
        assertEquals(1, found.size)
        assertEquals(a.id, found.single().payment.id)
    }

    @Test fun creditsThatAlreadyPaidAShareBackArentSuggestedAgain() {
        val a = bill(ts = now - 6 * day)
        val b = bill(ts = now - 5 * day, merchant = "district.movies@icici")
        val c1 = credit(49_167, "a@okaxis", a.timestamp + day)
        val c2 = credit(49_167, "Pranav Bhosale", a.timestamp + day + 1)
        val recorded = listOf(c1, c2).map { Split(txnId = a.id, person = it.merchant!!, sharePaise = it.amountPaise, settledAt = it.timestamp) }
        assertTrue(SplitSuggestions.find(listOf(a, b, c1, c2), recorded, now).isEmpty())
    }

    @Test fun aSplitNeverHasMorePayersThanShares() {
        val now = 1_800_000_000_000L
        val bill = bobTxn(paise = 20_000, merchant = "Cafe Leopold", ts = now - 1000_000, category = "Food", id = 1)
        val credits = listOf("Asha Rao", "Ravi Jain", "Neha Shah").mapIndexed { i, n -> bobTxn(10_000, TxnType.CREDIT, n, now - 900_000 + i, Categorizer.INCOME, id = 10L + i) }
        val found = SplitSuggestions.find(listOf(bill) + credits, emptyList(), now)
        assertTrue(found.all { it.payers.size <= it.ways })
    }

    @Test fun aSettledCreditStaysUsedWhenAReScanShiftsItsTime() {
        val now = 1_800_000_000_000L
        val bill = bobTxn(paise = 20_000, merchant = "Cafe Leopold", ts = now - 1_000_000, category = "Food", id = 1)
        val credit = bobTxn(10_000, TxnType.CREDIT, "Asha Rao", now - 900_000, Categorizer.INCOME, id = 2)
        val used = Split(txnId = 99, person = "Asha Rao", sharePaise = 10_000, settledAt = credit.timestamp - 7_000)
        assertTrue(SplitSuggestions.find(listOf(bill, credit), listOf(used), now).isEmpty())
    }
}
