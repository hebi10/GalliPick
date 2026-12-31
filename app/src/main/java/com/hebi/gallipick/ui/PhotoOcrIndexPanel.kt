package com.hebi.gallipick.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.*

@Composable
internal fun PhotoOcrIndexPanel(
    state: AppUiState,
    summary: PhotoOcrSummary?,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    requestAccess: () -> Unit,
) {
    val session = state.ocrScan
    val count = summary?.total ?: 0
    val indexed = summary?.indexed ?: 0
    val failures = summary?.failures ?: 0
    val scanning = session.phase == OcrPhase.RUNNING || session.phase == OcrPhase.QUEUED
    val available = state.access != MediaAccess.NONE && !state.loading && state.catalogError == null
    val canRead = available && summary != null && count > indexed && !scanning
    var confirm by remember(state.access, state.items, available, session.phase, summary) { mutableStateOf(false) }
    if (available && count > 0 && count == indexed && failures == 0 &&
        (session.phase == OcrPhase.COMPLETE || session.phase == OcrPhase.IDLE)
    ) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("글자 분석 완료", style = MaterialTheme.typography.bodyMedium, color = Primary)
            Text(if (state.access == MediaAccess.PARTIAL) "허용한 사진 ${indexed}장" else "${indexed}장",
                style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.weight(1f))
        }
        return
    }
    Column(
        Modifier.fillMaxWidth()
            .background(Panel, RoundedCornerShape(GalliUiMetrics.cardCorner))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("이 기기에서 사진 속 글자 읽기", style = MaterialTheme.typography.titleSmall)
        if (summary != null && available && !scanning) {
            Text("현재 접근 가능한 사진 ${count}장 중 ${indexed}장 분석됨 · 읽기 실패 ${failures}장",
                style = MaterialTheme.typography.bodySmall, color = Muted)
            if (failures > 0) {
                Text("${failures}장의 글자를 읽지 못했어요. 다시 시도할 수 있어요.",
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (scanning && available) {
            LinearProgressIndicator(
                progress = {
                    if (session.total == 0) 0f else
                        ((session.completed + session.skipped).toFloat() / session.total).coerceIn(0f, 1f)
                },
                modifier = Modifier.fillMaxWidth(), color = Primary, trackColor = Line,
            )
            Text(if (session.total > 0) "읽는 중 · ${session.completed + session.skipped}/${session.total}장"
                else "읽을 사진을 확인하고 있어요.", style = MaterialTheme.typography.bodyMedium)
            Text("읽는 동안은 이전 결과를 보여 드려요. 일시정지하거나 완료하면 새 결과가 반영돼요.",
                style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        if (state.access == MediaAccess.NONE) {
            ActionButton("사진 접근 허용", requestAccess, Modifier.fillMaxWidth(), filled = true)
        } else {
            when (session.phase) {
                OcrPhase.QUEUED, OcrPhase.RUNNING ->
                    ActionButton("글자 분석 일시정지", onPause, Modifier.fillMaxWidth())
                OcrPhase.PAUSED ->
                    ActionButton("글자 분석 재개", { confirm = true }, Modifier.fillMaxWidth(), enabled = canRead)
                OcrPhase.FAILED ->
                    ActionButton("글자 분석 다시 시도", { confirm = true }, Modifier.fillMaxWidth(), enabled = canRead)
                OcrPhase.IDLE, OcrPhase.COMPLETE -> {
                    val action = when {
                        summary == null -> "분석 상태 확인 필요"
                        count == 0 -> "읽을 수 있는 사진이 없어요"
                        count == indexed -> "글자 분석 완료"
                        failures > 0 -> "미분석·실패 사진 다시 분석"
                        indexed > 0 -> "미분석 사진 글자 분석"
                        else -> "사진 글자 분석 시작"
                    }
                    ActionButton(action, { confirm = true }, Modifier.fillMaxWidth(), enabled = canRead)
                }
            }
        }
        if (session.message.isNotBlank() && !scanning && session.phase != OcrPhase.COMPLETE) {
            Text(session.message, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        if (state.access == MediaAccess.PARTIAL) {
            Text("허용한 사진만 검색할 수 있어요.", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Text("한국어와 영문을 기기에서 읽고 저장해요. 읽지 않은 사진과 실패한 사진은 검색에서 빠질 수 있어요.",
            style = MaterialTheme.typography.bodySmall, color = Muted)
    }
    if (confirm && canRead) {
        val continuing = session.phase == OcrPhase.PAUSED
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("기기에서 글자 읽기") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("사진 검색과 생활 자료 분류를 위해 기기에서 글자를 읽어요. 읽은 글자는 기기에만 저장해요.")
                    Text("현재 허용한 사진 ${count}장 전체에서 아직 읽지 않은 사진을 확인해요. " +
                        "여기서 고른 기간이나 유형으로 분석 범위가 제한되지는 않아요.")
                    if (failures > 0) {
                        Text(if (continuing) "실패한 ${failures}장은 완료 후 다시 시도할 수 있어요."
                            else "실패한 ${failures}장도 다시 읽어요.")
                    }
                    Text("보호된 사진도 검색할 수 있어요. 보호 설정은 유지돼요.")
                }
            },
            confirmButton = {
                TextButton(onClick = { confirm = false; if (continuing) onResume() else onStart() }) {
                    Text(if (continuing) "기기에서 계속 읽기" else "기기에서 읽기")
                }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("취소") } },
        )
    }
}
