package com.hebi.gallipick.update

import android.view.KeyEvent
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.ui.GalliPickTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayUpdateDialogTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val prompt = mutableStateOf<UpdatePrompt?>(null)
    private val confirmed = mutableListOf<UpdatePrompt>()

    @Test fun restartSharesTheOfferDialogCenterAndWaitsForConfirmation() {
        show(UpdatePrompt.DOWNLOAD)
        val offer = center("play-update-offer")
        compose.onNodeWithText("업데이트").performClick()
        val install = center("play-update-install")
        assertEquals(offer.x, install.x, 2f)
        assertEquals(offer.y, install.y, 2f)
        compose.onNodeWithText("재시작 후 설치").assertIsDisplayed().performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(listOf(UpdatePrompt.DOWNLOAD, UpdatePrompt.INSTALL), confirmed)
    }

    @Test fun laterAndBackDismissWithoutInstalling() {
        show(UpdatePrompt.INSTALL)
        compose.onNodeWithText("나중에").performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { prompt.value = UpdatePrompt.INSTALL }
        compose.onNodeWithTag("play-update-install").assertIsDisplayed()
        compose.waitUntil(5_000) {
            compose.runOnIdle {
                val activityWindow = compose.activity.window.decorView
                WindowInspector.getGlobalWindowViews().any { it !== activityWindow && it.hasWindowFocus() }
            }
        }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle {
            assertEquals(null, prompt.value)
            assertEquals(emptyList<UpdatePrompt>(), confirmed)
        }
    }

    private fun center(tag: String): Offset {
        val node = compose.onNodeWithTag(tag).assertIsDisplayed().assert(hasAnyAncestor(isDialog()))
            .fetchSemanticsNode()
        return compose.runOnIdle {
            val coordinates = node.layoutInfo.coordinates
            coordinates.localToScreen(Offset(coordinates.size.width / 2f, coordinates.size.height / 2f))
        }
    }

    private fun show(initial: UpdatePrompt) {
        prompt.value = initial
        compose.setContent {
            GalliPickTheme {
                prompt.value?.let { current ->
                    PlayUpdateDialog(
                        current, failed = false, busy = false,
                        confirm = {
                            confirmed += current
                            prompt.value = if (current == UpdatePrompt.DOWNLOAD) UpdatePrompt.INSTALL else null
                        },
                        dismiss = { prompt.value = null },
                    )
                }
            }
        }
    }
}
