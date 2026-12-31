package com.hebi.gallipick.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.R
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.ReviewUpdate
import com.hebi.gallipick.domain.SmartCategory
import com.hebi.gallipick.AppSettings
import com.hebi.gallipick.domain.summarizePicks
import com.hebi.gallipick.domain.isSingleReview
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.update.PlayUpdateNotice
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val AppSubscreenSaver = listSaver<AppSubscreen, String>(
    save = { it.save() },
    restore = ::restoreAppSubscreen,
)

internal enum class Destination(val title: String, val icon: ImageVector) {
    HOME("홈", Icons.Outlined.Home),
    CLEANUP("정리", Icons.Outlined.CleaningServices),
    FILES("파일", Icons.Outlined.Folder),
    CLOUD("보관", Icons.Outlined.Inventory2),
    SETTINGS("설정", Icons.Outlined.Settings),
}

internal fun visibleDestinations(cloudEnabled: Boolean = false): List<Destination> =
    Destination.entries.filter { it != Destination.CLOUD || cloudEnabled }

@Composable
internal fun AppViewport(
    modifier: Modifier = Modifier,
    systemBars: WindowInsets = WindowInsets.systemBars,
    displayCutout: WindowInsets = WindowInsets.displayCutout,
    content: @Composable BoxWithConstraintsScope.() -> Unit,
) {
    // Measure navigation breakpoints after insetting. Input screens handle the IME separately.
    BoxWithConstraints(
        modifier.fillMaxSize().windowInsetsPadding(systemBars.union(displayCutout)),
        content = content,
    )
}

