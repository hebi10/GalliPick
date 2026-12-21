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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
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
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.PhotoReviewInboxPolicy
import com.hebi.gallipick.domain.SortDirection
import com.hebi.gallipick.domain.SortField
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

// The home tab only needs aggregates and a shortcut filter. Never retain the review
// lists, item paths, or the StorageOverview itself in the tab's saved state.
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
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val windowWidth = maxWidth
        val tabletLayout = maxWidth >= 940.dp * fontScale
        val wide = maxWidth >= 720.dp * fontScale
        val twoColumns = maxWidth >= 330.dp * fontScale
        val catalogReady = state.catalogAvailability == MediaCatalogAvailability.READY
        val storage = storageLoad.value.takeIf { catalogReady }
        val waiting = state.catalogAvailability == MediaCatalogAvailability.LOADING ||
            (catalogReady && state.items.isNotEmpty() && storage == null && !storageLoad.failed)
        val compact = maxHeight < 520.dp * fontScale || maxWidth < 340.dp * fontScale
        val nextAction = if (catalogReady && storageLoad.failed) {
            HomeAction("정리 후보를 확인하지 못했어요", "다시 시도", storageLoad.retry, scene = GalliScene.ERROR)
        } else homeAction(state, storage, requestAccess, openPermissionSettings, onRefresh,
            duplicates, onLargeVideos, browse)
        val mainCards: @Composable () -> Unit = {
            HomeStorageSummary(state, storage, cloudStorage, requestAccess)
            HomeWelcome(nextAction, compact, windowWidth)
        }
        val details: @Composable (Modifier) -> Unit = { modifier ->
            HomeStorageDetails(storage, waiting, browse, windowWidth, modifier)
        }
        Column(
            Modifier.align(Alignment.TopCenter).fillMaxHeight()
                .widthIn(max = 1220.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState())
                // The fixed banner and navigation are already outside the scrolling viewport.
                .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (tabletLayout) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        Modifier.weight(1.1f),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        mainCards()
                        details(Modifier)
                    }
                    HomeQuickActions(
                        browse, duplicates, Modifier.weight(1f),
                        twoColumns = true, tabletTiles = true,
                    )
                }
            } else {
                mainCards()
                if (wide) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        details(Modifier.weight(1f))
                        HomeQuickActions(browse, duplicates, Modifier.weight(1f), twoColumns = true)
                    }
                } else {
                    details(Modifier)
                    HomeQuickActions(browse, duplicates, twoColumns = twoColumns)
                }
            }
            HomeRecentActivity(state, openHistory, openTrash, resumeReview, windowWidth)
            if (openAdRemoval != null) {
                CloudActionGroup(CloudRoute.BILLING_SIGN_IN) { openAdRemoval() }
            }
        }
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
    val pendingReview = remember(waiting, resumeReview != null, state.access, state.similarGroups, state.burstGroups,
        state.reviewEntries, state.protectedFolders) {
        !waiting && resumeReview != null && PhotoReviewInboxPolicy.pending(
            state.similarGroups + state.burstGroups, state.reviewEntries, state.protectedFolders,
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
                title = "사진 검토 이어서",
                subtitle = "남김·후보·보류 상태 저장됨",
                icon = Icons.Outlined.CollectionsBookmark,
                description = "저장된 사진 검토함 이어서 열기",
                open = resumeReview,
            )
        }
    }
}

private const val SCAN_INTRO = "같은 사진과 동영상을 찾아요"

private data class HomeAction(
    val title: String,
    val label: String? = null,
    val open: () -> Unit = {},
    val detail: String? = null,
    val scene: GalliScene = GalliScene.ORGANIZE,
)

private fun AppUiState.hasEmptyGallery(overview: HomeOverview?) =
    catalogAvailability == MediaCatalogAvailability.READY && (items.isEmpty() || overview?.usage?.isEmpty() == true)

