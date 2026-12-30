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

    private fun expandStorage() {
        val row = compose.onNodeWithContentDescription("저장공간 상세 보기")
        row.assert(hasStateDescription("접힘")).performScrollTo().assertHasClickAction().performClick()
        row.assert(hasStateDescription("펼침"))
    }

    @Test fun cloudCheckAndRefreshKeepShortcutStillAndRemoveUsageWhenIneligible() {
        val usage = CloudSubscriptionStorageUsage(2_400_000_000L, 10_000_000_000L, Long.MAX_VALUE)
        val cloud = mutableStateOf(HomeCloudStorage(checking = true))
        compose.setContent { GalliPickTheme {
            Surface(Modifier.requiredSize(360.dp, 640.dp)) {
                HomeScreen(exampleState, {}, {}, {}, {}, cloudStorage = cloud.value)
            }
        } }
        expandStorage()
        waitFor("사진 1개 · 4 KB")
        val shortcut = compose.onAllNodes(hasText("파일 둘러보기") and hasClickAction()).onFirst()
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
        expandStorage()
        waitFor("사진 1개 · 4 KB")
        compose.onNodeWithText("접근 가능한 파일 1개").assertExists()
        compose.runOnIdle { state.value = state.value.copy(access = MediaAccess.NONE) }
        compose.onNodeWithText("어떤 사진을 남길까요?").assertExists()
        compose.onNodeWithContentDescription("저장공간 상세 보기").assertDoesNotExist()
        compose.onNodeWithText("나중에").performScrollTo().performClick()
        compose.onNodeWithText("사진과 영상 선택").assertHasClickAction()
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
        compose.onNodeWithText("나중에").performScrollTo().performClick()
        expandStorage()
        compose.waitUntil(5_000) { vm.ui.value.totalStorageBytes != 0L }
        val role = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        val shortcut = compose.onNode(hasText("오래된 파일") and hasClickAction())
        val initial = shortcut.getUnclippedBoundsInRoot()
        val scrolled = shortcut.performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("The fixture must scroll", scrolled.top < initial.top)
        repeat(5) {
            for (tab in listOf("파일", "보관")) {
                compose.onNode(role and hasText(tab)).performClick().assertIsSelected()
                compose.onNode(role and hasText("홈")).performClick().assertIsSelected()
                compose.onNodeWithContentDescription("저장공간 상세 보기").assert(hasStateDescription("펼침"))
                assertEquals("After $tab visit $it", scrolled, shortcut.getUnclippedBoundsInRoot())
            }
        }
    }

    @Test fun homeFourReferenceTilesUseExistingFeaturesAndHonestFilters() {
        val filters = mutableListOf<MediaFilter>()
        var duplicateOpens = 0
        var cleanupOpens = 0
        val pair = exampleState.copy(items = listOf(photo, photo.copy(id = 2, uri = "content://fixture/second")))
        compose.setContent {
            GalliPickTheme {
                HomeScreen(pair, {}, { filters.add(it) }, { duplicateOpens++ }, { cleanupOpens++ })
            }
        }

        waitFor("검사 범위 확인")
        compose.onNodeWithText("사진·동영상 중복 찾기").assertDoesNotExist()
        compose.onNodeWithText("검사 범위 확인").performScrollTo().performClick()
        expandStorage()
        compose.onNode(hasText("파일 둘러보기") and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasText("사진·동영상 중복 찾기") and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasText("용량 큰 파일") and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasText("오래된 파일") and hasClickAction()).performScrollTo().performClick()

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
        waitFor("내용이 같은 사본 1개 · 4 KB")
        compose.onNodeWithText("어디에 남길까요?").assertIsDisplayed()
        compose.onNodeWithText("검사 범위 확인").assertDoesNotExist()
        compose.onNodeWithText("같은 사본 확인").performScrollTo().performClick()
        expandStorage()
        compose.onNodeWithText("전체 정리 후보 1개 · 4 KB", substring = true).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertTrue(opened) }
    }

    @Test fun storageSummaryUsesDeviceUsageRatherThanMediaEstimate() {
        compose.setContent {
            GalliPickTheme { HomeScreen(exampleState.copy(items = emptyList()), {}, {}, {}, {}) }
        }
        compose.onNodeWithText("기기에 사진·영상이 없어요").assertIsDisplayed()
        compose.onNodeWithText("남은 공간 32.0 GB").assertIsDisplayed()
        compose.onNodeWithText("기기 사용량").assertDoesNotExist()
        expandStorage()
        compose.onNodeWithText("기기 사용량").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("96.0 GB / 128.0 GB (75%)").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("내부 저장공간 32.0 GB 남음").performScrollTo().assertIsDisplayed()
    }

    @Test fun partialAccessOpensOnlyTheShownVideoVolume() {
        val video = MediaItem("content://media/1", 1, "CARD", "video.mp4", MediaKind.VIDEO, "video/mp4",
            "Movies/", 4096L, 100, 100, 5000, 1, 2, 3)
        var opened: MediaFilter? = null
        var videoOpens = 0
        var requests = 0
        compose.setContent {
            GalliPickTheme {
                HomeScreen(exampleState.copy(access = MediaAccess.PARTIAL, catalogReady = true,
                    items = listOf(video), homePreviewHidden = true),
                    { requests++ }, { opened = it }, {}, {}, onLargeVideos = { videoOpens++ })
            }
        }
        waitFor("큰 영상부터 살펴볼까요?")
        compose.onNodeWithText("허용한 사진과 영상만 표시해요").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("미리보기를 가렸어요.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("4 KB · 0:05").assertDoesNotExist()
        compose.onNodeWithText("이번에 보기").performScrollTo().performClick()
        compose.onNodeWithText("4 KB · 0:05").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("시작·중간·끝 보기").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, videoOpens); assertEquals(null, opened) }
        expandStorage()
        waitFor("동영상 1개 · 4 KB")
        compose.onNodeWithText("허용한 사진·동영상만 집계").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("접근 변경").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, requests) }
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
        compose.onNodeWithText("어떤 사진을 남길까요?").assertIsDisplayed()
        compose.onNodeWithText("사진과 영상 선택").performScrollTo().assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithContentDescription("저장공간 상세 보기").assertDoesNotExist()
        compose.onNodeWithText("나중에").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(0, requests) }
        expandStorage()
        val usage = compose.onNodeWithText("내부 저장공간 확인 중").getUnclippedBoundsInRoot()
        val prompt = compose.onNodeWithText("사진과 영상을 선택하면 여기에서 비교할 수 있어요.").getUnclippedBoundsInRoot()
        assertTrue("Only aggregate storage may precede the access prompt", usage.bottom < prompt.top)
        compose.onNodeWithText("갤러리 사용량").assertDoesNotExist()
        compose.onNodeWithText("앱 권한 설정").assertDoesNotExist()
        compose.onNodeWithText("사진과 영상 선택").performScrollTo().assertIsDisplayed().performClick()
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
        compose.onNodeWithText("나중에").assertDoesNotExist()
        expandStorage()
        compose.onNodeWithText("내부 저장공간 확인 불가").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("0 B", substring = true).assertDoesNotExist()
        compose.onNodeWithText("사진과 영상 선택").assertDoesNotExist()
        compose.onNodeWithText("앱 권한 설정").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, settings) }
    }

    @Test fun loadingErrorsAndEmptyAccessHideOldResultsAndOfferOnlyRelevantRecovery() {
        val state = mutableStateOf(exampleState.copy(loading = true))
        var refreshes = 0
        var changes = 0
        compose.setContent {
            GalliPickTheme {
                HomeScreen(state.value, { changes++ }, {}, {}, {}, onRefresh = { refreshes++ })
            }
        }
        compose.onNodeWithText("선택한 항목을 확인하고 있어요.").assertExists()
        compose.onNodeWithText("사진 1개 · 4 KB").assertDoesNotExist()
        compose.onNodeWithText("다시 시도").assertDoesNotExist()
        compose.onNodeWithText("0 B").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(loading = false, catalogError = "오류") }
        compose.onNodeWithText("파일 목록을 확인하지 못했어요").assertExists()
        compose.onNodeWithText("검사 범위 확인").assertDoesNotExist()
        compose.onNodeWithText("사진 1개 · 4 KB").assertDoesNotExist()
        compose.onNodeWithText("다시 시도").performScrollTo().performClick()
        compose.runOnIdle { state.value = exampleState.copy(items = emptyList()) }
        compose.onNodeWithText("목록 새로고침").performScrollTo().performClick()
        compose.runOnIdle { state.value = state.value.copy(access = MediaAccess.PARTIAL) }
        compose.onNodeWithText("지금 볼 수 있는 사진과 영상이 없어요.").assertExists()
        expandStorage()
        compose.onNodeWithText("허용한 사진·동영상만 집계").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("접근 변경").assertDoesNotExist()
        compose.onNodeWithText("다시 선택").performScrollTo().performClick()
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
        compose.onNodeWithText("같은 파일을 찾고 있어요.").assertExists()
        compose.onNodeWithText("검사 범위 확인").assertDoesNotExist()
        compose.onNodeWithText("진행 보기").performScrollTo().performClick()
        compose.runOnIdle { scan.value = ScanState(ScanPhase.RUNNING, completed = 3, total = 10, skipped = 1) }
        compose.onNodeWithText("3 / 10개 확인").assertExists()
        compose.onNodeWithText("진행 보기").performScrollTo().performClick()
        compose.runOnIdle { scan.value = ScanState(ScanPhase.PAUSED, message = "분석을 일시정지했습니다.") }
        compose.onNodeWithText("분석을 일시정지했습니다.").assertExists()
        compose.onNodeWithText("이어서 검사").performScrollTo().performClick()
        compose.runOnIdle { scan.value = ScanState(ScanPhase.FAILED, message = "분석을 시작하지 못했습니다.") }
        expandStorage()
        waitFor("중복 검사를 마치지 못했어요")
        compose.onNodeWithText("분석을 시작하지 못했습니다.").performScrollTo().assertIsDisplayed()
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
        expandStorage()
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
        waitFor("시작·중간·끝 보기")
        compose.onNodeWithText("중복 파일이 없어요").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("큰 동영상 보기").assertHasClickAction()
        compose.onNodeWithText("큰 영상부터 살펴볼까요?").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("시작·중간·끝 보기").performScrollTo().performClick()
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
