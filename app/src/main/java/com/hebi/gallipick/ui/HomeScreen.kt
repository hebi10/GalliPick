package com.hebi.gallipick.ui

import android.text.format.Formatter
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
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
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val tabletLayout = maxWidth >= 940.dp * fontScale
        val wide = maxWidth >= 720.dp * fontScale
        val twoColumns = maxWidth >= 330.dp * fontScale
        val recent = remember(state.cleanupHistory) { state.cleanupHistory.maxByOrNull { it.occurredAtMs } }
        val storageLoad = rememberOverviewLoad(state)
        val storage = storageLoad.value
        val compact = maxHeight < 520.dp * fontScale || maxWidth < 340.dp * fontScale
        val nextAction = if (storageLoad.failed) {
            HomeAction("정리 후보를 확인하지 못했어요", "다시 시도", storageLoad.retry, scene = GalliScene.ERROR)
        } else homeAction(state, storage, requestAccess, openPermissionSettings, onRefresh,
            duplicates, onLargeVideos, browse)
        val mainCards: @Composable () -> Unit = {
            HomeStorageSummary(state, storage, requestAccess)
            HomeWelcome(nextAction, compact)
        }
        Column(
            Modifier.align(Alignment.TopCenter).fillMaxHeight()
                .widthIn(max = 1220.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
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
                        HomeStorageDetails(storage, browse, cloudStorage)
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
                        HomeStorageDetails(storage, browse, cloudStorage, Modifier.weight(1f))
                        HomeQuickActions(browse, duplicates, Modifier.weight(1f), twoColumns = true)
                    }
                } else {
                    HomeStorageDetails(storage, browse, cloudStorage)
                    HomeQuickActions(browse, duplicates, twoColumns = twoColumns)
                }
            }
            if (recent != null && openHistory != null) {
                val action = if (recent.action == CleanupHistoryAction.RESTORE) "복원" else "휴지통 이동"
                CleanupNavigationRow("최근 정리 내역", "$action ${recent.confirmedCount}개 · ${dateLabel(recent.occurredAtMs)}",
                    Icons.Outlined.History, "최근 정리 기록 보기", openHistory)
            }
            if (state.trashed.isNotEmpty() && openTrash != null) {
                CleanupNavigationRow("휴지통·복원", "접근 가능한 파일 ${state.trashed.size}개",
                    Icons.Outlined.RestoreFromTrash, "홈에서 휴지통 열기", openTrash)
            }
            val pendingReview = remember(resumeReview != null, state.access, state.similarGroups, state.burstGroups,
                state.reviewEntries, state.protectedFolders) {
                resumeReview != null && state.access != MediaAccess.NONE && PhotoReviewInboxPolicy.pending(
                    state.similarGroups + state.burstGroups, state.reviewEntries, state.protectedFolders,
                )
            }
            if (resumeReview != null && pendingReview) {
                CleanupNavigationRow(
                    title = "사진 검토 이어서",
                    subtitle = "남김·정리 후보·검토 보류 상태가 저장되어 있습니다.",
                    icon = Icons.Outlined.CollectionsBookmark,
                    description = "저장된 사진 검토함 이어서 열기",
                    open = resumeReview,
                )
            }
            if (openAdRemoval != null) {
                CloudActionGroup(CloudRoute.BILLING_SIGN_IN) { openAdRemoval() }
            }
        }
    }
}

private data class HomeAction(
    val title: String,
    val label: String? = null,
    val open: () -> Unit = {},
    val detail: String? = null,
    val scene: GalliScene = GalliScene.ORGANIZE,
)

private fun AppUiState.hasEmptyGallery(overview: StorageOverview?) =
    catalogAvailability == MediaCatalogAvailability.READY && (items.isEmpty() || overview?.usage?.isEmpty() == true)

private fun homeAction(
    state: AppUiState,
    overview: StorageOverview?,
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
            "기기 안의 파일을 살펴보려면 접근을 허용해 주세요. 파일 이동 전에는 Android 확인창에서 다시 승인합니다.",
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
            HomeAction("허용된 항목이 없어요", "접근 변경", requestAccess, scene = GalliScene.EMPTY)
        } else {
            HomeAction("기기에 사진·영상이 없어요", "목록 새로고침", onRefresh, scene = GalliScene.EMPTY)
        }
    }
    val scan = state.scan
    return when (scan.phase) {
        ScanPhase.IDLE -> HomeAction("중복 검사를 시작해 보세요", "중복 검사 시작하기", duplicates)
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
        ScanPhase.PAUSED -> HomeAction("중복 검사를 이어갈 수 있어요", "이어서 검사", duplicates,
            scan.message.ifBlank { "중복 검사가 일시정지됐어요." }, GalliScene.SEARCH)
        ScanPhase.FAILED -> HomeAction("중복 검사를 마치지 못했어요", "다시 시도", duplicates,
            scan.message.ifBlank { "검사 화면에서 다시 시도할 수 있어요." }, GalliScene.ERROR)
        ScanPhase.COMPLETE -> {
            if (overview == null) return HomeAction("중복 사본 확인 중", scene = GalliScene.SEARCH)
            val count = overview.scanCopies.size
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
                    if (overview.hasLargeVideo) HomeAction(title, "큰 동영상 보기", onLargeVideos, scene = scene)
                    else HomeAction(title, "파일 둘러보기", { browse(MediaFilter(deviceOnly = true)) }, scene = scene)
                }
            }
        }
    }
}

