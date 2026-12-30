package com.hebi.gallipick.ui

import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import org.junit.Assert.*
import org.junit.Test

class SwipeCleanupPolicyTest {
    @Test fun onlyDeliberateSingleAxisSwipesDecide() {
        assertEquals(SwipeChoice.CART, swipeChoice(-90f, 12f, 60f))
        assertEquals(SwipeChoice.KEEP, swipeChoice(80f, -10f, 60f))
        assertEquals(SwipeChoice.DEFER, swipeChoice(3f, -90f, 60f))
        assertNull(swipeChoice(5f, 110f, 60f))
        assertNull(swipeChoice(-59f, 0f, 60f))
        assertNull(swipeChoice(-100f, -97f, 60f))
    }

    @Test fun undoRequiresTheOriginalVersionAndPosition() {
        val file = MediaItem("content://fixture/1", 1, "external_primary", "photo.jpg", MediaKind.PHOTO,
            "image/jpeg", "DCIM/", 1024, 1024, 768, 0, 7, 8, 9, volumeVersion = "v1")
        val version = videoReviewKey(file)
        assertEquals(file, previousSwipeFile(listOf(file), 1, version))
        assertNull(previousSwipeFile(listOf(file.copy(generationModified = 2)), 1, version))
        assertNull(previousSwipeFile(listOf(file.copy(volumeVersion = "v2")), 1, version))
        assertNull(previousSwipeFile(listOf(file.copy(isProtected = true)), 1, version))
        assertNull(previousSwipeFile(emptyList(), 1, version))
        assertNull(previousSwipeFile(listOf(file), 0, version))
    }

    @Test fun repeatKeepsBothPendingHoldsUntilEachIsChangedAndUndoRestoresTheHold() {
        val files = (1L..3L).map { id ->
            MediaItem("content://fixture/$id", id, "external_primary", "$id.jpg", MediaKind.PHOTO,
                "image/jpeg", "DCIM/", 1024, 1024, 768, 0, 7, 8, 9, volumeVersion = "v1")
        }
        val session = SwipeReviewSession("reopen")
        session.record(files[0], SwipeChoice.DEFER)
        session.record(files[1], SwipeChoice.DEFER)
        session.record(files[2], SwipeChoice.KEEP)
        session.repeatDeferred()
        assertEquals(2, session.count)
        assertEquals(setOf(files[0].uri, files[1].uri), session.round?.keys)
        session.record(files[0], SwipeChoice.KEEP)
        assertEquals(1, session.count)
        session.undo(files[0])
        assertEquals(2, session.count)
        session.record(files[0], SwipeChoice.CART)
        session.record(files[1], SwipeChoice.DEFER)
        session.repeatDeferred()
        assertEquals(setOf(files[1].uri), session.round?.keys)
        assertEquals(1, session.count)
    }
}