private fun homeAction(
    state: AppUiState,
    overview: HomeOverview?,
    requestAccess: () -> Unit,
    openPermissionSettings: (() -> Unit)?,
    onRefresh: () -> Unit,
    duplicates: () -> Unit,
    onLargeVideos: () -> Unit,
    browse: (MediaFilter) -> Unit,
): HomeAction {
    when (state.catalogAvailability) {
        MediaCatalogAvailability.PERMISSION_REQUIRED -> return HomeAction(
            "사진·동영상 접근이 필요합니다",
            if (openPermissionSettings == null) "사진·동영상 선택" else "앱 권한 설정",
            openPermissionSettings ?: requestAccess,
            "허용한 사진과 동영상만 표시해요. 파일을 옮길 때는 Android에서 다시 확인해요.",
            GalliScene.PROTECT,
        )
        MediaCatalogAvailability.LOADING -> return HomeAction("사진·동영상 목록 확인 중", scene = GalliScene.SEARCH)
        MediaCatalogAvailability.ERROR -> return HomeAction(
            "파일 목록을 확인하지 못했어요", "다시 시도", onRefresh,
            "다시 시도하면 기기에서 목록을 새로 읽어요.", GalliScene.ERROR,
        )
        MediaCatalogAvailability.READY -> Unit
    }
    if (state.hasEmptyGallery(overview)) {
        return if (state.access == MediaAccess.PARTIAL) {
            HomeAction("허용된 항목이 없어요", "접근 변경", requestAccess,
                "갤러리픽에서 볼 사진과 동영상을 선택해 주세요.", GalliScene.EMPTY)
        } else {
            HomeAction("기기에 사진·영상이 없어요", "목록 새로고침", onRefresh, scene = GalliScene.EMPTY)
        }
    }
    val scan = state.scan
    return when (scan.phase) {
        ScanPhase.IDLE -> HomeAction(SCAN_INTRO, "중복 검사 시작하기", duplicates)
        ScanPhase.QUEUED, ScanPhase.RUNNING -> {
            val processed = scan.completed.toLong() + scan.skipped
            val progress = if (scan.total > 0 && scan.completed >= 0 && scan.skipped >= 0 && processed <= scan.total) {
                "${scan.total}개 중 ${processed}개 처리"
            } else null
            HomeAction(
                if (scan.phase == ScanPhase.QUEUED) "중복 검사 대기 중" else "중복 검사 중",
                "진행 보기", duplicates, progress, GalliScene.SEARCH,
            )
        }
        ScanPhase.PAUSED -> HomeAction("중복 검사 일시정지", "이어서 검사", duplicates,
            scan.message.takeIf { it.isNotBlank() }, GalliScene.SEARCH)
        ScanPhase.FAILED -> HomeAction("중복 검사를 마치지 못했어요", "다시 시도", duplicates,
            scan.message.ifBlank { "검사 화면에서 다시 시도할 수 있어요." }, GalliScene.ERROR)
        ScanPhase.COMPLETE -> {
            if (overview == null) return HomeAction("중복 사본 확인 중", scene = GalliScene.SEARCH)
            val count = overview.scanCount
            val skipped = if (scan.skipped > 0) "읽지 못한 파일 ${scan.skipped}개" else null
            when {
                count > 0 -> HomeAction("중복 사본 ${count}개 · ${bytesLabel(overview.scanBytes)}",
                    "후보 ${count}개 검토", duplicates, skipped, GalliScene.COMPLETE)
                skipped != null -> HomeAction(skipped, "결과 확인", duplicates,
                    "일부 파일은 중복 여부를 확인하지 못했어요.", GalliScene.SEARCH)
                else -> {
                    val title = when {
                        overview.hasDuplicateGroups -> "보호된 중복 사본은 제외했어요"
                        state.access == MediaAccess.PARTIAL -> "허용한 파일 중에 중복이 없어요"
                        else -> "중복 파일이 없어요"
                    }
                    val scene = if (overview.hasDuplicateGroups) GalliScene.PROTECT else GalliScene.COMPLETE
                    if (overview.hasLargeVideo) HomeAction(title, "큰 동영상 검토", onLargeVideos, scene = scene)
                    else HomeAction(title, "파일 둘러보기", { browse(MediaFilter(deviceOnly = true)) }, scene = scene)
                }
            }
        }
    }
}

@Composable
private fun HomeWelcome(action: HomeAction, compact: Boolean, windowWidth: Dp) {
    val headingStyle = MaterialTheme.typography.titleSmall
    GalliCard(Modifier.fillMaxWidth().keepHomeHeight(action.label == null, windowWidth)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            GalliIllustration(action.scene, Modifier.size(if (compact) 48.dp else 72.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(action.title, style = headingStyle, color = Ink, modifier = Modifier.fillMaxWidth()
                    .reserveHomeText(SCAN_INTRO, headingStyle).semantics { heading() })
                if (!compact) HomeActionButton(action)
            }
        }
        action.detail?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.fillMaxWidth())
        }
        if (compact) HomeActionButton(action)
    }
}

@Composable
private fun HomeActionButton(action: HomeAction) {
    val labelStyle = MaterialTheme.typography.titleSmall
    if (action.label != null) {
        ActionButton(action.label, action.open, Modifier.fillMaxWidth(), filled = true, labelStyle = labelStyle)
    } else {
        Spacer(Modifier.fillMaxWidth().heightIn(min = GalliUiMetrics.touchTarget)
            .background(Panel, MaterialTheme.shapes.small).padding(horizontal = 15.dp, vertical = 11.dp)
            .reserveHomeText("중복 검사 시작하기", labelStyle))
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
                } else if (!state.hasEmptyGallery(overview)) {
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
