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
 * syncs. Keeps the newest [KEEP] files, so one bad week can't replace the only good copy.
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
            val resolver = context.contentResolver
            val (csv, count) = context.spendApp.repository.backupCsv()
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val name = "$PREFIX${LocalDate.now()}.csv"
            backups(context, tree).filter { it.second == name }.forEach { DocumentsContract.deleteDocument(resolver, it.first) }
            val file = DocumentsContract.createDocument(resolver, parent, "text/csv", name) ?: error("couldn't create $name")
            resolver.openOutputStream(file)?.use { it.write(csv.toByteArray()) } ?: error("couldn't write $name")
            backups(context, tree).sortedByDescending { it.second }.drop(KEEP).forEach { DocumentsContract.deleteDocument(resolver, it.first) }
            IngestLog.log(context, "Automatic backup: $count payments")
        }.onFailure { IngestLog.error(context, "AutoBackup", it) }.isSuccess
        prefs(context).edit().putLong("last_at", System.currentTimeMillis()).putBoolean("last_ok", ok).apply()
        _state.value = read(context)
        ok
    }

    /** This app's backups in the folder, as (document, file name). */
    private fun backups(context: Context, tree: Uri): List<Pair<Uri, String>> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        return context.contentResolver.query(children, cols, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val name = c.getString(1).orEmpty()
                    if (name.startsWith(PREFIX) && name.endsWith(".csv")) add(DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)) to name)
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
