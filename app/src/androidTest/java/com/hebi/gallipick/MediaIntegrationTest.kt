package com.hebi.gallipick

import android.Manifest
import android.content.ContentValues
import android.database.DatabaseUtils
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.data.CachedMedia
import com.hebi.gallipick.data.CachedPhotoHash
import com.hebi.gallipick.data.PhotoAnalysisSession
import com.hebi.gallipick.data.MediaRepository
import com.hebi.gallipick.data.ScanSession
import com.hebi.gallipick.domain.OcrPhase
import com.hebi.gallipick.domain.PhotoAnalysisPhase
import com.hebi.gallipick.domain.ScanPhase
import com.hebi.gallipick.domain.TrashIdentity
import com.hebi.gallipick.domain.TrashOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class MediaIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as GalliPickApplication
    private val appViewModelFactory = viewModelFactory {
        initializer { AppViewModel(app) }
    }
    private val repository: MediaRepository get() = app.repository
    private val created = mutableListOf<Uri>()
    private val stores = mutableListOf<ViewModelStore>()

    @Before fun createMedia() = runBlocking {
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.ACCESS_MEDIA_LOCATION)
        repository.clearAnalysisCache()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
        val bytes = ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            output.toByteArray()
        }
        bitmap.recycle()
        repeat(2) { index ->
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gallipick-test-${System.nanoTime()}-$index.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/GalliPickTests/")
                put(MediaStore.MediaColumns.WIDTH, 8)
                put(MediaStore.MediaColumns.HEIGHT, 8)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = app.contentResolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)!!
            created += uri
            app.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
            app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }
        withTimeout(10_000) {
            while (true) {
                repository.refresh()
                val ready = repository.media.first().filter { item -> created.any { it.toString() == item.uri } }
                if (ready.size == 2 && ready.all { it.sizeBytes == bytes.size.toLong() }) break
                delay(100)
            }
        }
        repository.refresh()
    }

    @After fun removeMedia() = runBlocking {
        repository.clearAnalysisCache()
        instrumentation.runOnMainSync { stores.forEach { it.clear() } }
        repository.setFolderProtected("Pictures/GalliPickTests/", false)
        created.forEach {
            repository.setProtected(it.toString(), false)
            app.contentResolver.delete(it, null, null)
        }
        repository.refresh()
    }

    @Test fun exactScanAndLastCopyValidation() = runBlocking {
        repository.startScan()
        val scan = withTimeout(45_000) { repository.scan.first { it.phase == ScanPhase.COMPLETE || it.phase == ScanPhase.FAILED } }
        assertEquals(scan.message, ScanPhase.COMPLETE, scan.phase)
        val group = withTimeout(15_000) {
            repository.duplicates.first { groups -> groups.any { group -> created.all { uri -> group.items.any { it.uri == uri.toString() } } } }
        }.first { group -> created.all { uri -> group.items.any { it.uri == uri.toString() } } }
        val selected = group.items.first { it.uri == created[0].toString() }
        val keeper = group.items.first { it.uri == created[1].toString() }
        assertTrue(repository.hasSurvivingCopy(group, setOf(selected.uri)))
        val vm = loadedViewModel()
        assertTrue(vm.ui.value.duplicates.any { it.hash == group.hash })
        instrumentation.runOnMainSync { vm.refresh(); vm.refresh() }
        withTimeout(15_000) { vm.ui.first { !it.loading && it.items.any { item -> item.uri == selected.uri } } }
        assertTrue(vm.ui.value.duplicates.any { it.hash == group.hash })
        repository.clearAnalysisCache()
        assertFalse(repository.hasSurvivingCopy(group, setOf(selected.uri)))
        // The shared duplicate flow publishes Room changes asynchronously. Observe
        // the cleared proof before rescanning so the old group cannot satisfy first().
        withTimeout(15_000) { repository.duplicates.first { groups -> groups.none { it.hash == group.hash } } }
        repository.startScan()
        withTimeout(45_000) { repository.duplicates.first { groups -> groups.any { it.hash == group.hash } } }
        assertTrue(repository.hasSurvivingCopy(group, setOf(selected.uri)))
        assertEquals(keeper.uri, repository.confirmedSurvivingCopy(group, setOf(selected.uri), keeper.uri)?.uri)
        val keeperUri = Uri.parse(keeper.uri)
        assertEquals(1, app.contentResolver.delete(keeperUri, null, null))
        created.remove(keeperUri)
        // Another survivor cannot stand in for the exact file the user reviewed.
        assertTrue(repository.hasSurvivingCopy(group, emptySet()))
        assertTrue(repository.confirmedSurvivingCopy(group, emptySet(), keeper.uri) == null)
        assertFalse(repository.hasSurvivingCopy(group, group.items.filterNot { it.uri == keeper.uri }.map { it.uri }.toSet()))
    }

    @Test fun photoAnalysisCompletesWhenACatalogRowDisappearsDuringTheBatch() = runBlocking {
        val previousToken = repository.dao.photoAnalysisSession()?.token
        withCatalogRowRemovedAfterFirstCheckpoint("photo_perceptual_hash") {
            repository.startPhotoAnalysis()
            val session = withTimeoutOrNull(45_000) {
                repository.dao.observePhotoAnalysis().filterNotNull().first {
                    it.token != previousToken &&
                        (it.phase == PhotoAnalysisPhase.COMPLETE.name || it.phase == PhotoAnalysisPhase.FAILED.name)
                }
            } ?: repository.dao.photoAnalysisSession()
            assertEquals(session?.message, PhotoAnalysisPhase.COMPLETE.name, session?.phase)
            val indexed = repository.dao.allPhotoHashes().map { it.uri }.toSet()
            assertTrue(indexed.containsAll(created.map(Uri::toString)))
        }
    }

    @Test fun ocrCompletesWhenACatalogRowDisappearsDuringTheBatch() = runBlocking {
        val previousToken = repository.dao.ocrSession()?.token
        withCatalogRowRemovedAfterFirstCheckpoint("photo_ocr_index") {
            repository.startOcrIndex()
            val session = withTimeoutOrNull(45_000) {
                repository.dao.observeOcrSession().filterNotNull().first {
                    it.token != previousToken &&
                        (it.phase == OcrPhase.COMPLETE.name || it.phase == OcrPhase.FAILED.name)
                }
            } ?: repository.dao.ocrSession()
            assertEquals(session?.message, OcrPhase.COMPLETE.name, session?.phase)
            val indexed = repository.dao.allOcrIndex().map { it.uri }.toSet()
            assertTrue(indexed.containsAll(created.map(Uri::toString)))
        }
    }

    private suspend fun withCatalogRowRemovedAfterFirstCheckpoint(table: String, runScan: suspend () -> Unit) {
        val fixtureUris = created.map(Uri::toString).toSet()
        val (first, next) = repository.dao.allMedia().filter { it.uri in fixtureUris }
            .sortedWith(compareBy<CachedMedia> { it.dateAddedMs }.thenBy { it.uri })
        val db = repository.database.openHelper.writableDatabase
        // Remove the next fixture from the catalog after the worker takes its snapshot.
        // A later refresh can rediscover that MediaStore URI and schedule its new work.
        db.execSQL("""
            CREATE TRIGGER change_catalog_during_scan AFTER INSERT ON $table
            WHEN NEW.uri = ${DatabaseUtils.sqlEscapeString(first.uri)}
            BEGIN
                DELETE FROM media_cache WHERE uri = ${DatabaseUtils.sqlEscapeString(next.uri)};
            END
        """.trimIndent())
        try {
            runScan()
        } finally {
            db.execSQL("DROP TRIGGER change_catalog_during_scan")
        }
    }

    @Test fun oldCacheNoticesAreHiddenWithoutChangingAnalysisStatusOrResults() = runBlocking {
        val dao = repository.dao
        dao.setSession(ScanSession(message = "분석 캐시를 비웠습니다."))
        dao.setPhotoAnalysisSession(PhotoAnalysisSession(message = "사진 분석 캐시를 비웠습니다."))
        assertEquals("", repository.scan.first().message)
        assertEquals("", repository.photoAnalysis.first().message)

        dao.setSession(ScanSession(phase = ScanPhase.FAILED.name, message = "분석 실패"))
        dao.setPhotoAnalysisSession(PhotoAnalysisSession(phase = PhotoAnalysisPhase.PAUSED.name, message = "일시정지"))
        assertEquals("분석 실패", repository.scan.first().message)
        assertEquals("일시정지", repository.photoAnalysis.first().message)
        dao.setSession(ScanSession(phase = ScanPhase.COMPLETE.name, completed = 2, total = 2, message = "분석 완료"))
        dao.setPhotoAnalysisSession(PhotoAnalysisSession(message = "분석 준비"))
        assertEquals(2, repository.scan.first().completed)
        assertEquals("분석 완료", repository.scan.first().message)
        assertEquals("분석 준비", repository.photoAnalysis.first().message)
    }

    @Test fun failedCacheClearDoesNotReportSuccess() = runBlocking {
        val vm = loadedViewModel()
        val db = repository.database.openHelper.writableDatabase
        val completed = CompletableDeferred<Unit>()
        db.execSQL("""
            CREATE TRIGGER fail_cache_reset BEFORE INSERT ON scan_session
            BEGIN
                SELECT RAISE(ABORT, 'cache reset failed');
            END
        """.trimIndent())
        try {
            instrumentation.runOnMainSync { vm.clearAnalysisCache { completed.complete(Unit) } }
            withTimeout(15_000) { vm.ui.first { it.message?.contains("완료하지 못했습니다") == true } }
            assertFalse(completed.isCompleted)
        } finally {
            db.execSQL("DROP TRIGGER fail_cache_reset")
        }
    }

    @Test fun protectionSurvivesRefreshAndCacheClear() = runBlocking {
        val vm = loadedViewModel()
        val item = repository.media.first().first { it.uri == created[0].toString() }
        repository.setProtected(item.uri, true)
        repository.setFolderProtected(item.relativePath, true)
        val completed = CompletableDeferred<Unit>()
        var notifications = 0
        instrumentation.runOnMainSync {
            vm.clearAnalysisCache {
                notifications++
                completed.complete(Unit)
            }
        }
        withTimeout(15_000) { completed.await() }
        assertEquals("", repository.dao.session()?.message)
        assertEquals("", repository.dao.photoAnalysisSession()?.message)
        assertTrue(repository.dao.allProtection().any { it.uri == item.uri })
        assertTrue(repository.dao.allFolders().any { it.path == item.relativePath })
        repository.setFolderProtected(item.relativePath, false)
        repository.refresh()
        instrumentation.runOnMainSync { assertEquals(1, notifications) }
        val protected = withTimeout(15_000) { repository.media.first { items -> items.any { it.uri == item.uri && it.isProtected } } }
        assertTrue(protected.first { it.uri == item.uri }.isProtected)
        assertTrue(repository.revalidate(listOf(item)).isEmpty())
        repository.setProtected(item.uri, false)
        repository.setFolderProtected(item.relativePath, true)
        assertTrue(repository.revalidate(listOf(item)).isEmpty())
        repository.setFolderProtected(item.relativePath, false)
        assertEquals(1, repository.revalidate(listOf(item)).size)
    }

    @Test fun permissionRevalidationHidesPersistedCatalogEvenForSameAccessMode() = runBlocking {
        lateinit var vm: AppViewModel
        instrumentation.runOnMainSync {
            val store = ViewModelStore().also { stores += it }
            vm = ViewModelProvider(store, appViewModelFactory)[AppViewModel::class.java]
            assertTrue(vm.ui.value.items.isEmpty())
            vm.setAccess(MediaAccess.PARTIAL)
            vm.refresh()
        }
        withTimeout(15_000) { vm.ui.first { it.items.any { item -> item.uri == created[0].toString() } } }
        instrumentation.runOnMainSync { vm.setAccess(MediaAccess.PARTIAL) }
        assertTrue(vm.ui.value.items.isEmpty())
        assertTrue(vm.ui.value.filtered.isEmpty())
        assertTrue(vm.ui.value.duplicates.isEmpty())
        assertTrue(vm.ui.value.trashed.isEmpty())
    }

    @Test fun resumeRetainsUnchangedSelectionButDropsAnEditedVersion() = runBlocking {
        val vm = loadedViewModel()
        val uri = created[0].toString()
        instrumentation.runOnMainSync { vm.toggleSelection(uri) }
        assertEquals(setOf(uri), vm.ui.value.selected)
        instrumentation.runOnMainSync {
            vm.setAccess(MediaAccess.PARTIAL)
            assertTrue(vm.ui.value.items.isEmpty())
            assertTrue(vm.ui.value.selected.isEmpty())
            vm.refresh()
        }
        withTimeout(15_000) { vm.ui.first { !it.loading && it.items.any { item -> item.uri == uri } } }
        assertEquals(setOf(uri), vm.ui.value.selected)
        val before = vm.ui.value.items.first { it.uri == uri }.fingerprint
        app.contentResolver.update(created[0], ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gallipick-edited-${System.nanoTime()}.png")
        }, null, null)
        instrumentation.runOnMainSync { vm.refresh() }
        val refreshed = withTimeout(15_000) { vm.ui.first { !it.loading && it.items.any { item -> item.uri == uri && item.fingerprint != before } } }
        assertTrue(refreshed.selected.isEmpty())
    }

    @Test fun resumeRevalidatesTheReviewedGroupBeforeRestoringPhotoChoices() = runBlocking {
        val vm = loadedViewModel()
        val uri = created[0].toString()
        val photos = vm.ui.value.items.filter { photo -> created.any { it.toString() == photo.uri } }
        assertEquals(2, photos.size)
        photos.forEach { photo ->
            repository.dao.putPhotoHash(CachedPhotoHash(
                photo.uri, photo.fingerprint, photo.volumeVersion, "0123456789abcdef",
            ))
        }
        repository.dao.setPhotoAnalysisSession(PhotoAnalysisSession(
            phase = PhotoAnalysisPhase.COMPLETE.name, completed = 2, total = 2,
        ))
        val group = withTimeout(15_000) {
            vm.ui.first { it.photoAnalysis.phase == PhotoAnalysisPhase.COMPLETE && it.similarGroups.isNotEmpty() }
        }.similarGroups.single()
        instrumentation.runOnMainSync {
            vm.prepareSimilarReview()
            vm.toggleSimilarCandidate(group.id, uri)
            assertEquals(setOf(uri), vm.ui.value.selected)
            vm.setAccess(MediaAccess.PARTIAL)
            assertTrue(vm.ui.value.selected.isEmpty())
            assertTrue(vm.selectedSimilarCandidates().isEmpty())
            assertTrue(vm.selectedItemsForReview(photos).isEmpty())
            vm.refresh()
        }
        withTimeout(15_000) { vm.ui.first { !it.loading && it.similarGroups.isNotEmpty() } }
        instrumentation.runOnMainSync {
            val candidates = vm.selectedSimilarCandidates()
            assertEquals(setOf(uri), vm.ui.value.selected)
            assertEquals(listOf(uri), candidates.map { it.uri })
            assertEquals(listOf(group.id), vm.selectionSafetySimilarGroups(candidates).map { it.id })
        }
        repository.setFolderProtected("Pictures/GalliPickTests/", true)
        withTimeout(15_000) {
            vm.ui.first { it.selected.isEmpty() && it.message?.contains("해제") == true }
        }
        instrumentation.runOnMainSync { assertTrue(vm.selectedSimilarCandidates().isEmpty()) }
    }

    @Test fun changingFiltersClearsPreviouslySelectedFiles() = runBlocking {
        val vm = loadedViewModel()
        val uri = created[0].toString()
        instrumentation.runOnMainSync {
            vm.setFilter(com.hebi.gallipick.domain.MediaFilter())
            vm.toggleSelection(uri)
            vm.setFilter(com.hebi.gallipick.domain.MediaFilter(query = "no-match"))
        }
        assertTrue(vm.ui.value.selected.isEmpty())
        assertTrue(vm.selectedItemsForReview(vm.ui.value.items).isEmpty())
    }

    @Test fun groupSelectionAndKeeperChangePreserveOnlyOtherDuplicateSelections() = runBlocking {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val bytes = ByteArrayOutputStream().use { output -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, output); output.toByteArray() }
        bitmap.recycle()
        repeat(2) { index ->
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "gallipick-second-${System.nanoTime()}-$index.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/GalliPickTests/")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = app.contentResolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)!!
            created += uri
            app.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
            app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }
        repository.refresh()
        repository.startScan()
        val groups = withTimeout(45_000) { repository.duplicates.first { result ->
            result.any { group -> group.items.any { it.uri == created[0].toString() } } &&
                result.any { group -> group.items.any { it.uri == created[2].toString() } }
        } }
        val first = groups.first { group -> group.items.any { it.uri == created[0].toString() } }
        val other = groups.first { group -> group.items.any { it.uri == created[2].toString() } }
        val vm = loadedViewModel()
        withTimeout(15_000) { vm.ui.first { state -> state.duplicates.any { it.hash == first.hash } && state.duplicates.any { it.hash == other.hash } } }
        instrumentation.runOnMainSync {
            vm.chooseDuplicateKeeper(first, created[0].toString())
            vm.chooseDuplicateKeeper(other, created[2].toString())
            vm.toggleDuplicateCandidateSelection(created[3].toString())
            vm.selectDuplicateGroupCandidates(first)
        }
        assertTrue(created[1].toString() in vm.ui.value.selected)
        assertTrue(created[3].toString() in vm.ui.value.selected)
        instrumentation.runOnMainSync { vm.chooseDuplicateKeeper(first, created[1].toString()) }
        assertEquals(setOf(created[3].toString()), vm.ui.value.selected)
        instrumentation.runOnMainSync { vm.toggleSelection(created[1].toString()); vm.prepareDuplicateReview() }
        assertEquals(setOf(created[3].toString()), vm.ui.value.selected)
    }

    @Test fun trashOutcomeReadsActualProviderStateAfterGenerationChanges() = runBlocking {
        val items = repository.media.first().filter { item -> created.any { it.toString() == item.uri } }
        val identities = items.map(TrashIdentity::from)
        try {
            assertEquals(1, app.contentResolver.update(created[0], ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }, null, null))
            assertEquals(TrashOutcome(1, 1, 0, items.single { it.uri == created[0].toString() }.sizeBytes), repository.inspectTrashOutcome(identities, false))
            assertEquals(1, app.contentResolver.update(created[0], ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 0) }, null, null))
            assertEquals(TrashOutcome(2, 0, 0, items.sumOf { it.sizeBytes }), repository.inspectTrashOutcome(identities, true))
        } finally {
            app.contentResolver.update(created[0], ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 0) }, null, null)
        }
    }

    private suspend fun loadedViewModel(): AppViewModel {
        lateinit var vm: AppViewModel
        instrumentation.runOnMainSync {
            val store = ViewModelStore().also { stores += it }
            vm = ViewModelProvider(store, appViewModelFactory)[AppViewModel::class.java]
            vm.setAccess(MediaAccess.PARTIAL)
            vm.refresh()
        }
        withTimeout(15_000) { vm.ui.first { !it.loading && it.items.any { item -> item.uri == created[0].toString() } } }
        return vm
    }
}
