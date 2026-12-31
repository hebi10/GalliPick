package com.hebi.gallipick.ui

import android.text.format.Formatter
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.R
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudSubscriptionStorageUsage
import com.hebi.gallipick.data.cloud.isCloudStorageAccessDenied
import com.hebi.gallipick.domain.CleanupHistoryAction
import com.hebi.gallipick.domain.FolderStoragePolicy
import com.hebi.gallipick.domain.storageVolumeLabel
import com.hebi.gallipick.domain.ScanPhase
import com.hebi.gallipick.domain.MediaFilter
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.PhotoReviewInboxPolicy
import com.hebi.gallipick.domain.SortDirection
import com.hebi.gallipick.domain.SortField
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

// Project on a background dispatcher. Never put catalog data in saved instance state.
internal class HomeOverview(source: StorageOverview) {
    val usage = source.usage
    val bytes = usage.fold(0L) { sum, row -> sum + row.bytes.coerceAtMost(Long.MAX_VALUE - sum) }
    val count = usage.sumOf { it.count }
    // Use the same visible files for the bar and each volume's share, even if the Long total saturated.
    private val total = usage.sumOf { it.bytes.toDouble() }
    val videoFraction = if (total > 0) usage.sumOf {
        if (it.kind == MediaKind.VIDEO) it.bytes.toDouble() else 0.0
    } / total else null
    fun share(row: MediaUsage): String? = if (total > 0) galleryPercent(row.bytes / total) else null
    val hasLargeVideo = source.hasLargeVideo
    val firstVideo = source.eligible.asSequence().filter { it.kind == MediaKind.VIDEO }
        .minWithOrNull(compareByDescending<com.hebi.gallipick.domain.MediaItem> { it.sizeBytes }.thenBy { it.uri })
    val photoCount = usage.filter { it.kind == MediaKind.PHOTO }.sumOf { it.count }
    private val pool = source.swipePool()
    fun swipePhotos(excluded: Set<String>) = pool.swipeDeck(excluded)
    val hasEqualSize = run {
        val sizes = hashSetOf<Long>()
        source.eligible.any { it.sizeBytes > 0L && !sizes.add(it.sizeBytes) }
    }
    val hasDuplicateGroups = source.hasDuplicateGroups
    val scanCount = source.scanCopies.size
    val scanBytes = source.scanBytes
    val reviewCount = source.review.size
    val reviewBytes = source.reviewBytes
    val largest = source.largest?.let {
        Suggestion(it.title, it.filter, FolderStoragePolicy.sumSizes(it.items),
            minimumSizeLabel = if (it.filter.minSizeBytes != null) it.description else null)
    }

    class Suggestion(val title: String, val filter: MediaFilter, val bytes: Long, val minimumSizeLabel: String?)
}

