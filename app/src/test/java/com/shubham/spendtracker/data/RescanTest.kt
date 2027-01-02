package com.shubham.spendtracker.data

import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.NotificationParser
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading the inbox again: nothing doubles, comes back after removal, or loses what the user changed. */
class RescanTest : RepositoryTest() {
    private val hour = 3_600_000L

    @Test fun aCategoryPickedForANamedCreditSurvivesAReScan() = runBlocking {
        val gift = repo.ingest(parsed(50_000, TxnType.CREDIT, "Rahul Sharma", ts = 9_000_000L))!!
        repo.setCategory(gift, Categorizer.SELF)
        repo.clearSmsImports(0L, repo.allOnce().map { TransactionRepository.messageKey(it.rawText) }.toSet())
        assertEquals(Categorizer.SELF, repo.allOnce().single().category)
    }

    @Test fun aLateSmsIsRecognisedByItsSentTimeInAReScan() = runBlocking {
        val sent = 1_000_000L
        val sms = bobTxn(ts = sent, raw = "Rs.500 debited from A/c XX1319")
        val live = repo.ingest(parsed(sms))!!
        repo.saveNote(live, "keep me", null)
        val received = parsed(sms.copy(timestamp = sent + hour))
        assertEquals(null, repo.ingest(received, settleSplits = false, sentAt = sent))
        assertEquals(1, repo.allOnce().size)
        // Another payment of the same amount, sent then too, is still its own.
        assertTrue(repo.ingest(received.copy(rawText = "Rs.500 debited from A/c XX1319 for tea"), settleSplits = false, sentAt = sent) != null)
        // The same words sent at another time are another payment.
        assertTrue(repo.ingest(received.copy(timestamp = sent + 5 * hour), settleSplits = false, sentAt = sent + 5 * hour) != null)
    }

    @Test fun readingAnSmsAgainNeverMovesItToAnotherPayment() = runBlocking {
        val sms = parsed(bobTxn(25_000, TxnType.CREDIT, null, 1_002_000, last4 = "1234", raw = "Rs.250 credited to A/c XX1234"))
        fun app(name: String, ts: Long) = NotificationParser.parseText("Google Pay", "$name paid you ₹250.00", ts)!!
        repo.ingest(app("Rahul Desai", 1_000_000)); repo.ingest(sms)
        db.transactions().insert(bobTxn(25_000, TxnType.CREDIT, "Neha Joshi", 1_060_000, last4 = null, raw = "Neha Joshi paid you ₹250.00").copy(source = TxnSource.NOTIFICATION, sourceApp = "Google Pay"))
        val before = repo.allOnce()
        repo.ingest(sms, settleSplits = false)
        assertEquals(before, repo.allOnce())
    }

    @Test fun aReScanKeepsPaymentsTheInboxNoLongerHolds() = runBlocking {
        db.transactions().insert(bobTxn(ts = 1_000L, raw = "still\nthere"))
        db.transactions().insert(bobTxn(ts = 900_000_000L, raw = "deleted from the inbox"))
        repo.clearSmsImports(0, setOf("still there"))
        assertEquals("deleted from the inbox", repo.allOnce().single().rawText)
    }

    @Test fun aRemovedPaymentStaysRemovedAfterAReScan() = runBlocking {
        val sms = parsed(bobTxn(raw = "Rs.500 debited from A/c XX1319"))
        repo.delete(repo.ingest(sms)!!)
        assertEquals(null, repo.ingest(sms, settleSplits = false))
        assertEquals(null, repo.ingest(sms.copy(timestamp = sms.timestamp + hour), settleSplits = false, sentAt = sms.timestamp))
        assertEquals(0, repo.allOnce().size)
        // The bank uses the same words for next week's payment.
        assertTrue(repo.ingest(sms.copy(timestamp = sms.timestamp + 7 * 24 * hour)) != null)
    }

    @Test fun undoingARemovalForgetsIt() = runBlocking {
        val sms = parsed(bobTxn(ref = "650000000701"))
        val saved = repo.ingest(sms)!!
        repo.restore(saved, repo.delete(saved))
        repo.clearSmsImports(0, repo.allOnce().map { TransactionRepository.messageKey(it.rawText) }.toSet())
        assertTrue(repo.ingest(sms, settleSplits = false) != null)
    }

