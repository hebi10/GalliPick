package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.hebi.gallipick.data.cloud.CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES
import com.hebi.gallipick.data.cloud.CloudBackupException
import com.hebi.gallipick.data.cloud.CloudBackupResult
import com.hebi.gallipick.data.cloud.CloudOriginal
import com.hebi.gallipick.data.cloud.CloudRestoreDestination
import com.hebi.gallipick.data.cloud.validVaultPassword
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal fun vaultPreviewRestriction(sizeBytes: Long): String? =
    if (sizeBytes <= CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES) null
    else "256 MiB를 초과하는 원본은 보관함에서 미리 보거나 재생할 수 없습니다. 원본을 내보내 기기에서 열 수 있습니다."

@Composable
internal fun VaultExportDialog(
    original: CloudOriginal,
    onDismiss: () -> Unit,
    onExport: suspend (String, CloudRestoreDestination, Boolean) -> Unit,
    onFinish: (String?, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var destination by remember { mutableStateOf<CloudRestoreDestination?>(null) }
    var accepted by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val canSubmit = destination != null && accepted && validVaultPassword(password) && !saving

    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = { if (!saving) onDismiss() },
        containerColor = AppSurface,
        title = { Text("시크릿 원본 내보내기") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(original.displayName, style = MaterialTheme.typography.titleMedium)
                Text(bytesLabel(original.sizeBytes), color = Muted)
                if (saving) {
                    CloudStatusMessage("비밀번호와 원본을 확인하고 있습니다. 화면을 벗어나면 저장이 중단됩니다.")
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Primary, trackColor = Panel)
                } else {
                    Text("기기에 복사본을 저장할 위치를 선택해 주세요. 보관함 원본은 유지됩니다.")
                    Column(Modifier.selectableGroup()) {
                        CloudRestoreDestination.entries.forEach { option ->
                            val label = if (option == CloudRestoreDestination.GALLERY) "갤러리" else "다운로드"
                            CloudStorageOption(
                                "$label · ${option.relativePath(original)}", option == destination, enabled = true,
                            ) {
                                if (destination != option) accepted = false
                                destination = option
                            }
                        }
                    }
                    Text("두 위치 모두 잠금이 적용되지 않습니다. 사진이나 동영상과 촬영 위치가 갤러리 및 다른 앱에 표시되거나 자동 백업될 수 있습니다.")
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(accepted, enabled = destination != null, role = Role.Checkbox) { accepted = it },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Checkbox(accepted, onCheckedChange = null, enabled = destination != null)
                        Text("선택한 위치에 공개 사본을 저장하는 데 동의합니다.")
                    }
                    VaultPasswordField(password, { password = it }, "보관함 비밀번호 재입력", enabled = true)
                    Text("내보내기를 마치면 보관함이 잠깁니다.", color = Muted)
                }
            }
        },
        confirmButton = {
            if (!saving) TextButton(
                enabled = canSubmit,
                onClick = {
                    val location = destination ?: return@TextButton
                    if (saving || !accepted || !validVaultPassword(password)) return@TextButton
                    val submitted = password
                    val consent = accepted
                    password = ""
                    saving = true
                    scope.launch {
                        val error = try {
                            onExport(submitted, location, consent)
                            null
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            if ((failure as? CloudBackupException)?.result == CloudBackupResult.TEST_ACCESS_REQUIRED) {
                                "비밀번호와 보관함 이용 권한을 확인해 주세요."
                            } else cloudLibraryFailure(failure)
                        }
                        currentCoroutineContext().ensureActive()
                        onFinish(error ?: "복사본을 저장하고 보관함을 잠갔습니다.", error == null)
                    }
                },
            ) { Text("공개 사본 저장") }
        },
        dismissButton = {
            if (saving) TextButton(onClick = { onFinish(null, false) }) { Text("중단하고 잠그기") }
            else TextButton(onClick = onDismiss) { Text("취소") }
        },
    )
}