@Composable
internal fun HomeScreen(
    state: AppUiState,
    requestAccess: () -> Unit,
    browse: (MediaFilter) -> Unit,
    duplicates: () -> Unit,
    cleanup: () -> Unit,
    resumeReview: (() -> Unit)? = null,
    openAdRemoval: (() -> Unit)? = null,
    openHistory: (() -> Unit)? = null,
    openTrash: (() -> Unit)? = null,
    openPermissionSettings: (() -> Unit)? = null,
    cloudStorage: HomeCloudStorage = HomeCloudStorage(),
    onRefresh: () -> Unit = {},
    onLargeVideos: () -> Unit = {},
    storageLoad: OverviewResult<HomeOverview> = rememberOverviewResult(state, active = true, project = ::HomeOverview),
    onReview: (HomeRecommendation) -> Unit = { resumeReview?.invoke() },
    onAnalyze: () -> Unit = cleanup,
    onSwipe: () -> Unit = cleanup,
    onFolders: (() -> Unit)? = null,
    onSettings: (() -> Unit)? = null,
    basket: List<MediaItem> = emptyList(),
    onOpenBasket: (() -> Unit)? = null,
    extra: @Composable () -> Unit = {},
) {
    var later by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val storage = storageLoad.value.takeIf { state.access != MediaAccess.NONE && state.catalogReady &&
        !state.loading && state.catalogError == null }
    val today = remember(storage, basket) {
        storage?.swipePhotos(basket.mapTo(hashSetOf()) { it.uri }).orEmpty()
    }
    val recommendation = remember(storage, today, state.items, state.similarGroups, state.burstGroups, state.protectedFolders, state.access, state.catalogReady, state.loading, state.catalogError,
        state.scan.phase, state.photoAnalysis.phase, state.storageTight(), state.reviewEntries) {
        homeRecommendation(state, storage, today)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val windowWidth = maxWidth
        val windowHeight = maxHeight
        val horizontal = maxWidth >= 540.dp && maxHeight < 440.dp && maxWidth >= maxHeight * 1.35f
        val wide = !horizontal && (maxWidth >= 740.dp * fontScale ||
            (maxWidth >= 640.dp * fontScale && maxHeight >= 850.dp))
        val largePortrait = wide && windowHeight > windowWidth
        val compact = maxHeight < 510.dp * fontScale || maxWidth < 340.dp * fontScale
        val first = recommendation.task == HomeTask.ACCESS && !later && openPermissionSettings == null
        val waiting = recommendation.task == HomeTask.READ
        val action = if (storageLoad.failed && state.catalogReady && !state.loading) {
            HomeAction("정리 후보를 확인하지 못했어요", "다시 시도", storageLoad.retry)
        } else homeAction(state, recommendation, storage, requestAccess, openPermissionSettings, onRefresh,
            duplicates, onLargeVideos, browse, onAnalyze, onReview)
        val primary: @Composable ColumnScope.() -> Unit = {
            HomeFeature(state, action, recommendation, windowWidth, onSettings, onRefresh,
                horizontal = horizontal, availableHeight = windowHeight, largePortrait = largePortrait)
        }
        val secondary: @Composable ColumnScope.() -> Unit = {
            if (today.isNotEmpty()) {
                HomeLink("오늘 ${today.size}장 고르기", Icons.Outlined.PhotoLibrary, onSwipe)
            } else if (storage != null && onOpenBasket != null && basket.any { it.kind == MediaKind.PHOTO }) {
                HomeLink("담은 사진 확인", Icons.Outlined.ShoppingCart, onOpenBasket)
            }
            onFolders?.let { HomeLink("폴더별로 보기", Icons.Outlined.Folder, it) }
            HomeLink("모든 정리 도구", Icons.Outlined.GridView, cleanup)
            if (state.access == MediaAccess.PARTIAL && !expanded && !waiting && recommendation.task != HomeTask.EMPTY) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("허용한 사진과 영상만 표시해요", Modifier.weight(1f), color = Muted,
                        style = MaterialTheme.typography.bodyMedium)
                    TextAction("접근 변경", openPermissionSettings ?: requestAccess)
                }
            }
            extra()
            HomeRecentActivity(state, openHistory, openTrash, resumeReview, windowWidth)
        }
        Column(
            Modifier.align(Alignment.TopCenter).fillMaxHeight()
                .widthIn(max = if ((wide || horizontal) && !first) 1100.dp else 620.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, top = 4.dp, end = 18.dp, bottom = 24.dp),
            verticalArrangement = if (largePortrait && !expanded && recommendation.preview.isNotEmpty() &&
                !state.homePreviewHidden) {
                // In a tall window share spare space above and below the photo task.
                Arrangement.spacedBy(20.dp, BiasAlignment.Vertical(-.3f))
            } else Arrangement.spacedBy(if (horizontal) 6.dp else 12.dp),
        ) {
            if (first) {
                val artSize = if (compact) (windowHeight * .22f).coerceIn(72.dp, 126.dp)
                    else (windowHeight * .39f).coerceIn(188.dp, 260.dp)
                Column(Modifier.fillMaxWidth().padding(top = if (compact) 0.dp else 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 14.dp)) {
                    GalliIllustration(GalliScene.WELCOME, Modifier.size(artSize))
                    Text("어떤 사진을 남길까요?", color = Ink, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { heading() })
                    Text("선택한 사진과 영상을\n이 기기에서 비교해요.",
                        style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = Muted)
                    Spacer(Modifier.height(if (compact) 0.dp else 14.dp))
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        GalliIcon(Icons.Outlined.Shield, null, Modifier.size(26.dp), tint = Primary)
                        Text("휴지통으로 옮기기 전에 꼭 물어봐요.", color = Ink,
                            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    }
                    ActionButton("사진과 영상 선택", { later = true; requestAccess() },
                        Modifier.fillMaxWidth().heightIn(min = 54.dp), filled = true,
                        labelStyle = MaterialTheme.typography.titleMedium)
                    TextAction("나중에", { later = true }, Modifier.fillMaxWidth())
                }
            } else {
                val measured = state.totalStorageBytes > 0 && state.freeStorageBytes in 0..state.totalStorageBytes
                val free = if (measured) "남은 공간 ${bytesLabel(state.freeStorageBytes)}" else "저장공간 상세"
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .background(if (state.storageTight()) GalliTone.Caution.colors.container else SelectedContainer,
                        MaterialTheme.shapes.medium)
                    .semantics { role = Role.Button; contentDescription = "저장공간 상세 보기"; stateDescription = if (expanded) "펼침" else "접힘" }
                    .plainClick { expanded = !expanded }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val tone = if (state.storageTight()) GalliTone.Caution.colors.onContainer else Ink
                    GalliIcon(Icons.Outlined.Storage, null, Modifier.size(19.dp), tint = tone)
                    Text(free, Modifier.weight(1f), color = tone, style = MaterialTheme.typography.titleSmall)
                    GalliIcon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = tone)
                }
                if (expanded) {
                    HomeStorageSummary(state, storage, cloudStorage, requestAccess)
                    HomeStorageDetails(storage, waiting, browse, windowWidth, Modifier)
                    if (storage != null) {
                        when (state.scan.phase) {
                            ScanPhase.FAILED -> {
                                Text("중복 검사를 마치지 못했어요", color = Ink)
                                if (state.scan.message.isNotBlank()) Text(state.scan.message, color = Muted)
                                TextAction("다시 시도", duplicates)
                            }
                            ScanPhase.COMPLETE -> when {
                                state.scan.skipped > 0 -> {
                                    Text("읽지 못한 파일 ${state.scan.skipped}개", color = Muted)
                                    TextAction("결과 확인", duplicates)
                                }
                                storage.scanCount > 0 -> Unit
                                storage.hasDuplicateGroups -> Text("보호된 중복 사본은 제외했어요", color = Muted)
                                state.access == MediaAccess.PARTIAL -> Text("허용한 파일 중에 중복이 없어요", color = Muted)
                                else -> Text("중복 파일이 없어요", color = Muted)
                            }
                            else -> Unit
                        }
                    }
                    HomeQuickActions(browse, duplicates, twoColumns = windowWidth >= 360.dp * fontScale, tabletTiles = wide)
                }
                if (wide && !largePortrait) {
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        Column(Modifier.weight(1.15f), content = primary)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp), content = secondary)
                    }
                } else {
                    primary()
                    secondary()
                }
                if (openAdRemoval != null && state.hasReviewedMedia) {
                    CloudActionGroup(CloudRoute.BILLING_SIGN_IN) { openAdRemoval() }
                }
            }
        }
    }
}

