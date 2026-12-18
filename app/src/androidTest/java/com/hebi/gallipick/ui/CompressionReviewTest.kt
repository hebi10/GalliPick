package com.hebi.gallipick.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.hebi.gallipick.data.CompressedCopy
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CompressionReviewTest {
    @get:Rule val compose = createComposeRule()

    private fun copy(id: Long, bytes: Long): CompressedCopy {
        val source = MediaItem("content://fixture/$id", id, "external_primary", "$id.jpg",
            MediaKind.PHOTO, "image/jpeg", "DCIM/", 25_165_824, 3840, 2160, 0, 1, 2, 3)
        return CompressedCopy(source, File("$id.jpg"), bytes, ByteArray(32))
    }

    @Test fun onlyRemainingCopiesAreOfferedForSaving() {
        val copies = mutableStateListOf(copy(1, 6_501_171), copy(2, 3_984_589))
        var submitted = emptyList<Long>()
        compose.setContent {
            GalliPickTheme {
                CompressionReview(copies, { copies.remove(it) }, {}, { submitted = copies.map { it.source.id } })
            }
        }
        compose.onNodeWithText("사본 2개 저장 · 추가 10.0 MB").assertIsEnabled()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("2.jpg 빼기"))
        compose.onNodeWithContentDescription("2.jpg 빼기").performClick()
        compose.onNodeWithText("2.jpg").assertDoesNotExist()
        compose.onNodeWithText("사본 2개 저장 · 추가 10.0 MB").assertDoesNotExist()
        compose.onNodeWithText("사본 1개 저장 · 추가 6.2 MB").performClick()
        compose.runOnIdle { assertEquals(listOf(1L), submitted) }
    }

    @Test fun closingPreviewsDoesNotReselectOrSave() {
        val files = listOf(copy(1, 6_501_171))
        var resets = 0
        compose.setContent {
            GalliPickTheme {
                CompressionReview(files, { error("unexpected removal") }, { resets++ }, { error("unexpected save") })
            }
        }
        for (label in listOf("원본", "압축본")) {
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("$label 보기"))
            compose.onNodeWithText("$label 보기").performClick()
            compose.onNodeWithText("$label 닫기").performClick()
            compose.onNodeWithText("사본 1개 저장 · 추가 6.2 MB").assertIsEnabled()
        }
        compose.runOnIdle { assertEquals(0, resets) }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("다시 선택"))
        compose.onNodeWithText("다시 선택").performClick()
        compose.runOnIdle { assertEquals(1, resets) }
    }
}