    @Test fun removingADuplicateDoesntLoseThePayment() = runBlocking {
        val sms = bobTxn(ref = "650000000702")
        db.transactions().insert(sms)
        val copy = db.transactions().insert(sms.copy(source = TxnSource.STATEMENT, sourceApp = "Statement: Bank of Baroda", rawText = "line"))
        repo.delete(repo.allOnce().first { it.id == copy })
        repo.clearSmsImports(0, repo.allOnce().map { TransactionRepository.messageKey(it.rawText) }.toSet())
        assertTrue(repo.ingest(parsed(sms), settleSplits = false) != null)
        // The same message stored twice, hours apart.
        val text = bobTxn(paise = 7_000, raw = "Rs.70 debited from A/c XX1319")
        db.transactions().insert(text)
        val late = db.transactions().insert(text.copy(timestamp = text.timestamp + 2 * hour))
        repo.delete(repo.allOnce().first { it.id == late })
        repo.clearSmsImports(0, repo.allOnce().map { TransactionRepository.messageKey(it.rawText) }.toSet())
        assertTrue(repo.ingest(parsed(text.copy(timestamp = text.timestamp + 2 * hour)), settleSplits = false, sentAt = text.timestamp) != null)
    }

    @Test fun threeCopiesPoolTheirDetails() = runBlocking {
        db.transactions().insert(bobTxn(merchant = "Shop", last4 = null, raw = "same"))
        db.transactions().insert(bobTxn(merchant = null, last4 = "1319", raw = "same"))
        db.transactions().insert(bobTxn(merchant = null, last4 = null, raw = "same", note = "mine"))
        repo.removeCopies()
        val now = repo.allOnce().single()
        assertEquals(listOf("Shop", "1319", "mine"), listOf(now.merchant, now.accountLast4, now.note))
    }

    @Test fun reReadingANotificationKeepsThePickedCategoryAndAccount() = runBlocking {
        val note = NotificationParser.parseText("Google Pay", "Asha Rao sent you ₹500", 1_000L)!!
        val id = db.transactions().insert(bobTxn(type = TxnType.CREDIT, merchant = "Asha (flat)", ts = 1_000L, category = "Rent", source = TxnSource.NOTIFICATION, app = "Google Pay", raw = note.rawText, last4 = "1319", ref = "650000000112"))
        repo.reparseNotifications()
        val now = repo.allOnce().single()
        assertEquals(listOf("Rent", "1319", "650000000112"), listOf(now.category, now.accountLast4, now.upiRef))
        assertTrue(id > 0)
    }

    @Test fun oldSmsAreReadAgainWithoutTouchingTheUsersOwnDetails() = runBlocking {
        val notice = "Auto Pay HDFC Bank NACH Mandate : Rs. 500.00 UMRN:HDFC7000000000001234 To:NORTHSTAR FINANCE LTD Freq MNTH received today for processing."
        val imps = "Received! INR 500.00 in HDFC Bank A/c xx1234 On 08-12-26 For IMPS -ACME STUDIO- 650000000902 Avl bal INR 25,785.09"
        val credit = { ts: Long, raw: String, name: String?, note: String? -> bobTxn(type = TxnType.CREDIT, merchant = name, ts = ts, app = "JM-HDFCBK-S", raw = raw, note = note, category = Categorizer.INCOME) }
        db.transactions().insert(credit(1_000L, notice, null, null))
        db.transactions().insert(credit(2_000L, notice, null, "keep"))
        db.transactions().insert(credit(3_000L, imps, null, null))
        db.transactions().insert(credit(4_000L, imps.replace("902", "903"), "My client", null))
        db.transactions().insert(bobTxn(merchant = "paytm.d90000001@pty", ts = 5_000L, category = Categorizer.TRANSFERS))
        assertEquals(0, repo.rereadStoredSms { false }.removed)
        repo.rereadStoredSms { true }
        val now = repo.allOnce().sortedBy { it.timestamp }
        assertEquals(listOf(null, "ACME STUDIO", "My client", "paytm.d90000001@pty"), now.map { it.merchant })
        assertEquals("650000000902", now[1].upiRef)
        assertEquals(Categorizer.OTHER, now[3].category)
    }
}
