package com.shubham.spendtracker.data

import androidx.test.core.app.ApplicationProvider
import com.shubham.spendtracker.parser.Categorizer
import com.shubham.spendtracker.parser.NotificationParser
import com.shubham.spendtracker.parser.ParsedTxn
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** Restoring a backup, on the same phone or a new one. */
class BackupRestoreTest : RepositoryTest() {
    private val hour = 3_600_000L

    @Test fun restoringOverAFreshImportBringsBackNotesTagsAndCategories() = runBlocking {
        repo.ingest(parsed(bobTxn(type = TxnType.CREDIT, merchant = "Asha Rao")))
        repo.importBackup(listOf(CsvBackup.Row(bobTxn(type = TxnType.CREDIT, merchant = "Asha Rao", category = "Rent", note = "deposit", tags = "Home"))))
        val now = repo.allOnce().single()
        assertEquals(listOf("Rent", "deposit", "Home"), listOf(now.category, now.note, now.tags))
    }

    @Test fun restoringNeverReplacesWhatTheUserHasNow() = runBlocking {
        val here = repo.ingest(parsed(bobTxn()))!!
        repo.setCategory(here, "Food")
        repo.saveNote(repo.allOnce().single(), "new", null)
        repo.importBackup(listOf(CsvBackup.Row(bobTxn(category = "Health", note = "old")), CsvBackup.Row(bobTxn(ts = 900_000_000L, category = "Health"))))
        assertEquals("new", repo.allOnce().first { it.id == here.id }.note)
        assertEquals("Food", repo.allOnce().first { it.id == here.id }.category)
        assertEquals("Food", db.transactions().merchantCategory("shop"))
    }

    @Test fun anOldOtherInABackupIsNotTheUsersChoice() = runBlocking {
        repo.importBackup(listOf(CsvBackup.Row(bobTxn(merchant = "Swiggy", category = Categorizer.OTHER))))
        assertEquals(null, db.transactions().merchantCategory("swiggy"))
    }

    @Test fun aRefundedPaymentInABackupDoesntHideTheShopsLaterSpending() = runBlocking {
        val failed = bobTxn(merchant = "Vaishali Stores", category = Categorizer.SELF, ref = "650000000501")
        repo.importBackup(listOf(CsvBackup.Row(failed)))
        val later = repo.ingest(parsed(bobTxn(merchant = "Vaishali Stores", ts = 900_000_000L, ref = "650000000502")))!!
        assertEquals(Categorizer.OTHER, later.category)
    }

    @Test fun equalPaymentsAtTheSameMomentOnTwoAccountsAreBothRestored() = runBlocking {
        val a = bobTxn(source = TxnSource.STATEMENT, app = "Statement: SBI", last4 = "1111")
        assertEquals(2, repo.importBackup(listOf(CsvBackup.Row(a), CsvBackup.Row(a.copy(accountLast4 = "2222")))))
    }

    @Test fun aNameCutAtOfInABackupIsNotARename() = runBlocking {
        val old = bobTxn(merchant = "House", source = TxnSource.NOTIFICATION, app = "Google Pay", raw = "Paid ₹500 to House of Candy")
        repo.importBackup(listOf(CsvBackup.Row(old)))
        assertEquals(emptyList<MerchantAlias>(), db.transactions().merchantAliases())
    }

    @Test fun restoringABackupBringsBackARemovedPayment() = runBlocking {
        val r = bobTxn(ref = "650000000703")
        repo.delete(repo.ingest(parsed(r))!!)
        assertEquals(1, repo.importBackup(listOf(CsvBackup.Row(r))))
        assertEquals(0, db.transactions().allRemoved().size)
    }

    @Test fun aRemovalSavedFromANotificationAlsoDropsItsSms() = runBlocking {
        val sms = parsed(bobTxn(merchant = "tea@okaxis", ts = 1_005_000L, raw = "Rs.500 sent from A/c XX1319 to tea@okaxis"))
        repo.ingest(parsed(bobTxn(merchant = "Tea Stall", source = TxnSource.NOTIFICATION, app = "Google Pay", last4 = null, raw = "Paid ₹500 to Tea Stall")))
        repo.ingest(sms)
        repo.delete(repo.allOnce().single())
        val backup = CsvBackup.readAll(repo.backupCsv().first)
        freshRepo { there, _ ->
            there.ingest(sms)
            there.importBackup(backup.rows, backup.extras)
            assertEquals(0, there.allOnce().size)
        }
    }

