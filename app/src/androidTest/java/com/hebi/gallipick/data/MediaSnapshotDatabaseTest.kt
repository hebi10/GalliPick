package com.hebi.gallipick.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaSnapshotDatabaseTest {
    private lateinit var database: MediaDatabase
    private val dao get() = database.mediaDao()

    @Before fun openDatabase() {
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext, MediaDatabase::class.java,
        ).build()
    }

    @After fun closeDatabase() { database.close() }

    @Test fun repeatedUnchangedSnapshotDoesNotDeleteOrReinsertRows() = runBlocking {
        val snapshot = listOf(media("a", "primary"), media("b", "primary"))
        val versions = mapOf("primary" to "one")
        dao.replaceAccessible(snapshot, versions)
        dao.putHash(CachedHash(snapshot[0].uri, snapshot[0].fingerprint, HASH, "one"))
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_reinsert BEFORE INSERT ON media_cache BEGIN SELECT RAISE(ABORT, 'unexpected rewrite'); END")
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_delete BEFORE DELETE ON media_cache BEGIN SELECT RAISE(ABORT, 'unexpected delete'); END")
        dao.replaceAccessible(snapshot, versions)
        assertEquals(snapshot.toSet(), dao.allMedia().toSet())
        assertEquals(1, dao.allHashes().size)
        assertEquals(versions, dao.allVolumeVersions().associate { it.volume to it.version })
    }

    @Test fun incrementalRefreshWritesOnlyChangedAndRemovesRevokedRows() = runBlocking {
        val keep = media("keep", "primary")
        val renamed = media("renamed", "primary")
        val revoked = media("revoked", "primary")
        val versions = mapOf("primary" to "one")
        dao.replaceAccessible(listOf(keep, renamed, revoked), versions)
        listOf(keep, renamed, revoked).forEach {
            dao.putHash(CachedHash(it.uri, it.fingerprint, HASH, "one"))
            dao.putPhotoHash(CachedPhotoHash(it.uri, it.fingerprint, "one", "0123456789abcdef"))
            dao.putOcrIndex(CachedOcrIndex(it.uri, it.fingerprint, "one", "검증된 문구", "SUCCESS"))
        }
        dao.protect(ProtectedMedia(keep.uri))
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER keep_insert BEFORE INSERT ON media_cache WHEN NEW.uri = 'keep' " +
                "BEGIN SELECT RAISE(ABORT, 'rewrote unchanged media'); END")
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER keep_delete BEFORE DELETE ON media_cache WHEN OLD.uri = 'keep' " +
                "BEGIN SELECT RAISE(ABORT, 'deleted unchanged media'); END")
        val next = renamed.copy(displayName = "renamed-new.jpg")
        dao.replaceAccessible(listOf(keep, next), versions)
        assertEquals(setOf(keep, next), dao.allMedia().toSet())
        assertEquals(setOf("keep", "renamed"), dao.allHashes().map { it.uri }.toSet())
        assertEquals(setOf("keep", "renamed"), dao.allPhotoHashes().map { it.uri }.toSet())
        assertEquals(setOf("keep", "renamed"), dao.allOcrIndex().map { it.uri }.toSet())
        assertEquals(listOf(ProtectedMedia("keep")), dao.allProtection())
    }

    @Test fun uriIdentityReuseWithSameFingerprintInvalidatesEveryCachedProof() = runBlocking {
        val original = media("reused", "primary")
        val versions = mapOf("primary" to "one")
        dao.replaceAccessible(listOf(original), versions)
        dao.putHash(CachedHash(original.uri, original.fingerprint, HASH, "one"))
        dao.putPhotoHash(CachedPhotoHash(original.uri, original.fingerprint, "one", "0123456789abcdef"))
        dao.putOcrIndex(CachedOcrIndex(original.uri, original.fingerprint, "one", "비밀 문자", "SUCCESS"))
        dao.replaceAccessible(listOf(original.copy(id = original.id + 10)), versions)
        assertTrue(dao.allHashes().isEmpty())
        assertTrue(dao.allPhotoHashes().isEmpty())
        assertTrue(dao.allOcrIndex().isEmpty())
    }

    @Test fun identicalSnapshotWithChangedVolumeEpochRevokesAllProofs() = runBlocking {
        val original = media("volume", "primary")
        dao.replaceAccessible(listOf(original), mapOf("primary" to "before"))
        dao.putHash(CachedHash(original.uri, original.fingerprint, HASH, "before"))
        dao.putPhotoHash(CachedPhotoHash(original.uri, original.fingerprint, "before", "0123456789abcdef"))
        dao.putOcrIndex(CachedOcrIndex(original.uri, original.fingerprint, "before", "민감", "SUCCESS"))
        dao.replaceAccessible(listOf(original), mapOf("primary" to "after"))
        assertEquals(listOf(original), dao.allMedia())
        assertTrue(dao.allHashes().isEmpty())
        assertTrue(dao.allPhotoHashes().isEmpty())
        assertTrue(dao.allOcrIndex().isEmpty())
    }

    @Test fun sharedCatalogCanReopenAfterUnchangedSnapshotWithoutRoomWriteEvents() = runBlocking {
        val snapshot = listOf(media("unchanged", "primary"))
        val versions = mapOf("primary" to "epoch")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val catalog = SharedMediaCatalog(
                dao.observeMedia(), dao.observeProtection(), dao.observeFolders(),
                dao.observeVolumeVersions(), dao.observeHashes(), scope,
            )
            dao.replaceAccessible(snapshot, versions)
            withTimeout(5_000) { catalog.awaitSnapshot(snapshot, versions) }
            catalog.markReady()
            catalog.markRefreshing()
            dao.replaceAccessible(snapshot, versions)
            withTimeout(5_000) { catalog.awaitSnapshot(snapshot, versions) }
            catalog.markReady()
            assertTrue(catalog.ready.value)
        } finally {
            scope.cancel()
        }
    }

    @Test fun largePermissionRevocationDeletesAllPreviouslyAccessibleMediaInBoundedChunks() = runBlocking {
        val snapshot = (0 until 1_100).map { media("row-$it", "primary") }
        val versions = mapOf("primary" to "one")
        dao.replaceAccessible(snapshot, versions)
        assertEquals(1_100, dao.allMedia().size)
        dao.replaceAccessible(emptyList(), versions)
        assertTrue(dao.allMedia().isEmpty())
    }

    @Test fun epochChangeInvalidatesOnlyThatVolumesHashesEvenWhenFingerprintIsUnchanged() = runBlocking {
        val rows = listOf(media("a", "primary"), media("b", "sd"))
        dao.replaceAccessible(rows, mapOf("primary" to "one", "sd" to "one"))
        rows.forEach { dao.putHash(CachedHash(it.uri, it.fingerprint, HASH, "one")) }
        dao.replaceAccessible(rows, mapOf("primary" to "two", "sd" to "one"))
        assertEquals(listOf("b"), dao.allHashes().map { it.uri })
        assertEquals(mapOf("primary" to "two", "sd" to "one"), dao.allVolumeVersions().associate { it.volume to it.version })
    }

    @Test fun photoHashIsSeparateAndInvalidatedOnlyForChangedEpoch() = runBlocking {
        val rows = listOf(media("a", "primary"), media("b", "sd"))
        dao.replaceAccessible(rows, mapOf("primary" to "one", "sd" to "one"))
        rows.forEach {
            dao.putHash(CachedHash(it.uri, it.fingerprint, HASH, "one"))
            dao.putPhotoHash(CachedPhotoHash(it.uri, it.fingerprint, "one", "1234567890abcdef"))
        }
        dao.setPhotoAnalysisSession(PhotoAnalysisSession(token = "photo-test", phase = "COMPLETE", total = 2, completed = 2))
        dao.replaceAccessible(rows, mapOf("primary" to "two", "sd" to "one"))
        assertEquals(listOf("b"), dao.allPhotoHashes().map { it.uri })
        assertEquals(listOf("b"), dao.allHashes().map { it.uri })
        assertEquals("photo-test", dao.photoAnalysisSession()?.token)
        assertEquals(2, dao.photoAnalysisSession()?.completed)
    }

    @Test fun indexedPhotoHashLookupUsesTheExactUriAndFingerprint() = runBlocking {
        val current = media("current", "primary")
        val unrelated = media("unrelated", "primary")
        dao.replaceAccessible(listOf(current, unrelated), mapOf("primary" to "epoch-1"))
        val accepted = CachedPhotoHash(current.uri, current.fingerprint, "epoch-1", "0123456789abcdef")
        val outdated = CachedPhotoHash(current.uri, "outdated-fingerprint", "epoch-1", "fedcba9876543210")
        val another = CachedPhotoHash(unrelated.uri, unrelated.fingerprint, "epoch-1", "aaaaaaaaaaaaaaaa")
        dao.putPhotoHash(accepted)
        dao.putPhotoHash(outdated)
        dao.putPhotoHash(another)

        assertEquals(accepted, dao.photoHash(current.uri, current.fingerprint))
        assertEquals(outdated, dao.photoHash(current.uri, "outdated-fingerprint"))
        assertEquals(another, dao.photoHash(unrelated.uri, unrelated.fingerprint))
        assertNull(dao.photoHash(current.uri, "missing-fingerprint"))
        assertNull(dao.photoHash("missing-uri", current.fingerprint))

        dao.replaceAccessible(listOf(current, unrelated), mapOf("primary" to "epoch-2"))
        assertNull(dao.photoHash(current.uri, current.fingerprint))
        assertNull(dao.photoHash(unrelated.uri, unrelated.fingerprint))
    }

    @Test fun targetedLookupPreservesNullHashFailuresAsUnusableEvidence() = runBlocking {
        val item = media("failed-hash", "primary")
        dao.replaceAccessible(listOf(item), mapOf("primary" to "epoch-1"))
        val failed = CachedPhotoHash(item.uri, item.fingerprint, "epoch-1", null)
        dao.putPhotoHash(failed)
        assertEquals(failed, dao.photoHash(item.uri, item.fingerprint))
        assertFalse(cachedSimilarProofMatches(similarPhoto(item, "0123456789abcdef"), failed))
        dao.replaceAccessible(emptyList(), mapOf("primary" to "epoch-1"))
        assertNull(dao.photoHash(item.uri, item.fingerprint))
    }

    private fun similarPhoto(item: CachedMedia, phash: String) =
        com.hebi.gallipick.domain.SimilarPhoto(
            item = item.item().copy(volumeVersion = "epoch-1"),
            phash = phash,
        )

    @Test fun ocrIndexInvalidatesChangedVolumeAndClearPreservesMediaAndProtection() = runBlocking {
        val rows = listOf(media("a", "primary"), media("b", "sd"))
        dao.replaceAccessible(rows, mapOf("primary" to "one", "sd" to "one"))
        rows.forEach { dao.putOcrIndex(CachedOcrIndex(
            it.uri, it.fingerprint, "one", "서울 카페", "SUCCESS")) }
        assertEquals(2, dao.observeOcrCount().first())
        assertEquals(dao.ocrMetadata().toSet(), dao.observeOcrMetadata().first().toSet())
        assertEquals(listOf("서울 카페"), dao.ocrBatch(listOf("b")).map { it.recognizedText })
        dao.setOcrSession(OcrScanSession(token = "ocr-test", phase = "COMPLETE", completed = 2, total = 2))
        dao.protect(ProtectedMedia(rows[0].uri))
        dao.replaceAccessible(rows, mapOf("primary" to "two", "sd" to "one"))
        assertEquals(listOf("b"), dao.allOcrIndex().map { it.uri })
        assertTrue(dao.ocrBatch(listOf("a")).isEmpty())
        assertEquals("ocr-test", dao.ocrSession()?.token)
        dao.clearOcrIndex()
        assertTrue(dao.allOcrIndex().isEmpty())
        assertEquals(2, dao.allMedia().size)
        assertEquals(listOf("a"), dao.allProtection().map { it.uri })
    }

    @Test fun ocrIndexPrunedWhenMediaAccessNoLongerIncludesPhoto() = runBlocking {
        val item = media("gone", "primary")
        dao.replaceAccessible(listOf(item), mapOf("primary" to "one"))
        dao.putOcrIndex(CachedOcrIndex(item.uri, item.fingerprint, "one", "기밀 메모", "SUCCESS"))
        dao.replaceAccessible(emptyList(), mapOf("primary" to "one"))
        assertTrue(dao.allOcrIndex().isEmpty())
    }

    @Test fun reviewChoicesPersistAcrossCatalogRefreshAndClearSeparatelyFromProtection() = runBlocking {
        val item = media("review", "primary")
        dao.replaceAccessible(listOf(item), mapOf("primary" to "one"))
        dao.protect(ProtectedMedia(item.uri))
        val saved = CachedReviewChoice(
            "similar:test", item.uri, item.fingerprint, "one", "DEFER", 1000L)
        dao.putReviewChoice(saved)
        dao.replaceAccessible(listOf(item), mapOf("primary" to "two"))
        assertEquals(listOf(saved), dao.allReviewChoices())
        assertEquals(1, dao.clearReviewChoices())
        assertTrue(dao.allReviewChoices().isEmpty())
        assertEquals(listOf(item), dao.allMedia())
        assertEquals(listOf(item.uri), dao.allProtection().map { it.uri })
    }

    @Test fun sharpnessAndExposureArePersistedAndInvalidatedWithPhotoFingerprint() = runBlocking {
        val item = media("sharpness", "primary")
        dao.replaceAccessible(listOf(item), mapOf("primary" to "one"))
        dao.putPhotoHash(CachedPhotoHash(item.uri, item.fingerprint, "one", "0123456789abcdef", 7.25, 0.82))
        assertEquals(7.25, dao.allPhotoHashes().single().sharpnessScore!!, 0.001)
        assertEquals(0.82, dao.allPhotoHashes().single().exposureScore!!, 0.001)
        dao.replaceAccessible(listOf(item), mapOf("primary" to "two"))
        assertTrue(dao.allPhotoHashes().isEmpty())
    }

    @Test fun photoHashCacheNeverAltersProtectionOrExactDuplicateCache() = runBlocking {
        val row = media("protected", "primary")
        dao.replaceAccessible(listOf(row), mapOf("primary" to "one"))
        dao.protect(ProtectedMedia(row.uri))
        dao.putHash(CachedHash(row.uri, row.fingerprint, HASH, "one"))
        dao.putPhotoHash(CachedPhotoHash(row.uri, row.fingerprint, "one", "abcdef0123456789"))
        dao.clearPhotoHashes()
        assertTrue(dao.allPhotoHashes().isEmpty())
        assertEquals(1, dao.allHashes().size)
        assertEquals(listOf(row.uri), dao.allProtection().map { it.uri })
    }

    @Test fun failedReplacementRollsBackRowsEpochsAndCheckpoints() = runBlocking {
        val original = media("a", "primary")
        dao.replaceAccessible(listOf(original), mapOf("primary" to "one"))
        val hash = CachedHash(original.uri, original.fingerprint, HASH, "one")
        dao.putHash(hash)
        database.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER reject_epoch BEFORE INSERT ON media_volume_version
            WHEN NEW.version = 'broken' BEGIN SELECT RAISE(ABORT, 'snapshot rejected'); END
        """.trimIndent())
        val failure = runCatching {
            dao.replaceAccessible(listOf(media("b", "primary")), mapOf("primary" to "broken"))
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(listOf(original), dao.allMedia())
        assertEquals(listOf(hash), dao.allHashes())
        assertEquals(listOf(MediaVolumeVersion("primary", "one")), dao.allVolumeVersions())
    }

    @Test fun historyIsIdempotentSortedAndNeverChangesMediaOrProtection() = runBlocking {
        val media = media("protected", "primary")
        dao.replaceAccessible(listOf(media), mapOf("primary" to "one"))
        dao.protect(ProtectedMedia(media.uri))
        dao.putHash(CachedHash(media.uri, media.fingerprint, HASH, "one"))
        val first = CachedCleanupHistory("same-id", 1_000L, "MOVE_TO_TRASH", 2, 1, 4096)
        val second = CachedCleanupHistory("restore-id", 2_000L, "RESTORE", 1, 1, 4096)
        assertTrue(dao.insertCleanupHistory(first) >= 0)
        assertEquals(-1L, dao.insertCleanupHistory(first))
        dao.insertCleanupHistory(second)

        assertEquals(listOf("restore-id", "same-id"), dao.allCleanupHistory().map { it.id })
        assertEquals(1, dao.deleteCleanupHistory("same-id"))
        assertEquals(listOf("restore-id"), dao.allCleanupHistory().map { it.id })
        assertEquals(0, dao.deleteCleanupHistory("missing-id"))
        assertEquals(1, dao.clearCleanupHistory())
        assertTrue(dao.allCleanupHistory().isEmpty())
        assertEquals(1, dao.allMedia().size)
        assertEquals(listOf(media.uri), dao.allProtection().map { it.uri })
        assertEquals(1, dao.allHashes().size)
    }

    @Test fun historySurvivesMediaCacheRefreshAndDoesNotRequirePhotoAccess() = runBlocking {
        dao.insertCleanupHistory(CachedCleanupHistory("old", 1_000L, "MOVE_TO_TRASH", 2, 2, 2048))
        dao.replaceAccessible(emptyList(), emptyMap())
        assertEquals(1, dao.allCleanupHistory().size)
        assertEquals("old", dao.allCleanupHistory().single().entry().id)
    }

    @Test fun migratedHashesWithoutAKnownEpochAreInvalidated() = runBlocking {
        val row = media("a", "primary")
        dao.insertMedia(listOf(row))
        dao.putHash(CachedHash(row.uri, row.fingerprint, HASH))
        dao.replaceAccessible(listOf(row), mapOf("primary" to "current"))
        assertTrue(dao.allHashes().isEmpty())
    }

    private fun media(uri: String, volume: String) = CachedMedia.from(MediaItem(
        uri, 1, volume, "$uri.jpg", MediaKind.PHOTO, "image/jpeg", "Pictures/", 12,
        2, 3, 0, 1_000, 1_000, 1_000,
    ))

    private companion object { const val HASH = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef" }
}
