package com.hebi.gallipick.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import com.hebi.gallipick.data.cloud.CloudBackupException
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.data.cloud.CloudBackupPhase
import com.hebi.gallipick.data.cloud.CloudBackupProgress
import com.hebi.gallipick.data.cloud.CloudBackupResult
import com.hebi.gallipick.domain.MediaItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal val LocalCloudManualUpload = staticCompositionLocalOf<CloudManualUpload?> { null }

@Composable
internal fun rememberCloudManualUpload(owner: ViewModelStoreOwner? = null): CloudManualUpload {
    if (owner != null) {
        return remember(owner) { ViewModelProvider(owner)[CloudManualUploadViewModel::class.java].upload }
    }
    val scope = rememberCoroutineScope()
    return remember(scope) { CloudManualUpload(scope) }
}

internal class CloudManualUploadViewModel : ViewModel() {
    val upload = CloudManualUpload(viewModelScope)
}

internal data class CloudManualUploadOwner(val uid: String, val namespace: CloudBackupNamespace)

internal data class VerifiedDeviceCopyReview(val owner: CloudManualUploadOwner, val item: MediaItem)

internal data class CloudManualUploadState(
    val owner: CloudManualUploadOwner,
    val item: MediaItem,
    val phase: CloudBackupPhase? = CloudBackupPhase.READING_ORIGINAL,
    val progress: CloudBackupProgress? = null,
    val result: CloudBackupResult? = null,
    val paused: Boolean = false,
    val retryAtMs: Long? = null,
) {
    fun matches(original: MediaItem): Boolean =
        item.uri == original.uri && item.fingerprint == original.fingerprint &&
            item.volumeVersion == original.volumeVersion
}

internal data class CloudManualUploadBatchOutcome(val item: MediaItem, val result: CloudBackupResult)

internal fun cloudRequestLimitMessage(retryAtMs: Long?, autoResume: Boolean = false): String {
    val time = retryAtMs?.let {
        Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("M월 d일 HH:mm:ss", Locale.KOREA))
    }
    return when {
        time == null -> "클라우드 요청 한도에 도달했습니다. 잠시 후 다시 시도해 주세요."
        autoResume -> "클라우드 요청 한도에 도달했습니다. ${time}부터 자동으로 이어서 올립니다."
        else -> "클라우드 요청 한도에 도달했습니다. ${time}부터 다시 시도해 주세요."
    }
}

internal class CloudBatchLimit(val retryAtMs: Long?, private val delayMs: Long?, allowAutoResume: Boolean) {
    private val manualResume = CompletableDeferred<Unit>()
    var autoResume by mutableStateOf(allowAutoResume && delayMs != null)
        private set
    var ready by mutableStateOf(delayMs == null)
        private set

    fun disableAutoResume() {
        autoResume = false
    }

    fun resume() {
        if (ready) manualResume.complete(Unit)
    }

    suspend fun awaitResume() {
        if (delayMs != null) delay(delayMs)
        ready = true
        if (!autoResume) manualResume.await()
    }
}

internal class CloudManualUploadBatchState(val owner: CloudManualUploadOwner, val items: List<MediaItem>) {
    private val recordedOutcomes = mutableStateListOf<CloudManualUploadBatchOutcome>()
    val outcomes: List<CloudManualUploadBatchOutcome> get() = recordedOutcomes.toList()
    val total: Int get() = items.size
    val completed: Int get() = recordedOutcomes.size

    var current by mutableStateOf<CloudManualUploadState?>(null)
        internal set
    var limit by mutableStateOf<CloudBatchLimit?>(null)
        internal set
    var running by mutableStateOf(true)
        internal set
    var paused by mutableStateOf(false)
        internal set
    var stopped by mutableStateOf(false)
        internal set

    internal fun record(item: MediaItem, result: CloudBackupResult) {
        recordedOutcomes += CloudManualUploadBatchOutcome(item, result)
    }
}

