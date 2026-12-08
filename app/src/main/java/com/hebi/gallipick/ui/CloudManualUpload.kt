package com.hebi.gallipick.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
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
internal fun rememberCloudManualUpload(): CloudManualUpload {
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

internal class CloudManualUpload(private val scope: CoroutineScope) {
    private var state by mutableStateOf<CloudManualUploadState?>(null)
    private var job: Job? = null

    fun stateFor(owner: CloudManualUploadOwner): CloudManualUploadState? = state?.takeIf { it.owner == owner }

    fun clearForOtherAccount(uid: String?) {
        if (state?.owner?.uid == uid) return
        state = null
        job?.cancel()
    }

    fun start(
        owner: CloudManualUploadOwner,
        item: MediaItem,
        onVerified: (() -> Unit)? = null,
        upload: suspend ((CloudBackupProgress) -> Unit, (CloudBackupPhase) -> Unit) -> CloudBackupResult,
    ): Boolean {
        if (job != null || !scope.isActive) return false
        state = CloudManualUploadState(owner, item)
        val started = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val result = try {
                    upload(
                        { progress -> state = state?.copy(progress = progress) },
                        { phase -> state = state?.copy(phase = phase) },
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    CloudBackupResult.FAILED
                }
                ensureActive()
                state = state?.copy(result = result)
                if (result == CloudBackupResult.VERIFIED) onVerified?.invoke()
            } finally {
                state = state?.copy(phase = null, progress = null)
                job = null
            }
        }
        job = started.takeUnless { it.isCompleted }
        return true
    }

    fun pause(owner: CloudManualUploadOwner) {
        val active = stateFor(owner) ?: return
        if (active.phase == null || job == null) return
        state = active.copy(paused = true)
        job?.cancel()
    }
}