@Composable
private fun HomeWelcome(action: HomeAction, compact: Boolean) {
    GalliCard(Modifier.fillMaxWidth()) {
        GalliIllustration(action.scene, Modifier.align(Alignment.CenterHorizontally).size(if (compact) 52.dp else 104.dp))
        Text(action.title, style = MaterialTheme.typography.headlineSmall, color = Ink,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().semantics { heading() })
        action.detail?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = Muted,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
        action.label?.let {
            ActionButton(it, action.open, Modifier.fillMaxWidth(), filled = true,
                labelStyle = MaterialTheme.typography.titleSmall)
        }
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
    overview: StorageOverview?,
    requestAccess: () -> Unit,
) {
    val total = state.totalStorageBytes
    val free = state.freeStorageBytes
    val measured = total > 0L && free in 0L..total
    val title = when {
        measured -> "내부 저장공간 ${bytesLabel(free)} 남음"
        total == 0L && free == 0L -> "내부 저장공간 확인 중"
        else -> "내부 저장공간 확인 불가"
    }
    val gallery = when (state.catalogAvailability) {
        MediaCatalogAvailability.PERMISSION_REQUIRED -> "접근 필요"
        MediaCatalogAvailability.LOADING -> "확인 중"
        MediaCatalogAvailability.ERROR -> "확인 불가"
        MediaCatalogAvailability.READY -> if (overview == null) "확인 중" else bytesLabel(
            overview.usage.fold(0L) { sum, row -> sum + row.bytes.coerceAtMost(Long.MAX_VALUE - sum) },
        )
    }
    GalliCard(Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.headlineSmall, color = Ink, modifier = Modifier.semantics { heading() })
        if (measured) {
            val used = total - free
            val fraction = used.toDouble() / total
            HomeStorageGauge("기기 저장공간 사용률", fraction.toFloat())
            HorizontalDivider(color = Line)
            HomeStorageValue("기기 사용량", "${bytesLabel(used)} / ${bytesLabel(total)} (${(fraction * 100).toInt()}%)")
        }
        HomeStorageValue("갤러리 합계", gallery)
        if (state.access == MediaAccess.PARTIAL) {
            Text("허용한 사진·동영상만 집계", style = MaterialTheme.typography.bodyMedium, color = Muted)
            if (state.catalogAvailability != MediaCatalogAvailability.LOADING && !state.hasEmptyGallery(overview)) {
                TextAction("접근 변경", requestAccess, Modifier.align(Alignment.End))
            }
        } else if (overview != null && overview.usage.isNotEmpty()) {
            Text("접근 가능한 미디어 ${overview.usage.sumOf { it.count }}개",
                style = MaterialTheme.typography.bodyMedium, color = Muted)
        }
    }
}

