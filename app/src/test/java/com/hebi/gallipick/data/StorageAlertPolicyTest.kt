package com.hebi.gallipick.data

import org.junit.Assert.assertEquals
import org.junit.Test

class StorageAlertPolicyTest {
    @Test fun noPermissionNoOptInOrUnknownMeasurementNeverPosts() {
        for (limit in listOf(0, -1, 4, Int.MAX_VALUE)) {
            assertEquals(StorageAlertAction.NONE, storageAlertAction(limit, 0, true, false))
        }
        assertEquals(StorageAlertAction.NONE, storageAlertAction(5, 0, false, false))
        assertEquals(StorageAlertAction.NONE, storageAlertAction(5, -1, true, true))
    }

    @Test fun sendOnceBelowLimitAndRearmOnlyAfterRecovery() {
        for (limit in listOf(1, 3, 5, 10)) {
            val threshold = limit.toLong() shl 30
            assertEquals(StorageAlertAction.NONE, storageAlertAction(limit, threshold, true, false))
            assertEquals(StorageAlertAction.POST, storageAlertAction(limit, threshold - 1, true, false))
            assertEquals(StorageAlertAction.NONE, storageAlertAction(limit, 0, true, true))
            assertEquals(StorageAlertAction.RESET, storageAlertAction(limit, threshold, true, true))
            assertEquals(StorageAlertAction.POST, storageAlertAction(limit, 0, true, false))
        }
    }
}