@Composable
internal fun GalliPickApp(
    vm: AppViewModel,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onTrash: (List<MediaItem>) -> Unit,
    onOpenMedia: (MediaItem) -> Unit,
    onRestore: (List<MediaItem>) -> Unit = {},
    result: CleanupOperationResult? = null,
    onDismissResult: () -> Unit = {},
    cloudContent: (@Composable (CloudRoute, () -> Unit) -> Unit)? = null,
    cloudConnection: CloudAccountConnection? = null,
    homeBanner: (@Composable () -> Unit)? = null,
    adsPrivacyOptionsRequired: Boolean = false,
    onAdsPrivacyOptions: () -> Unit = {},
    refreshCloudAccessInAppUi: Boolean = true,
    adRemovalSalesEnabled: Boolean = false,
    adRemoval: AdRemovalStatus = AdRemovalStatus.NOT_PURCHASED,
    onBillingScreenVisible: (Boolean) -> Unit = {},
    adPreviewEnabled: Boolean = false,
    onConfirmExit: () -> Unit = {},
    mediaPermissionSettingsRequired: Boolean = false,
    rewardedAds: GalliAdsSession = GalliAdsSession(),
    cleanupApprovalPending: Boolean = false,
    canInterruptHome: () -> Boolean = { true },
    onKeepOnlyCloud: ((MediaItem, String, CloudBackupNamespace) -> Unit)? = null,
    onChangeAdvertisingAge: (() -> Unit)? = null,
) {
    val state by vm.ui.collectAsState()
    val recovery = CatalogRecovery(onRequestPermission, onOpenSettings.takeIf { mediaPermissionSettingsRequired }) {
        if (!vm.ui.value.loading) vm.refresh()
    }
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val cloudEnabled = cloudContent != null
    val destinations = remember(cloudEnabled) { visibleDestinations(cloudEnabled) }
    var selectedDestination by rememberSaveable { mutableStateOf(Destination.HOME) }
    var fileCategory by rememberSaveable { mutableStateOf<SmartCategory?>(null) }
    var categoryFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var openFilesDirectly by rememberSaveable { mutableStateOf(false) }
    var openFoldersDirectly by rememberSaveable { mutableStateOf(false) }
    var filesSearchVisible by rememberSaveable { mutableStateOf(false) }
    var openedFromCloudLibrary by rememberSaveable { mutableStateOf(false) }
    var cloudLibraryVisit by rememberSaveable { mutableIntStateOf(0) }
    var resumeFileDetailVersion by rememberSaveable { mutableStateOf<Triple<String, String, String>?>(null) }
    var billingOrigin by rememberSaveable { mutableStateOf<Destination?>(null) }
    val screenState = rememberSaveableStateHolder()
    val destination = if (selectedDestination in destinations) selectedDestination else Destination.HOME
    var cloudBillingVisible by remember { mutableStateOf(false) }
    var cloudOverviewVisible by remember { mutableStateOf(true) }
    val dedicatedBilling = destination == Destination.CLOUD && cloudBillingVisible
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun closeFilesSearch() {
        focusManager.clearFocus()
        keyboard?.hide()
        filesSearchVisible = false
    }
    val canOpenBilling = cloudEnabled && cloudConnection != null &&
        cloudConnection.session.available && cloudConnection.billing != null
    val showAdRemovalOffer = canOpenBilling && adRemovalSalesEnabled
    val showAdRemovalSettings = canOpenBilling && (adRemovalSalesEnabled || adRemoval == AdRemovalStatus.VERIFIED_AD_FREE)
    if (refreshCloudAccessInAppUi) RefreshProductionCloudBackupAccess(cloudConnection)
    val cloudFiles = rememberCloudFilesState(
        cloudConnection,
        active = destination == Destination.FILES,
        libraryVisit = cloudLibraryVisit,
        repository = vm.repository,
        deviceItems = if (state.loading || state.catalogError != null || state.access == MediaAccess.NONE)
            emptyList() else state.items,
    )
    val filesState = if (destination == Destination.FILES) {
        key(cloudFiles.accountUid) { rememberSaveableStateHolder() }
    } else null
    val meteredThumbnailConsent = rememberMeteredThumbnailConsent(cloudFiles.accountUid)
    var subscreen by rememberSaveable(stateSaver = AppSubscreenSaver) {
        mutableStateOf<AppSubscreen>(AppSubscreen.Main)
    }
    var videoFromHome by rememberSaveable { mutableStateOf(false) }
    var historyEntryId by rememberSaveable { mutableStateOf<String?>(null) }
    val picks = vm.picking
    var collection by rememberSaveable { mutableStateOf<MemoryCollection?>(null) }
    val reviewNavigation = rememberReviewInboxNavigation()
    val inbox = remember(state.items, state.access, state.catalogReady, state.loading, state.catalogError,
        state.reviewEntries, state.similarGroups, state.burstGroups, state.photoAnalysis.phase) {
        state.inboxGroups()
    }
    val toolExit = remember { ToolExitGuard() }
    fun closeSubscreen() = toolExit.request {
        val current = subscreen
        if (current is AppSubscreen.PhotoResults || current is AppSubscreen.Tool || current == AppSubscreen.StorageGoal ||
            current == AppSubscreen.LargeVideoReview) vm.clearSelection()
        if (current == AppSubscreen.PhotoAnalysis ||
            current == AppSubscreen.PhotoResults(PhotoReviewMode.SOFT_FOCUS)
        ) vm.rewardedAnalysis.close()
        subscreen = when {
            current == AppSubscreen.Picks -> {
                selectedDestination = Destination.HOME
                vm.clearSelection()
                AppSubscreen.Main
            }
            current == AppSubscreen.Tool(GalleryTool.SWIPE) && picks.fromInbox -> AppSubscreen.ReviewInbox
            else -> current.parent()
        }
    }
    fun navigate(destinationValue: Destination) = toolExit.request {
        vm.rewardedAnalysis.close()
        if (destination == Destination.FILES && destinationValue != Destination.FILES) closeFilesSearch()
        if (billingOrigin == Destination.FILES && destinationValue != Destination.FILES) {
            resumeFileDetailVersion = null
        }
        if ((destination == Destination.FILES && destinationValue != Destination.FILES) ||
            subscreen is AppSubscreen.PhotoResults || subscreen is AppSubscreen.PhotoCompare ||
            subscreen == AppSubscreen.ReviewInbox || subscreen is AppSubscreen.Tool || subscreen == AppSubscreen.StorageGoal ||
            subscreen == AppSubscreen.LargeVideoReview) {
            vm.clearSelection()
        }
        subscreen = AppSubscreen.Main
        billingOrigin = null
        openedFromCloudLibrary = false
        openFilesDirectly = false
        openFoldersDirectly = false
        fileCategory = null
        categoryFilter = null
        selectedDestination = destinationValue
    }
    fun returnToClassification() {
        navigate(Destination.CLEANUP)
        subscreen = AppSubscreen.Tool(GalleryTool.CLASSIFY)
    }
    fun openBilling(origin: Destination) {
        navigate(Destination.CLOUD)
        billingOrigin = origin
    }
    fun openTrash(origin: Destination) {
        if (subscreen is AppSubscreen.Trash) return
        navigate(origin)
        subscreen = AppSubscreen.Trash()
    }
    fun requestFileCloudAccess(item: MediaItem) {
        val connection = cloudConnection ?: return
        when (cloudFiles.detailAccess) {
            DetailCloudAccess.SIGN_IN -> activity?.let { scope.launch { connection.chooseAccount(it) } }
            DetailCloudAccess.PLAN_REQUIRED -> {
                openBilling(Destination.FILES)
                resumeFileDetailVersion = item.detailVersion()
            }
            DetailCloudAccess.CHECK_ACCESS -> navigate(Destination.CLOUD)
            else -> Unit
        }
    }
    fun openReviewInbox() {
        reviewNavigation.reset()
        vm.clearSelection()
        selectedDestination = Destination.CLEANUP
        subscreen = AppSubscreen.ReviewInbox
    }
    fun showGroup(id: String) {
        val group = inbox.firstOrNull { it.id == id }
        if (group == null) {
            vm.showMessage("사진이 바뀌어 목록을 다시 확인했어요.")
            subscreen = AppSubscreen.ReviewInbox
            return
        }
        vm.clearSelection()
        selectedDestination = Destination.CLEANUP
        if (group.isSingleReview) {
            subscreen = AppSubscreen.Tool(GalleryTool.SWIPE)
        } else {
            val mode = if (state.burstGroups.any { it.id == id }) PhotoReviewMode.BURST else PhotoReviewMode.SIMILAR
            subscreen = AppSubscreen.PhotoCompare(mode, id,
                if (picks.fromInbox) PhotoCompareSource.INBOX else PhotoCompareSource.RESULTS)
        }
    }
    fun startPick(ids: List<String>, fromInbox: Boolean) {
        val first = ids.firstOrNull() ?: return
        picks.start(ids, fromInbox)
        showGroup(first)
    }
    fun openHomePick(pick: HomeRecommendation) {
        val resume = pick.task == HomeTask.RESUME
        if (resume) reviewNavigation.reset(if (pick.deferred) ReviewFilter.DEFERRED else ReviewFilter.PENDING)
        startPick(pick.ids, resume)
    }
    fun openDeviceFolders() {
        navigate(Destination.FILES)
        openFoldersDirectly = true
    }
    fun openSwipe() {
        picks.start()
        vm.clearSelection()
        selectedDestination = Destination.CLEANUP
        subscreen = AppSubscreen.Tool(GalleryTool.SWIPE)
    }
    LaunchedEffect(picks.advance, picks.saving, state.catalogReady, state.loading, inbox) {
        val moveOn = picks.advance ?: return@LaunchedEffect
        if (picks.saving || !state.catalogReady || state.loading) return@LaunchedEffect
        picks.advance = null
        if (!moveOn) {
            closeSubscreen()
        } else {
            val eligible = if (picks.fromInbox) {
                reviewInboxGroupIds(inbox, state.reviewEntries, state.protectedFolders, reviewNavigation.filter).toSet()
            } else inbox.mapTo(hashSetOf()) { it.id }
            val next = picks.next(eligible)
            if (next != null) showGroup(next)
            else {
                collection = null
                subscreen = AppSubscreen.Picks
            }
        }
    }
    fun confirmInboxCandidates(only: Set<String>) {
        val candidates = vm.selectSavedReviewCandidates(only)
        if (candidates.isEmpty()) vm.showMessage("현재 유효한 정리 후보가 없습니다. 사진 상태를 확인해 주세요.")
        else onTrash(candidates)
    }
    fun openDuplicates() {
        vm.clearSelection()
        vm.prepareDuplicateReview()
        selectedDestination = Destination.CLEANUP
        subscreen = AppSubscreen.Duplicates
    }
    fun openFolderStorage() {
        selectedDestination = Destination.CLEANUP
        subscreen = AppSubscreen.FolderStorage
    }
    fun reviewStorageFiles(files: List<MediaItem>) {
        vm.clearSelection()
        vm.selectVisibleFiles(files)
        val verified = vm.selectedItemsForReview(files)
        if (verified.isEmpty() || verified.size != files.size) {
            vm.clearSelection()
            vm.showMessage("파일 상태가 변경됐습니다. 다시 확인해 주세요.")
        } else onTrash(verified)
    }
    fun openCleanupHistory(origin: Destination, entry: String? = null) {
        historyEntryId = entry
        selectedDestination = origin
        subscreen = AppSubscreen.CleanupHistory
    }
    fun openPhotoAnalysis() {
        selectedDestination = Destination.CLEANUP
        subscreen = AppSubscreen.PhotoAnalysis
    }
    fun reviewSimilarCandidates() {
        val candidates = vm.selectedSimilarCandidates()
        if (candidates.isEmpty()) vm.showMessage("이동할 사진을 직접 선택해 주세요.")
        else onTrash(candidates)
    }
    val inSoftFocusResults = subscreen.isSoftFocusReview()
    val rewardedAnalysis = rememberRewardedAnalysisAccess(
        activity = activity,
        connection = cloudConnection,
        ads = rewardedAds,
        session = vm.rewardedAnalysis,
        canOffer = destination == Destination.CLEANUP && subscreen == AppSubscreen.PhotoAnalysis &&
            result == null && !cleanupApprovalPending && state.selected.isEmpty() &&
            state.canOpenPhotoAnalysisResults && state.softFocusCandidates.isNotEmpty(),
        onOpenResults = {
            vm.prepareSimilarReview()
            subscreen = AppSubscreen.PhotoResults(PhotoReviewMode.SOFT_FOCUS)
        },
    )
    val visibleSubscreen = if (inSoftFocusResults && !rewardedAnalysis.canShowResults) {
        AppSubscreen.PhotoAnalysis
    } else subscreen
    LaunchedEffect(subscreen, visibleSubscreen) {
        if (subscreen != visibleSubscreen && !rewardedAnalysis.canShowResultsNow()) {
            vm.clearSelection()
            subscreen = visibleSubscreen
        }
    }
    val secondaryScreenVisible = subscreen != AppSubscreen.Main
    var filesGalleryVisible by remember { mutableStateOf(false) }
    val showFilesGallery = destination == Destination.FILES && !secondaryScreenVisible && filesGalleryVisible
    val focusedReview = subscreen is AppSubscreen.PhotoCompare || subscreen == AppSubscreen.Picks ||
        subscreen == AppSubscreen.Tool(GalleryTool.SWIPE) || subscreen == AppSubscreen.LargeVideoReview ||
        subscreen == AppSubscreen.ReviewInbox
    val mainTabVisible = !secondaryScreenVisible && !showFilesGallery && result == null &&
        (destination != Destination.CLOUD || (cloudOverviewVisible && !dedicatedBilling && billingOrigin == null))
    val storageConnection = cloudConnection.takeIf { cloudEnabled }
    val homeCloudStorage = key(storageConnection) { rememberHomeCloudStorage(storageConnection) }
    val homeVisible = destination == Destination.HOME && !secondaryScreenVisible
    val memories = rememberMemories(state, vm.memoryExperiment &&
        (homeVisible || (subscreen == AppSubscreen.Picks && collection != null)))
    // Only the video review screen writes the per-video notes outside AppUiState.
    val homeOverview = key(subscreen == AppSubscreen.LargeVideoReview) {
        rememberOverviewResult(state, active = homeVisible, project = ::HomeOverview)
    }
    RefreshPendingCloudStorage(storageConnection)
    val showAdPreviews = adPreviewEnabled && adRemoval == AdRemovalStatus.NOT_PURCHASED
    var openingAdPending by rememberSaveable { mutableStateOf(true) }
    var confirmCartExit by remember { mutableStateOf(false) }
    var exitConfirmationVisible by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(destination, mainTabVisible, adRemoval, showAdPreviews) {
        if (destination != Destination.HOME || !mainTabVisible || adRemoval == AdRemovalStatus.VERIFIED_AD_FREE) {
            openingAdPending = false
        }
        if (!showAdPreviews) exitConfirmationVisible = false
    }
    val showHomeAdFlow = showAdPreviews && mainTabVisible && destination == Destination.HOME
    fun canShowUpdate(current: AppUiState): Boolean =
        selectedDestination == Destination.HOME && subscreen == AppSubscreen.Main &&
            current.access != MediaAccess.NONE && current.catalogReady && !current.loading &&
            current.selected.isEmpty() && current.message == null && current.catalogError == null &&
            result == null && !cleanupApprovalPending && !exitConfirmationVisible &&
            !confirmCartExit && !(showHomeAdFlow && openingAdPending) && canInterruptHome()
    val canPresentUpdate = canShowUpdate(state)
    val canInterruptUpdate = { canShowUpdate(vm.ui.value) }

    BackHandler(enabled = !showFilesGallery &&
        (secondaryScreenVisible || destination != Destination.HOME || showHomeAdFlow || vm.galleryCart.files.isNotEmpty())) {
        when {
            secondaryScreenVisible -> closeSubscreen()
            destination == Destination.FILES && fileCategory != null -> returnToClassification()
            destination == Destination.FILES && filesSearchVisible -> closeFilesSearch()
            destination != Destination.HOME -> navigate(Destination.HOME)
            vm.galleryCart.files.isNotEmpty() -> confirmCartExit = true
            else -> exitConfirmationVisible = true
        }
    }
    val navigateFiles: (com.hebi.gallipick.domain.MediaFilter) -> Unit = {
        vm.setFilter(it)
        navigate(Destination.FILES)
        openFilesDirectly = true
    }
    Surface(Modifier.fillMaxSize(), color = AppBackground) {
        AppViewport {
            val wide = maxWidth >= 650.dp
            val navigationFontScale = LocalDensity.current.fontScale
            val compactBottomNavigation = cloudEnabled && maxWidth < 380.dp * navigationFontScale
            Column(Modifier.fillMaxSize()) {
                if (destination == Destination.FILES && !secondaryScreenVisible && !showFilesGallery) {
                    GalliFilesHeader(
                        loading = state.loading,
                        onRefresh = {
                            vm.refresh()
                            if (cloudFiles.mayReadCatalog) cloudFiles.retry()
                        },
                        searchVisible = filesSearchVisible,
                    ) {
                        if (filesSearchVisible) closeFilesSearch() else filesSearchVisible = true
                    }
                }
                AppScreenLayout(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    homeVisible = homeVisible,
                    homeLoading = state.loading,
                    previewHidden = state.homePreviewHidden,
                    togglePreview = if (state.access == MediaAccess.NONE) null else {
                        { vm.setHomePreviewHidden(!state.homePreviewHidden) }
                    },
                    screenState = screenState,
                    resetKey = Triple(destination, subscreen, state.filter),
                ) {
                    Column(Modifier.fillMaxSize()) {
                        val screenOwnsCatalogState = subscreen is AppSubscreen.Trash || subscreen == AppSubscreen.Duplicates ||
                            destination == Destination.FILES ||
                            ((destination == Destination.CLEANUP || destination == Destination.HOME) && !secondaryScreenVisible)
                        val toolOwnsStatus = subscreen is AppSubscreen.Tool || subscreen == AppSubscreen.StorageGoal ||
                            subscreen == AppSubscreen.LargeVideoReview
                        val showCatalogNotice = !screenOwnsCatalogState && destination != Destination.CLOUD && !toolOwnsStatus
                        if (showCatalogNotice && state.loading) LinearProgressIndicator(
                            Modifier.fillMaxWidth().height(3.dp),
                            color = Primary, trackColor = Panel,
                        )
                        val catalogError = state.catalogError
                        if (showCatalogNotice && catalogError != null) {
                            GalliInlineNotice(
                                message = catalogError,
                                actionLabel = "다시 시도",
                                onAction = vm::refresh,
                                icon = Icons.Outlined.ErrorOutline,
                            )
                        }
                        if (!dedicatedBilling && !showFilesGallery && state.message != null && state.message != catalogError) {
                            GalliInlineNotice(
                                message = state.message.orEmpty(),
                                actionLabel = "알림 닫기",
                                onAction = vm::dismissMessage,
                                icon = Icons.Outlined.Info,
                            )
                        }
                        val needsAccessHint = toolOwnsStatus && (subscreen as? AppSubscreen.Tool)?.tool !in
                            listOf(GalleryTool.RULES, GalleryTool.REPORT) && state.catalogAvailability == MediaCatalogAvailability.READY
                        if ((showCatalogNotice || needsAccessHint) && state.access == MediaAccess.PARTIAL) {
                            GalliInlineNotice(
                                message = "허용된 사진·동영상만 표시 중",
                                actionLabel = "접근 변경",
                                onAction = onRequestPermission,
                                icon = Icons.Outlined.PhotoLibrary,
                            )
                        }
                        Row(Modifier.weight(1f).fillMaxWidth()) {
                            if (wide && !dedicatedBilling && !showFilesGallery && !focusedReview) {
                                AppDestinationRail(destination, ::navigate, destinations = destinations)
                            }
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                when (val route = visibleSubscreen) {
                                    is AppSubscreen.Trash -> TrashScreen(
                                        state = state, onRestore = onRestore, onBack = ::closeSubscreen,
                                        onRequestPermission = onRequestPermission, onRetry = vm::refresh,
                                        onOpenPermissionSettings = onOpenSettings.takeIf { mediaPermissionSettingsRequired },
                                    )
                                    AppSubscreen.Duplicates -> Column(Modifier.fillMaxSize()) {
                                        Row(
                                            Modifier.fillMaxWidth().heightIn(min = GalliUiMetrics.touchTarget)
                                                .padding(horizontal = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            IconAction("정리로 돌아가기", Icons.Outlined.ArrowBack,
                                                onClick = ::closeSubscreen)
                                            Text("중복 정리", Modifier.semantics { heading() },
                                                style = MaterialTheme.typography.titleLarge)
                                        }
                                        Box(Modifier.weight(1f).fillMaxWidth()) {
                                            DuplicatesScreen(state, vm, onTrash, onOpenMedia, onRequestPermission,
                                                openPermissionSettings = onOpenSettings.takeIf { mediaPermissionSettingsRequired })
                                        }
                                    }
                                    is AppSubscreen.PhotoCompare -> {
                                        val comparison = rememberSaveableStateHolder()
                                        val reviewGroups = if (route.mode == PhotoReviewMode.BURST) state.burstGroups else state.similarGroups
                                        val group = inbox.firstOrNull { it.id == route.groupId && !it.isSingleReview }
                                        if (state.catalogAvailability != MediaCatalogAvailability.READY) {
                                            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                                                ToolHeader("사진 비교", ::closeSubscreen, "목록으로 돌아가기")
                                                CatalogNotice(state.catalogAvailability, recovery)
                                            }
                                        } else if (group == null) {
                                            PhotoResultsContent(
                                                route.mode, state,
                                                onBack = {
                                                    vm.clearSelection()
                                                    if (route.mode == PhotoReviewMode.SOFT_FOCUS) vm.rewardedAnalysis.close()
                                                    subscreen = if (route.source == PhotoCompareSource.INBOX) {
                                                        AppSubscreen.ReviewInbox
                                                    } else AppSubscreen.PhotoAnalysis
                                                },
                                                onCompare = { id ->
                                                    picks.start(listOf(id), route.source == PhotoCompareSource.INBOX)
                                                    subscreen = route.copy(groupId = id)
                                                },
                                                onOpenMedia = onOpenMedia,
                                                onReview = ::reviewSimilarCandidates,
                                            )
                                        } else comparison.SaveableStateProvider(picks.visit + ":" + route.groupId) {
                                            SimilarPhotoCompareScreen(
                                                group = group,
                                                groupIndex = if (route.groupId in picks.order) picks.position + 1 else reviewGroups.indexOf(group) + 1,
                                                groupCount = if (route.groupId in picks.order) picks.order.size else reviewGroups.size,
                                                entries = state.reviewEntries,
                                                onApplyReview = { choices, include, moveOn ->
                                                    vm.applyReview(listOf(ReviewUpdate(group, choices, include)), moveOn)
                                                },
                                                saving = picks.saving,
                                                nextLabel = if (picks.position < picks.order.lastIndex) "저장하고 다음 묶음" else "저장하고 마치기",
                                                selectedUris = state.selected,
                                                protectedFolders = state.protectedFolders,
                                                onBack = ::closeSubscreen,
                                                onToggleCandidate = { vm.toggleSimilarCandidate(group.id, it) },
                                                onOpenMedia = onOpenMedia,
                                                onReview = ::reviewSimilarCandidates,
                                                title = when (route.mode) {
                                                    PhotoReviewMode.BURST -> "연속 촬영 사진 비교"
                                                    PhotoReviewMode.SOFT_FOCUS -> "선명도 비교"
                                                    PhotoReviewMode.SIMILAR -> "사진 비교"
                                                },
                                                groupTitle = if (route.mode == PhotoReviewMode.BURST) "연속 촬영 묶음" else "유사 사진 묶음",
                                                explanation = when (route.mode) {
                                                    PhotoReviewMode.BURST ->
                                                        "촬영 시각과 장면이 가까운 사진입니다. 여러 장을 남길 수 있으며 직접 정리 후보를 선택합니다."
                                                    PhotoReviewMode.SOFT_FOCUS ->
                                                        "선명도는 추정값입니다. 원본을 확인하고 여러 장을 남길 수 있으며 정리 후보는 직접 선택합니다."
                                                    PhotoReviewMode.SIMILAR ->
                                                        "여러 장을 남길 수 있습니다. 미리보기 선택과 정리 후보 선택은 별도 동작입니다."
                                                },
                                            )
                                        }
                                    }
                                    AppSubscreen.Picks -> {
                                        if (state.catalogAvailability != MediaCatalogAvailability.READY) {
                                            Column(Modifier.padding(16.dp)) {
                                                ToolHeader(collection?.label ?: "오늘 고른 사진", ::closeSubscreen, "홈으로 돌아가기")
                                                CatalogNotice(state.catalogAvailability, recovery)
                                            }
                                        } else if (collection != null) {
                                            val photos = if (collection == MemoryCollection.MONTH) memories?.month
                                                else memories?.anniversary
                                            if (memories == null && !state.homePreviewHidden &&
                                                (state.monthSince > 0 || state.anniversaryEnabled)) {
                                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                            } else {
                                                PicksScreen(com.hebi.gallipick.domain.PickSummary(photos.orEmpty(), emptyList(), 0, 0),
                                                    onOpenMedia, onDone = ::closeSubscreen, onDeferred = {}, onReview = {},
                                                    onArchive = null,
                                                    title = if (photos.isNullOrEmpty()) "지금 볼 수 있는 사진이 없어요."
                                                        else "${collection?.label} ${photos.size}장")
                                            }
                                        } else {
                                            val summary = remember(picks.reviewed, picks.included, state.items,
                                                state.reviewEntries, state.protectedFolders, vm.galleryCart.files) {
                                                val actual = state.reviewEntries.toHashSet()
                                                val included = vm.galleryCart.files.mapTo(hashSetOf()) { it.uri }
                                                summarizePicks(picks.reviewed.filter { it in actual },
                                                    picks.included.intersect(included), state.items, state.protectedFolders)
                                            }
                                            PicksScreen(summary, onOpenMedia,
                                                onDone = { vm.clearSelection(); navigate(Destination.HOME) },
                                                onDeferred = { openReviewInbox(); reviewNavigation.reset(ReviewFilter.DEFERRED) },
                                                onReview = { requested ->
                                                    val ids = requested.mapTo(hashSetOf()) { it.uri }
                                                    val selected = vm.selectSavedReviewCandidates(ids)
                                                    if (selected.size == ids.size && selected.isNotEmpty()) onTrash(selected)
                                                    else {
                                                        vm.clearSelection()
                                                        vm.showMessage("담은 사진을 다시 확인해 주세요. 보호되거나 바뀐 파일이 있어요.")
                                                    }
                                                },
                                                onArchive = if (cloudEnabled) ({ navigate(Destination.CLOUD) }) else null)
                                        }
                                    }
                                    AppSubscreen.ReviewInbox -> PhotoReviewInboxScreen(
                                        groups = inbox,
                                        navigation = reviewNavigation,
                                        basketCount = vm.galleryCart.files.size,
                                        onResume = { id, ids -> startPick(reviewQueueFrom(ids, id), true) },
                                        entries = state.reviewEntries,
                                        protectedFolders = state.protectedFolders,
                                        onBack = ::closeSubscreen,
                                        onAnalyze = ::openPhotoAnalysis,
                                        onMark = vm::markReviewDecision,
                                        onCompare = { id, burst ->
                                            picks.start(listOf(id), inbox = true)
                                            vm.clearSelection()
                                            val mode = if (burst) PhotoReviewMode.BURST else PhotoReviewMode.SIMILAR
                                            subscreen = AppSubscreen.PhotoCompare(mode, id, PhotoCompareSource.INBOX)
                                        },
                                        onConfirmCandidates = ::confirmInboxCandidates,
                                        onClear = vm::clearReviewInbox,
                                    )
                                    is AppSubscreen.PhotoResults -> PhotoResultsContent(
                                        route.mode, state,
                                        onBack = ::closeSubscreen,
                                        onCompare = { id ->
                                            picks.start(listOf(id))
                                            subscreen = AppSubscreen.PhotoCompare(route.mode, id, PhotoCompareSource.RESULTS)
                                        },
                                        onOpenMedia = onOpenMedia,
                                        onReview = ::reviewSimilarCandidates,
                                    )
                                    AppSubscreen.PhotoAnalysis -> PhotoAnalysisScreen(
                                        state = state,
                                        onBack = ::closeSubscreen,
                                        onStart = vm::startPhotoAnalysis,
                                        onPause = vm::pausePhotoAnalysis,
                                        onResume = vm::resumePhotoAnalysis,
                                        requestAccess = onRequestPermission,
                                        refresh = vm::refresh,
                                        onOpenResults = {
                                            vm.prepareSimilarReview()
                                            subscreen = AppSubscreen.PhotoResults(PhotoReviewMode.SIMILAR)
                                        },
                                        onOpenBurstResults = {
                                            vm.prepareBurstReview()
                                            subscreen = AppSubscreen.PhotoResults(PhotoReviewMode.BURST)
                                        },
                                        onOpenSoftFocusResults = rewardedAnalysis.requestResults,
                                    )
                                    is AppSubscreen.Tool -> {
                                        val toolContent: @Composable () -> Unit = {
                                            GalleryToolScreen(
                                                route.tool, state, vm, ::closeSubscreen, ::reviewStorageFiles,
                                                onOpenMedia, { subscreen = AppSubscreen.Tool(it) },
                                                backLabel = if (destination == Destination.CLOUD) "보관으로 돌아가기"
                                                else "${destination.title}로 돌아가기",
                                                recovery = recovery, exit = toolExit,
                                                onFindAll = { category, filter ->
                                                    navigate(Destination.FILES)
                                                    openFilesDirectly = true
                                                    fileCategory = category
                                                    categoryFilter = AppSettings.encodeFilter(filter).toString()
                                                    filesSearchVisible = true
                                                },
                                            )
                                        }
                                        if (route.tool == GalleryTool.CLASSIFY) {
                                            screenState.SaveableStateProvider("classification", toolContent)
                                        } else toolContent()
                                    }
                                    AppSubscreen.StorageGoal -> StorageGoalScreen(
                                        state, ::closeSubscreen, ::reviewStorageFiles, onOpenMedia,
                                        onDuplicates = ::openDuplicates, onFolders = ::openFolderStorage,
                                        recovery = recovery,
                                    )
                                    AppSubscreen.LargeVideoReview -> LargeVideoReviewScreen(
                                        state, ::closeSubscreen, ::reviewStorageFiles, onOpenMedia,
                                        cart = vm.galleryCart,
                                        onCartFull = { vm.showMessage("이번에 담을 수 있는 파일은 500개까지예요.") },
                                        onDecision = vm::noteMediaReview,
                                        startWithUnreviewed = videoFromHome,
                                        recovery = recovery,
                                    )
                                    AppSubscreen.CleanupHistory -> CleanupHistoryScreen(
                                        state = state, onRestore = onRestore, onRequestPermission = onRequestPermission,
                                        onOpenPermissionSettings = onOpenSettings.takeIf { mediaPermissionSettingsRequired },
                                        onRetry = vm::refresh,
                                        entries = state.cleanupHistory,
                                        initialEntryId = historyEntryId,
                                        onBack = ::closeSubscreen,
                                        onDelete = vm::deleteCleanupHistory,
                                        onClear = vm::clearCleanupHistory,
                                        onOpenTrash = { subscreen = AppSubscreen.Trash(fromHistory = true) },
                                    )
                                    AppSubscreen.FolderStorage -> FolderStorageScreen(
                                        state = state,
                                        onBack = ::closeSubscreen,
                                        onOpenFolder = { entry ->
                                            navigateFiles(com.hebi.gallipick.domain.MediaFilter(
                                                folder = entry.path, volume = entry.volume, deviceOnly = true,
                                                sortField = com.hebi.gallipick.domain.SortField.SIZE,
                                                sortDirection = com.hebi.gallipick.domain.SortDirection.DESCENDING,
                                            ))
                                        },
                                        requestAccess = onRequestPermission,
                                        refresh = vm::refresh,
                                    )
                                    AppSubscreen.Main -> when (destination) {
                                        Destination.HOME -> HomeScreen(
                                            state, onRequestPermission, navigateFiles, ::openDuplicates,
                                            { navigate(Destination.CLEANUP) }, ::openReviewInbox,
                                            openAdRemoval = if (showAdRemovalOffer && adRemoval == AdRemovalStatus.NOT_PURCHASED) {
                                                { openBilling(Destination.HOME) }
                                            } else null,
                                            openHistory = { openCleanupHistory(Destination.HOME) },
                                            openTrash = { openTrash(Destination.HOME) },
                                            openPermissionSettings = onOpenSettings.takeIf { mediaPermissionSettingsRequired },
                                            cloudStorage = homeCloudStorage,
                                            storageLoad = homeOverview,
                                            onAnalyze = ::openPhotoAnalysis,
                                            onFolders = ::openDeviceFolders,
                                            onSettings = { navigate(Destination.SETTINGS) },
                                            onSwipe = ::openSwipe,
                                            basket = vm.galleryCart.files,
                                            onOpenBasket = { subscreen = AppSubscreen.Tool(GalleryTool.CART) },
                                            onReview = ::openHomePick,
                                            extra = {
                                                if (!memories?.month.isNullOrEmpty()) {
                                                    HomeLink("이번 달 고른 사진 ${memories?.month?.size}장", Icons.Outlined.PhotoLibrary) {
                                                        collection = MemoryCollection.MONTH
                                                        subscreen = AppSubscreen.Picks
                                                    }
                                                }
                                                if (!memories?.anniversary.isNullOrEmpty()) {
                                                    HomeLink("1년 전 오늘", Icons.Outlined.History) {
                                                        collection = MemoryCollection.ANNIVERSARY
                                                        subscreen = AppSubscreen.Picks
                                                    }
                                                }
                                            },
                                            onRefresh = vm::refresh,
                                            onLargeVideos = {
                                                navigate(Destination.CLEANUP)
                                                vm.clearSelection()
                                                videoFromHome = true
                                                subscreen = AppSubscreen.LargeVideoReview
                                            },
                                        )
                                        Destination.FILES -> checkNotNull(filesState).SaveableStateProvider(Destination.FILES.name) {
                                            FilesScreen(state, vm, wide, onTrash, onOpenMedia, onRequestPermission,
                                                meteredThumbnailConsent = meteredThumbnailConsent,
                                                cloudFiles = cloudFiles, openCloud = { navigate(Destination.CLOUD) },
                                                openCloudPlans = {
                                                    if (canOpenBilling) openBilling(Destination.FILES) else navigate(Destination.CLOUD)
                                                },
                                                openFilesDirectly = openFilesDirectly,
                                                openFoldersDirectly = openFoldersDirectly,
                                                startCategory = fileCategory,
                                                categoryFilter = remember(categoryFilter) {
                                                    categoryFilter?.let { AppSettings.decodeFilter(org.json.JSONObject(it)) }
                                                },
                                                returnToCategory = ::returnToClassification,
                                                showSearch = filesSearchVisible,
                                                openedFromCloudLibrary = openedFromCloudLibrary,
                                                resumeDetailVersion = resumeFileDetailVersion,
                                                onDetailResumed = { resumeFileDetailVersion = null },
                                                onCloudAccessFromDetail = ::requestFileCloudAccess,
                                                onKeepOnlyCloud = onKeepOnlyCloud,
                                                onOpenPermissionSettings = onOpenSettings.takeIf { mediaPermissionSettingsRequired },
                                                onGalleryVisibilityChange = { filesGalleryVisible = it },
                                                onOpenCart = { subscreen = AppSubscreen.Tool(GalleryTool.CART) },
                                            )
                                        }
                                        Destination.CLEANUP -> screenState.SaveableStateProvider(Destination.CLEANUP.name) {
                                            CleanupScreen(
                                                state, onOpenDuplicates = ::openDuplicates,
                                                onOpenFolderStorage = ::openFolderStorage,
                                                onFolders = ::openDeviceFolders,
                                                onCompare = {
                                                    val groups = inbox.filterNot { it.isSingleReview }
                                                    val ids = reviewInboxGroupIds(groups, state.reviewEntries, state.protectedFolders,
                                                        ReviewFilter.PENDING).take(3)
                                                    if (ids.isNotEmpty()) startPick(ids, false)
                                                    else if (groups.isNotEmpty()) openReviewInbox()
                                                    else openPhotoAnalysis()
                                                },
                                                onOpenPhotoAnalysis = ::openPhotoAnalysis,
                                                onOpenHistory = { openCleanupHistory(Destination.CLEANUP) },
                                                onOpenReviewInbox = ::openReviewInbox,
                                                onOpenTrash = { openTrash(Destination.CLEANUP) },
                                                onRequestAccess = onRequestPermission,
                                                onOpenPermissionSettings = onOpenSettings.takeIf { mediaPermissionSettingsRequired },
                                                onRetryCatalog = vm::refresh,
                                                onStorageGoal = { vm.clearSelection(); subscreen = AppSubscreen.StorageGoal },
                                                cartCount = vm.galleryCart.files.size,
                                                basket = vm.galleryCart.files,
                                                onOpenArchive = if (cloudEnabled) ({ navigate(Destination.CLOUD) }) else null,
                                                onTool = {
                                                    if (it == GalleryTool.SWIPE) openSwipe()
                                                    else { vm.clearSelection(); subscreen = AppSubscreen.Tool(it) }
                                                },
                                                onLargeVideos = { vm.clearSelection(); videoFromHome = false; subscreen = AppSubscreen.LargeVideoReview },
                                                browse = navigateFiles,
                                            )
                                        }
                                        Destination.CLOUD -> if (cloudContent != null && cloudConnection != null) {
                                            CloudScreen(
                                                cloudConnection,
                                                onBackFromCheckout = billingOrigin?.let { origin ->
                                                    { navigate(origin) }
                                                },
                                                showCloudPlans = billingOrigin == Destination.FILES,
                                                onExternalBackup = {
                                                    vm.clearSelection()
                                                    subscreen = AppSubscreen.Tool(GalleryTool.BACKUP)
                                                },
                                                onBillingScreenVisible = { visible ->
                                                    cloudBillingVisible = visible
                                                    onBillingScreenVisible(visible)
                                                },
                                                onOverviewVisible = { cloudOverviewVisible = it },
                                                showSecretCloud = state.secretCloudVisible,
                                                protectedFolders = state.protectedFolders,
                                                previewItems = if (!state.homePreviewHidden &&
                                                    state.catalogAvailability == MediaCatalogAvailability.READY
                                                ) state.items else emptyList(),
                                                onOpenLibrary = {
                                                    navigate(Destination.FILES)
                                                    openedFromCloudLibrary = true
                                                    cloudLibraryVisit++
                                                },
                                            ) { route ->
                                                cloudContent(route) { navigate(Destination.HOME) }
                                            }
                                        }
                                        Destination.SETTINGS -> SettingsScreen(
                                            state, vm, onRequestPermission, onOpenSettings, { openTrash(Destination.SETTINGS) },
                                            adsPrivacyOptionsRequired = adsPrivacyOptionsRequired,
                                            onAdsPrivacyOptions = onAdsPrivacyOptions,
                                            onChangeAdvertisingAge = onChangeAdvertisingAge,
                                            openAdRemoval = if (showAdRemovalSettings) {
                                                { openBilling(Destination.SETTINGS) }
                                            } else null,
                                            adRemoval = adRemoval,
                                            photoListView = state.fileListView,
                                            onPhotoListViewChange = vm::setFileListView,
                                            onHistory = { openCleanupHistory(Destination.SETTINGS) },
                                            onInbox = ::openReviewInbox,
                                            cloudConnection = cloudConnection,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (mainTabVisible) {
                    if (showAdPreviews) GalliBottomAdPreview()
                    else if (destination == Destination.HOME) homeBanner?.invoke()
                }
                if (!wide && !dedicatedBilling && !showFilesGallery && !focusedReview) {
                    AppBottomNavigation(destination, ::navigate, destinations, compactBottomNavigation)
                }
            }
        }
    }
    if (confirmCartExit) {
        AlertDialog(
            onDismissRequest = { confirmCartExit = false },
            title = { Text("이번에 담은 파일 ${vm.galleryCart.files.size}개") },
            text = { Text("앱을 종료하면 이번에 담은 파일 목록은 비워져요. 원본과 저장한 검토는 유지돼요.") },
            confirmButton = { TextButton(onClick = {
                confirmCartExit = false
                navigate(Destination.CLEANUP)
                subscreen = AppSubscreen.Tool(GalleryTool.CART)
            }) { Text("담은 파일 확인") } },
            dismissButton = {
                Column {
                    TextButton(onClick = { confirmCartExit = false }) { Text("돌아가기") }
                    TextButton(onClick = { confirmCartExit = false; onConfirmExit() }) { Text("종료") }
                }
            },
        )
    }
    ToolExitConfirmation(toolExit)
    PlayUpdateNotice(canPresentUpdate, canInterruptUpdate)
    if (showHomeAdFlow) {
        if (openingAdPending) {
            GalliOpeningAdPreview(onDismiss = { openingAdPending = false })
        } else if (exitConfirmationVisible) {
            GalliExitConfirmation(
                onDismiss = { exitConfirmationVisible = false },
                onConfirm = {
                    exitConfirmationVisible = false
                    onConfirmExit()
                },
            )
        }
    }
    val hasNextReview = result != null && !result.restore && state.catalogReady && !state.loading &&
        state.access != MediaAccess.NONE && state.catalogError == null &&
        com.hebi.gallipick.domain.PhotoReviewInboxPolicy.pending(
            inbox, state.reviewEntries, state.protectedFolders)
    if (result != null) CleanupResultDialog(
        hasNext = hasNextReview,
        onOpenHistory = { id ->
            vm.clearSelection()
            openCleanupHistory(Destination.CLEANUP, id)
            onDismissResult()
        },
        onCheckStatus = {
            vm.refresh()
            openTrash(Destination.CLEANUP)
            onDismissResult()
        },
        result = result,
        onDismiss = onDismissResult,
        onHome = {
            navigate(Destination.HOME)
            onDismissResult()
        },
        onNext = {
            if (result.restore) {
                openTrash(if (destination == Destination.SETTINGS) Destination.SETTINGS else Destination.CLEANUP)
            } else if (hasNextReview) {
                openReviewInbox()
            } else navigate(Destination.HOME)
            onDismissResult()
        },
        onOpenTrash = {
            openTrash(Destination.CLEANUP)
            onDismissResult()
        },
    )
}

@Composable
private fun PhotoResultsContent(
    mode: PhotoReviewMode,
    state: AppUiState,
    onBack: () -> Unit,
    onCompare: (String) -> Unit,
    onOpenMedia: (MediaItem) -> Unit,
    onReview: () -> Unit,
) {
    when (mode) {
        PhotoReviewMode.SIMILAR -> SimilarPhotoResultsScreen(
            state.similarGroups, state.selected, onBack, onCompare, onReview,
        )
        PhotoReviewMode.BURST -> BurstPhotoResultsScreen(
            state.burstGroups, state.selected, onBack, onCompare, onReview,
        )
        PhotoReviewMode.SOFT_FOCUS -> SoftFocusResultsScreen(
            state.softFocusCandidates, state.selected, onBack, onCompare, onOpenMedia, onReview,
        )
    }
}

@Composable
internal fun GalliInlineNotice(
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
    icon: ImageVector,
) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .galliCardSurface(Panel).padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        val compact = maxWidth < 360.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        if (compact) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GalliIcon(icon, null, Modifier.size(22.dp))
                    Text(message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                }
                TextAction(actionLabel, onAction, Modifier.align(Alignment.End))
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GalliIcon(icon, null, Modifier.size(22.dp))
                Text(message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextAction(actionLabel, onAction)
            }
        }
    }
}

@Composable
internal fun GalliFilesHeader(
    loading: Boolean,
    onRefresh: () -> Unit,
    searchVisible: Boolean,
    onToggleSearch: () -> Unit,
) {
    GalliTabHeader(Destination.FILES.title) {
        if (loading) Text("불러오는 중", style = MaterialTheme.typography.labelSmall, color = Muted)
        IconAction(
            if (searchVisible) "파일 검색 닫기" else "파일 검색",
            if (searchVisible) Icons.Outlined.Close else Icons.Outlined.Search,
            onClick = onToggleSearch,
        )
        GalliTabRefreshAction("새로고침", onRefresh = onRefresh)
    }
}

@Composable
internal fun GalliTabHeader(title: String, actions: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = GalliUiMetrics.headerHeight)
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GalliBrandMark(Modifier.size(32.dp))
        Spacer(Modifier.width(8.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = Ink,
            modifier = Modifier.weight(1f).semantics { heading() })
        actions()
    }
}

@Composable
internal fun GalliTabRefreshAction(label: String, checking: Boolean = false, onRefresh: () -> Unit) {
    IconButton(
        onClick = onRefresh,
        enabled = !checking,
        modifier = Modifier.size(GalliUiMetrics.touchTarget).semantics {
            contentDescription = label
            if (checking) stateDescription = "새로고침 중"
        },
    ) {
        if (checking) {
            CircularProgressIndicator(Modifier.size(20.dp), color = Muted, strokeWidth = 2.dp)
        } else {
            GalliIcon(Icons.Outlined.Refresh, null, Modifier.size(23.dp))
        }
    }
}

// Save both the collapsed header and the home scroll offset. The file filter belongs to
// the Files tab and should not reset either position when navigating back to Home.
@Composable
private fun AppScreenLayout(
    modifier: Modifier,
    homeVisible: Boolean,
    homeLoading: Boolean,
    previewHidden: Boolean,
    togglePreview: (() -> Unit)?,
    screenState: SaveableStateHolder,
    resetKey: Any,
    content: @Composable () -> Unit,
) {
    if (homeVisible) {
        screenState.SaveableStateProvider(Destination.HOME.name) {
            ScrollAwayHeaderLayout(modifier, header = { GalliAppHeader(homeLoading, previewHidden, togglePreview) }, content = content)
        }
    } else {
        ScrollAwayHeaderLayout(modifier, resetKey, header = {}, content = content)
    }
}

@Composable
internal fun GalliAppHeader(loading: Boolean, previewHidden: Boolean = false, togglePreview: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = GalliUiMetrics.headerHeight)
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        GalliBrandMark(Modifier.size(34.dp))
        Text(
            stringResource(R.string.app_name), style = MaterialTheme.typography.titleMedium, color = Ink,
            maxLines = 1, modifier = Modifier.weight(1f),
        )
        if (loading) CircularProgressIndicator(Modifier.size(20.dp), color = Muted, strokeWidth = 2.dp)
        togglePreview?.let {
            IconAction(if (previewHidden) "홈 미리보기 표시" else "홈 미리보기 숨기기",
                if (previewHidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, onClick = it)
        }
    }
}

@Composable
internal fun Modifier.galliCardSurface(
    backgroundColor: Color = AppSurface,
    cornerRadius: Dp = GalliUiMetrics.cardCorner,
): Modifier {
    val shape = RoundedCornerShape(cornerRadius)
    return clip(shape).background(backgroundColor).border(1.dp, Line, shape)
}

@Composable
internal fun GalliCard(
    modifier: Modifier = Modifier,
    backgroundColor: Color = AppSurface,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.galliCardSurface(backgroundColor).padding(GalliUiMetrics.cardPadding),
        verticalArrangement = Arrangement.spacedBy(GalliUiMetrics.cardSpacing),
        content = content,
    )
}

