package com.hebi.gallipick.data.cloud

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

internal data class CloudAutoBackupHistorySnapshot(
    val versions: Set<String>,
    val skipped: Map<String, CloudAutoBackupIssue>,
) {
    val verifiedCount: Int get() = versions.size - skipped.size
    val skippedCount: Int get() = skipped.size
}

internal class CloudAutoBackupHistory(
    context: Context,
    databaseName: String = "cloud-auto-backup-history.db",
) : SQLiteOpenHelper(context.applicationContext, databaseName, null, 2) {
    override fun onCreate(database: SQLiteDatabase) {
        database.execSQL(
            """CREATE TABLE processed (
                lease TEXT NOT NULL,
                version TEXT NOT NULL,
                verified INTEGER NOT NULL,
                reason TEXT,
                PRIMARY KEY (lease, version)
            ) WITHOUT ROWID""",
        )
    }

    override fun onUpgrade(database: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) database.execSQL("ALTER TABLE processed ADD COLUMN reason TEXT")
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
        val skipped = mutableMapOf<String, CloudAutoBackupIssue>()
        readableDatabase.rawQuery(
            "SELECT version, verified, reason FROM processed WHERE lease = ?", arrayOf(lease),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val version = cursor.getString(0)
                versions += version
                if (cursor.getInt(1) == 0) {
                    val reason = cursor.getString(2)
                    skipped[version] = CloudAutoBackupIssue.entries.firstOrNull { it.name == reason }
                        ?: CloudAutoBackupIssue.PREVIOUSLY_SKIPPED
                }
            }
        }
        return CloudAutoBackupHistorySnapshot(versions, skipped)
    }

    fun record(
        lease: String,
        version: String,
        verified: Boolean,
        reason: CloudAutoBackupIssue? = null,
    ): Boolean =
        writableDatabase.insertWithOnConflict(
            "processed",
            null,
            ContentValues().apply {
                put("lease", lease)
                put("version", version)
                put("verified", if (verified) 1 else 0)
                if (!verified) put("reason", reason?.name)
            },
            SQLiteDatabase.CONFLICT_IGNORE,
        ) != -1L

    // Explicit manual backup can also confirm a previously skipped version.
    fun confirmManual(lease: String, version: String) {
        if (!record(lease, version, verified = true)) {
            writableDatabase.update(
                "processed",
                ContentValues().apply {
                    put("verified", 1)
                    putNull("reason")
                },
                "lease = ? AND version = ? AND verified = 0",
                arrayOf(lease, version),
            )
        }
    }

    fun forget(lease: String) {
        writableDatabase.delete("processed", "lease = ?", arrayOf(lease))
    }

}
