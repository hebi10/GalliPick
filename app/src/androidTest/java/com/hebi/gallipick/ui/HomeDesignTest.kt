package com.hebi.gallipick.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.data.cloud.CloudSubscriptionStorageUsage
import com.hebi.gallipick.domain.CleanupHistoryAction
import com.hebi.gallipick.domain.CleanupHistoryEntry
import com.hebi.gallipick.domain.MediaFilter
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.MediaQuery
import com.hebi.gallipick.domain.PhotoReviewDecision
import com.hebi.gallipick.domain.PhotoReviewEntry
import com.hebi.gallipick.domain.ScanPhase
import com.hebi.gallipick.domain.ScanState
import com.hebi.gallipick.domain.SimilarPhoto
import com.hebi.gallipick.domain.SimilarPhotoGroup
import com.hebi.gallipick.domain.SortField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeDesignTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun homeLight() = captureHome(dark = false)
    @Test fun homeDark() = captureHome(dark = true)
    @Test fun subscribedHomeLight() = captureHome(dark = false, subscribed = true)
    @Test fun subscribedHomeDark() = captureHome(dark = true, subscribed = true)

    private fun expandStorage() {
        val row = compose.onNodeWithContentDescription("저장공간 상세 보기")
        row.assert(hasStateDescription("접힘")).performScrollTo().assertHasClickAction().performClick()
        row.assert(hasStateDescription("펼침"))
    }

    private val photo = MediaItem("content://media/1", 1, "external_primary", "photo.jpg", MediaKind.PHOTO,
        "image/jpeg", "Pictures/", 6L shl 20, 1440, 1080, 0, 1, 2, 3)
    private val video = MediaItem("content://media/2", 2, "external_primary", "video.mp4", MediaKind.VIDEO,
        "video/mp4", "Movies/", (6099L shl 20) / 10, 1920, 1080, 90_000, 1, 2, 3)

    @Test fun emptyGalleryExplainsTheActualAccessScopeWithOneRecoveryAction() {
        val empty = AppUiState(access = MediaAccess.FULL, catalogReady = true,
            totalStorageBytes = 100L shl 30, freeStorageBytes = 11L shl 30)
        val state = mutableStateOf(empty)
        var changes = 0
        var refreshes = 0
        compose.setContent { GalliPickTheme(AppThemeMode.LIGHT) {
            Surface(Modifier.fillMaxSize(), color = AppBackground) {
                AppViewport {
                    Column {
                        GalliAppHeader(loading = false)
                        Box(Modifier.weight(1f)) {
                            HomeScreen(state.value, { changes++ }, {}, {}, {}, onRefresh = { refreshes++ })
                        }
                        AppBottomNavigation(Destination.HOME, {}, visibleDestinations(cloudEnabled = true), compact = false)
                    }
                }
            }
        } }
        compose.onNodeWithText("기기에 사진·영상이 없어요").assertIsDisplayed()
        compose.onNodeWithText("남은 공간 11.0 GB").assertIsDisplayed()
        compose.onNodeWithText("접근 변경").assertDoesNotExist()
        compose.onNodeWithText("사진과 영상 선택").assertDoesNotExist()
        compose.onNodeWithText("정리 관리").assertDoesNotExist()
        compose.onNodeWithText("기기 사용량").assertDoesNotExist()
        compose.captureDesignEvidence("01-home-empty", dark = false)
        expandStorage()
        compose.onNodeWithText("89.0 GB / 100.0 GB (89%)").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("목록 새로고침").performScrollTo().performClick()
        compose.runOnIdle { state.value = empty.copy(access = MediaAccess.PARTIAL, freeStorageBytes = 10L shl 30) }
        compose.onNodeWithText("목록 새로고침").assertDoesNotExist()
        compose.onNodeWithText("기기에 사진·영상이 없어요").assertDoesNotExist()
        compose.onNodeWithText("90%").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("(90%)", substring = true).assertDoesNotExist()
        compose.onNodeWithText("허용한 사진·동영상만 집계").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("저장공간 상세 보기").performScrollTo().performClick()
        compose.onNodeWithText("남은 공간 10.0 GB").assertIsDisplayed()
        compose.onNodeWithText("지금 볼 수 있는 사진과 영상이 없어요.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("접근 변경").assertDoesNotExist()
        compose.onNodeWithText("다시 선택").assertIsDisplayed().assertHasClickAction()
        compose.captureDesignEvidence("01-home-partial-empty", dark = false)
        compose.onNodeWithText("다시 선택").performClick()
        compose.runOnIdle { state.value = empty.copy(access = MediaAccess.NONE) }
        compose.onNodeWithText("다시 선택").assertDoesNotExist()
        compose.onNodeWithText("목록 새로고침").assertDoesNotExist()
        compose.onNodeWithText("지금 볼 수 있는 사진과 영상이 없어요.").assertDoesNotExist()
        compose.onNodeWithText("사진과 영상 선택").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(2, changes)
            assertEquals(1, refreshes)
        }
    }

    @Test fun homeFiltersIncludeFilesAtTheDisplayedSizeAndAgeBoundaries() {
        val files = listOf(99L, 100L, 499L, 500L).map { mb ->
            video.copy(id = mb, uri = "content://media/$mb", sizeBytes = mb shl 20)
        }
        val state = AppUiState(access = MediaAccess.FULL, catalogReady = true, items = files)
        val opened = mutableListOf<MediaFilter>()
        val year = 365L * 86_400_000L
        val earliest = System.currentTimeMillis() - year
        compose.setContent { GalliPickTheme { HomeScreen(state, {}, { opened.add(it) }, {}, {}) } }
        expandStorage()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("큰 동영상 보기").fetchSemanticsNodes().isNotEmpty() }
        for (label in listOf("큰 동영상 보기", "100 MB 이상", "365일 이전")) {
            compose.onNodeWithText(label).assertHasClickAction().performScrollTo().performClick()
        }
        compose.runOnIdle {
            assertEquals(3, opened.size)
            assertEquals(listOf(500L), MediaQuery.apply(files, opened[0]).map { it.sizeBytes shr 20 })
            assertEquals(listOf(500L, 499L, 100L), MediaQuery.apply(files, opened[1]).map { it.sizeBytes shr 20 })
            val cutoff = requireNotNull(opened[2].toDateMs)
            assertTrue(cutoff in earliest..(System.currentTimeMillis() - year))
            val dated = files.take(3).mapIndexed { index, file -> file.copy(dateTakenMs = cutoff + index - 1) }
            assertEquals(dated.take(2), MediaQuery.apply(dated, opened[2]))
        }
    }

    @Test fun lastManagementRowAndOfferClearTheFixedBannerAndNavigation() {
        val other = photo.copy(id = 3, uri = "content://media/3")
        val group = SimilarPhotoGroup("sample", listOf(photo, other).map { SimilarPhoto(it, "0000000000000000") })
        val ready = AppUiState(access = MediaAccess.FULL, catalogReady = true, items = listOf(photo, other, video),
            totalStorageBytes = 128L shl 30, freeStorageBytes = 32L shl 30,
            cleanupHistory = listOf(CleanupHistoryEntry("sample", 1_797_897_600_000L,
                CleanupHistoryAction.MOVE_TO_TRASH, 1, 1, 1024L)),
            trashed = listOf(photo.copy(id = 4, uri = "content://media/4", isTrashed = true)),
            similarGroups = listOf(group),
            reviewEntries = listOf(PhotoReviewEntry(group.id, photo.uri, photo.fingerprint,
                photo.volumeVersion, PhotoReviewDecision.DEFER, 1L)))
        val state = mutableStateOf(ready)
        val offer = mutableStateOf(false)
        val showBanner = mutableStateOf(false)
        var resumed = 0
        var billing = 0
        compose.setContent { GalliPickTheme(AppThemeMode.LIGHT) {
            Surface(Modifier.fillMaxSize(), color = AppBackground) {
                AppViewport {
                    Column {
                        ScrollAwayHeaderLayout(Modifier.weight(1f), header = { GalliAppHeader(false) }) {
                            HomeScreen(state.value, {}, {}, {}, {}, openHistory = {}, openTrash = {},
                                resumeReview = { resumed++ }, openAdRemoval = if (offer.value) ({ billing++ }) else null)
                        }
                        if (showBanner.value) GalliBottomAdPreview()
                        AppBottomNavigation(Destination.HOME, {}, visibleDestinations(cloudEnabled = true), compact = false)
                    }
                }
            }
        } }
        expandStorage()
        awaitHome("621.9 MB")
        val body = compose.onNode(hasScrollAction() and hasAnyDescendant(hasText("파일 둘러보기")))
        val review = compose.onNodeWithText("사진 검토 이어서")
        val banner = compose.onNodeWithTag("ad-preview-bottom")
        val payment = compose.onNodeWithTag("cloud-route-BILLING_SIGN_IN")
        val home = compose.onNodeWithText("홈")
        payment.assertDoesNotExist()
        banner.assertDoesNotExist()
        review.performScrollTo()
        body.performTouchInput { swipeUp() }
        compose.onNodeWithText("정리 관리").assertIsDisplayed()
        compose.onNodeWithText("최근 정리 내역").assertIsDisplayed()
        compose.onNodeWithText("휴지통·복원").assertIsDisplayed()
        assertTrue(review.assertIsDisplayed().getUnclippedBoundsInRoot().bottom + 16.dp <= home.getUnclippedBoundsInRoot().top)
        compose.captureDesignEvidence("01-home-management", dark = false)
        review.performClick()
        compose.runOnIdle {
            assertEquals(1, resumed)
            showBanner.value = true
        }
        payment.assertDoesNotExist()
        review.performScrollTo().assertIsDisplayed()
        assertTrue(review.getUnclippedBoundsInRoot().bottom <= banner.assertIsDisplayed().getUnclippedBoundsInRoot().top)
        compose.runOnIdle { offer.value = true }
        payment.assertDoesNotExist()
        compose.runOnIdle { state.value = ready.copy(hasReviewedMedia = true) }
        payment.performScrollTo()
        body.performTouchInput { swipeUp() }
        val bounds = banner.assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(payment.assertIsDisplayed().getUnclippedBoundsInRoot().bottom + 16.dp <= bounds.top)
        assertTrue(bounds.bottom <= home.getUnclippedBoundsInRoot().top)
        compose.captureDesignEvidence("01-home-offer-banner", dark = false)
        payment.performClick()
        compose.runOnIdle {
            assertEquals(1, billing)
            showBanner.value = false
        }
        banner.assertDoesNotExist()
        payment.performScrollTo().assertIsDisplayed()
        compose.runOnIdle { offer.value = false }
        val empty = ready.copy(cleanupHistory = emptyList(), trashed = emptyList(),
            similarGroups = emptyList(), reviewEntries = emptyList())
        val singles = mapOf(
            "최근 정리 내역" to empty.copy(cleanupHistory = ready.cleanupHistory),
            "휴지통·복원" to empty.copy(trashed = ready.trashed),
            "사진 검토 이어서" to empty.copy(similarGroups = ready.similarGroups, reviewEntries = ready.reviewEntries),
        )
        for ((title, single) in singles) {
            compose.runOnIdle { state.value = single }
            compose.onNodeWithText("정리 관리").assertExists()
            compose.onNodeWithText(title).performScrollTo().assertIsDisplayed().assertHasClickAction()
            for (otherTitle in singles.keys - title) compose.onNodeWithText(otherTitle).assertDoesNotExist()
        }
        compose.runOnIdle { state.value = empty }
        compose.onNodeWithText("정리 관리").assertDoesNotExist()
        compose.runOnIdle { state.value = ready.copy(access = MediaAccess.NONE) }
        compose.onNodeWithText("정리 관리").assertDoesNotExist()
        compose.onNodeWithText("최근 정리 내역").assertDoesNotExist()
        compose.onNodeWithText("휴지통·복원").assertDoesNotExist()
        review.assertDoesNotExist()
    }

    @Test fun largeTextKeepsPausedScanAndLastShortcutReachableAboveFiveTabs() {
        val state = AppUiState(access = MediaAccess.FULL, catalogReady = true, items = listOf(photo),
            totalStorageBytes = 100L shl 30, freeStorageBytes = 5L shl 30, scan = ScanState(ScanPhase.PAUSED))
        val tabs = visibleDestinations(cloudEnabled = true)
        var opened = 0
        compose.setContent { GalliPickTheme(AppThemeMode.DARK) {
            CompositionLocalProvider(LocalDensity provides Density(2f, fontScale = 1.6f)) {
                Surface(Modifier.requiredSize(320.dp, 640.dp), color = AppBackground) {
                    Column {
                        ScrollAwayHeaderLayout(Modifier.weight(1f), header = { GalliAppHeader(false) }) {
                            HomeScreen(state, {}, {}, { opened++ }, {})
                        }
                        AppBottomNavigation(Destination.HOME, {}, tabs, compact = true)
                    }
                }
            }
        } }
        compose.onNodeWithText("이어서 검사").assertHasClickAction()
        expandStorage()
        awaitHome("6.0 MB")
        compose.onNodeWithText("95.0 GB / 100.0 GB (95%)").assertExists()
        compose.onNodeWithText("95%").assertDoesNotExist()
        assertEquals(5, tabs.size)
        tabs.forEach { compose.onNodeWithText(it.title).assertIsDisplayed().assertHasClickAction() }
        val scan = compose.onNodeWithText("이어서 검사").performScrollTo().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("검사를 잠시 멈췄어요.").performScrollTo().assertIsDisplayed()
        scan.assertIsDisplayed()
        compose.onNodeWithText("중복 검사가 일시정지됐어요.").assertDoesNotExist()
        compose.captureDesignEvidence("01-home-paused-large-text", dark = true)
        scan.performClick()
        compose.runOnIdle { assertEquals(1, opened) }
        val old = compose.onNodeWithText("365일 이전").performScrollTo().assertIsDisplayed()
        val large = compose.onNodeWithText("100 MB 이상").getUnclippedBoundsInRoot()
        val bounds = old.assertHasClickAction().getUnclippedBoundsInRoot()
        assertTrue(large.bottom <= bounds.top)
        assertTrue(bounds.bottom <= compose.onNodeWithText("홈").getUnclippedBoundsInRoot().top)
        compose.captureDesignEvidence("01-home-shortcuts-large-text", dark = true)
    }

    @Test fun gallerySharesUseAllVisibleVolumesAndKeepFileFiltersAtLargeFont() {
        val cardPhoto = photo.copy(uri = "content://media/3", id = 3, volume = "CARD", sizeBytes = 2L shl 20)
        val state = AppUiState(access = MediaAccess.PARTIAL, catalogReady = true,
            items = listOf(photo, cardPhoto, video.copy(sizeBytes = 8L shl 20), photo))
        var opened: MediaFilter? = null
        compose.setContent { GalliPickTheme(AppThemeMode.LIGHT) {
            CompositionLocalProvider(LocalDensity provides Density(2f, fontScale = 1.6f)) {
                Surface(Modifier.requiredSize(320.dp, 640.dp), color = AppBackground) {
                    HomeScreen(state, {}, { opened = it }, {}, {})
                }
            }
        } }
        expandStorage()
        awaitHome("16.0 MB")
        compose.onNodeWithContentDescription("갤러리 용량 비율, 동영상 50%, 사진 50%").assertExists()
        compose.onNodeWithText("허용한 사진·동영상만 집계").assertExists()
        val card = compose.onNodeWithText("사진 1개 · 2.0 MB")
        card.assert(hasStateDescription("갤러리의 12.5%")).performScrollTo()
            .assertHeightIsAtLeast(48.dp).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(MediaFilter(kind = MediaKind.PHOTO, volume = "CARD", deviceOnly = true,
                sortField = SortField.SIZE), opened)
        }
        compose.captureDesignEvidence("01-home-volumes-large-text", dark = false)
    }

    @Test fun loadingAndPermissionChangesNeverShowStaleSharesOrMoveShortcutsOnRefresh() {
        val ready = AppUiState(access = MediaAccess.FULL, catalogReady = true,
            totalStorageBytes = 128L shl 30, freeStorageBytes = 32L shl 30, items = listOf(photo))
        val state = mutableStateOf(ready.copy(loading = true))
        compose.setContent { GalliPickTheme(AppThemeMode.LIGHT) {
            Surface(Modifier.requiredSize(360.dp, 640.dp), color = AppBackground) {
                HomeScreen(state.value, {}, {}, {}, {})
            }
        } }
        compose.onNodeWithText("선택한 항목을 확인하고 있어요.").assertIsDisplayed()
        expandStorage()
        val shortcut = compose.onAllNodes(hasText("파일 둘러보기") and hasClickAction()).onFirst()
        val device = compose.onNodeWithText("기기 사용량")
        val gallery = compose.onNodeWithText("갤러리 사용량")
        val deviceHeight = device.fetchSemanticsNode().size.height
        val galleryTop = gallery.getUnclippedBoundsInRoot().top
        val initial = shortcut.getUnclippedBoundsInRoot()
        val share = compose.onNodeWithContentDescription("갤러리 용량 비율, 동영상 0%, 사진 100%")
        share.assertDoesNotExist()
        compose.captureDesignEvidence("01-home-loading", dark = false)
        compose.runOnIdle { state.value = ready }
        awaitHome("6.0 MB")
        share.assertExists()
        compose.onNodeWithText("동영상 없음").assertHasNoClickAction()
        compose.captureDesignEvidence("01-home-photo-only", dark = false)
        val duplicate = compose.onNodeWithText("사진·동영상 중복 찾기").getUnclippedBoundsInRoot()
        assertEquals("First row top", initial.top, duplicate.top)
        assertEquals("First row bottom", initial.bottom, duplicate.bottom)
        // The merged accessibility label can still be correct when the second line is clipped.
        val layouts = mutableListOf<TextLayoutResult>()
        val label = compose.onNodeWithText("사진·동영상\n중복 찾기", useUnmergedTree = true)
        label.assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertEquals(2, layout.lineCount)
        assertTrue("Both phrases must fit", !layout.hasVisualOverflow)
        assertTrue("The second line must stay inside the tile", label.getUnclippedBoundsInRoot().bottom <= duplicate.bottom)
        val large = compose.onNodeWithText("100 MB 이상").getUnclippedBoundsInRoot()
        val old = compose.onNodeWithText("365일 이전").getUnclippedBoundsInRoot()
        assertEquals("Second row top", large.top, old.top)
        assertEquals("Second row bottom", large.bottom, old.bottom)
        assertEquals("Device usage height", deviceHeight, device.fetchSemanticsNode().size.height)
        assertEquals("Gallery heading position", galleryTop, gallery.getUnclippedBoundsInRoot().top)
        assertEquals("Initial load", initial, shortcut.getUnclippedBoundsInRoot())
        compose.runOnIdle { state.value = ready.copy(loading = true) }
        share.assertDoesNotExist()
        assertEquals("Refresh", initial, shortcut.getUnclippedBoundsInRoot())
        compose.runOnIdle { state.value = ready.copy(items = listOf(photo.copy(sizeBytes = 0))) }
        awaitHome("0 B")
        compose.onNodeWithContentDescription("갤러리 용량 비율", substring = true).assertDoesNotExist()
        compose.onNodeWithText("사진 1개 · 0 B").assertHasClickAction()
        compose.runOnIdle { state.value = ready.copy(access = MediaAccess.NONE) }
        compose.onNodeWithText("갤러리 사용량").assertDoesNotExist()
        compose.onNodeWithText("0 B", substring = true).assertDoesNotExist()
    }

    @Test fun firstShortcutKeepsItsBoundsWhileUsageLoadsAndRevalidates() {
        val loading = AppUiState(access = MediaAccess.FULL, loading = true)
        val loaded = AppUiState(access = MediaAccess.FULL, catalogReady = true,
            totalStorageBytes = 128L shl 30, freeStorageBytes = 32L shl 30,
            items = listOf(photo.copy(sizeBytes = 4096), video.copy(sizeBytes = 4096)))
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
        expandStorage()
        val shortcut = compose.onAllNodes(hasText("파일 둘러보기") and hasClickAction()).onFirst()
        val gallery = compose.onNodeWithText("갤러리 사용량")
        fun mediaTitleBounds(labels: List<String>) = labels.map { label ->
            compose.onAllNodesWithText(label, useUnmergedTree = true).fetchSemanticsNodes()
                .singleOrNull()?.let { "y=${it.positionInRoot.y}, height=${it.size.height}" }
        }
        for (size in listOf(360 to 1f, 800 to 1f, 320 to 1.6f)) {
            compose.runOnIdle { window.value = size; state.value = loading }
            val initial = shortcut.getUnclippedBoundsInRoot()
            val galleryTop = gallery.getUnclippedBoundsInRoot().top
            val loadingTitles = mediaTitleBounds(listOf("동영상", "사진"))
            compose.onNodeWithText("선택한 항목을 확인하고 있어요.").assertExists()
            compose.onNodeWithText("검사 범위 확인").assertDoesNotExist()
            compose.onNodeWithText("시작·중간·끝 보기").assertDoesNotExist()
            compose.onNodeWithText("0 B", substring = true).assertDoesNotExist()
            compose.runOnIdle { state.value = loaded }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("동영상 1개 · 4 KB").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("시작·중간·끝 보기").assertHasClickAction()
            compose.onNodeWithText("검사 범위 확인").assertDoesNotExist()
            assertEquals("Gallery heading after initial load at $size", galleryTop, gallery.getUnclippedBoundsInRoot().top)
            val resolved = shortcut.getUnclippedBoundsInRoot()
            if (initial != resolved) {
                val loadedTitles = mediaTitleBounds(listOf("동영상 1개", "사진 1개"))
                assertEquals("Initial load at $size, loading titles $loadingTitles, loaded titles $loadedTitles",
                    initial, resolved)
            }
            compose.runOnIdle { state.value = loaded.copy(loading = true) }
            compose.onNodeWithText("동영상 1개 · 4 KB").assertDoesNotExist()
            compose.onNodeWithText("8 KB").assertDoesNotExist()
            assertEquals("Revalidation at $size", initial, shortcut.getUnclippedBoundsInRoot())
        }
    }

    private fun awaitHome(label: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun captureHome(dark: Boolean, subscribed: Boolean = false) {
        var opened: MediaFilter? = null
        var videoOpens = 0
        val hidden = mutableStateOf(false)
        val cloud = if (subscribed) HomeCloudStorage(
            usage = CloudSubscriptionStorageUsage(2_400_000_000L, 10_000_000_000L, Long.MAX_VALUE),
        ) else HomeCloudStorage()
        val state = AppUiState(
            access = MediaAccess.FULL, catalogReady = true,
            totalStorageBytes = 128L shl 30, freeStorageBytes = (52L shl 30) / 10,
            items = listOf(photo, video),
        )
        compose.setContent {
            GalliPickTheme(if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT) {
                Surface(Modifier.fillMaxSize(), color = AppBackground) {
                    AppViewport {
                        val destinations = visibleDestinations(cloudEnabled = true)
                        val compact = maxWidth < 380.dp * LocalDensity.current.fontScale
                        val wide = maxWidth >= 650.dp
                        Column(Modifier.fillMaxSize()) {
                            GalliAppHeader(loading = false, previewHidden = hidden.value,
                                togglePreview = { hidden.value = !hidden.value })
                            Row(Modifier.weight(1f)) {
                                if (wide) AppDestinationRail(Destination.HOME, {}, destinations = destinations)
                                HomeScreen(state.copy(homePreviewHidden = hidden.value), {}, { opened = it }, {}, {},
                                    cloudStorage = cloud, onLargeVideos = { videoOpens++ })
                            }
                            if (!wide) AppBottomNavigation(Destination.HOME, {}, destinations, compact)
                        }
                    }
                }
            }
        }
        awaitHome("큰 영상부터 살펴볼까요?")
        compose.onNodeWithText("남은 공간 5.2 GB").assertIsDisplayed()
        compose.onNodeWithText("기기 사용량").assertDoesNotExist()
        compose.onNodeWithText("609.9 MB · 1:30").assertIsDisplayed()
        val review = compose.onNodeWithText("시작·중간·끝 보기")
        review.assertHasClickAction().performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("검사 범위 확인").assertDoesNotExist()
        if (!subscribed) compose.captureDesignEvidence("01-home", dark)
        review.performClick()
        compose.runOnIdle {
            assertEquals(1, videoOpens)
            assertEquals(null, opened)
        }
        compose.onNodeWithContentDescription("홈 미리보기 숨기기").performClick()
        compose.onNodeWithText("미리보기를 가렸어요.").assertExists()
        compose.onNodeWithText("609.9 MB · 1:30").assertDoesNotExist()
        compose.onNodeWithContentDescription("추천 영상 미리보기").assertDoesNotExist()
        compose.onNodeWithText("이번에 보기").performScrollTo().performClick()
        compose.onNodeWithText("609.9 MB · 1:30").assertExists()
        compose.runOnIdle { assertTrue(hidden.value) }
        compose.onNodeWithContentDescription("홈 미리보기 표시").performClick()
        expandStorage()
        awaitHome("615.9 MB")
        compose.onNodeWithText("내부 저장공간 5.2 GB 남음").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("95%").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("122.8 GB / 128.0 GB").performScrollTo().assertIsDisplayed()
        val cloudBar = compose.onNodeWithContentDescription("클라우드 저장공간 사용률")
        if (subscribed) {
            val device = compose.onNodeWithContentDescription("기기 저장공간 사용률").getUnclippedBoundsInRoot()
            val cloudBounds = cloudBar.assertIsDisplayed().getUnclippedBoundsInRoot()
            val gallery = compose.onNodeWithText("갤러리 사용량").getUnclippedBoundsInRoot()
            assertTrue(device.bottom <= cloudBounds.top && cloudBounds.bottom <= gallery.top)
            compose.onNodeWithText("(24%)", substring = true).assertIsDisplayed()
            compose.captureDesignEvidence("01-home-cloud", dark)
        } else {
            cloudBar.assertDoesNotExist()
            compose.onNodeWithText("클라우드 저장공간").assertDoesNotExist()
        }
        compose.onNodeWithText("615.9 MB").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("갤러리 용량 비율, 동영상 99%, 사진 1%").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("동영상 1개 · 609.9 MB").assert(hasStateDescription("갤러리의 99%"))
            .performScrollTo().assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("사진 1개 · 6.0 MB").assert(hasStateDescription("갤러리의 1%"))
            .performScrollTo().assertIsDisplayed().assertHasClickAction()
        val videos = compose.onNodeWithText("큰 동영상 보기").performScrollTo().assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("500 MB 이상").assertIsDisplayed()
        compose.onNodeWithText("중복 집계 제외", substring = true).performScrollTo().assertIsDisplayed()
        val candidate = videos.performScrollTo().getUnclippedBoundsInRoot()
        val homeTab = compose.onNodeWithText("홈").getUnclippedBoundsInRoot()
        assertTrue("The shortcut must clear the navigation bar or rail",
            candidate.bottom <= homeTab.top || homeTab.right <= candidate.left)
        videos.performClick()
        compose.runOnIdle {
            assertEquals(MediaKind.VIDEO, opened?.kind)
            assertEquals(500L shl 20, opened?.minSizeBytes)
            assertTrue(opened?.deviceOnly == true)
        }
    }
}