@Composable
internal fun HomeLink(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).galliCardSurface()
        .semantics { role = Role.Button }.plainClick(action = open).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        GalliIcon(icon, null, Modifier.size(22.dp), tint = Primary)
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = Ink)
        GalliIcon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = Muted)
    }
}

// Size from the actual typeface and available width. The sample is never drawn,
// added to the semantics tree, or used to constrain longer real values.
@Composable
private fun Modifier.reserveHomeText(sample: String, style: TextStyle): Modifier {
    val measurer = rememberTextMeasurer()
    return layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        val reference = measurer.measure(sample, style, constraints = constraints).size
        val height = maxOf(child.height, reference.height)
        layout(child.width, height) { child.placeRelative(0, (height - child.height) / 2) }
    }
}

// Only reuse dimensions during a refresh, including extra volumes and review actions.
@Composable
private fun Modifier.keepHomeHeight(waiting: Boolean, windowWidth: Dp): Modifier {
    val density = LocalDensity.current
    var height by remember(windowWidth, density.density, density.fontScale) { mutableIntStateOf(0) }
    return if (waiting) heightIn(min = with(density) { height.toDp() })
    else onSizeChanged { height = it.height }
}

// Animate incoming results only. A cached result or a response before the next
// frame is drawn at full opacity, and no outgoing data survives invalidation.
@Composable
private fun Modifier.revealHomeValue(waiting: Boolean): Modifier {
    val opacity = remember { Animatable(1f) }
    LaunchedEffect(waiting) {
        if (waiting) {
            withFrameNanos { }
            opacity.snapTo(.5f)
        } else if (opacity.value < 1f) {
            opacity.animateTo(1f, tween(150))
        }
    }
    return if (waiting) this else graphicsLayer { alpha = opacity.value }
}

@Composable
private fun HomeRecentActivity(
    state: AppUiState,
    openHistory: (() -> Unit)?,
    openTrash: (() -> Unit)?,
    resumeReview: (() -> Unit)?,
    windowWidth: Dp,
) {
    val waiting = state.catalogAvailability == MediaCatalogAvailability.LOADING
    if (!waiting && state.catalogAvailability != MediaCatalogAvailability.READY) return
    val recent = remember(state.cleanupHistory) { state.cleanupHistory.maxByOrNull { it.occurredAtMs } }
    val pendingReview = remember(waiting, resumeReview != null, state.access, state.items, state.similarGroups, state.burstGroups,
        state.reviewEntries, state.protectedFolders) {
        !waiting && resumeReview != null && PhotoReviewInboxPolicy.pending(
            state.similarGroups + state.burstGroups + com.hebi.gallipick.domain.singleReviewGroups(state.items, state.reviewEntries),
            state.reviewEntries, state.protectedFolders,
        )
    }
    if (!waiting && (recent == null || openHistory == null) &&
        (state.trashed.isEmpty() || openTrash == null) && !pendingReview) return
    val density = LocalDensity.current
    var height by remember(windowWidth, density.density, density.fontScale, state.access) { mutableIntStateOf(0) }
    if (waiting) {
        if (height > 0) Spacer(Modifier.height(with(density) { height.toDp() }))
        return
    }
    Column(Modifier.fillMaxWidth().onSizeChanged { height = it.height },
        verticalArrangement = Arrangement.spacedBy(GalliUiMetrics.cardSpacing)) {
        Text("정리 관리", modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall, color = Ink)
        if (recent != null && openHistory != null) {
            val action = if (recent.action == CleanupHistoryAction.RESTORE) "복원" else "휴지통 이동"
            CleanupNavigationRow("최근 정리 내역", "$action ${recent.confirmedCount}개 · ${dateLabel(recent.occurredAtMs)}",
                Icons.Outlined.History, "최근 정리 기록 보기", openHistory)
        }
        if (state.trashed.isNotEmpty() && openTrash != null) {
            CleanupNavigationRow("휴지통·복원", "접근 가능한 파일 ${state.trashed.size}개",
                Icons.Outlined.RestoreFromTrash, "홈에서 휴지통 열기", openTrash)
        }
        if (resumeReview != null && pendingReview) {
            CleanupNavigationRow(
                title = "전체 검토함",
                subtitle = "남김·후보·보류 상태 저장됨",
                icon = Icons.Outlined.CollectionsBookmark,
                description = "전체 검토함 열기",
                open = resumeReview,
            )
        }
    }
}

private data class HomeAction(
    val title: String,
    val label: String? = null,
    val open: () -> Unit = {},
    val detail: String? = null,
)

