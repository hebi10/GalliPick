package com.hebi.gallipick.data.cloud

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

internal data class CloudAutoBackupHistorySnapshot(
    val versions: Set<String>,
    val verifiedCount: Int,
) {
    val skippedCount: Int get() = versions.size - verifiedCount
}

internal class CloudAutoBackupHistory(
    context: Context,
    databaseName: String = "cloud-auto-backup-history.db",
) : SQLiteOpenHelper(context.applicationContext, databaseName, null, 1) {
    override fun onCreate(database: SQLiteDatabase) {
        database.execSQL(
            """CREATE TABLE processed (
                lease TEXT NOT NULL,
                version TEXT NOT NULL,
                verified INTEGER NOT NULL,
                PRIMARY KEY (lease, version)
            ) WITHOUT ROWID""",
        )
    }

    override fun onUpgrade(database: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Unsupported auto-backup history upgrade from $oldVersion to $newVersion")
    }

    fun importLegacy(lease: String, verified: Set<String>, skipped: Set<String>) {
        if (verified.isEmpty() && skipped.isEmpty()) return
        val database = writableDatabase
        database.beginTransaction()
        try {
            // Import is replayable if the process stops before the preferences are cleared.
            verified.forEach { record(lease, it, verified = true) }
            skipped.forEach { record(lease, it, verified = false) }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun snapshot(lease: String): CloudAutoBackupHistorySnapshot {
        val versions = hashSetOf<String>()
        var verifiedCount = 0
        readableDatabase.rawQuery(
            "SELECT version, verified FROM processed WHERE lease = ?", arrayOf(lease),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                versions += cursor.getString(0)
                if (cursor.getInt(1) == 1) verifiedCount++
            }
        }
        return CloudAutoBackupHistorySnapshot(versions, verifiedCount)
    }

    fun record(lease: String, version: String, verified: Boolean): Boolean =
        writableDatabase.insertWithOnConflict(
            "processed",
            null,
            ContentValues().apply {
                put("lease", lease)
                put("version", version)
                put("verified", if (verified) 1 else 0)
            },
            SQLiteDatabase.CONFLICT_IGNORE,
        ) != -1L

    fun forget(lease: String) {
        writableDatabase.delete("processed", "lease = ?", arrayOf(lease))
    }

}
