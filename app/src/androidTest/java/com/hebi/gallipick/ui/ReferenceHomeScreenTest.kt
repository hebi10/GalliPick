package com.hebi.gallipick.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.DuplicateGroup
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.ScanPhase
import com.hebi.gallipick.domain.ScanState
import com.hebi.gallipick.domain.MediaFilter
import com.hebi.gallipick.domain.SortDirection
import com.hebi.gallipick.domain.SortField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReferenceHomeScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val exampleState = AppUiState(
        access = MediaAccess.FULL,
        totalStorageBytes = 128L * 1024 * 1024 * 1024,
        freeStorageBytes = 32L * 1024 * 1024 * 1024,
    )

    @Test fun homeFourReferenceTilesUseExistingFeaturesAndHonestFilters() {
        val filters = mutableListOf<MediaFilter>()
        var duplicateOpens = 0
        var cleanupOpens = 0
        compose.setContent {
            GalliPickTheme {
                HomeScreen(exampleState, {}, { filters.add(it) }, { duplicateOpens++ }, { cleanupOpens++ })
            }
        }

        compose.onNode(hasText("파일 둘러보기") and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasText("사진·동영상 중복 찾기") and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasText("용량 큰 파일") and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasText("오래된 파일") and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithText("정리 도구 보기").performScrollTo().performClick()

        compose.runOnIdle {
            assertEquals(1, duplicateOpens)
            assertEquals(1, cleanupOpens)
            assertEquals(3, filters.size)
            assertEquals(MediaFilter(), filters[0])
            assertEquals(100L * 1024 * 1024, filters[1].minSizeBytes)
            assertEquals(SortField.SIZE, filters[1].sortField)
            assertEquals(1L, filters[2].fromDateMs)
            assertEquals(SortField.CAPTURED, filters[2].sortField)
            assertEquals(SortDirection.ASCENDING, filters[2].sortDirection)
            assertTrue((filters[2].toDateMs ?: 0L) > 0L)
            assertTrue((filters[2].toDateMs ?: Long.MAX_VALUE) <= System.currentTimeMillis())
        }
    }

    @Test fun completedScanOnlyShowsActionableCopiesAndOpensResults() {
        val keep = MediaItem("content://media/1", 1, "external", "one.jpg", MediaKind.PHOTO, "image/jpeg",
            "DCIM/", 4096L, 100, 100, 0, 1, 2, 3)
        val copies = listOf(keep, keep.copy(uri = "content://media/2", id = 2),
            keep.copy(uri = "content://media/3", id = 3, isProtected = true))
        val state = exampleState.copy(catalogReady = true, items = copies,
            duplicates = listOf(DuplicateGroup("hash", copies)), duplicateKeepers = mapOf("hash" to keep.uri),
            scan = ScanState(phase = ScanPhase.COMPLETE))
        var opened = false
        compose.setContent {
            GalliPickTheme { HomeScreen(state, {}, {}, { opened = true }, {}) }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("중복 정리 후보 1개").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("최근 검사 기준 · 후보 용량 ${bytesLabel(4096L)}").assertIsDisplayed()
        compose.onNodeWithText("중복 결과 보기").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(opened) }
    }

    @Test fun storageSummaryUsesDeviceUsageRatherThanMediaEstimate() {
        compose.setContent {
            GalliPickTheme { HomeScreen(exampleState.copy(catalogReady = true), {}, {}, {}, {}) }
        }
        compose.onNodeWithText("기기 저장공간").assertIsDisplayed()
        compose.onNodeWithText("96.0 GB / 128.0 GB (75%)").assertIsDisplayed()
        compose.onNodeWithText("접근 가능한 미디어 0개").assertIsDisplayed()
        compose.onNodeWithText("내부 저장공간 32.0 GB 남음").performScrollTo().assertIsDisplayed()
    }

    @Test fun partialAccessOpensOnlyTheShownVideoVolume() {
        val video = MediaItem("content://media/1", 1, "CARD", "video.mp4", MediaKind.VIDEO, "video/mp4",
            "Movies/", 4096L, 100, 100, 5000, 1, 2, 3)
        var opened: MediaFilter? = null
        compose.setContent {
            GalliPickTheme {
                HomeScreen(exampleState.copy(access = MediaAccess.PARTIAL, catalogReady = true, items = listOf(video)),
                    {}, { opened = it }, {}, {})
            }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithText("동영상 1개 · 4 KB").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("동영상 1개 · 4 KB").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(MediaFilter(kind = MediaKind.VIDEO, sortField = SortField.SIZE, volume = "CARD", deviceOnly = true), opened)
        }
    }

    @Test fun noMediaPermissionKeepsSelectionActionReachable() {
        var requests = 0
        compose.setContent {
            GalliPickTheme {
                HomeScreen(AppUiState(access = MediaAccess.NONE), { requests++ }, {}, {}, {})
            }
        }
        val welcomeTop = compose.onNodeWithText("사진과 영상을", substring = true).fetchSemanticsNode().positionInRoot.y
        val permissionTop = compose.onNodeWithText("사진·동영상 접근이 필요합니다").fetchSemanticsNode().positionInRoot.y
        assertTrue("Home should show the welcome card first without media access", welcomeTop < permissionTop)
        compose.onNodeWithText("기기 저장공간 확인 중").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("사진·동영상 선택").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, requests) }
    }
}
