package com.hebi.gallipick.ui

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.Stage7aFixtureMedia
import com.hebi.gallipick.domain.*
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DuplicateClarityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun threeDuplicateGroupsExposeHorizontalRowsWithoutSelectingFiles() {
        val groups = (1..3).map { index ->
            DuplicateGroup(
                "preview-group-$index",
                listOf(
                    media((index * 10).toLong(), "keep-$index.mp4"),
                    media((index * 10 + 1).toLong(), "copy-a-$index.mp4"),
                    media((index * 10 + 2).toLong(), "copy-b-$index.mp4"),
                ),
            )
        }
        val items = groups.flatMap { it.items }
        var trashRequested = false
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(360.dp, 720.dp)) {
                    DuplicatesScreenContent(
                        AppUiState(access = MediaAccess.FULL, catalogReady = true, items = items, duplicates = groups),
                        { trashRequested = true }, {}, {}, actions(),
                    )
                }
            }
        } }
        val list = compose.onNodeWithContentDescription("중복 파일 목록")
        list.performScrollToNode(hasContentDescription("중복 묶음 2 비교"))
        compose.onNodeWithContentDescription("중복 묶음 2 파일 가로 목록").assertExists()
        compose.onNodeWithContentDescription("중복 묶음 2 비교").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("비교 닫기").assertIsDisplayed()
        compose.runOnIdle { assertFalse(trashRequested) }
    }

    @Test fun keeperFirstHorizontalCarouselScrollsThroughFiveCopiesWithoutMovingFiles() {
        val items = (1L..5L).map { media(it, "long_example_duplicate_filename_$it.mp4") }
        val group = DuplicateGroup("five-copies", items)
        var moved = false
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(360.dp, 760.dp)) {
                    DuplicatesScreenContent(
                        AppUiState(access = MediaAccess.FULL, catalogReady = true, items = items, duplicates = listOf(group),
                            duplicateKeepers = mapOf(group.hash to items[2].uri)),
                        { moved = true }, {}, {}, actions(),
                    )
                }
            }
        } }
        val list = compose.onNodeWithContentDescription("중복 파일 목록")
        list.performScrollToNode(hasText("중복 묶음 1 · 5개"))
        val carousel = compose.onNodeWithContentDescription("중복 묶음 1 파일 가로 목록").assertExists()
        carousel.performScrollToNode(hasText(items[2].displayName))
        val keeper = compose.onNodeWithText(items[2].displayName)
        keeper.assertIsDisplayed()
        carousel.performScrollToNode(hasText(items.last().displayName))
        compose.onNodeWithText(items.last().displayName).assertIsDisplayed()
        compose.onNodeWithContentDescription("${items.last().displayName}, ${items.last().relativePath} 정리 후보 선택")
            .assertIsDisplayed().assertIsOff()
        compose.runOnIdle { assertFalse(moved) }
        carousel.performScrollToNode(hasText(items[2].displayName))
        keeper.assertIsDisplayed()
    }

    @Test fun portraitComparisonStripShowsAllFilesBeforeSelectingFocus() {
        val group = DuplicateGroup("two-visible-names", listOf(media(1, "original.mp4"), media(2, "copy.mp4")))
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(400.dp, 800.dp)) {
                    DuplicateCompareContent(group, group.items.first().uri, emptySet(), emptySet(),
                        {}, {}, { _, _ -> }, {}, { _, _ -> })
                }
            }
        } }
        val strip = compose.onNodeWithContentDescription("중복 파일 가로 비교 목록")
        strip.assertIsDisplayed()
        compose.onNodeWithText("미리 보는 사본 1 / 2 · 다른 사본을 눌러 비교").assertIsDisplayed()
        compose.onNodeWithContentDescription("선택 파일 정리 후보 선택").assertDoesNotExist()
        compose.onNodeWithTag("A 비교 탭").assertDoesNotExist()
        strip.performScrollToNode(hasContentDescription("copy.mp4 비교 대상"))
        compose.onNodeWithContentDescription("original.mp4 비교 대상").assertExists()
        compose.onNodeWithContentDescription("copy.mp4 비교 대상").performClick()
            .assert(SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription, "사본 2 / 2, Download/, 현재 미리 보는 파일, 정리 후보",
            ))
        compose.onNodeWithText("미리 보는 사본 2 / 2 · 다른 사본을 눌러 비교").assertIsDisplayed()
        compose.onNodeWithContentDescription("선택 파일 남길 파일로 지정").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithContentDescription("선택 파일 정리 후보 선택").assertIsDisplayed().assertIsOff()
        compose.onNode(hasText("copy.mp4") and hasAnyAncestor(hasContentDescription("선택 파일 파일 비교 패널"))).assertExists()
    }

    @Test fun comparisonCountsOnlyEligibleSelectionsInThisGroupAndKeepsUnselectedFiles() {
        val prefix = "여름휴가_친구들과_해변에서_촬영한_단체사진"
        val keeper = photo(1, "${prefix}_001.jpg").copy(sizeBytes = 3L shl 20, relativePath = "DCIM/Camera/")
        val first = photo(2, "${prefix}_001(1).jpg").copy(sizeBytes = 3L shl 20)
        val other = photo(3, "${prefix}_001_copy.jpg").copy(sizeBytes = 3L shl 20, relativePath = "Pictures/Trip/")
        val protected = photo(4, "protected.jpg").copy(sizeBytes = 3L shl 20, relativePath = "Pictures/Private/Trip/")
        val group = DuplicateGroup("comparison-scope", listOf(keeper, first, other, protected))
        val staleAndOutside = setOf(keeper.uri, protected.uri, "file:///another-group.jpg")
        val selected = mutableStateOf(staleAndOutside + first.uri)
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(360.dp, 720.dp)) {
                    DuplicateCompareContent(group, keeper.uri, selected.value, setOf("Pictures/Private/"),
                        {}, {}, { _, _ -> error("Unexpected keeper change") }, { uri ->
                            selected.value = if (uri in selected.value) selected.value - uri else selected.value + uri
                        }, { _, _ -> error("Unexpected protection change") }, initialItemUri = other.uri)
                }
            }
        } }
        val panel = hasAnyAncestor(hasContentDescription("선택 파일 파일 비교 패널"))
        compose.onNode(hasText(other.displayName) and panel).assertExists()
        compose.onNode(hasText(other.relativePath) and panel).assertExists()
        compose.onNodeWithText("이 묶음에 남는 파일 3개").assertIsDisplayed()
        compose.onNodeWithText("선택 1개 (3.0 MB)").assertIsDisplayed()
        val toggle = compose.onNodeWithContentDescription("선택 파일 정리 후보 선택")
        toggle.assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("이 묶음에 남는 파일 2개").assertIsDisplayed()
        compose.onNodeWithText("선택 2개 (6.0 MB)").assertIsDisplayed()
        compose.runOnIdle { assertEquals(staleAndOutside + first.uri + other.uri, selected.value) }
        val strip = compose.onNodeWithContentDescription("중복 파일 가로 비교 목록")
        strip.performScrollToNode(hasContentDescription("${protected.displayName} 비교 대상"))
        compose.onNodeWithContentDescription("${protected.displayName} 비교 대상").performClick()
        compose.onNodeWithContentDescription("선택 파일 정리 후보 선택").assertDoesNotExist()
        compose.onNode(hasText("폴더 보호 · 남김") and panel).assertExists()
        compose.onNodeWithContentDescription("선택 파일 폴더 보호로 제외됨").assertIsNotEnabled()
        compose.onNodeWithText("선택 2개 (6.0 MB)").assertIsDisplayed()
        compose.runOnIdle { assertEquals(staleAndOutside + first.uri + other.uri, selected.value) }
    }

    @Test fun comparisonAtLimitKeepsDeselectionAvailableForSingleAndPairedPhotos() {
        val keeper = photo(1, "original.jpg")
        val candidate = photo(2, "copy.jpg")
        val group = DuplicateGroup("comparison-limit", listOf(keeper, candidate))
        val outside = (1..SelectionPolicy.MAX_SELECTION_SIZE).mapTo(linkedSetOf()) { "file:///outside-$it.jpg" }
        val selected = mutableStateOf<Set<String>>(outside)
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(360.dp, 720.dp)) {
                    DuplicateCompareContent(group, keeper.uri, selected.value, emptySet(),
                        {}, {}, { _, _ -> }, { uri ->
                            selected.value = if (uri in selected.value) selected.value - uri else selected.value + uri
                        }, { _, _ -> }, initialItemUri = candidate.uri)
                }
            }
        } }
        val toggle = compose.onNodeWithContentDescription("선택 파일 정리 후보 선택")
        toggle.assertIsOff().assertIsNotEnabled()
        compose.onNodeWithText("전체 선택 한도 500개").assertIsDisplayed()
        compose.onNodeWithText("두 장 비교").performClick()
        compose.onNodeWithText("전체 선택 한도 500개").assertIsDisplayed()
        val add = compose.onNodeWithContentDescription("B 휴지통 대상에 추가")
        add.performScrollTo().assertIsNotEnabled()
        val others = outside - outside.first()
        compose.runOnIdle { selected.value = others }
        add.performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(others + candidate.uri, selected.value) }
        compose.onNodeWithContentDescription("B 선택 해제").assertIsEnabled()
        compose.onNodeWithText("한 장 보기").performClick()
        toggle.assertIsOn().assertIsEnabled().performClick().assertIsOff()
        compose.runOnIdle { assertEquals(others, selected.value) }
    }

    @Test fun scanSummaryNamesTheHashCountAndCandidateBytesSeparately() {
        val group = DuplicateGroup("summary-units", listOf(media(1, "keep.mp4"), media(2, "copy.mp4")))
        compose.setContent { GalliPickTheme {
            DuplicatesScreenContent(
                AppUiState(access = MediaAccess.FULL, catalogReady = true, items = group.items,
                    duplicates = listOf(group), scan = ScanState(ScanPhase.COMPLETE, 14, 15, 1)),
                {}, {}, {}, actions(),
            )
        } }
        val list = compose.onNodeWithContentDescription("중복 파일 목록")
        val scan = "최근 검사 기록 · 해시를 확인한 파일 14개 · 1개 건너뜀"
        val capacity = "정리 후보 용량 ${bytesLabel(group.items.last().sizeBytes)}"
        // The compact summary puts both values on one line.
        list.performScrollToNode(hasText(scan, substring = true))
        compose.onNodeWithText(scan, substring = true).assertIsDisplayed()
        list.performScrollToNode(hasText(capacity, substring = true))
        compose.onNodeWithText(capacity, substring = true).assertIsDisplayed()
    }

    @Test fun keptFilesHaveNoCheckboxAndOnlyCheckedCandidatesReachTheTrashAction() {
        val keeper = media(1, "camera.mp4").copy(relativePath = "DCIM/Camera/")
        val protected = media(2, "protected.mp4").copy(isProtected = true)
        val favorite = media(3, "favorite.mp4").copy(isFavorite = true)
        val candidate = media(4, "candidate.mp4")
        val group = DuplicateGroup("same-content", listOf(keeper, protected, favorite, candidate))
        val state = mutableStateOf(AppUiState(access = MediaAccess.FULL, catalogReady = true, items = group.items, duplicates = listOf(group), duplicateKeepers = mapOf(group.hash to keeper.uri)))
        var requested = emptyList<MediaItem>()
        compose.setContent { GalliPickTheme {
            DuplicatesScreenContent(state.value, { requested = it }, {}, {}, actions(
                toggle = { uri -> state.value = state.value.copy(selected = if (uri in state.value.selected) state.value.selected - uri else state.value.selected + uri) },
                clear = { state.value = state.value.copy(selected = emptySet()) },
            ))
        } }
        val list = compose.onNodeWithContentDescription("중복 파일 목록")
        list.performScrollToNode(hasText("중복 묶음 1 · 4개"))
        compose.onNodeWithText("중복 묶음 1 · 4개").assertIsDisplayed()
        compose.onNodeWithText("정리 후보 1개 · ${bytesLabel(duplicateBytes(listOf(candidate)))}").performScrollTo().assertIsDisplayed()
        val carousel = compose.onNodeWithContentDescription("중복 묶음 1 파일 가로 목록")
        for (notKeeper in listOf(protected, favorite, candidate)) {
            compose.onNodeWithContentDescription("${notKeeper.displayName} 남길 파일로 지정").assertDoesNotExist()
        }
        for (kept in listOf(keeper, protected, favorite)) {
            carousel.performScrollToNode(hasText(kept.displayName))
            compose.onNodeWithContentDescription("${kept.displayName}, ${kept.relativePath} 정리 후보 선택").assertDoesNotExist()
            compose.onNodeWithContentDescription("${kept.displayName} 남김").assertIsDisplayed().assertHasNoClickAction()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
        }
        val candidateDescription = "${candidate.displayName}, ${candidate.relativePath} 정리 후보 선택"
        carousel.performScrollToNode(hasContentDescription(candidateDescription))
        compose.onNodeWithContentDescription(candidateDescription).performClick()
        compose.runOnIdle { assertEquals(setOf(candidate.uri), state.value.selected) }
        // The selection bar resizes the lazy list, so reacquire its possibly recreated checkbox.
        carousel.performScrollToNode(hasContentDescription(candidateDescription))
        compose.onNodeWithContentDescription(candidateDescription).assertIsDisplayed().assertIsOn()
        val selectedStatus = hasText("이동 대상 · 선택됨")
        carousel.performScrollToNode(selectedStatus)
        carousel.performScrollTo()
        compose.onNode(selectedStatus).assertIsDisplayed()
        compose.runOnIdle { assertTrue(requested.isEmpty()) }
        compose.onNodeWithText("선택한 1개 휴지통으로 이동").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(candidate.uri), requested.map { it.uri }) }
        compose.onNodeWithText("선택 해제").performClick()
        compose.onNodeWithText("선택한 1개 휴지통으로 이동").assertDoesNotExist()
    }

    @Test fun globalCandidateSelectionNamesItsScopeAndDoesNotMoveFiles() {
        val all = (0..842).map { media(it.toLong(), "copy-$it.mp4") }
        val group = DuplicateGroup("many-copies", all)
        var selected = false
        var moved = false
        compose.setContent { GalliPickTheme {
            DuplicatesScreenContent(AppUiState(access = MediaAccess.FULL, catalogReady = true, items = all, duplicates = listOf(group), duplicateKeepers = mapOf(group.hash to all.first().uri)),
                { moved = true }, {}, {}, actions(recommended = { selected = true }))
        } }
        compose.onNodeWithContentDescription("중복 파일 목록").performScrollToNode(hasText("정리 후보 500개 선택"))
        compose.onNodeWithText("정리 후보 500개 선택").performClick()
        compose.onNodeWithText("전체 842개 중 한 번에 최대 500개를 선택합니다.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("추천 선택").assertDoesNotExist()
        compose.runOnIdle { assertTrue(selected); assertFalse(moved) }
    }

    @Test fun completedScanLeavesBothFilesOfATwoFileGroupVisibleOnAPhone() {
        val keeper = media(1, "keep.mp4")
        val candidate = media(2, "copy.mp4")
        val group = DuplicateGroup("two-files", listOf(keeper, candidate))
        var rescanned = false
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(360.dp, 640.dp)) {
                    DuplicatesScreenContent(AppUiState(access = MediaAccess.FULL, catalogReady = true, items = group.items, duplicates = listOf(group),
                        duplicateKeepers = mapOf(group.hash to keeper.uri), scan = ScanState(ScanPhase.COMPLETE, 2, 2, message = "검사를 마쳤습니다")),
                        {}, {}, {}, actions().copy(startScan = { rescanned = true }))
                }
            }
        } }
        compose.onNodeWithContentDescription("중복 검사 완료 요약").assertIsDisplayed()
        compose.onNodeWithContentDescription("중복 검사 진행률").assertDoesNotExist()
        compose.onNodeWithText(keeper.displayName).assertIsDisplayed()
        compose.onNodeWithText(candidate.displayName).assertIsDisplayed()
        compose.onNodeWithContentDescription("${candidate.displayName}, ${candidate.relativePath} 정리 후보 선택").assertIsDisplayed()
        compose.onNodeWithText("다시 검사").performClick()
        compose.runOnIdle { assertTrue(rescanned) }
    }

    @Test fun narrowLargeTextGroupActionsWrapAndKeepTheirOwnSelectionScope() {
        val groups = (1..2).map { index -> DuplicateGroup("scope-$index", listOf(media(index * 2L, "keep-$index.mp4"), media(index * 2L + 1, "copy-$index.mp4"))) }
        var selectedGroup: String? = null
        var selectedAll = false
        var moved = false
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1.6f)) {
                Box(Modifier.requiredSize(320.dp, 480.dp)) {
                    DuplicatesScreenContent(AppUiState(access = MediaAccess.FULL, catalogReady = true, items = groups.flatMap { it.items }, duplicates = groups),
                        { moved = true }, {}, {}, actions(recommended = { selectedAll = true }).copy(selectGroupCandidates = { selectedGroup = it.hash }))
                }
            }
        } }
        val list = compose.onNodeWithContentDescription("중복 파일 목록")
        list.performScrollToNode(hasContentDescription("중복 묶음 2 후보 선택"))
        val groupAction = compose.onNodeWithContentDescription("중복 묶음 2 후보 선택").assertIsDisplayed()
        val listBounds = list.fetchSemanticsNode().boundsInRoot
        val actionBounds = groupAction.fetchSemanticsNode().boundsInRoot
        assertTrue("Group selection must fit the narrow list", actionBounds.left >= listBounds.left && actionBounds.right <= listBounds.right)
        groupAction.performClick()
        compose.runOnIdle { assertEquals("scope-2", selectedGroup); assertFalse(selectedAll); assertFalse(moved) }
        list.performScrollToNode(hasText("정리 후보 2개 선택"))
        compose.onNodeWithText("정리 후보 2개 선택").performClick()
        compose.runOnIdle { assertTrue(selectedAll); assertFalse(moved) }
    }

    @Test fun pausedAndFailedScanExposeRecoveryActionsOnAllViewportSizes() {
        val first = media(1, "first.mp4")
        val second = media(2, "copy.mp4")
        val group = DuplicateGroup("scan-status", listOf(first, second))
        val state = mutableStateOf(AppUiState(access = MediaAccess.FULL, catalogReady = true, items = group.items,
            duplicates = listOf(group), scan = ScanState(ScanPhase.PAUSED, 1, 2)))
        var resumed = false
        var restarted = false
        compose.setContent { GalliPickTheme {
            DuplicatesScreenContent(state.value, {}, {}, {},
                actions().copy(resumeScan = { resumed = true }, startScan = { restarted = true }))
        } }
        val list = compose.onNodeWithContentDescription("중복 파일 목록")
        list.performScrollToNode(hasText("검사를 일시정지했습니다", substring = true))
        compose.onNodeWithText("계속 검사").performClick()
        compose.runOnIdle {
            assertTrue(resumed)
            state.value = state.value.copy(scan = ScanState(ScanPhase.FAILED, 1, 2))
        }
        list.performScrollToNode(hasText("검사를 완료하지 못했습니다", substring = true))
        compose.onNodeWithText("검사 시작").performClick()
        compose.runOnIdle { assertTrue(restarted) }
    }

    @Test fun completedScanShowsOnlyHistoryWithoutAccessibleMedia() {
        val state = mutableStateOf(AppUiState(access = MediaAccess.NONE, scan = ScanState(ScanPhase.COMPLETE, 2, 2)))
        compose.setContent { GalliPickTheme {
            DuplicatesScreenContent(state.value, {}, {}, {}, actions())
        } }
        compose.onNodeWithText("미디어 접근이 필요합니다").assertIsDisplayed()
        compose.onNodeWithText("이전 검사 기록", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("검사 완료 · 2개 확인").assertDoesNotExist()
        compose.onNodeWithText("다시 검사").assertDoesNotExist()
        compose.onNodeWithContentDescription("중복 검사 진행률").assertDoesNotExist()
    }

    @Test fun duplicateScanOpensAppSettingsWhenThePermissionPromptCannotBeShown() {
        var permissionsRequested = 0
        var settingsOpened = 0
        compose.setContent { GalliPickTheme {
            DuplicatesScreenContent(AppUiState(access = MediaAccess.NONE), {}, {}, { permissionsRequested++ }, actions(),
                openPermissionSettings = { settingsOpened++ })
        } }
        compose.onNodeWithText("접근 허용").assertDoesNotExist()
        compose.onNodeWithText("앱 권한 설정").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(0, permissionsRequested)
            assertEquals(1, settingsOpened)
        }
    }

    @Test fun duplicateResultsKeepThePartialPermissionScopeAndDoNotUseAStaleCatalog() {
        val group = DuplicateGroup("partial-catalog", listOf(media(1, "one.mp4"), media(2, "two.mp4")))
        val state = mutableStateOf(AppUiState(access = MediaAccess.PARTIAL, items = group.items,
            duplicates = listOf(group), catalogReady = true, scan = ScanState(ScanPhase.COMPLETE, 2, 2)))
        var changedAccess = false
        compose.setContent { GalliPickTheme {
            DuplicatesScreenContent(state.value, {}, {}, { changedAccess = true }, actions())
        } }
        compose.onNodeWithText("접근 범위 변경").assertIsDisplayed().performClick()
        compose.onNodeWithText("접근을 허용한 사진·동영상만", substring = true).assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(changedAccess)
            state.value = state.value.copy(catalogReady = false)
        }
        compose.onNodeWithText("미디어를 불러오고 있습니다").assertIsDisplayed()
        compose.onNodeWithContentDescription("중복 파일 목록").assertDoesNotExist()
    }

    @Test fun singleFileComparisonPrioritizesTheKeeperAndFoldsHashDetails() {
        val keeper = media(1, "same.mp4").copy(relativePath = "DCIM/Camera/")
        val copy = media(2, "same.mp4")
        val group = DuplicateGroup("fixture-sha256-should-be-collapsed", listOf(keeper, copy))
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.9f)) {
                Box(Modifier.requiredSize(360.dp, 760.dp)) {
                    DuplicateCompareContent(group, keeper.uri, emptySet(), emptySet(), {}, {},
                        { _, _ -> }, {}, { _, _ -> }, initialItemUri = copy.uri)
                }
            }
        } }
        compose.onNodeWithContentDescription("선택 파일 남길 파일로 지정").assertIsDisplayed()
        compose.onNodeWithText("남길 파일").assertIsDisplayed()
        compose.onNodeWithText(group.hash).assertDoesNotExist()
        compose.onNodeWithText("고급 검사 정보").performScrollTo().performClick()
        compose.onNodeWithText(group.hash).assertExists()
    }

    @Test fun singlePhotoAtFitLetsSwipeScrollComparison() = withLocalComparisonPhotos { group ->
        val original = group.items.first()
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    Box(Modifier.requiredSize(360.dp, 560.dp)) {
                        DuplicateCompareContent(group, original.uri, emptySet(), emptySet(),
                            {}, {}, { _, _ -> }, {}, { _, _ -> })
                    }
                }
            }
        }
        val preview = waitForComparisonPhoto("사진 미리보기: ${original.displayName}")
        preview.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "100%"))
        assertSwipeUpScrollsComparison(preview)

        compose.onNodeWithContentDescription("사진 확대").performScrollTo().performClick()
        preview.performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "150%"))
        val beforePan = comparisonScrollPosition()
        preview.performTouchInput { swipeUp(startY = centerY + 16f, endY = centerY - 16f) }
        assertEquals("A short drag at 150% should pan within the photo",
            beforePan, comparisonScrollPosition(), .5f)
        assertSwipeUpScrollsComparison(preview)
    }

    @Test fun abPhotosAtFitLetSwipeScrollComparison() = withLocalComparisonPhotos { group ->
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    Box(Modifier.requiredSize(360.dp, 560.dp)) {
                        DuplicateCompareContent(group, group.items.first().uri, emptySet(), emptySet(),
                            {}, {}, { _, _ -> }, {}, { _, _ -> })
                    }
                }
            }
        }
        compose.onNodeWithText("두 장 비교").performClick()
        waitForComparisonPhoto("A 사진: ${group.items[0].displayName}")
        waitForComparisonPhoto("B 사진: ${group.items[1].displayName}")
        val preview = compose.onNodeWithTag("AB-A-preview")
        preview.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "100% 확대"))
        assertSwipeUpScrollsComparison(preview)

        compose.onNodeWithContentDescription("겹쳐 보기 비교 모드").performScrollTo().performClick()
        val sliderPreview = compose.onNodeWithTag("AB-slider-preview")
        val divider = compose.onNodeWithContentDescription("A/B 슬라이더 위치")
        sliderPreview.performScrollTo().assertIsDisplayed()
        val startDivider = divider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        val beforeSwipe = comparisonScrollPosition()
        sliderPreview.performTouchInput { swipeRight() }
        val movedDivider = divider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        assertTrue("A horizontal swipe should move the comparison divider", movedDivider > startDivider)
        assertEquals("A horizontal swipe should leave the outer viewport in place",
            beforeSwipe, comparisonScrollPosition(), .5f)
        assertSwipeUpScrollsComparison(sliderPreview)
        assertEquals("A vertical swipe should leave the divider in place", movedDivider,
            divider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, .01f)

        val link = compose.onNodeWithContentDescription("함께 확대·이동")
        link.performScrollTo().assertIsOn()
        val zoom = compose.onNodeWithContentDescription("A/B 확대")
        zoom.performScrollTo().performClick()
        val zoomed = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "150% 확대")
        compose.onNodeWithTag("AB-A-preview").assert(zoomed)
        compose.onNodeWithTag("AB-B-preview").assert(zoomed)
        link.performScrollTo().performClick().assertIsOff()
        compose.onNodeWithContentDescription("B 확대 대상").performScrollTo().performClick()
        zoom.performScrollTo().performClick()
        compose.onNodeWithTag("AB-A-preview").assert(zoomed)
        compose.onNodeWithTag("AB-B-preview")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "225% 확대"))
    }

    @Test fun twoPhotoComparisonKeepsDefaultPairAndOmitsPicker() {
        val keeper = photo(1, "original.jpg")
        val candidate = photo(2, "copy.jpg")
        val group = DuplicateGroup("two-photo-comparison", listOf(keeper, candidate))
        var selectionToggles = 0
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    Box(Modifier.requiredSize(360.dp, 570.dp)) {
                        DuplicateCompareContent(group, keeper.uri, emptySet(), emptySet(),
                            {}, {}, { _, _ -> }, { selectionToggles++ }, { _, _ -> }, initialItemUri = candidate.uri)
                    }
                }
            }
        }
        compose.onNodeWithText("두 장 비교").performClick()
        compose.onAllNodesWithText("A · ${keeper.displayName}").onFirst().assertExists()
        compose.onAllNodesWithText("B · ${candidate.displayName}").onFirst().assertExists()
        compose.onNodeWithText("비교할 사진 변경").assertDoesNotExist()
        compose.onNodeWithContentDescription("A 휴지통 대상에 추가").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, selectionToggles) }
    }

    @Test fun threePhotoComparisonChangesSlotsWithoutSelectingCleanupCandidates() {
        val keeper = photo(1, "original.jpg")
        val candidate = photo(2, "copy-02.jpg")
        val replacement = photo(3, "copy-03.jpg")
        val group = DuplicateGroup("three-photo-comparison", listOf(keeper, candidate, replacement))
        val selected = mutableStateOf(emptySet<String>())
        var opened: MediaItem? = null
        var excluded: Pair<MediaItem, Boolean>? = null
        var selectionToggles = 0
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1.6f)) {
                    Box(Modifier.requiredSize(340.dp, 600.dp)) {
                        DuplicateCompareContent(group, keeper.uri, selected.value, emptySet(), {},
                            { opened = it }, { _, _ -> }, { uri ->
                                selectionToggles++
                                selected.value = if (uri in selected.value) selected.value - uri else selected.value + uri
                            }, { item, protect -> excluded = item to protect })
                    }
                }
            }
        }
        compose.onNodeWithText("두 장 비교").performClick()
        compose.onNodeWithText("비교할 사진 변경").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("왼쪽 사진").assertIsDisplayed()
        compose.onNodeWithText("오른쪽 사진").assertIsDisplayed().performClick()
        compose.onNodeWithText(replacement.displayName).performScrollTo().performClick()
        compose.onNodeWithText("오른쪽 사진").assertDoesNotExist()
        compose.onAllNodesWithText("A · ${keeper.displayName}").onFirst().assertExists()
        compose.onAllNodesWithText("B · ${replacement.displayName}").onFirst().assertExists()
        compose.onAllNodesWithText("B · ${candidate.displayName}").assertCountEquals(0)

        compose.onNodeWithText("비교할 사진 변경").performScrollTo().performClick()
        compose.onNodeWithText("왼쪽 사진").assertIsSelected()
        compose.onNodeWithText(candidate.displayName).performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()
        compose.onAllNodesWithText("A · ${candidate.displayName}").onFirst().assertExists()
        compose.onAllNodesWithText("B · ${replacement.displayName}").onFirst().assertExists()
        compose.runOnIdle {
            assertEquals(0, selectionToggles)
            assertTrue(selected.value.isEmpty())
            assertNull(excluded)
            assertNull(opened)
        }
        compose.onNodeWithText("휴지통 대상 · 선택됨").assertDoesNotExist()
        compose.onNodeWithContentDescription("B 휴지통 대상에 추가").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("휴지통 대상 · 선택됨").assertExists()
        compose.runOnIdle { assertEquals(setOf(replacement.uri), selected.value) }
        compose.onNodeWithContentDescription("B 선택 해제").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("휴지통 대상 · 선택됨").assertDoesNotExist()
        compose.runOnIdle { assertTrue(selected.value.isEmpty()) }
        compose.onNodeWithContentDescription("B 정리에서 제외").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("B 다른 앱에서 열기").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(replacement to true, excluded)
            assertEquals(replacement, opened)
        }
    }

    @Test fun deepGroupPositionSurvivesCatalogRevalidation() {
        val groups = (0 until 40).map { index -> DuplicateGroup("group-$index", listOf(media(index * 2L, "keep-$index.mp4"), media(index * 2L + 1, "copy-$index.mp4"))) }
        val populated = AppUiState(access = MediaAccess.FULL, catalogReady = true, items = groups.flatMap { it.items }, duplicates = groups)
        val state = mutableStateOf(populated)
        compose.setContent { GalliPickTheme { DuplicatesScreenContent(state.value, {}, {}, {}, actions()) } }
        val group35Description = "중복 묶음 36 파일 가로 목록"
        compose.onNodeWithContentDescription("중복 파일 목록").performScrollToNode(hasContentDescription(group35Description))
        compose.onNodeWithContentDescription(group35Description).performScrollToNode(hasText("copy-35.mp4"))
        compose.onNodeWithText("copy-35.mp4").assertIsDisplayed()
        compose.runOnIdle { state.value = populated.copy(loading = true, items = emptyList(), duplicates = emptyList()) }
        compose.onNodeWithText("미디어를 불러오고 있습니다").assertIsDisplayed()
        compose.runOnIdle { state.value = populated }
        val restoredNearDeepGroup = (31..37).any { number ->
            compose.onAllNodesWithText("중복 묶음 $number · 2개").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("Revalidation must restore the viewport near the previous deep group", restoredNearDeepGroup)
        compose.onNodeWithContentDescription("중복 파일 목록").performScrollToNode(hasContentDescription(group35Description))
        compose.onNodeWithContentDescription(group35Description).performScrollToNode(hasText("copy-35.mp4"))
        compose.onNodeWithText("copy-35.mp4").assertIsDisplayed()
    }

    @Test fun protectionRevalidationKeepsComparisonOpenButDisablesChanges() {
        val keeper = media(1, "first.mp4")
        val copy = media(2, "second.mp4")
        val group = DuplicateGroup("same", listOf(keeper, copy))
        val state = mutableStateOf(AppUiState(access = MediaAccess.FULL, catalogReady = true, items = group.items, duplicates = listOf(group), duplicateKeepers = mapOf(group.hash to keeper.uri)))
        compose.setContent { GalliPickTheme { DuplicatesScreenContent(state.value, {}, {}, {}, actions(protect = { item, protected ->
            state.value = state.value.copy(duplicates = emptyList(), items = state.value.items.map { if (it.uri == item.uri) it.copy(isProtected = protected) else it })
        })) } }
        compose.onNodeWithContentDescription("중복 파일 목록").performScrollToNode(hasContentDescription("중복 묶음 1 비교"))
        compose.onNodeWithContentDescription("중복 묶음 1 비교").performClick()
        compose.onNodeWithContentDescription("중복 파일 가로 비교 목록").performScrollToNode(hasContentDescription("second.mp4 비교 대상"))
        compose.onNodeWithContentDescription("second.mp4 비교 대상").performClick()
        scrollComparisonControlIntoView("선택 파일 정리에서 제외").assertIsEnabled().performClick()
        compose.runOnIdle { assertTrue(state.value.items.first { it.uri == copy.uri }.isProtected) }
        compose.onNodeWithContentDescription("비교 닫기").assertIsDisplayed()
        compose.onNodeWithContentDescription("중복 결과 확인 중").assertIsDisplayed()
        scrollComparisonControlIntoView("선택 파일 제외 해제").assertIsNotEnabled()
        compose.onNodeWithContentDescription("선택 파일 정리 후보 선택").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(duplicates = listOf(group.copy(items = state.value.items))) }
        compose.onNodeWithContentDescription("중복 결과 확인 중").assertDoesNotExist()
        compose.onNodeWithContentDescription("선택 파일 제외 해제").assertIsEnabled()
    }

    @Test fun changedFileIdentityClosesAnUnverifiedComparison() {
        val group = DuplicateGroup("old-version", listOf(media(1, "first.mp4"), media(2, "second.mp4")))
        val state = mutableStateOf(AppUiState(access = MediaAccess.FULL, catalogReady = true, items = group.items, duplicates = listOf(group)))
        compose.setContent { GalliPickTheme { DuplicatesScreenContent(state.value, {}, {}, {}, actions()) } }
        compose.onNodeWithContentDescription("중복 파일 목록").performScrollToNode(hasContentDescription("중복 묶음 1 비교"))
        compose.onNodeWithContentDescription("중복 묶음 1 비교").performClick()
        compose.onNodeWithContentDescription("비교 닫기").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(duplicates = emptyList(), items = group.items.mapIndexed { index, item -> if (index == 1) item.copy(generationModified = 1) else item }) }
        compose.onNodeWithContentDescription("비교 닫기").assertDoesNotExist()
    }

    @Test fun closingComparisonDuringProtectionRevalidationKeepsTheDeepGroupPosition() {
        val groups = (0 until 40).map { index -> DuplicateGroup("position-$index", listOf(media(index * 2L, "keep-$index.mp4"), media(index * 2L + 1, "copy-$index.mp4"))) }
        val state = mutableStateOf(AppUiState(access = MediaAccess.FULL, catalogReady = true, items = groups.flatMap { it.items }, duplicates = groups))
        compose.setContent { GalliPickTheme { DuplicatesScreenContent(state.value, {}, {}, {}, actions(protect = { item, protected ->
            state.value = state.value.copy(duplicates = emptyList(), items = state.value.items.map { if (it.uri == item.uri) it.copy(isProtected = protected) else it })
        })) } }
        compose.onNodeWithContentDescription("중복 파일 목록").performScrollToNode(hasContentDescription("중복 묶음 36 비교"))
        compose.onNodeWithContentDescription("중복 묶음 36 비교").performClick()
        compose.onNodeWithContentDescription("중복 파일 가로 비교 목록").performScrollToNode(hasContentDescription("copy-35.mp4 비교 대상"))
        compose.onNodeWithContentDescription("copy-35.mp4 비교 대상").performClick()
        scrollComparisonControlIntoView("선택 파일 정리에서 제외").assertIsEnabled().performClick()
        compose.runOnIdle { assertTrue(state.value.items.any { it.isProtected && it.uri in groups[35].items.map { file -> file.uri } }) }
        compose.onNodeWithContentDescription("중복 결과 확인 중").assertIsDisplayed()
        compose.onNodeWithContentDescription("비교 닫기").performClick()
        compose.onNodeWithText("중복 결과를 확인하고 있습니다").assertIsDisplayed()
        compose.runOnIdle {
            val live = state.value.items.associateBy { it.uri }
            state.value = state.value.copy(duplicates = groups.map { it.copy(items = it.items.map { old -> live.getValue(old.uri) }) })
        }
        compose.onNodeWithContentDescription("중복 묶음 36 비교").assertIsDisplayed()
    }

    private fun scrollComparisonControlIntoView(description: String): SemanticsNodeInteraction {
        val control = compose.onNodeWithContentDescription(description).performScrollTo()
        val body = compose.onNode(hasScrollAction() and hasAnyDescendant(hasContentDescription("선택 파일 파일 비교 패널")))
        repeat(10) {
            if (runCatching { control.assertIsDisplayed() }.isSuccess) return control
            val aboveBody = control.fetchSemanticsNode().positionInRoot.y < body.fetchSemanticsNode().boundsInRoot.top
            body.performTouchInput { if (aboveBody) swipeDown() else swipeUp() }
        }
        return control.assertIsDisplayed()
    }

    private fun waitForComparisonPhoto(description: String): SemanticsNodeInteraction {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
        }
        return compose.onNodeWithContentDescription(description)
    }

    private fun comparisonScrollPosition(): Float =
        compose.onNodeWithTag("duplicate-comparison-content")
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun assertSwipeUpScrollsComparison(preview: SemanticsNodeInteraction) {
        preview.performScrollTo().assertIsDisplayed()
        val beforeSwipe = comparisonScrollPosition()
        preview.performTouchInput { swipeUp() }
        assertTrue("An upward gesture on the preview should scroll the comparison viewport",
            comparisonScrollPosition() > beforeSwipe)
    }

    private fun withLocalComparisonPhotos(block: (DuplicateGroup) -> Unit) {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val jpeg = Stage7aFixtureMedia.sceneJpeg(3)
        val files = mutableListOf<File>()
        try {
            val items = (1L..2L).map { index ->
                val file = File.createTempFile("compare-gesture-", ".jpg", cache)
                files += file
                file.writeBytes(jpeg)
                photo(index, "fixture-$index.jpg").copy(uri = Uri.fromFile(file).toString(), sizeBytes = file.length())
            }
            block(DuplicateGroup("comparison-gesture-fixture", items))
        } finally {
            files.forEach(File::delete)
        }
    }

    private fun photo(id: Long, name: String) =
        media(id, name).copy(uri = "file:///missing-duplicate-$id.jpg", kind = MediaKind.PHOTO, mimeType = "image/jpeg")

    private fun actions(recommended: () -> Unit = {}, toggle: (String) -> Unit = {}, clear: () -> Unit = {}, protect: (MediaItem, Boolean) -> Unit = { _, _ -> }) =
        DuplicatesScreenActions({}, {}, {}, recommended, toggle, clear, { _, _ -> }, protect, {})

    private fun media(id: Long, name: String) = MediaItem("file:///missing-duplicate-$id.mp4", id, "test", name, MediaKind.VIDEO, "video/mp4", "Download/",
        1024, 1920, 1080, 60_000, id, id, id)
}
