package com.hebi.gallipick.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal class CloudFileRestoreViewModel : ViewModel() {
    val restore = CloudFileRestore(viewModelScope)
}

internal data class CloudFileRestoreState(
    val uid: String,
    val uploadId: String,
    val message: String? = null,
    val saved: Boolean = false,
) {
    val saving: Boolean get() = message == null
}

internal class CloudFileRestore(private val scope: CoroutineScope) {
    var state by mutableStateOf<CloudFileRestoreState?>(null)
        private set
    private var job: Job? = null
    private var notified = false

    fun start(uid: String, uploadId: String, download: suspend () -> Unit) {
        if (state?.saving == true) return
        val request = CloudFileRestoreState(uid, uploadId)
        state = request
        notified = false
        job = scope.launch {
            val failure = try {
                download()
                null
            } catch (cancelled: CancellationException) {
                if (state === request) state = null
                throw cancelled
            } catch (error: Exception) {
                cloudLibraryFailure(error)
            }
            ensureActive()
            if (state === request) {
                state = request.copy(message = failure ?: "원본 파일을 기기에 저장했습니다.", saved = failure == null)
            }
        }
    }

    fun clearForOtherAccount(uid: String?) {
        if (state?.uid != uid) {
            job?.cancel()
            state = null
        }
    }

    fun consumeResult(uid: String?): CloudFileRestoreState? {
        val current = state ?: return null
        if (current.uid != uid || current.saving || notified) return null
        notified = true
        return current
    }
}
