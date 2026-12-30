package com.hebi.gallipick.domain

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class PickMemoriesTest {
    private val zone = ZoneId.of("Asia/Seoul")
    private fun time(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
    private val now = time("2026-12-01T00:45")
    private val since = time("2026-11-15T14:00")
    private val taken = time("2025-12-01T00:20")
    private val photo = MediaItem("a", 1, "primary", "a.jpg", MediaKind.PHOTO, "image/jpeg",
        "Pictures/", 10, 2, 2, 0, taken, taken, taken)
    private val note = PhotoReviewEntry("g", "a", photo.fingerprint, photo.volumeVersion,
        PhotoReviewDecision.KEEP, now - 1)
    private val items = listOf(photo, photo.copy(uri = "b", dateTakenMs = 0))

    @Test fun localDecisionDateAndActualShootingDateAreIndependent() {
        val result = pickMemories(items, listOf(note, note.copy(groupId = "h")), since, true, true, now, zone)
        assertEquals(listOf(photo), result.month)
        assertEquals(listOf(photo), result.anniversary)
        val old = note.copy(updatedAtMs = time("2026-11-30T23:59"))
        assertTrue(pickMemories(items, listOf(old), since, false, true, now, zone).month.isEmpty())
        assertTrue(pickMemories(items, listOf(note), now, false, true, now, zone).month.isEmpty())
        assertTrue(pickMemories(items, listOf(note), since, false, true, now, zone).anniversary.isEmpty())
    }

    @Test fun revokedHiddenMissingChangedAndDisabledDoNotResurface() {
        assertEquals(PickMemories(), pickMemories(items, listOf(note), since, true, false, now, zone))
        assertEquals(PickMemories(), pickMemories(items, listOf(note), 0, false, true, now, zone))
        assertEquals(PickMemories(), pickMemories(emptyList(), listOf(note), since, true, true, now, zone))
        assertEquals(PickMemories(), pickMemories(listOf(photo.copy(isTrashed = true)), listOf(note), since, true, true, now, zone))
        assertTrue(pickMemories(items, listOf(note.copy(volumeVersion = "retired")), since, false, true, now, zone).month.isEmpty())
        assertTrue(pickMemories(items, listOf(note.copy(decision = PhotoReviewDecision.DEFER)), since, false, true, now, zone).month.isEmpty())
        val leap = time("2024-02-29T10:00")
        val feb = photo.copy(dateTakenMs = time("2023-02-28T10:00"))
        assertTrue(pickMemories(listOf(feb), emptyList(), 0, true, true, leap, zone).anniversary.isEmpty())
    }
}