private fun homeAction(
    state: AppUiState,
    pick: HomeRecommendation,
    overview: HomeOverview?,
    requestAccess: () -> Unit,
    openPermissionSettings: (() -> Unit)?,
    onRefresh: () -> Unit,
    duplicates: () -> Unit,
    onLargeVideos: () -> Unit,
    browse: (MediaFilter) -> Unit,
    onAnalyze: () -> Unit,
    onReview: (HomeRecommendation) -> Unit,
): HomeAction = when (pick.task) {
    HomeTask.ACCESS -> HomeAction("사진과 영상을 선택하면 여기에서 비교할 수 있어요.",
        if (openPermissionSettings == null) "사진과 영상 선택" else "앱 권한 설정",
        openPermissionSettings ?: requestAccess)
    HomeTask.READ -> HomeAction("선택한 항목을 확인하고 있어요.")
    HomeTask.RETRY -> HomeAction("파일 목록을 확인하지 못했어요", "다시 시도", onRefresh,
        "접근 권한과 저장소를 확인해 주세요.")
    HomeTask.EMPTY -> if (state.access == MediaAccess.PARTIAL) HomeAction(
        "지금 볼 수 있는 사진과 영상이 없어요.", "다시 선택", requestAccess)
        else HomeAction("기기에 사진·영상이 없어요", "목록 새로고침", onRefresh)
    HomeTask.SCAN -> if (state.scan.phase == ScanPhase.PAUSED)
        HomeAction("검사를 잠시 멈췄어요.", "이어서 검사", duplicates, state.scan.message.ifBlank { null })
        else HomeAction("같은 파일을 찾고 있어요.", "진행 보기", duplicates,
            state.scan.total.takeIf { it > 0 }?.let { "${state.scan.completed} / ${it}개 확인" })
    HomeTask.ANALYSIS -> if (state.photoAnalysis.phase == com.hebi.gallipick.domain.PhotoAnalysisPhase.PAUSED)
        HomeAction("사진 분석을 잠시 멈췄어요.", "이어서 분석", onAnalyze)
        else HomeAction("비슷한 사진을 찾고 있어요.", "진행 보기", onAnalyze)
    HomeTask.RESUME -> HomeAction(if (pick.deferred) "보류한 사진을 이어 볼까요?" else "고르던 사진이 있어요",
        "이어서 보기", { onReview(pick) }, if (pick.deferred)
            "${pick.ids.size}묶음 · 전체 ${pick.photoCount}장 중 보류 ${pick.deferredCount}장"
        else "${pick.ids.size}묶음 · 전체 ${pick.photoCount}장")
    HomeTask.COPIES -> HomeAction("어디에 남길까요?", "같은 사본 확인", duplicates,
        "내용이 같은 사본 ${overview?.scanCount}개 · ${bytesLabel(overview?.scanBytes ?: 0L)}")
    HomeTask.PAIRS -> HomeAction("어떤 사진을 남길까요?", "${pick.ids.size}묶음 비교하기", { onReview(pick) },
        "비슷한 사진 ${pick.photoCount}장 · 여러 장을 남길 수 있어요.")
    HomeTask.VIDEO -> {
        val file = pick.preview.first()
        HomeAction(if (file.sizeBytes >= LARGE_VIDEO_BYTES) "큰 영상부터 살펴볼까요?" else "영상을 살펴볼까요?",
            "시작·중간·끝 보기", onLargeVideos,
            listOfNotNull(bytesLabel(file.sizeBytes), file.durationMs.takeIf { it > 0 }?.let(::durationLabel)).joinToString(" · "))
    }
    HomeTask.CHECK -> HomeAction("같은 크기의 파일이 있어요.\n내용까지 확인할까요?", "검사 범위 확인", duplicates)
    HomeTask.FIND -> HomeAction("비슷한 순간을 나란히 볼까요?", "비슷한 사진 찾기", onAnalyze,
        "사진 ${overview?.photoCount}장 중 분석할 범위를 먼저 골라요.")
    HomeTask.BROWSE -> HomeAction("지금 확인할 항목이 없어요.", "파일 둘러보기",
        { browse(MediaFilter(deviceOnly = true)) })
}