@Composable
private fun HomeStorageValue(label: String, value: String) {
    BoxWithConstraints(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        if (maxWidth < 290.dp * LocalDensity.current.fontScale) {
            Column {
                Text(label, color = Muted, style = MaterialTheme.typography.bodyMedium)
                Text(value, color = Ink, style = MaterialTheme.typography.titleSmall)
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.bodyMedium)
                Text(value, color = Ink, style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

@Composable
private fun HomeStorageDetails(
    overview: StorageOverview?,
    browse: (MediaFilter) -> Unit,
    cloudStorage: HomeCloudStorage,
    modifier: Modifier = Modifier,
) {
    val cloudUsage = cloudStorage.usage?.takeIf { it.quotaBytes > 0L }
    val hasUsage = !overview?.usage.isNullOrEmpty()
    if (!hasUsage && cloudUsage == null && !cloudStorage.checking) return
    GalliCard(modifier.fillMaxWidth()) {
        if (overview != null && hasUsage) {
            Text("갤러리 사용량", style = MaterialTheme.typography.titleMedium, color = Ink,
                modifier = Modifier.semantics { heading() })
            val volumes = remember(overview.usage) { overview.usage.groupBy { it.volume } }
            for ((volume, rows) in volumes) {
                if (volume != "external_primary" || volumes.size > 1) {
                    Text(storageVolumeLabel(volume), style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                rows.forEach { row ->
                    val label = if (row.kind == MediaKind.VIDEO) "동영상" else "사진"
                    Row(Modifier.fillMaxWidth().heightIn(min = GalliUiMetrics.touchTarget)
                        .semantics { role = Role.Button }.plainClick {
                            browse(MediaFilter(kind = row.kind, volume = volume, deviceOnly = true, sortField = SortField.SIZE))
                        }, verticalAlignment = Alignment.CenterVertically) {
                        Text("$label ${row.count}개 · ${bytesLabel(row.bytes)}", Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall, color = Ink)
                        GalliIcon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp))
                    }
                }
            }
            if (overview.review.isNotEmpty() || overview.scanCopies.isNotEmpty()) {
                Text("전체 정리 후보 ${overview.review.size}개 · ${bytesLabel(overview.reviewBytes)} · 중복 집계 제외",
                    style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
            overview.largest?.let { top ->
                val bytes = remember(top) { FolderStoragePolicy.sumSizes(top.items) }
                TextAction("${top.title} · 후보 ${bytesLabel(bytes)} · 전체 보기", { browse(top.filter) })
            }
        }
        if (cloudUsage != null || cloudStorage.checking) {
            if (hasUsage) HorizontalDivider(color = Line)
            val checkingLabel = "클라우드 저장공간 확인 중"
            if (cloudUsage == null) {
                HomeStorageHeading(Icons.Outlined.Cloud, "클라우드 저장공간", checkingLabel)
            } else {
                val context = LocalContext.current
                val cloudUsed = Formatter.formatShortFileSize(context, cloudUsage.usedBytes)
                val cloudQuota = Formatter.formatShortFileSize(context, cloudUsage.quotaBytes)
                val cloudPercent = (cloudUsage.usedBytes.toDouble() * 100 / cloudUsage.quotaBytes).toLong()
                val cloudFraction = (cloudUsage.usedBytes.toDouble() / cloudUsage.quotaBytes).toFloat()
                HomeStorageHeading(Icons.Outlined.Cloud, "클라우드 저장공간", "$cloudUsed / $cloudQuota ($cloudPercent%)")
                HomeStorageGauge("클라우드 저장공간 사용률", cloudFraction)
                when {
                    cloudStorage.checking -> CloudStatusMessage(checkingLabel)
                    cloudStorage.showingLastKnownUsage ->
                        CloudStatusMessage("사용량을 다시 확인하지 못했습니다. 마지막으로 확인한 값입니다.")
                }
            }
        }
    }
}

@Composable
private fun HomeStorageGauge(description: String, fraction: Float?) {
    val fill = fraction?.coerceIn(0f, 1f)
    Box(
        Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(Panel).semantics {
            if (fill != null) {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(fill, 0f..1f)
            }
        },
    ) {
        if (fill != null && fill > 0f) {
            Box(Modifier.fillMaxWidth(fill).fillMaxHeight().background(Primary, CircleShape))
        }
    }
}

@Composable
private fun HomeStorageHeading(icon: ImageVector, title: String, usage: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(46.dp).background(Panel, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            GalliIcon(icon, null, Modifier.size(24.dp), tint = Primary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(usage, style = MaterialTheme.typography.bodyMedium, color = Muted)
        }
    }
}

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
        HomeShortcut("파일 둘러보기", painterResource(R.drawable.gp_home_photo), onClick = { browse(MediaFilter(deviceOnly = true)) }),
        HomeShortcut(DUPLICATE_MEDIA_SEARCH_TITLE, rememberVectorPainter(Icons.Outlined.CopyAll), onClick = duplicates),
        HomeShortcut("용량 큰 파일", painterResource(R.drawable.gp_home_large_file), detail = "100 MB 이상", onClick = {
            browse(MediaFilter(deviceOnly = true, minSizeBytes = 100L * 1024 * 1024, sortField = SortField.SIZE))
        }),
        HomeShortcut("오래된 파일", painterResource(R.drawable.gp_home_old_files), onClick = {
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
            HomeShortcutIcon(shortcut, Modifier.size(48.dp))
            Column(Modifier.weight(1f)) {
                Text(shortcut.title, style = MaterialTheme.typography.titleSmall, color = Ink)
                shortcut.detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Muted) }
            }
            GalliIcon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = Muted)
        }
    } else {
        Column(
            modifier.heightIn(min = if (tabletTiles) 158.dp else 124.dp).galliCardSurface(surface)
                .semantics { role = Role.Button }.plainClick(action = shortcut.onClick)
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            HomeShortcutIcon(shortcut, Modifier.size(56.dp))
            Text(
                shortcut.title, style = MaterialTheme.typography.titleSmall, color = Ink,
                textAlign = TextAlign.Center,
            )
            shortcut.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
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
