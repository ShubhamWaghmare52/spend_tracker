package com.shubham.spendtracker.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Saves payments an automatic cleanup is about to remove as a backup CSV the user can find and restore
 * (⋮ menu → Import backup). It goes to Downloads, or to the app's folder on older Android versions.
 */
object RemovedRowsBackup {
    /** Writes [rows] and returns where they went ("Downloads/…"), or null when nothing could be saved. */
    fun save(context: Context, rows: List<Transaction>, label: String): String? {
        if (rows.isEmpty()) return null
        val name = "SpendTracker-$label-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}.csv"
        val bytes = CsvBackup.write(rows).toByteArray()
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("no uri")
                resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("no stream")
                "Downloads/$name"
            } else {
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
                File(dir, name).writeBytes(bytes)
                "${dir.path}/$name"
            }
        }.getOrNull()
    }
}
