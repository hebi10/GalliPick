package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShortDuplicateResultsTest {
    @get:Rule val compose = createComposeRule()

    // The previous stacked intro, scan and scope controls hide both files in this viewport.
    @Test fun shortWideResultsShowBothCompleteFilesAndTheirUsableDecisionsImmediately() {
        val keeper = media(1, "keep.mp4")
        val candidate = media(2, "copy.mp4")
        val group = DuplicateGroup("short-results", listOf(keeper, candidate))
        val state = mutableStateOf(AppUiState(access = MediaAccess.FULL, catalogReady = true, items = group.items, duplicates = listOf(group),
            duplicateKeepers = mapOf(group.hash to keeper.uri), scan = ScanState(ScanPhase.COMPLETE, 2, 2)))
        var toggledUri: String? = null
        var selectedGroup: String? = null
        var selectedAll = false
        var rescanned = false
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                Box(Modifier.requiredSize(1000.dp, 280.dp)) {
                    DuplicatesScreenContent(state.value, {}, {}, {}, DuplicatesScreenActions(
                        { rescanned = true }, {}, {}, { selectedAll = true }, { uri ->
                            toggledUri = uri
                            state.value = state.value.copy(selected = state.value.selected + uri)
                        }, {}, { _, _ -> }, { _, _ -> }, {}, { selectedGroup = it.hash },
                    ))
                }
            }
        } }
        val list = compose.onNodeWithContentDescription("중복 파일 목록")
        val viewport = list.getUnclippedBoundsInRoot()
        val keeperRow = compose.onNodeWithContentDescription("keep.mp4, Download/, 남길 파일 · 직접 지정")
        val candidateRow = compose.onNodeWithContentDescription("copy.mp4, Download/, 정리 후보")
        listOf(keeperRow, candidateRow).forEach { row ->
            row.assertIsDisplayed()
            val bounds = row.getUnclippedBoundsInRoot()
            assertTrue("Every file must fit in the first viewport", bounds.top >= viewport.top && bounds.bottom <= viewport.bottom &&
                bounds.left >= viewport.left && bounds.right <= viewport.right)
        }
        compose.onNodeWithText("keep.mp4").assertIsDisplayed()
        compose.onNodeWithText("copy.mp4").assertIsDisplayed()
        compose.onNodeWithContentDescription("keep.mp4 남김").assertIsDisplayed().assertHasNoClickAction()
        val candidateControl = compose.onNodeWithContentDescription("copy.mp4, Download/ 정리 후보 선택")
        candidateControl.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("중복 정리 후보 선택").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithContentDescription("중복 묶음 1 후보 선택").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("다시 검사").assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertTrue(selectedAll); assertEquals(group.hash, selectedGroup); assertTrue(rescanned) }
        candidateControl.performClick()
        compose.runOnIdle { assertEquals(candidate.uri, toggledUri); assertEquals(setOf(candidate.uri), state.value.selected) }
        list.performScrollToNode(hasContentDescription("copy.mp4, Download/ 정리 후보 선택"))
        compose.onNodeWithContentDescription("copy.mp4, Download/ 정리 후보 선택").assertIsDisplayed().assertIsOn()
        list.performScrollToNode(hasContentDescription("중복 묶음 1 비교"))
        compose.onNodeWithContentDescription("중복 묶음 1 비교").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithContentDescription("비교 닫기").assertIsDisplayed()
    }

    @Test fun horizontalCardsKeepTheFilenameEndAndExposeTheFullNameAndFolder() {
        val files = listOf("_001.jpg", "_001(1).jpg", "_001_copy.jpg").mapIndexed { index, suffix ->
            media(index + 1L, "여름휴가_친구들과_해변에서_촬영한_단체사진$suffix").copy(
                kind = MediaKind.PHOTO, mimeType = "image/jpeg", relativePath = "Pictures/Trip-$index/",
            )
        }
        val group = DuplicateGroup("long-names", files)
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.7f)) {
                Box(Modifier.requiredSize(840.dp, 360.dp)) {
                    DuplicatesScreenContent(
                        AppUiState(access = MediaAccess.FULL, catalogReady = true, items = files, duplicates = listOf(group),
                            duplicateKeepers = mapOf(group.hash to files.first().uri), scan = ScanState(ScanPhase.COMPLETE, 3, 3)),
                        {}, {}, {}, DuplicatesScreenActions({}, {}, {}, {}, {}, {}, { _, _ -> }, { _, _ -> }, {}),
                    )
                }
            }
        } }
        files.forEachIndexed { index, file ->
            val role = if (index == 0) "남길 파일 · 직접 지정" else "정리 후보"
            compose.onNodeWithContentDescription("${file.displayName}, ${file.relativePath}, $role").assertIsDisplayed()
            compose.onNodeWithText(file.relativePath).assertIsDisplayed()
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(file.displayName, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(TextOverflow.StartEllipsis, layouts.single().layoutInput.overflow)
            assertTrue(layouts.single().isLineEllipsized(0))
        }
    }

    @Test fun oneSlotLeftKeepsOtherGroupsAndAllowsIndividualOrGlobalDeselectionAtTheLimit() {
        val previous = DuplicateGroup("previous", (1L..500L).map { media(it, "previous-$it.mp4") })
        val next = DuplicateGroup("next", (501L..503L).map { media(it, "next-$it.mp4") })
        val groups = listOf(previous, next)
        val items = groups.flatMap { it.items }
        val keepers = groups.associate { it.hash to it.items.first().uri }
        val eligible = DuplicateReviewPolicy.candidates(groups, items, keepers, emptySet())
        val existing = previous.items.drop(1).map { it.uri }.toSet()
        val selected = mutableStateOf(existing)
        val actions = DuplicatesScreenActions({}, {}, {}, {
            selected.value = SelectionPolicy.candidates(eligible).map { it.uri }.toSet()
        }, { uri ->
            selected.value = if (uri in selected.value) selected.value - uri else selected.value + uri
        }, { selected.value = emptySet() }, { _, _ -> }, { _, _ -> }, {}, { group ->
            val current = eligible.filter { it.uri in selected.value }
            selected.value = DuplicateReviewPolicy.selectGroup(current, eligible, group).map { it.uri }.toSet()
        })
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.7f)) {
                Box(Modifier.requiredSize(840.dp, 360.dp)) {
                    DuplicatesScreenContent(
                        AppUiState(access = MediaAccess.FULL, catalogReady = true, items = items, duplicates = groups,
                            duplicateKeepers = keepers, selected = selected.value, scan = ScanState(ScanPhase.COMPLETE, 503, 503)),
                        { error("Selecting candidates must not request a move") }, {}, {}, actions,
                    )
                }
            }
        } }
        val list = compose.onNodeWithContentDescription("중복 파일 목록")
        val groupButton = compose.onNodeWithContentDescription("중복 묶음 2 후보 선택")
        list.performScrollToNode(hasText("이 묶음의 후보 1개 추가 선택"))
        groupButton.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(existing + next.items[1].uri, selected.value) }
        groupButton.assertIsNotEnabled()
        val first = "next-502.mp4, Download/ 정리 후보 선택"
        val second = "next-503.mp4, Download/ 정리 후보 선택"
        // A composed LazyRow can sit below the clipped grid viewport. Scroll both axes before tapping.
        val strip = compose.onNodeWithContentDescription("중복 묶음 2 파일 가로 목록")
        list.performScrollToKey("group:${next.hash}")
        strip.performScrollToKey(next.items[2].uri)
        compose.onNodeWithContentDescription(second).assertIsDisplayed().assertIsOff().assertIsNotEnabled()
        strip.performScrollToKey(next.items[1].uri)
        compose.onNodeWithContentDescription(first).assertIsDisplayed().assertIsOn().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(existing, selected.value) }
        list.performScrollToKey("group:${next.hash}")
        strip.performScrollToKey(next.items[2].uri)
        compose.onNodeWithContentDescription(second).assertIsDisplayed().assertIsOff().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(existing + next.items[2].uri, selected.value) }
        val notice = "앞 500개로 바꾸면 현재 선택한 파일 중 1개가 해제됩니다."
        list.performScrollToKey("intro")
        compose.onNodeWithText(notice).assertIsDisplayed()
        compose.onNodeWithContentDescription("중복 정리 후보 선택").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(existing + next.items[1].uri, selected.value) }
        compose.onNodeWithContentDescription("전체 500개 선택 해제").performClick()
        compose.runOnIdle { assertTrue(selected.value.isEmpty()) }
        compose.onNodeWithText("선택한 500개 휴지통으로 이동").assertDoesNotExist()
    }

    private fun media(id: Long, name: String) = MediaItem("file:///missing-short-duplicate-$id.mp4", id, "test", name,
        MediaKind.VIDEO, "video/mp4", "Download/", 1024, 1920, 1080, 60_000, id, id, id)
}
