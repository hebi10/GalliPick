package com.hebi.gallipick.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CartReviewTest {
    // Deliver overview results on the Compose test clock, even when I/O finishes on a worker.
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val compose = createComposeRule(effectContext = StandardTestDispatcher())
    private val rows = (1L..502L).map {
        MediaItem("content://fixtures/$it", it, "external_primary", "$it.jpg", MediaKind.PHOTO,
            "image/jpeg", "DCIM/", 2048, 48, 48, 0, 1, 2, 3, volumeVersion = "A")
    }

    @Test fun partialAdditionAtTheLimitDoesNotReplaceItemsOrLoseTheSessionOnRotation() {
        val cart = GalleryCart()
        assertEquals(0, cart.add(emptyList()))
        assertEquals(499, cart.add(rows.take(499)))
        assertEquals(1, cart.add(rows.takeLast(3)))
        assertEquals(0, cart.add(rows.takeLast(3)))
        assertEquals(rows.take(500), cart.files)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            GalliPickTheme {
                CartNotice(CartReceipt(1, 3, rows.takeLast(3).map { it.uri }.toSet()), cart,
                    AppUiState(access = MediaAccess.FULL, catalogReady = true, items = rows), {}, {})
            }
        }
        compose.onNodeWithText("3개 중 1개 담음").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("총 500개 · 이동 검토 가능 500개").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(500, cart.files.size)
        assertTrue(GalleryCart().files.isEmpty())
    }

    @Test fun changedVersionAndProtectedFileAreExcludedBeforeRequestingReview() {
        val cart = GalleryCart()
        val state = mutableStateOf(AppUiState(access = MediaAccess.FULL, catalogReady = true, items = rows.take(3)))
        val submitted = mutableListOf<MediaItem>()
        assertEquals(3, cart.add(rows.take(3)))
        val original = rows[0]
        compose.setContent {
            GalliPickTheme { CartScreen(cart, state.value, {}, { submitted.addAll(it) }, {}, "파일로 돌아가기") }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("총 3개 · 이동 검토 가능 3개").fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle {
            state.value = state.value.copy(items = listOf(original, rows[1].copy(volumeVersion = "B"),
                rows[2].copy(isProtected = true)))
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("총 3개 · 이동 검토 가능 1개").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("파일로 돌아가기").assertIsDisplayed()
        compose.onNode(hasText("이동 검토", substring = true) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf(original), submitted) }
    }
}
