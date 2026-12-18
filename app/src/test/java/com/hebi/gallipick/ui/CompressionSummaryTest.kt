package com.hebi.gallipick.ui

import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.data.CompressedCopy
import com.hebi.gallipick.data.canStageCompression
import com.hebi.gallipick.data.canStoreCompression
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class CompressionSummaryTest {
    private fun copy(id: Long, bytes: Long): CompressedCopy {
        val original = MediaItem("content://fixture/$id", id, "external_primary", "$id.jpg",
            MediaKind.PHOTO, "image/jpeg", "DCIM/", 25_165_824, 3840, 2160, 0, 1, 2, 3)
        return CompressedCopy(original, File("$id.jpg"), bytes, ByteArray(32))
    }

    @Test fun removingOneCopyRecomputesAdditionalBytesWithoutCountingOriginals() {
        val remaining = mutableListOf(copy(1, 6_501_171), copy(2, 3_984_589))
        assertEquals(10_485_760L, compressionBytes(remaining))
        assertEquals("사본 2개 저장 · 추가 10.0 MB", compressionSaveLabel(remaining))
        remaining.removeAt(1)
        assertEquals(6_501_171L, compressionBytes(remaining))
        assertEquals("사본 1개 저장 · 추가 6.2 MB", compressionSaveLabel(remaining))
        remaining.clear()
        assertEquals(0L, compressionBytes(remaining))
    }

    @Test fun bytesAreSummedBeforeRoundingAndNeverWrap() {
        assertEquals("사본 2개 저장 · 추가 1.0 MB",
            compressionSaveLabel(listOf(copy(1, 524_290), copy(2, 524_290))))
        assertEquals(Long.MAX_VALUE, compressionBytes(listOf(copy(1, Long.MAX_VALUE - 1), copy(2, 2))))
    }

    @Test fun stagingUsesTwiceTheSourceAndPublishingUsesOnlyTheAdditionalCopySize() {
        val reserve = 96L * 1024 * 1024
        assertFalse(canStageCompression(2_000, reserve + 3_999))
        assertTrue(canStageCompression(2_000, reserve + 4_000))
        assertFalse(canStageCompression(Long.MAX_VALUE, Long.MAX_VALUE))
        assertFalse(canStoreCompression(1_000, reserve + 999))
        assertTrue(canStoreCompression(1_000, reserve + 1_000))
        assertFalse(canStoreCompression(0, reserve))
    }

    @Test fun transientRefreshKeepsWorkButRevocationAndChangedLimitedSelectionStopIt() {
        val files = listOf(copy(1, 1_000).source)
        val loading = AppUiState(access = MediaAccess.PARTIAL, loading = true)
        val ready = loading.copy(loading = false, catalogReady = true)
        assertFalse(compressionAccessLost(MediaAccess.PARTIAL, files, loading))
        assertFalse(compressionAccessLost(MediaAccess.PARTIAL, files, ready.copy(items = files)))
        assertTrue(compressionAccessLost(MediaAccess.PARTIAL, files, ready))
        assertTrue(compressionAccessLost(MediaAccess.FULL, files, loading))
        assertTrue(compressionAccessLost(MediaAccess.PARTIAL, files, loading.copy(access = MediaAccess.NONE)))
        assertTrue(compressionAccessLost(MediaAccess.PARTIAL, files,
            ready.copy(items = listOf(files.single().copy(generationModified = 2)))))
    }
}