@Composable
private fun HomeFeature(
    state: AppUiState,
    action: HomeAction,
    pick: HomeRecommendation,
    width: Dp,
    onSettings: (() -> Unit)?,
    onRefresh: () -> Unit,
    horizontal: Boolean,
    availableHeight: Dp,
    largePortrait: Boolean,
) {
    var once by remember(pick, state.homePreviewHidden) { mutableStateOf(false) }
    val hidden = state.homePreviewHidden && !once
    var delayed by remember(pick.task) { mutableStateOf(false) }
    if (action.label == null) LaunchedEffect(Unit) { delay(8000); delayed = true }
    val sideBySide = horizontal && pick.preview.isNotEmpty() && !hidden
    val preview: @Composable (Modifier) -> Unit = { modifier ->
        // Distribute a shared height by photo aspect, including mixed portrait/landscape pairs.
        val aspects = if (largePortrait) pick.preview.map { item ->
            if (item.width > 0 && item.height > 0) (item.width.toFloat() / item.height).coerceIn(.6f, 1.9f)
            else 1f
        } else emptyList()
        val ratio = when {
            largePortrait -> maxOf(aspects.sum(), width / (availableHeight * .5f))
            pick.preview.size == 1 && pick.preview.first().kind == MediaKind.VIDEO -> 1.78f
            pick.preview.size == 1 -> 1.4f
            else -> 1.55f
        }
        Row(
            modifier.then(if (sideBySide) Modifier.height((availableHeight - 76.dp).coerceIn(112.dp, 320.dp))
                else Modifier.aspectRatio(ratio)).clip(MaterialTheme.shapes.medium),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            pick.preview.forEachIndexed { index, item ->
                val weight = if (largePortrait) aspects[index] else 1f
                MediaThumbnail(item, Modifier.weight(weight).fillMaxHeight().background(Panel),
                    contentScale = if (largePortrait) ContentScale.Fit else ContentScale.Crop,
                    contentDescription = if (item.kind == MediaKind.VIDEO) "추천 영상 미리보기" else "비교할 사진 ${index + 1}")
            }
        }
    }
    val content: @Composable ColumnScope.() -> Unit = {
        Text(action.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
            color = Ink, modifier = Modifier.semantics { heading() })
        if (pick.preview.isNotEmpty() && hidden) {
            Column(Modifier.fillMaxWidth().background(Panel, MaterialTheme.shapes.medium).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                GalliIcon(Icons.Outlined.VisibilityOff, null, tint = Muted)
                Text("미리보기를 가렸어요.", style = MaterialTheme.typography.bodyMedium, color = Muted)
                TextAction("이번에 보기", { once = true })
                onSettings?.let { TextAction("설정에서 변경", it) }
            }
        }
        if ((!hidden || pick.preview.isEmpty()) && action.detail != null) {
            Text(action.detail, style = MaterialTheme.typography.bodyLarge, color = Muted)
        }
        if (!sideBySide && !hidden && pick.preview.isNotEmpty()) preview(Modifier.fillMaxWidth())
        if (action.label != null) {
            ActionButton(action.label, action.open, Modifier.fillMaxWidth().heightIn(min = 54.dp), filled = true,
                labelStyle = MaterialTheme.typography.titleMedium)
        } else {
            androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth(), color = Primary, trackColor = Panel)
            if (delayed) TextAction("다시 시도", onRefresh)
        }
        if ((pick.task == HomeTask.EMPTY || pick.task == HomeTask.ACCESS) && onSettings != null) {
            TextAction("설정 열기", onSettings)
        }
    }
    val base = Modifier.fillMaxWidth().keepHomeHeight(action.label == null, width)
    if (sideBySide) {
        Row(base, horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            preview(Modifier.weight(1f))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
        }
    } else {
        Column(base, verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

internal data class HomeCloudStorage(
    val usage: CloudSubscriptionStorageUsage? = null,
    val checking: Boolean = false,
    val showingLastKnownUsage: Boolean = false,
)

@Composable
internal fun rememberHomeCloudStorage(connection: CloudAccountConnection?): HomeCloudStorage {
    val observations = connection?.backupAvailability ?: return HomeCloudStorage()
    val planLookups = connection.backupPlanLookupUid ?: return HomeCloudStorage()
    if (!connection.usesProductionBackupPlan) return HomeCloudStorage()
    val account by connection.session.account.collectAsStateWithLifecycle()
    val status by connection.session.status.collectAsStateWithLifecycle()
    val observation by observations.collectAsStateWithLifecycle()
    val planLookupUid by planLookups.collectAsStateWithLifecycle()
    val storageRead by connection.storageUsage.read.collectAsStateWithLifecycle()
    val uid = account?.uid ?: return HomeCloudStorage()
    if (status.operation != null) return HomeCloudStorage()
    val snapshot = observation?.takeIf { it.uid == uid }
    val usage = snapshot?.subscriptionStorageFor(uid, System.currentTimeMillis())
    val expiry = usage?.expiresAtMillis
    var expired by remember(uid, expiry) { mutableStateOf(false) }
    LaunchedEffect(uid, expiry) {
        if (expiry == null) return@LaunchedEffect
        delay((expiry - System.currentTimeMillis()).coerceAtLeast(0L))
        expired = true
    }
    val activeUsage = usage.takeUnless { expired }
    val loading = planLookupUid == uid || storageRead?.let { it.uid == uid && it.refreshing } == true
    val awaitingFirstPlan = snapshot?.storagePlan == null && snapshot?.storageFailure?.isCloudStorageAccessDenied() != true
    return HomeCloudStorage(
        usage = activeUsage,
        checking = loading && (activeUsage != null || awaitingFirstPlan),
        showingLastKnownUsage = activeUsage != null && snapshot?.storageFailure != null,
    )
}

@Composable
private fun HomeStorageSummary(
    state: AppUiState,
    overview: HomeOverview?,
    cloudStorage: HomeCloudStorage,
    requestAccess: () -> Unit,
) {
    val total = state.totalStorageBytes
    val free = state.freeStorageBytes
    val checkingDevice = state.loading || (total == 0L && free == 0L)
    val measured = !checkingDevice && total > 0L && free in 0L..total
    val title = when {
        measured -> "내부 저장공간 ${bytesLabel(free)} 남음"
        checkingDevice -> "내부 저장공간 확인 중"
        else -> "내부 저장공간 확인 불가"
    }
    val fraction = if (measured) (total - free).toDouble() / total else null
    val caution = fraction != null && fraction >= 0.90
    val percent = fraction?.let { "${(it * 100).toInt()}%" }
    GalliCard(Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Keep the percentage with the value if the headline needs the full width.
            val showBadge = caution && maxWidth >= 290.dp * LocalDensity.current.fontScale
            Column(verticalArrangement = Arrangement.spacedBy(GalliUiMetrics.cardSpacing)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val headingStyle = MaterialTheme.typography.headlineSmall
                    Text(title, style = headingStyle, color = Ink, modifier = Modifier.weight(1f)
                        .reserveHomeText("내부 저장공간 888.8 GB 남음", headingStyle).semantics { heading() })
                    if (showBadge && percent != null) {
                        val colors = GalliTone.Caution.colors
                        Text(percent, color = colors.onContainer, style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.background(colors.container, CircleShape)
                                .padding(horizontal = 10.dp, vertical = 3.dp))
                    }
                }
                val device = when {
                    percent != null -> "${bytesLabel(total - free)} / ${bytesLabel(total)}" +
                        if (showBadge) "" else " ($percent)"
                    checkingDevice -> "확인 중"
                    else -> "확인 불가"
                }
                HomeStorageGauge("기기 저장공간 사용률", fraction?.toFloat(),
                    if (caution) GalliTone.Caution.colors.accent else Primary)
                HomeStorageValue("기기 사용량", device)
            }
        }
        HomeCloudUsage(cloudStorage)
        if (state.access == MediaAccess.PARTIAL) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("허용한 사진·동영상만 집계", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Muted)
                if (state.catalogAvailability == MediaCatalogAvailability.LOADING) {
                    Spacer(Modifier.heightIn(min = GalliUiMetrics.touchTarget).padding(10.dp)
                        .reserveHomeText("접근 변경", MaterialTheme.typography.labelLarge))
                } else if (overview != null && overview.count > 0) {
                    TextAction("접근 변경", requestAccess)
                }
            }
        }
    }
}

