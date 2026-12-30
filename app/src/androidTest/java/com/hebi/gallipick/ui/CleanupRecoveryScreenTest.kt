package com.hebi.gallipick.ui

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.data.CleanupReceiptStore
import com.hebi.gallipick.domain.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CleanupRecoveryScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun photo(id: Long) = MediaItem(
        "content://media/external_primary/images/media/$id", id, "external_primary", "photo$id.jpg",
        MediaKind.PHOTO, "image/jpeg", "DCIM/", 1024L, 20, 30, 0, 10, 20, 30,
        generationModified = 12, isTrashed = true, volumeVersion = "epoch",
    )
    private val move = CleanupHistoryEntry(
        "move", System.currentTimeMillis(), CleanupHistoryAction.MOVE_TO_TRASH, 4, 3, 3072L,
        (1L..3L).mapTo(hashSetOf()) { requireNotNull(CleanupRecovery.key(photo(it))) },
    )

    @Test fun onlyTheSelectedMoveCanReachAndroidReview() {
        val state = AppUiState(
            access = MediaAccess.FULL, catalogReady = true,
            trashed = listOf(photo(1), photo(2).copy(generationModified = 15), photo(4)),
            items = listOf(photo(3).copy(isTrashed = false, generationModified = 13)),
        )
        var submitted = emptyList<MediaItem>()
        compose.setContent { GalliPickTheme {
            CleanupHistoryScreen(listOf(move), {}, {}, {}, state = state, onRestore = { submitted = it })
        } }
        compose.onNodeWithText("이 작업만 복원").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("선택한 0개 복원").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("선택한 0개 복원").assertIsNotEnabled()
        compose.onNodeWithText("이미 복원 1개 · 확인 불가 1개", substring = true).assertExists()
        compose.onNodeWithText("photo4.jpg").assertDoesNotExist()
        compose.onNodeWithContentDescription("휴지통 전체 선택").performClick()
        compose.onNodeWithText("선택한 1개 복원").performClick()
        compose.runOnIdle { assertEquals(listOf(photo(1)), submitted) }
    }

    @Test fun operationShortcutDoesNotPickTheMostRecentOrAnUnrelatedReceipt() {
        val state = AppUiState(access = MediaAccess.FULL, catalogReady = true, trashed = listOf(photo(1), photo(4)))
        val other = move.copy(id = "other", restoreKeys = setOf(requireNotNull(CleanupRecovery.key(photo(4)))))
        compose.setContent { GalliPickTheme {
            CleanupHistoryScreen(listOf(other, move), {}, {}, {}, state = state,
                onRestore = { error("Opening a receipt must not restore") }, initialEntryId = "move")
        } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("선택한 0개 복원").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("photo1.jpg").assertExists()
        compose.onNodeWithText("photo4.jpg").assertDoesNotExist()
        compose.onNodeWithText("선택한 0개 복원").assertIsNotEnabled()
    }

    @Test fun receiptsAreDiscardedOnRecordDeletionClearAndExpiry() {
        val prefs = InstrumentationRegistry.getInstrumentation().context
            .getSharedPreferences("recovery-test", Context.MODE_PRIVATE)
        val store = CleanupReceiptStore(prefs)
        val rows = listOf(move.copy(restoreKeys = emptySet()))
        store.save(move)
        assertEquals(listOf(move), CleanupReceiptStore(prefs).attach(rows, move.occurredAtMs))
        store.remove(move.id)
        assertEquals(rows, store.attach(rows, move.occurredAtMs))
        store.save(move)
        store.clear()
        assertEquals(rows, store.attach(rows, move.occurredAtMs))
        store.save(move)
        assertEquals(rows, store.attach(rows, move.occurredAtMs + CleanupRecovery.LIFETIME_MS))
        assertEquals(0, prefs.all.size)
    }
}
