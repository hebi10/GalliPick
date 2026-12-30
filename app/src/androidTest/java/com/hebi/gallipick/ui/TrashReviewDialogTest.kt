package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrashReviewDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun previewsBothPhotosInOneGroupWithoutSwitchingTabsOrRequestingAMove() {
        var proceeded = 0
        val moving = item(1, "move.jpg").copy(kind = MediaKind.PHOTO, mimeType = "image/jpeg")
        val kept = item(2, "keep.jpg").copy(kind = MediaKind.PHOTO, mimeType = "image/jpeg")
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.requiredSize(320.dp, 580.dp)) {
                    TrashReviewContent(listOf(moving), listOf(kept), false, 0, {}, { proceeded++ })
                }
            }
        } }
        compose.onNodeWithText("사진 1장을 휴지통으로 옮길까요?").assertIsDisplayed()
        compose.onNodeWithText("1 KB · 1장 남김").assertIsDisplayed()
        compose.onNodeWithText("제외 0개", substring = true).assertDoesNotExist()
        compose.onNodeWithText("남길 파일 · 유지").assertIsDisplayed()
        compose.onNodeWithText("keep.jpg").assertIsDisplayed()
        compose.onNodeWithText("휴지통 이동 대상").assertIsDisplayed()
        compose.onNodeWithText("move.jpg").assertIsDisplayed()
        compose.onNodeWithText("남김 1개").assertDoesNotExist()
        assertEquals(0, proceeded)
    }

    @Test fun separatesMovingFilesFromConfirmedKeptCopiesWithoutStartingAMove() {
        var proceeded = 0
        compose.setContent { GalliPickTheme(AppThemeMode.DARK) { Surface {
            TrashReviewContent(
                listOf(item(1, "move.mp4"), item(3, "move2.mp4")),
                listOf(item(2, "keep.mp4"), item(4, "keep2.mp4")),
                false, 1, {}, { proceeded++ }, groupCount = 3,
            )
        } } }
        compose.onNodeWithText("move.mp4").assertIsDisplayed()
        compose.onNodeWithText("keep.mp4").assertDoesNotExist()
        compose.onNodeWithText("검토한 묶음 3개").assertIsDisplayed()
        compose.onNodeWithText("파일 2개를 휴지통으로 옮길까요?").assertIsDisplayed()
        compose.onNodeWithText("변경되었거나 보호된 1개는 제외했어요.").assertIsDisplayed()
        compose.onNodeWithText("이동 2개").assertIsDisplayed()
        compose.onNodeWithText("남김 2개").performClick()
        compose.onNodeWithText("keep.mp4").assertIsDisplayed()
        compose.onNodeWithText("move.mp4").assertDoesNotExist()
        assertEquals(0, proceeded)
        compose.onNodeWithText("휴지통 이동 요청").performClick()
        assertEquals(1, proceeded)
    }

    @Test fun shortLargeTextKeepsCancelAndSystemConfirmationReachable() {
        compose.setContent { GalliPickTheme { CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f)) {
            Box(Modifier.requiredSize(320.dp, 280.dp)) { TrashReviewContent(listOf(item(1, "move.mp4")), listOf(item(2, "keep.mp4")), false, 2, {}, {}) }
        } } }
        compose.onNodeWithText("돌아가기").assertIsDisplayed()
        compose.onNodeWithText("휴지통 이동 요청").assertIsDisplayed()
        compose.onNodeWithContentDescription("이동할 파일 확인 목록").performScrollToNode(hasText("keep.mp4"))
        compose.onNodeWithText("keep.mp4").assertIsDisplayed()
        compose.onNodeWithContentDescription("이동할 파일 확인 목록").performScrollToNode(hasText("move.mp4"))
        compose.onNodeWithText("move.mp4").assertIsDisplayed()
    }

    @Test fun removingOneCopyUpdatesTheTargetAndBytesWithoutMovingAnything() {
        val moving = mutableStateOf(listOf(item(1, "move1.mp4"), item(2, "move2.mp4")))
        compose.setContent { GalliPickTheme {
            TrashReviewContent(moving.value, listOf(item(3, "keep.mp4")), false, 0, {}, { error("Unexpected request") },
                onRemove = { uri -> moving.value = moving.value.filterNot { it.uri == uri } })
        } }
        compose.onNodeWithText("2 KB · 1개 남김").assertExists()
        compose.onNodeWithContentDescription("Movies · move1.mp4 이동 목록에서 빼기").performScrollTo().performClick()
        compose.onNodeWithText("파일 1개를 휴지통으로 옮길까요?").assertExists()
        compose.onNodeWithText("1 KB · 1개 남김").assertExists()
        compose.onNodeWithText("move1.mp4").assertDoesNotExist()
        compose.onNodeWithContentDescription("이동할 파일 확인 목록").performScrollToNode(hasText("keep.mp4"))
        compose.onNodeWithText("keep.mp4").assertIsDisplayed()
    }

    @Test fun removingOnlyTheLastItemHidesTheAndroidRequestAndKeepsTheWayBack() {
        val moving = mutableStateOf(listOf(item(1, "clip.mp4")))
        var requests = 0
        var backs = 0
        compose.setContent { GalliPickTheme {
            TrashReviewContent(moving.value, emptyList(), false, 0, { backs++ }, { requests++ },
                onRemove = { uri -> moving.value = moving.value.filterNot { it.uri == uri } })
        } }
        compose.onNodeWithContentDescription("Movies · clip.mp4 이동 목록에서 빼기")
            .performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("휴지통 이동 요청").assertDoesNotExist()
        compose.onNodeWithText("이동할 파일이 없어요.").assertIsDisplayed()
        compose.onNodeWithText("돌아가기").performClick()
        compose.runOnIdle {
            assertEquals(1, backs)
            assertEquals(0, requests)
            assertEquals(emptyList<MediaItem>(), moving.value)
        }
    }

    @Test fun aRestoreDoesNotShowCandidateRemovalOrIssueAnEmptyRequest() {
        val moving = mutableStateOf(listOf(item(1, "clip.mp4")))
        compose.setContent { GalliPickTheme {
            TrashReviewContent(moving.value, emptyList(), true, 0, {}, { error("Unexpected request") },
                onRemove = { error("Unexpected exclusion") })
        } }
        compose.onNodeWithContentDescription("이동 목록에서 빼기", substring = true).assertDoesNotExist()
        compose.onNodeWithText("복원 요청").assertIsDisplayed()
        compose.runOnIdle { moving.value = emptyList() }
        compose.onNodeWithText("복원 요청").assertDoesNotExist()
    }

    private fun item(id: Long, name: String) = MediaItem("content://fixture/$id", id, "external", name, MediaKind.VIDEO,
        "video/mp4", "Movies/", 1024, 1920, 1080, 30_000, 10, 10, 10)
}
