package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.data.MediaRepository
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.domain.MediaItem
import androidx.compose.foundation.layout.size
import kotlinx.coroutines.Job
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudSpaceAnalysis
import com.hebi.gallipick.data.cloud.CloudSpaceBackupProof
import com.hebi.gallipick.domain.CloudSpaceMatchedFiles
import com.hebi.gallipick.domain.CloudSpacePolicy
import com.hebi.gallipick.domain.CloudSpaceTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val CLOUD_SPACE_PAGE_SIZE = 20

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
    val backup = connection.backup ?: return
    val revision by backup.catalogRevision.collectAsStateWithLifecycle()
    val expectedRevision = revision
    val access = backup.accessFor(uid)
    val maximum = access?.maximumManualOriginalBytes(System.currentTimeMillis()) ?: 0L
    val load = rememberOverviewLoad(state)
    val overview = load.value
    key(uid, generation, expectedRevision, access?.namespace, maximum, overview) {
        Column(Modifier.fillMaxWidth().galliCardSurface(AppSurface).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("공간 확보 검토", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            when {
                access == null || maximum <= 0L -> Text("백업 접근 권한을 확인해 주세요.")
                state.access != MediaAccess.FULL -> Text("사진·동영상 전체 접근이 필요합니다.")
                state.catalogError != null -> Text("기기 파일을 확인할 수 없습니다.")
                load.failed -> TextAction("정리 후보 다시 확인", load.retry)
                overview == null -> Text("보호 및 보관 설정을 확인 중입니다.")
                else -> {
                    val eligible = remember(overview) {
                        val allowed = overview.eligible.mapTo(hashSetOf()) { it.uri }
                        CloudSpacePolicy.eligible(state.items, state.protectedFolders, state.duplicateKeepers.values.toSet())
                            .filter { it.uri in allowed && backup.canKeepCloudOnly(it, uid) }
                    }
                    CloudSpaceControls(repository, eligible, maximum, {
                        connection.session.account.value?.uid == uid && connection.session.status.value.generation == generation &&
                            backup.accessFor(uid)?.namespace == access.namespace && backup.catalogRevision.value == expectedRevision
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
    if (eligible.isEmpty()) {
        Text("현재 비교할 수 있는 파일이 없습니다.")
        return
    }
    val previous = matched?.takeIf { it.scannedCount < it.matchingSizeCount }
    Text("영상 최대 ${bytesLabel(maximum)} · 사진 최대 64 MiB. 큰 영상은 하나씩 확인합니다. 파일 크기와 원본 SHA-256을 대조합니다.", color = Muted)
    if (job != null) {
        TextAction("원본 비교 중 · 중지", { job?.cancel() })
        return
    }
    ActionButton(if (previous == null) "검증된 백업과 비교" else "다음 묶음 비교", {
        message = ""
        job = scope.launch {
            try {
                if (!current()) return@launch
                val result = withTimeoutOrNull(1_800_000L) {
                    analysis.matchOnDevice(eligible, load(), previous, maximum, current)
                }
                if (result == null) message = "비교 시간이 초과됐습니다. 이전 결과만 유지됩니다."
                else if (current()) matched = result
            } catch (cancel: CancellationException) {
                message = "비교를 중지했습니다. 이전 결과만 유지됩니다."
                throw cancel
            }
            catch (_: Exception) { matched = null; message = "보관함 또는 기기 파일을 확인할 수 없습니다." }
            finally { job = null }
        }
    }, Modifier.fillMaxWidth())
    if (message.isNotEmpty()) Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    matched?.let {
        Text("크기가 같은 ${it.matchingSizeCount}개 중 ${it.scannedCount}개 비교 시도 · 원본 일치 ${it.files.size}개", color = Muted)
    }
    TextAction(if (verifiedOnly) "미확인 오래된 파일도 보기" else "백업 확인 파일만 보기", { verifiedOnly = !verifiedOnly })
    if (verifiedOnly && matched == null) return
    FilterDropdown("목표 용량", target.label, CloudSpaceTarget.entries.map { it to it.label }) { target = it }
    val result = remember(matched, eligible, target, verifiedOnly) {
        val verified = matched?.files.orEmpty()
        val uris = verified.mapTo(hashSetOf()) { it.uri }
        val pool = if (verifiedOnly) eligible.filter { it.uri in uris } else eligible
        CloudSpacePolicy.recommend(pool, verified, target, System.currentTimeMillis())
    }
    var selected by remember(result) { mutableStateOf(emptyList<MediaItem>()) }
    var limit by remember(result) { mutableStateOf(CLOUD_SPACE_PAGE_SIZE) }
    Text("백업 확인 ${bytesLabel(result.verifiedBackupBytes)} · 미확인 ${bytesLabel(result.potentialBytes - result.verifiedBackupBytes)}")
    if (target.bytes?.let { result.verifiedBackupBytes < it } == true) Text("확인된 용량이 목표보다 적습니다.", color = Muted)
    result.candidates.take(limit).forEach { candidate ->
        val file = candidate.file
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            MediaThumbnail(file, Modifier.size(52.dp))
            Text("${file.displayName} · ${bytesLabel(file.sizeBytes)}",
                Modifier.weight(1f).padding(horizontal = 6.dp), style = MaterialTheme.typography.bodySmall)
            if (candidate.verifiedBackup) {
                val checked = file in selected
                ActionButton(if (checked) "해제" else "선택",
                    { selected = if (checked) selected - file else selected + file },
                    enabled = checked || selected.size < 5)
            } else Text("백업 미확인", color = Muted)
        }
    }
    if (result.candidates.size > limit) TextAction("후보 더 보기", { limit += CLOUD_SPACE_PAGE_SIZE })
    if (selected.isNotEmpty()) {
        Text("최대 5개 · 네트워크로 백업을 재확인하고 Android 승인 후 기기 사본만 휴지통으로 옮깁니다.")
        ActionButton("기기 사본 ${selected.size}개 이동 검토", {
            if (current()) onReview(selected) else message = "계정을 다시 확인해 주세요."
        }, Modifier.fillMaxWidth(), filled = true)
    }
}