@Composable
private fun HomeCloudUsage(cloudStorage: HomeCloudStorage) {
    val cloudUsage = cloudStorage.usage?.takeIf {
        it.quotaBytes > 0L && it.usedBytes >= 0L && it.expiresAtMillis > System.currentTimeMillis()
    }
    if (cloudUsage == null && !cloudStorage.checking) return

    HorizontalDivider(color = Line)
    val context = LocalContext.current
    val value = cloudUsage?.let {
        val used = Formatter.formatShortFileSize(context, it.usedBytes)
        val quota = Formatter.formatShortFileSize(context, it.quotaBytes)
        val percent = (it.usedBytes.toDouble() * 100 / it.quotaBytes).toLong()
        "$used / $quota ($percent%)"
    }
    val lastKnown = !cloudStorage.checking && cloudStorage.showingLastKnownUsage
    val label = when {
        cloudStorage.checking -> "클라우드 저장공간 확인 중"
        lastKnown -> "클라우드 갱신 실패 · 이전 값"
        else -> "클라우드 저장공간"
    }
    HomeStorageValue(label, value, cloud = true, lastKnown = lastKnown)
    HomeStorageGauge("클라우드 저장공간 사용률",
        cloudUsage?.let { (it.usedBytes.toDouble() / it.quotaBytes).toFloat() }, thickness = 6.dp)
}

@Composable
private fun HomeStorageValue(
    label: String,
    value: String?,
    cloud: Boolean = false,
    lastKnown: Boolean = false,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        val labelStyle = MaterialTheme.typography.bodyMedium
        val labelModifier = if (cloud) Modifier.reserveHomeText("클라우드 저장공간 확인 중", labelStyle)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                if (lastKnown) stateDescription = "사용량을 다시 확인하지 못했습니다. 마지막으로 확인한 값입니다."
            } else Modifier
        val amount: @Composable () -> Unit = {
            val style = MaterialTheme.typography.titleSmall
            // Hangul in the loading message can be taller than the numeric value at the same font size.
            val size = Modifier.reserveHomeText("888.8 GB / 888.8 GB 사용 중", style).revealHomeValue(value == null)
            if (value == null) {
                Spacer(size.width(126.dp).height(8.dp).background(Panel, CircleShape))
            } else {
                Text(value, size, color = Ink, style = style)
            }
        }
        if (maxWidth < (if (cloud) 330.dp else 290.dp) * LocalDensity.current.fontScale) {
            Column {
                Text(label, labelModifier, color = Muted, style = labelStyle)
                amount()
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f).then(labelModifier), color = Muted, style = labelStyle)
                amount()
            }
        }
    }
}

@Composable
private fun HomeStorageDetails(
    overview: HomeOverview?,
    waiting: Boolean,
    browse: (MediaFilter) -> Unit,
    windowWidth: Dp,
    modifier: Modifier,
) {
    if (!waiting && overview?.usage.isNullOrEmpty()) return
    GalliCard(modifier.fillMaxWidth().keepHomeHeight(waiting, windowWidth)) {
        HomeGalleryHeader(overview)
        HomeGalleryBar(overview?.videoFraction)
        if (overview == null) {
            HomeMediaButton(MediaKind.VIDEO, null, null, true, browse)
            HomeMediaButton(MediaKind.PHOTO, null, null, true, browse)
            return@GalliCard
        }
        val volumes = remember(overview.usage) { overview.usage.groupBy { it.volume } }
        for ((volume, rows) in volumes) {
            if (volume != "external_primary" || volumes.size > 1) {
                Text(storageVolumeLabel(volume), style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            for (kind in listOf(MediaKind.VIDEO, MediaKind.PHOTO)) {
                val row = rows.firstOrNull { it.kind == kind }
                if (row == null && volumes.size > 1) continue
                HomeMediaButton(kind, row, row?.let(overview::share), false, browse)
            }
        }
        if (overview.reviewCount > 0 || overview.scanCount > 0) {
            HomeReviewSummary(overview, browse)
        }
    }
}

@Composable
private fun HomeGalleryHeader(overview: HomeOverview?) {
    val summary: @Composable () -> Unit = {
        HomeGalleryValueHeight(sample = { HomeGalleryTotal("888.8 GB", 888) },
            modifier = Modifier.revealHomeValue(overview == null)) {
            if (overview == null) {
                Spacer(Modifier.width(124.dp).height(8.dp).background(Panel, CircleShape))
            } else {
                HomeGalleryTotal(bytesLabel(overview.bytes), overview.count)
            }
        }
    }
    HomeGalleryPair(280.dp, trailing = summary) {
        Text("갤러리 사용량", style = MaterialTheme.typography.titleMedium, color = Ink,
            modifier = Modifier.semantics { heading() })
    }
}

@Composable
private fun HomeGalleryTotal(amount: String, count: Int) {
    Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Text(amount, color = Ink, style = MaterialTheme.typography.titleSmall)
        Text(" · ${count}개", color = Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

// Measure the reference with the same Text and layout as the visible value, and only place the visible content.
@Composable
private fun HomeGalleryValueHeight(
    sample: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(modifier = modifier, content = {
        Box { content() }
        Box(Modifier.clearAndSetSemantics {}, propagateMinConstraints = true) { sample() }
    }) { measurables, constraints ->
        val visible = measurables[0].measure(constraints)
        val reference = measurables[1].measure(constraints)
        val height = maxOf(visible.height, reference.height)
        layout(visible.width, height) { visible.placeRelative(0, (height - visible.height) / 2) }
    }
}

@Composable
private fun HomeGalleryPair(
    inlineWidth: Dp,
    trailing: @Composable () -> Unit,
    leading: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < inlineWidth * LocalDensity.current.fontScale) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                leading()
                trailing()
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { leading() }
                trailing()
            }
        }
    }
}

