package com.hebi.gallipick.ui

import androidx.activity.compose.LocalActivity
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import com.hebi.gallipick.data.cloud.CloudBackup
import com.hebi.gallipick.data.cloud.CloudOriginal

@Composable
internal fun CloudFileDetailDialog(
    original: CloudOriginal,
    uid: String?,
    backup: CloudBackup?,
    offline: Boolean,
    onDismiss: () -> Unit,
) {
    val owner = LocalActivity.current as? ViewModelStoreOwner
    val restore = remember(owner) { owner?.let { ViewModelProvider(it)[CloudFileRestoreViewModel::class.java].restore } }
    val current = restore?.state?.takeIf { it.uid == uid }
    val saving = current?.saving == true
    val message = when {
        saving && current?.uploadId == original.uploadId -> "창을 닫아도 원본 저장이 계속됩니다."
        saving -> "다른 원본을 저장하고 있습니다."
        current?.uploadId == original.uploadId -> current.message
        else -> null
    }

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
                    if (uid != null && backup != null && !offline) {
                        restore?.start(uid, original.uploadId) { backup.restore(original, uid) }
                    }
                },
                enabled = !offline && uid != null && backup != null && restore != null && !saving,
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
