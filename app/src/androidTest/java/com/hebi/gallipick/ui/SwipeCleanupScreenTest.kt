package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.PhotoReviewDecision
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
        compose.onNodeWithContentDescription("2.jpg 미리보기").assertExists()
        compose.onNodeWithText("되돌리기").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(files.first()), undone) }
        compose.onNodeWithContentDescription("1.jpg 미리보기").assertExists()
        card.performTouchInput { swipeRight() }
        compose.onNodeWithContentDescription("2.jpg 미리보기").assertExists()
        compose.onNodeWithText("1장 결정 · 보류 0장").assertExists()
        card.performTouchInput { swipeUp() }
        compose.onNodeWithContentDescription("3.jpg 미리보기").assertExists()
        compose.onNodeWithText("2장 결정 · 보류 1장").assertExists()
        compose.onNodeWithText("남김").assertIsDisplayed().performClick()
        compose.onNodeWithText("검토를 마쳤습니다").assertExists()
        compose.onNodeWithText("3장 결정 · 보류 1장").assertExists()
        compose.onNodeWithText("보류한 파일 다시 보기").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("2.jpg 미리보기").assertExists()
        compose.onNodeWithText("재검토 1장 · 현재 보류 1장").assertExists()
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
        compose.onNodeWithContentDescription("2.jpg 미리보기").assertExists()
        card.performTouchInput { swipeLeft() }
        compose.onNodeWithContentDescription("3.jpg 미리보기").assertExists()
        card.performTouchInput { swipeLeft() }
        compose.onNodeWithText("검토를 마쳤습니다").assertExists()
        compose.onNodeWithText("되돌리기").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("3.jpg 미리보기").assertExists()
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
        fun tap(label: String) = compose.onNodeWithText(label).assertIsDisplayed().performClick()
        tap("보류")
        tap("되돌리기")
        compose.onNodeWithText("0장 결정 · 보류 0장").assertExists()
        tap("보류")
        tap("보류")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("2장 결정 · 보류 2장").assertExists()
        tap("남김")
        compose.runOnIdle { current.value = listOf(files.first().copy(generationModified = 12)) + files.drop(1) }
        tap("보류한 파일 다시 보기")
        compose.onNodeWithContentDescription("2.jpg 미리보기").assertExists()
        compose.onNodeWithText("재검토 1장 · 현재 보류 1장").assertExists()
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
        compose.onNodeWithText("후보").assertIsDisplayed().performClick()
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
        assertEquals(PhotoReviewDecision.DEFER, saved.choices[photo.uri])
        assertTrue(saved.include.isEmpty())
    }

    @Test fun largeTextKeepsControlsVisibleAndRepeatMatchesTheActualSave() {
        var saved: List<PhotoReviewDecision>? = null
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f, 1.6f)) {
                    Surface(Modifier.requiredSize(320.dp, 600.dp)) {
                        SwipeCleanupScreen(files, {}, { fail("early add") }, {}, {}, {},
                            onApply = { changes, _ -> saved = changes.map { it.choices.values.single() } })
                    }
                }
            }
        }
        fun tap(label: String) = compose.onNodeWithText(label).assertIsDisplayed().performClick()
        tap("보류")
        tap("보류")
        tap("남김")
        tap("보류한 파일 다시 보기")
        compose.onNodeWithText("재검토 2장 · 현재 보류 2장").assertIsDisplayed()
        compose.onNodeWithTag("swipe-cleanup-preview").assertIsDisplayed()
        tap("남김")
        tap("되돌리기")
        compose.onNodeWithText("후보").assertIsDisplayed()
        tap("검토함에 반영")
        compose.onNodeWithText("남김 1장 · 후보 0장 · 보류 2장").assertExists()
        tap("저장하고 마치기")
        compose.runOnIdle {
            assertEquals(listOf(PhotoReviewDecision.DEFER, PhotoReviewDecision.DEFER, PhotoReviewDecision.KEEP), saved)
        }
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
        compose.onNodeWithText("후보").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("정리로 돌아가기").performClick()
        compose.onNodeWithText("이번 선택을 검토함에 남길까요?").assertExists()
        compose.onNodeWithText("계속 고르기").performClick()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(false, left) }
        compose.onNodeWithText("검토함에 반영").assertIsDisplayed().performClick()
        compose.onNodeWithText("저장하고 마치기").performClick()
        compose.runOnIdle { assertEquals(1, saves) }
    }
}