private fun galleryPercent(fraction: Double): String {
    val tenths = (fraction * 1000).roundToInt()
    return when {
        tenths == 0 && fraction > 0 -> "0.1% 미만"
        tenths == 1000 && fraction < 1 -> "99.9% 초과"
        tenths % 10 == 0 -> "${tenths / 10}%"
        else -> "${tenths / 10}.${tenths % 10}%"
    }
}

@Composable
private fun HomeGalleryBar(videoFraction: Double?) {
    val track = Modifier.fillMaxWidth().height(12.dp).clip(CircleShape)
    if (videoFraction == null) {
        Spacer(track.background(Panel))
        return
    }
    val photoFraction = 1.0 - videoFraction
    Row(track.semantics {
        contentDescription = "갤러리 용량 비율, 동영상 ${galleryPercent(videoFraction)}, 사진 ${galleryPercent(photoFraction)}"
    }, horizontalArrangement = Arrangement.spacedBy(1.dp)) {
        if (videoFraction > 0) Spacer(Modifier.weight(videoFraction.toFloat()).fillMaxHeight().background(Primary))
        if (photoFraction > 0) Spacer(Modifier.weight(photoFraction.toFloat()).fillMaxHeight().background(Muted))
    }
}

@Composable
private fun HomeMediaButton(
    kind: MediaKind,
    row: MediaUsage?,
    share: String?,
    waiting: Boolean,
    browse: (MediaFilter) -> Unit,
) {
    val video = kind == MediaKind.VIDEO
    val label = if (video) "동영상" else "사진"
    val tint = if (video && row != null) Primary else Muted
    val amount = row?.let { bytesLabel(it.bytes) }
    val action = if (row == null) Modifier else Modifier.semantics {
        role = Role.Button
        text = AnnotatedString("$label ${row.count}개 · $amount")
        if (share != null) stateDescription = "갤러리의 $share"
    }.plainClick {
        browse(MediaFilter(kind = kind, volume = row.volume, deviceOnly = true, sortField = SortField.SIZE))
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = GalliUiMetrics.touchTarget)
            .galliCardSurface(cornerRadius = GalliUiMetrics.buttonCorner).then(action)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GalliIcon(if (video) Icons.Outlined.Videocam else Icons.Outlined.Image, null, Modifier.size(22.dp), tint = tint)
        // Keep one spoken file summary when the visible values reflow onto a second line.
        val content = if (row == null) Modifier else Modifier.clearAndSetSemantics {}
        Box(Modifier.weight(1f).then(content)) {
            val value: @Composable () -> Unit = {
                val style = MaterialTheme.typography.bodyMedium
                HomeGalleryValueHeight(sample = { Text("888.8 MB · 100%", style = style) },
                    modifier = Modifier.revealHomeValue(waiting)) {
                    if (amount != null) {
                        Text(if (share == null) amount else "$amount · $share", style = style, color = tint)
                    } else if (waiting) {
                        Spacer(Modifier.width(96.dp).height(8.dp).background(Panel, CircleShape))
                    } else {
                        Spacer(Modifier)
                    }
                }
            }
            HomeGalleryPair(222.dp, trailing = value) {
                val title = when {
                    row != null -> "$label ${row.count}개"
                    waiting -> label
                    else -> "$label 없음"
                }
                val style = MaterialTheme.typography.titleSmall
                HomeGalleryValueHeight(sample = { Text("$label 888개", style = style) }) {
                    Text(title, style = style, color = if (row == null) Muted else Ink)
                }
            }
        }
        if (row != null) GalliIcon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = Muted)
        else Spacer(Modifier.size(18.dp))
    }
}

