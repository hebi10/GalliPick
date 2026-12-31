package com.hebi.gallipick

import android.app.Application
import android.os.Environment
import android.os.StatFs
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.hebi.gallipick.domain.*
import com.hebi.gallipick.data.CachedPhotoHash
import com.hebi.gallipick.data.MediaCachePolicy
import com.hebi.gallipick.data.VerifiedCatalog
import com.hebi.gallipick.data.retainedReviewedPhotos
import com.hebi.gallipick.ui.RewardedAnalysisSession
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class MediaAccess { NONE, PARTIAL, FULL }

data class AppUiState(
    val loading: Boolean = false,
    val access: MediaAccess = MediaAccess.NONE,
    val items: List<MediaItem> = emptyList(),
    val trashed: List<MediaItem> = emptyList(),
    val protectedFolders: Set<String> = emptySet(),
    val filtered: List<MediaItem> = emptyList(),
    val filter: MediaFilter = MediaFilter(),
    val presets: List<FilterPreset> = emptyList(),
    val duplicates: List<DuplicateGroup> = emptyList(),
    val duplicateKeepers: Map<String, String> = emptyMap(),
    val scan: ScanState = ScanState(),
    val photoAnalysis: PhotoAnalysisState = PhotoAnalysisState(),
    val similarGroups: List<SimilarPhotoGroup> = emptyList(),
    val burstGroups: List<SimilarPhotoGroup> = emptyList(),
    val softFocusCandidates: List<SoftFocusCandidate> = emptyList(),
    val sharpnessPending: Int = 0,
    val ocrScan: OcrScanState = OcrScanState(),
    val ocrEntryCount: Int = 0,
    val cleanupHistory: List<CleanupHistoryEntry> = emptyList(),
    val reviewEntries: List<PhotoReviewEntry> = emptyList(),
    val selected: Set<String> = emptySet(),
    val catalogError: String? = null,
    val message: String? = null,
    val totalStorageBytes: Long = 0,
    val freeStorageBytes: Long = 0,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val fileGridColumns: Int? = null,
    val fileListView: Boolean = false,
    val fileFolderView: Boolean = false,
    val homePreviewHidden: Boolean = false,
    val monthSince: Long = 0L,
    val anniversaryEnabled: Boolean = false,
    val hasReviewedMedia: Boolean = false,
    val secretCloudVisible: Boolean = false,
    val catalogReady: Boolean = false,
    val filterPending: Boolean = false,
)

private data class PhotoReviewSnapshot(
    val similar: List<SimilarPhotoGroup>,
    val burst: List<SimilarPhotoGroup>,
    val softFocus: List<SoftFocusCandidate>,
    val pending: Int,
)

