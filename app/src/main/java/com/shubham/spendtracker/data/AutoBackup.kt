package com.shubham.spendtracker.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.shubham.spendtracker.ingest.IngestLog
import com.shubham.spendtracker.spendApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * A weekly CSV backup (payments and splits) into a folder the user picked, e.g. one their cloud drive
 * syncs. Keeps the newest [KEEP] files, so one bad week can't replace the only good copy, and
 * removes none while a new backup is far smaller than an old one.
 */
object AutoBackup {
    data class State(val folder: Uri? = null, val folderName: String? = null, val lastAt: Long = 0, val lastOk: Boolean = true) {
        val on: Boolean get() = folder != null
    }

    private const val PREFS = "auto_backup"
    private const val WORK = "auto-backup"
    private const val PREFIX = "SpendTracker-backup-"
    const val KEEP = 4

    private val _state = MutableStateFlow<State?>(null)

    // Turning backup on starts two runs at once (the weekly job's first run and a backup now); one at a time,
    // or both write today's file and the folder ends up with "… (1).csv" beside it.
    private val running = Mutex()

    fun state(context: Context): StateFlow<State?> {
        if (_state.value == null) _state.value = read(context)
        return _state
    }

    /** Turns weekly backups on into [tree] (from ACTION_OPEN_DOCUMENT_TREE) and makes one now. */
    fun enable(context: Context, tree: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(tree, flags)
        prefs(context).edit().putString("folder", tree.toString()).putString("name", folderName(context, tree)).apply()
        _state.value = read(context)
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK, ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<Worker>(7, TimeUnit.DAYS).build(),
        )
        backUpSoon(context)
    }

    fun disable(context: Context) {
        val folder = read(context).folder
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
        prefs(context).edit().clear().apply()
        folder?.let { runCatching { context.contentResolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }
        _state.value = State()
    }

    fun backUpSoon(context: Context) {
        WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<Worker>().build())
    }

    /** Writes today's backup and removes old ones beyond [KEEP]. Returns whether it worked. */
    suspend fun backUp(context: Context): Boolean = running.withLock {
        val tree = read(context).folder ?: return@withLock false
        val ok = runCatching {
            val (csv, count) = context.spendApp.repository.backupCsv(SettingsBackup.read(context))
            write(context, tree, csv.toByteArray(), LocalDate.now())
            IngestLog.log(context, "Automatic backup: $count payments")
        }.onFailure { IngestLog.error(context, "AutoBackup", it) }.isSuccess
        prefs(context).edit().putLong("last_at", System.currentTimeMillis()).putBoolean("last_ok", ok).apply()
        _state.value = read(context)
        ok
    }

    /**
     * Writes [today]'s backup, then removes the day's earlier one: if writing fails, that one is still there.
     * A folder that already has the name gives the new file another ("… (1).csv"), so it's renamed afterwards
     * where the folder allows it.
     */
    internal fun write(context: Context, tree: Uri, csv: ByteArray, today: LocalDate) {
        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val name = "$PREFIX$today.csv"
        val before = backups(context, tree)
        val earlier = before.filter { it.name.startsWith("$PREFIX$today") }.map { it.uri }
        val file = DocumentsContract.createDocument(resolver, parent, "text/csv", name) ?: error("couldn't create $name")
        try {
            resolver.openOutputStream(file)?.use { it.write(csv) } ?: error("couldn't write $name")
        } catch (e: Exception) {
            // Half a file would count as the newest backup.
            if (file !in earlier) runCatching { DocumentsContract.deleteDocument(resolver, file) }
            throw e
        }
        // Far smaller than one already here: the app was reinstalled and this folder may hold the only copy of
        // the old payments, so nothing is removed until a backup is about as big again.
        if (before.any { it.size > csv.size * 2L }) return
        // The backup is safe now; tidying up after it can't make it a failed one.
        runCatching {
            val replaced = earlier.filter { it != file }
            replaced.forEach { DocumentsContract.deleteDocument(resolver, it) }
            if (replaced.isNotEmpty()) runCatching { DocumentsContract.renameDocument(resolver, file, name) }
            backups(context, tree).sortedByDescending { it.name }.drop(KEEP).forEach { DocumentsContract.deleteDocument(resolver, it.uri) }
        }.onFailure { IngestLog.error(context, "AutoBackup tidy-up", it) }
    }

    private data class Backup(val uri: Uri, val name: String, val size: Long)

    /** This app's backups in the folder. */
    private fun backups(context: Context, tree: Uri): List<Backup> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE)
        return context.contentResolver.query(children, cols, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val name = c.getString(1).orEmpty()
                    if (name.startsWith(PREFIX) && name.endsWith(".csv")) add(Backup(DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), name, c.getLong(2)))
                }
            }
        }.orEmpty()
    }

    private fun folderName(context: Context, tree: Uri): String? = runCatching {
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    private fun read(context: Context): State {
        val p = prefs(context)
        return State(
            folder = p.getString("folder", null)?.let(Uri::parse),
            folderName = p.getString("name", null),
            lastAt = p.getLong("last_at", 0),
            lastOk = p.getBoolean("last_ok", true),
        )
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    class Worker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result = when {
            !read(applicationContext).on -> Result.success()
            backUp(applicationContext) -> Result.success()
            runAttemptCount < 3 -> Result.retry()
            else -> Result.failure()
        }
    }
}
