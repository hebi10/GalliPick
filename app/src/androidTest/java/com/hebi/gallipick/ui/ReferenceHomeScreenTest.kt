package com.hebi.gallipick.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.data.cloud.CloudSubscriptionStorageUsage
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

    private val photo = MediaItem("content://media/1", 1, "external_primary", "one.jpg", MediaKind.PHOTO,
        "image/jpeg", "DCIM/", 4096L, 100, 100, 0, 1, 2, 3)

    private val exampleState = AppUiState(
        access = MediaAccess.FULL, catalogReady = true, items = listOf(photo),
        totalStorageBytes = 128L * 1024 * 1024 * 1024,
        freeStorageBytes = 32L * 1024 * 1024 * 1024,
    )

    @Test fun firstShortcutKeepsItsBoundsWhileUsageLoadsAndRevalidates() {
        val loading = AppUiState(access = MediaAccess.FULL, loading = true)
        val video = photo.copy(uri = "content://media/2", id = 2, displayName = "two.mp4",
            kind = MediaKind.VIDEO, mimeType = "video/mp4", durationMs = 5000)
        val loaded = exampleState.copy(items = listOf(photo, video))
        val state = mutableStateOf(loading)
        val window = mutableStateOf(360 to 1f)
        compose.setContent { GalliPickTheme {
            val (width, scale) = window.value
            CompositionLocalProvider(LocalDensity provides Density(.6f, fontScale = scale)) {
                Surface(Modifier.requiredSize(width.dp, 640.dp)) {
                    HomeScreen(state.value, {}, {}, {}, {})
                }
            }
        } }
        val shortcut = compose.onNode(hasText("파일 둘러보기") and hasClickAction())
        for (size in listOf(360 to 1f, 800 to 1f, 320 to 1.6f)) {
            compose.runOnIdle { window.value = size; state.value = loading }
            val initial = shortcut.getUnclippedBoundsInRoot()
            compose.onNodeWithText("중복 검사 시작하기").assertDoesNotExist()
            compose.onNodeWithText("0 B", substring = true).assertDoesNotExist()
            compose.runOnIdle { state.value = loaded }
            waitFor("동영상 1개 · 4 KB")
            assertEquals("Initial load at $size", initial, shortcut.getUnclippedBoundsInRoot())
            compose.runOnIdle { state.value = loaded.copy(loading = true) }
            compose.onNodeWithText("동영상 1개 · 4 KB").assertDoesNotExist()
            compose.onNodeWithText("8 KB").assertDoesNotExist()
            assertEquals("Revalidation at $size", initial, shortcut.getUnclippedBoundsInRoot())
        }
    }

    @Test fun cloudCheckAndRefreshKeepShortcutStillAndRemoveUsageWhenIneligible() {
        val usage = CloudSubscriptionStorageUsage(2_400_000_000L, 10_000_000_000L, Long.MAX_VALUE)
        val cloud = mutableStateOf(HomeCloudStorage(checking = true))
        compose.setContent { GalliPickTheme {
            Surface(Modifier.requiredSize(360.dp, 640.dp)) {
                HomeScreen(exampleState, {}, {}, {}, {}, cloudStorage = cloud.value)
            }
        } }
        waitFor("사진 1개 · 4 KB")
        val shortcut = compose.onNode(hasText("파일 둘러보기") and hasClickAction())
        val before = shortcut.getUnclippedBoundsInRoot()
        compose.onNodeWithText("클라우드 저장공간 확인 중").assertExists()
        compose.onNodeWithContentDescription("클라우드 저장공간 사용률").assertDoesNotExist()
        for (checking in listOf(false, true, false)) {
            compose.runOnIdle { cloud.value = HomeCloudStorage(usage, checking) }
            compose.onNodeWithText("(24%)", substring = true).assertExists()
            assertEquals(before, shortcut.getUnclippedBoundsInRoot())
        }
        compose.runOnIdle { cloud.value = HomeCloudStorage() }
        compose.onNodeWithText("(24%)", substring = true).assertDoesNotExist()
        compose.onNodeWithText("클라우드 저장공간", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("클라우드 저장공간 사용률").assertDoesNotExist()
        assertTrue(shortcut.getUnclippedBoundsInRoot().top < before.top)
    }

    @Test fun accessRevocationRemovesMediaAndTrashCountsEvenWithPreviousItemsInState() {
        val state = mutableStateOf(exampleState.copy(trashed = listOf(photo.copy(isTrashed = true))))
        compose.setContent { GalliPickTheme { HomeScreen(state.value, {}, {}, {}, {}, openTrash = {}) } }
        waitFor("사진 1개 · 4 KB")
        compose.onNodeWithText("접근 가능한 파일 1개").assertExists()
        compose.runOnIdle { state.value = state.value.copy(access = MediaAccess.NONE) }
        compose.onNodeWithText("사진·동영상 접근이 필요합니다").assertExists()
        compose.onNodeWithText("4 KB", substring = true).assertDoesNotExist()
        compose.onNodeWithText("접근 가능한 파일 1개").assertDoesNotExist()
        compose.onNodeWithContentDescription("홈에서 휴지통 열기").assertDoesNotExist()
        compose.onNodeWithText("갤러리 사용량").assertDoesNotExist()
    }

    @Test fun homeKeepsScrolledShortcutInPlaceAcrossFileAndArchiveTabs() {
        val vm = AppViewModel(compose.activity.application)
        compose.setContent { GalliPickTheme {
            Surface(Modifier.requiredSize(360.dp, 480.dp)) {
                GalliPickApp(vm, {}, {}, {}, {}, cloudContent = { _, _ -> })
            }
        } }
        val role = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        val shortcut = compose.onNode(hasText("오래된 파일") and hasClickAction())
        val initial = shortcut.getUnclippedBoundsInRoot()
        val scrolled = shortcut.performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("The fixture must scroll", scrolled.top < initial.top)
        repeat(5) {
            for (tab in listOf("파일", "보관")) {
                compose.onNode(role and hasText(tab)).performClick().assertIsSelected()
                compose.onNode(role and hasText("홈")).performClick().assertIsSelected()
                assertEquals("After $tab visit $it", scrolled, shortcut.getUnclippedBoundsInRoot())
            }
        }
    }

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
        compose.onNodeWithText("중복 검사 시작하기").performScrollTo().performClick()

        compose.runOnIdle {
            assertEquals(2, duplicateOpens)
            assertEquals(0, cleanupOpens)
            assertEquals(3, filters.size)
            assertEquals(MediaFilter(deviceOnly = true), filters[0])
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
            compose.onAllNodesWithText("중복 사본 1개 · 4 KB").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("전체 정리 후보 1개 · 4 KB", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("후보 1개 검토").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(opened) }
    }

    @Test fun storageSummaryUsesDeviceUsageRatherThanMediaEstimate() {
        compose.setContent {
            GalliPickTheme { HomeScreen(exampleState.copy(items = emptyList()), {}, {}, {}, {}) }
        }
        compose.onNodeWithText("기기 사용량").assertIsDisplayed()
        compose.onNodeWithText("96.0 GB / 128.0 GB (75%)").assertIsDisplayed()
        compose.onNodeWithText("기기에 사진·영상이 없어요").assertIsDisplayed()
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
        compose.onNodeWithText("허용한 사진·동영상만 집계").assertExists()
        compose.onNodeWithText("접근 변경").assertExists()
        compose.onNodeWithText("중복 검사 시작하기").assertExists()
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
        val welcomeTop = compose.onNodeWithText("내부 저장공간 확인 중").fetchSemanticsNode().positionInRoot.y
        val permissionTop = compose.onNodeWithText("사진·동영상 접근이 필요합니다").fetchSemanticsNode().positionInRoot.y
        assertTrue("Home should show internal storage first without media access", welcomeTop < permissionTop)
        compose.onNodeWithText("앱 권한 설정").assertDoesNotExist()
        compose.onNodeWithText("사진·동영상 선택").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, requests) }
    }

    @Test fun permissionSettingsAreExclusiveAndFailedMeasurementsAreNeverReportedAsZero() {
        var settings = 0
        compose.setContent {
            GalliPickTheme {
                HomeScreen(AppUiState(totalStorageBytes = -1), { error("Must open settings") }, {}, {}, {},
                    openPermissionSettings = { settings++ })
            }
        }
        compose.onNodeWithText("내부 저장공간 확인 불가").assertIsDisplayed()
        compose.onNodeWithText("0 B", substring = true).assertDoesNotExist()
        compose.onNodeWithText("사진·동영상 선택").assertDoesNotExist()
        compose.onNodeWithText("앱 권한 설정").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, settings) }
    }

    @Test fun loadingErrorsAndEmptyAccessHideOldResultsAndOfferOnlyRelevantRecovery() {
        val state = mutableStateOf(exampleState.copy(loading = true, catalogError = "오류"))
        var refreshes = 0
        var changes = 0
        compose.setContent {
            GalliPickTheme {
                HomeScreen(state.value, { changes++ }, {}, {}, {}, onRefresh = { refreshes++ })
            }
        }
        compose.onNodeWithText("사진·동영상 목록 확인 중").assertExists()
        compose.onNodeWithText("다시 시도").assertDoesNotExist()
        compose.onNodeWithText("0 B").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(loading = false) }
        compose.onNodeWithText("파일 목록을 확인하지 못했어요").assertExists()
        compose.onNodeWithText("중복 검사 시작하기").assertDoesNotExist()
        compose.onNodeWithText("다시 시도").performScrollTo().performClick()
        compose.runOnIdle { state.value = exampleState.copy(items = emptyList()) }
        compose.onNodeWithText("목록 새로고침").performScrollTo().performClick()
        compose.runOnIdle { state.value = state.value.copy(access = MediaAccess.PARTIAL) }
        compose.onNodeWithText("허용된 항목이 없어요").assertExists()
        compose.onNodeWithText("허용한 사진·동영상만 집계").assertExists()
        compose.onNodeWithText("접근 변경").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, changes)
            assertEquals(2, refreshes)
        }
    }

    @Test fun queueProgressPauseAndFailureOpenExistingScanWithoutStartingWork() {
        val scan = mutableStateOf(ScanState(ScanPhase.QUEUED))
        var opened = 0
        compose.setContent {
            GalliPickTheme {
                HomeScreen(exampleState.copy(scan = scan.value), {}, {}, { opened++ }, {})
            }
        }
        compose.onNodeWithText("중복 검사 대기 중").assertExists()
        compose.onNodeWithText("진행 보기").performScrollTo().performClick()
        compose.runOnIdle { scan.value = ScanState(ScanPhase.RUNNING, completed = 3, total = 10, skipped = 1) }
        compose.onNodeWithText("10개 중 4개 처리").assertExists()
        compose.onNodeWithText("진행 보기").performScrollTo().performClick()
        compose.runOnIdle { scan.value = ScanState(ScanPhase.PAUSED, message = "분석을 일시정지했습니다.") }
        compose.onNodeWithText("분석을 일시정지했습니다.").assertExists()
        compose.onNodeWithText("이어서 검사").performScrollTo().performClick()
        compose.runOnIdle { scan.value = ScanState(ScanPhase.FAILED, message = "분석을 시작하지 못했습니다.") }
        compose.onNodeWithText("분석을 시작하지 못했습니다.").assertExists()
        compose.onNodeWithText("다시 시도").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(4, opened) }
    }

    @Test fun completedScanDistinguishesSkippedProtectedAndEmptyResultsBeforeChoosingNextTool() {
        val completed = exampleState.copy(scan = ScanState(ScanPhase.COMPLETE))
        val state = mutableStateOf(completed.copy(scan = completed.scan.copy(skipped = 1)))
        var results = 0
        var videos = 0
        var filter: MediaFilter? = null
        compose.setContent {
            GalliPickTheme {
                HomeScreen(state.value, {}, { filter = it }, { results++ }, {}, onLargeVideos = { videos++ })
            }
        }
        waitFor("읽지 못한 파일 1개")
        compose.onNodeWithText("결과 확인").performScrollTo().performClick()
        compose.runOnIdle { state.value = completed.copy(access = MediaAccess.PARTIAL) }
        waitFor("허용한 파일 중에 중복이 없어요")
        compose.onNodeWithText("중복 파일이 없어요").assertDoesNotExist()
        val protectedItems = listOf(photo.copy(isProtected = true),
            photo.copy(id = 2, uri = "content://media/2", isProtected = true))
        compose.runOnIdle {
            state.value = completed.copy(items = protectedItems, duplicates = listOf(DuplicateGroup("hash", protectedItems)))
        }
        waitFor("보호된 중복 사본은 제외했어요")
        compose.onAllNodesWithText("파일 둘러보기").onFirst().performScrollTo().performClick()
        compose.runOnIdle {
            state.value = completed.copy(items = listOf(photo.copy(kind = MediaKind.VIDEO, mimeType = "video/mp4",
                displayName = "large.mp4", durationMs = 8_000, sizeBytes = 1L shl 30)))
        }
        waitFor("큰 동영상 검토")
        compose.onNodeWithText("중복 파일이 없어요").assertExists()
        compose.onNodeWithText("큰 동영상 보기").assertHasClickAction()
        compose.onNodeWithText("큰 동영상 검토").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, results)
            assertEquals(1, videos)
            assertEquals(MediaFilter(deviceOnly = true), filter)
        }
    }

    private fun waitFor(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
