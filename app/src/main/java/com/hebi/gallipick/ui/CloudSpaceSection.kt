package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.data.MediaRepository
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudBackupAccessObservation
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.data.cloud.CloudSpaceAnalysis
import com.hebi.gallipick.data.cloud.CloudSpaceBackupProof
import com.hebi.gallipick.domain.CloudSpaceMatchedFiles
import com.hebi.gallipick.domain.CloudSpacePolicy
import com.hebi.gallipick.domain.CloudSpaceRecommendations
import com.hebi.gallipick.domain.CloudSpaceTarget
import com.hebi.gallipick.domain.MediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val CLOUD_SPACE_PAGE_SIZE = 20
private const val CLOUD_SPACE_SELECTION_LIMIT = 5

internal fun CloudBackupAccessObservation.allowsCloudSpaceReview(
    owner: String, production: Boolean, nowMillis: Long,
): Boolean = uid == owner && access != null && mayReadCatalog == true && checkFailure == null &&
    (!production || hasConfirmedCatalogAccess || cloudSubscriptionExpiresAtMillis?.let { it > nowMillis } == true)

// Read the live session again at the review and Android approval boundaries.
internal fun CloudAccountConnection.canReviewCloudSpace(uid: String): Boolean {
    if (uid.isBlank() || session.account.value?.uid != uid || session.status.value.operation != null) return false
    val configured = backupAvailability ?: return backup != null
    return configured.value?.allowsCloudSpaceReview(uid, usesProductionBackupPlan, System.currentTimeMillis()) == true
}

internal fun CloudSpaceRecommendations.canReviewDeviceCopies(selected: List<MediaItem>): Boolean =
    selected.size in 1..CLOUD_SPACE_SELECTION_LIMIT && selected.distinctBy { it.uri }.size == selected.size &&
        selected.all { item ->
            item.generationModified > 0L && candidates.any { it.verifiedBackup && CloudSpacePolicy.sameOriginal(it.file, item) }
        }

