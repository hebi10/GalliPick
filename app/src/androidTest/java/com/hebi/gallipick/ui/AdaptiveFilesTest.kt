package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.SortField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdaptiveFilesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun protectedVideoKeepsSizeDurationAndStatusBadgesSeparateAtLargeText() {
        val video = media(1).copy(
            displayName = "보호 중인 영상.mp4", kind = MediaKind.VIDEO, mimeType = "video/mp4",
            sizeBytes = 987L shl 20, durationMs = 4_321_000, isProtected = true,
        )
        val width = mutableStateOf(144.dp)
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1.6f)) {
                Box(Modifier.requiredSize(width.value, width.value)) {
                    MediaTile(video, false, {}, {}, SortField.SIZE, selectionMode = true, hasCloudOriginal = true)
                }
            }
        } }
        val tile = compose.onNodeWithContentDescription(video.displayName)
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        compose.onNodeWithContentDescription("${video.displayName} 선택").assertDoesNotExist()
        val lock = compose.onNodeWithTag("grid-selection-indicator", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val shield = compose.onNodeWithContentDescription("보호됨", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val cloud = compose.onNodeWithContentDescription("클라우드에 보관됨", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val size = compose.onNodeWithText("987.0 MB", useUnmergedTree = true)
        val duration = compose.onNodeWithText(durationLabel(video.durationMs), useUnmergedTree = true)
        val narrowSize = size.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val narrowDuration = duration.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(lock.right < shield.left && shield.right < cloud.left)
        assertTrue(maxOf(lock.bottom, shield.bottom, cloud.bottom) < narrowDuration.top)
        assertTrue(narrowDuration.bottom < narrowSize.top)
        assertTrue(narrowSize.left < tile.center.x && narrowSize.bottom <= tile.bottom)
        compose.runOnIdle { width.value = 300.dp }
        val wideSize = size.fetchSemanticsNode().boundsInRoot
        val wideDuration = duration.fetchSemanticsNode().boundsInRoot
        assertTrue(wideSize.right < wideDuration.left)
        assertEquals(wideSize.bottom, wideDuration.bottom, 1f)
    }

    @Test fun wideFilesOpenFullscreenGalleryAndReturnToTheFullList() {
        val items = (1L..8L).map(::media)
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                Box(Modifier.requiredSize(1100.dp, 700.dp)) {
                    FilesScreenContent(AppUiState(access = MediaAccess.FULL, items = items, filtered = items), true, {}, {}, {}, actions())
                }
            }
        } }
        compose.onNodeWithContentDescription("파일 상세 패널").assertDoesNotExist()
        val original = compose.onNodeWithContentDescription("미디어 파일 목록").fetchSemanticsNode().boundsInRoot
        compose.onNode(galleryFile(items.first().displayName)).performClick()
        compose.onNodeWithTag("media-gallery-pager").assertIsDisplayed()
        compose.onNodeWithContentDescription("미디어 파일 목록").assertDoesNotExist()
        compose.onNodeWithText("파일 상세").assertDoesNotExist()

        compose.onNodeWithText("세부정보").performClick()
        compose.onNodeWithText("파일 상세").assertIsDisplayed()
        compose.onNodeWithContentDescription("파일 상세 패널").assertDoesNotExist()
        compose.onNodeWithContentDescription("닫기").performClick()
        compose.onNodeWithTag("media-gallery-pager").assertIsDisplayed()
        compose.onNodeWithContentDescription("뒤로").performClick()

        val closed = compose.onNodeWithContentDescription("미디어 파일 목록").fetchSemanticsNode().boundsInRoot
        assertTrue("Closing the gallery restores the full list", closed.width >= original.width - 1f)
    }

    @Test fun tabletGridShowsFiveReadableColumnsAndReflowsWhenReturningFromPlans() {
        assertEquals(5, tabletMediaGridColumns(1600.dp, 1f))
        assertEquals(3, tabletMediaGridColumns(750.dp, 1f))
        assertEquals(2, tabletMediaGridColumns(800.dp, 1.6f))

        val items = (1L..12L).map(::media)
        val resumedDetail = mutableStateOf<Triple<String, String, String>?>(null)
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                Box(Modifier.requiredSize(1100.dp, 700.dp)) {
                    FilesScreenContent(AppUiState(access = MediaAccess.FULL, items = items, filtered = items, catalogReady = true),
                        true, {}, {}, {}, actions(), resumeDetailVersion = resumedDetail.value)
                }
            }
        } }
        val first = compose.onNodeWithTag("tablet-media-1").fetchSemanticsNode().boundsInRoot
        val fifth = compose.onNodeWithTag("tablet-media-5").fetchSemanticsNode().boundsInRoot
        val sixth = compose.onNodeWithTag("tablet-media-6").fetchSemanticsNode().boundsInRoot
        assertTrue("Tablet gallery should show up to five cards per row",
            kotlin.math.abs(first.top - fifth.top) < 4f)
        assertTrue("Sixth card should wrap to the next row", sixth.top > first.top + 20f)

        compose.runOnIdle { resumedDetail.value = items.first().detailVersion() }
        compose.onNodeWithContentDescription("파일 상세 패널").assertIsDisplayed()
        val reopenedFirst = compose.onNodeWithTag("tablet-media-1")
            .fetchSemanticsNode().boundsInRoot
        val fourth = compose.onNodeWithTag("tablet-media-4").fetchSemanticsNode().boundsInRoot
        assertTrue("Narrower gallery must reduce columns when detail panel is visible",
            fourth.top > reopenedFirst.top + 20f)
    }

    @Test fun selectAllStaysNextToCountRatherThanFarAcrossWideWindow() {
        val items = listOf(media(1))
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                Box(Modifier.requiredSize(1100.dp, 700.dp)) {
                    FilesScreenContent(AppUiState(access = MediaAccess.FULL, items = items, filtered = items), true, {}, {}, {}, actions())
                }
            }
        } }
        val count = compose.onNodeWithContentDescription("파일 목록 요약").fetchSemanticsNode().boundsInRoot
        val select = compose.onNodeWithText("선택 가능 1개").fetchSemanticsNode().boundsInRoot
        assertTrue("Selection action belongs beside its list count", select.left - count.right <= 24f)
        assertTrue("Selection action should not sit on the far edge", select.right - count.left < 350f)
    }

    @Test fun foldingAndUnfoldingKeepsSelectedFilesAndTrashReviewTargetsInSync() {
        val items = listOf(media(1), media(2), media(3), media(4).copy(isProtected = true))
        val state = mutableStateOf(AppUiState(
            access = MediaAccess.FULL, items = items, filtered = items, catalogReady = true,
        ))
        val width = mutableStateOf(320.dp)
        val reviews = mutableListOf<List<MediaItem>>()
        val selectionActions = actions().copy(
            toggleSelection = { uri ->
                val selected = state.value.selected
                state.value = state.value.copy(selected = if (uri in selected) selected - uri else selected + uri)
            },
            clearSelection = { state.value = state.value.copy(selected = emptySet()) },
        )
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                Box(Modifier.requiredSize(width.value, 820.dp)) {
                    FilesScreenContent(
                        state = state.value, wide = width.value >= 720.dp,
                        trash = { reviews.add(it.toList()) }, open = {}, requestAccess = {}, actions = selectionActions,
                    )
                }
            }
        } }

        fun checkReview(expected: List<MediaItem>, previousRequests: Int) {
            compose.onNodeWithText("${expected.size}개 선택").assertIsDisplayed()
            compose.runOnIdle { assertEquals(previousRequests, reviews.size) }
            compose.onNode(hasText("휴지통") and hasAnyAncestor(hasTestTag("files-selection-actions")))
                .assertIsDisplayed().performClick()
            compose.runOnIdle {
                assertEquals(previousRequests + 1, reviews.size)
                assertEquals(expected.size, reviews.last().size)
                assertEquals(expected.toSet(), reviews.last().toSet())
            }
        }

        compose.onNodeWithContentDescription("파일 추가 작업").performClick()
        compose.onNodeWithText("파일 선택").performClick()
        compose.onNodeWithContentDescription("file-1.jpg 선택").performClick().assertIsOn()
        checkReview(items.take(1), 0)

        compose.runOnIdle { width.value = 1000.dp }
        compose.onNodeWithTag("tablet-media-1").assertIsDisplayed()
        compose.onNodeWithContentDescription("file-1.jpg 선택").assertIsOn()
        checkReview(items.take(1), 1)
        compose.onNodeWithContentDescription("file-2.jpg 선택").assertIsOff().performClick().assertIsOn()
        compose.onNodeWithContentDescription("file-3.jpg 선택").assertIsOff()
        compose.onNodeWithContentDescription("file-4.jpg 선택").assertDoesNotExist()
        checkReview(items.take(2), 2)

        compose.runOnIdle { width.value = 320.dp }
        compose.onNodeWithTag("tablet-media-1").assertDoesNotExist()
        compose.onNodeWithContentDescription("file-1.jpg 선택").assertIsOn()
        compose.onNodeWithContentDescription("file-2.jpg 선택").assertIsOn()
        checkReview(items.take(2), 3)
    }

    @Test fun largeTextSelectionActionsRemainVisibleInOneRow() {
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.6f, fontScale = 1.6f)) {
                Box(Modifier.requiredSize(320.dp, 260.dp)) {
                    SelectionBar(listOf(media(1)), {}, {}, uploadToCloud = {}, cloudUploadEnabled = false)
                }
            }
        } }
        compose.onNodeWithText("1개 선택").assertIsDisplayed()
        val clear = compose.onNodeWithText("해제").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val cloud = compose.onNodeWithText("클라우드").assertIsDisplayed().assertIsNotEnabled()
            .fetchSemanticsNode().boundsInRoot
        val trash = compose.onNodeWithText("휴지통").assertIsDisplayed().assertIsEnabled()
            .fetchSemanticsNode().boundsInRoot
        assertTrue(clear.right < cloud.left && cloud.right < trash.left)
        assertEquals(clear.top, cloud.top, 1f)
        assertEquals(clear.top, trash.top, 1f)
        assertEquals(clear.bottom, cloud.bottom, 1f)
        assertEquals(clear.bottom, trash.bottom, 1f)
    }

    private fun actions() = FilesScreenActions({}, {}, {}, {}, {}, {}, { _, _ -> }, {})
    private fun media(id: Long) = MediaItem("content://fixture/$id", id, "external_primary", "file-$id.jpg", MediaKind.PHOTO,
        "image/jpeg", "Pictures/", 1024, 800, 600, 0, 100, 100, 100)
}