@Composable
private fun HomeReviewSummary(overview: HomeOverview, browse: (MediaFilter) -> Unit) {
    val top = overview.largest
    val shortcut: @Composable () -> Unit = {
        if (top != null) {
            Row(Modifier.heightIn(min = GalliUiMetrics.touchTarget)
                .galliCardSurface(cornerRadius = GalliUiMetrics.buttonCorner)
                .semantics { role = Role.Button }.plainClick { browse(top.filter) }.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Column(Modifier.weight(1f, fill = false)) {
                    val label = if (top.minimumSizeLabel == null) top.title else "${top.title} 보기"
                    Text(label, style = MaterialTheme.typography.labelLarge, color = Primary)
                    if (top.bytes != overview.reviewBytes) {
                        Text(bytesLabel(top.bytes), style = MaterialTheme.typography.bodySmall, color = Muted)
                    } else if (top.minimumSizeLabel != null) {
                        Text(top.minimumSizeLabel, style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
                GalliIcon(Icons.Outlined.ChevronRight, null, Modifier.size(16.dp), tint = Primary)
            }
        }
    }
    HomeGalleryPair(298.dp, trailing = shortcut) {
        Column {
            Text("전체 정리 후보 ${overview.reviewCount}개 · ${bytesLabel(overview.reviewBytes)}",
                style = MaterialTheme.typography.labelLarge, color = Ink)
            Text("검토 후 선택 · 중복 집계 제외", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

@Composable
private fun HomeStorageGauge(description: String, fraction: Float?, color: Color = Primary, thickness: Dp = 8.dp) {
    val fill = fraction?.coerceIn(0f, 1f)
    Box(
        Modifier.fillMaxWidth().height(thickness).clip(CircleShape).background(Panel).semantics {
            if (fill != null) {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(fill, 0f..1f)
            }
        },
    ) {
        if (fill != null && fill > 0f) {
            Box(Modifier.fillMaxWidth(fill).fillMaxHeight().background(color, CircleShape))
        }
    }
}

private const val BROWSE_TITLE = "파일 둘러보기"
private const val DUPLICATE_MEDIA_SEARCH_TITLE = "사진·동영상 중복 찾기"

private data class HomeShortcut(
    val title: String,
    val icon: Painter,
    val onClick: () -> Unit,
    val detail: String? = null,
)

@Composable
private fun HomeQuickActions(
    browse: (MediaFilter) -> Unit,
    duplicates: () -> Unit,
    modifier: Modifier = Modifier,
    twoColumns: Boolean,
    tabletTiles: Boolean = false,
) {
    val oneYearAgo = System.currentTimeMillis() - 365L * 24 * 60 * 60 * 1000
    val shortcuts = listOf(
        HomeShortcut(BROWSE_TITLE, painterResource(R.drawable.gp_home_photo), onClick = { browse(MediaFilter(deviceOnly = true)) }),
        HomeShortcut(DUPLICATE_MEDIA_SEARCH_TITLE, rememberVectorPainter(Icons.Outlined.CopyAll), onClick = duplicates),
        HomeShortcut("용량 큰 파일", painterResource(R.drawable.gp_home_large_file), detail = "100 MB 이상", onClick = {
            browse(MediaFilter(deviceOnly = true, minSizeBytes = 100L * 1024 * 1024, sortField = SortField.SIZE))
        }),
        HomeShortcut("오래된 파일", painterResource(R.drawable.gp_home_old_files), detail = "365일 이전", onClick = {
            browse(MediaFilter(
                fromDateMs = 1L, toDateMs = oneYearAgo,
                sortField = SortField.CAPTURED, sortDirection = SortDirection.ASCENDING,
            ))
        }),
    )
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (twoColumns) {
            shortcuts.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { shortcut ->
                        HomeShortcutCard(shortcut, Modifier.weight(1f), tabletTiles = tabletTiles)
                    }
                }
            }
        } else {
            shortcuts.forEach { shortcut ->
                HomeShortcutCard(shortcut, Modifier.fillMaxWidth(), compact = true)
            }
        }
    }
}

@Composable
private fun HomeShortcutCard(shortcut: HomeShortcut, modifier: Modifier = Modifier, compact: Boolean = false, tabletTiles: Boolean = false) {
    val surface = AppSurface
    if (compact) {
        Row(
            modifier.heightIn(min = 76.dp).galliCardSurface(surface)
                .semantics { role = Role.Button }.plainClick(action = shortcut.onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HomeShortcutIcon(shortcut, Modifier.size(36.dp))
            Column(Modifier.weight(1f)) {
                HomeShortcutTitle(shortcut.title, centered = false)
                shortcut.detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Muted) }
            }
            GalliIcon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = Muted)
        }
    } else {
        Column(
            modifier.heightIn(min = if (tabletTiles) 158.dp else 96.dp).galliCardSurface(surface)
                .semantics { role = Role.Button }.plainClick(action = shortcut.onClick)
                .padding(horizontal = 10.dp, vertical = if (tabletTiles) 26.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            HomeShortcutIcon(shortcut, Modifier.size(if (tabletTiles) 56.dp else 36.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                HomeShortcutTitle(shortcut.title, centered = true)
                shortcut.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
            }
        }
    }
}

@Composable
private fun HomeShortcutTitle(title: String, centered: Boolean) {
    val style = MaterialTheme.typography.titleSmall
    val alignment = if (centered) TextAlign.Center else TextAlign.Start
    if (title != DUPLICATE_MEDIA_SEARCH_TITLE && !(centered && title == BROWSE_TITLE)) {
        Text(title, style = style, color = Ink, textAlign = alignment)
        return
    }
    // Measure the actual Korean label. The generic two-line minimum can be shorter than its glyphs.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val measurer = rememberTextMeasurer()
        val naturalWidth = measurer.measure(DUPLICATE_MEDIA_SEARCH_TITLE, style, softWrap = false).size.width
        val reference = if (naturalWidth > constraints.maxWidth) {
            DUPLICATE_MEDIA_SEARCH_TITLE.replaceFirst(' ', '\n')
        } else DUPLICATE_MEDIA_SEARCH_TITLE
        val height = measurer.measure(reference, style, constraints = constraints).size.height
        val label = if (title == DUPLICATE_MEDIA_SEARCH_TITLE) reference else title
        val slot = Modifier.heightIn(min = with(LocalDensity.current) { height.toDp() })
        Box(if (label == title) slot else slot.clearAndSetSemantics { text = AnnotatedString(title) }) {
            Text(label, Modifier.fillMaxWidth(), style = style, color = Ink, textAlign = alignment)
        }
    }
}

@Composable
private fun HomeShortcutIcon(shortcut: HomeShortcut, modifier: Modifier = Modifier) {
    Icon(
        painter = shortcut.icon,
        contentDescription = null,
        tint = Ink,
        modifier = modifier,
    )
}
