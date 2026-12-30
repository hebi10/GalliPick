package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.data.cloud.VerifiedGalleryUpload
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind

/** A preview is a recent upload receipt, never authority to remove the local copy. */
internal fun archivePreviews(
    owner: CloudManualUploadOwner,
    receipts: List<VerifiedGalleryUpload>,
    readable: List<MediaItem>,
    protectedFolders: Set<String>,
): List<MediaItem> {
    if (readable.isEmpty() || receipts.isEmpty()) return emptyList()
    val matches = receipts.asSequence().filter {
        it.namespace == owner.namespace && it.match.accountUid == owner.uid
    }.map { it.match }.toList()
    if (matches.isEmpty()) return emptyList()
    val uris = matches.mapTo(hashSetOf()) { it.localUri }
    val current = readable.asSequence().filter { it.uri in uris }.associateBy { it.uri }
    val folders = protectedFolders.mapTo(hashSetOf(), ::normalizeUiFolder)
    return matches.asSequence().mapNotNull { match ->
        current[match.localUri]?.takeIf { item ->
            item.kind == MediaKind.PHOTO && !item.isTrashed && !item.isProtected &&
                !item.hasFolderProtection(folders) && item.volumeVersion.isNotBlank() &&
                item.generationModified > 0 && item.volumeVersion == match.localVolumeVersion &&
                item.fingerprint == match.localFingerprint
        }
    }.distinctBy { it.uri }.take(3).toList()
}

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
    verifiedCount: Int? = null,
    previews: List<MediaItem> = emptyList(),
) {
    CloudAccountCard {
        Text("내가 고른 원본 보관", Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge)
        if (canRead && verifiedCount != null && verifiedCount > 0) {
            Text("백업 확인 ${verifiedCount}개", style = MaterialTheme.typography.titleMedium, color = Primary)
        }
        if (canRead && previews.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                previews.forEachIndexed { index, item ->
                    MediaThumbnail(item, Modifier.weight(1f).height(86.dp)
                        .clip(RoundedCornerShape(GalliUiMetrics.buttonCorner)),
                        contentDescription = "최근 백업한 사진 ${index + 1} / ${previews.size}")
                }
            }
        }
        Text(
            when (mayUpload) {
                true -> "선택한 원본만 계정과 용량을 확인한 뒤 전송해요."
                false -> if (canRead) "보관한 파일을 열 수 있습니다. 새 백업은 요금제와 남은 공간을 확인하세요."
                    else "백업 설정과 요금제 상태를 확인하세요."
                null -> "현재 계정의 백업 권한을 다시 확인해 주세요."
            },
            style = MaterialTheme.typography.bodyMedium, color = Muted,
        )
        ActionButton(
            if (mayUpload == true) "백업할 파일 선택" else "원본 백업 상태 확인",
            { onNavigate(CloudRoute.BACKUP) },
            Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("cloud-route-BACKUP"),
            filled = mayUpload == true,
        )
        TextAction("폴더별 자동 백업", { onNavigate(CloudRoute.AUTO_BACKUP) },
            Modifier.fillMaxWidth().testTag("cloud-route-AUTO_BACKUP"))
        Text("원본 복사만으로는 기기 공간이 늘어나지 않습니다.",
            style = MaterialTheme.typography.bodyMedium, color = Muted)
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
                    ArchiveHeading("기기 사본 검토", Modifier.weight(1f))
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
private fun ArchiveAction(route: CloudRoute, onNavigate: (CloudRoute) -> Unit, modifier: Modifier) {
    ActionButton(route.title, { onNavigate(route) }, modifier.testTag("cloud-route-${route.name}"))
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
        ActionButton("외부 원본 백업 시작", open, Modifier.fillMaxWidth())
    }
}
