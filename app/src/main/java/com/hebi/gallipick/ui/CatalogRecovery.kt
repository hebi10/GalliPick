package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal data class CatalogRecovery(
    val request: () -> Unit = {},
    val settings: (() -> Unit)? = null,
    val retry: () -> Unit = {},
)

@Composable
internal fun CatalogNotice(
    availability: MediaCatalogAvailability,
    recovery: CatalogRecovery,
    permissionMessage: String = "사진·동영상 접근이 필요합니다.",
    errorMessage: String = "파일 목록을 불러오지 못했어요",
    loadingMessage: String = "사진·동영상을 확인하고 있습니다.",
) {
    if (availability == MediaCatalogAvailability.READY) return
    val permission = availability == MediaCatalogAvailability.PERMISSION_REQUIRED
    val loading = availability == MediaCatalogAvailability.LOADING
    var submitted by remember(availability) { mutableStateOf(false) }
    // A very fast second failure can skip the intermediate LOADING frame.
    LaunchedEffect(submitted) {
        if (submitted) {
            kotlinx.coroutines.delay(650)
            submitted = false
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val space = maxHeight
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        Column(
            Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Primary, trackColor = Panel)
                Text(loadingMessage, color = Muted, textAlign = TextAlign.Center)
                return@Column
            }
            if (space >= 340.dp * scale) {
                GalliIllustration(if (permission) GalliScene.PROTECT else GalliScene.ERROR,
                    Modifier.size(if (space >= 500.dp * scale) 148.dp else 80.dp))
            }
            Text(if (permission) permissionMessage else errorMessage, style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
            Text(when {
                permission && recovery.settings != null -> "설정에서 사진과 동영상 접근을 허용한 뒤 돌아와 주세요."
                permission -> "허용한 파일만 확인합니다. 이동할 때는 다시 승인을 요청합니다."
                else -> "다시 시도해 주세요. 원본 파일은 바뀌지 않습니다."
            }, color = Muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            if (permission) {
                ActionButton(if (recovery.settings == null) "사진·동영상 선택" else "앱 권한 설정",
                    recovery.settings ?: recovery.request, Modifier.fillMaxWidth(), filled = true)
            } else {
                ActionButton("다시 시도", {
                    if (!submitted) {
                        submitted = true
                        recovery.retry()
                    }
                }, Modifier.fillMaxWidth(), filled = true, enabled = !submitted)
            }
        }
    }
}
