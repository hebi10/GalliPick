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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val tabletLayout = maxWidth >= 940.dp * fontScale
        val wide = maxWidth >= 720.dp * fontScale
        val twoColumns = maxWidth >= 330.dp * fontScale
        val recent = remember(state.cleanupHistory) { state.cleanupHistory.maxByOrNull { it.occurredAtMs } }
        val ready = state.catalogAvailability == MediaCatalogAvailability.READY
        val storage = remember(ready, state.items, state.duplicates, state.duplicateKeepers,
            state.protectedFolders, state.reviewEntries, state.scan.phase) { mutableStateOf<StorageOverview?>(null) }
        LaunchedEffect(storage) {
            if (ready) storage.value = withContext(Dispatchers.Default) { storageOverview(state) }
        }
        val permissionNotice: @Composable () -> Unit = {
            if (state.access == MediaAccess.NONE) HomePermissionNotice(requestAccess, openPermissionSettings)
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
                        HomeWelcome(state, storage.value, cleanup, duplicates)
                        permissionNotice()
                        HomeStorageSummary(state, storage.value, browse, cloudStorage)
                    }
                    HomeQuickActions(
                        browse, duplicates, Modifier.weight(1f),
                        twoColumns = true, tabletTiles = true,
                    )
                }
            } else {
                HomeWelcome(state, storage.value, cleanup, duplicates)
                permissionNotice()
                if (wide) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        HomeStorageSummary(state, storage.value, browse, cloudStorage, Modifier.weight(1f))
                        HomeQuickActions(browse, duplicates, Modifier.weight(1f), twoColumns = true)
                    }
                } else {
                    HomeStorageSummary(state, storage.value, browse, cloudStorage)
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
            val reviewGroups = state.similarGroups + state.burstGroups
            if (resumeReview != null && state.access != MediaAccess.NONE &&
                PhotoReviewInboxPolicy.pending(reviewGroups, state.reviewEntries, state.protectedFolders)) {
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

@Composable
private fun HomePermissionNotice(requestAccess: () -> Unit, openPermissionSettings: (() -> Unit)?) {
    GalliCard(Modifier.fillMaxWidth()) {
        Text("사진·동영상 접근이 필요합니다", style = MaterialTheme.typography.titleSmall)
        Text(
            "기기 안의 파일을 살펴보려면 접근을 허용해 주세요. 파일 이동 전에는 Android 확인창에서 다시 승인합니다.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        ActionButton(if (openPermissionSettings == null) "사진·동영상 선택" else "앱 권한 설정",
            openPermissionSettings ?: requestAccess, Modifier.fillMaxWidth(), filled = true)
    }
}

@Composable
private fun HomeWelcome(state: AppUiState, overview: StorageOverview?, cleanup: () -> Unit, duplicates: () -> Unit) {
    val result = overview?.duplicateCopies?.takeIf { state.scan.phase == ScanPhase.COMPLETE }
        ?.let { it.size to FolderStoragePolicy.sumSizes(it) }
    val headingText = when {
        result == null -> "사진과 영상을\n깔끔하게 정리"
        result.first == 0 -> "중복 정리 후보 없음"
        else -> "중복 정리 후보 ${result.first}개"
    }
    val description = when {
        overview != null && state.scan.phase == ScanPhase.IDLE -> "중복 검사 전 · 정리 도구에서 검사를 시작하세요."
        result == null -> "정리 도구에서 남길 파일을 직접 고르세요."
        result.first == 0 -> "최근 검사에서 정리할 수 있는 사본이 없습니다."
        else -> "최근 검사 기준 · 후보 용량 ${bytesLabel(result.second)}"
    }
    val actionText = if (result == null) "정리 도구 보기" else "중복 결과 보기"
    val onOpen = if (result == null) cleanup else duplicates
    BoxWithConstraints(Modifier.fillMaxWidth().galliCardSurface(Panel)) {
        val stacked = maxWidth < 350.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        if (stacked) {
            Column(
                Modifier.fillMaxWidth().padding(GalliUiMetrics.cardPadding),
                verticalArrangement = Arrangement.spacedBy(GalliUiMetrics.cardSpacing),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GalliIllustration(GalliScene.ORGANIZE, Modifier.size(72.dp))
                    Text(
                        headingText,
                        style = MaterialTheme.typography.headlineSmall,
                        color = Ink,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                }
                Text(description, style = MaterialTheme.typography.bodySmall, color = Muted)
                ActionButton(
                    actionText, onOpen, Modifier.fillMaxWidth(),
                    filled = true, icon = Icons.Outlined.ArrowForward,
                )
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(GalliUiMetrics.cardPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                GalliIllustration(GalliScene.ORGANIZE, Modifier.size(92.dp))
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(GalliUiMetrics.cardSpacing),
                ) {
                    Text(
                        headingText,
                        style = MaterialTheme.typography.headlineSmall,
                        color = Ink,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(description, style = MaterialTheme.typography.bodySmall, color = Muted)
                    ActionButton(
                        actionText, onOpen, Modifier.widthIn(max = 260.dp).fillMaxWidth(),
                        filled = true, icon = Icons.Outlined.ArrowForward,
                    )
                }
            }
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
    browse: (MediaFilter) -> Unit,
    cloudStorage: HomeCloudStorage,
    modifier: Modifier = Modifier,
) {
    val total = state.totalStorageBytes.coerceAtLeast(0L)
    val used = (total - state.freeStorageBytes).coerceIn(0L, total)
    val usedFraction = if (total > 0L) (used.toFloat() / total).coerceIn(0f, 1f) else 0f
    val usedPercent = (usedFraction * 100f).toInt()
    val mediaCountReady = state.access != MediaAccess.NONE && state.catalogError == null && !state.loading &&
        (state.catalogReady || state.items.isNotEmpty())
    Column(
        modifier.galliCardSurface(AppSurface).padding(GalliUiMetrics.cardPadding),
        verticalArrangement = Arrangement.spacedBy(GalliUiMetrics.cardSpacing),
    ) {
        val deviceUsage = if (total > 0L) {
            "${bytesLabel(used)} / ${bytesLabel(total)} ($usedPercent%)"
        } else {
            "기기 저장공간 확인 중"
        }
        HomeStorageHeading(Icons.Outlined.Storage, "기기 저장공간", deviceUsage)
        HomeStorageGauge("기기 저장공간 사용률", usedFraction.takeIf { total > 0L })
        Text(
            when {
                state.access == MediaAccess.NONE -> "접근을 허용하면 관리할 파일을 확인할 수 있습니다."
                state.catalogError != null -> "기기 파일 수를 확인하지 못했습니다."
                !mediaCountReady -> "사진·동영상 목록 확인 중"
                state.access == MediaAccess.PARTIAL -> "선택해 허용한 미디어 " + state.items.size + "개"
                else -> "접근 가능한 미디어 " + state.items.size + "개"
            },
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        if (total > 0) {
            Text("내부 저장공간 ${bytesLabel(total - used)} 남음", style = MaterialTheme.typography.titleSmall, color = Ink)
        }
        if (overview != null && overview.usage.isNotEmpty()) {
            HorizontalDivider(color = Line)
            Text(if (state.access == MediaAccess.PARTIAL) "허용한 항목 기준" else "갤러리 사용량",
                style = MaterialTheme.typography.labelMedium, color = Muted)
            for ((volume, rows) in overview.usage.groupBy { it.volume }) {
                if (volume != "external_primary" || overview.usage.any { it.volume != volume }) {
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
            overview.largest?.let { top ->
                Text("검토 후보 ${bytesLabel(FolderStoragePolicy.sumSizes(overview.review))} · 중복 집계 제외",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
                TextAction("${top.title} · 후보 ${bytesLabel(FolderStoragePolicy.sumSizes(top.items))} · 전체 보기", { browse(top.filter) })
            }
        }
        val cloudUsage = cloudStorage.usage?.takeIf { it.quotaBytes > 0L }
        if (cloudUsage != null || cloudStorage.checking) {
            HorizontalDivider(color = Line)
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
        HomeShortcut("파일 둘러보기", painterResource(R.drawable.gp_home_photo), onClick = { browse(MediaFilter()) }),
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
            Text(shortcut.title, style = MaterialTheme.typography.titleSmall, color = Ink, modifier = Modifier.weight(1f))
            shortcut.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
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