internal class CloudManualUpload(
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var state by mutableStateOf<CloudManualUploadState?>(null)
    private var batchState by mutableStateOf<CloudManualUploadBatchState?>(null)
    private var job: Job? = null

    val hasActiveUpload: Boolean
        get() = state?.let { it.result == null } == true || batchState?.running == true
    var pendingDeviceCopyReview by mutableStateOf<VerifiedDeviceCopyReview?>(null)
        private set

    private val canStart: Boolean
        get() = job == null && state?.phase == null && batchState?.running != true &&
            pendingDeviceCopyReview == null && scope.isActive

    fun stateFor(owner: CloudManualUploadOwner): CloudManualUploadState? =
        state?.takeIf { it.owner == owner } ?: batchStateFor(owner)?.current

    fun batchStateFor(owner: CloudManualUploadOwner): CloudManualUploadBatchState? =
        batchState?.takeIf { it.owner == owner }

    fun clearForOtherAccount(uid: String?) {
        if (pendingDeviceCopyReview?.owner?.uid != uid) pendingDeviceCopyReview = null
        if ((state?.owner ?: batchState?.owner)?.uid == uid) return
        state = null
        batchState = null
        job?.cancel()
    }

    fun consumeDeviceCopyReview(request: VerifiedDeviceCopyReview): Boolean {
        if (pendingDeviceCopyReview !== request) return false
        pendingDeviceCopyReview = null
        return true
    }

    fun start(
        owner: CloudManualUploadOwner,
        item: MediaItem,
        removeDeviceCopyAfterVerification: Boolean = false,
        upload: suspend ((CloudBackupProgress) -> Unit, (CloudBackupPhase) -> Unit) -> CloudBackupResult,
    ): Boolean {
        if (!canStart) return false
        batchState = null
        state = CloudManualUploadState(owner, item)
        launchTransfer(onFinished = { state = state?.copy(phase = null, progress = null) }) {
            val (result, retryAtMs) = uploadOrFailure {
                upload(
                    { progress -> state = state?.copy(progress = progress) },
                    { phase -> state = state?.copy(phase = phase) },
                )
            }
            ensureActive()
            if (state != null) {
                state = state?.copy(result = result, retryAtMs = retryAtMs)
                if (removeDeviceCopyAfterVerification && result == CloudBackupResult.VERIFIED) {
                    pendingDeviceCopyReview = VerifiedDeviceCopyReview(owner, item)
                }
            }
        }
        return true
    }

    fun startBatch(
        owner: CloudManualUploadOwner,
        items: List<MediaItem>,
        upload: suspend (MediaItem, (CloudBackupProgress) -> Unit, (CloudBackupPhase) -> Unit) -> CloudBackupResult,
    ): Boolean {
        if (!canStart) return false
        val originals = items.filterNot { it.isTrashed }.distinctBy { it.uri }
        if (originals.isEmpty()) return false

        val batch = CloudManualUploadBatchState(owner, originals)
        state = null
        batchState = batch
        launchTransfer(onFinished = {
            batch.current = null
            batch.limit = null
            batch.running = false
        }) {
            var autoRetried = false
            while (batch.completed < batch.total) {
                ensureActive()
                if (batchState !== batch || batch.paused || batch.stopped) break
                val item = batch.items[batch.completed]
                batch.current = CloudManualUploadState(owner, item)
                val (result, retryAtMs) = uploadOrFailure {
                    upload(
                        item,
                        { progress -> batch.current = batch.current?.copy(progress = progress) },
                        { phase -> batch.current = batch.current?.copy(phase = phase) },
                    )
                }
                ensureActive()
                if (batchState !== batch || batch.paused || batch.stopped) break
                if (result == CloudBackupResult.RATE_LIMITED) {
                    // Keep the current item in the queue. Invalid clocks and repeated limits require a manual retry.
                    val delayMs = retryAtMs?.minus(clock())?.takeIf { it in 1L..3_720_000L }
                    val limit = CloudBatchLimit(retryAtMs, delayMs, allowAutoResume = !autoRetried)
                    batch.current = CloudManualUploadState(owner, item, phase = null, result = result, retryAtMs = retryAtMs)
                    batch.limit = limit
                    limit.awaitResume()
                    batch.limit = null
                    autoRetried = limit.autoResume
                    continue
                }
                autoRetried = false
                batch.record(item, result)
                if (result == CloudBackupResult.ACCOUNT_CHANGED || result == CloudBackupResult.TEST_ACCESS_REQUIRED) {
                    batch.stopped = true
                    break
                }
            }
        }
        return true
    }

    private fun launchTransfer(onFinished: () -> Unit, transfer: suspend CoroutineScope.() -> Unit) {
        val started = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                transfer()
            } finally {
                onFinished()
                job = null
            }
        }
        job = started.takeUnless { it.isCompleted }
    }

    private data class Attempt(val result: CloudBackupResult, val retryAtMs: Long? = null)

    private suspend fun uploadOrFailure(upload: suspend () -> CloudBackupResult): Attempt = try {
        Attempt(upload())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: CloudBackupException) {
        Attempt(failure.result, failure.retryAtMs)
    } catch (_: Exception) {
        Attempt(CloudBackupResult.FAILED)
    }

    fun pause(owner: CloudManualUploadOwner) {
        val batch = batchStateFor(owner)
        if (batch != null) {
            if (batch.running && !batch.stopped) {
                batch.paused = true
                batch.current = batch.current?.copy(paused = true)
                job?.cancel()
            }
            return
        }
        val active = stateFor(owner) ?: return
        if (active.phase == null || job == null) return
        state = active.copy(paused = true)
        job?.cancel()
    }

    fun stopBatch(owner: CloudManualUploadOwner) {
        val batch = batchStateFor(owner) ?: return
        if (!batch.running || batch.paused) return
        batch.stopped = true
        job?.cancel()
    }
}
