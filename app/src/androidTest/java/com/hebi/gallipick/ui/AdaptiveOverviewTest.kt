package com.hebi.gallipick.ui

import android.graphics.BitmapFactory
import android.graphics.drawable.VectorDrawable
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.R
import com.hebi.gallipick.domain.CleanupHistoryAction
import com.hebi.gallipick.domain.CleanupHistoryEntry
import com.hebi.gallipick.domain.MediaFilter
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdaptiveOverviewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun homeShortcutAssetsAreVectorDrawablesAndOldFilesFilterIsPreserved() {
        val assets = listOf(
            R.drawable.gp_home_photo,
            R.drawable.gp_home_duplicates,
            R.drawable.gp_home_large_file,
            R.drawable.gp_home_old_files,
        )
        assertEquals(assets.size, assets.distinct().size)
        assets.forEach { id ->
            val drawable = requireNotNull(compose.activity.resources.getDrawable(id, compose.activity.theme))
            assertTrue("10-B icons must remain resolution-independent vectors", drawable is VectorDrawable)
            assertTrue("Icon must have intrinsic dimensions", drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0)
        }

        val face = BitmapFactory.decodeResource(
            compose.activity.resources, R.drawable.gp_cat_avatar_header,
        )
        try {
            assertEquals(192, face.width)
            assertEquals(192, face.height)
            assertEquals(0, android.graphics.Color.alpha(face.getPixel(0, 0)))
        } finally {
            face.recycle()
        }

        var applied: MediaFilter? = null
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                Surface(Modifier.requiredSize(360.dp, 760.dp)) {
                    HomeScreen(homeState(), {}, { filter -> applied = filter }, {}, {})
                }
            }
        } }
        compose.onNode(hasText("오래된 파일") and hasClickAction()).performScrollTo().performClick()
        compose.runOnIdle {
            val filter = requireNotNull(applied)
            assertEquals(1L, filter.fromDateMs)
            assertTrue(filter.toDateMs != null && filter.toDateMs!! > 0L)
        }
    }

    @Test fun shortHomeWindowShowsPrimaryCtaAndKeepsShortcutsReachable() {
        val history = CleanupHistoryEntry("home-order", 1L, CleanupHistoryAction.MOVE_TO_TRASH, 1, 1, 1024L)
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                    Surface(Modifier.requiredSize(360.dp, 420.dp)) {
                        HomeScreen(homeState().copy(cleanupHistory = listOf(history)), {}, {}, {}, {}, openHistory = {})
                    }
                }
            }
        }
        compose.onNodeWithText("중복 검사 시작하기").assertIsDisplayed()
        val welcomeTop = compose.onNodeWithText("같은 사진과 동영상을 찾아요").fetchSemanticsNode().positionInRoot.y
        val storageTop = compose.onNodeWithText("내부 저장공간 32.0 GB 남음").fetchSemanticsNode().positionInRoot.y
        val shortcut = compose.onNodeWithText("사진·동영상 중복 찾기")
        val shortcutTop = shortcut.fetchSemanticsNode().positionInRoot.y
        val historyRow = compose.onNodeWithText("최근 정리 내역")
        assertTrue("Storage should precede the next action even with cleanup history", storageTop < welcomeTop)
        assertTrue("The next action should precede the shortcuts", welcomeTop < shortcutTop)
        assertTrue("The shortcuts should precede recent cleanup history",
            shortcutTop < historyRow.fetchSemanticsNode().positionInRoot.y)
        historyRow.performScrollTo().assertIsDisplayed()
        shortcut.performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("용량 큰 파일").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("오래된 파일").performScrollTo().assertIsDisplayed()
    }

    @Test fun compactHomeAtLargeFontKeepsHeroAndFourShortcutsOperable() {
        var duplicateOpens = 0
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f, fontScale = 1.6f)) {
                    Surface(Modifier.requiredSize(320.dp, 540.dp)) {
                        HomeScreen(homeState(), {}, {}, { duplicateOpens++ }, {})
                    }
                }
            }
        }
        compose.onNodeWithText("같은 사진과 동영상을 찾아요").performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("중복 검사 시작하기") and hasClickAction())
            .performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        for (title in listOf("파일 둘러보기", "사진·동영상 중복 찾기", "용량 큰 파일", "오래된 파일")) {
            compose.onNode(hasText(title) and hasClickAction())
                .performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }
        compose.runOnIdle { assertEquals(1, duplicateOpens) }
    }

    @Test fun homeReflowsWithTheWindowRatherThanDeviceConfiguration() {
        val width = mutableStateOf(1000.dp)
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                    Surface(Modifier.requiredSize(width.value, 760.dp)) {
                        HomeScreen(homeState(), {}, {}, {}, {})
                    }
                }
            }
        }
        val wideAction = compose.onNodeWithText("사진·동영상 중복 찾기").fetchSemanticsNode().boundsInRoot
        val wideStorage = compose.onNodeWithText("내부 저장공간 32.0 GB 남음").fetchSemanticsNode().boundsInRoot
        assertTrue("A wide home should place storage beside the quick grid", wideStorage.right <= wideAction.left)

        compose.runOnIdle { width.value = 360.dp }
        val narrowAction = compose.onNodeWithText("사진·동영상 중복 찾기").fetchSemanticsNode().boundsInRoot
        val narrowStorage = compose.onNodeWithText("내부 저장공간 32.0 GB 남음").fetchSemanticsNode().boundsInRoot
        assertTrue("A narrow home should show storage before the shortcut grid", narrowStorage.bottom < narrowAction.top)
    }

    @Test fun tabletHomeBalancesDashboardPanelsAndShowsAccessibleMediaCounts() {
        val photo = media(31, "photo.jpg", MediaKind.PHOTO, "Pictures/", 1024)
        val video = media(32, "video.mp4", MediaKind.VIDEO, "Movies/", 2048)
        var duplicateOpens = 0
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                    Surface(Modifier.requiredSize(1180.dp, 820.dp)) {
                        HomeScreen(
                            homeState().copy(items = listOf(photo, video), catalogReady = true),
                            {}, {}, { duplicateOpens++ }, {},
                        )
                    }
                }
            }
        }
        val welcome = compose.onNodeWithText("같은 사진과 동영상을 찾아요").fetchSemanticsNode().boundsInRoot
        val storage = compose.onNodeWithText("내부 저장공간 32.0 GB 남음").fetchSemanticsNode().boundsInRoot
        val shortcut = compose.onNode(hasText("파일 둘러보기") and hasClickAction())
            .fetchSemanticsNode().boundsInRoot

        assertTrue("Tablet storage should come first", storage.bottom < welcome.top)
        assertTrue("Tablet shortcuts should form a separate right-hand dashboard column", storage.right < shortcut.left)
        assertTrue("Tablet quick actions should align beside the storage section", shortcut.top < welcome.top)
        assertTrue("Tablet shortcut cards need roomy touch targets", shortcut.height >= 150 * .6f)
        compose.waitUntil(5000) { compose.onAllNodesWithText("사진 1개 · 1 KB").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("사진 1개 · 1 KB").assertIsDisplayed()
        compose.onNodeWithText("동영상 1개 · 2 KB").assertIsDisplayed()
        compose.onNode(hasText("사진·동영상 중복 찾기") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(1, duplicateOpens) }
    }

    @Test fun mediumLandscapeWindowKeepsOriginalHomeHierarchy() {
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                    Surface(Modifier.requiredSize(850.dp, 660.dp)) {
                        HomeScreen(homeState(), {}, {}, {}, {})
                    }
                }
            }
        }
        val welcome = compose.onNodeWithText("같은 사진과 동영상을 찾아요").fetchSemanticsNode().boundsInRoot
        val storage = compose.onNodeWithText("내부 저장공간 32.0 GB 남음").fetchSemanticsNode().boundsInRoot
        val shortcut = compose.onNode(hasText("사진·동영상 중복 찾기") and hasClickAction())
            .fetchSemanticsNode().boundsInRoot
        assertTrue("Medium screens lead with storage", storage.bottom < welcome.top)
        assertTrue("Medium screens show the next action before the shortcuts", welcome.bottom < shortcut.top)
        compose.onNodeWithText("사진 0개").assertDoesNotExist()
    }

    @Test fun cleanupOpensWithOnlyRealActionCardsAboveCategories() {
        var duplicateOpens = 0
        var opened: MediaFilter? = null
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f, fontScale = 1.6f)) {
                    Surface(Modifier.requiredSize(320.dp, 540.dp)) {
                        CleanupScreen(
                            state = AppUiState(access = MediaAccess.FULL),
                            onOpenDuplicates = { duplicateOpens++ },
                            browse = { opened = it },
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("정리할 파일을 확인해 보세요").assertDoesNotExist()
        compose.onNodeWithText("직접 선택 가능한 후보", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기")
            .performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, duplicateOpens) }
        compose.onNodeWithText("직접 고르기").performScrollTo().performClick()
        compose.onNode(hasText("큰 동영상") and hasClickAction())
            .performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(MediaKind.VIDEO, opened?.kind) }
    }

    @Test fun cleanupOnlyShowsEmptyCandidatesAfterAReadableCatalogIsReady() {
        val state = mutableStateOf(AppUiState(access = MediaAccess.FULL, loading = true))
        compose.setContent { GalliPickTheme { CleanupScreen(state.value) {} } }
        compose.onNodeWithText("직접 고르기").performScrollTo().performClick()
        compose.onNodeWithText("현재 확인된 정리 후보가 없습니다.").assertDoesNotExist()

        compose.runOnIdle { state.value = state.value.copy(loading = false, catalogError = "조회 실패") }
        compose.onNodeWithText("현재 확인된 정리 후보가 없습니다.").assertDoesNotExist()

        compose.runOnIdle { state.value = AppUiState(access = MediaAccess.PARTIAL, catalogReady = true) }
        compose.onNodeWithText("허용한 파일 중 정리 후보가 없습니다.").assertExists()
    }

    @Test fun cleanupStage9aUsesRealNavigationOnlyAndPreservesExistingActions() {
        var duplicateOpens = 0
        var folderOpens = 0
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f, fontScale = 1.6f)) {
                    Surface(Modifier.requiredSize(320.dp, 540.dp)) {
                        CleanupScreen(
                            state = AppUiState(access = MediaAccess.FULL),
                            onOpenDuplicates = { duplicateOpens++ },
                            onOpenFolderStorage = { folderOpens++ },
                            browse = {},
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("정리").assertExists()
        compose.onNodeWithText("먼저 시작하기").assertExists()
        compose.onNodeWithText("중복 찾기").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("직접 고르기").performScrollTo().performClick()
        compose.onNodeWithText("종류별 정리").assertExists()
        compose.onNodeWithText("사진 분석").assertDoesNotExist()
        compose.onNodeWithText("비슷한 사진 찾기").assertDoesNotExist()
        compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").performScrollTo().performClick()
        compose.onNodeWithText("분석").performScrollTo().performClick()
        compose.onNodeWithContentDescription("폴더별 용량 분석 열기").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, duplicateOpens)
            assertEquals(1, folderOpens)
        }
    }

    @Test fun cleanupPrioritizesResultsAndKeepsEmptyCategoriesCompactAndNavigable() {
        val oldScreenshot = media(1, "Screenshot-old.jpg", MediaKind.PHOTO, "Pictures/Screenshots/", 1024)
        val recording = media(2, "Screen-recording.mp4", MediaKind.VIDEO, "Movies/ScreenRecords/", 2048)
        var opened: MediaFilter? = null
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                    Surface(Modifier.requiredSize(1000.dp, 760.dp)) {
                        CleanupScreen(AppUiState(access = MediaAccess.FULL, items = listOf(oldScreenshot, recording))) { opened = it }
                    }
                }
            }
        }
        compose.onNodeWithText("직접 고르기").performScrollTo().performClick()
        // Clipped bounds collapse to zero below the fold. Compare the full layout before scrolling.
        val screenshot = compose.onNodeWithText("오래된 스크린샷 후보")
        val screenRecording = compose.onNodeWithText("화면 녹화 후보")
        val screenshotY = screenshot.fetchSemanticsNode().positionInRoot.y
        val recordingY = screenRecording.fetchSemanticsNode().positionInRoot.y
        assertTrue("Reference categories are presented in a consistent vertical list", screenshotY < recordingY)
        val emptyCategory = compose.onNode(hasText("큰 동영상") and hasClickAction())
        val emptyNode = emptyCategory.fetchSemanticsNode()
        assertTrue("The first category should remain at the beginning of the list", emptyNode.positionInRoot.y < screenshotY)
        assertTrue("Even empty categories must remain compact", emptyNode.size.height in 1..60)
        screenshot.performScrollTo().assertIsDisplayed()
        screenRecording.performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("0개 · 0 B").assertDoesNotExist()
        compose.onNodeWithText("즐겨찾기·보호 파일 제외 시", substring = true).assertDoesNotExist()
        emptyCategory.performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(MediaKind.VIDEO, opened?.kind)
            assertEquals(524_288_000L, opened?.minSizeBytes)
        }
    }

    @Test fun emptyCleanupAtLargeFontKeepsEveryCategoryReachableWithoutLargeActionCards() {
        var opened: MediaFilter? = null
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f, fontScale = 1.6f)) {
                    Surface(Modifier.requiredSize(320.dp, 400.dp)) {
                        CleanupScreen(AppUiState(access = MediaAccess.FULL)) { opened = it }
                    }
                }
            }
        }
        compose.onAllNodesWithText("파일 살펴보기").assertCountEquals(0)
        compose.onNodeWithText("직접 고르기").performScrollTo().performClick()
        compose.onNode(hasText("화면 녹화 후보") and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(MediaKind.VIDEO, opened?.kind)
            assertEquals(com.hebi.gallipick.domain.CleanupCategory.SCREEN_RECORDING, opened?.category)
            assertEquals("", opened?.query)
            val saved = com.hebi.gallipick.AppSettings.encodeFilter(opened!!.copy(volume = "sd"))
            assertEquals(opened!!.copy(volume = "sd"), com.hebi.gallipick.AppSettings.decodeFilter(saved))
        }
    }

    @Test fun cleanupOldDownloadsAndLargePhotosUseIndependentFilters() {
        val oldDownload = media(3, "photo.jpg", MediaKind.PHOTO, "Download/", 12L * 1024 * 1024)
            .copy(dateTakenMs = System.currentTimeMillis(), dateAddedMs = 1L)
        var opened: MediaFilter? = null
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                    Surface(Modifier.requiredSize(360.dp, 700.dp)) {
                        CleanupScreen(AppUiState(access = MediaAccess.FULL, items = listOf(oldDownload))) { opened = it }
                    }
                }
            }
        }
        compose.onNodeWithText("직접 고르기").performScrollTo().performClick()
        compose.onNode(hasText("오래된 다운로드 파일") and hasClickAction()).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(true, opened?.downloadsOnly)
            assertEquals(true, opened?.groupByDate)
            assertEquals(com.hebi.gallipick.domain.DateField.ADDED, opened?.dateField)
            assertEquals(1L, opened?.fromDateMs)
        }
        compose.onNode(hasText("용량 큰 사진") and hasClickAction()).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(MediaKind.PHOTO, opened?.kind)
            assertEquals(10L * 1024 * 1024, opened?.minSizeBytes)
            assertEquals(com.hebi.gallipick.domain.SortField.SIZE, opened?.sortField)
            assertEquals(false, opened?.downloadsOnly)
        }
    }

    @Test fun settingsKeepReadableWidthInWideWindows() {
        val vm = AppViewModel(compose.activity.application)
        val photoListView = mutableStateOf(false)
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f)) {
                    Surface(Modifier.requiredSize(1100.dp, 760.dp)) {
                        SettingsScreen(
                            AppUiState(access = MediaAccess.FULL), vm, {}, {}, {},
                            adsPrivacyOptionsRequired = true,
                            openAdRemoval = {},
                            photoListView = photoListView.value,
                            onPhotoListViewChange = { photoListView.value = it },
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("격자").assertIsSelected()
        compose.onNodeWithText("한 줄에 표시할 파일 수").assertExists()
        compose.onNodeWithText("목록").assertIsNotSelected().performClick().assertIsSelected()
        compose.onNodeWithText("한 줄에 표시할 파일 수").assertDoesNotExist()
        compose.onNodeWithText("격자").assertIsNotSelected().performClick().assertIsSelected()
        val themeChoice = compose.onNodeWithText("기기 설정 따르기").performScrollTo().assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertTrue("Settings controls should keep a readable line length", themeChoice.width <= 640 * .6f + 1f)
        listOf(
            "광고 제거", "접근 범위 변경", "앱 권한 설정", "휴지통 열기", "분석 캐시 비우기",
            "사진 글자 색인 초기화", "광고 개인정보 선택 변경", "개인정보처리방침", "문의하기",
        ).forEach { label ->
            val button = compose.onNode(hasText(label) and hasClickAction()).performScrollTo().assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            assertTrue("$label should fill the settings card", button.width >= 560 * .6f - 1f)
        }
    }

    @Test fun secretPasswordEntryIsAvailableWhileCloudTabVisibilityIsOff() {
        val vm = AppViewModel(compose.activity.application)
        compose.setContent {
            GalliPickTheme {
                SettingsScreen(AppUiState(secretCloudVisible = false), vm, {}, {}, {})
            }
        }

        val switch = compose.onNodeWithContentDescription("시크릿 클라우드 표시")
        switch.performScrollTo().assertIsOff()
        compose.onNodeWithText("비밀번호 설정").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("뒤로").assertIsDisplayed().performClick()
        switch.assertIsOff()
    }

    private fun homeState() = AppUiState(
        access = MediaAccess.FULL, catalogReady = true,
        items = listOf(media(1, "photo.jpg", MediaKind.PHOTO, "Pictures/", 1024)),
        totalStorageBytes = 128L shl 30, freeStorageBytes = 32L shl 30,
    )

    private fun media(id: Long, name: String, kind: MediaKind, folder: String, size: Long) = MediaItem(
        uri = "content://media/external/images/media/${990_000 + id}", id = id, volume = "external_primary",
        displayName = name, kind = kind, mimeType = if (kind == MediaKind.VIDEO) "video/mp4" else "image/jpeg",
        relativePath = folder, sizeBytes = size, width = 100, height = 100, durationMs = 0,
        dateTakenMs = 1L, dateAddedMs = 1L, dateModifiedMs = 1L,
    )
}
