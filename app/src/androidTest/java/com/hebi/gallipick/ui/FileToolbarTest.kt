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
import com.hebi.gallipick.domain.*
import com.hebi.gallipick.data.cloud.GallerySourceFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FileToolbarTest {
    @get:Rule val compose = createComposeRule()

    @Test fun defaultFiltersAndActionsFitOnePhoneRowWithAutomaticSizeGrouping() {
        val filter = mutableStateOf(MediaFilter(sortField = SortField.SIZE))
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(336.dp, 260.dp)) {
                    FileToolbar(filter.value, emptyList(), { filter.value = it }, {}, {}, {},
                        showSourceFilter = true, showSearch = false)
                }
            }
        } }
        val row = compose.onNodeWithContentDescription("파일 빠른 필터").getUnclippedBoundsInRoot()
        assertTrue("Quick controls must fit in one row", row.bottom - row.top <= 52.dp)
        listOf("files-kind-filter", "files-source-filter", "files-sort-size-desc").forEach { tag ->
            compose.onNodeWithTag(tag).assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        }
        compose.onNodeWithTag("files-sort-size-desc").assertIsSelected()
        compose.onNodeWithText("크기별 그룹").assertDoesNotExist()
        compose.runOnIdle { filter.value = filter.value.copy(groupMode = FileGroupMode.FOLDER) }
        compose.onNodeWithText("폴더별 그룹").assertIsDisplayed()
        compose.onNodeWithText("조건 지우기").performClick()
        compose.runOnIdle { assertEquals(MediaFilter(), filter.value) }
    }

    @Test fun compactToolbarExposesSearchAndFilterRowWithoutHidingFiles() {
        val all = (0..40).map { media(it.toLong()) }
        val searchVisible = mutableStateOf(false)
        val listView = mutableStateOf(false)
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1.6f)) {
                Box(Modifier.requiredSize(320.dp, 280.dp)) {
                    FilesScreenContent(
                        AppUiState(access = MediaAccess.FULL, items = all, filtered = all, fileListView = listView.value),
                        false, {}, {}, {}, actions().copy(setFileListView = { listView.value = it }),
                        showSearch = searchVisible.value, cloudFiles = CloudFilesUiState(enabled = true),
                    )
                }
            }
        } }
        val toolbar = compose.onNodeWithContentDescription("파일 도구 모음").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithContentDescription("미디어 유형 선택").assertExists()
        compose.onNodeWithTag("files-kind-filter").assertIsDisplayed()
        assertTrue("File actions should stay grouped in a single row", toolbar.height <= 56f)
        compose.onNodeWithContentDescription("파일 검색").assertDoesNotExist()
        val input = compose.onNodeWithContentDescription("파일 이름 또는 폴더 검색")
        input.assertDoesNotExist()
        compose.onNodeWithText("파일명·폴더").assertDoesNotExist()
        compose.onNodeWithTag("files-search-scope").assertDoesNotExist()
        compose.onNodeWithTag("files-source-filter").assertIsDisplayed()
        compose.onNodeWithText("유형: 전체").assertIsDisplayed()
        compose.onNodeWithTag("files-kind-filter").performClick()
        listOf("files-kind-all", "files-kind-photo", "files-kind-video")
            .forEach { compose.onNodeWithTag(it).assertExists() }
        compose.onNodeWithTag("files-kind-all").performClick()
        compose.onNodeWithContentDescription("파일 조건 선택").assertIsDisplayed()
        compose.onNodeWithContentDescription("정렬 기준 선택").assertDoesNotExist()
        compose.onNodeWithContentDescription("그룹 보기 선택").assertDoesNotExist()
        compose.onNodeWithContentDescription("목록 보기").performClick()
        compose.runOnIdle { assertTrue(listView.value) }
        compose.onNodeWithContentDescription("격자 보기").assertIsDisplayed()
        compose.onNodeWithContentDescription("파일 추가 작업").performClick()
        compose.onNodeWithText("조건 초기화").assertIsDisplayed()
        compose.onNodeWithText("격자 보기").performClick()
        compose.runOnIdle { assertEquals(false, listView.value) }
        compose.runOnIdle { searchVisible.value = true }
        input.performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("files-search-scope").performClick()
        compose.onNodeWithTag("files-search-scope-files").assertIsSelected()
        compose.onNodeWithTag("files-search-scope-ocr").assertIsNotSelected()
        compose.onNodeWithTag("files-search-scope-files").performClick()
        val grid = compose.onNodeWithContentDescription("미디어 파일 목록").fetchSemanticsNode().boundsInRoot
        assertTrue("The expanded search must leave usable media space", grid.height >= 60f)
        input.performTouchInput { swipeUp() }
        compose.onNodeWithTag("files-kind-filter").assertIsDisplayed()
    }

    @Test fun compactSearchScopeShowsCurrentModeAndSelectedMenuItem() {
        val mode = mutableStateOf(FileSearchMode.FILES)
        val searchVisible = mutableStateOf(true)
        val filter = mutableStateOf(MediaFilter(query = "travel"))
        val ocrQuery = mutableStateOf("서울")
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.7f, fontScale = 2f)) {
                Box(Modifier.requiredSize(320.dp, 420.dp)) {
                    FileToolbar(filter.value, emptyList(), { filter.value = it }, {}, {}, {},
                        searchMode = mode.value, onSearchModeChange = { mode.value = it },
                        ocrQuery = ocrQuery.value, onOcrQueryChange = { ocrQuery.value = it },
                        showSearch = searchVisible.value)
                }
            }
        } }
        compose.onNodeWithTag("files-search-scope").performClick()
        compose.onNodeWithTag("files-search-scope-ocr").performClick()
        compose.onNodeWithText("사진 속 글자").assertIsDisplayed()
        compose.onNodeWithContentDescription("사진 속 글자 검색").assertTextContains("서울")
        compose.onNodeWithTag("files-sort-size-desc").performClick().assertIsSelected()
        compose.onNodeWithContentDescription("사진 속 글자 검색").assertTextContains("서울")
        compose.runOnIdle { assertEquals(SortField.SIZE, filter.value.sortField) }
        compose.runOnIdle { searchVisible.value = false }
        compose.onNodeWithTag("files-search-scope").assertDoesNotExist()
        compose.onNode(hasText("사진 속 글자", substring = true) and hasText("서울", substring = true))
            .assertIsDisplayed()
        compose.runOnIdle { searchVisible.value = true }
        compose.onNodeWithTag("files-search-scope").performClick()
        compose.onNodeWithTag("files-search-scope-ocr").assertIsSelected()
        compose.onNodeWithTag("files-search-scope-files").assertIsNotSelected()
        compose.onNodeWithTag("files-search-scope-files").performClick()
        compose.onNodeWithContentDescription("파일 이름 또는 폴더 검색").assertTextContains("travel")
    }

    @Test fun openingSearchFocusesInputAndClosingKeepsAppliedConditionsVisible() {
        val searchVisible = mutableStateOf(false)
        val filter = mutableStateOf(MediaFilter(minSizeBytes = 104_857_600L))
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.7f)) {
                Box(Modifier.requiredSize(360.dp, 420.dp)) {
                    FileToolbar(filter.value, emptyList(), { filter.value = it }, {}, {}, {},
                        showSearch = searchVisible.value)
                }
            }
        } }
        val input = compose.onNodeWithContentDescription("파일 이름 또는 폴더 검색")

        input.assertDoesNotExist()
        compose.runOnIdle { searchVisible.value = true }
        input.assertIsFocused().performTextInput("travel")
        compose.runOnIdle { searchVisible.value = false }
        input.assertDoesNotExist()
        compose.onNode(hasText("travel", substring = true) and hasText("100 MB 이상", substring = true))
            .assertIsDisplayed()

        compose.onNodeWithText("조건 지우기").performClick()
        compose.runOnIdle { assertEquals(MediaFilter(), filter.value) }
    }

    @Test fun moreMenuEnablesIndividualSelectionWithoutSelectingExistingFiles() {
        val all = listOf(media(1), media(2))
        var selectionActions = 0
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.7f)) {
                Box(Modifier.requiredSize(360.dp, 650.dp)) {
                    FilesScreenContent(AppUiState(access = MediaAccess.FULL, items = all, filtered = all),
                        false, {}, {}, {}, actions().copy(selectAll = { selectionActions++ },
                            toggleSelection = { selectionActions++ }))
                }
            }
        } }
        val indicators = compose.onAllNodesWithTag("grid-selection-indicator", useUnmergedTree = true)

        indicators.assertCountEquals(0)
        compose.onNodeWithContentDescription("파일 추가 작업").performClick()
        compose.onNodeWithText("파일 선택").performClick()
        indicators.assertCountEquals(all.size)
        compose.onNodeWithTag("files-sort-size-desc").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(0, selectionActions) }
    }

    @Test fun mediaTypeDropdownPreservesFolderAndSizeConditions() {
        val filter = mutableStateOf(MediaFilter(folder = "DCIM/Camera/", minSizeBytes = 1024))
        compose.setContent {
            GalliPickTheme {
                Box(Modifier.requiredSize(420.dp, 200.dp)) {
                    FileToolbar(filter.value, emptyList(), { filter.value = it }, {}, {}, {})
                }
            }
        }
        compose.onNodeWithContentDescription("파일 이름 또는 폴더 검색").performTextInput("trip")
        compose.runOnIdle {
            assertEquals("trip", filter.value.query)
            assertEquals("DCIM/Camera/", filter.value.folder)
        }
        compose.onNodeWithTag("files-kind-filter").performClick()
        compose.onNodeWithTag("files-kind-video").performClick()
        compose.runOnIdle {
            assertEquals(MediaKind.VIDEO, filter.value.kind)
            assertEquals(1024L, filter.value.minSizeBytes)
        }
        compose.onNodeWithTag("files-kind-filter").performClick()
        compose.onNodeWithTag("files-kind-all").performClick()
        compose.runOnIdle { assertEquals(null, filter.value.kind) }
    }

    @Test fun sourceDropdownKeepsMediaTypeAndShowsTheCurrentLocation() {
        val initialFilter = MediaFilter(kind = MediaKind.PHOTO, folder = "DCIM/Camera/")
        val filter = mutableStateOf(initialFilter)
        val source = mutableStateOf(GallerySourceFilter.ALL)
        val gridView = mutableStateOf(true)
        compose.setContent {
            GalliPickTheme {
                Box(Modifier.requiredSize(360.dp, 240.dp)) {
                    FileToolbar(
                        filter.value, emptyList(), { filter.value = it }, {}, {}, {},
                        sourceFilter = source.value, showSourceFilter = true,
                        onSourceFilterChange = { source.value = it },
                        showSearch = false, gridView = gridView.value,
                        onGridViewChange = { gridView.value = it },
                    )
                }
            }
        }
        compose.onNodeWithTag("files-source-filter").assertIsDisplayed().performClick()
        compose.onNodeWithTag("files-source-cloud").performClick()
        compose.onNodeWithText("위치: 클라우드").assertIsDisplayed()
        compose.onAllNodesWithText("클라우드", substring = true).assertCountEquals(1)
        compose.onNodeWithText("DCIM/Camera").assertIsDisplayed()
        compose.onNodeWithContentDescription("목록 보기").performClick()
        compose.onNodeWithContentDescription("격자 보기").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(GallerySourceFilter.CLOUD, source.value)
            assertEquals(initialFilter, filter.value)
        }
        compose.onNodeWithText("조건 지우기").performClick()
        compose.runOnIdle {
            assertEquals(GallerySourceFilter.ALL, source.value)
            assertEquals(MediaFilter(), filter.value)
        }
    }

    @Test fun filterSortChangesRealOrderAndPreservesCompatibleConditions() {
        val small = media(1).copy(displayName = "trip-small.mp4", sizeBytes = 2_000, durationMs = 30_000)
        val large = media(2).copy(displayName = "trip-large.mp4", sizeBytes = 8_000, durationMs = 600_000)
        val all = listOf(small, large, media(3).copy(displayName = "excluded.mp4"))
        val filter = MediaFilter(query = "trip", folder = small.relativePath, minSizeBytes = 1024)
        val state = mutableStateOf(AppUiState(access = MediaAccess.FULL, items = all, filter = filter, filtered = MediaQuery.apply(all, filter)))
        compose.setContent { GalliPickTheme {
            FilesScreenContent(state.value, false, {}, {}, {}, actions { next ->
                state.value = state.value.copy(filter = next, filtered = MediaQuery.apply(all, next))
            })
        } }
        applySort("촬영일", "파일 크기", "내림차순")
        compose.onNodeWithText("용량 큰 순", substring = true).assertIsSelected()
        compose.runOnIdle {
            assertEquals(filter.copy(sortField = SortField.SIZE), state.value.filter)
            assertEquals(listOf(large, small), state.value.filtered)
        }
        applySort("파일 크기", "동영상 길이", "오름차순")
        compose.onNodeWithTag("files-sort-size-desc").assertIsNotSelected()
        compose.runOnIdle {
            assertEquals(MediaKind.VIDEO, state.value.filter.kind)
            assertEquals("trip", state.value.filter.query)
            assertEquals(listOf(small, large), state.value.filtered)
        }
        compose.onNode(galleryFile(small.displayName)).assertIsDisplayed()
        compose.onNode(galleryFile(large.displayName)).assertIsDisplayed()
    }

    @Test fun largestFirstReordersMatchingFilesAndSecondTapOpensCurrentSortOptions() {
        val small = media(1).copy(sizeBytes = 2_000)
        val large = media(2).copy(sizeBytes = 8_000)
        val all = listOf(small, media(3).copy(relativePath = "Downloads/"), large)
        val initial = MediaFilter(kind = MediaKind.VIDEO, query = "file", folder = small.relativePath,
            fromDateMs = 50, toDateMs = 500, groupMode = FileGroupMode.FOLDER,
            sortField = SortField.SIZE, sortDirection = SortDirection.ASCENDING)
        val filter = mutableStateOf(initial)
        compose.setContent { GalliPickTheme {
            FilesScreenContent(
                AppUiState(access = MediaAccess.FULL, items = all, filter = filter.value,
                    filtered = MediaQuery.apply(all, filter.value), fileListView = true),
                false, {}, {}, {}, actions { filter.value = it },
            )
        } }
        val sort = compose.onNodeWithTag("files-sort-size-desc")
        sort.assertIsNotSelected().performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(initial.copy(sortDirection = SortDirection.DESCENDING), filter.value) }
        val largeRow = compose.onNode(galleryFile(large.displayName)).fetchSemanticsNode()
        val smallRow = compose.onNode(galleryFile(small.displayName)).fetchSemanticsNode()
        compose.runOnIdle {
            assertTrue(largeRow.boundsInRoot.top < smallRow.boundsInRoot.top)
        }
        sort.performClick()
        compose.onNodeWithText("파일 크기  ▾").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("취소").performClick()
        sort.assertIsSelected()
        compose.runOnIdle { assertEquals(initial.copy(sortDirection = SortDirection.DESCENDING), filter.value) }
    }

    private fun applySort(current: String, field: String, direction: String) {
        compose.onNodeWithContentDescription("파일 조건 선택").performClick()
        compose.onNodeWithText("$current  ▾").performScrollTo().performClick()
        compose.onNodeWithText(field).performScrollTo().performClick()
        compose.onNodeWithText(direction).performScrollTo().performClick()
        compose.onNodeWithText("필터 적용").performClick()
    }

    private fun actions(change: (MediaFilter) -> Unit = {}) = FilesScreenActions(change, {}, {}, {}, {}, {}, { _, _ -> }, {})
    private fun media(id: Long) = MediaItem("content://fixture/$id", id, "external_primary", "file-$id.mp4", MediaKind.VIDEO,
        "video/mp4", "DCIM/Camera/", 1024, 1920, 1080, 60_000, 100, 100, 100)
}