@Composable
internal fun AppBottomNavigation(
    current: Destination,
    onNavigate: (Destination) -> Unit,
    destinations: List<Destination>,
    compact: Boolean,
) {
    Row(
        Modifier.fillMaxWidth().background(AppSurface, RoundedCornerShape(
            topStart = GalliUiMetrics.navigationCorner, topEnd = GalliUiMetrics.navigationCorner,
        ))
            .selectableGroup().padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        destinations.forEach {
            NavItem(it, current == it, { onNavigate(it) }, Modifier.weight(1f), compact)
        }
    }
}

@Composable
internal fun AppDestinationRail(
    current: Destination,
    onNavigate: (Destination) -> Unit,
    modifier: Modifier = Modifier,
    destinations: List<Destination> = visibleDestinations(),
) {
    BoxWithConstraints(modifier.width(100.dp).fillMaxHeight()) {
        val compact = maxHeight < (90.dp * destinations.size) * LocalDensity.current.fontScale
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).selectableGroup()
                .padding(start = 12.dp, top = if (compact) 8.dp else 12.dp, bottom = if (compact) 8.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
        ) {
            destinations.forEach { destination ->
                NavItem(destination, current == destination, { onNavigate(destination) }, Modifier.fillMaxWidth(), compact)
            }
        }
    }
}