    @Test fun aBackupCarriesNamesCategoriesAndRemovals() = runBlocking {
        val shop = repo.ingest(parsed(bobTxn(merchant = "SHRI GANESH TRAVELS", ref = "11")))!!
        repo.setCategory(shop, "Travel")
        repo.renamePayee(repo.allOnce().single(), "Ganesh, \"Travels\"")
        val id = repo.ingest(parsed(bobTxn(paise = 900, merchant = "tea.stall@okaxis", ts = 5 * hour, ref = "12")))!!
        repo.renamePayee(id, "Tea Stall")
        val gone = parsed(bobTxn(paise = 70_000, merchant = "Not Real", ts = 9 * hour, raw = "Rs.700 debited,\nA/c XX1319"))
        repo.delete(repo.ingest(gone)!!)
        val backup = CsvBackup.readAll(repo.backupCsv(listOf(CsvBackup.Extra("setting", "daily_limit", "50000"))).first)
        assertEquals(2, backup.rows.size)
        assertEquals("50000", backup.extras.first { it.key == "daily_limit" }.value)

        freshRepo { there, d ->
            // The new phone has already read the inbox: the removed payment is back, and there's a newer one.
            there.ingest(gone)
            there.ingest(parsed(bobTxn(merchant = "SHRI GANESH TRAVELS", ts = 40 * hour, ref = "13")))
            there.importBackup(backup.rows, backup.extras)
            val rows = there.allOnce()
            assertEquals(3, rows.size)
            assertEquals(emptyList<Transaction>(), rows.filter { it.amountPaise == 70_000L })
            assertEquals(null, there.ingest(gone, settleSplits = false))
            val newer = rows.first { it.upiRef == "13" }
            assertEquals("Ganesh, \"Travels\"" to "Travel", newer.merchant to newer.category)
            assertEquals("Tea Stall", there.ingest(parsed(bobTxn(paise = 901, merchant = "tea.stall@okaxis", ts = 60 * hour, ref = "14")))!!.merchant)
            // Restoring again changes nothing.
            assertEquals(0, there.importBackup(backup.rows, backup.extras))
            assertEquals(1, d.transactions().allRemoved().size)
        }
    }

    @Test fun aBackupThatListsTheChoicesIsntGuessedFrom() = runBlocking {
        val r = CsvBackup.Row(bobTxn(merchant = "Corner Shop", category = "Health", raw = "Rs.500 debited from A/c XX1319 to CORNER on 02-11-26"))
        repo.importBackup(listOf(r), listOf(CsvBackup.Extra("category", "teastall", "Food")))
        assertEquals(listOf("teastall"), db.transactions().merchantCategories().map { it.merchantKey })
        assertEquals(emptyList<MerchantAlias>(), db.transactions().merchantAliases())
        // An older backup lists none, so they're worked out from its payments.
        freshRepo { there, d ->
            there.importBackup(listOf(r))
            assertEquals("Health", d.transactions().merchantCategory("cornershop"))
            assertEquals("Corner Shop", d.transactions().merchantAlias("corner"))
        }
    }

    @Test fun aRestoreFillsInWhatAReadSmsLacks() = runBlocking {
        val sms = bobTxn(merchant = null, last4 = null, raw = "Rs.500 debited")
        repo.ingest(parsed(sms))
        val full = sms.copy(merchant = "Swiggy", accountLast4 = "1319", upiRef = "650000000801", category = "Food", sourceApp = "JD-BOBSMS-S + Google Pay")
        repo.importBackup(listOf(CsvBackup.Row(full)))
        assertEquals(full, repo.allOnce().single().copy(id = 0))
        // What's known here stays.
        repo.importBackup(listOf(CsvBackup.Row(full.copy(merchant = "Zomato", category = "Shopping", sourceApp = "JD-BOBSMS-S"))))
        assertEquals("Swiggy" to "JD-BOBSMS-S + Google Pay", repo.allOnce().single().let { it.merchant to it.sourceApp })
    }

    @Test fun aBackupNeverReplacesNamesAndCategoriesPickedHere() = runBlocking {
        repo.setCategory(repo.ingest(parsed(bobTxn(merchant = "Corner Shop")))!!, "Food")
        repo.importBackup(emptyList(), listOf(CsvBackup.Extra("category", "cornershop", "Health"), CsvBackup.Extra("from the future", "x", "y")))
        assertEquals("Food", db.transactions().merchantCategory("cornershop"))
        assertEquals("Food", repo.allOnce().single().category)
    }

    @Test fun aLateSmsWithTheSameReferenceIsNotRestoredTwice() = runBlocking {
        val sent = bobTxn(ref = "650000000910")
        repo.ingest(parsed(sent.copy(timestamp = sent.timestamp + 40 * 60_000)), settleSplits = false, sentAt = sent.timestamp)
        assertEquals(0, repo.importBackup(listOf(CsvBackup.Row(sent))))
        assertEquals(1, repo.allOnce().size)
    }

    @After fun resetSettings() {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>()
        DailyLimit.setLimit(c, 0); Budgets.set(c, "Food", 0); Budgets.set(c, "Fuel", 0); AppSettings.update(c) { AppSettings.Values() }
    }

