package com.hebi.gallipick.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SwipeCleanupScreenTest {
    @get:Rule val compose = createComposeRule()

    private val files = (1L..3L).map { id ->
        MediaItem("content://fixture/$id", id, "external_primary", "$id.jpg", MediaKind.PHOTO,
            "image/jpeg", "DCIM/", 1024, 1200, 800, 0, 1, 2, 3, volumeVersion = "first")
    }

    @Test fun swipesAndButtonsRequireAnExplicitCartActionAndUndoSurvivesRecreation() {
        val added = mutableListOf<MediaItem>()
        val undone = mutableListOf<MediaItem>()
        val restoration = StateRestorationTester(compose)
        restoration.setContent { GalliPickTheme {
            SwipeCleanupScreen(files, {}, { added.add(it) }, { undone.add(it) }, {}, {})
        } }
        val card = compose.onNodeWithTag("swipe-cleanup-preview")
        card.performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(listOf(files.first()), added) }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("2.jpg").assertExists()
        compose.onNodeWithText("되돌리기").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(files.first()), undone) }
        compose.onNodeWithText("1.jpg").assertExists()
        card.performTouchInput { swipeRight() }
        compose.onNodeWithText("2.jpg").assertExists()
        compose.onNodeWithText("검토 1 / 3개 · 보류 0개").assertExists()
        card.performTouchInput { swipeUp() }
        compose.onNodeWithText("3.jpg").assertExists()
        compose.onNodeWithText("검토 2 / 3개 · 보류 1개").assertExists()
        compose.onNodeWithText("남김").performScrollTo().performClick()
        compose.onNodeWithText("검토를 마쳤습니다").assertExists()
        compose.onNodeWithText("검토 3 / 3개 · 보류 1개").assertExists()
        compose.onNodeWithText("보류한 파일 다시 보기").performScrollTo().performClick()
        compose.onNodeWithText("2.jpg").assertExists()
        compose.onNodeWithText("검토 0 / 1개", substring = true).assertExists()
        compose.runOnIdle { assertEquals(listOf(files.first()), added) }
    }

    @Test fun consecutiveSwipesActOnTheVisiblePhotoAndUndoOnlyTheLastOne() {
        val added = mutableListOf<MediaItem>()
        val undone = mutableListOf<MediaItem>()
        compose.setContent { GalliPickTheme {
            SwipeCleanupScreen(files, {}, { added.add(it) }, { undone.add(it) }, {}, {})
        } }
        val card = compose.onNodeWithTag("swipe-cleanup-preview")
        card.performTouchInput { swipeRight() }
        compose.onNodeWithText("2.jpg").assertExists()
        card.performTouchInput { swipeLeft() }
        compose.onNodeWithText("3.jpg").assertExists()
        card.performTouchInput { swipeLeft() }
        compose.onNodeWithText("검토를 마쳤습니다").assertExists()
        compose.onNodeWithText("되돌리기").performScrollTo().performClick()
        compose.onNodeWithText("3.jpg").assertExists()
        compose.runOnIdle {
            assertEquals(files.drop(1), added)
            assertEquals(listOf(files.last()), undone)
        }
    }

    @Test fun deferredButtonUndoAndRepeatKeepOnlyCurrentVersionsAfterRecreation() {
        val current = mutableStateOf(files)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { GalliPickTheme {
            SwipeCleanupScreen(current.value, {}, { fail("unexpected cart add") }, { fail("unexpected cart undo") }, {}, {})
        } }
        fun tap(label: String) = compose.onNodeWithText(label).performScrollTo().performClick()
        tap("보류")
        tap("되돌리기")
        compose.onNodeWithText("검토 0 / 3개 · 보류 0개").assertExists()
        tap("보류")
        tap("보류")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("검토 2 / 3개 · 보류 2개").assertExists()
        tap("남김")
        compose.runOnIdle { current.value = listOf(files.first().copy(generationModified = 12)) + files.drop(1) }
        tap("보류한 파일 다시 보기")
        compose.onNodeWithText("2.jpg").assertExists()
        compose.onNodeWithText("검토 0 / 1개 · 보류 0개").assertExists()
        tap("남김")
        compose.onNodeWithText("검토를 마쳤습니다").assertExists()
        compose.onNodeWithText("보류한 파일 다시 보기").assertDoesNotExist()
    }

    @Test fun aReplacedFileCannotUndoAFormerVersionAndFullCartBlocksLeftSwipe() {
        val current = mutableStateOf(files)
        val remaining = mutableStateOf(1)
        var adds = 0
        compose.setContent { GalliPickTheme {
            SwipeCleanupScreen(current.value, {}, { adds++ }, { fail("stale undo") }, {}, {}, remaining.value)
        } }
        compose.onNodeWithText("후보").performScrollTo().performClick()
        compose.runOnIdle {
            remaining.value = 0
            current.value = listOf(files.first().copy(generationModified = 4)) + files.drop(1)
        }
        compose.onNodeWithText("되돌리기").assertIsNotEnabled()
        compose.onNodeWithText("후보").assertIsNotEnabled()
        compose.onNodeWithTag("swipe-cleanup-preview").performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(1, adds) }
    }
    @Test fun undoInTheSecondRoundRestoresTheOriginalHold() {
        val session = SwipeReviewSession("fixture")
        val photo = files.first()
        session.record(photo, SwipeChoice.DEFER)
        session.repeatDeferred()
        session.record(photo, SwipeChoice.KEEP)
        session.undo(photo)
        assertEquals(1, session.count)
        val saved = session.changes(files).single()
        assertEquals(com.hebi.gallipick.domain.PhotoReviewDecision.DEFER, saved.choices[photo.uri])
        assertTrue(saved.include.isEmpty())
    }

    @Test fun nothingIsAddedBeforeExplicitSaveAndBackCanDiscard() {
        var saves = 0
        var left = false
        compose.setContent { GalliPickTheme {
            SwipeCleanupScreen(files, { left = true }, { fail("eager add") }, {}, {}, {},
                onApply = { changes, _ ->
                    assertEquals(1, changes.size)
                    assertEquals(setOf(files.first().uri), changes.single().include)
                    saves++
                })
        } }
        compose.onNodeWithText("후보").performScrollTo().performClick()
        compose.onNodeWithContentDescription("정리로 돌아가기").performClick()
        compose.onNodeWithText("이번 선택을 검토함에 남길까요?").assertExists()
        compose.onNodeWithText("계속 고르기").performClick()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(false, left) }
        compose.onNodeWithText("검토함에 반영").performScrollTo().performClick()
        compose.onNodeWithText("저장하고 마치기").performClick()
        compose.runOnIdle { assertEquals(1, saves) }
    }
}
