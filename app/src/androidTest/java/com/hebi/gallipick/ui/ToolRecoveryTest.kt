package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ToolRecoveryTest {
    @get:Rule val compose = createComposeRule()

    @Test fun errorLight() = recoverVideoCatalog(dark = false)
    @Test fun errorDark() = recoverVideoCatalog(dark = true)

    private fun recoverVideoCatalog(dark: Boolean) {
        val video = MediaItem(
            "content://fixture/recovery", 9, "external_primary", "recovered.mp4", MediaKind.VIDEO,
            "video/mp4", "Movies/", 8_388_608, 1920, 1080, 10_000, 0, 0, 1,
        )
        val ready = AppUiState(access = MediaAccess.PARTIAL, catalogReady = true)
        val populated = ready.copy(items = listOf(video))
        val failed = populated.copy(catalogError = "provider-error")
        val state = mutableStateOf(failed)
        val empty = "접근 가능한 동영상 중 검토할 파일이 없습니다."
        val loading = "동영상을 확인하고 있습니다."
        val error = "동영상 목록을 불러오지 못했습니다."
        var retries = 0
        val recovery = CatalogRecovery(retry = { retries++ })
        compose.setContent {
            GalliPickTheme(if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT) {
                Surface(Modifier.fillMaxSize(), color = AppBackground) {
                    AppViewport {
                        LargeVideoReviewScreen(state.value, {}, {}, {}, recovery)
                    }
                }
            }
        }
        compose.onNodeWithText(error).assertIsDisplayed()
        compose.onNodeWithText("provider-error").assertDoesNotExist()
        compose.onNodeWithText(video.displayName).assertDoesNotExist()
        compose.onNodeWithText(empty).assertDoesNotExist()
        compose.onNodeWithText("사진·동영상 선택").assertDoesNotExist()
        val retry = compose.onNodeWithText("다시 시도").assertIsDisplayed().assertIsEnabled()
        compose.captureDesignEvidence("06-error", dark)

        // Both clicks reach the same handler before Compose can disable the button.
        retry.performSemanticsAction(SemanticsActions.OnClick) { click ->
            click()
            click()
        }
        retry.assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(1, retries)
            state.value = failed.copy(loading = true)
        }
        compose.onNodeWithText(loading).assertIsDisplayed()
        compose.onNodeWithText(error).assertDoesNotExist()
        compose.onNodeWithText(video.displayName).assertDoesNotExist()
        compose.onNodeWithText(empty).assertDoesNotExist()
        retry.assertDoesNotExist()
        compose.runOnIdle { state.value = failed }
        retry.assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(2, retries)
            state.value = ready
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(empty).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(empty).assertIsDisplayed()
        compose.onNodeWithText(loading).assertDoesNotExist()
        compose.onNodeWithText(error).assertDoesNotExist()
        retry.assertDoesNotExist()
        compose.runOnIdle { state.value = populated }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(video.displayName).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(empty).assertDoesNotExist()
        compose.onNodeWithText(loading).assertDoesNotExist()
        compose.onNodeWithText(error).assertDoesNotExist()
        retry.assertDoesNotExist()
        compose.runOnIdle { assertEquals(2, retries) }
        compose.onNodeWithText("이동 후보를 지정해 주세요").assertDoesNotExist()
        compose.onNodeWithText("정리 후보에 담기").assertIsEnabled()
        compose.runOnIdle { state.value = populated.copy(access = MediaAccess.NONE) }
        compose.onNodeWithText(video.displayName).assertDoesNotExist()
        compose.onNodeWithText("동영상 접근 권한이 필요합니다.").assertIsDisplayed()
    }

    @Test fun accessTakesPriorityAndUsesOnlyTheAvailableRecoveryAction() {
        val state = AppUiState(access = MediaAccess.NONE, loading = true, catalogError = "provider-error")
        var requests = 0
        var settings = 0
        var backs = 0
        val recovery = mutableStateOf(CatalogRecovery(request = { requests++ }))
        compose.setContent {
            GalliPickTheme {
                LargeVideoReviewScreen(state, { backs++ }, {}, {}, recovery.value)
            }
        }
        compose.onNodeWithText("동영상 접근 권한이 필요합니다.").assertIsDisplayed()
        compose.onNodeWithText("다시 시도").assertDoesNotExist()
        compose.onNodeWithText("앱 권한 설정").assertDoesNotExist()
        compose.onNodeWithText("사진·동영상 선택").performClick()
        compose.runOnIdle { recovery.value = recovery.value.copy(settings = { settings++ }) }
        compose.onNodeWithText("사진·동영상 선택").assertDoesNotExist()
        compose.onNodeWithText("앱 권한 설정").performClick()
        compose.onNodeWithContentDescription("정리로 돌아가기").performClick()
        compose.runOnIdle {
            assertEquals(1, requests)
            assertEquals(1, settings)
            assertEquals(1, backs)
        }
    }
}
