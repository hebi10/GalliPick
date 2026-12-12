package com.hebi.gallipick.data.cloud

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CloudRequestLimitDeviceTest {
    @Test
    fun parsesCallableDetailsBeforeTheSharedHttpStatus() {
        val limited = readFailure("""{"reason":"REQUEST_LIMIT","retryAtMs":1800003600000}""")
        assertEquals(CloudBackupResult.RATE_LIMITED, limited.result)
        assertEquals(1_800_003_600_000L, limited.retryAtMs)
        val quota = readFailure("""{"reason":"STORAGE_QUOTA"}""")
        assertEquals(CloudBackupResult.QUOTA_REACHED, quota.result)
        assertNull(quota.retryAtMs)
    }

    private fun readFailure(details: String): CloudBackupException {
        val body = """{"error":{"status":"RESOURCE_EXHAUSTED","details":$details}}"""
        return assertThrows(CloudBackupException::class.java) {
            readCloudBackupCallableResult(429, 1024, { body.byteInputStream() }, {})
        }
    }
}