@Composable
internal fun CloudSpaceSection(
    connection: CloudAccountConnection,
    state: AppUiState,
    repository: MediaRepository,
    onReview: (List<MediaItem>, String, CloudBackupNamespace) -> Unit,
    loadVerifiedBackups: suspend (String) -> Set<CloudSpaceBackupProof>,
) {
    val account by connection.session.account.collectAsStateWithLifecycle()
    val uid = account?.uid ?: return
    val status by connection.session.status.collectAsStateWithLifecycle()
    val generation = status.generation
    val observation = connection.backupAvailability?.collectAsStateWithLifecycle()?.value
    val backup = connection.backup ?: return
    val revision by backup.catalogRevision.collectAsStateWithLifecycle()
    val expectedRevision = revision
    val access = backup.accessFor(uid)
    val maximum = access?.maximumManualOriginalBytes(System.currentTimeMillis()) ?: 0L
    val canRead = access != null && maximum > 0L && connection.canReviewCloudSpace(uid)
    val load = if (canRead && state.access == MediaAccess.FULL) rememberOverviewLoad(state) else OverviewLoad()
    val overview = load.value
    key(uid, generation, expectedRevision, observation, access, maximum, overview) {
        CloudAccountCard {
            Text("2단계 · 기기 사본 검토", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            Text("이미 백업한 원본과 기기 파일을 비교합니다. 비교만으로는 파일을 업로드하거나 옮기지 않습니다.",
                style = MaterialTheme.typography.bodyMedium)
            when {
                status.operation != null -> CloudStatusMessage("계정을 확인하고 있습니다.")
                access == null || !canRead ->
                    CloudStatusMessage("보관함 읽기 권한을 확인할 수 없습니다. 보관 탭에서 계정과 연결 상태를 확인해 주세요.")
                state.access != MediaAccess.FULL ->
                    CloudStatusMessage("기기 사본을 검토하려면 앱 권한 설정에서 사진·동영상 전체 접근을 허용해 주세요.")
                state.catalogError != null -> CloudStatusMessage("기기 파일을 읽지 못했습니다. 파일 목록을 새로고침해 주세요.")
                load.failed -> {
                    CloudStatusMessage("보호 및 보관 설정을 확인하지 못해 기기 사본을 유지합니다.")
                    TextAction("정리 후보 다시 확인", load.retry)
                }
                overview == null -> CloudStatusMessage("기기 파일과 보호 설정을 확인하고 있습니다.")
                else -> {
                    val eligible = remember(overview) {
                        val allowed = overview.eligible.mapTo(hashSetOf()) { it.uri }
                        CloudSpacePolicy.eligible(state.items, state.protectedFolders, state.duplicateKeepers.values.toSet())
                            .filter { it.uri in allowed && backup.canKeepCloudOnly(it, uid) }
                    }
                    CloudSpaceControls(repository, eligible, maximum, {
                        repository.catalogReady.value && connection.canReviewCloudSpace(uid) &&
                            connection.session.status.value.generation == generation &&
                            backup.catalogRevision.value == expectedRevision && backup.accessFor(uid) == access &&
                            access.maximumManualOriginalBytes(System.currentTimeMillis()) == maximum
                    }, { onReview(it, uid, access.namespace) }) { loadVerifiedBackups(uid) }
                }
            }
        }
    }
}

@Composable
private fun CloudSpaceControls(
    repository: MediaRepository,
    eligible: List<MediaItem>,
    maximum: Long,
    current: () -> Boolean,
    onReview: (List<MediaItem>) -> Unit,
    load: suspend () -> Set<CloudSpaceBackupProof>,
) {
    val context = LocalContext.current
    val analysis = remember(context, repository) { CloudSpaceAnalysis(context, repository) }
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf(CloudSpaceTarget.FIVE_GB) }
    var job by remember { mutableStateOf<Job?>(null) }
    var matched by remember { mutableStateOf<CloudSpaceMatchedFiles?>(null) }
    var message by remember { mutableStateOf("") }
    var verifiedOnly by remember { mutableStateOf(true) }
    Text("즐겨찾기, 보호된 파일과 남겨 두기로 한 파일은 제외합니다.",
        color = Muted, style = MaterialTheme.typography.bodySmall)
    if (eligible.isEmpty()) {
        CloudStatusMessage("현재 비교할 수 있는 파일이 없습니다.")
        return
    }
    val previous = matched?.takeIf { it.scannedCount < it.matchingSizeCount }
    Text("영상 최대 ${bytesLabel(maximum)} · 사진 최대 64 MiB. 큰 영상은 하나씩 확인합니다.",
        color = Muted, style = MaterialTheme.typography.bodySmall)
    if (job != null) {
        CloudStatusMessage("보관함과 기기 원본의 크기와 SHA-256을 비교하고 있습니다.")
        TextAction("원본 비교 중 · 중지", { job?.cancel() })
        return
    }
    // After an interrupted scan, keep completed attempts only for resuming the next page.
    val page = matched.takeIf { message.isEmpty() }
    val changed = "계정이나 파일 상태가 바뀌었습니다. 원본을 다시 비교해 주세요."
    ActionButton(if (previous == null) "검증된 백업과 비교" else "다음 묶음 비교", {
        if (job != null) return@ActionButton
        message = ""
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (!current()) {
                    matched = null
                    message = changed
                    return@launch
                }
                val result = withTimeoutOrNull(1_800_000L) {
                    analysis.matchOnDevice(eligible, load(), previous, maximum, current)
                }
                when {
                    !current() -> {
                        matched = null
                        message = changed
                    }
                    result == null -> message = "비교 시간이 초과됐습니다. 다시 비교한 뒤 이동을 검토해 주세요."
                    else -> matched = result
                }
            } catch (cancel: CancellationException) {
                if (current()) message = "비교를 중지했습니다. 다시 비교한 뒤 이동을 검토해 주세요."
                else {
                    matched = null
                    message = changed
                }
                throw cancel
            } catch (error: Exception) {
                matched = null
                message = when (cloudCatalogIssue(error)) {
                    CloudCatalogIssue.ACCOUNT_RESTRICTED, CloudCatalogIssue.AUTH_REQUIRED ->
                        "보관함을 읽을 수 없습니다. Google 계정과 읽기 권한을 확인해 주세요."
                    CloudCatalogIssue.CONNECTION, CloudCatalogIssue.TIMEOUT ->
                        "보관함에 연결하지 못했습니다. 인터넷 연결을 확인한 뒤 다시 비교해 주세요."
                    CloudCatalogIssue.TEMPORARY_FAILURE ->
                        "보관함 또는 기기 파일을 확인하지 못했습니다. 잠시 후 다시 비교해 주세요."
                }
            } finally {
                job = null
            }
        }
        job?.start()
    }, Modifier.fillMaxWidth(), filled = page == null)
    if (message.isNotEmpty()) CloudStatusMessage(message)
    if (page != null) {
        if (page.matchingSizeCount == 0) {
            CloudStatusMessage("백업 원본과 크기가 같은 기기 파일이 없습니다.")
        } else {
            CloudStatusMessage("같은 크기 ${page.matchingSizeCount}개 중 ${page.scannedCount}개 비교 시도 · 원본 일치 ${page.files.size}개")
            val unverified = page.scannedCount - page.files.size
            if (unverified > 0) {
                Text("원본이 다르거나 확인에 실패한 ${unverified}개는 이동할 수 없습니다.",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (verifiedOnly && page.files.isEmpty()) Text("이동 검토 가능 0개", style = MaterialTheme.typography.titleSmall)
    }
    TextAction(if (verifiedOnly) "미확인 오래된 파일도 보기" else "백업 확인 파일만 보기", { verifiedOnly = !verifiedOnly })
    if (verifiedOnly && page?.files.isNullOrEmpty()) return
    val result = remember(page, eligible, target, verifiedOnly) {
        val verified = page?.files.orEmpty()
        val uris = verified.mapTo(hashSetOf()) { it.uri }
        val pool = if (verifiedOnly) eligible.filter { it.uri in uris } else eligible
        CloudSpacePolicy.recommend(pool, verified, target, System.currentTimeMillis())
    }
    if (result.candidates.isEmpty()) {
        CloudStatusMessage("조회할 오래된 파일이 없습니다.")
        return
    }
    FilterDropdown("목표 용량", target.label, CloudSpaceTarget.entries.map { it to it.label }) { target = it }
    var selected by remember(result) { mutableStateOf(emptyList<MediaItem>()) }
    var limit by remember(result) { mutableStateOf(CLOUD_SPACE_PAGE_SIZE) }
    val verifiedCount = remember(result) { result.candidates.count { it.verifiedBackup } }
    Text("이동 검토 가능 ${verifiedCount}개 · ${bytesLabel(result.verifiedBackupBytes)}",
        style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
    if (result.candidates.size > verifiedCount) {
        Text("백업 미확인 ${result.candidates.size - verifiedCount}개 · ${bytesLabel(result.potentialBytes - result.verifiedBackupBytes)} · 조회만 가능",
            color = Muted, style = MaterialTheme.typography.bodySmall)
    }
    if (verifiedCount > 0) {
        if (target.bytes?.let { result.verifiedBackupBytes < it } == true) {
            Text("확인된 용량이 목표보다 적습니다.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        CloudStatusMessage("${selected.size}개 선택 · 한 번에 최대 ${CLOUD_SPACE_SELECTION_LIMIT}개")
    }
    result.candidates.take(limit).forEach { candidate ->
        val file = candidate.file
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            MediaThumbnail(file, Modifier.size(52.dp))
            Column(Modifier.weight(1f)) {
                Text(file.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                val status = if (candidate.verifiedBackup) "원본 일치" else "백업 미확인 · 조회만"
                Text("${bytesLabel(file.sizeBytes)} · $status", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            if (candidate.verifiedBackup) {
                val checked = file in selected
                SelectBox(checked, checked || selected.size < CLOUD_SPACE_SELECTION_LIMIT,
                    "${file.displayName} 기기 사본 이동 검토 선택", {
                        if (file in selected) selected = selected - file
                        else if (selected.size < CLOUD_SPACE_SELECTION_LIMIT) selected = selected + file
                    })
            }
        }
    }
    if (result.candidates.size > limit) TextAction("후보 더 보기", { limit += CLOUD_SPACE_PAGE_SIZE })
    if (selected.isNotEmpty()) {
        Text("클라우드 원본을 다시 확인하고 Android 승인 후 기기 사본만 휴지통으로 옮깁니다. 클라우드 원본은 유지됩니다.",
            style = MaterialTheme.typography.bodyMedium)
        CloudPrimaryAction("기기 사본 ${selected.size}개 이동 검토", {
            if (job == null && message.isEmpty() && page != null && matched === page &&
                current() && result.canReviewDeviceCopies(selected)
            ) {
                onReview(selected)
            } else {
                matched = null
                message = changed
            }
        })
    }
}
