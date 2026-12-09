package com.hebi.gallipick.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModelStoreOwner
import com.hebi.gallipick.data.cloud.CloudBackupException
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.data.cloud.CloudBackupPhase
import com.hebi.gallipick.data.cloud.CloudBackupProgress
import com.hebi.gallipick.data.cloud.CloudBackupResult
import com.hebi.gallipick.domain.MediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal val LocalCloudManualUpload = staticCompositionLocalOf<CloudManualUpload?> { null }

@Composable
internal fun rememberCloudManualUpload(owner: ViewModelStoreOwner? = null): CloudManualUpload {
    val scope = rememberCoroutineScope()
    return remember(scope) { CloudManualUpload(scope) }
}

internal data class CloudManualUploadOwner(val uid: String, val namespace: CloudBackupNamespace)

internal data class CloudManualUploadState(
    val owner: CloudManualUploadOwner,
    val item: MediaItem,
    val phase: CloudBackupPhase? = CloudBackupPhase.READING_ORIGINAL,
    val progress: CloudBackupProgress? = null,
    val result: CloudBackupResult? = null,
    val paused: Boolean = false,
) {
    fun matches(original: MediaItem): Boolean =
        item.uri == original.uri && item.fingerprint == original.fingerprint &&
            item.volumeVersion == original.volumeVersion
}

internal data class CloudManualUploadBatchOutcome(val item: MediaItem, val result: CloudBackupResult)

internal class CloudManualUploadBatchState(val owner: CloudManualUploadOwner, val items: List<MediaItem>) {
    private val recordedOutcomes = mutableStateListOf<CloudManualUploadBatchOutcome>()
    val outcomes: List<CloudManualUploadBatchOutcome> get() = recordedOutcomes.toList()
    val total: Int get() = items.size
    val completed: Int get() = recordedOutcomes.size

    var current by mutableStateOf<CloudManualUploadState?>(null)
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

internal class CloudManualUpload(private val scope: CoroutineScope) {
    private var state by mutableStateOf<CloudManualUploadState?>(null)
    private var batchState by mutableStateOf<CloudManualUploadBatchState?>(null)
    private var job: Job? = null

    private val canStart: Boolean
        get() = job == null && state?.phase == null && batchState?.running != true && scope.isActive

    fun stateFor(owner: CloudManualUploadOwner): CloudManualUploadState? =
        state?.takeIf { it.owner == owner } ?: batchStateFor(owner)?.current

    fun batchStateFor(owner: CloudManualUploadOwner): CloudManualUploadBatchState? =
        batchState?.takeIf { it.owner == owner }

    fun clearForOtherAccount(uid: String?) {
        if ((state?.owner ?: batchState?.owner)?.uid == uid) return
        state = null
        batchState = null
        job?.cancel()
    }

    fun start(
        owner: CloudManualUploadOwner,
        item: MediaItem,
        onVerified: (() -> Unit)? = null,
        upload: suspend ((CloudBackupProgress) -> Unit, (CloudBackupPhase) -> Unit) -> CloudBackupResult,
    ): Boolean {
        if (!canStart) return false
        batchState = null
        state = CloudManualUploadState(owner, item)
        launchTransfer(onFinished = { state = state?.copy(phase = null, progress = null) }) {
            val result = uploadOrFailure {
                upload(
                    { progress -> state = state?.copy(progress = progress) },
                    { phase -> state = state?.copy(phase = phase) },
                )
            }
            ensureActive()
            if (state != null) {
                state = state?.copy(result = result)
                if (result == CloudBackupResult.VERIFIED) onVerified?.invoke()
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
            batch.running = false
        }) {
            for (item in batch.items) {
                ensureActive()
                if (batchState !== batch || batch.paused || batch.stopped) break
                batch.current = CloudManualUploadState(owner, item)
                val result = uploadOrFailure {
                    upload(
                        item,
                        { progress -> batch.current = batch.current?.copy(progress = progress) },
                        { phase -> batch.current = batch.current?.copy(phase = phase) },
                    )
                }
                ensureActive()
                if (batchState !== batch || batch.paused || batch.stopped) break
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

    private suspend fun uploadOrFailure(upload: suspend () -> CloudBackupResult): CloudBackupResult = try {
        upload()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: CloudBackupException) {
        failure.result
    } catch (_: Exception) {
        CloudBackupResult.FAILED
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