@Composable
private fun NavItem(destination: Destination, selected: Boolean, onClick: () -> Unit, modifier: Modifier, compact: Boolean = false) {
    Column(
        modifier.heightIn(min = GalliUiMetrics.touchTarget)
            .semantics { this.selected = selected; role = Role.Tab }
            .clip(RoundedCornerShape(GalliUiMetrics.navigationCorner))
            .plainClick(action = onClick).padding(vertical = if (compact) 2.dp else 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp, Alignment.CenterVertically),
    ) {
        Box(
            Modifier.size(width = 54.dp, height = if (compact) 24.dp else 34.dp)
                .background(if (selected) SelectedContainer else Color.Transparent, RoundedCornerShape(50)),
            contentAlignment = Alignment.Center,
        ) {
            GalliNavigationIcon(destination.icon, modifier = Modifier.size(
                if (compact) 22.dp else GalliUiMetrics.navigationIcon,
            ), selected = selected)
        }
        Text(destination.title, color = if (selected) Primary else Muted, style = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun Modifier.plainClick(enabled: Boolean = true, action: () -> Unit): Modifier = clickable(
    interactionSource = remember { MutableInteractionSource() }, indication = ripple(), enabled = enabled, onClick = action,
)

@Composable
internal fun ActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    labelStyle: TextStyle = MaterialTheme.typography.labelLarge,
    tone: GalliTone? = null,
) {
    val colors = tone?.colors
    val background = when {
        !enabled -> Panel
        filled -> colors?.accent ?: Primary
        else -> AppSurface
    }
    val foreground = when {
        !enabled -> Muted
        filled -> colors?.onAccent ?: OnPrimary
        else -> colors?.accent ?: Ink
    }
    val outline = when {
        !enabled -> Line
        colors != null -> colors.accent
        filled -> Primary
        else -> Line
    }
    val shape = RoundedCornerShape(GalliUiMetrics.buttonCorner)
    Row(
        modifier.heightIn(min = GalliUiMetrics.touchTarget).clip(shape).background(background)
            .border(BorderStroke(1.dp, outline), shape)
            .semantics { role = Role.Button }.plainClick(enabled, onClick).padding(horizontal = 15.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { GalliIcon(icon, null, tint = foreground, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(7.dp)) }
        Text(label, color = foreground, style = labelStyle, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun TextAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    labelStyle: TextStyle = MaterialTheme.typography.labelLarge,
) {
    Box(modifier.heightIn(min = GalliUiMetrics.touchTarget)
        .clip(RoundedCornerShape(GalliUiMetrics.buttonCorner)).semantics { role = Role.Button }
        .plainClick(action = onClick).padding(horizontal = 10.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
        Text(label, color = Ink, style = labelStyle, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun IconAction(label: String, icon: ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.size(GalliUiMetrics.touchTarget).clip(CircleShape)
        .semantics { role = Role.Button }.plainClick(action = onClick), contentAlignment = Alignment.Center) {
        GalliIcon(icon, label, modifier = Modifier.size(23.dp))
    }
}

@Composable
internal fun SectionTitle(title: String, subtitle: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        if (subtitle != null) Text(subtitle, color = Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun EmptyState(title: String, body: String, icon: ImageVector = Icons.Outlined.PhotoLibrary, action: @Composable (() -> Unit)? = null, scene: GalliScene = GalliScene.EMPTY) {
    Column(Modifier.fillMaxWidth().padding(horizontal = GalliUiMetrics.cardPadding, vertical = 30.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(GalliUiMetrics.cardSpacing)) {
        Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
            GalliIllustration(scene, Modifier.size(92.dp))
            Box(Modifier.align(Alignment.BottomEnd).size(36.dp).background(IconContainer, CircleShape).border(2.dp, AppBackground, CircleShape), contentAlignment = Alignment.Center) {
                GalliIcon(icon, null, Modifier.size(23.dp), tint = Ink)
            }
        }
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
        Text(body, style = MaterialTheme.typography.bodyMedium, color = Muted, textAlign = TextAlign.Center)
        action?.invoke()
    }
}

internal fun bytesLabel(bytes: Long): String {
    val amount = bytes.coerceAtLeast(0).toDouble()
    return when {
        amount >= 1_099_511_627_776 -> String.format(Locale.KOREA, "%.1f TB", amount / 1_099_511_627_776)
        amount >= 1_073_741_824 -> String.format(Locale.KOREA, "%.1f GB", amount / 1_073_741_824)
        amount >= 1_048_576 -> String.format(Locale.KOREA, "%.1f MB", amount / 1_048_576)
        amount >= 1024 -> String.format(Locale.KOREA, "%.0f KB", amount / 1024)
        else -> "${amount.toLong()} B"
    }
}

internal fun durationLabel(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds % 3600 / 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)
}

internal fun dateLabel(ms: Long): String = if (ms <= 0) "정보 없음" else SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.KOREA).format(Date(ms))
internal fun normalizeUiFolder(path: String): String = path.trim('/').let { if (it.isEmpty()) "" else "$it/" }
internal fun MediaItem.hasFolderProtection(folders: Set<String>): Boolean {
    val path = normalizeUiFolder(relativePath)
    return folders.any { path == it || (it.isNotEmpty() && path.startsWith(it)) }
}
