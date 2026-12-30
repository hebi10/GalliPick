package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun ArchiveNotice() {
    BoxWithConstraints(Modifier.fillMaxWidth().galliCardSurface(SelectedContainer).padding(12.dp)) {
        val showCat = maxWidth >= 280.dp * LocalDensity.current.fontScale
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (showCat) GalliIllustration(GalliScene.BACKUP, Modifier.size(60.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("원본 복사만으로는 기기 공간이 늘어나지 않습니다.",
                    style = MaterialTheme.typography.titleSmall, color = Ink)
                Text("백업을 확인한 뒤 기기 사본을 따로 검토하세요.",
                    style = MaterialTheme.typography.bodySmall, color = Ink)
            }
        }
    }
}

@Composable
internal fun ArchiveSteps(
    canRead: Boolean,
    canReview: Boolean,
    mayUpload: Boolean?,
    onNavigate: (CloudRoute) -> Unit,
    awaitingVerification: Boolean = false,
) {
    CloudAccountCard {
        ArchiveHeading("1단계 · 원본 복사")
        Text(
            when (mayUpload) {
                true -> "백업할 파일을 선택한 뒤 계정과 용량을 확인하고 전송해요. 폴더별 자동 백업은 별도로 설정할 수 있어요."
                false -> if (canRead) "보관한 파일을 열 수 있습니다. 새 백업은 요금제와 남은 공간을 확인하세요."
                    else "백업 설정과 요금제 상태를 확인하세요."
                null -> "현재 계정의 백업 권한을 다시 확인해 주세요."
            },
            style = MaterialTheme.typography.bodySmall, color = Muted,
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth < 268.dp * LocalDensity.current.fontScale) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ArchiveAction(CloudRoute.BACKUP, onNavigate, Modifier.fillMaxWidth(), mayUpload == true)
                    ArchiveAction(CloudRoute.AUTO_BACKUP, onNavigate, Modifier.fillMaxWidth())
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ArchiveAction(CloudRoute.BACKUP, onNavigate, Modifier.weight(1f), mayUpload == true)
                    ArchiveAction(CloudRoute.AUTO_BACKUP, onNavigate, Modifier.weight(1f))
                }
            }
        }
        if (awaitingVerification) {
            Text("백업이 확인된 원본만 기기 사본과 비교할 수 있어요.",
                style = MaterialTheme.typography.bodySmall, color = Muted)
            // A previous upload's result can outlive server verification. A fresh
            // review checks the current account and each original in CloudSpaceSection.
            if (canRead && canReview) {
                TextAction("기존 백업 확인", { onNavigate(CloudRoute.SPACE) },
                    Modifier.fillMaxWidth().testTag("cloud-route-SPACE"))
            }
            return@CloudAccountCard
        }
        HorizontalDivider(color = Line)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val inline = canReview && maxWidth >= 320.dp * LocalDensity.current.fontScale
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ArchiveHeading("2단계 · 기기 사본 검토", Modifier.weight(1f))
                    if (inline) ArchiveAction(CloudRoute.SPACE, onNavigate, Modifier)
                }
                if (canReview) {
                    Text("클라우드 원본과 일치하는 기기 사본만 검토합니다. 이동 전 Android 승인이 필요합니다.",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                    if (!inline) ArchiveAction(CloudRoute.SPACE, onNavigate, Modifier.fillMaxWidth())
                } else {
                    Text("보관함 읽기 권한을 확인한 뒤 기기 사본을 검토할 수 있습니다.",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
        }
    }
}

@Composable
private fun ArchiveHeading(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = Ink)
}

@Composable
private fun ArchiveAction(route: CloudRoute, onNavigate: (CloudRoute) -> Unit, modifier: Modifier, filled: Boolean = false) {
    ActionButton(route.title, { onNavigate(route) }, modifier.testTag("cloud-route-${route.name}"), filled = filled)
}

@Composable
internal fun ExternalBackupCard(open: () -> Unit) {
    CloudAccountCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GalliIcon(Icons.Outlined.Usb, null, Modifier.size(24.dp), tint = Primary)
            ArchiveHeading("외부 저장소 · USB, NAS, PC")
        }
        Text("Google 로그인 없이 한 번에 최대 20개를 복사합니다. Android에서 선택한 폴더나 HTTPS WebDAV를 지원하는 NAS·PC가 필요합니다.",
            color = Muted, style = MaterialTheme.typography.bodySmall)
        Text("복사 후 다시 읽어 확인합니다. 기기 원본은 그대로 남습니다.",
            style = MaterialTheme.typography.bodyMedium, color = Ink)
        ActionButton("외부 원본 백업 시작", open, Modifier.fillMaxWidth(), filled = true)
    }
}
