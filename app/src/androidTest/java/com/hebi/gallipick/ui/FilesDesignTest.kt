package com.hebi.gallipick.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.Stage7aFixtureMedia
import com.hebi.gallipick.domain.MediaFilter
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.MediaQuery
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FilesDesignTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun filesLight() = addCopiesAndOpenCart(dark = false)
    @Test fun filesDark() = addCopiesAndOpenCart(dark = true)

    private fun addCopiesAndOpenCart(dark: Boolean) {
        val forest = photo(7, "숲길 사본.jpg", 124)
        val lake = photo(4, "호숫가 사본.jpg", 198)
        val mountain = photo(11, "산마루 사본.jpg", 108)
        val items = listOf(forest, lake, mountain)
        val originals = items.map { File(requireNotNull(Uri.parse(it.uri).path)) }.associateWith { it.readBytes() }
        val filter = MediaFilter()
        var state by mutableStateOf(AppUiState(
            access = MediaAccess.FULL, catalogReady = true, items = items,
            filter = filter, filtered = MediaQuery.apply(items, filter), fileGridColumns = 3, fileListView = false,
        ))
        val cart = GalleryCart()
        var cartOpen by mutableStateOf(false)
        val actions = FilesScreenActions(
            setFilter = { next -> state = state.copy(filter = next, filtered = MediaQuery.apply(items, next)) },
            selectAll = { files -> state = state.copy(selected = files.map { it.uri }.toSet()) },
            toggleSelection = {}, clearSelection = { state = state.copy(selected = emptySet()) },
            savePreset = {}, deletePreset = {}, setProtected = { _, _ -> }, refresh = {},
        )
        compose.setContent {
            GalliPickTheme(if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT) {
                Surface(Modifier.fillMaxSize(), color = AppBackground) {
                    AppViewport {
                        val destinations = visibleDestinations(cloudEnabled = true)
                        val compact = maxWidth < 380.dp * LocalDensity.current.fontScale
                        val wide = maxWidth >= 650.dp
                        Column(Modifier.fillMaxSize()) {
                            if (!cartOpen) GalliFilesHeader(false, {}, false, {})
                            Row(Modifier.weight(1f)) {
                                if (wide) AppDestinationRail(Destination.FILES, {}, destinations = destinations)
                                if (cartOpen) {
                                    CartScreen(cart, state, { cartOpen = false }, {}, {}, backLabel = "파일로 돌아가기")
                                } else {
                                    FilesScreenContent(
                                        state, wide, trash = { error("Unexpected trash request") },
                                        open = {}, requestAccess = {}, actions = actions,
                                        cloudFiles = CloudFilesUiState(enabled = true, online = false),
                                        cart = cart, onOpenCart = { cartOpen = true },
                                    )
                                }
                            }
                            if (!wide) AppBottomNavigation(Destination.FILES, {}, destinations, compact)
                        }
                    }
                }
            }
        }

        compose.onNodeWithTag("files-sort-size-desc").performClick().assertIsSelected()
        compose.onNodeWithText("선택 가능 3개").performClick()
        compose.onNodeWithText("3개 선택").assertIsDisplayed()
        compose.onNodeWithText("정리 장바구니에 담기").performClick()
        compose.runOnIdle {
            assertTrue(state.selected.isEmpty())
            assertEquals(listOf(lake, forest, mountain), cart.files)
        }
        compose.onNodeWithText("정리 장바구니에 담기").assertDoesNotExist()
        compose.onNodeWithText("3개 담음").assertIsDisplayed()
        compose.onNodeWithText("이번 실행 동안만 보관합니다").assertIsDisplayed()
        awaitCartSummary(3)
        val openCart = compose.onNodeWithText("장바구니 보기").assertIsDisplayed()
        val larger = compose.onNodeWithText("198.0 MB", substring = true, useUnmergedTree = true)
        val smaller = compose.onNodeWithText("124.0 MB", substring = true, useUnmergedTree = true)
        val first = larger.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val second = smaller.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(first.top < second.top || (first.top == second.top && first.left < second.left))
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("media-thumbnail-ready", useUnmergedTree = true)
                .fetchSemanticsNodes().size == 3
        }
        compose.captureDesignEvidence("03-files", dark)

        openCart.performClick()
        compose.onNodeWithText("정리 장바구니").assertIsDisplayed()
        awaitCartSummary(3)
        compose.onNodeWithText(lake.displayName).assertIsDisplayed()
        compose.onAllNodesWithText("빼기").onFirst().performClick()
        awaitCartSummary(2)
        compose.onNodeWithText(lake.displayName).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(forest, mountain), cart.files) }
        compose.onNodeWithContentDescription("파일로 돌아가기").performClick()
        compose.onNodeWithText("선택 가능 3개").assertIsDisplayed()
        compose.onNodeWithContentDescription(lake.displayName).assertIsDisplayed()
        originals.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
    }

    private fun awaitCartSummary(count: Int) {
        val text = "총 ${count}개 · 이동 검토 가능 ${count}개"
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    // Only the catalog sizes are simulated. The decoder reads small test JPEGs from private cache.
    private fun photo(seed: Int, name: String, sizeMb: Long): MediaItem {
        val file = File(compose.activity.cacheDir, "ux010-files-$seed.jpg")
        file.writeBytes(Stage7aFixtureMedia.sceneJpeg(seed))
        val date = 1_796_083_200_000L + seed * 86_400_000L
        return MediaItem(
            uri = Uri.fromFile(file).toString(), id = seed.toLong(), volume = "external_primary",
            displayName = name, kind = MediaKind.PHOTO, mimeType = "image/jpeg",
            relativePath = "Pictures/", sizeBytes = sizeMb shl 20, width = 720, height = 480,
            durationMs = 0, dateTakenMs = date, dateAddedMs = date, dateModifiedMs = date,
        )
    }
}
