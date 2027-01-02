package com.shubham.spendtracker.insights

import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.data.UpcomingDebit
import com.shubham.spendtracker.data.bobTxn
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpcomingTest {
    private val day = 24L * 60 * 60 * 1000
    private val due = 100 * day

    private fun notice(amount: Long = 199900, dueAt: Long = due, sender: String = "JX-BOBSMS-S", noticeAt: Long = dueAt - day, last4: String? = null) =
        UpcomingDebit(amountPaise = amount, payee = "StreamFlix", dueAt = dueAt, accountLast4 = last4, sourceApp = sender, noticeAt = noticeAt, rawText = "")

    private fun debit(amount: Long, at: Long, sender: String = "JX-BOBSMS-S") = Transaction(
        amountPaise = amount, type = TxnType.DEBIT, merchant = null, accountLast4 = null, source = TxnSource.SMS,
        sourceApp = sender, timestamp = at, upiRef = null, category = "Other", rawText = "",
    )

    private fun bob(balance: Long) = AccountBalance("Bank of Baroda", "7421", balance, 0, exact = true)

    @Test fun shownUntilTheDebitIsRecorded() {
        val now = due - day / 2
        assertEquals(1, Upcoming.pending(listOf(notice()), emptyList(), emptyList(), now).size)
        assertTrue(Upcoming.pending(listOf(notice()), listOf(debit(199900, due + 3_600_000)), emptyList(), due + 4_000_000).isEmpty())
    }

    @Test fun anotherBanksDebitOrAnEarlierOneDoesNotCount() {
        val now = due
        assertEquals(1, Upcoming.pending(listOf(notice()), listOf(debit(199900, due + 1000, "AX-HDFCBK-S")), emptyList(), now).size)
        // Same amount paid to someone else the day the notice came: not the autopay.
        assertEquals(1, Upcoming.pending(listOf(notice(noticeAt = due - 2 * day)), listOf(debit(199900, due - 2 * day + 1000)), emptyList(), now).size)
        // Same payee paid a day early still clears the notice.
        val namedDebit = debit(199900, due - day - 1000).copy(merchant = "StreamFlix")
        assertTrue(Upcoming.pending(listOf(notice(noticeAt = due - 2 * day)), listOf(namedDebit), emptyList(), now).isEmpty())
    }

    @Test fun droppedTwoDaysAfterItWasDue() {
        assertEquals(1, Upcoming.pending(listOf(notice()), emptyList(), emptyList(), due + day + 1).size)
        assertTrue(Upcoming.pending(listOf(notice()), emptyList(), emptyList(), due + 2 * day).isEmpty())
    }

    @Test fun aRepeatedNoticeShowsOnce() {
        val list = listOf(notice(noticeAt = due - 2 * day), notice(noticeAt = due - day, sender = "JD-BOBSMS-S"))
        assertEquals(1, Upcoming.pending(list, emptyList(), emptyList(), due - day).size)
    }

    @Test fun shortfallCountsEarlierDebitsOnTheSameAccount() {
        val list = listOf(notice(amount = 50000, dueAt = due), notice(amount = 199900, dueAt = due + day))
        val result = Upcoming.pending(list, emptyList(), listOf(bob(100000)), due - day)
        assertNull(result[0].shortfallPaise)
        assertEquals(50000L + 199900 - 100000, result[1].shortfallPaise)
        // A bank with no known balance gives no warning.
        assertNull(Upcoming.pending(listOf(notice(sender = "AX-HDFCBK-S")), emptyList(), listOf(bob(0)), due - day).single().shortfallPaise)
    }

    @Test fun aRepeatingPaymentTheBankAnnouncedIsShownOnce() {
        val zone = java.time.ZoneOffset.UTC
        val dueDate = java.time.Instant.ofEpochMilli(due).atZone(zone).toLocalDate()
        fun repeat(amount: Long, next: java.time.LocalDate) =
            RecurringPayment("StreamFlix", "Subscriptions", amount, 30, next.minusDays(30), next, 3)
        val coming = Upcoming.pending(listOf(notice()), emptyList(), emptyList(), due - day)
        assertTrue(Upcoming.unannounced(listOf(repeat(199900, dueDate.plusDays(2))), coming, zone).isEmpty())
        // A different amount, or a date weeks away, is another payment.
        assertEquals(1, Upcoming.unannounced(listOf(repeat(49900, dueDate)), coming, zone).size)
        assertEquals(1, Upcoming.unannounced(listOf(repeat(199900, dueDate.plusDays(20))), coming, zone).size)
    }

    @Test fun oneNoticeCoversOneRepeatingPayment() {
        val zone = java.time.ZoneOffset.UTC
        val dueDay = java.time.Instant.ofEpochMilli(due).atZone(zone).toLocalDate()
        fun repeat(name: String, days: Long) = RecurringPayment(name, "Bills", 19_900, 30, dueDay.minusMonths(1), dueDay.plusDays(days), 3)
        val coming = Upcoming.pending(listOf(notice(19_900)), emptyList(), emptyList(), due - day / 2)
        val left = Upcoming.unannounced(listOf(repeat("CloudBox", 0), repeat("StreamFlix", 2)), coming, zone)
        assertEquals(listOf("CloudBox"), left.map { it.merchant })
    }

    private val dueDay = LocalDate.of(2026, 12, 10).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private val hour = 3_600_000L

    @Test fun twoNamesForOneDebitAreStillOne() {
        val stored = listOf("ACME", "ACME HOME LOANS", null).mapIndexed { i, p ->
            UpcomingDebit(i + 1L, 50_000, p, dueDay, "1319", "JD-BOBSMS-S", dueDay - i * hour, "x")
        }
        assertEquals(1, Upcoming.pending(stored, emptyList(), emptyList(), dueDay - hour).size)
    }

    @Test fun oneDebitPaysOneNotice() {
        val stored = listOf(0, 1).map { UpcomingDebit(it + 1L, 50_000, null, dueDay + it * 24 * hour, "1319", "JD-BOBSMS-S", dueDay - 24 * hour, "x") }
        val paid = bobTxn(merchant = "ACH", ts = dueDay + 14 * hour)
        val left = Upcoming.pending(stored, listOf(paid), emptyList(), dueDay + 15 * hour)
        assertEquals(listOf(2L), left.map { it.notice.id })
    }
}
