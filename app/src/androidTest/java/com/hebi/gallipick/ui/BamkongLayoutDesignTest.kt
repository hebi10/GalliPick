package com.hebi.gallipick.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.Stage7aFixtureMedia
import com.hebi.gallipick.domain.*
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BamkongLayoutDesignTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun photos(seeds: List<Int> = listOf(1, 2, 4)) = seeds.map { seed ->
        val file = File(compose.activity.cacheDir, "gp024-$seed.jpg")
        file.writeBytes(Stage7aFixtureMedia.sceneJpeg(seed))
        MediaItem(Uri.fromFile(file).toString(), seed.toLong(), "external_primary", file.name,
            MediaKind.PHOTO, "image/jpeg", "Pictures/", file.length(), 1200, 900, 0, 1, 1, 1)
    }

    private fun awaitPhotos(count: Int) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("media-thumbnail-ready", useUnmergedTree = true)
                .fetchSemanticsNodes().size == count
        }
    }

    @Test fun portraitTabletShowsBothPhotosAboveTheFolderShortcut() {
        val state = AppUiState(access = MediaAccess.FULL, catalogReady = true, items = photos().take(2),
            totalStorageBytes = 128L shl 30, freeStorageBytes = 32L shl 30)
        var opened = false
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    Surface(Modifier.requiredSize(800.dp, 1200.dp)) {
                        HomeScreen(state, {}, {}, {}, {}, onFolders = { opened = true })
                    }
                }
            }
        }
        awaitPhotos(2)
        compose.captureDesignEvidence("024-tablet-home", dark = false)
        val pair = compose.onAllNodesWithTag("media-thumbnail-ready", useUnmergedTree = true)
            .fetchSemanticsNodes().map { it.boundsInRoot }
        assertTrue("Both previews should use the portrait tablet width", pair.all { it.width >= 350f })
        val task = compose.onNodeWithText("오늘 2장 고르기").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Quick actions should follow the photos", task.top >= pair.maxOf { it.bottom })
        compose.onNodeWithText("폴더별로 보기").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(opened) }
    }

    @Test fun mixedOrientationsShareTheRowInProportionToTheirWidths() {
        val pair = photos(listOf(1, 3))
        val state = AppUiState(access = MediaAccess.FULL, catalogReady = true,
            items = listOf(pair[0].copy(width = 720, height = 480), pair[1].copy(width = 480, height = 720)))
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    Surface(Modifier.requiredSize(800.dp, 1200.dp)) {
                        HomeScreen(state, {}, {}, {}, {}, onFolders = {})
                    }
                }
            }
        }
        awaitPhotos(2)
        val bounds = compose.onAllNodesWithTag("media-thumbnail-ready", useUnmergedTree = true)
            .fetchSemanticsNodes().map { it.boundsInRoot }.sortedBy { it.width }
        assertEquals(bounds.first().height, bounds.last().height, 1f)
        assertEquals(2.25f, bounds.last().width / bounds.first().width, .05f)
        compose.onNodeWithText("폴더별로 보기").assertIsDisplayed()
        compose.captureDesignEvidence("024-tablet-mixed", dark = false)
    }

    private fun showPicks(fontScale: Float, onArchive: () -> Unit) {
        val kept = photos()
        val candidates = (1..5).map { kept.first().copy(uri = "content://fixture/candidate/$it", id = 20L + it) }
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(2f, fontScale)) {
                    Surface(Modifier.requiredSize(412.dp, 800.dp).testTag("picks-viewport")) {
                        PicksScreen(PickSummary(kept, candidates, 4, 1), {}, {}, {}, {}, onArchive)
                    }
                }
            }
        }
        awaitPhotos(3)
    }

    @Test fun picksArchiveIsFullyVisibleWithoutScrollingWithBothReviewRows() {
        var opened = false
        showPicks(1f) { opened = true }
        compose.captureDesignEvidence("024-picks", dark = false)
        val viewport = compose.onNodeWithTag("picks-viewport").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("오늘은 여기까지").assertIsDisplayed()
        val archive = compose.onNodeWithText("원본 보관 알아보기").assertHasClickAction()
        val bounds = archive.fetchSemanticsNode().boundsInRoot
        assertTrue("The whole 48dp archive action should be inside the viewport",
            bounds.height >= 95f && bounds.bottom <= viewport.bottom)
        archive.performClick()
        compose.runOnIdle { assertTrue(opened) }
    }

    @Test fun largeTextRetainsAccessToPhotosAndAllPicksActions() {
        var opened = 0
        showPicks(1.6f) { opened++ }
        compose.onNodeWithContentDescription("보류한 사진 보기").performScrollTo().assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("정리 후보 5장 확인").performScrollTo().assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("오늘은 여기까지").performScrollTo().assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("원본 보관 알아보기").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, opened) }
        compose.captureDesignEvidence("024-picks-large", dark = false)
        // The header can leave the lazy list's composition once the footer is in view.
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("닫기"))
        compose.onNodeWithContentDescription("닫기").assertIsDisplayed().assertHasClickAction()
    }
}
