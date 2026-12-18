package com.hebi.gallipick.data

import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditedPhotosTest {
    private val before = MediaItem(
        "content://images/1", 1, "primary", "IMG_1234.JPG", MediaKind.PHOTO, "image/jpeg",
        "DCIM/Camera/", 9_000, 4000, 3000, 0, 100, 100, 100, volumeVersion = "epoch",
    )
    private val after = before.copy(
        uri = "content://images/2", id = 2, displayName = "img_1234-edited.jpg",
        relativePath = "Pictures/", width = 1600, height = 1200, sizeBytes = 2_000, dateModifiedMs = 200,
    )

    private fun hash(item: MediaItem, value: String? = "1234567812345678") =
        CachedPhotoHash(item.uri, item.fingerprint, item.volumeVersion, value)

    @Test fun editMarkerAndSimilarHashAreRequiredAndTheOriginalIsAlwaysFirst() {
        for (name in listOf("IMG_1234_편집본.png", "IMG_1234 (보정).jpeg", "edited_IMG_1234.jpg",
            "IMG_1234-EDITED_2.jpg", "IMG_E1234.JPG")) {
            val edit = after.copy(displayName = name)
            val files = listOf(edit, before, edit)
            assertEquals(listOf(before to edit),
                editedPhotos(files, listOf(hash(before), hash(edit, "123456781234567b"))))
        }
        for (name in listOf("IMG_1234.jpg", "IMG_1234 (1).jpg", "IMG_12345_edited.jpg", "IMG_1234-editor.jpg")) {
            assertTrue(editedPhotos(listOf(before, after.copy(displayName = name)),
                listOf(hash(before), hash(after))).isEmpty())
        }
    }

    @Test fun staleMissingMalformedOrDissimilarHashesCannotProducePairs() {
        val edit = hash(after)
        for (invalid in listOf(
            edit.copy(uri = "other"), edit.copy(fingerprint = "stale"), edit.copy(volumeVersion = "prior"),
            edit.copy(phash = null), edit.copy(phash = "not-a-hash"), edit.copy(phash = "0123456789abcde!"),
            edit.copy(phash = "ffffffffffffffff"),
        )) assertTrue(editedPhotos(listOf(before, after), listOf(hash(before), invalid)).isEmpty())
        assertTrue(editedPhotos(listOf(before, after), listOf(hash(before))).isEmpty())
        for (invalid in listOf(
            after.copy(volumeVersion = ""), after.copy(kind = MediaKind.VIDEO), after.copy(isTrashed = true),
            after.copy(height = 0), after.copy(width = 600), after.copy(sizeBytes = 0),
        )) assertTrue(editedPhotos(listOf(before, invalid), listOf(hash(before), hash(invalid))).isEmpty())
    }

    @Test fun ambiguousOriginalsAreNotGuessedAndOnlyTheClosestClearMatchIsShown() {
        val other = before.copy(uri = "another", id = 3)
        val files = listOf(before, after, other)
        assertTrue(editedPhotos(files, files.map { hash(it) }).isEmpty())
        assertEquals(listOf(before to after), editedPhotos(files,
            listOf(hash(before), hash(after), hash(other, "123456781234567b"))))
    }

    @Test fun repetitiveNamesAreBoundedAndUniquePairsAreCapped() {
        val repetitive = List(10_000) { index ->
            (if (index % 2 == 0) before else after).copy(uri = "photo/$index")
        }
        assertTrue(editedPhotos(repetitive, repetitive.map { hash(it) }).isEmpty())
        val pairs = (1..350).flatMap { index -> listOf(
            before.copy(uri = "photo/$index", displayName = "original_$index.jpg"),
            after.copy(uri = "edit/$index", displayName = "original_${index}_편집.jpg"),
        ) }
        val hashes = pairs.map { hash(it) }
        val result = editedPhotos(pairs, hashes)
        assertEquals(300, result.distinct().size)
        assertEquals(result, editedPhotos(pairs.reversed(), hashes.reversed()))
    }
}
