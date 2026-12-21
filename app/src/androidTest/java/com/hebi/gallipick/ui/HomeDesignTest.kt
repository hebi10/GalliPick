package com.hebi.gallipick.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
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
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.data.cloud.CloudSubscriptionStorageUsage
import com.hebi.gallipick.domain.MediaFilter
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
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

    private val photo = MediaItem("content://media/1", 1, "external_primary", "photo.jpg", MediaKind.PHOTO,
        "image/jpeg", "Pictures/", 6L shl 20, 1440, 1080, 0, 1, 2, 3)
    private val video = MediaItem("content://media/2", 2, "external_primary", "video.mp4", MediaKind.VIDEO,
        "video/mp4", "Movies/", (6099L shl 20) / 10, 1920, 1080, 90_000, 1, 2, 3)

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
        waitForUsage("16.0 MB")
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
        val shortcut = compose.onNodeWithText("파일 둘러보기")
        val device = compose.onNodeWithText("기기 사용량")
        val gallery = compose.onNodeWithText("갤러리 사용량")
        val deviceHeight = device.fetchSemanticsNode().size.height
        val galleryTop = gallery.getUnclippedBoundsInRoot().top
        val initial = shortcut.getUnclippedBoundsInRoot()
        val share = compose.onNodeWithContentDescription("갤러리 용량 비율, 동영상 0%, 사진 100%")
        share.assertDoesNotExist()
        compose.captureDesignEvidence("01-home-loading", dark = false)
        compose.runOnIdle { state.value = ready }
        waitForUsage("6.0 MB")
        share.assertExists()
        compose.onNodeWithText("동영상 없음").assertHasNoClickAction()
        compose.captureDesignEvidence("01-home-photo-only", dark = false)
        assertEquals("Device usage height", deviceHeight, device.fetchSemanticsNode().size.height)
        assertEquals("Gallery heading position", galleryTop, gallery.getUnclippedBoundsInRoot().top)
        assertEquals("Initial load", initial, shortcut.getUnclippedBoundsInRoot())
        compose.runOnIdle { state.value = ready.copy(loading = true) }
        share.assertDoesNotExist()
        assertEquals("Refresh", initial, shortcut.getUnclippedBoundsInRoot())
        compose.runOnIdle { state.value = ready.copy(items = listOf(photo.copy(sizeBytes = 0))) }
        waitForUsage("0 B")
        compose.onNodeWithContentDescription("갤러리 용량 비율", substring = true).assertDoesNotExist()
        compose.onNodeWithText("사진 1개 · 0 B").assertHasClickAction()
        compose.runOnIdle { state.value = ready.copy(access = MediaAccess.NONE) }
        compose.onNodeWithText("갤러리 사용량").assertDoesNotExist()
        compose.onNodeWithText("0 B", substring = true).assertDoesNotExist()
    }

    private fun waitForUsage(size: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(size).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun captureHome(dark: Boolean, subscribed: Boolean = false) {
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
                            GalliAppHeader(loading = false)
                            Row(Modifier.weight(1f)) {
                                if (wide) AppDestinationRail(Destination.HOME, {}, destinations = destinations)
                                HomeScreen(state, {}, {}, {}, {}, cloudStorage = cloud)
                            }
                            if (!wide) AppBottomNavigation(Destination.HOME, {}, destinations, compact)
                        }
                    }
                }
            }
        }
        waitForUsage("615.9 MB")
        compose.onNodeWithText("내부 저장공간 5.2 GB 남음").assertIsDisplayed()
        compose.onNodeWithText("중복 검사 시작하기").assertIsDisplayed()
        compose.onNodeWithText("615.9 MB").assertIsDisplayed()
        compose.onNodeWithContentDescription("갤러리 용량 비율, 동영상 99%, 사진 1%").assertIsDisplayed()
        compose.onNodeWithText("동영상 1개 · 609.9 MB").assert(hasStateDescription("갤러리의 99%"))
            .assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("사진 1개 · 6.0 MB").assert(hasStateDescription("갤러리의 1%"))
            .assertIsDisplayed().assertHasClickAction()
        val candidate = compose.onNodeWithText("큰 동영상").assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot()
        val homeTab = compose.onNodeWithText("홈").getUnclippedBoundsInRoot()
        assertTrue("The entire shortcut must fit above navigation", candidate.bottom <= homeTab.top)
        val cloudBar = compose.onNodeWithContentDescription("클라우드 저장공간 사용률")
        if (subscribed) {
            val device = compose.onNodeWithContentDescription("기기 저장공간 사용률").getUnclippedBoundsInRoot()
            val cloudBounds = cloudBar.assertIsDisplayed().getUnclippedBoundsInRoot()
            val welcome = compose.onNodeWithText("중복 검사를 시작해 보세요").getUnclippedBoundsInRoot()
            assertTrue(device.bottom <= cloudBounds.top && cloudBounds.bottom <= welcome.top)
            compose.onNodeWithText("(24%)", substring = true).assertIsDisplayed()
        } else {
            cloudBar.assertDoesNotExist()
            compose.onNodeWithText("클라우드 저장공간").assertDoesNotExist()
        }
        compose.captureDesignEvidence(if (subscribed) "01-home-cloud" else "01-home", dark)
    }
}
