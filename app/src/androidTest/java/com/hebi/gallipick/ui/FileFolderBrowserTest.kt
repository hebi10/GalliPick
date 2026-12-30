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
import com.hebi.gallipick.domain.MediaFilter
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.MediaQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FileFolderBrowserTest {
    @get:Rule val compose = createComposeRule()

    private fun photo(id: Long) = MediaItem(
        "content://fixture/$id", id, "external_primary", "image-$id.jpg", MediaKind.PHOTO,
        "image/jpeg", "DCIM/Camera/", 1024L, 400, 300, 0L, id, id, id,
    )

    private val media = listOf(
        photo(6), photo(5), photo(4).copy(isProtected = true), photo(3).copy(isFavorite = true),
        photo(2).copy(volume = "AB-CD"), photo(1).copy(relativePath = "DCIM/Camera/Trip/"),
    )
    private val state = mutableStateOf(AppUiState(
        access = MediaAccess.PARTIAL, items = media, filtered = media, catalogReady = true,
    ))
    private val reviewed = mutableListOf<List<MediaItem>>()
    private val camera = "내부 저장공간 · DCIM/Camera 열기"

    private fun show(
        direct: Boolean = false, largeText: Boolean = false, search: Boolean = false,
        cloud: Boolean = false, folderShortcut: Boolean = false,
    ) {
        val actions = FilesScreenActions(
            setFilter = { filter ->
                state.value = state.value.copy(filter = filter, filtered = MediaQuery.apply(media, filter))
            },
            selectAll = { items -> state.value = state.value.copy(selected = items.map { it.uri }.toSet()) },
            toggleSelection = { error("Unexpected automatic selection") },
            clearSelection = { state.value = state.value.copy(selected = emptySet()) },
            savePreset = {}, deletePreset = {}, setProtected = { _, _ -> }, refresh = {},
            setFileFolderView = { state.value = state.value.copy(fileFolderView = it) },
            individualProtection = kotlinx.coroutines.flow.flowOf(setOf(photo(4).uri)),
            setFolderProtection = { path, enabled ->
                val current = state.value.protectedFolders
                state.value = state.value.copy(protectedFolders = if (enabled) current + path else current - path)
            },
        )
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(1f, if (largeText) 1.6f else 1f)) {
                Box(Modifier.requiredSize(320.dp, 740.dp)) {
                    FilesScreenContent(
                        state.value, false, { reviewed.add(it) }, {}, {}, actions,
                        showSearch = search, openFilesDirectly = direct, openFoldersDirectly = folderShortcut,
                        cloudFiles = CloudFilesUiState(enabled = cloud),
                    )
                }
            }
        } }
    }

    private fun waitForImpact() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("저장소 2곳 · 하위 폴더 1개 · 파일 6개").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForCamera() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription(camera).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun explicitFolderSelectionOnlyReviewsEligibleDirectFilesAndBackClearsSelection() {
        show()
        compose.onNodeWithContentDescription("파일 추가 작업").performClick()
        compose.onNodeWithText("기기 폴더 보기").performClick()
        waitForCamera()
        compose.onNodeWithText("허용한 기기 파일만 표시합니다.").assertIsDisplayed()
        compose.onNodeWithText("선택 가능", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription(camera).assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle {
            assertTrue(!state.value.fileFolderView)
            assertTrue(state.value.selected.isEmpty())
            assertTrue(reviewed.isEmpty())
        }
        compose.onNodeWithContentDescription("선택 가능한 파일 2개 모두 선택").performClick()
        compose.onNode(hasText("휴지통") and hasAnyAncestor(hasTestTag("files-selection-actions"))).performClick()
        compose.runOnIdle { assertEquals(listOf(media.take(2)), reviewed) }
        compose.onNodeWithContentDescription("폴더 목록으로").performClick()
        waitForCamera()
        compose.runOnIdle {
            assertTrue(state.value.selected.isEmpty())
            assertEquals(MediaFilter(), state.value.filter)
        }
        compose.onNodeWithContentDescription("전체 파일 보기").performClick()
        compose.runOnIdle { assertTrue(!state.value.fileFolderView) }
        compose.onNodeWithContentDescription("미디어 파일 목록").assertExists()
    }

    @Test fun protectionNeedsExplicitConsentAndClearsOnlyTheSelection() {
        show()
        compose.onNodeWithContentDescription("기기 폴더별로 보기").performClick()
        waitForCamera()
        compose.onNodeWithContentDescription(camera).performClick()
        compose.onNodeWithText("폴더 보호").performClick()
        compose.onNodeWithText("같은 경로와 하위 폴더", substring = true).assertExists()
        waitForImpact()
        compose.onNodeWithText("취소").performClick()
        compose.runOnIdle { assertTrue(state.value.protectedFolders.isEmpty()) }
        compose.onNodeWithContentDescription("선택 가능한 파일 2개 모두 선택").performClick()
        compose.onNodeWithText("폴더 보호").performClick()
        waitForImpact()
        compose.onNodeWithText("보호하기").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("폴더 보호 해제").fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle {
            assertEquals(setOf("DCIM/Camera/"), state.value.protectedFolders)
            assertTrue(state.value.selected.isEmpty())
            assertEquals(media, state.value.items)
            assertTrue(reviewed.isEmpty())
        }
        compose.onNodeWithText("폴더 보호 해제").performClick()
        compose.onNodeWithText("취소").performClick()
        compose.runOnIdle { assertEquals(setOf("DCIM/Camera/"), state.value.protectedFolders) }
        compose.onNodeWithText("폴더 보호 해제").performClick()
        waitForImpact()
        compose.onNodeWithText("보호 해제 5개 · 다른 보호 유지 1개").assertExists()
        compose.onNodeWithText("보호 해제").performClick()
        compose.runOnIdle { assertTrue(state.value.protectedFolders.isEmpty()) }
    }

    @Test fun rememberedModeSupportsLargeTextAndDoesNotExposeFoldersAfterRevocation() {
        state.value = state.value.copy(fileFolderView = true)
        show(largeText = true)
        waitForCamera()
        compose.onNodeWithContentDescription("폴더 정렬 선택").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("파일 많은 순").performClick()
        compose.onNodeWithContentDescription(camera).performClick()
        compose.onNodeWithContentDescription("폴더 목록으로").assertWidthIsAtLeast(48.dp)
        compose.runOnIdle { state.value = state.value.copy(access = MediaAccess.NONE) }
        compose.onNodeWithContentDescription("폴더 목록으로").assertDoesNotExist()
        compose.onNodeWithText("Camera", substring = true).assertDoesNotExist()
        compose.onNodeWithText("미디어 접근이 필요합니다").assertExists()
    }

    @Test fun inFolderSearchCannotExpandToOtherVolumesOrDescendants() {
        state.value = state.value.copy(fileFolderView = true)
        show(search = true)
        waitForCamera()
        compose.onNodeWithContentDescription(camera).performClick()
        val input = compose.onNodeWithContentDescription("파일 이름 또는 폴더 검색")
        input.performTextInput("image-2")
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("조건에 맞는 파일이 없습니다").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("image-2.jpg").assertDoesNotExist()
        compose.onNodeWithContentDescription("폴더 목록으로").assertExists()
        input.performTextReplacement("image-6")
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription("선택 가능한 파일 1개 모두 선택")
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { assertTrue(state.value.selected.isEmpty()) }
    }

    @Test fun switchingLocationDiscardsFolderSelectionBeforeOtherDeviceFilesAppear() {
        state.value = state.value.copy(fileFolderView = true)
        show(cloud = true)
        waitForCamera()
        compose.onNodeWithContentDescription(camera).performClick()
        compose.onNodeWithContentDescription("선택 가능한 파일 2개 모두 선택").performClick()
        compose.onNodeWithTag("files-source-filter").performScrollTo().performClick()
        compose.onNodeWithTag("files-source-all").performClick()
        compose.onNodeWithContentDescription("폴더 목록으로").assertDoesNotExist()
        compose.onNodeWithContentDescription("선택 가능한 파일 4개 모두 선택").assertExists()
        compose.runOnIdle {
            assertTrue(state.value.selected.isEmpty())
            assertTrue(reviewed.isEmpty())
        }
    }

    @Test fun folderShortcutUsesTemporaryFiltersAndOnlySavesAnExplicitPreference() {
        val saved = MediaFilter(query = "missing")
        state.value = state.value.copy(filter = saved, filtered = emptyList())
        show(search = true, folderShortcut = true)
        waitForCamera()
        compose.runOnIdle {
            assertTrue(!state.value.fileFolderView)
            assertEquals(saved, state.value.filter)
        }
        val query = compose.onNodeWithContentDescription("파일 이름 또는 폴더 검색")
        query.performTextInput("image-1")
        query.performImeAction()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription(camera).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithContentDescription("내부 저장공간 · DCIM/Camera/Trip 열기")
                    .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("항상 폴더로 열기").performScrollTo().performClick()
        compose.runOnIdle {
            assertTrue(state.value.fileFolderView)
            assertEquals(saved, state.value.filter)
        }
    }

    @Test fun explicitShortcutShowsFilesWithoutOverwritingThePreferredMode() {
        state.value = state.value.copy(fileFolderView = true)
        show(direct = true)
        compose.onNodeWithContentDescription("미디어 파일 목록").assertExists()
        compose.onNodeWithContentDescription("기기 폴더 목록").assertDoesNotExist()
        compose.runOnIdle { assertTrue(state.value.fileFolderView) }
    }
}
