package com.hebi.gallipick.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.data.cloud.CLOUD_BACKUP_MAX_BYTES
import com.hebi.gallipick.data.cloud.CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES
import com.hebi.gallipick.data.cloud.CloudAutoBackupExclusion
import com.hebi.gallipick.data.cloud.CloudAutoBackupIssue
import com.hebi.gallipick.data.cloud.CloudBackupAccess
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CloudAutoBackupReportTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val large = CloudAutoBackupExclusion(
        MediaItem(
            uri = "content://media/external_primary/video/media/12", id = 12,
            volume = "external_primary", displayName = "holiday.mp4", kind = MediaKind.VIDEO,
            mimeType = "video/mp4", relativePath = "DCIM/Camera/", sizeBytes = CLOUD_BACKUP_MAX_BYTES + 1,
            width = 1920, height = 1080, durationMs = 15000, dateTakenMs = 1, dateAddedMs = 1,
            dateModifiedMs = 1, volumeVersion = "current",
        ),
        CloudAutoBackupIssue.TOO_LARGE,
    )
    private val access = CloudBackupAccess(CloudBackupNamespace.PRODUCTION, CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES,
        uploadExpiryMillis = Long.MAX_VALUE)

    @Test
    fun reviewIsExplicitAndSelectsOnlyTheDisplayedOriginal() {
        val reviewed = mutableListOf<CloudAutoBackupExclusion>()
        compose.setContent {
            GalliPickTheme {
                CloudAutoBackupExclusionDialog(listOf(large), access, true, {}, { reviewed += it })
            }
        }
        compose.onNodeWithText("holiday.mp4").assertIsDisplayed()
        compose.onNodeWithText("자동 백업 크기 초과", substring = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, reviewed.size) }
        compose.onNodeWithText("수동 보관 검토").performClick()
        compose.runOnIdle { assertEquals(listOf(large), reviewed) }
    }

    @Test
    fun ongoingTransferPreventsAnotherManualStart() {
        val failed = large.copy(item = large.item.copy(sizeBytes = 2048L), reason = CloudAutoBackupIssue.READ_FAILED)
        compose.setContent {
            GalliPickTheme {
                CloudAutoBackupExclusionDialog(listOf(failed), access, false, {}, { error("Already uploading") })
            }
        }
        compose.onNodeWithText("원본 읽기 실패", substring = true).assertIsDisplayed()
        compose.onNodeWithText("수동 보관 검토").assertIsNotEnabled()
    }
}
