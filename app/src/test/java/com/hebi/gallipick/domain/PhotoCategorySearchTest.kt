package com.hebi.gallipick.domain

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoCategorySearchTest {
    private val photo = MediaItem(
        "p1", 1, "primary", "order.jpg", MediaKind.PHOTO, "image/jpeg", "Pictures/",
        512, 800, 600, 0, 1, 1, 1, volumeVersion = "v1",
    )
    private val protected = photo.copy(uri = "p2", id = 2, isProtected = true)
    private val reservation = photo.copy(uri = "p3", id = 3)
    private val category = SmartCategory.PAYMENT

    private suspend fun index(): PhotoOcrSearchIndex {
        val files = listOf(photo, protected, reservation)
        val text = listOf("카페 승인번호 123", "식당 결제", "카페 예약번호 123")
        val rows = files.mapIndexed { i, item ->
            PhotoOcrEntry(item.uri, item.fingerprint, item.volumeVersion, text[i], OcrResultStatus.SUCCESS)
        }
        return PhotoOcrSearchIndex.prepare(files, rows.map { it.metadata() }, MediaFilter()) { uris ->
            rows.filter { it.uri in uris }
        }
    }

    @Test fun categoryWorksWithAnEmptyFieldOrWhitespaceAndKeepsProtectedMatchesVisible() = runBlocking {
        val index = index()
        assertEquals(setOf(photo, protected), index.search("", category).items.toSet())
        assertEquals(setOf(photo, protected), index.search("  ", category).items.toSet())
        assertTrue(index.search("  ").items.isEmpty())
    }

    @Test fun extraTextNarrowsCategoryAndClearingCategoryRestoresLiteralSearch() = runBlocking {
        val index = index()
        assertEquals(listOf(photo), index.search("카페 123 ", category).items)
        assertTrue(index.search("예약번호", category).items.isEmpty())
        assertEquals(setOf(photo, reservation), index.search("카페 123 ").items.toSet())
    }
}
