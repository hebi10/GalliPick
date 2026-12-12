package com.hebi.gallipick.data.cloud

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CloudAutoBackupHistoryTest {
    @Test
    fun legacyFullHistoryImportsOnceAndNewReceiptsSurviveReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "cloud-auto-backup-test-${UUID.randomUUID()}.db"
        val verified = (1..511).map { "legacy-$it" }.toSet()
        val skipped = setOf("legacy-512", "legacy-1")
        try {
            CloudAutoBackupHistory(context, name).use { history ->
                history.importLegacy("old-lease", verified, skipped)
                assertEquals(512, history.snapshot("old-lease").versions.size)
                assertTrue(history.record("old-lease", "new-file", verified = true))
                assertTrue(history.record("other-lease", "other-file", verified = true))
            }

            CloudAutoBackupHistory(context, name).use { history ->
                history.importLegacy("old-lease", verified, skipped)
                assertFalse(history.record("old-lease", "new-file", verified = false))
                val snapshot = history.snapshot("old-lease")
                assertEquals(513, snapshot.versions.size)
                assertEquals(512, snapshot.verifiedCount)
                assertEquals(1, snapshot.skippedCount)
                history.forget("old-lease")
                assertTrue(history.snapshot("old-lease").versions.isEmpty())
                assertEquals(setOf("other-file"), history.snapshot("other-lease").versions)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun upgradingPreservesUnknownSkipsAndManualVerificationOnlyResolvesItsOwnLease() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "cloud-auto-backup-test-${UUID.randomUUID()}.db"
        try {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { database ->
                database.execSQL("""CREATE TABLE processed (
                    lease TEXT NOT NULL, version TEXT NOT NULL, verified INTEGER NOT NULL,
                    PRIMARY KEY (lease, version)
                ) WITHOUT ROWID""")
                database.execSQL("INSERT INTO processed VALUES ('lease', 'old', 0), ('lease', 'done', 1)")
                database.version = 1
            }
            CloudAutoBackupHistory(context, name).use { history ->
                val migrated = history.snapshot("lease")
                assertEquals(1, migrated.verifiedCount)
                assertEquals(mapOf("old" to CloudAutoBackupIssue.PREVIOUSLY_SKIPPED), migrated.skipped)
                history.record("lease", "failed", verified = false, reason = CloudAutoBackupIssue.READ_FAILED)
                history.confirmManual("other-lease", "failed")
            }
            CloudAutoBackupHistory(context, name).use { history ->
                assertEquals(CloudAutoBackupIssue.READ_FAILED, history.snapshot("lease").skipped["failed"])
                history.confirmManual("lease", "failed")
                history.confirmManual("lease", "failed")
                history.confirmManual("lease", "large")
                val resolved = history.snapshot("lease")
                assertEquals(3, resolved.verifiedCount)
                assertEquals(setOf("old"), resolved.skipped.keys)
                assertEquals(setOf("failed"), history.snapshot("other-lease").versions)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