class AppViewModel(
    application: Application,
    savedStateHandle: SavedStateHandle = SavedStateHandle(),
) : AndroidViewModel(application) {
    val repository = (application as GalliPickApplication).repository
    internal val rewardedAnalysis by lazy { RewardedAnalysisSession() }
    internal val trashReview by lazy { TrashReviewCoordinator(this, savedStateHandle, viewModelScope) }
    private val settings = AppSettings(application)
    internal val memoryExperiment =
        (application.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    private val measurements = MutableStateFlow<List<StorageDay>>(emptyList())
    internal val storageDays = measurements.asStateFlow()
    private val _ui = MutableStateFlow(AppUiState(
        filter = settings.loadFilter(), presets = settings.loadPresets(), themeMode = settings.loadThemeMode(),
        fileFolderView = settings.loadFileFolderView(),
        fileGridColumns = settings.loadFileGridColumns(), fileListView = settings.loadFileListView(),
        secretCloudVisible = settings.loadSecretCloudVisible(),
        monthSince = if (memoryExperiment) settings.monthSince() else 0L,
        anniversaryEnabled = memoryExperiment && settings.anniversaryEnabled(),
        homePreviewHidden = settings.homePreviewHidden(), hasReviewedMedia = settings.hasReviewedMedia(),
    ))
    val ui: StateFlow<AppUiState> = _ui.asStateFlow()
    internal val picking = com.hebi.gallipick.ui.PickingSession()
    internal val galleryCart = com.hebi.gallipick.ui.GalleryCart()
    private var filterJob: Job? = null
    private var refreshJob: Job? = null
    private var refreshGeneration = 0L
    private val selectedDuplicateGroups = mutableMapOf<String, DuplicateGroup>()
    private val selectedSimilarGroups = mutableMapOf<String, SimilarPhotoGroup>()
    private var knownPhotoHashes: List<CachedPhotoHash> = emptyList()
    private var similarGroupsJob: Job? = null
    private val selectedVersions = linkedMapOf<String, MediaItem>()
    private var catalogItemsByUri = emptyMap<String, MediaItem>()
    private var catalogVerified = false
    private val reviewWriteMutex = Mutex()

    init {
        viewModelScope.launch {
            // Free space is useful before the first media permission decision.
            val stat = measureInternalStorage()
            _ui.update { if (it.totalStorageBytes == 0L) it.withStorage(stat) else it }
        }
        viewModelScope.launch {
            // Individual streams can emit an empty list while a shared refresh is underway.
            // Publish only coherent snapshots so a transient empty never prunes a selection.
            combine(repository.catalogReady, repository.media, repository.trashed, repository.duplicates) {
                    ready, _, _, _ -> ready
            }.collectLatest { ready ->
                if (!ready || !repository.catalogReady.value) {
                    if (_ui.value.catalogReady) hideCatalog()
                    return@collectLatest
                }
                if (!catalogVerified || _ui.value.loading) return@collectLatest
                val generation = refreshGeneration
                try {
                    val snapshot = repository.verifiedCatalog()
                    if (generation == refreshGeneration && repository.catalogReady.value) publishCatalog(snapshot)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (generation == refreshGeneration) reportCatalogError()
                }
            }
        }
        viewModelScope.launch {
            repository.catalogError.collect { error -> _ui.update { it.copy(catalogError = error) } }
        }
        viewModelScope.launch { repository.protectedFolders.collect { paths ->
            _ui.update { it.copy(protectedFolders = paths) }
            rebuildSimilarGroups()
        } }
        viewModelScope.launch { repository.scan.collect { scan -> _ui.update { it.copy(scan = scan) } } }
        viewModelScope.launch { repository.reviewEntries.collect { entries ->
            _ui.update { it.copy(reviewEntries = entries) }
        } }
        viewModelScope.launch { repository.cleanupHistory.collect { history ->
            _ui.update { it.copy(cleanupHistory = history) }
        } }
        viewModelScope.launch { repository.ocrScan.collect { session ->
            _ui.update { it.copy(ocrScan = session) }
        } }
        viewModelScope.launch { repository.ocrEntryCount.collect { count ->
            _ui.update { it.copy(ocrEntryCount = count) }
        } }
        viewModelScope.launch {
            repository.photoAnalysis
                .onEach { analysis -> _ui.update { it.copy(photoAnalysis = analysis) } }
                .collectCompletedHashes(repository.photoHashes) { hashes ->
                    knownPhotoHashes = hashes
                    rebuildSimilarGroups()
                }
        }
    }

    private fun hideCatalog() {
        filterJob?.cancel()
        similarGroupsJob?.cancel()
        catalogItemsByUri = emptyMap()
        // Keep the original reviews private until the refreshed groups can be checked.
        _ui.update { it.copy(items = emptyList(), trashed = emptyList(), filtered = emptyList(),
            duplicates = emptyList(), similarGroups = emptyList(), burstGroups = emptyList(),
            softFocusCandidates = emptyList(), sharpnessPending = 0, selected = emptySet(),
            catalogReady = false, filterPending = false) }
    }

    private suspend fun measureInternalStorage(): StatFs? = withContext(Dispatchers.IO) {
        val stat = try {
            StatFs(Environment.getDataDirectory().path).takeIf {
                it.totalBytes > 0 && it.availableBytes in 0..it.totalBytes
            }
        } catch (_: IllegalArgumentException) { null }
        catch (_: SecurityException) { null }
        ensureActive()
        runCatching { StorageWidgetProvider.refresh(getApplication<Application>(), stat) }
        stat
    }

    private fun AppUiState.withStorage(stat: StatFs?) = copy(
        totalStorageBytes = stat?.totalBytes ?: -1L, freeStorageBytes = stat?.availableBytes ?: -1L,
    )

    private fun publishCatalog(catalog: VerifiedCatalog) {
        galleryCart.reconcile(catalog.items)
        val current = _ui.value
        val itemsChanged = !current.catalogReady || current.items != catalog.items
        val reviewingPhotos = selectedSimilarGroups.isNotEmpty()
        val previousSelectionSize = selectedVersions.size
        if (itemsChanged) catalogItemsByUri = catalog.items.associateBy { it.uri }
        if (itemsChanged && !reviewingPhotos) {
            val retained = SelectionPolicy.retain(selectedVersions.values, catalog.items)
            selectedVersions.clear()
            retained.forEach { selectedVersions[it.uri] = it }
        }
        val dropped = previousSelectionSize - selectedVersions.size
        _ui.update { it.copy(
            items = if (itemsChanged) catalog.items else it.items,
            selected = when {
                !reviewingPhotos -> selectedVersions.keys.toSet()
                itemsChanged -> emptySet()
                else -> it.selected
            },
            similarGroups = if (itemsChanged && reviewingPhotos) emptyList() else it.similarGroups,
            burstGroups = if (itemsChanged && reviewingPhotos) emptyList() else it.burstGroups,
            trashed = catalog.trashed, duplicates = catalog.duplicates,
            catalogReady = true, catalogError = null,
            filterPending = itemsChanged || it.filterPending,
            message = if (dropped > 0) "변경되었거나 보호·접근 제한된 선택 ${dropped}개를 해제했습니다." else it.message,
        ) }
        if (itemsChanged) {
            updateFiltered()
            rebuildSimilarGroups()
        }
    }

    private fun reportCatalogError() {
        hideCatalog()
        val message = "파일 조회를 완료하지 못했습니다. 접근 권한과 저장소를 확인한 뒤 새로고침해 주세요."
        _ui.update { it.copy(catalogError = message, message = message) }
    }

    private fun rebuildSimilarGroups() {
        similarGroupsJob?.cancel()
        val items = _ui.value.items
        val hashes = knownPhotoHashes
        val protectedFolders = _ui.value.protectedFolders
        similarGroupsJob = viewModelScope.launch {
            val groups = withContext(Dispatchers.Default) {
                if (hashes.isEmpty()) return@withContext PhotoReviewSnapshot(emptyList(), emptyList(), emptyList(), 0)
                val lookup = hashes.associateBy { it.uri }
                val photos = items.mapNotNull { item ->
                    val record = lookup[item.uri]
                    if (item.kind != MediaKind.PHOTO || item.isTrashed || record?.phash == null ||
                        record.fingerprint != item.fingerprint || record.volumeVersion != item.volumeVersion) null
                    else SimilarPhoto(item, record.phash, record.sharpnessScore, record.exposureScore)
                }
                val similar = SimilarPhotoGrouper.groups(photos) { ensureActive() }
                val scores = photos.associate { it.item.uri to lookup[it.item.uri]?.sharpnessScore }
                PhotoReviewSnapshot(
                    similar = similar,
                    burst = BurstPhotoGrouper.groups(photos),
                    softFocus = SoftFocusCandidatePolicy.candidates(photos, scores, similar, protectedFolders),
                    pending = photos.count { it.sharpnessScore == null || it.exposureScore == null },
                )
            }
            if (catalogVerified && repository.catalogReady.value && _ui.value.catalogReady &&
                _ui.value.items === items && _ui.value.protectedFolders == protectedFolders) {
                val reviewingPhotos = selectedSimilarGroups.isNotEmpty()
                val previousSize = selectedVersions.size
                if (reviewingPhotos) {
                    val retained = retainedReviewedPhotos(
                        selectedSimilarGroups.values, groups.similar + groups.burst, selectedVersions, protectedFolders,
                    )
                    selectedVersions.clear()
                    retained.forEach { selectedVersions[it.uri] = it }
                    selectedSimilarGroups.entries.removeAll { (_, group) ->
                        group.photos.none { it.item.uri in selectedVersions }
                    }
                }
                val dropped = previousSize - selectedVersions.size
                _ui.update { it.copy(
                    selected = if (reviewingPhotos) selectedVersions.keys.toSet() else it.selected,
                    message = if (dropped > 0) "사진 묶음 또는 보호 상태가 바뀌어 선택 ${dropped}개를 해제했습니다." else it.message,
                    similarGroups = groups.similar, burstGroups = groups.burst,
                    softFocusCandidates = groups.softFocus, sharpnessPending = groups.pending
                ) }
            }
        }
    }

    fun setAccess(access: MediaAccess) {
        refreshJob?.cancel()
        refreshGeneration++
        catalogVerified = false
        if (access == MediaAccess.NONE) clearSelection()
        hideCatalog()
        _ui.update { it.copy(access = access, loading = false, catalogError = null) }
    }

    fun refresh() {
        val generation = ++refreshGeneration
        val previous = refreshJob
        previous?.cancel()
        catalogVerified = false
        hideCatalog()
        _ui.update { it.copy(loading = true, catalogError = null) }
        refreshJob = viewModelScope.launch {
            previous?.join()
            try {
                val stat = measureInternalStorage()
                if (generation != refreshGeneration) return@launch
                _ui.update { it.withStorage(stat) }
                repository.refresh()
                val snapshot = repository.verifiedCatalog()
                if (generation != refreshGeneration) return@launch
                catalogVerified = true
                if (repository.catalogReady.value) {
                    publishCatalog(snapshot)
                    if (stat != null) recordStorageDay(snapshot, stat)
                }
            } catch (e: CancellationException) { throw e
            } catch (_: Exception) {
                if (generation == refreshGeneration) reportCatalogError()
            } finally { if (generation == refreshGeneration) _ui.update { it.copy(loading = false) } }
        }
    }

    private suspend fun recordStorageDay(snapshot: VerifiedCatalog, stat: StatFs) {
        val context = getApplication<Application>()
        try {
            withContext(Dispatchers.IO) {
                if (_ui.value.access != MediaAccess.FULL) return@withContext
                val active = snapshot.items.filterNot { it.isTrashed }
                val sample = StorageDay(java.time.LocalDate.now().toEpochDay(), stat.totalBytes, stat.availableBytes,
                    FolderStoragePolicy.sumSizes(active.filter { it.kind == MediaKind.PHOTO }),
                    FolderStoragePolicy.sumSizes(active.filter { it.kind == MediaKind.VIDEO }))
                val prefs = context.getSharedPreferences("storage_history", 0)
                val history = prefs.getString("days", null).orEmpty().lines().mapNotNull(::parseStorageDay)
                val updated = storageHistory(history, sample)
                ensureActive()
                if (_ui.value.access != MediaAccess.FULL) return@withContext
                prefs.edit().putString("days", updated.joinToString("\n") { it.encode() }).apply()
                measurements.value = updated
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { measurements.value = emptyList() }
    }

    fun setFilter(filter: MediaFilter) {
        if (filter == _ui.value.filter) return
        clearSelection()
        _ui.update { it.copy(filter = filter, filtered = emptyList(), filterPending = it.catalogReady) }
        settings.saveFilter(filter)
        if (_ui.value.catalogReady) updateFiltered()
    }

    private fun updateFiltered() {
        filterJob?.cancel()
        filterJob = viewModelScope.launch {
            val snapshot = _ui.value
            val filtered = withContext(Dispatchers.Default) { MediaQuery.apply(snapshot.items, snapshot.filter) }
            _ui.update { current ->
                if (current.catalogReady && current.items === snapshot.items && current.filter == snapshot.filter) {
                    current.copy(filtered = filtered, filterPending = false)
                } else current
            }
        }
    }

    fun savePreset(name: String, filter: MediaFilter = _ui.value.filter) {
        if (name.isBlank()) return
        val presets = _ui.value.presets + settings.newPreset(name.take(50), filter)
        settings.savePresets(presets)
        _ui.update { it.copy(presets = presets) }
    }

    fun deletePreset(id: String) {
        val presets = _ui.value.presets.filterNot { it.id == id }
        settings.savePresets(presets)
        _ui.update { it.copy(presets = presets) }
    }

    fun applyPreset(preset: FilterPreset) = setFilter(preset.filter)

    fun setFileGridColumns(columns: Int?) {
        settings.saveFileGridColumns(columns)
        _ui.update { it.copy(fileGridColumns = columns) }
    }

    internal fun startMonth(enabled: Boolean) {
        if (!memoryExperiment) return
        val since = if (enabled) System.currentTimeMillis() else 0L
        settings.saveMonthSince(since)
        _ui.update { it.copy(monthSince = since) }
    }

    internal fun setAnniversary(enabled: Boolean) {
        if (!memoryExperiment) return
        settings.saveAnniversary(enabled)
        _ui.update { it.copy(anniversaryEnabled = enabled) }
    }

    fun setHomePreviewHidden(hidden: Boolean) {
        settings.saveHomePreviewHidden(hidden)
        _ui.update { it.copy(homePreviewHidden = hidden) }
    }

    internal fun noteMediaReview() {
        if (_ui.value.hasReviewedMedia) return
        settings.noteMediaReview()
        _ui.update { it.copy(hasReviewedMedia = true) }
    }

    fun setFileFolderView(enabled: Boolean) {
        settings.saveFileFolderView(enabled)
        _ui.update { it.copy(fileFolderView = enabled) }
    }

    fun setFileListView(listView: Boolean) {
        settings.saveFileListView(listView)
        _ui.update { it.copy(fileListView = listView) }
    }

    fun setSecretCloudVisible(visible: Boolean) {
        settings.saveSecretCloudVisible(visible)
        _ui.update { it.copy(secretCloudVisible = visible) }
    }

    fun setThemeMode(mode: AppThemeMode) {
        settings.saveThemeMode(mode)
        _ui.update { it.copy(themeMode = mode) }
    }

    fun toggleSelection(uri: String) {
        if (uri in selectedVersions) {
            selectedVersions.remove(uri)
            _ui.update { it.copy(selected = selectedVersions.keys.toSet()) }
            return
        }
        val item = catalogItemsByUri[uri] ?: return
        if (item.isProtected || item.isFavorite || item.isTrashed) {
            showMessage("즐겨찾기·보호 파일은 휴지통 선택에서 제외됩니다.")
            return
        }
        if (selectedVersions.size >= SelectionPolicy.MAX_SELECTION_SIZE) {
            showMessage("한 번에 최대 500개까지 선택할 수 있습니다. 현재 선택을 먼저 처리해 주세요.")
            return
        }
        selectedVersions[uri] = item
        rememberSafety(listOf(item))
        _ui.update { it.copy(selected = selectedVersions.keys.toSet()) }
    }

    fun clearSelection() {
        selectedVersions.clear()
        selectedDuplicateGroups.clear()
        selectedSimilarGroups.clear()
        _ui.update { it.copy(selected = emptySet()) }
    }

    fun selectVisibleFiles(visible: List<MediaItem>) {
        val current = _ui.value
        if (!current.catalogReady || current.loading || current.catalogError != null ||
            current.access == MediaAccess.NONE || !repository.catalogReady.value) return
        val candidates = SelectionPolicy.candidates(visible.mapNotNull { shown ->
            catalogItemsByUri[shown.uri]?.takeIf { MediaCachePolicy.sameVersion(shown, it) }
        })
        selectedVersions.clear()
        selectedDuplicateGroups.clear()
        selectedSimilarGroups.clear()
        candidates.forEach { selectedVersions[it.uri] = it }
        rememberSafety(candidates)
        _ui.update { it.copy(selected = selectedVersions.keys.toSet()) }
    }

    internal fun addFileSelection(visible: List<MediaItem>) {
        val remaining = SelectionPolicy.MAX_SELECTION_SIZE - selectedVersions.size
        val current = _ui.value
        if (remaining <= 0 || !current.catalogReady || current.loading || current.catalogError != null ||
            current.access == MediaAccess.NONE || !repository.catalogReady.value) return
        val additions = SelectionPolicy.candidates(visible.mapNotNull { shown ->
            if (shown.uri in selectedVersions) null
            else catalogItemsByUri[shown.uri]?.takeIf { MediaCachePolicy.sameVersion(shown, it) }
        }).take(remaining)
        if (additions.isEmpty()) return

        additions.forEach { selectedVersions[it.uri] = it }
        rememberSafety(additions)
        _ui.update { it.copy(selected = selectedVersions.keys.toSet()) }
    }

    internal fun removeFileSelection(uris: Set<String>) {
        // Preserve the original version and review safeguards for every other group.
        if (!selectedVersions.keys.removeAll(uris)) return
        if (selectedVersions.isEmpty()) clearSelection()
        else _ui.update { it.copy(selected = selectedVersions.keys.toSet()) }
    }

    private fun rememberSafety(items: List<MediaItem>) {
        val uris = items.mapTo(hashSetOf()) { it.uri }
        _ui.value.duplicates.filter { group -> group.items.any { it.uri in uris } }
            .forEach { selectedDuplicateGroups[it.hash] = it }
    }

    fun selectedItemsForReview(items: List<MediaItem>): List<MediaItem> {
        val visibleSelection = _ui.value.selected
        return items.mapNotNull { current ->
            selectedVersions[current.uri]?.takeIf {
                current.uri in visibleSelection && MediaCachePolicy.sameVersion(it, current)
            }
        }
    }

    fun selectionSafetyGroups(items: List<MediaItem>): List<DuplicateGroup> {
        val uris = items.mapTo(hashSetOf()) { it.uri }
        return (selectedDuplicateGroups.values + _ui.value.duplicates).distinctBy { it.hash }
            .filter { group -> group.items.any { it.uri in uris } }
    }

    private fun currentDuplicateCandidates(): List<MediaItem> = _ui.value.let {
        DuplicateReviewPolicy.candidates(it.duplicates, it.items, it.duplicateKeepers, it.protectedFolders)
    }

    private fun duplicateSelectionReady(): Boolean {
        if (catalogVerified && repository.catalogReady.value && !_ui.value.loading && _ui.value.catalogError == null) return true
        showMessage("중복 결과를 다시 확인한 뒤 선택해 주세요.")
        return false
    }

    private fun applyDuplicateSelection(items: List<MediaItem>) {
        selectedVersions.clear()
        selectedSimilarGroups.clear()
        selectedDuplicateGroups.clear()
        SelectionPolicy.candidates(items).forEach { selectedVersions[it.uri] = it }
        rememberSafety(selectedVersions.values.toList())
        _ui.update { it.copy(selected = selectedVersions.keys.toSet()) }
    }

    fun prepareSimilarReview() {
        clearSelection()
        if (!catalogVerified || !repository.catalogReady.value || _ui.value.photoAnalysis.phase != PhotoAnalysisPhase.COMPLETE) {
            showMessage("사진 분석이 완료되고 파일 상태가 확인된 뒤 비교할 수 있습니다.")
        }
    }

    fun prepareBurstReview() = prepareSimilarReview()

    private fun reviewedPhotoGroups(): List<SimilarPhotoGroup> =
        _ui.value.similarGroups + _ui.value.burstGroups

    private fun similarReady(): Boolean = catalogVerified && repository.catalogReady.value &&
        _ui.value.catalogReady && !_ui.value.loading && _ui.value.catalogError == null &&
        _ui.value.photoAnalysis.phase == PhotoAnalysisPhase.COMPLETE

    fun toggleSimilarCandidate(groupId: String, uri: String) {
        if (!similarReady()) {
            showMessage("사진 분석 결과를 다시 확인한 뒤 선택해 주세요.")
            return
        }
        val group = reviewedPhotoGroups().firstOrNull { it.id == groupId } ?: return
        if (uri in selectedVersions) {
            selectedVersions.remove(uri)
            if (group.photos.none { it.item.uri in selectedVersions }) selectedSimilarGroups.remove(groupId)
        } else {
            if (selectedVersions.size >= SelectionPolicy.MAX_SELECTION_SIZE) {
                showMessage("한 번에 최대 500개까지 선택할 수 있습니다.")
                return
            }
            if (!SimilarPhotoReviewPolicy.maySelect(group, selectedVersions.keys, uri, _ui.value.protectedFolders)) {
                showMessage("보호된 사진이거나 묶음에 최소 한 장을 남겨야 합니다.")
                return
            }
            val item = group.photos.first { it.item.uri == uri }.item
            selectedVersions[uri] = item
            selectedSimilarGroups[groupId] = group
        }
        _ui.update { it.copy(selected = selectedVersions.keys.toSet()) }
    }

    fun selectedSimilarCandidates(): List<MediaItem> {
        val current = _ui.value
        if (!similarReady() || current.selected.isEmpty()) return emptyList()
        val retained = retainedReviewedPhotos(
            selectedSimilarGroups.values, reviewedPhotoGroups(), selectedVersions, current.protectedFolders,
        )
        return retained.takeIf { it.size == current.selected.size && it.all { item -> item.uri in current.selected } }
            ?: emptyList()
    }

    fun selectionSafetySimilarGroups(items: List<MediaItem>): List<SimilarPhotoGroup> {
        val selected = items.mapTo(hashSetOf()) { it.uri }
        return (selectedSimilarGroups.values + reviewedPhotoGroups()).distinctBy { it.id }.filter { group ->
            group.photos.any { it.item.uri in selected }
        }
    }

    private fun reviewCatalogReady(): Boolean {
        val current = _ui.value
        return catalogVerified && repository.catalogReady.value && current.catalogReady && !current.loading &&
            current.catalogError == null && current.access != MediaAccess.NONE
    }

    internal fun applyReview(updates: List<ReviewUpdate>, moveOn: Boolean) {
        if (picking.saving || picking.advance != null) return
        picking.saving = true
        viewModelScope.launch {
            try {
                reviewWriteMutex.withLock {
                    val state = _ui.value
                    val ids = updates.mapTo(linkedSetOf()) { it.group.id }
                    val groups = reviewedPhotoGroups()
                    val added = updates.flatMap { it.include }.toSet()
                    val existing = repository.reviewEntries.first()
                    val rows = withContext(Dispatchers.Default) {
                        reviewRows(updates, groups, state.items, state.protectedFolders, System.currentTimeMillis(), existing)
                    }
                    if (rows == null || !reviewCatalogReady() || (updates.any { !it.group.isSingleReview } && !similarReady()) ||
                        _ui.value.items !== state.items || reviewedPhotoGroups() != groups ||
                        state.protectedFolders != _ui.value.protectedFolders) {
                        showMessage("사진이나 보호 상태가 바뀌었거나 남길 사진이 부족해요. 목록을 다시 확인해 주세요.")
                        return@withLock
                    }
                    val additions = rows.filter { it.uri in added && it.decision == PhotoReviewDecision.CANDIDATE }
                        .mapNotNull { catalogItemsByUri[it.uri] }
                    val held = rows.filter { it.decision != PhotoReviewDecision.CANDIDATE }.mapTo(hashSetOf()) { it.uri }
                    val untouched = galleryCart.retaining(ids, held)
                    if ((untouched + additions).distinctBy { it.uri }.size > SelectionPolicy.MAX_SELECTION_SIZE) {
                        showMessage("이번에 담을 수 있는 파일은 500개까지예요. 후보를 줄여 주세요.")
                        return@withLock
                    }
                    repository.replaceReviewDecisions(ids, rows)
                    _ui.update { it.copy(reviewEntries = rows + existing.filterNot { old -> old.groupId in ids }) }
                    clearSelection()
                    galleryCart.replaceReview(ids, held, emptyList(), emptyList())
                    if (rows.isNotEmpty()) noteMediaReview()
                    if (!reviewCatalogReady() || _ui.value.items !== state.items ||
                        _ui.value.protectedFolders != state.protectedFolders) {
                        showMessage("검토를 저장했어요. 접근 범위가 바뀌어 이번 후보는 다시 확인해 주세요.")
                        return@withLock
                    }
                    galleryCart.replaceReview(ids, held, updates, additions)
                    picking.record(ids, rows, added, moveOn)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                showMessage("검토를 저장하지 못했어요. 다시 시도해 주세요.")
            } finally {
                picking.saving = false
            }
        }
    }

    fun markReviewDecision(groupId: String, uri: String, choice: PhotoReviewDecision) = task {
        reviewWriteMutex.withLock {
            if (!reviewCatalogReady() || (!groupId.startsWith("single:") && !similarReady())) {
                showMessage("사진 분석을 완료하고 접근 가능한 파일을 확인해 주세요.")
                return@withLock
            }
            val group = (reviewedPhotoGroups() + singleReviewGroups(_ui.value.items, _ui.value.reviewEntries))
                .firstOrNull { it.id == groupId }
            val item = group?.photos?.firstOrNull { it.item.uri == uri }?.item
            if (group == null || item == null) {
                showMessage("사진 묶음이 변경됐습니다. 분석 결과를 다시 확인해 주세요.")
                return@withLock
            }
            val current = repository.reviewEntries.first()
            if (!PhotoReviewInboxPolicy.maySet(group, current, uri, choice, _ui.value.protectedFolders)) {
                showMessage("보호 파일을 제외하고 최소 한 장을 남겨야 합니다.")
                return@withLock
            }
            val row = PhotoReviewEntry(groupId, uri, item.fingerprint, item.volumeVersion, choice, System.currentTimeMillis())
            if (choice == PhotoReviewDecision.CANDIDATE) {
                val decisions = current.filter { it.groupId == groupId && group.items.any { item -> it.isCurrent(item) } }
                    .associate { it.uri to it.decision } + (uri to choice)
                if (reviewRows(listOf(ReviewUpdate(group, decisions)), reviewedPhotoGroups(), _ui.value.items,
                        _ui.value.protectedFolders, row.updatedAtMs, current) == null) {
                    showMessage("다른 검토에서 남기거나 보류한 사진과 묶음의 마지막 사진은 제외해요.")
                    return@withLock
                }
            }
            repository.saveReviewDecision(row)
            _ui.update { it.copy(reviewEntries = listOf(row) + current.filterNot { old -> old.groupId == groupId && old.uri == uri }) }
            if (choice != PhotoReviewDecision.CANDIDATE) galleryCart.remove(item)
            clearSelection()
            noteMediaReview()
        }
    }

    fun clearReviewInbox() = task {
        reviewWriteMutex.withLock {
            val previous = repository.reviewEntries.first().mapTo(hashSetOf()) { it.groupId }
            repository.clearReviewDecisions()
            galleryCart.replaceReview(previous, emptySet(), emptyList(), emptyList())
            _ui.update { it.copy(reviewEntries = emptyList()) }
            clearSelection()
            picking.start()
        }
    }

    /**
     * The inbox only stores notes. A separate user action requests an explicit
     * selection; MainActivity still revalidates and asks Android for approval.
     */
    fun selectSavedReviewCandidates(only: Set<String>? = null): List<MediaItem> {
        if (reviewWriteMutex.isLocked || picking.saving) {
            showMessage("검토를 저장하고 있어요. 저장한 뒤 다시 확인해 주세요.")
            return emptyList()
        }
        if (!reviewCatalogReady()) {
            showMessage("사진 분석과 파일 접근 상태를 다시 확인해 주세요.")
            return emptyList()
        }
        val groups = if (similarReady()) reviewedPhotoGroups() else emptyList()
        val allGroups = groups + singleReviewGroups(_ui.value.items, _ui.value.reviewEntries)
        val decisions = PhotoReviewInboxPolicy.valid(allGroups, _ui.value.reviewEntries, _ui.value.protectedFolders)
        val candidates = actionableReviewUris(decisions, _ui.value.reviewEntries).filter { only == null || it in only }.sorted()
        clearSelection()
        var omitted = 0
        for (uri in candidates) {
            val item = catalogItemsByUri[uri]
            if (item == null ||
                !SimilarPhotoReviewPolicy.allowed(item, _ui.value.protectedFolders) ||
                selectedVersions.size >= SelectionPolicy.MAX_SELECTION_SIZE) {
                omitted++
                continue
            }
            val after = selectedVersions.keys + uri
            if (groups.any { group ->
                    group.photos.any { it.item.uri == uri } &&
                        group.photos.none { it.item.uri !in after }
                }) {
                omitted++
                continue
            }
            selectedVersions[uri] = item
        }
        val selectedUris = selectedVersions.keys
        groups.filter { group -> group.photos.any { it.item.uri in selectedUris } }
            .forEach { selectedSimilarGroups[it.id] = it }
        _ui.update { it.copy(selected = selectedUris.toSet()) }
        rememberSafety(selectedVersions.values.toList())
        val safe = selectedItemsForReview(selectedVersions.values.toList())
        if (omitted > 0) showMessage("보호·보존·선택 한도 또는 상태 변경으로 후보 ${omitted}장을 제외했습니다.")
        return safe
    }

    fun prepareDuplicateReview() {
        if (!duplicateSelectionReady()) return
        val retained = SelectionPolicy.retain(selectedVersions.values, currentDuplicateCandidates())
        val dropped = selectedVersions.size - retained.size
        applyDuplicateSelection(retained)
        if (dropped > 0) showMessage("현재 중복 정리 대상이 아닌 ${dropped}개는 선택에서 제외했습니다.")
    }

    fun toggleDuplicateCandidateSelection(uri: String) {
        if (!duplicateSelectionReady()) return
        val eligible = currentDuplicateCandidates()
        val retained = SelectionPolicy.retain(selectedVersions.values, eligible)
        val target = eligible.firstOrNull { it.uri == uri }
        if (target == null) {
            applyDuplicateSelection(retained)
            showMessage("남길 파일·보호 파일·즐겨찾기는 선택 대상에서 제외됩니다.")
            return
        }
        if (retained.any { it.uri == uri }) applyDuplicateSelection(retained.filterNot { it.uri == uri })
        else if (retained.size < SelectionPolicy.MAX_SELECTION_SIZE) applyDuplicateSelection(retained + target)
        else showMessage("한 번에 최대 500개까지 선택할 수 있습니다. 현재 선택을 먼저 처리해 주세요.")
    }

    fun selectRecommendedDuplicates() {
        if (!duplicateSelectionReady()) return
        val eligible = currentDuplicateCandidates()
        applyDuplicateSelection(eligible)
        showMessage(if (eligible.size > SelectionPolicy.MAX_SELECTION_SIZE)
            "정리 후보 ${eligible.size}개 중 앞의 500개를 선택했습니다."
        else "정리 후보 ${selectedVersions.size}개를 선택했습니다. 아직 휴지통으로 이동하지 않았습니다.")
    }

    fun selectDuplicateGroupCandidates(group: DuplicateGroup) {
        if (!duplicateSelectionReady()) return
        val live = DuplicateReviewPolicy.liveGroups(_ui.value.duplicates, _ui.value.items).firstOrNull { it.hash == group.hash } ?: return
        val eligible = currentDuplicateCandidates()
        val retained = SelectionPolicy.retain(selectedVersions.values, eligible)
        val targetUris = live.items.mapTo(hashSetOf()) { it.uri }
        val wanted = (retained.map { it.uri } + eligible.filter { it.uri in targetUris }.map { it.uri }).distinct().size
        val chosen = DuplicateReviewPolicy.selectGroup(retained, eligible, live)
        applyDuplicateSelection(chosen)
        if (wanted > SelectionPolicy.MAX_SELECTION_SIZE) showMessage("선택 한도 500개까지 추가했습니다. 다른 묶음의 선택은 유지됩니다.")
    }

    internal fun applyDuplicateLocation(
        group: DuplicateGroup,
        keeperUri: String?,
        candidates: Set<String>,
    ): Boolean {
        if (!duplicateSelectionReady()) return false
        val state = _ui.value
        val keepers = if (keeperUri == null) state.duplicateKeepers else state.duplicateKeepers + (group.hash to keeperUri)
        val next = com.hebi.gallipick.ui.confirmDuplicateLocation(
            group, keeperUri, candidates, selectedVersions.values, state.duplicates, state.items, keepers, state.protectedFolders,
        )
        if (next == null) {
            showMessage("파일 상태나 선택 한도가 바뀌었어요. 후보를 다시 확인해 주세요.")
            return false
        }
        applyDuplicateSelection(next)
        if (keeperUri != null) _ui.update { it.copy(duplicateKeepers = keepers) }
        return true
    }

    fun chooseDuplicateKeeper(group: DuplicateGroup, uri: String) {
        if (!duplicateSelectionReady()) return
        val live = DuplicateReviewPolicy.liveGroups(_ui.value.duplicates, _ui.value.items).firstOrNull { it.hash == group.hash } ?: return
        if (live.items.none { it.uri == uri }) return
        val affected = DuplicateGroup(live.hash, (live.items + selectedDuplicateGroups[live.hash]?.items.orEmpty()).distinctBy { it.uri })
        val retained = DuplicateReviewPolicy.afterKeeperChange(selectedVersions.values, affected)
        selectedVersions.clear()
        retained.forEach { selectedVersions[it.uri] = it }
        selectedDuplicateGroups.remove(live.hash)
        _ui.update { it.copy(duplicateKeepers = it.duplicateKeepers + (live.hash to uri), selected = selectedVersions.keys.toSet(),
            message = "남길 파일을 변경했습니다. 이 묶음의 선택을 해제했으며 다른 묶음의 선택은 유지됩니다.") }
    }

    fun setProtected(item: MediaItem, protected: Boolean) = task {
        if (!protected && com.hebi.gallipick.ui.loadExclusions(getApplication()).excludes(item)) {
            showMessage("정리 제외 규칙에서 해당 규칙을 먼저 해제해 주세요.")
            return@task
        }
        repository.setProtected(item.uri, protected)
        if (protected && selectedVersions.remove(item.uri) != null) {
            if (selectedVersions.isEmpty()) selectedSimilarGroups.clear()
            _ui.update { it.copy(selected = it.selected - item.uri, message = "보호한 파일을 선택에서 해제했습니다.") }
        }
    }
    fun protectFolder(path: String, protected: Boolean) = task { repository.setFolderProtected(path, protected) }
    fun startOcrIndex() = repository.startOcrIndex()
    fun pauseOcrIndex() = repository.pauseOcrIndex()
    fun resumeOcrIndex() = repository.resumeOcrIndex()
    fun clearOcrIndex() = repository.clearOcrIndex()

    fun startPhotoAnalysis() = repository.startPhotoAnalysis()
    fun pausePhotoAnalysis() = repository.pausePhotoAnalysis()
    fun resumePhotoAnalysis() = repository.resumePhotoAnalysis()

    fun startScan() = repository.startScan()
    fun pauseScan() = repository.pauseScan()
    fun resumeScan() = repository.resumeScan()
    fun clearAnalysisCache(onCleared: () -> Unit) = task {
        repository.clearAnalysisCache()
        onCleared()
    }
    fun deleteCleanupHistory(id: String) = task { repository.deleteCleanupHistory(id) }
    fun clearCleanupHistory() = task { repository.clearCleanupHistory() }
    fun showMessage(message: String) { _ui.update { it.copy(message = message) } }
    fun dismissMessage() { _ui.update { it.copy(message = null) } }

    private fun task(block: suspend () -> Unit) {
        viewModelScope.launch {
            try { block() } catch (e: CancellationException) { throw e
            } catch (_: Exception) { showMessage("작업을 완료하지 못했습니다. 잠시 후 다시 시도해 주세요.") }
        }
    }
}
