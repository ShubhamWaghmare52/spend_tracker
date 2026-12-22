package com.shubham.spendtracker.takeout

import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.parser.TxnSource
import com.shubham.spendtracker.parser.TxnType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Made-up Takeout samples in the layout Google writes; no real payments. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class GooglePayTakeoutTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0) =
        LocalDateTime.of(y, mo, d, h, mi, s).atZone(ist).toInstant().toEpochMilli()

    private fun cell(body: String, details: String = "Completed", product: String = "Google Pay") =
        """<div class="outer-cell mdl-cell mdl-cell--12-col mdl-shadow--2dp"><div class="mdl-grid">""" +
            """<div class="header-cell mdl-cell mdl-cell--12-col"><p class="mdl-typography--title">$product<br></p></div>""" +
            """<div class="content-cell mdl-cell mdl-cell--6-col mdl-typography--body-1">$body</div>""" +
            """<div class="content-cell mdl-cell mdl-cell--6-col mdl-typography--body-1 mdl-typography--text-right"></div>""" +
            """<div class="content-cell mdl-cell mdl-cell--12-col mdl-typography--caption"><b>Products:</b><br>&emsp;$product<br>""" +
            """<b>Details:</b><br>&emsp;$details<br></div></div></div>"""

    private val html = "<html><body><div class=\"mdl-grid\">" +
        cell("Paid ₹1,299.00 to Sample Electronics Store A101 using Bank Account XXXXXX4321<br>12 Nov 2025, 19:45:12 IST<br>") +
        cell("Received ₹500.00 from Test Friend using Bank Account XXXXXX4321<br>Nov 13, 2025, 9:05:00 AM IST<br>") +
        cell("Paid ₹45.50 to Demo Tea Stall<br>4 Sept 2025, 14:30:45 GMT+05:30<br>", details = "Completed<br>&emsp;UPI transaction ID: 512345678901") +
        cell("Paid ₹200.00 to Failed Shop using Bank Account XXXXXX4321<br>14 Nov 2025, 10:00:00 IST<br>", details = "Failed") +
        cell("Searched for pizza<br>14 Nov 2025, 10:00:00 IST<br>", product = "Search") +
        cell("Sent ₹20.00 using Bank Account XXXXXX4321<br>15 Nov 2025, 08:00:00 IST<br>") +
        "</div></body></html>"

    @Test fun readsMyActivityHtml() {
        val e = GooglePayTakeout.read(html.toByteArray(), "My Activity.html")
        assertEquals(4, e.size)
        val (tea, croma, friend, sent) = e
        assertEquals(GooglePayTakeout.Entry(at(2025, 9, 4, 14, 30, 45), 4550, TxnType.DEBIT, "Demo Tea Stall", null, "512345678901"), tea)
        assertEquals(GooglePayTakeout.Entry(at(2025, 11, 12, 19, 45, 12), 129900, TxnType.DEBIT, "Sample Electronics Store A101", "4321", null), croma)
        assertEquals(GooglePayTakeout.Entry(at(2025, 11, 13, 9, 5), 50000, TxnType.CREDIT, "Test Friend", "4321", null), friend)
        assertEquals(GooglePayTakeout.Entry(at(2025, 11, 15, 8, 0), 2000, TxnType.DEBIT, null, "4321", null), sent)
    }

    @Test fun readsMyActivityJson() {
        val json = """[
          {"header":"Google Pay","title":"Paid ₹1,299.00 to Sample Electronics Store A101 using Bank Account XXXXXX4321",
           "time":"2025-11-12T14:15:12.345Z","products":["Google Pay"],"details":[{"name":"Completed"}]},
          {"header":"Google Pay","title":"Paid ₹80.00 to Nowhere","time":"2025-11-12T15:00:00Z","products":["Google Pay"],"details":[{"name":"Cancelled"}]},
          {"header":"YouTube","title":"Watched a video","time":"2025-11-12T15:00:00Z","products":["YouTube"]}
        ]"""
        val e = GooglePayTakeout.read(json.toByteArray(), "MyActivity.json")
        assertEquals(listOf(GooglePayTakeout.Entry(at(2025, 11, 12, 19, 45, 12) + 345, 129900, TxnType.DEBIT, "Sample Electronics Store A101", "4321", null)), e)
    }

    @Test fun readsTheTakeoutZip() {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("Takeout/archive_browser.html")); z.write("<html></html>".toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry("Takeout/Google Pay/My Activity/My Activity.html")); z.write(html.toByteArray()); z.closeEntry()
            }
        }.toByteArray()
        assertEquals(4, GooglePayTakeout.read(zip, "takeout-20261210T000000Z-001.zip").size)
    }

    @Test fun refusesFilesWithoutGooglePayActivity() {
        assertThrows(IllegalArgumentException::class.java) { GooglePayTakeout.read("hello".toByteArray(), "notes.txt") }
    }

    @Test fun parsesTimeStyles() {
        assertEquals(at(2025, 11, 12, 19, 45, 12), GooglePayTakeout.parseTime("12 Nov 2025, 19:45:12 IST"))
        assertEquals(at(2025, 11, 12, 19, 45, 12), GooglePayTakeout.parseTime("Nov 12, 2025, 7:45:12 PM IST"))
        assertEquals(at(2025, 11, 12, 19, 45, 12), GooglePayTakeout.parseTime("12 Nov 2025, 14:15:12 UTC"))
        assertEquals(at(2026, 8, 3, 18, 45), GooglePayTakeout.parseTime("3 Aug 2026, 18:45:00 +05:30"))
        assertNull(GooglePayTakeout.parseTime("Completed"))
    }

    // ---- matching -----------------------------------------------------------------------------------

    private var nextId = 1L
    private fun txn(
        amountPaise: Long,
        merchant: String?,
        ts: Long,
        type: TxnType = TxnType.DEBIT,
        upiRef: String? = null,
        source: TxnSource = TxnSource.STATEMENT,
        last4: String? = "4321",
    ) = Transaction(nextId++, amountPaise, type, merchant, last4, source, "Statement: Bank of Baroda", ts, upiRef, "Other", "raw")

    private fun entry(amountPaise: Long, name: String?, ts: Long, type: TxnType = TxnType.DEBIT, upiRef: String? = null, last4: String? = "4321") =
        GooglePayTakeout.Entry(ts, amountPaise, type, name, last4, upiRef)

    @Test fun namesUpiIdsByRefThenTimeAndKeepsKnownNames() {
        val t0 = at(2025, 11, 12, 19, 45)
        val existing = listOf(
            txn(129900, "paytm.d17285514079@", t0 + 60_000), // a minute off: same payment
            txn(4550, "gpay-12190447978@ok", t0 + 3 * 3600_000, upiRef = "512345678901"), // hours off but same ref
            txn(9900, "q111@ybl", t0 + 30 * 60_000, source = TxnSource.SMS), // half an hour off: not the same payment
            txn(30000, "named@okaxis", t0), // already named on the Sort screen
            txn(7000, "Already Named Shop", t0), // not a UPI ID
        )
        val entries = listOf(
            entry(129900, "Sample Electronics Store A101", t0),
            entry(4550, "Demo Tea Stall", t0, upiRef = "512345678901"),
            entry(9900, "Too Late Shop", t0, last4 = null),
            entry(30000, "Google's Name", t0),
            entry(7000, "Another Name", t0),
        )
        val plan = TakeoutNames.plan(entries, existing, known = setOf("named@okaxis"), zone = ist)
        assertEquals(
            mapOf("paytm.d17285514079@" to "Sample Electronics Store A101", "gpay-12190447978@ok" to "Demo Tea Stall"),
            plan.names,
        )
    }

    @Test fun closestPairWinsAndStatementLinesMatchOnTheirDay() {
        val t0 = at(2025, 11, 12, 10, 0)
        val a = txn(10000, "a@ybl", t0 + 4 * 60_000, source = TxnSource.SMS)
        val b = txn(10000, "b@ybl", t0 + 9 * 60_000, source = TxnSource.SMS)
        val noon = txn(25000, "c@ybl", at(2025, 11, 12, 12, 0)) // statement line with a made-up time
        val pairs = TakeoutNames.match(
            listOf(entry(10000, "Shop B", t0 + 8 * 60_000), entry(10000, "Shop A", t0 + 3 * 60_000), entry(25000, "Shop C", at(2025, 11, 12, 18, 30))),
            listOf(a, b, noon),
            ist,
        ).associate { it.second.merchant to it.first.name }
        assertEquals(mapOf("a@ybl" to "Shop A", "b@ybl" to "Shop B", "c@ybl" to "Shop C"), pairs)
    }

    @Test fun anIdGooglePayNamesTwoWaysEquallyIsLeftAlone() {
        val t0 = at(2025, 11, 12, 10, 0)
        val plan = TakeoutNames.plan(
            listOf(entry(100, "One", t0), entry(200, "Two", t0 + 3600_000)),
            listOf(txn(100, "x@ybl", t0), txn(200, "x@ybl", t0 + 3600_000)),
            emptySet(),
            ist,
        )
        assertEquals(emptyMap<String, String>(), plan.names)
    }

    @Test fun differentAccountsDontMatch() {
        val t0 = at(2025, 11, 12, 10, 0)
        val pairs = TakeoutNames.match(listOf(entry(100, "One", t0, last4 = "9999")), listOf(txn(100, "x@ybl", t0)), ist)
        assertEquals(0, pairs.size)
    }

    @Test fun streamsZipAndReadsForParty() {
        val sample = "<html><body><div class=\"mdl-grid\">" +
            cell("Paid ₹299.00 for Airtel Prepaid using Bank Account XXXXXX4321<br>12 Nov 2025, 19:45:12 IST<br>") +
            "</div></body></html>"
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("Takeout/Google Pay/My Activity/My Activity.html")); z.write(sample.toByteArray()); z.closeEntry()
            }
        }.toByteArray()
        val entries = GooglePayTakeout.read(zip.inputStream(), "takeout.zip")
        assertEquals(1, entries.size)
        assertEquals("Airtel Prepaid", entries.single().name)
    }

    @Test fun namesTruncatedHandlesWithoutAtSign() {
        val t0 = at(2025, 11, 12, 10, 0)
        val existing = listOf(
            txn(15000, "rushikeshkumbhar.r1", t0),
            txn(5000, "paytmqr281005050101", t0 + 60_000),
            txn(8000, "Swiggy", t0 + 120_000),
        )
        val entries = listOf(
            entry(15000, "Rushikesh Kumbhar", t0),
            entry(5000, "Corner Bakery", t0 + 60_000),
            entry(8000, "Swiggy Online", t0 + 120_000),
        )
        val plan = TakeoutNames.plan(entries, existing, emptySet(), ist)
        assertEquals(
            mapOf("rushikeshkumbhar.r1" to "Rushikesh Kumbhar", "paytmqr281005050101" to "Corner Bakery"),
            plan.names,
        )
    }

    private fun fixture(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("takeout/$name")!!.use { it.readBytes() }

    @Test fun parsesHindiFixtureAndDevanagariTimes() {
        val entries = GooglePayTakeout.read(fixture("my_activity_hi.html"), "My Activity.html")
        assertEquals(2, entries.size)
        val (tea, raj) = entries
        assertEquals(GooglePayTakeout.Entry(at(2025, 11, 12, 19, 45, 12), 4550, TxnType.DEBIT, "Shree Tea Stall", "1234", "512345678901"), tea)
        assertEquals(GooglePayTakeout.Entry(at(2025, 11, 13, 9, 5), 50000, TxnType.CREDIT, "Raj Sharma", null, null), raj)
    }

    @Test fun parsesMarathiFixtureWithDevanagariDigits() {
        val entries = GooglePayTakeout.read(fixture("my_activity_mr.html"), "My Activity.html")
        assertEquals(2, entries.size)
        val (bakery, meera) = entries
        assertEquals(GooglePayTakeout.Entry(at(2025, 11, 12, 19, 45, 12), 12000, TxnType.DEBIT, "Pune Bakery", "4321", null), bakery)
        assertEquals(GooglePayTakeout.Entry(at(2025, 11, 13, 8, 15), 35000, TxnType.CREDIT, "Meera K", null, null), meera)
    }

    @Test fun parsesObjectWrappedJsonFixture() {
        val entries = GooglePayTakeout.read(fixture("my_activity.json"), "MyActivity.json")
        assertEquals(2, entries.size)
        assertEquals("Metro Cafe", entries[0].name)
        assertEquals("612345678901", entries[0].upiRef)
        assertEquals("Ankit", entries[1].name)
        assertEquals(TxnType.CREDIT, entries[1].type)
    }

    @Test fun parsesTransactionsCsvFixtureAndInsideZip() {
        val csvBytes = fixture("transactions.csv")
        val csvEntries = GooglePayTakeout.read(csvBytes, "Transactions.csv")
        assertEquals(2, csvEntries.size)
        assertEquals(GooglePayTakeout.Entry(at(2025, 11, 12, 19, 45, 12), 25000, TxnType.DEBIT, "Corner Bookshop", "4321", "512345678902"), csvEntries[0])
        assertEquals(GooglePayTakeout.Entry(at(2025, 11, 13, 9, 5), 75000, TxnType.CREDIT, "Siddharth", "1234", "512345678903"), csvEntries[1])

        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("Takeout/Google Pay/Transactions/Transactions.csv")); z.write(csvBytes); z.closeEntry()
            }
        }.toByteArray()
        assertEquals(2, GooglePayTakeout.read(zip, "takeout.zip").size)
    }

    @Test fun marathiNightHoursAreReadAsNightNotAfternoon() {
        assertEquals(at(2025, 11, 12, 1, 30), GooglePayTakeout.parseTime("१२ नोव्हेंबर २०२५, रात्री १:३०:०० भा.मा.वे."))
        assertEquals(at(2025, 11, 12, 0, 10), GooglePayTakeout.parseTime("१२ नोव्हेंबर २०२५, रात्री १२:१०:०० भा.मा.वे."))
        assertEquals(at(2025, 11, 12, 22, 5), GooglePayTakeout.parseTime("१२ नोव्हेंबर २०२५, रात्री १०:०५:०० भा.मा.वे."))
        assertEquals(at(2025, 11, 12, 12, 30), GooglePayTakeout.parseTime("१२ नोव्हेंबर २०२५, दुपारी १२:३०:०० भा.मा.वे."))
    }

    @Test fun csvDescriptionsThatSayWhatHappenedDoNotNameAnyone() {
        val csv = "Time,Transaction ID,Description,Product,Payment method,Status,Amount\n" +
            "2025-11-12T19:45:12Z,abc,Bill payment,Google Pay,HDFC 1234,Completed,₹250.00\n" +
            "2025-11-13T10:00:00Z,def,Paid to Chai Point,Google Pay,HDFC 1234,Completed,₹40.00\n"
        val entries = GooglePayTakeout.parse(csv, "transactions.csv")!!
        assertEquals(listOf(null, "Chai Point"), entries.map { it.name })
    }

    @Test fun csvShortColumnNamesNeedAWholeHeaderMatch() {
        // "Total" contains "to" but is not the payee column.
        val csv = "Time,Total,Counterparty,Amount\n2025-11-12T19:45:12Z,9999,Chai Point,₹40.00\n"
        assertEquals(listOf("Chai Point"), GooglePayTakeout.parse(csv, "transactions.csv")!!.map { it.name })
    }

    @Test fun zipWithBothMyActivityAndTransactionsCsvReadsEachPaymentOnce() {
        val activity = "<html><body><div class=\"mdl-grid\">" +
            cell("Paid ₹40.00 to Chai Point<br>12 Nov 2025, 19:45:12 IST<br>") + "</div></body></html>"
        val csv = "Time,Transaction ID,Description,Product,Payment method,Status,Amount\n" +
            "2025-11-12T14:15:12Z,abc,Paid to Chai Point,Google Pay,HDFC 1234,Completed,₹40.00\n" +
            "2025-11-13T10:00:00Z,def,Movie rental,Google Play,HDFC 1234,Completed,₹120.00\n"
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("Takeout/Google Pay/Google transactions/transactions_1234.csv")); z.write(csv.toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry("Takeout/Google Pay/My Activity/My Activity.html")); z.write(activity.toByteArray()); z.closeEntry()
            }
        }.toByteArray()
        assertEquals(listOf("Chai Point"), GooglePayTakeout.read(zip, "takeout.zip").map { it.name })
        // The CSV alone still works, and leaves out other Google products.
        val csvOnly = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("Takeout/Google Pay/Google transactions/transactions_1234.csv")); z.write(csv.toByteArray()); z.closeEntry()
            }
        }.toByteArray()
        assertEquals(listOf("Chai Point"), GooglePayTakeout.read(csvOnly, "takeout.zip").map { it.name })
    }

    @Test fun csvKeepsRealNamesThatContainGenericWordsAndProductWordsNeedWholeMatches() {
        val csv = "Time,Description,Product,Amount\n" +
            "2025-11-12T19:45:12Z,Airtel Payments Bank,Google Pay,₹99.00\n" +
            "2025-11-13T10:00:00Z,Wifi Router,Wifi Pay,₹500.00\n"
        val entries = GooglePayTakeout.parse(csv, "transactions.csv")!!
        assertEquals(listOf("Airtel Payments Bank", "Wifi Router"), entries.map { it.name })
    }

    @Test fun inInsideAPayeesNameDoesNotMakeItMoneyReceived() {
        val csv = "Time,Amount,Description\n2026-11-02 10:00:00 IST,250.00,Paid ₹250 to Drive In Cafe\n"
        assertEquals(TxnType.DEBIT, GooglePayTakeout.parse(csv, "transactions.csv")!!.single().type)
    }

    @Test fun aMadeUpStatementTimeIsNotMatchedToTheMinute() {
        val noon = 1_793_600_000_000L
        fun line(id: Long, ts: Long) = com.shubham.spendtracker.data.Transaction(
            id, 5_000, TxnType.DEBIT, "shop$id.12345@ok", null, com.shubham.spendtracker.parser.TxnSource.STATEMENT, "Statement: SBI", ts, null, "Other",
            "SBI statement, 2026-11-02: SHOP $id",
        )
        fun entry(name: String, ts: Long) = GooglePayTakeout.Entry(ts, 5_000, TxnType.DEBIT, name, null, null)
        val pairs = TakeoutNames.match(listOf(entry("A", noon + 180_000), entry("B", noon + 6 * 3_600_000)), listOf(line(1, noon), line(2, noon + 1000)))
        assertEquals(emptyList<Any>(), pairs)
    }

    @Test fun anUnreadableActivityPageDoesNotHideTheCsv() {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { z ->
            fun put(name: String, text: String) { z.putNextEntry(java.util.zip.ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
            put("Takeout/Google Pay/My Activity/My Activity.html", "<div class=\"outer-cell\">&#x110000; ?</div>")
            put("Takeout/Google Pay/transactions.csv", "Time,Amount,Description\n2026-11-02 10:00:00 IST,250.00,Paid ₹250 to Swiggy\n")
        }
        assertEquals("Swiggy", GooglePayTakeout.read(out.toByteArray(), "takeout.zip").single().name)
    }
}
