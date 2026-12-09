package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.data.cloud.CloudBackup
import com.hebi.gallipick.data.cloud.CloudOriginal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CloudFileDetailDialog(
    original: CloudOriginal,
    uid: String?,
    backup: CloudBackup?,
    offline: Boolean,
    onDismiss: () -> Unit,
    onRestored: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var saving by remember(original.uploadId, uid) { mutableStateOf(false) }
    var message by remember(original.uploadId, uid) { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AppSurface,
        title = { Text("파일 상세") },
        text = {
            Column(
                Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(original.displayName, style = MaterialTheme.typography.titleMedium)
                Text("보관 완료", color = Muted, style = MaterialTheme.typography.bodySmall)
                CloudFileInfoRow("용량", bytesLabel(original.sizeBytes))
                CloudFileInfoRow("파일 형식", original.mimeType)
                CloudFileInfoRow("촬영일", original.capturedAtMs?.let(::dateLabel) ?: "정보 없음")
                CloudFileInfoRow("원본 폴더", original.sourceFolders.joinToString(", ").ifBlank { "미분류" })
                CloudFileInfoRow("저장 위치", "클라우드")
                if (offline) Text("인터넷에 연결하면 원본을 기기에 저장할 수 있습니다.",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
                message?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            ActionButton(
                if (saving) "기기에 저장 중" else "기기에 저장",
                {
                    if (uid != null && backup != null && !offline && !saving) {
                        saving = true
                        message = null
                        scope.launch {
                            try {
                                backup.restore(original, uid)
                                onRestored()
                                message = "원본 파일을 기기에 저장했습니다."
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                message = "기기에 저장하지 못했습니다. 연결과 저장 공간을 확인해 주세요."
                            } finally {
                                saving = false
                            }
                        }
                    }
                },
                enabled = !offline && uid != null && backup != null && !saving,
                icon = Icons.Outlined.Download,
            )
        },
        dismissButton = { TextAction("닫기", onDismiss) },
    )
}

@Composable
private fun CloudFileInfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, modifier = Modifier.widthIn(min = 76.dp), color = Muted,
            style = MaterialTheme.typography.labelMedium)
        Text(value, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    }
}