    @Test fun settingsComeBackOnlyWhereThePhoneHasTheDefault() {
        val c = ApplicationProvider.getApplicationContext<android.content.Context>()
        DailyLimit.setLimit(c, 50_000); Budgets.set(c, "Food", 300_000); Budgets.set(c, "Fuel", 100_000)
        AppSettings.update(c) { it.copy(theme = AppSettings.ThemeMode.DARK, upiId = "asha@okaxis", appLock = true) }
        DismissedGaps.dismiss(c, "gap")
        val saved = CsvBackup.readAll(CsvBackup.write(emptyList(), extras = SettingsBackup.read(c))).extras
        // A new phone where only the Food budget and the theme were picked.
        DailyLimit.setLimit(c, 0); Budgets.set(c, "Food", 200_000); Budgets.set(c, "Fuel", 0)
        AppSettings.update(c) { AppSettings.Values(theme = AppSettings.ThemeMode.LIGHT) }
        assertEquals(3, SettingsBackup.restore(c, saved))
        assertEquals(50_000L, DailyLimit.limit(c).value)
        assertEquals(mapOf("Food" to 200_000L, "Fuel" to 100_000L), Budgets.current(c))
        val now = AppSettings.current(c)
        assertEquals(listOf(AppSettings.ThemeMode.LIGHT, "asha@okaxis", false), listOf(now.theme, now.upiId, now.appLock))
        assertEquals(0, SettingsBackup.restore(c, saved))
    }

    @Test fun backupImportLinksSelfTransfers() = runBlocking {
        val debit = Transaction(
            amountPaise = 50000, type = TxnType.DEBIT, merchant = "me@okaxis", accountLast4 = "1111",
            source = TxnSource.SMS, sourceApp = "JD-BOBSMS-S", timestamp = 1_000_000L,
            upiRef = "999888777666", category = Categorizer.TRANSFERS, rawText = "debit",
        )
        val credit = Transaction(
            amountPaise = 50000, type = TxnType.CREDIT, merchant = "me@okaxis", accountLast4 = "2222",
            source = TxnSource.SMS, sourceApp = "AD-HDFCBK-S", timestamp = 1_005_000L,
            upiRef = "999888777666", category = Categorizer.INCOME, rawText = "credit",
        )
        val added = repo.importBackup(listOf(CsvBackup.Row(debit), CsvBackup.Row(credit)))
        assertEquals(2, added)
        assertEquals(listOf(Categorizer.SELF, Categorizer.SELF), repo.allOnce().map { it.category })
    }

    // Backups from before 1.19 don't list renames: CsvBackup.read drops the list, so these work them out from the payments.
    @Test fun anOlderBackupKeepsTheNameGivenToAUpiId() = runBlocking {
        val rawSms = "Rs.120.00 debited from A/C XXXXXX1319 and credited to q777888@ybl on 03-11-26. Ref 650000000888."
        val sms = repo.ingest(
            ParsedTxn(12000, TxnType.DEBIT, "q777888@ybl", "1319", "650000000888", 10_000_000L, TxnSource.SMS, "JD-BOBSMS-S", rawSms),
        )!!
        repo.renamePayee(sms, "Corner Chai")
        assertEquals("Corner Chai", repo.allOnce().single().merchant)
        // Fix a typo after it was already renamed from the VPA.
        repo.renamePayee(repo.allOnce().single(), "Corner Tea")
        assertEquals("Corner Tea", repo.allOnce().single().merchant)
        // Backup and restore into a fresh repository keeps the VPA->name mapping for future SMS.
        val csv = repo.backupCsv().first
        freshRepo { there, _ ->
            assertEquals(1, there.importBackup(CsvBackup.read(csv)))
            val later = there.ingest(parsed(15000, merchant = "q777888@ybl", ts = 20_000_000L, sourceApp = "JD-BOBSMS-S"))!!
            assertEquals("Corner Tea", later.merchant)
        }
    }

    @Test fun anOlderBackupKeepsAShopsNewName() = runBlocking {
        val rawSms = "Rs.500.00 debited from A/C XXXXXX1319 and credited to SHRI GANESH TRAVELS on 03-11-26. Ref 650000000889."
        val first = repo.ingest(
            ParsedTxn(50000, TxnType.DEBIT, "SHRI GANESH TRAVELS", "1319", "650000000889", 1_000L, TxnSource.SMS, "JD-BOBSMS-S", rawSms),
        )!!
        repo.renamePayee(first, "Ganesh Travels")
        val csv = repo.backupCsv().first
        freshRepo { there, _ ->
            assertEquals(1, there.importBackup(CsvBackup.read(csv)))
            val later = there.ingest(parsed(60000, merchant = "SHRI GANESH TRAVELS", ts = 2_000_000L, sourceApp = "JD-BOBSMS-S"))!!
            assertEquals("Ganesh Travels", later.merchant)
        }
    }

    @Test fun anOlderBackupKeepsANameSeenOnlyInANotification() = runBlocking {
        val note = NotificationParser.parseText("Google Pay", "Paid ₹500 to SHRI GANESH TRAVELS", 1_000L)!!
        val first = repo.ingest(note)!!
        repo.renamePayee(first, "Ganesh Travels")
        val csv = repo.backupCsv().first
        freshRepo { there, _ ->
            assertEquals(1, there.importBackup(CsvBackup.read(csv)))
            val later = NotificationParser.parseText("Google Pay", "Paid ₹700 to SHRI GANESH TRAVELS", 2_000_000L)!!
            assertEquals("Ganesh Travels", there.ingest(later)!!.merchant)
        }
    }
}
