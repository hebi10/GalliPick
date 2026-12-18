package com.hebi.gallipick.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch

internal enum class ToolWorkKind { PREPARE, SAVE, BACKUP, DRAFT }

internal data class ToolWork(val kind: ToolWorkKind, val job: Job? = null, val discard: () -> Unit = {})

internal class ToolExitRequest(val work: ToolWork, val leave: () -> Unit)

/** Main-thread only. Never persist a pending destination or replay work after recreation. */
internal class ToolExitGuard {
    private var read: (() -> ToolWork?)? = null
    var pending by mutableStateOf<ToolExitRequest?>(null)
        private set
    var stopping by mutableStateOf(false)
        private set

    fun bind(source: () -> ToolWork?) {
        read = source
    }

    fun unbind() {
        read = null
        pending = null
        stopping = false
    }

    fun request(leave: () -> Unit) {
        if (pending != null) return
        val work = read?.invoke()
        if (work == null) leave() else pending = ToolExitRequest(work, leave)
    }

    fun current(request: ToolExitRequest): Boolean {
        val now = read?.invoke() ?: return false
        return now.kind == request.work.kind && now.job === request.work.job &&
            (now.kind == ToolWorkKind.DRAFT || now.job?.isCompleted == false)
    }

    fun stay(request: ToolExitRequest) {
        if (!stopping && pending === request) pending = null
    }

    fun confirm(request: ToolExitRequest, scope: CoroutineScope) {
        if (pending !== request || stopping) return
        if (!current(request)) {
            stay(request)
            return
        }
        stopping = true
        scope.launch {
            val job = request.work.job
            try {
                // A successful finish while the question is open must leave the result visible.
                if (job != null) {
                    job.cancelAndJoin()
                    if (!job.isCancelled) return@launch
                }
                if (pending !== request) return@launch
                request.work.discard()
                request.leave()
            } finally {
                if (pending === request) {
                    pending = null
                    stopping = false
                }
            }
        }
    }
}

@Composable
internal fun BindToolExit(exit: ToolExitGuard, current: () -> ToolWork?) {
    val latest by rememberUpdatedState(current)
    DisposableEffect(exit) {
        exit.bind { latest() }
        onDispose { exit.unbind() }
    }
}

@Composable
internal fun ToolExitConfirmation(exit: ToolExitGuard) {
    val scope = rememberCoroutineScope()
    val request = exit.pending ?: return
    val stopping = exit.stopping
    val work = request.work
    if (!stopping && !exit.current(request)) {
        SideEffect { exit.stay(request) }
        return
    }
    LaunchedEffect(request) {
        work.job?.let {
            it.join()
            exit.stay(request)
        }
    }
    val draft = work.kind == ToolWorkKind.DRAFT
    val message = when (work.kind) {
        ToolWorkKind.PREPARE -> "지금 중지하면 준비 중인 압축 사본이 사라집니다. 원본은 그대로 남습니다."
        ToolWorkKind.SAVE -> "아직 저장하지 않은 사본은 사라집니다. 원본과 이미 저장된 사본은 갤러리에 남습니다."
        ToolWorkKind.BACKUP -> "기기의 원본은 그대로 남습니다. 외부 저장소에는 복사 중이던 파일이 일부 남을 수 있습니다."
        ToolWorkKind.DRAFT -> "저장하지 않은 압축 사본만 지웁니다. 갤러리의 원본은 그대로 남습니다."
    }
    Dialog(
        onDismissRequest = { exit.stay(request) },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = !stopping,
            dismissOnClickOutside = !stopping),
    ) {
        Surface(
            Modifier.padding(20.dp).widthIn(max = 424.dp).fillMaxWidth(),
            shape = RoundedCornerShape(GalliUiMetrics.dialogCorner), color = AppSurface,
            border = BorderStroke(1.dp, Line),
        ) {
            BoxWithConstraints(Modifier.padding(20.dp)) {
                val stack = maxWidth < 276.dp * LocalDensity.current.fontScale
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    GalliIcon(Icons.Outlined.Warning, null, tint = Primary, modifier = Modifier.size(40.dp))
                    Text(
                        if (stopping) "작업을 중지하고 있어요" else if (draft) "비교용 사본을 버리고 나갈까요?"
                        else "작업을 중지하고 나갈까요?",
                        Modifier.semantics { heading() }, color = Ink,
                        style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
                    )
                    Text(message, color = Muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    if (!stopping) {
                        val leave = if (draft) "버리고 나가기" else "중지하고 나가기"
                        val keep = if (draft) "계속 비교" else "계속 작업"
                        val confirm = { exit.confirm(request, scope) }
                        val dismiss = { exit.stay(request) }
                        if (stack) {
                            ActionButton(keep, dismiss, Modifier.fillMaxWidth(), filled = true)
                            ActionButton(leave, confirm, Modifier.fillMaxWidth())
                        } else {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ActionButton(leave, confirm, Modifier.weight(1.2f))
                                ActionButton(keep, dismiss, Modifier.weight(1f), filled = true)
                            }
                        }
                    }
                }
            }
        }
    }
}
