package com.hebi.gallipick.ui

import com.hebi.gallipick.data.cloud.CloudBackupResult.*
import org.junit.Assert.*
import org.junit.Test

class BackupProgressTest {
    @Test fun noSpaceSuggestionUntilEveryFileIsVerified() {
        val partial = backupProgress(5, listOf(VERIFIED, VERIFICATION_PENDING, QUOTA_REACHED, NETWORK_ERROR))
        assertEquals(BackupProgressSummary(1, 1, 2, 1), partial)
        assertFalse(partial.allVerified)
        assertFalse(backupProgress(0, emptyList()).allVerified)
        assertFalse(backupProgress(2, listOf(VERIFIED)).allVerified)
        assertTrue(backupProgress(2, listOf(VERIFIED, VERIFIED)).allVerified)
    }
}
