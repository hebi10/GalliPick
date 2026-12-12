package com.hebi.gallipick.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.data.cloud.CloudOriginal
import com.hebi.gallipick.data.cloud.CloudRestoreDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VaultExportDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun noDefaultLocationAndChoosingAnotherFolderRequiresConsentAgain() {
        val original = CloudOriginal("fixture", "fixture.mp4", "video/mp4", 300L * 1024 * 1024, "fixture", 1L)
        var exports = 0
        var finished = false
        compose.setContent {
            GalliPickTheme {
                VaultExportDialog(
                    original,
                    onDismiss = { error("unexpected dismissal") },
                    onExport = { password, destination, accepted ->
                        assertEquals("예시 비밀번호 하나", password)
                        assertEquals(CloudRestoreDestination.DOWNLOADS, destination)
                        assertTrue(accepted)
                        exports++
                    },
                    onFinish = { _, saved -> finished = saved },
                )
            }
        }

        val save = compose.onNodeWithText("공개 사본 저장")
        val consent = compose.onNodeWithText("선택한 위치에 공개 사본을 저장하는 데 동의합니다.")
        save.assertIsNotEnabled()
        consent.assertIsNotEnabled()
        compose.onNodeWithText("갤러리 · Movies/GalliPick/").performScrollTo().performClick()
        consent.performScrollTo().performClick()
        save.assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("예시 비밀번호 하나")
        save.assertIsEnabled()
        compose.onNodeWithText("다운로드 · Download/GalliPick/").performScrollTo().performClick()
        save.assertIsNotEnabled()
        consent.performScrollTo().performClick()
        save.performClick()
        compose.runOnIdle {
            assertEquals(1, exports)
            assertTrue(finished)
        }
    }
}
