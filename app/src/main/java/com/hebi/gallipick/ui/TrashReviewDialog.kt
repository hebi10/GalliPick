package com.hebi.gallipick.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hebi.gallipick.domain.MediaItem

@Composable
internal fun TrashReviewDialog(moving: List<MediaItem>, kept: List<MediaItem>, restore: Boolean, excluded: Int, onDismiss: () -> Unit, onProceed: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), contentAlignment = Alignment.Center) {
            val rows = minOf(maxOf(moving.size, kept.size, 1), 4)
            val baseHeight = if (!restore && kept.isNotEmpty()) 278.dp else 242.dp
            val desiredHeight = (baseHeight + (rows * 104).dp) * LocalDensity.current.fontScale.coerceIn(1f, 1.6f)
            val dialogHeight = desiredHeight.coerceAtMost(maxHeight)
            Surface(Modifier.widthIn(max = 760.dp).fillMaxWidth().height(dialogHeight),
                shape = RoundedCornerShape(GalliUiMetrics.dialogCorner), color = AppSurface, border = BorderStroke(1.dp, Line)) {
                TrashReviewContent(moving, kept, restore, excluded, onDismiss, onProceed)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrashReviewContent(moving: List<MediaItem>, kept: List<MediaItem>, restore: Boolean, excluded: Int, onDismiss: () -> Unit, onProceed: () -> Unit, modifier: Modifier = Modifier) {
    var showKept by remember { mutableStateOf(false) }
    val showTabs = !restore && kept.isNotEmpty()
    val reviewSummary = "${if (restore) "복원 대상" else "기기 휴지통 이동 대상"} ${moving.size}개 · ${bytesLabel(duplicateBytes(moving))}"
    val proceedLabel = if (restore) "복원 요청" else "휴지통 이동 요청"
    val proceedIcon = if (restore) Icons.Outlined.Restore else Icons.Outlined.DeleteOutline
    val proceedTone = GalliTone.Destructive.takeUnless { restore }
    BoxWithConstraints(modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val showSummaryInFooter = maxHeight >= 360.dp * fontScale
        val stacked = maxWidth < 420.dp * fontScale
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (restore) "복원할 파일 확인" else "휴지통 이동 확인", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconAction("확인창 닫기", Icons.Outlined.Close, onClick = onDismiss)
            }
            if (showTabs) PrimaryTabRow(selectedTabIndex = if (showKept) 1 else 0) {
                Tab(!showKept, { showKept = false }, text = { Text("이동 ${moving.size}개") })
                Tab(showKept, { showKept = true }, text = { Text("남김 ${kept.size}묶음") })
            }
            val displayed = if (showKept && showTabs) kept else moving
            LazyColumn(Modifier.weight(1f).fillMaxWidth().semantics { contentDescription = if (showKept && showTabs) "남길 파일 확인 목록" else "이동할 파일 확인 목록" },
                contentPadding = PaddingValues(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item("summary") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (showKept && showTabs) {
                            Text("각 묶음에서 확인한 남길 사본입니다. 선택하지 않은 다른 파일도 그대로 남습니다.",
                                style = MaterialTheme.typography.bodyMedium)
                        } else if (!showSummaryInFooter) {
                            Text(reviewSummary, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (excluded > 0) Text("변경되었거나 보호된 ${excluded}개는 제외했습니다.", color = Muted, style = MaterialTheme.typography.bodySmall)
                        Text(if (restore) "다음 단계에서 Android 확인 후 원래 위치로 복원을 요청합니다."
                            else "Android 확인 후 기기 파일이 휴지통으로 이동합니다. 즉시 여유 공간이 늘어나지는 않을 수 있습니다.",
                            color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                items(displayed, key = { it.uri }) { file ->
                    Row(
                        Modifier.fillMaxWidth().border(1.dp, Line, RoundedCornerShape(GalliUiMetrics.cardCorner)).padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        MediaThumbnail(file, Modifier.size(64.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                if (showKept && showTabs) "남길 파일 · 유지" else if (restore) "복원 대상" else "휴지통 이동 대상",
                                style = MaterialTheme.typography.labelMedium,
                                color = when {
                                    showKept && showTabs -> GalliTone.Safe.colors.accent
                                    restore -> Ink
                                    else -> GalliTone.Destructive.colors.accent
                                },
                            )
                            Text(file.displayName, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${if (file.kind == com.hebi.gallipick.domain.MediaKind.VIDEO) "동영상" else "사진"} · ${bytesLabel(file.sizeBytes)}",
                                style = MaterialTheme.typography.bodySmall, color = Muted,
                            )
                            Text(file.relativePath.ifBlank { "기본 폴더" },
                                style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if (showSummaryInFooter) {
                Text(reviewSummary, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium)
            }
            val footerModifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
            if (stacked) {
                Column(footerModifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("취소", onDismiss, Modifier.fillMaxWidth())
                    ActionButton(proceedLabel, onProceed, Modifier.fillMaxWidth(), filled = true, icon = proceedIcon, tone = proceedTone)
                }
            } else {
                Row(footerModifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("취소", onDismiss, Modifier.weight(1f))
                    ActionButton(proceedLabel, onProceed, Modifier.weight(1f), filled = true, icon = proceedIcon, tone = proceedTone)
                }
            }
        }
    }
}
