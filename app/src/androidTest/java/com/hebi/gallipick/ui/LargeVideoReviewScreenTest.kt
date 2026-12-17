package com.hebi.gallipick.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LargeVideoReviewScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun reviewNotesSurviveReopeningButCannotAuthorizeAChangedOrInaccessibleFile() {
        val video = MediaItem(
            "content://fixture/${UUID.randomUUID()}", 8, "external_primary", "clip.mp4", MediaKind.VIDEO,
            "video/mp4", "Movies/", 8_388_608, 1920, 1080, 10_000, 0, 0, 1, volumeVersion = "first",
        )
        val initial = AppUiState(access = MediaAccess.PARTIAL, catalogReady = true, items = listOf(video))
        val state = mutableStateOf(initial)
        val visible = mutableStateOf(true)
        var reviewed = emptyList<MediaItem>()
        compose.setContent {
            GalliPickTheme {
                if (visible.value) LargeVideoReviewScreen(state.value, {}, { reviewed = it }, {})
            }
        }
        fun awaitText(text: String) = compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        awaitText("구간 미리보기 없음")
        compose.onNodeWithText("허용한 항목 중 용량 상위 1개", substring = true).assertExists()
        compose.onNodeWithText("이동 후보를 지정해 주세요").assertIsNotEnabled()
        compose.onNodeWithContentDescription("clip.mp4 이동 후보").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(reviewed.isEmpty()); visible.value = false }
        compose.waitForIdle()
        compose.runOnIdle { visible.value = true }
        awaitText("이동 후보 1개 확인")
        compose.runOnIdle { assertTrue(reviewed.isEmpty()) }
        compose.onNodeWithText("이동 후보 1개 확인", substring = true).performClick()
        compose.runOnIdle {
            assertEquals(listOf(video), reviewed)
            state.value = initial.copy(items = listOf(video.copy(generationModified = 2)))
        }
        awaitText("이동 후보를 지정해 주세요")
        compose.onNodeWithText("이동 후보를 지정해 주세요").assertIsNotEnabled()
        compose.runOnIdle { state.value = initial.copy(access = MediaAccess.NONE) }
        compose.onNodeWithText("동영상 접근 권한이 필요합니다.").assertExists()
        compose.onNodeWithText("clip.mp4").assertDoesNotExist()
    }
}
