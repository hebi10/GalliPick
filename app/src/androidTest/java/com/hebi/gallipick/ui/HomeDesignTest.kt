package com.hebi.gallipick.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.data.cloud.CloudSubscriptionStorageUsage
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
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

    private fun captureHome(dark: Boolean, subscribed: Boolean = false) {
        val cloud = if (subscribed) HomeCloudStorage(
            usage = CloudSubscriptionStorageUsage(2_400_000_000L, 10_000_000_000L, Long.MAX_VALUE),
        ) else HomeCloudStorage()
        val state = AppUiState(
            access = MediaAccess.FULL, catalogReady = true,
            totalStorageBytes = 128L shl 30, freeStorageBytes = (52L shl 30) / 10,
            items = listOf(
                MediaItem("content://media/1", 1, "external_primary", "photo.jpg", MediaKind.PHOTO,
                    "image/jpeg", "Pictures/", 6L shl 20, 1440, 1080, 0, 1, 2, 3),
                MediaItem("content://media/2", 2, "external_primary", "video.mp4", MediaKind.VIDEO,
                    "video/mp4", "Movies/", (6099L shl 20) / 10, 1920, 1080, 90_000, 1, 2, 3),
            ),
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
        compose.waitUntil(5_000) { compose.onAllNodesWithText("615.9 MB").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("내부 저장공간 5.2 GB 남음").assertIsDisplayed()
        compose.onNodeWithText("중복 검사 시작하기").assertIsDisplayed()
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
