package com.shubham.spendtracker.data

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

/**
 * A folder of real files that, like Android's own storage, adds " (1)" when a name is taken. It answers the calls
 * DocumentsContract makes; a real DocumentsProvider can't be used, as Robolectric queries it the pre-Android 8 way.
 */
class FolderProvider : ContentProvider() {
    val dir: File = Files.createTempDirectory("backups").toFile()
    var failWrites = false
    var canRename = true

    private fun file(uri: Uri) = File(dir, DocumentsContract.getDocumentId(uri))

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor =
        MatrixCursor(arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE))
            .apply { dir.listFiles()!!.sorted().forEach { addRow(arrayOf<Any>(it.name, it.name, it.length())) } }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        // A read-only file opens but fails on the first write, as when storage is full.
        return ParcelFileDescriptor.open(file(uri), if (failWrites) ParcelFileDescriptor.MODE_READ_ONLY else ParcelFileDescriptor.parseMode(mode))
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        @Suppress("DEPRECATION") val uri = extras!!.getParcelable<Uri>("uri")!!
        val name = extras.getString(Document.COLUMN_DISPLAY_NAME).orEmpty()
        val made = when (method) {
            "android:createDocument" -> {
                val free = generateSequence(0) { it + 1 }.map { if (it == 0) name else name.replace(".csv", " ($it).csv") }.first { !File(dir, it).exists() }
                free.also { File(dir, it).createNewFile() }
            }
            "android:renameDocument" -> {
                if (!canRename) throw UnsupportedOperationException("no rename")
                check(!File(dir, name).exists() && file(uri).renameTo(File(dir, name)))
                name
            }
            "android:deleteDocument" -> null.also { check(file(uri).delete()) }
            else -> error(method)
        }
        return Bundle().apply { made?.let { putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(uri, it)) } }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AutoBackupTest {
    private lateinit var folder: FolderProvider
    private val tree = DocumentsContract.buildTreeDocumentUri("test.folder", "root")
    private val today = LocalDate.of(2026, 12, 23)
    private val name = "SpendTracker-backup-2026-12-23.csv"

    @Before fun setUp() {
        folder = Robolectric.buildContentProvider(FolderProvider::class.java).create("test.folder").get()
    }

    private fun write(text: String, day: LocalDate = today) =
        AutoBackup.write(ApplicationProvider.getApplicationContext(), tree, text.toByteArray(), day)

    private fun files() = folder.dir.listFiles()!!.associate { it.name to it.readText() }

    @Test fun aSecondBackupReplacesTodaysFile() {
        write("first")
        write("second")
        assertEquals(mapOf(name to "second"), files())
    }

    @Test fun aFailedBackupLeavesTodaysEarlierOne() {
        write("first")
        folder.failWrites = true
        assertTrue(runCatching { write("second") }.isFailure)
        assertEquals(mapOf(name to "first"), files())
    }

    @Test fun aFolderThatCantRenameStillHoldsOneFilePerDay() {
        folder.canRename = false
        write("first")
        write("second")
        assertEquals(listOf("second"), files().values.toList())
        write("third")
        assertEquals(listOf("third"), files().values.toList())
    }

    @Test fun onlyTheNewestDaysAreKept() {
        repeat(AutoBackup.KEEP + 2) { write("day $it", today.plusDays(it.toLong())) }
        assertEquals((2..AutoBackup.KEEP + 1).map { "day $it" }, files().toSortedMap().values.toList())
    }

    @Test fun anAlmostEmptyBackupNeverReplacesFullOnes() {
        val full = "payment\n".repeat(500)
        repeat(AutoBackup.KEEP) { write(full, today.minusDays(it.toLong())) }
        // The app was reinstalled and backup turned on before restoring.
        write("header")
        assertEquals(AutoBackup.KEEP, files().values.count { it == full })
        write(full + "one more")
        assertEquals(AutoBackup.KEEP, files().size)
    }
}
