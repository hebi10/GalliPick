package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdaptiveNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun navigationAvoidsCutoutsOnEitherSideWithoutStackingOverlappingSystemBars() {
        val cutout = mutableStateOf(WindowInsets(left = 48, top = 16))
        compose.setContent {
            GalliPickTheme {
                AppViewport(
                    systemBars = WindowInsets(top = 24, right = 12, bottom = 32),
                    displayCutout = cutout.value,
                ) {
                    Row(Modifier.fillMaxSize().testTag("app-content")) {
                        AppDestinationRail(Destination.HOME, {})
                    }
                }
            }
        }

        val window = compose.onRoot().fetchSemanticsNode().boundsInRoot
        fun assertContentInsets(left: Float, right: Float) {
            val content = compose.onNodeWithTag("app-content").fetchSemanticsNode().boundsInRoot
            assertEquals(window.left + left, content.left, 1f)
            assertEquals(window.top + 24f, content.top, 1f)
            assertEquals(window.right - right, content.right, 1f)
            assertEquals(window.bottom - 32f, content.bottom, 1f)
            val home = tab(Destination.HOME).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(home.left >= content.left && home.top >= content.top)
        }
        assertContentInsets(left = 48f, right = 12f)
        compose.runOnIdle { cutout.value = WindowInsets(right = 48) }
        assertContentInsets(left = 0f, right = 48f)
    }

    @Test fun phoneLandscapeShowsEveryDestinationWithFullTouchTargets() {
        var opened: Destination? = null
        showRail(height = 280.dp, onNavigate = { opened = it })

        assertEquals(listOf("홈", "파일", "정리", "설정"), visibleDestinations().map { it.title })
        compose.onNode(hasText("중복") and hasClickAction()).assertDoesNotExist()
        val rail = compose.onNodeWithTag("destination-rail").fetchSemanticsNode().boundsInRoot
        visibleDestinations().forEach { destination ->
            val tab = tab(destination).assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            val bounds = tab.fetchSemanticsNode().boundsInRoot
            assertTrue("${destination.title} must fit completely inside the short rail", bounds.top >= rail.top && bounds.bottom <= rail.bottom)
        }
        tab(Destination.SETTINGS).performClick()
        compose.runOnIdle { assertEquals(Destination.SETTINGS, opened) }
    }

    @Test fun veryShortRailAtLargeFontLetsSettingsScrollIntoViewAndOpen() {
        var opened: Destination? = null
        showRail(height = 180.dp, fontScale = 1.6f, onNavigate = { opened = it })

        tab(Destination.SETTINGS).assertIsNotDisplayed().performScrollTo()
            .assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(Destination.SETTINGS, opened) }
        tab(Destination.HOME).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }

    @Test fun tallRailRetainsComfortableFullSizeDestinations() {
        var opened: Destination? = null
        showRail(height = 700.dp, onNavigate = { opened = it })

        visibleDestinations().forEach { destination ->
            tab(destination).assertIsDisplayed().assertHeightIsAtLeast(60.dp)
        }
        tab(Destination.HOME).assertIsSelected()
        tab(Destination.SETTINGS).performClick()
        compose.runOnIdle { assertEquals(Destination.SETTINGS, opened) }
    }

    @Test fun cloudTabCanScrollIntoViewInShortLargeFontRail() {
        var opened: Destination? = null
        showRail(height = 180.dp, fontScale = 1.6f, cloudEnabled = true, onNavigate = { opened = it })

        tab(Destination.CLOUD).performScrollTo()
            .assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(Destination.CLOUD, opened) }
        tab(Destination.SETTINGS).performScrollTo().assertIsDisplayed()
    }

    private fun tab(destination: Destination) = compose.onNode(hasText(destination.title) and hasClickAction())

    private fun showRail(height: Dp, fontScale: Float = 1f, cloudEnabled: Boolean = false, onNavigate: (Destination) -> Unit) {
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalDensity provides Density(.6f, fontScale)) {
                    AppDestinationRail(
                        current = Destination.HOME,
                        onNavigate = onNavigate,
                        modifier = Modifier.requiredSize(100.dp, height).testTag("destination-rail"),
                        destinations = visibleDestinations(cloudEnabled),
                    )
                }
            }
        }
    }
}
