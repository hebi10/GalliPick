package com.hebi.gallipick.ui

import android.view.KeyEvent
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.AppThemeMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ToolExitConfirmationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val exit = ToolExitGuard()
    private val current = mutableStateOf<ToolWork?>(null)
    private val events = mutableListOf<String>()

    @Test fun interruptionLight() = stopCompression(dark = false, rail = false)
    @Test fun interruptionDark() = stopCompression(dark = true, rail = true)

    private fun stopCompression(dark: Boolean, rail: Boolean) {
        val job = Job()
        val releaseCleanup = CompletableDeferred<Unit>()
        // Hold cancellation open so a missing join cannot pass by finishing synchronously.
        CoroutineScope(job + Dispatchers.Main.immediate).launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    releaseCleanup.await()
                    events += "cleanup"
                    current.value = null
                }
            }
        }
        try {
            showTool(ToolWorkKind.PREPARE, job, dark, rail)
            compose.onNodeWithText("압축 중 · 3 / 8").assertIsDisplayed()
            compose.onNodeWithText("파일").assertIsDisplayed().performClick()
            compose.onNodeWithText("작업을 중지하고 나갈까요?").assertIsDisplayed()
            compose.onNodeWithText("준비 중인 압축 사본", substring = true).assertIsDisplayed()
            compose.onNodeWithText("계속 작업").assertIsEnabled()
            compose.runOnIdle {
                exit.request { events += "second" }
                assertTrue(job.isActive)
                assertTrue(events.isEmpty())
            }
            compose.captureDesignEvidence("05-interruption", dark, dialog = true)
            compose.onNodeWithText("중지하고 나가기").assertIsEnabled()
                .performSemanticsAction(SemanticsActions.OnClick) { click ->
                    click()
                    click()
                }
            compose.onNodeWithText("작업을 중지하고 있어요").assertIsDisplayed()
            compose.onNodeWithText("중지하고 나가기").assertDoesNotExist()
            compose.runOnIdle {
                assertTrue(job.isCancelled)
                assertFalse(job.isCompleted)
                exit.request { events += "during cleanup" }
                assertTrue(events.isEmpty())
                releaseCleanup.complete(Unit)
            }
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.runOnIdle {
                assertTrue(job.isCompleted)
                assertEquals(listOf("cleanup", "discard", "FILES"), events)
            }
        } finally {
            releaseCleanup.complete(Unit)
            job.cancel()
        }
    }

    @Test fun systemAndHeaderBackCanDismissWithoutStoppingBackup() {
        val job = Job()
        showTool(ToolWorkKind.BACKUP, job)
        // The activity can be RESUMED while Android is still handing focus over
        // from the previous test's window. Only a focused activity can receive Back.
        compose.waitUntil(5_000) {
            compose.runOnUiThread { compose.activity.hasWindowFocus() }
        }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("작업을 중지하고 나갈까요?").assertIsDisplayed()
        compose.onNodeWithText("파일이 일부 남을 수 있습니다", substring = true).assertIsDisplayed()
        // A visible Compose dialog may not own Android's Back key yet.
        compose.waitUntil(5_000) {
            compose.runOnUiThread {
                val activityWindow = compose.activity.window.decorView
                WindowInspector.getGlobalWindowViews().any {
                    it !== activityWindow && it.isAttachedToWindow && it.hasWindowFocus()
                }
            }
        }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("백업 중 · 3 / 8").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(job.isActive)
            assertTrue(events.isEmpty())
        }
        compose.onNodeWithContentDescription("정리로 돌아가기").performClick()
        compose.onNodeWithText("계속 작업").performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("백업 중 · 3 / 8").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(job.isActive)
            assertTrue(events.isEmpty())
            job.complete()
        }
    }

    @Test fun reselectCleanupKeepsDraftUntilDiscardIsConfirmed() {
        showTool(ToolWorkKind.DRAFT)
        compose.onNodeWithText("정리").assertIsSelected().performClick()
        compose.onNodeWithText("비교용 사본을 버리고 나갈까요?").assertIsDisplayed()
        compose.onNodeWithText("저장하지 않은 압축 사본만", substring = true).assertIsDisplayed()
        compose.onNodeWithText("계속 비교").performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("비교용 사본 3개").assertIsDisplayed()
        compose.runOnIdle { assertTrue(events.isEmpty()) }
        compose.onNodeWithContentDescription("정리로 돌아가기").performClick()
        compose.onNodeWithText("버리고 나가기").performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("discard", "back"), events) }
    }

    @Test fun completedSaveClearsPendingDestinationAndShowsResult() {
        val job = Job()
        showTool(ToolWorkKind.SAVE, job)
        compose.onNodeWithText("홈").performClick()
        compose.onNodeWithText("작업을 중지하고 나갈까요?").assertIsDisplayed()
        compose.onNodeWithText("이미 저장된 사본은 갤러리에 남습니다", substring = true).assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(job.complete())
            current.value = null
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("사본 8개 저장 완료").assertIsDisplayed()
        compose.runOnIdle { assertTrue(events.isEmpty()) }
        compose.onNodeWithText("파일").performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("FILES"), events) }
    }

    private fun showTool(kind: ToolWorkKind, job: Job? = null, dark: Boolean = false, rail: Boolean = false) {
        current.value = ToolWork(kind, job) {
            events += "discard"
            current.value = null
        }
        val back = { exit.request { events += "back" } }
        val navigate: (Destination) -> Unit = { destination -> exit.request { events += destination.name } }
        val title = if (kind == ToolWorkKind.BACKUP) GalleryTool.BACKUP.label else GalleryTool.COMPRESS.label
        compose.setContent {
            GalliPickTheme(if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT) {
                BindToolExit(exit) { current.value }
                BackHandler(onBack = back)
                Surface(Modifier.fillMaxSize(), color = AppBackground) {
                    AppViewport {
                        Column(Modifier.fillMaxSize()) {
                            Row(Modifier.weight(1f)) {
                                if (rail) AppDestinationRail(Destination.CLEANUP, navigate)
                                Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                                    ToolHeader(title, back)
                                    Text(when (current.value?.kind) {
                                        ToolWorkKind.PREPARE -> "압축 중 · 3 / 8"
                                        ToolWorkKind.SAVE -> "저장 중 · 3 / 8"
                                        ToolWorkKind.BACKUP -> "백업 중 · 3 / 8"
                                        ToolWorkKind.DRAFT -> "비교용 사본 3개"
                                        null -> if (kind == ToolWorkKind.SAVE) "사본 8개 저장 완료" else ""
                                    })
                                }
                            }
                            if (!rail) AppBottomNavigation(Destination.CLEANUP, navigate, visibleDestinations(), false)
                        }
                    }
                }
                ToolExitConfirmation(exit)
            }
        }
    }
}
