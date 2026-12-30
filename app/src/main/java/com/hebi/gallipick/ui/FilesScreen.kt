package com.hebi.gallipick.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppSettings
import com.hebi.gallipick.data.individualProtection
import kotlinx.coroutines.flow.Flow
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.*
import com.hebi.gallipick.data.cloud.CloudBackup
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.data.cloud.CloudBackupResult
import com.hebi.gallipick.data.cloud.GalleryEntry
import com.hebi.gallipick.data.cloud.GalleryEntryKey
import com.hebi.gallipick.data.cloud.CloudGalleryPerformancePolicy
import com.hebi.gallipick.data.cloud.GalleryFileQuery
import com.hebi.gallipick.data.cloud.GallerySourceFilter
import com.hebi.gallipick.data.cloud.cloudPhotoSupportsThumbnail
import com.hebi.gallipick.data.cloud.combineGalleryCatalog

private val fileFilterSaver = Saver<MediaFilter, String>(
    save = { AppSettings.encodeFilter(it).toString() },
    restore = { AppSettings.decodeFilter(org.json.JSONObject(it)) },
)

private data class FileGallerySelection(
    val key: GalleryEntryKey,
    val deviceVersion: Triple<String, String, String>?,
)

internal enum class MeteredThumbnailConsent { UNASKED, DECLINED, ALLOWED }

@Composable
internal fun rememberMeteredThumbnailConsent(accountUid: String?): MutableState<MeteredThumbnailConsent> =
    key(accountUid) { rememberSaveable { mutableStateOf(MeteredThumbnailConsent.UNASKED) } }

internal data class FilesScreenActions(
    val setFilter: (MediaFilter) -> Unit,
    val selectAll: (List<MediaItem>) -> Unit,
    val toggleSelection: (String) -> Unit,
    val clearSelection: () -> Unit,
    val savePreset: (String) -> Unit,
    val deletePreset: (String) -> Unit,
    val setProtected: (MediaItem, Boolean) -> Unit,
    val refresh: () -> Unit,
    val startOcr: () -> Unit = {},
    val pauseOcr: () -> Unit = {},
    val resumeOcr: () -> Unit = {},
    val setFileListView: (Boolean) -> Unit = {},
    val addSelected: (List<MediaItem>) -> Unit = { items -> items.forEach { toggleSelection(it.uri) } },
    val savePresetForFilter: (String, MediaFilter) -> Unit = { name, _ -> savePreset(name) },
    val ocrSource: PhotoOcrSource? = null,
    val removeSelected: (Set<String>) -> Unit = { uris -> uris.forEach(toggleSelection) },
    val setFileFolderView: (Boolean) -> Unit = {},
    val individualProtection: Flow<Set<String>>? = null,
    val setFolderProtection: ((String, Boolean) -> Unit)? = null,
)

@Composable
internal fun FilesScreen(
    state: AppUiState, vm: AppViewModel, wide: Boolean,
    trash: (List<MediaItem>) -> Unit, open: (MediaItem) -> Unit, requestAccess: () -> Unit,
    meteredThumbnailConsent: MutableState<MeteredThumbnailConsent>,
    cloudFiles: CloudFilesUiState = CloudFilesUiState(), openCloud: () -> Unit = {},
    openCloudPlans: () -> Unit = {},
    resumeDetailVersion: Triple<String, String, String>? = null,
    onDetailResumed: () -> Unit = {},
    onCloudAccessFromDetail: (MediaItem) -> Unit = {},
    onKeepOnlyCloud: ((MediaItem, String, CloudBackupNamespace) -> Unit)? = null,
    showSearch: Boolean = false,
    onOpenPermissionSettings: (() -> Unit)? = null,
    openedFromCloudLibrary: Boolean = false,
    onGalleryVisibilityChange: (Boolean) -> Unit = {},
    onOpenCart: () -> Unit = {},
    openFilesDirectly: Boolean = false,
    openFoldersDirectly: Boolean = false,
    startCategory: SmartCategory? = null,
    categoryFilter: MediaFilter? = null,
    returnToCategory: () -> Unit = {},
) {
    FilesScreenContent(state, wide, trash, open, requestAccess, FilesScreenActions(
        vm::setFilter, vm::selectVisibleFiles, vm::toggleSelection, vm::clearSelection,
        { vm.savePreset(it) }, vm::deletePreset, { item, protected -> vm.setProtected(item, protected) },
        vm::refresh, vm::startOcrIndex, vm::pauseOcrIndex, vm::resumeOcrIndex,
        setFileListView = vm::setFileListView,
        setFileFolderView = vm::setFileFolderView,
        individualProtection = remember(vm) { vm.repository.individualProtection() },
        setFolderProtection = vm::protectFolder,
        addSelected = vm::addFileSelection,
        removeSelected = vm::removeFileSelection,
        savePresetForFilter = vm::savePreset,
        ocrSource = vm.repository.ocrSource,
    ), cloudFiles = cloudFiles, openCloud = openCloud, openCloudPlans = openCloudPlans,
        resumeDetailVersion = resumeDetailVersion, onDetailResumed = onDetailResumed,
        onCloudAccessFromDetail = onCloudAccessFromDetail, onKeepOnlyCloud = onKeepOnlyCloud, showSearch = showSearch,
        onOpenPermissionSettings = onOpenPermissionSettings, openedFromCloudLibrary = openedFromCloudLibrary,
        meteredThumbnailConsent = meteredThumbnailConsent,
        onGalleryVisibilityChange = onGalleryVisibilityChange,
        cart = vm.galleryCart, onOpenCart = onOpenCart, openFilesDirectly = openFilesDirectly,
        openFoldersDirectly = openFoldersDirectly,
        startCategory = startCategory, categoryFilter = categoryFilter, returnToCategory = returnToCategory)
}

