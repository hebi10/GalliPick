package com.hebi.gallipick.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertHasClickAction
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudAccountSession
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DesignEvidenceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun capture019ForDesignReview() = capture019(compose)

    @Test fun cleanupLight() = captureCleanup(dark = false)

    @Test fun cleanupDark() = captureCleanup(dark = true)

    private fun captureCleanup(dark: Boolean) {
        val vm = compose.runOnIdle { ViewModelProvider(compose.activity)[AppViewModel::class.java] }
        val connection = CloudAccountConnection(
            session = CloudAccountSession(null),
            getGoogleIdToken = { error("Design captures must not sign in") },
        )
        compose.setContent {
            GalliPickTheme(if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT) {
                GalliPickApp(
                    vm, {}, {}, {}, {},
                    cloudContent = { _, _ -> },
                    cloudConnection = connection,
                    refreshCloudAccessInAppUi = false,
                )
            }
        }
        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNode(tab and hasText("정리")).performClick().assertIsSelected().assertIsDisplayed()
        compose.onAllNodes(tab).assertCountEquals(5)
        compose.onNode(tab and hasText("보관")).assertIsDisplayed()
        compose.onNodeWithText("비슷한 사진 비교").assertIsDisplayed()
        compose.onNodeWithText("한 장씩 넘기기").assertHasClickAction()
        compose.captureDesignEvidence("02-cleanup", dark)
        listOf("중복 찾기", "큰 영상", "목표 용량", "저장한 검토", "기기 폴더별 관리").forEach {
            compose.onNodeWithText(it).performScrollTo().assertIsDisplayed()
        }
    }
}

internal fun ComposeContentTestRule.captureDesignEvidence(scene: String, dark: Boolean, dialog: Boolean = false) {
    waitForIdle()
    val output = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
    val directory = output?.let(::File)
        ?: File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "test-screenshots")
    check(directory.isDirectory || directory.mkdirs()) { "Cannot create screenshot directory: $directory" }
    val mode = if (dark) "dark" else "light"
    val target = File(directory, "UX010-$scene-$mode.png")
    val bitmap = (if (dialog) onNode(isDialog()) else onRoot()).captureToImage().asAndroidBitmap()
    try {
        target.outputStream().use { stream ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "Cannot encode ${target.name}" }
        }
    } finally {
        bitmap.recycle()
    }
}
