package com.hebi.gallipick.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProtectedFolderSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun settingsIncludesOtherVolumesAndDescendantsAndCancelIsSafe() {
        val first = MediaItem("local", 1, "external_primary", "image.jpg", MediaKind.PHOTO,
            "image/jpeg", "Pictures/", 1024, 400, 300, 0, 1, 1, 1, isProtected = true)
        val files = listOf(first, first.copy(uri = "second", id = 2, volume = "A-B"),
            first.copy(uri = "child", id = 3, relativePath = "Pictures/Family/"))
        val state = AppUiState(access = MediaAccess.PARTIAL, items = files, catalogReady = true,
            protectedFolders = setOf("Pictures/"))
        val changes = mutableListOf<Pair<String, Boolean>>()
        compose.setContent {
            GalliPickTheme {
                ProtectedFolderSettings(state, flowOf(setOf(first.uri)),
                    { path, enabled -> changes += path to enabled }, {})
            }
        }
        fun openConfirmation() {
            compose.waitUntil(5_000) {
                compose.onAllNodesWithContentDescription("Pictures 보호 해제").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription("Pictures 보호 해제").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("보호 해제 2개 · 다른 보호 유지 1개").fetchSemanticsNodes().isNotEmpty()
            }
        }
        openConfirmation()
        compose.onNodeWithText("저장소 2곳 · 하위 폴더 1개 · 파일 3개").assertExists()
        compose.onNodeWithText("취소").performClick()
        compose.runOnIdle { assertTrue(changes.isEmpty()) }
        openConfirmation()
        compose.onNode(hasText("보호 해제") and hasAnyAncestor(isDialog())).performClick()
        compose.runOnIdle { assertEquals(listOf("Pictures/" to false), changes) }
    }
}