@Composable
internal fun FilesScreenContent(
    state: AppUiState,
    wide: Boolean,
    trash: (List<MediaItem>) -> Unit,
    open: (MediaItem) -> Unit,
    requestAccess: () -> Unit,
    actions: FilesScreenActions,
    cloudFiles: CloudFilesUiState = CloudFilesUiState(),
    openCloud: () -> Unit = {},
    openCloudPlans: () -> Unit = {},
    resumeDetailVersion: Triple<String, String, String>? = null,
    onDetailResumed: () -> Unit = {},
    onCloudAccessFromDetail: (MediaItem) -> Unit = {},
    onKeepOnlyCloud: ((MediaItem, String, CloudBackupNamespace) -> Unit)? = null,
    showSearch: Boolean = false,
    onOpenPermissionSettings: (() -> Unit)? = null,
    openedFromCloudLibrary: Boolean = false,
    meteredThumbnailConsent: MutableState<MeteredThumbnailConsent> = rememberMeteredThumbnailConsent(cloudFiles.accountUid),
    onGalleryVisibilityChange: (Boolean) -> Unit = {},
    cart: GalleryCart? = null,
    onOpenCart: () -> Unit = {},
    openFilesDirectly: Boolean = false,
    openFoldersDirectly: Boolean = false,
    startCategory: SmartCategory? = null,
    categoryFilter: MediaFilter? = null,
    returnToCategory: () -> Unit = {},
) {
    var showFilter by rememberSaveable { mutableStateOf(false) }
    var showSave by remember { mutableStateOf(false) }
    val gridView = !state.fileListView
    val startsInOcr = startCategory?.requiresOcr == true
    var searchMode by rememberSaveable(startCategory) {
        mutableStateOf(if (startsInOcr) FileSearchMode.OCR else FileSearchMode.FILES)
    }
    var ocrQuery by rememberSaveable(startCategory) { mutableStateOf("") }
    var keepCategory by rememberSaveable(startCategory) { mutableStateOf(startCategory != null) }
    val pinnedCategory = startCategory?.takeIf {
        keepCategory && it.requiresOcr == (searchMode == FileSearchMode.OCR)
    }
    val temporaryScope = startCategory != null || openFoldersDirectly
    var ocrFilter by rememberSaveable(startCategory, stateSaver = fileFilterSaver) {
        mutableStateOf(categoryFilter?.copy(query = "") ?: MediaFilter())
    }
    var visitFilter by rememberSaveable(startCategory, openFoldersDirectly, stateSaver = fileFilterSaver) {
        mutableStateOf(categoryFilter?.copy(query = "") ?: MediaFilter())
    }
    // Deep links should open their requested files without changing the user's preferred view.
    var folderView by rememberSaveable(openedFromCloudLibrary, openFilesDirectly, openFoldersDirectly) {
        mutableStateOf((openFoldersDirectly || state.fileFolderView) && !openFilesDirectly &&
            startCategory == null && !openedFromCloudLibrary && resumeDetailVersion == null)
    }
    var openedFolder by rememberSaveable(openedFromCloudLibrary, openFilesDirectly, openFoldersDirectly,
        stateSaver = FileFolderKeySaver) {
        mutableStateOf<FileFolderKey?>(null)
    }
    var folderOrder by rememberSaveable { mutableStateOf(FileFolderOrder.RECENT) }
    val browsingFolders = folderView && searchMode == FileSearchMode.FILES
    val showFolders = browsingFolders && openedFolder == null
    var requestedSource by rememberSaveable(openedFromCloudLibrary, startCategory, openFoldersDirectly) {
        mutableStateOf(when {
            openedFromCloudLibrary -> GallerySourceFilter.CLOUD
            temporaryScope || state.filter.deviceOnly -> GallerySourceFilter.DEVICE
            else -> GallerySourceFilter.ALL
        })
    }
    val sourceFilter = if (browsingFolders || pinnedCategory != null) GallerySourceFilter.DEVICE else requestedSource
    var libraryFilter by rememberSaveable(openedFromCloudLibrary, cloudFiles.accountUid, stateSaver = fileFilterSaver) {
        mutableStateOf(MediaFilter())
    }
    val useLibraryFilter = openedFromCloudLibrary && sourceFilter == GallerySourceFilter.CLOUD
    val filesFilter = when {
        useLibraryFilter -> libraryFilter
        temporaryScope -> visitFilter
        else -> state.filter
    }
    val activeFilter = if (searchMode == FileSearchMode.OCR) ocrFilter else filesFilter
    var startSelection by remember { mutableStateOf(false) }
    val clearSelection = {
        startSelection = false
        actions.clearSelection()
    }
    val updateFilter: (MediaFilter) -> Unit = { filter ->
        if (activeFilter != filter) {
            clearSelection()
            if (browsingFolders && (filter.folder != filesFilter.folder || filter.volume != filesFilter.volume)) {
                openedFolder = null
            }
            when {
                searchMode == FileSearchMode.OCR -> ocrFilter = filter
                temporaryScope -> visitFilter = filter
                filter.deviceOnly -> {
                    requestedSource = GallerySourceFilter.DEVICE
                    actions.setFilter(filter)
                }
                useLibraryFilter -> libraryFilter = filter
                else -> actions.setFilter(filter)
            }
        }
    }
    var detailVersion by rememberSaveable { mutableStateOf<Triple<String, String, String>?>(null) }
    val restrictedCloud = cloudFiles.catalogIssue?.blocksCachedCatalog == true
    val subscriptionCatalogIssue = cloudFiles.subscriptionCatalogIssue
    val cloudSourceIssue = cloudFiles.catalogIssue.takeIf { cloudFiles.mayReadCatalog } ?: subscriptionCatalogIssue
    var detailCloudId by remember(cloudFiles.accountUid, cloudFiles.mayReadCatalog, restrictedCloud) {
        mutableStateOf<String?>(null)
    }
    val pageScope = filesFilter.copy(sortField = SortField.CAPTURED, sortDirection = SortDirection.DESCENDING)
    var visiblePages by rememberSaveable(pageScope, sourceFilter, cloudFiles.accountUid) {
        mutableIntStateOf(1)
    }
    var thumbnailConsent by meteredThumbnailConsent
    var thumbnailConsentRequested by remember(cloudFiles.accountUid, sourceFilter) { mutableStateOf(false) }
    var gallerySelection by remember(cloudFiles.accountUid, cloudFiles.mayReadCatalog, restrictedCloud) {
        mutableStateOf<FileGallerySelection?>(null)
    }
    var galleryLocalDetails by remember(cloudFiles.accountUid, cloudFiles.mayReadCatalog, restrictedCloud) {
        mutableStateOf<Triple<String, String, String>?>(null)
    }
    val closeGallery = {
        gallerySelection = null
        detailCloudId = null
        galleryLocalDetails = null
    }
    var pendingCloudSource by remember(cloudFiles.accountUid) { mutableStateOf(false) }
    fun openFolder(key: FileFolderKey?) {
        clearSelection()
        detailVersion = null
        closeGallery()
        openedFolder = key
    }
    val changeFolderView: (Boolean) -> Unit = { enabled ->
        pendingCloudSource = false
        openFolder(null)
        folderView = enabled
    }
    val changeSource: (GallerySourceFilter) -> Unit = { option ->
        pendingCloudSource = false
        if (option == GallerySourceFilter.CLOUD && !cloudFiles.canOpenCatalog) {
            if (cloudFiles.checkingCatalogAccess) pendingCloudSource = true else openCloudPlans()
        } else if (sourceFilter != option) {
            clearSelection()
            // Changing storage for this visit does not overwrite the preferred entry mode.
            folderView = false
            openedFolder = null
            requestedSource = option
            detailVersion = null
            detailCloudId = null
            closeGallery()
        }
    }
    val switchLocation: (GallerySourceFilter) -> Unit = { option ->
        changeSource(option)
        if (!folderView && requestedSource == option && option != GallerySourceFilter.DEVICE && filesFilter.deviceOnly) {
            updateFilter(filesFilter.copy(deviceOnly = false, volume = "", category = null, downloadsOnly = false))
        }
    }
    LaunchedEffect(pendingCloudSource, cloudFiles.checkingCatalogAccess) {
        if (pendingCloudSource && !cloudFiles.checkingCatalogAccess) switchLocation(GallerySourceFilter.CLOUD)
    }
    val clearConditions = {
        keepCategory = false
        updateFilter(MediaFilter())
        if (searchMode == FileSearchMode.OCR) {
            ocrQuery = ""
            if (folderView) searchMode = FileSearchMode.FILES
        } else if (!browsingFolders) changeSource(GallerySourceFilter.ALL)
        clearSelection()
    }
    // Leaving an empty text search should show the same folder, even if the keyboard was dismissed.
    LaunchedEffect(showSearch, searchMode, folderView, ocrQuery.isBlank()) {
        if (!showSearch && folderView && searchMode == FileSearchMode.OCR && ocrQuery.isBlank()) {
            clearSelection()
            searchMode = FileSearchMode.FILES
        }
    }
    val clearEmptyResultsAction: (@Composable () -> Unit)? =
        if ((showSearch || browsingFolders) &&
            (activeFilter != MediaFilter() || (!browsingFolders && sourceFilter != GallerySourceFilter.ALL))) {
            { ActionButton("조건 지우기", clearConditions) }
        } else null
    val ordinaryGrid = rememberLazyGridState()
    val folderGrid = key(folderOrder) { rememberLazyGridState() }
    val gridState = if (browsingFolders) key(openedFolder) { rememberLazyGridState() } else ordinaryGrid
    var previousSource by remember { mutableStateOf(sourceFilter) }
    LaunchedEffect(sourceFilter) {
        if (previousSource != sourceFilter) {
            previousSource = sourceFilter
            if (!showFolders && gridView) gridState.scrollToItem(0)
        }
    }
    var previousFilter by remember { mutableStateOf(activeFilter) }
    LaunchedEffect(activeFilter) {
        if (previousFilter != activeFilter) {
            previousFilter = activeFilter
            startSelection = false
            if (showFolders) folderGrid.scrollToItem(0) else if (gridView) gridState.scrollToItem(0)
        }
    }
    val catalogVisible = !state.loading && state.catalogError == null && state.access != MediaAccess.NONE
    val deviceCatalogPending = state.access != MediaAccess.NONE && state.catalogError == null &&
        (state.loading || (!state.catalogReady && state.items.isEmpty()))
    val verifySearchProtection = searchMode == FileSearchMode.OCR || startCategory != null
    val visibleItems = remember(catalogVisible, state.items, state.protectedFolders, verifySearchProtection) {
        when {
            !catalogVisible -> emptyList()
            !verifySearchProtection || state.protectedFolders.isEmpty() -> state.items
            // Folder rules and the merged catalog can update on different frames.
            else -> state.items.map {
                if (!it.isProtected && it.hasFolderProtection(state.protectedFolders)) it.copy(isProtected = true) else it
            }
        }
    }
    LaunchedEffect(resumeDetailVersion, catalogVisible, state.catalogReady) {
        if (resumeDetailVersion != null && catalogVisible && state.catalogReady) {
            detailVersion = resumeDetailVersion.takeIf { version -> visibleItems.any { it.matchesDetailVersion(version) } }
            onDetailResumed()
        }
    }
    val showOcrIndex = searchMode == FileSearchMode.OCR && catalogVisible && !deviceCatalogPending
    val textFolder = openedFolder?.takeIf { showOcrIndex && folderView }
    val folderAvailable = remember(textFolder, visibleItems) {
        textFolder != null && visibleItems.any(textFolder::contains)
    }
    val ocr = if (showOcrIndex && actions.ocrSource != null)
        rememberPhotoOcrSearch(actions.ocrSource, visibleItems, activeFilter, state.ocrScan.phase, ocrQuery,
            category = pinnedCategory, folder = textFolder)
    else null
    val ocrRows = ocr?.results?.entries.orEmpty()
    // Folder shortcuts and classification sessions never replace the persisted file filter.
    val visitRows = if (temporaryScope && searchMode == FileSearchMode.FILES && catalogVisible) {
        val rows = remember(visibleItems, activeFilter, pinnedCategory) { mutableStateOf<List<MediaItem>?>(null) }
        LaunchedEffect(rows) {
            rows.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                if (pinnedCategory == null) MediaQuery.apply(visibleItems.filterNot { it.isTrashed }, activeFilter)
                else pinnedCategory.metadataFiles(visibleItems, activeFilter).filter(MediaQuery.predicate(activeFilter))
            }
        }
        rows.value
    } else null
    val deviceRows = if (temporaryScope) visitRows.orEmpty() else state.filtered
    val localPending = if (temporaryScope) visitRows == null else state.filterPending
    val folderIndex = if (browsingFolders && catalogVisible && state.catalogReady && !localPending) {
        rememberFileFolderIndex(visibleItems, deviceRows, state.protectedFolders)
    } else null
    val folders = remember(folderIndex, folderOrder) { folderIndex?.ordered(folderOrder).orEmpty() }
    LaunchedEffect(openedFolder, folderIndex, state.access) {
        val key = openedFolder ?: return@LaunchedEffect
        if (state.access == MediaAccess.NONE || (folderIndex != null && !folderIndex.contains(key))) openFolder(null)
    }
    val filtered = when {
        !catalogVisible -> emptyList()
        browsingFolders -> openedFolder?.let { folderIndex?.items(it) }.orEmpty()
        searchMode == FileSearchMode.OCR -> ocr?.results?.items.orEmpty()
        else -> deviceRows
    }
    val detail = detailVersion?.let { version -> visibleItems.find { it.matchesDetailVersion(version) } }
    val useUnified = cloudFiles.enabled && searchMode == FileSearchMode.FILES &&
        (sourceFilter == GallerySourceFilter.CLOUD ||
            (sourceFilter == GallerySourceFilter.ALL && cloudFiles.mayReadCatalog))
    val resultsPending = if (searchMode == FileSearchMode.OCR) ocr?.pending == true
        else !useUnified && (localPending || (browsingFolders && catalogVisible && folderIndex == null))
    val accessLabel = if (onOpenPermissionSettings == null) "접근 허용" else "앱 권한 설정"
    val openAccess = onOpenPermissionSettings ?: requestAccess
    val galleryItems = remember(
        useUnified, visibleItems, cloudFiles.snapshot, cloudFiles.accountUid, cloudFiles.verifiedMatches,
    ) {
        if (!useUnified && cloudFiles.snapshot == null) emptyList()
        else combineGalleryCatalog(
            visibleItems, cloudFiles.snapshot, cloudFiles.accountUid, cloudFiles.verifiedMatches,
        )
    }
    val detailCloud = galleryItems.firstNotNullOfOrNull { it.cloud?.takeIf { cloud -> cloud.uploadId == detailCloudId } }
    val backedUpDeviceUris = remember(galleryItems) {
        galleryItems.mapNotNull { entry -> entry.device?.uri?.takeIf { entry.cloud != null } }.toSet()
    }
    val detailVerified = detail?.uri in backedUpDeviceUris
    val cloudOwner = cloudFiles.accountUid
    val cloudNamespace = cloudOwner?.let { cloudFiles.backup?.accessFor(it)?.namespace }
    fun keepOnlyCloudAction(item: MediaItem): (() -> Unit)? {
        val keepOnlyCloud = onKeepOnlyCloud ?: return null
        val owner = cloudOwner ?: return null
        val namespace = cloudNamespace ?: return null
        return {
            val version = item.detailVersion()
            if (detailVersion == version) detailVersion = null
            if (galleryLocalDetails == version) closeGallery()
            keepOnlyCloud(item, owner, namespace)
        }
    }
    val galleryFiltered = remember(useUnified, galleryItems, filesFilter, sourceFilter) {
        if (useUnified) GalleryFileQuery.apply(galleryItems, filesFilter, sourceFilter)
        else emptyList()
    }
    val gallerySections = remember(galleryFiltered, filesFilter) {
        FileSections.unified(galleryFiltered, filesFilter)
    }
    val orderedGallery = remember(galleryFiltered, gallerySections) {
        if (gallerySections.isEmpty()) galleryFiltered else gallerySections.flatMap { it.items }
    }
    val visibleGallery = remember(orderedGallery, visiblePages) {
        orderedGallery.take(CloudGalleryPerformancePolicy.visibleCount(orderedGallery.size, visiblePages))
    }
    val allowMeteredThumbnails = thumbnailConsent == MeteredThumbnailConsent.ALLOWED
    // A cloud row can appear alone until a matching device copy has been verified.
    val matchingSettled = !cloudFiles.matchChecking &&
        (cloudFiles.matchChecked >= cloudFiles.matchTotal || cloudFiles.matchFailed)
    val autoLoadThumbnails = CloudGalleryPerformancePolicy.canLoadThumbnails(
        cloudFiles.online, cloudFiles.unmetered, allowMeteredThumbnails && !deviceCatalogPending && matchingSettled,
    )
    val previewBackup = cloudFiles.backup
    val needsMeteredThumbnailConsent = useUnified && cloudFiles.online && !cloudFiles.unmetered &&
        !allowMeteredThumbnails && matchingSettled &&
        !deviceCatalogPending && !cloudFiles.loading && !cloudFiles.checkingCatalogAccess &&
        subscriptionCatalogIssue == null && cloudFiles.mayReadCatalog && cloudOwner != null &&
        previewBackup != null && visibleGallery.needsRemoteThumbnails(cloudOwner, previewBackup)
    val showThumbnailConsentAction = needsMeteredThumbnailConsent &&
        (thumbnailConsent == MeteredThumbnailConsent.DECLINED || cloudFiles.matchFailed)
    val fileSections = if (searchMode == FileSearchMode.OCR) ocr?.sections.orEmpty()
    else remember(useUnified, filtered, activeFilter) {
        if (useUnified) emptyList() else FileSections.local(filtered, activeFilter)
    }
    val viewerEntries = remember(useUnified, orderedGallery, filtered, fileSections) {
        if (useUnified) orderedGallery
        else (if (fileSections.isEmpty()) filtered else fileSections.flatMap { it.items })
            .map { GalleryEntry(GalleryEntryKey.Device(it.uri), device = it) }
    }
    val selectGalleryEntry: (GalleryEntry) -> Unit = { entry ->
        val localVersion = entry.device
            ?.takeUnless { sourceFilter == GallerySourceFilter.CLOUD && entry.cloud != null }
            ?.detailVersion()
        gallerySelection = FileGallerySelection(entry.key, localVersion)
    }
    val openDevicePreview: (MediaItem) -> Unit = { item ->
        val version = item.detailVersion()
        viewerEntries.firstOrNull { it.device?.matchesDetailVersion(version) == true }?.let {
            detailVersion = null
            selectGalleryEntry(it)
        }
    }
    val selectedGalleryKey = gallerySelection?.let { selection ->
        viewerEntries.firstOrNull { entry ->
            val version = selection.deviceVersion
            if (version == null) entry.key == selection.key
            else entry.device?.matchesDetailVersion(version) == true
        }?.key
    }
    // The verified catalog can temporarily hide a file during refresh.
    val galleryWaitingForCatalog = selectedGalleryKey == null && gallerySelection?.deviceVersion != null &&
        (deviceCatalogPending || (catalogVisible && resultsPending))
    val showGallery = selectedGalleryKey != null || galleryWaitingForCatalog
    val galleryVisibilityChanged by rememberUpdatedState(onGalleryVisibilityChange)
    DisposableEffect(showGallery) {
        if (showGallery) galleryVisibilityChanged(true)
        onDispose { if (showGallery) galleryVisibilityChanged(false) }
    }
    LaunchedEffect(gallerySelection, showGallery) {
        if (gallerySelection != null && !showGallery) closeGallery()
    }
    val visibleDeviceItems = remember(resultsPending, useUnified, sourceFilter, visibleGallery, filtered, fileSections) {
        when {
            resultsPending -> emptyList()
            !useUnified -> if (fileSections.isEmpty()) filtered else fileSections.flatMap { it.items }
            sourceFilter == GallerySourceFilter.CLOUD -> emptyList()
            else -> visibleGallery.mapNotNull { it.device }
        }
    }
    val dragSelectionSession = Triple(
        Triple(activeFilter, searchMode, ocrQuery) to pinnedCategory,
        Triple(sourceFilter, cloudFiles.accountUid, state.access),
        useUnified to (browsingFolders to openedFolder),
    )
    val selectable = remember(visibleDeviceItems) { SelectionPolicy.candidates(visibleDeviceItems) }
    val selected = remember(visibleDeviceItems, state.selected) {
        SelectionPolicy.candidates(visibleDeviceItems.filter { it.uri in state.selected })
    }
    var receipt by remember(cart, dragSelectionSession, state.items) { mutableStateOf<CartReceipt?>(null) }
    val selectionMode = selected.isNotEmpty() || (startSelection && selectable.isNotEmpty())
    val sectionSelection = if (!selectionMode || (useUnified && sourceFilter == GallerySourceFilter.CLOUD)) null
    else FileSectionSelection(state.selected, actions.removeSelected) { additions ->
        // A group may span several pages. Reveal the selected rows before showing batch actions.
        if (useUnified && additions.isNotEmpty() && visibleGallery.size < orderedGallery.size) {
            val lastUri = additions.last().uri
            val last = orderedGallery.indexOfFirst { it.device?.uri == lastUri }
            if (last >= visibleGallery.size) visiblePages = 1 + last / CloudGalleryPerformancePolicy.PAGE_SIZE
        }
        actions.addSelected(additions)
    }
    LaunchedEffect(selected.isNotEmpty()) {
        if (selected.isNotEmpty()) startSelection = false
    }
    LaunchedEffect(state.selected, startSelection) {
        if (startSelection || receipt?.remaining != state.selected) receipt = null
    }
    LaunchedEffect(folderIndex, openedFolder, state.selected) {
        if (folderIndex != null && selected.size != state.selected.size) clearSelection()
    }
    val backToFolders: () -> Unit = {
        searchMode = FileSearchMode.FILES
        ocrQuery = ""
        openFolder(null)
    }
    BackHandler(enabled = folderView && openedFolder != null && !showSearch &&
        !selectionMode && !showGallery && detail == null, onBack = backToFolders)
    BackHandler(enabled = selectionMode, onBack = clearSelection)
    LaunchedEffect(selectionMode) {
        if (selectionMode) {
            detailVersion = null
            detailCloudId = null
        }
    }
    val listStateHolder = rememberSaveableStateHolder()
    val uploader = LocalCloudManualUpload.current ?: rememberCloudManualUpload()
    val uploadOwner = if (cloudOwner != null && cloudNamespace != null) {
        CloudManualUploadOwner(cloudOwner, cloudNamespace)
    } else null
    val batch = uploadOwner?.let(uploader::batchStateFor)
    val busyUploading = batch?.running == true || uploadOwner?.let(uploader::stateFor)?.phase != null
    var batchSelection by remember(uploadOwner) { mutableStateOf<List<MediaItem>?>(null) }
    val openBatch: () -> Unit = {
        when (cloudFiles.detailAccess) {
            DetailCloudAccess.READY -> batchSelection = selected
            DetailCloudAccess.PLAN_REQUIRED -> openCloudPlans()
            DetailCloudAccess.CHECKING -> Unit
            else -> openCloud()
        }
    }
    val verifiedSelected = if (useUnified && cloudFiles.online && cloudFiles.catalogIssue == null) {
        selected.count { it.uri in backedUpDeviceUris }
    } else 0
    val listContent: @Composable () -> Unit = {
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            if (batch != null) BatchCloudUploadStatus(batch) {
                uploader.stopBatch(batch.owner)
            }
            ScrollAwayHeaderLayout(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                resetKey = (Triple(activeFilter, searchMode, ocrQuery) to showSearch to pinnedCategory) to
                    Triple(state.catalogError != null || state.access == MediaAccess.NONE,
                        sourceFilter, cloudFiles.accountUid) to (browsingFolders to openedFolder),
                header = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (startCategory != null) {
                            val protectedCount = remember(filtered, state.protectedFolders) {
                                filtered.count { !SimilarPhotoReviewPolicy.allowed(it, state.protectedFolders) }
                            }
                            CategorySearchSummary(
                                pinnedCategory, activeFilter,
                                if (resultsPending || !catalogVisible || ocr?.failed == true) null else filtered.size,
                                protectedCount, returnToCategory,
                            ) {
                                clearSelection()
                                keepCategory = false
                            }
                        }
                        if (folderAvailable || browsingFolders &&
                            (showFolders || openedFolder?.let { folderIndex?.contains(it) } == true)) {
                            FolderLocation(openedFolder, folderIndex?.let { folders.size },
                                onBack = backToFolders, onExit = { changeFolderView(false) },
                                protectedFolders = state.protectedFolders, items = visibleItems,
                                individualProtection = actions.individualProtection,
                                defaultFolders = state.fileFolderView, setDefaultFolders = actions.setFileFolderView,
                                setProtection = actions.setFolderProtection?.let { protect ->
                                    { path, enabled ->
                                        clearSelection()
                                        protect(path, enabled)
                                    }
                                })
                        }
                        FileToolbar(activeFilter, state.presets, updateFilter, selectionMode = selectionMode,
                            advanced = { showFilter = true }, save = { showSave = true },
                            deletePreset = actions.deletePreset, gridView = gridView,
                            onGridViewChange = { actions.setFileListView(!it) }, searchMode = searchMode,
                            showSearch = showSearch,
                            ocrQuery = ocrQuery,
                            onSearchModeChange = { mode ->
                                if (searchMode != mode) {
                                    clearSelection()
                                    searchMode = mode
                                    detailVersion = null
                                    detailCloudId = null
                                    closeGallery()
                                }
                            },
                            onOcrQueryChange = { query ->
                                if (ocrQuery != query) {
                                    clearSelection()
                                    ocrQuery = query
                                }
                            },
                            sourceFilter = sourceFilter, showSourceFilter = cloudFiles.enabled && pinnedCategory == null,
                            onSourceFilterChange = switchLocation,
                            onClearConditions = clearConditions,
                            folderView = browsingFolders, onFolderViewChange = changeFolderView,
                            folderOrder = folderOrder.takeIf { showFolders },
                            onFolderOrderChange = { folderOrder = it },
                            onStartSelection = if (selectable.isNotEmpty() && !selectionMode) {
                                { startSelection = true }
                            } else null,
                        )
                        if (searchMode == FileSearchMode.FILES && sourceFilter == GallerySourceFilter.CLOUD &&
                            cloudFiles.mayReadCatalog && cloudOwner != null && cloudNamespace != null && batch?.running != true
                        ) {
                            val upload = LocalCloudManualUpload.current?.stateFor(
                                CloudManualUploadOwner(cloudOwner, cloudNamespace),
                            )
                            CloudManualUploadNotice(upload)
                        }
                        if (state.access == MediaAccess.PARTIAL &&
                            (searchMode == FileSearchMode.OCR || sourceFilter != GallerySourceFilter.CLOUD)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("허용한 기기 파일만 표시합니다.", Modifier.weight(1f), color = Muted,
                                    style = MaterialTheme.typography.bodySmall)
                                TextAction(if (onOpenPermissionSettings == null) "접근 변경" else "앱 권한 설정",
                                    onOpenPermissionSettings ?: requestAccess)
                            }
                        }
                        if (cloudFiles.enabled && searchMode == FileSearchMode.FILES) {
                            if (cloudFiles.accountUid != null && sourceFilter != GallerySourceFilter.DEVICE &&
                                cloudFiles.matchTotal > 0) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    val progress = when {
                                        cloudFiles.matchChecking -> "기기·클라우드 원본 대조 중"
                                        cloudFiles.matchFailed -> "원본 비교 중 문제가 발생했습니다"
                                        else -> "백업 원본 비교"
                                    }
                                    Text("$progress · ${cloudFiles.matchChecked}/${cloudFiles.matchTotal}",
                                        Modifier.weight(1f),
                                        color = Muted, style = MaterialTheme.typography.bodySmall)
                                    if (cloudFiles.online && cloudFiles.catalogIssue == null && cloudFiles.matchFailed &&
                                        !cloudFiles.matchChecking) {
                                        TextAction("다시 비교", cloudFiles.matchNext)
                                    }
                                }
                            }
                        }
                    }
                },
            ) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val screenWidth = maxWidth
                    val availableBodyHeight = maxHeight
                    val screenFontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
                    // On a short landscape display a stacked OCR panel can leave only the
                    // section heading visible, with the first matching photo off screen.
                    val shortBody = LocalConfiguration.current.screenHeightDp < 520
                    val ocrSidebar = showOcrIndex && wide &&
                        screenWidth >= (if (shortBody) 600.dp else 900.dp) * screenFontScale
                    val sidebarWidth = (screenWidth * .28f).coerceIn(240.dp, 320.dp)
                    val useSideDetail = !ocrSidebar && wide && screenWidth >= 840.dp && maxHeight >= 420.dp
                    val sideDetail = useSideDetail && detail != null
                    val detailWidth = (screenWidth * .32f).coerceIn(280.dp, 360.dp)
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (ocrSidebar) {
                            Box(Modifier.width(sidebarWidth).fillMaxHeight().verticalScroll(rememberScrollState())) {
                                PhotoOcrIndexPanel(state, ocr?.summary, actions.startOcr, actions.pauseOcr,
                                    actions.resumeOcr, requestAccess)
                            }
                        }
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            if (showOcrIndex && !ocrSidebar) {
                                val panelHeight = minOf(
                                    240.dp,
                                    maxOf(84.dp, availableBodyHeight * .42f),
                                    availableBodyHeight * .60f,
                                )
                                Box(
                                    Modifier.fillMaxWidth().heightIn(max = panelHeight)
                                        .verticalScroll(rememberScrollState()),
                                ) {
                                    PhotoOcrIndexPanel(
                                        state, ocr?.summary, actions.startOcr, actions.pauseOcr,
                                        actions.resumeOcr, requestAccess,
                                    )
                                }
                            }
                            if (pendingCloudSource || (cloudFiles.canOpenCatalog && cloudFiles.loading &&
                                searchMode == FileSearchMode.FILES && sourceFilter == GallerySourceFilter.ALL)) {
                                CloudCatalogLoading(Modifier.fillMaxWidth(), compact = true)
                            }
                            when {
                                useUnified -> {
                                    when {
                                        sourceFilter == GallerySourceFilter.CLOUD && !cloudFiles.canOpenCatalog &&
                                            !cloudFiles.checkingCatalogAccess ->
                                            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                                EmptyState("클라우드 구독이 필요합니다",
                                                    "구독하면 보관한 사진과 동영상을 볼 수 있습니다.",
                                                    action = {
                                                        ActionButton("클라우드 요금제 보기", openCloudPlans, Modifier.fillMaxWidth(), filled = true)
                                                        ActionButton("기기 파일 보기", { changeSource(GallerySourceFilter.DEVICE) }, Modifier.fillMaxWidth())
                                                    })
                                            }
                                        galleryFiltered.isEmpty() && sourceFilter == GallerySourceFilter.CLOUD && cloudFiles.loading ->
                                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                                CloudCatalogLoading(Modifier.padding(16.dp))
                                            }
                                        galleryFiltered.isEmpty() && sourceFilter == GallerySourceFilter.CLOUD &&
                                            cloudSourceIssue != null ->
                                            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                                EmptyState("클라우드 파일을 표시할 수 없습니다",
                                                    "기기 파일은 계속 열 수 있습니다.", action = {
                                                        if (restrictedCloud) {
                                                            ActionButton("계정 확인", openCloud, Modifier.fillMaxWidth(), filled = true)
                                                        } else {
                                                            ActionButton("클라우드 다시 시도", cloudFiles.retry, Modifier.fillMaxWidth(), filled = true)
                                                        }
                                                        ActionButton("기기 파일 보기", { changeSource(GallerySourceFilter.DEVICE) }, Modifier.fillMaxWidth())
                                                    })
                                            }
                                        sourceFilter == GallerySourceFilter.CLOUD && !cloudFiles.mayReadCatalog ->
                                            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                                EmptyState("클라우드 보관함을 이용할 수 없습니다",
                                                    "클라우드 탭에서 이용 가능 여부를 확인할 수 있습니다.", action = {
                                                        ActionButton("클라우드 탭 열기", openCloud, Modifier.fillMaxWidth(), filled = true)
                                                        ActionButton("기기 파일 보기", { changeSource(GallerySourceFilter.DEVICE) }, Modifier.fillMaxWidth())
                                                    })
                                            }
                                        sourceFilter == GallerySourceFilter.CLOUD && cloudFiles.snapshot == null ->
                                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                                CloudCatalogLoading(Modifier.padding(16.dp))
                                            }
                                        sourceFilter == GallerySourceFilter.CLOUD && cloudFiles.snapshot?.originals?.isEmpty() == true ->
                                            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                                EmptyState("아직 클라우드에 보관한 파일이 없습니다",
                                                    "보관한 사진과 동영상이 여기에 표시됩니다.", action = {
                                                        ActionButton("기기 파일 보기", { changeSource(GallerySourceFilter.DEVICE) })
                                                    })
                                            }
                                        galleryFiltered.isEmpty() && sourceFilter == GallerySourceFilter.ALL && deviceCatalogPending ->
                                            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                                EmptyState("미디어를 불러오고 있습니다", "현재 접근 권한으로 파일을 확인하고 있습니다.")
                                            }
                                        galleryFiltered.isEmpty() && sourceFilter == GallerySourceFilter.ALL && state.catalogError != null ->
                                            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                                EmptyState("기기 파일을 불러오지 못했습니다", state.catalogError,
                                                    action = { ActionButton("기기 파일 다시 시도", actions.refresh, filled = true) })
                                            }
                                        galleryFiltered.isEmpty() && sourceFilter == GallerySourceFilter.ALL && state.access == MediaAccess.NONE ->
                                            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                                EmptyState("미디어 접근이 필요합니다", "조건에 맞는 클라우드 파일은 없습니다.",
                                                    action = { ActionButton(accessLabel, openAccess, filled = true) })
                                            }
                                        galleryFiltered.isEmpty() ->
                                            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                                EmptyState("조건에 맞는 파일이 없습니다",
                                                    "클라우드와 기기 저장 위치 또는 필터를 확인해 주세요.",
                                                    action = clearEmptyResultsAction,
                                                    scene = GalliScene.SEARCH)
                                            }
                                        else -> {
                                            val tabletGrid = wide && screenWidth >= 720.dp
                                            val availableGridWidth = if (sideDetail)
                                                screenWidth - detailWidth - 14.dp
                                            else if (ocrSidebar) screenWidth - sidebarWidth - 14.dp
                                            else screenWidth
                                            Column(Modifier.weight(1f).fillMaxWidth()) {
                                                if (cloudFiles.loading && sourceFilter == GallerySourceFilter.CLOUD) {
                                                    CloudCatalogLoading(Modifier.fillMaxWidth(), compact = true)
                                                }
                                                if (sourceFilter == GallerySourceFilter.CLOUD && !cloudFiles.online &&
                                                    cloudFiles.cachedCatalog) {
                                                    Text(
                                                        "오프라인 · 이전에 불러온 파일 정보만 표시합니다. 클라우드 원본 감상에는 인터넷 연결이 필요합니다.",
                                                        color = Muted, style = MaterialTheme.typography.bodySmall,
                                                    )
                                                } else if (showThumbnailConsentAction) {
                                                    TextAction("모바일 데이터로 썸네일 보기", { thumbnailConsentRequested = true })
                                                }
                                                if (sourceFilter == GallerySourceFilter.ALL) {
                                                    when {
                                                        state.access == MediaAccess.NONE -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                            Text("클라우드 파일만 표시됩니다.", Modifier.weight(1f),
                                                                color = Muted, style = MaterialTheme.typography.bodySmall)
                                                            TextAction(accessLabel, openAccess)
                                                        }
                                                        state.catalogError != null -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                            Text("기기 파일 목록을 불러오지 못했습니다.", Modifier.weight(1f),
                                                                color = Muted, style = MaterialTheme.typography.bodySmall)
                                                            TextAction("기기 다시 시도", actions.refresh)
                                                        }
                                                        deviceCatalogPending -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                                    }
                                                }
                                                if (gridView && state.fileGridColumns != null) {
                                                    val applied = resolvedFileGridColumns(state.fileGridColumns,
                                                        availableGridWidth, screenFontScale, tabletGrid)
                                                    Text("한 줄 ${applied}개 표시 · 설정 ${state.fileGridColumns}개",
                                                        color = Muted, style = MaterialTheme.typography.bodySmall)
                                                }
                                                UnifiedFilesList(
                                                    entries = visibleGallery, filter = filesFilter, source = sourceFilter,
                                                    gridView = gridView, wide = wide, availableWidth = availableGridWidth,
                                                    gridState = gridState, selected = state.selected,
                                                    selectionMode = selectionMode,
                                                    toggleDevice = actions.toggleSelection,
                                                    openEntry = selectGalleryEntry,
                                                    backup = cloudFiles.backup, accountUid = cloudFiles.accountUid,
                                                    autoLoadThumbnails = autoLoadThumbnails,
                                                    modifier = Modifier.weight(1f),
                                                    gridColumns = state.fileGridColumns,
                                                    dragSelectionSession = dragSelectionSession,
                                                    addSelected = actions.addSelected,
                                                    sectionSelection = sectionSelection,
                                                    fullSections = gallerySections,
                                                    hasMore = visibleGallery.size < orderedGallery.size,
                                                    loadNextPage = { visiblePages++ },
                                                )
                                            }
                                        }
                                    }
                                }
                                state.access == MediaAccess.NONE -> Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                    EmptyState("미디어 접근이 필요합니다", "허용한 파일만 이곳에 표시됩니다.", action = {
                                        ActionButton(accessLabel, openAccess, filled = true)
                                    })
                                }
                                state.catalogError != null -> Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                    EmptyState("파일을 불러오지 못했습니다", state.catalogError, Icons.Outlined.Info, action = { ActionButton("다시 시도", actions.refresh, filled = true) })
                                }
                                deviceCatalogPending && filtered.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                    EmptyState("미디어를 불러오고 있습니다", "현재 접근 권한으로 파일을 확인하고 있습니다.")
                                }
                                ocr?.failed == true ->
                                    Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                        EmptyState("사진 속 글자를 불러오지 못했습니다", "다시 시도해 주세요.",
                                            action = { ActionButton("다시 시도", actions.refresh, filled = true) })
                                    }
                                resultsPending ->
                                    Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                        EmptyState("검색 결과를 확인하는 중입니다", "현재 적용한 조건으로 기기 파일을 살펴보고 있습니다.")
                                    }
                                showFolders && folders.isEmpty() ->
                                    Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                        EmptyState("표시할 기기 폴더가 없습니다",
                                            "접근이 허용되고 현재 조건에 맞는 사진과 동영상만 폴더별로 표시합니다.",
                                            action = clearEmptyResultsAction)
                                    }
                                showFolders -> FileFolderBrowser(
                                    folders, gridView, folderGrid, { openFolder(it) }, Modifier.weight(1f), state.protectedFolders,
                                )
                                searchMode == FileSearchMode.OCR && ocrQuery.isBlank() && pinnedCategory == null ->
                                    Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                        EmptyState("검색어를 입력해 주세요",
                                            "사진 속 글자 모드입니다. 분석을 마친 사진에서 한국어·영문 단어를 검색합니다.",
                                            scene = GalliScene.SEARCH)
                                    }
                                filtered.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                                    if (searchMode == FileSearchMode.OCR) {
                                        EmptyState("일치하는 사진 속 글자가 없습니다",
                                            "현재 접근 가능하고 글자 분석을 마친 사진만 검색했습니다. 미분석·권한 제외·인식 실패 사진은 결과에 포함되지 않습니다.",
                                            scene = GalliScene.SEARCH)
                                    } else {
                                        EmptyState("조건에 맞는 파일이 없습니다",
                                            if (state.access == MediaAccess.PARTIAL) "허용한 파일에서 현재 조건으로 검색했습니다."
                                            else "접근 범위와 필터 조건을 확인해 주세요.",
                                            action = clearEmptyResultsAction,
                                            scene = GalliScene.SEARCH)
                                    }
                                }
                                else -> {
                                    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
                                    val tabletGrid = wide && screenWidth >= 720.dp
                                    val availableGridWidth = if (sideDetail)
                                        screenWidth - detailWidth - 14.dp
                                    else if (ocrSidebar) screenWidth - sidebarWidth - 14.dp
                                    else screenWidth
                                    DeviceFilesList(
                                        gridView = gridView,
                                        requestedColumns = state.fileGridColumns,
                                        availableGridWidth = availableGridWidth,
                                        fontScale = fontScale,
                                        tabletGrid = tabletGrid,
                                        gridState = gridState,
                                        visibleDeviceItems = visibleDeviceItems,
                                        filtered = filtered,
                                        fileSections = fileSections,
                                        activeFilter = activeFilter,
                                        actions = actions,
                                        selectedUris = state.selected,
                                        selectionMode = selectionMode,
                                        sectionSelection = sectionSelection,
                                        dragSelectionSession = dragSelectionSession,
                                        backedUpDeviceUris = backedUpDeviceUris,
                                        showOcrText = searchMode == FileSearchMode.OCR,
                                        ocrRows = ocrRows,
                                        ocrQuery = ocrQuery,
                                        onOpen = openDevicePreview,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                        if (sideDetail && detail != null) {
                            val shape = RoundedCornerShape(GalliUiMetrics.cardCorner)
                            Column(Modifier.width(detailWidth).fillMaxHeight().clip(shape)
                                .background(MaterialTheme.colorScheme.surface).border(1.dp, Line, shape)
                                .semantics { contentDescription = "파일 상세 패널" }) {
                                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("파일 정보", style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.weight(1f).semantics { heading() })
                                    IconAction("파일 상세 닫기", Icons.Outlined.Close) { detailVersion = null }
                                }
                                MediaDetail(detail, open, { actions.setProtected(detail, it) },
                                    Modifier.weight(1f), detail.hasFolderProtection(state.protectedFolders),
                                    ocrText = if (searchMode == FileSearchMode.OCR)
                                        ocrRows[detail.uri]?.recognizedText else null,
                                    ocrQuery = ocrQuery,
                                    cloudBackup = cloudFiles.backup,
                                    accountUid = cloudFiles.accountUid,
                                    cloudVerified = detailVerified,
                                    cloudDetailAccess = cloudFiles.detailAccess,
                                    cloudAccountEmail = cloudFiles.accountEmail,
                                    cloudNotice = cloudFiles.detailNotice,
                                    onKeepOnlyCloud = keepOnlyCloudAction(detail),
                                    onPreviewInGallery = openDevicePreview,
                                    onRequestCloud = {
                                        onCloudAccessFromDetail(detail)
                                    })
                            }
                        }
                    }
                    if (!useSideDetail && detail != null) MediaDetailDialog(
                        detail, { detailVersion = null }, open,
                        { actions.setProtected(detail, it) }, detail.hasFolderProtection(state.protectedFolders),
                        ocrText = if (searchMode == FileSearchMode.OCR)
                            ocrRows[detail.uri]?.recognizedText else null,
                        ocrQuery = ocrQuery,
                        cloudBackup = cloudFiles.backup,
                        accountUid = cloudFiles.accountUid,
                        cloudVerified = detailVerified,
                        cloudDetailAccess = cloudFiles.detailAccess,
                        cloudAccountEmail = cloudFiles.accountEmail,
                        cloudNotice = cloudFiles.detailNotice,
                        onKeepOnlyCloud = keepOnlyCloudAction(detail),
                        onPreviewInGallery = openDevicePreview,
                        onRequestCloud = {
                            onCloudAccessFromDetail(detail)
                        },
                    )
                }
            }

            if (!selectionMode && !resultsPending && receipt == null &&
                ((useUnified && visibleGallery.isNotEmpty()) || (!useUnified && filtered.isNotEmpty()))) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        if (useUnified) FilesFooterSummary(
                            "표시 ${visibleGallery.size}/${orderedGallery.size}개",
                            visibleDeviceItems,
                            if (sourceFilter == GallerySourceFilter.CLOUD) 0 else visibleGallery.size - visibleDeviceItems.size,
                            selectable,
                            actions.selectAll,
                        ) else {
                            val count = String.format(java.util.Locale.KOREA, "%,d", filtered.size)
                            FilesFooterSummary(
                                "총 ${count}개 · ${bytesLabel(FolderStoragePolicy.sumSizes(filtered))}",
                                visibleDeviceItems, 0, selectable,
                                actions.selectAll,
                            )
                        }
                    }
                    if (!browsingFolders && searchMode == FileSearchMode.FILES &&
                        sourceFilter != GallerySourceFilter.CLOUD && visibleDeviceItems.isNotEmpty()) {
                        IconAction("기기 폴더 보기", Icons.Outlined.Folder) { changeFolderView(true) }
                    }
                }
            }
            if (verifiedSelected > 0 && selected.isNotEmpty()) {
                Text("선택한 기기 파일 중 ${verifiedSelected}개는 서버의 검증된 백업 기록과 내용이 일치합니다. " +
                    "미리보기의 ‘클라우드 원본 열기’로 확인한 뒤 Android 확인창에서 기기 사본을 정리해 주세요.",
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            if (selectionMode && selected.isEmpty()) {
                Row(Modifier.fillMaxWidth().galliCardSurface(Panel).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("선택할 파일을 눌러 주세요.", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextAction("선택 닫기", clearSelection)
                }
            }
            val currentReceipt = receipt
            if (currentReceipt != null && cart != null && cart.files.isNotEmpty()) {
                CartNotice(currentReceipt, cart, state, onClose = { receipt = null }) {
                    receipt = null
                    clearSelection()
                    onOpenCart()
                }
            } else if (selected.isNotEmpty() && cart != null && !busyUploading) {
                TextAction("이번 목록에 담기", {
                    val added = cart.add(selected)
                    val allAdded = added == selected.size
                    if (allAdded) clearSelection()
                    receipt = CartReceipt(added, selected.size, if (allAdded) emptySet() else state.selected)
                }, Modifier.fillMaxWidth())
            }
            SelectionBar(
                selected, clearSelection, { trash(selected) }, clearOnSearchChange = true,
                uploadToCloud = openBatch.takeIf { cloudFiles.enabled && sourceFilter != GallerySourceFilter.CLOUD },
                cloudUploadEnabled = !busyUploading && cloudFiles.detailAccess != DetailCloudAccess.CHECKING,
            )
        }
    }
    Box(Modifier.fillMaxSize()) {
        if (selectedGalleryKey != null) {
            MediaGalleryViewer(
                entries = viewerEntries,
                selectedKey = selectedGalleryKey,
                backup = cloudFiles.backup.takeIf { cloudFiles.mayReadCatalog && !restrictedCloud },
                accountUid = cloudFiles.accountUid.takeIf { cloudFiles.mayReadCatalog && !restrictedCloud },
                onDismiss = closeGallery,
                onShowDetails = { entry ->
                    if (entry.cloud != null && (sourceFilter == GallerySourceFilter.CLOUD || entry.device == null)) {
                        detailCloudId = entry.cloud.uploadId
                    } else {
                        galleryLocalDetails = entry.device?.detailVersion()
                    }
                },
                offline = !cloudFiles.online,
                autoLoadCloudThumbnails = autoLoadThumbnails,
                preloadCloudOriginals = cloudFiles.unmetered,
                mediaActive = detailCloud == null && galleryLocalDetails == null,
                onCurrentEntryChange = selectGalleryEntry,
            )
        } else if (galleryWaitingForCatalog) {
            BackHandler(onBack = closeGallery)
            GalliPickTheme(AppThemeMode.DARK) {
                Surface(Modifier.fillMaxSize(), color = AppBackground) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        IconAction("뒤로", Icons.AutoMirrored.Outlined.ArrowBack, onClick = closeGallery)
                        Column(
                            Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator()
                            Text("기기 파일을 확인하는 중입니다.")
                        }
                    }
                }
            }
        } else {
            listStateHolder.SaveableStateProvider("files-list", listContent)
        }
        batchSelection?.let { originals ->
            val backup = cloudFiles.backup
            val remainsSelected = SelectionPolicy.retain(originals, selected).size == originals.size
            val canStart = !busyUploading && remainsSelected && uploadOwner != null && backup != null &&
                cloudFiles.detailAccess == DetailCloudAccess.READY
            BatchCloudUploadConfirmation(
                originals.size, canStart, cloudFiles.online,
                accountLabel = cloudFiles.accountEmail ?: "현재 로그인한 Google 계정",
                totalBytes = duplicateBytes(originals),
                remainingBytes = uploadOwner?.let { backup?.accessFor(it.uid)?.lastKnownRemainingBytes },
                metered = !cloudFiles.unmetered,
                onCancel = { batchSelection = null },
                onStart = {
                    if (canStart && uploader.startBatch(uploadOwner, originals) { item, onProgress, onPhase ->
                            if (backup.accessFor(uploadOwner.uid)?.namespace != uploadOwner.namespace) {
                                CloudBackupResult.ACCOUNT_CHANGED
                            } else {
                                backup.upload(item, uploadOwner.uid, onProgress = onProgress, onPhase = onPhase)
                            }
                        }
                    ) {
                        batchSelection = null
                        clearSelection()
                    }
                },
            )
        }
        if (showFilter) FilterDialog(activeFilter, visibleItems, {
            updateFilter(MediaFilterActions.sort(it, it.sortField, it.sortDirection)); showFilter = false
        }, { showFilter = false }, cloudItems = if (searchMode == FileSearchMode.FILES) cloudFiles.snapshot?.originals.orEmpty() else emptyList(),
            sourceFilter = sourceFilter.takeIf { cloudFiles.enabled && searchMode == FileSearchMode.FILES && pinnedCategory == null },
            onSourceFilterChange = changeSource, searchMode = searchMode, presets = state.presets,
            onRequestCloudSubscription = if (cloudFiles.canOpenCatalog) null else {
                {
                    showFilter = false
                    switchLocation(GallerySourceFilter.CLOUD)
                }
            })
        if (showSave) SavePresetDialog({ name ->
            val current = openedFolder?.takeIf { browsingFolders && it.volume.isNotBlank() }
            when {
                current != null -> actions.savePresetForFilter(name, filesFilter.copy(
                    folder = current.path.ifEmpty { "/" }, volume = current.volume, deviceOnly = true,
                ))
                useLibraryFilter || temporaryScope -> actions.savePresetForFilter(name, filesFilter)
                else -> actions.savePreset(name)
            }
            showSave = false
        }, { showSave = false })
        detailCloud?.let { original ->
            CloudFileDetailDialog(
                original = original, uid = cloudFiles.accountUid, backup = cloudFiles.backup,
                offline = !cloudFiles.online, onDismiss = { detailCloudId = null },
            )
        }
        if (showGallery) {
            galleryLocalDetails?.let { version ->
                visibleItems.find { it.matchesDetailVersion(version) }
            }?.let { item ->
                MediaDetailDialog(
                    item, { galleryLocalDetails = null }, open,
                    { actions.setProtected(item, it) }, item.hasFolderProtection(state.protectedFolders),
                    ocrText = if (searchMode == FileSearchMode.OCR) ocrRows[item.uri]?.recognizedText else null,
                    ocrQuery = ocrQuery,
                    cloudBackup = cloudFiles.backup,
                    accountUid = cloudOwner,
                    cloudVerified = item.uri in backedUpDeviceUris,
                    cloudDetailAccess = cloudFiles.detailAccess,
                    cloudAccountEmail = cloudFiles.accountEmail,
                    cloudNotice = cloudFiles.detailNotice,
                    onKeepOnlyCloud = keepOnlyCloudAction(item),
                    onRequestCloud = { closeGallery(); onCloudAccessFromDetail(item) },
                    onPreviewInGallery = { galleryLocalDetails = null },
                )
            }
        }
        if (needsMeteredThumbnailConsent &&
            (thumbnailConsentRequested ||
                (thumbnailConsent == MeteredThumbnailConsent.UNASKED && !cloudFiles.matchFailed)) &&
            !showFilter && !showSave && !selectionMode && batchSelection == null &&
            detail == null && detailCloud == null && !showGallery) {
            MeteredThumbnailConsentDialog(
                allow = {
                    thumbnailConsentRequested = false
                    thumbnailConsent = MeteredThumbnailConsent.ALLOWED
                },
                dismiss = {
                    thumbnailConsentRequested = false
                    thumbnailConsent = MeteredThumbnailConsent.DECLINED
                },
            )
        }
        cloudFiles.accountUid?.let { uid ->
            key(uid) {
                var catalogErrorAcknowledged by rememberSaveable { mutableStateOf(false) }
                val issue = subscriptionCatalogIssue
                if (cloudFiles.enabled && issue != null && !cloudFiles.loading && !catalogErrorAcknowledged &&
                    searchMode == FileSearchMode.FILES && sourceFilter != GallerySourceFilter.DEVICE &&
                    !showFilter && !showSave && !selectionMode && detail == null &&
                    detailCloud == null && !showGallery) {
                    FileCloudCatalogErrorDialog(
                        issue = issue,
                        dismiss = { catalogErrorAcknowledged = true },
                        confirm = {
                            catalogErrorAcknowledged = true
                            if (issue.blocksCachedCatalog) openCloud() else cloudFiles.retry()
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategorySearchSummary(
    category: SmartCategory?, filter: MediaFilter, total: Int?, excluded: Int,
    onBack: () -> Unit, removeCategory: () -> Unit,
) {
    val unit = if (category == SmartCategory.MESSENGER || filter.kind != MediaKind.PHOTO) "개" else "장"
    val scope = remember(filter) {
        listOfNotNull(
            filter.fromDateMs?.let { dateLabel(it).substringBefore(" ") +
                (filter.toDateMs?.let { end -> " – " + dateLabel(end).substringBefore(" ") } ?: " 이후") },
            if (filter.category == CleanupCategory.SCREENSHOT) "스크린샷" else null,
        ).joinToString(" · ")
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically) {
        IconAction("생활 자료 분류로 돌아가기", Icons.AutoMirrored.Outlined.ArrowBack, onClick = onBack)
        if (category != null) {
            InputChip(
                selected = true, onClick = removeCategory,
                label = { Text(category.shortTitle) },
                trailingIcon = { GalliIcon(Icons.Outlined.Close, null, Modifier.size(18.dp)) },
                modifier = Modifier.semantics { contentDescription = "${category.shortTitle} 분류 해제" },
            )
        }
        if (total != null) Text("전체 $total$unit", style = MaterialTheme.typography.titleMedium)
        if (excluded > 0 && total != null) {
            Text("보호·즐겨찾기 $excluded$unit 제외", color = Primary, style = MaterialTheme.typography.bodyMedium)
        }
        if (scope.isNotEmpty()) Text(scope, color = Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun List<GalleryEntry>.needsRemoteThumbnails(uid: String, backup: CloudBackup): Boolean {
    val namespace = backup.accessFor(uid)?.namespace ?: return false
    val videoSession = CloudVideoThumbnailStore.session.value?.takeIf { it.uid == uid && it.namespace == namespace }
    return any { entry ->
        val original = entry.cloud
        entry.device == null && original != null && when {
            cloudPhotoSupportsThumbnail(original) -> CloudPhotoThumbnailStore.peek(uid, original) == null
            original.mimeType.startsWith("video/") && backup.canStreamVideo(original, uid) ->
                videoSession?.let { CloudVideoThumbnailStore.peek(it, original) } == null
            else -> false
        }
    }
}

@Composable
private fun MeteredThumbnailConsentDialog(allow: () -> Unit, dismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = AppSurface,
        title = { Text("모바일 데이터로 클라우드 썸네일을 볼까요?", style = MaterialTheme.typography.titleSmall) },
        text = {
            Text("허용하면 앱을 사용하는 동안 모바일 데이터로 클라우드에만 있는 사진과 동영상의 썸네일을 불러옵니다.",
                color = Muted, style = MaterialTheme.typography.bodyMedium)
        },
        confirmButton = { ActionButton("허용", allow, tone = GalliTone.Caution) },
        dismissButton = { TextAction("나중에", dismiss) },
    )
}

@Composable
private fun CloudCatalogLoading(modifier: Modifier, compact: Boolean = false) {
    Row(
        modifier.testTag("cloud-catalog-loading").padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            Modifier.size(if (compact) 20.dp else 28.dp),
            color = Primary,
            strokeWidth = 2.dp,
        )
        Text("클라우드 파일을 불러오는 중", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun FileCloudCatalogErrorDialog(issue: CloudCatalogIssue, dismiss: () -> Unit, confirm: () -> Unit) {
    val reason = when (issue) {
        CloudCatalogIssue.CONNECTION -> "인터넷 연결을 확인해 주세요."
        CloudCatalogIssue.TIMEOUT -> "클라우드 서버 응답 시간이 초과되었습니다."
        CloudCatalogIssue.TEMPORARY_FAILURE -> "잠시 후 다시 시도해 주세요."
        CloudCatalogIssue.AUTH_REQUIRED -> "Google 계정을 다시 확인해 주세요."
        CloudCatalogIssue.ACCOUNT_RESTRICTED -> "Google 계정의 클라우드 보관함 접근 권한을 확인해 주세요."
    }
    AlertDialog(
        onDismissRequest = dismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = AppSurface,
        title = { Text("클라우드 파일을 불러오지 못했습니다", style = MaterialTheme.typography.titleSmall) },
        text = { Text(reason, color = Muted, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = { TextAction(if (issue.blocksCachedCatalog) "계정 확인" else "다시 시도", confirm) },
        dismissButton = { TextAction("닫기", dismiss) },
    )
}

internal fun MediaItem.detailVersion(): Triple<String, String, String> = Triple(uri, fingerprint, volumeVersion)

private fun MediaItem.matchesDetailVersion(version: Triple<String, String, String>): Boolean =
    uri == version.first && fingerprint == version.second && volumeVersion == version.third

@Composable
internal fun SavePresetDialog(save: (String) -> Unit, dismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = dismiss, shape = MaterialTheme.shapes.extraLarge, containerColor = AppSurface,
        titleContentColor = Ink, textContentColor = Muted, title = { Text("현재 필터 저장") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("검색어, 조건, 정렬을 함께 저장합니다.")
            OutlinedTextField(name, { name = it.take(40) }, label = { Text("필터 이름") }, singleLine = true, shape = MaterialTheme.shapes.small)
        }
    }, confirmButton = { ActionButton("저장", { save(name.trim()) }, enabled = name.isNotBlank(), filled = true) }, dismissButton = { TextAction("취소", dismiss) })
}
