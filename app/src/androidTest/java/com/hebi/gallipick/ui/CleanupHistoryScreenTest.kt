package com.hebi.gallipick.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.domain.CleanupHistoryAction
import com.hebi.gallipick.domain.CleanupHistoryEntry
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CleanupHistoryScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val recentDate = LocalDate.of(2026, 12, 10)
    private val earlierDate = recentDate.minusDays(1)
    private val history = listOf(
        CleanupHistoryEntry("move", at(recentDate, 8, 15), CleanupHistoryAction.MOVE_TO_TRASH, 3, 2, 4096),
        CleanupHistoryEntry("restore", at(recentDate, 12, 5), CleanupHistoryAction.RESTORE, 1, 1, 2048),
    )

    @Test fun historyShowsConfirmedCountAndLabelsPartialOperationsAccurately() {
        val completed = CleanupHistoryEntry(
            "completed", at(recentDate, 10, 30), CleanupHistoryAction.MOVE_TO_TRASH, 2, 2, 8192,
        )
        render(history + completed)
        compose.onNodeWithText("총 3건").assertIsDisplayed()
        assertRowText("move", "휴지통 이동", "요청 3개 중 2개 이동", "옮긴 파일 용량 ${bytesLabel(4096)}")
        assertRowText("restore", "파일 복원", "1개 복원", "복원한 파일 용량 ${bytesLabel(2048)}")
        assertRowText("completed", "휴지통 이동", "2개 이동", "옮긴 파일 용량 ${bytesLabel(8192)}")
    }

    @Test fun historyGroupsDatesAndRowsInNewestFirstOrder() {
        val earlier = CleanupHistoryEntry(
            "earlier", at(earlierDate, 20, 25), CleanupHistoryAction.MOVE_TO_TRASH, 2, 2, 8192,
        )
        render(listOf(history.first(), earlier, history.last()), density = 1.8f, onOpenTrash = {})
        val recent = compose.onNodeWithTag("cleanup-history-date-$recentDate").assertIsDisplayed()
        val previous = compose.onNodeWithTag("cleanup-history-date-$earlierDate").assertIsDisplayed()
        compose.onNodeWithText("2026년 12월 10일 목요일").assertIsDisplayed()
        compose.onNodeWithText("2026년 12월 9일 수요일").assertIsDisplayed()
        assertRowText("restore", "12:05")
        assertRowText("move", "08:15")
        assertRowText("earlier", "20:25")
        val positions = listOf(recent, row("restore"), row("move"), previous, row("earlier"))
            .map { it.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top }
        assertTrue("History day groups and entries should descend by local date and time",
            positions.zipWithNext().all { (above, below) -> above < below })
        capture("cleanup-history-light")
    }

    @Test fun individualRecordDeleteRequiresExplicitConfirmation() {
        val deleted = mutableListOf<String>()
        render(history, onDelete = { deleted += it })
        compose.onNodeWithText("기록 삭제").assertDoesNotExist()
        compose.onNodeWithTag("cleanup-history-entry-options-move").performClick()
        compose.onNodeWithText("기록 삭제").assertIsDisplayed()
        compose.onNodeWithText("삭제 확인").assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<String>(), deleted) }
        compose.onNodeWithText("기록 삭제").performClick()
        compose.runOnIdle { assertEquals(emptyList<String>(), deleted) }
        compose.onNodeWithText("취소").performClick()
        row("move").assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<String>(), deleted) }

        compose.onNodeWithTag("cleanup-history-entry-options-restore").performClick()
        compose.onNodeWithText("기록 삭제").performClick()
        compose.onNodeWithText("삭제 확인").performClick()
        compose.runOnIdle { assertEquals(listOf("restore"), deleted) }
    }

    @Test fun clearAllRequiresExplicitConfirmation() {
        var cleared = 0
        render(history, onClear = { cleared++ })
        compose.onNodeWithText("전체 기록 삭제").assertDoesNotExist()
        compose.onNodeWithContentDescription("정리 기록 더보기").performClick()
        compose.onNodeWithText("전체 삭제 확인").assertDoesNotExist()
        compose.onNodeWithText("전체 기록 삭제").performClick()
        compose.runOnIdle { assertEquals(0, cleared) }
        compose.onNodeWithText("취소").performClick()
        compose.runOnIdle { assertEquals(0, cleared) }

        compose.onNodeWithContentDescription("정리 기록 더보기").performClick()
        compose.onNodeWithText("전체 기록 삭제").performClick()
        compose.onNodeWithText("전체 삭제 확인").performClick()
        compose.runOnIdle { assertEquals(1, cleared) }
    }

    @Test fun emptyHistoryShowsNoDestructiveAction() {
        render(emptyList())
        compose.onNodeWithText("정리 기록이 없습니다").assertExists()
        compose.onNodeWithContentDescription("정리 기록 더보기").assertDoesNotExist()
        compose.onNodeWithContentDescription("휴지통 이동 기록 더보기").assertDoesNotExist()
        compose.onNodeWithText("전체 기록 삭제").assertDoesNotExist()
        compose.onNodeWithText("기록 삭제").assertDoesNotExist()
    }

    @Test fun historyProvidesAccessToTrashEvenWithoutRecordedCleanup() {
        var opened = 0
        render(emptyList(), onOpenTrash = { opened++ })
        compose.onNodeWithText("휴지통·복원").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun narrowLargeTextHistoryKeepsStatusAndMenusReachable() {
        var opened = 0
        render(history, width = 320, fontScale = 1.6f, density = 1.8f,
            theme = AppThemeMode.DARK, onOpenTrash = { opened++ })
        compose.onNodeWithText("휴지통·복원").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, opened) }
        assertRowText("move", "요청 3개 중 2개 이동", "옮긴 파일 용량 ${bytesLabel(4096)}")
        val resultLayout = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("요청 3개 중 2개 이동")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(resultLayout) }
        assertEquals(1, resultLayout.single().lineCount)

        val moveOptions = compose.onNodeWithContentDescription("휴지통 이동 기록 더보기").assertIsDisplayed()
        val rowBounds = row("move").fetchSemanticsNode().boundsInRoot
        val actionBounds = moveOptions.fetchSemanticsNode().boundsInRoot
        assertTrue("The menu button must remain within its row",
            actionBounds.left >= rowBounds.left && actionBounds.right <= rowBounds.right)
        capture("cleanup-history-dark-large-text")
        moveOptions.performClick()
        compose.onNodeWithText("기록 삭제").assertIsDisplayed()
    }

    private fun assertRowText(id: String, vararg values: String) {
        values.forEach { value ->
            compose.onNode(hasText(value) and hasAnyAncestor(hasTestTag("cleanup-history-entry-$id")))
                .assertIsDisplayed()
        }
    }

    private fun row(id: String) = compose.onNodeWithTag("cleanup-history-entry-$id")

    private fun capture(name: String) {
        val output = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        val directory = File(output).apply { mkdirs() }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(directory, "$name.png").outputStream().use { stream ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
        }
    }

    private fun at(date: LocalDate, hour: Int, minute: Int): Long =
        date.atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun render(
        entries: List<CleanupHistoryEntry>,
        onDelete: (String) -> Unit = {},
        onClear: () -> Unit = {},
        onOpenTrash: (() -> Unit)? = null,
        width: Int = 360,
        fontScale: Float = 1f,
        density: Float = .6f,
        theme: AppThemeMode = AppThemeMode.LIGHT,
    ) {
        compose.setContent {
            GalliPickTheme(theme) {
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                    Surface(Modifier.requiredSize(width.dp, 800.dp)) {
                        CleanupHistoryScreen(entries, {}, onDelete, onClear, onOpenTrash)
                    }
                }
            }
        }
    }
}
