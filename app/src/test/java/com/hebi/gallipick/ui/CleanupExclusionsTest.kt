package com.hebi.gallipick.ui

import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import org.junit.Assert.*
import org.junit.Test

class CleanupExclusionsTest {
    private val item = MediaItem("uri", 1, "external_primary", "First.Trip.JPEG", MediaKind.PHOTO,
        "image/jpeg", "Pictures/Trip/Day1/", 123L, 1, 1, 0L, 0L, 10L, 1L)

    @Test fun folderIncludesDescendantsButNotSiblingPrefixes() {
        val rules = CleanupExclusions(setOf(ExclusionRule.folder("Pictures/Trip")))
        assertTrue(rules.excludes(item))
        assertTrue(rules.excludes(item.copy(relativePath = "Pictures/Trip", volume = "sd")))
        assertFalse(rules.excludes(item.copy(relativePath = "Pictures/Trip2/")))
        assertFalse(rules.excludes(item.copy(relativePath = "")))
    }

    @Test fun extensionUsesWholeSuffixAndNameMatchesLiteralText() {
        val extension = ExclusionRule.extension(" .jpeg ")
        val name = ExclusionRule.name("st.Tr")
        val rules = CleanupExclusions(setOf(extension, name))
        assertTrue(rules.excludes(item.copy(displayName = "movie.JPEG")))
        assertTrue(rules.excludes(item.copy(displayName = "FIRST.trip.mp4")))
        assertFalse(rules.excludes(item.copy(displayName = "FirstXTrip.jpeg.tmp")))
        assertFalse(rules.excludes(item.copy(displayName = "jpeg")))
        assertFalse(rules.copy(rules = rules.rules - extension).excludes(item.copy(displayName = "movie.JPEG")))
    }

    @Test fun datesIncludeBothBoundariesAndFallbackToAddedTime() {
        val rules = CleanupExclusions(setOf(ExclusionRule.period(10L, 20L)))
        assertTrue(rules.excludes(item))
        assertTrue(rules.excludes(item.copy(dateTakenMs = 20L)))
        assertFalse(rules.excludes(item.copy(dateTakenMs = 21L)))
        assertFalse(rules.excludes(item.copy(dateAddedMs = 0L)))
        assertTrue(runCatching { ExclusionRule.period(20L, 10L) }.isFailure)
    }

    @Test fun persistedRulesRoundTripAndCorruptionBlocksCleanup() {
        val rules = CleanupExclusions(setOf(
            ExclusionRule.name("A:B"), ExclusionRule.folder("DCIM"), ExclusionRule.extension("dng"),
            ExclusionRule.period(12, 34),
        ))
        assertEquals(rules, CleanupExclusions.decode(rules.encoded()))
        assertFalse(CleanupExclusions().excludes(item))
        assertTrue(CleanupExclusions.decode(setOf("unknown:rule")).excludes(item))
        assertTrue(runCatching { ExclusionRule.name("  ") }.isFailure)
        assertTrue(runCatching { ExclusionRule.extension(".") }.isFailure)
        assertTrue(runCatching { ExclusionRule.folder("/") }.isFailure)
    }
}
