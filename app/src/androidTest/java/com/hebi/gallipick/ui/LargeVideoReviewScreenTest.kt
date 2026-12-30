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

    @Test fun failedRankingRetriesLocallyWithoutRefreshingTheCatalogOrShowingAnEmptyResult() {
        var attempts = 0
        val items = object : List<MediaItem> by emptyList<MediaItem>() {
            override fun iterator(): Iterator<MediaItem> {
                attempts++
                if (attempts == 1) error("Ranking failed")
                return emptyList<MediaItem>().iterator()
            }
        }
        val state = AppUiState(access = MediaAccess.FULL, catalogReady = true, items = items)
        compose.setContent {
            GalliPickTheme {
                LargeVideoReviewScreen(state, {}, {}, {}, CatalogRecovery(retry = { error("Unexpected refresh") }))
            }
        }
        val failure = "검토할 동영상을 추리지 못했습니다."
        val empty = "접근 가능한 동영상 중 검토할 파일이 없습니다."
        compose.waitUntil(10_000) { compose.onAllNodesWithText(failure).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(empty).assertDoesNotExist()
        compose.onNodeWithText("동영상 목록을 불러오지 못했습니다.").assertDoesNotExist()
        compose.onNodeWithText("다시 시도").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(empty).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(failure).assertDoesNotExist()
        compose.onNodeWithText("다시 시도").assertDoesNotExist()
        compose.runOnIdle { assertEquals(2, attempts) }
    }

    @Test fun reviewNotesSurviveReopeningButCannotAuthorizeAChangedOrInaccessibleFile() {
        val video = MediaItem(
            "content://fixture/${UUID.randomUUID()}", 8, "external_primary", "clip.mp4", MediaKind.VIDEO,
            "video/mp4", "Movies/", 8_388_608, 1920, 1080, 10_000, 0, 0, 1, volumeVersion = "first",
        )
        val initial = AppUiState(access = MediaAccess.PARTIAL, catalogReady = true, items = listOf(video))
        val state = mutableStateOf(initial)
        val visible = mutableStateOf(true)
        var reviewed = emptyList<MediaItem>()
        var exits = 0
        compose.setContent {
            GalliPickTheme {
                if (visible.value) LargeVideoReviewScreen(state.value, { exits++ }, { reviewed = it }, {},
                    onAddCandidate = { file -> state.value = initial.copy(selected = setOf(file.uri)) },
                    onRemoveCandidate = { state.value = initial })
            }
        }
        fun awaitText(text: String) = compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        awaitText("장면을 불러오지 못했어요")
        compose.onNodeWithText("영상 세 장면 보기").assertIsDisplayed()
        compose.onNodeWithText("큰 영상 보기").assertDoesNotExist()
        compose.onNodeWithText("허용한 항목 중 용량 상위 1개", substring = true).assertExists()
        compose.onNodeWithText("이동 후보를 지정해 주세요").assertDoesNotExist()
        compose.onNodeWithText("이동 후보 ", substring = true).assertDoesNotExist()
        compose.onNodeWithText("이 영상 남기기").performScrollTo().performClick()
        compose.onNodeWithText("오늘은 여기까지").assertIsDisplayed().assertIsEnabled()
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        compose.runOnIdle { visible.value = true }
        awaitText("남김 해제")
        compose.onNodeWithText("남김 해제").performScrollTo().performClick()
        compose.onNodeWithContentDescription("clip.mp4 이동 후보").performScrollTo().performClick()
        awaitText("이동 후보 1개 확인")
        compose.runOnIdle {
            assertTrue(reviewed.isEmpty())
            visible.value = false
            state.value = initial
        }
        compose.waitForIdle()
        compose.runOnIdle { visible.value = true }
        awaitText("정리 후보에 담기")
        compose.onNodeWithText("이동 후보를 지정해 주세요").assertDoesNotExist()
        compose.onNodeWithText("이동 후보 ", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("clip.mp4 이동 후보").performScrollTo().performClick()
        awaitText("이동 후보 1개 확인")
        compose.runOnIdle { assertTrue(reviewed.isEmpty()) }
        compose.onNodeWithText("이동 후보 1개 확인", substring = true).performClick()
        compose.runOnIdle {
            assertEquals(listOf(video), reviewed)
            state.value = initial.copy(items = listOf(video.copy(generationModified = 2)))
        }
        awaitText("정리 후보에 담기")
        compose.onNodeWithText("이동 후보를 지정해 주세요").assertDoesNotExist()
        compose.onNodeWithText("이동 후보 ", substring = true).assertDoesNotExist()
        compose.onNodeWithText("보류").performScrollTo().performClick()
        compose.onNodeWithText("오늘은 여기까지").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, exits)
            assertEquals(listOf(video), reviewed)
            state.value = initial.copy(access = MediaAccess.NONE)
        }
        compose.onNodeWithText("동영상 접근 권한이 필요합니다.").assertExists()
        compose.onNodeWithText("clip.mp4").assertDoesNotExist()
    }
}
