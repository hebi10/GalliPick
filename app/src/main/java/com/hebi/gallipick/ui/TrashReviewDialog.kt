package com.hebi.gallipick.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.storageVolumeLabel

private fun showSingleGroup(restore: Boolean, groupCount: Int, movingCount: Int, keptCount: Int): Boolean =
    !restore && groupCount == 1 && keptCount == 1 && movingCount in 1..2

@Composable
internal fun TrashReviewDialog(
    moving: List<MediaItem>,
    kept: List<MediaItem>,
    restore: Boolean,
    excluded: Int,
    onDismiss: () -> Unit,
    onProceed: () -> Unit,
    groupCount: Int = kept.size,
    onRemove: ((String) -> Unit)? = null,
) {
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = AppSurface) {
            Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                TrashReviewContent(moving, kept, restore, excluded, onDismiss, onProceed,
                    modifier = Modifier.widthIn(max = 760.dp), groupCount = groupCount, onRemove = onRemove)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrashReviewContent(
    moving: List<MediaItem>,
    kept: List<MediaItem>,
    restore: Boolean,
    excluded: Int,
    onDismiss: () -> Unit,
    onProceed: () -> Unit,
    modifier: Modifier = Modifier,
    groupCount: Int = kept.size,
    onRemove: ((String) -> Unit)? = null,
) {
    var showKept by remember(moving, kept, restore, groupCount) { mutableStateOf(false) }
    val together = showSingleGroup(restore, groupCount, moving.size, kept.size)
    val showTabs = moving.isNotEmpty() && !restore && kept.isNotEmpty() && !together
    val photos = moving.isNotEmpty() && moving.all { it.kind == MediaKind.PHOTO }
    val target = if (photos) "사진 ${moving.size}장" else "파일 ${moving.size}개"
    val size = bytesLabel(duplicateBytes(moving))
    val proceedLabel = if (restore) "복원 요청" else "휴지통 이동 요청"
    val proceedIcon = if (restore) Icons.Outlined.Restore else Icons.Outlined.DeleteOutline
    val proceedTone = GalliTone.Destructive.takeUnless { restore }
    val displayed = when {
        together -> moving + kept
        showKept && showTabs -> kept
        else -> moving
    }
    BoxWithConstraints(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val compact = maxHeight < 400.dp * fontScale
        val wide = maxWidth >= 420.dp * fontScale
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconAction("확인창 닫기", Icons.AutoMirrored.Outlined.ArrowBack, onClick = onDismiss)
                if (!compact || wide) GalliBrandMark(Modifier.size(30.dp))
                Text(if (restore) "복원할 파일 확인" else "휴지통 이동 확인", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
            }
            if (showTabs) PrimaryTabRow(selectedTabIndex = if (showKept) 1 else 0) {
                Tab(!showKept, { showKept = false }, text = { Text("이동 ${moving.size}개") })
                Tab(showKept, { showKept = true }, text = { Text("남김 ${kept.size}개") })
            }
            val listDescription = when {
                showKept && showTabs -> "남길 파일 확인 목록"
                restore -> "복원할 파일 확인 목록"
                else -> "이동할 파일 확인 목록"
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().semantics { contentDescription = listDescription },
                contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item("summary") {
                    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (moving.isEmpty()) {
                            Text(if (restore) "복원할 파일이 없어요." else "이동할 파일이 없어요.",
                                style = MaterialTheme.typography.titleLarge)
                        } else {
                            Text(if (restore) "$target 복원할까요?" else "$target 옮길까요?",
                                style = MaterialTheme.typography.headlineMedium)
                            Text(if (restore) "원래 위치로 복원 · $size" else "휴지통으로 이동 · $size",
                                style = MaterialTheme.typography.bodyLarge, color = Muted)
                            if (together) {
                                Text(if (photos && kept.first().kind == MediaKind.PHOTO) "남길 사진 1장 · 이동할 사진 ${moving.size}장"
                                    else "남길 파일 1개 · 이동할 파일 ${moving.size}개",
                                    style = MaterialTheme.typography.bodyMedium)
                            } else if (showTabs) {
                                Text("검토한 묶음 ${groupCount}개", style = MaterialTheme.typography.titleSmall)
                            }
                            if (!restore && kept.isNotEmpty()) {
                                Text("남김 확인 ${kept.size}개 · 이동 요청 ${moving.size}개 · 제외 ${excluded}개",
                                    style = MaterialTheme.typography.bodySmall, color = Muted)
                            }
                            if (showKept && showTabs) {
                                Text("이 묶음에 남을 파일이에요. 선택하지 않은 파일도 그대로 남아요.",
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        if (excluded > 0) Text("변경되었거나 보호된 ${excluded}개는 제외했어요.",
                            color = Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                items(displayed, key = { it.uri }) { file ->
                    val keeping = if (together) file.uri == kept.first().uri else showKept && showTabs
                    TrashReviewFile(file, keeping, restore, compact, onRemove)
                }
                if (moving.isNotEmpty()) item("approval") {
                    Text(if (restore) "다음 화면에서 Android가 복원 여부를 다시 물어요."
                        else "다음 화면에서 Android가 다시 확인해요. 여유 공간은 바로 늘지 않을 수 있어요.",
                        color = Muted, style = MaterialTheme.typography.bodyMedium)
                }
            }
            val footer = Modifier.fillMaxWidth().padding(vertical = if (compact) 4.dp else 8.dp)
            if (wide && moving.isNotEmpty()) {
                Row(footer, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextAction("돌아가기", onDismiss, Modifier.weight(1f))
                    ActionButton(proceedLabel, onProceed, Modifier.weight(1f).heightIn(min = 52.dp),
                        filled = true, icon = proceedIcon, tone = proceedTone)
                }
            } else {
                Column(footer) {
                    if (moving.isNotEmpty()) {
                        ActionButton(proceedLabel, onProceed, Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            filled = true, icon = proceedIcon, tone = proceedTone)
                    }
                    TextAction("돌아가기", onDismiss, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun TrashReviewFile(
    file: MediaItem,
    keeping: Boolean,
    restore: Boolean,
    compact: Boolean,
    onRemove: ((String) -> Unit)?,
) {
    val path = file.relativePath.trim('/').ifBlank { "기본 폴더" }
    val safe = GalliTone.Safe.colors
    Surface(color = if (keeping) safe.container else AppSurface,
        shape = RoundedCornerShape(GalliUiMetrics.cardCorner)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = if (keeping) 8.dp else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!compact) MediaThumbnail(file, Modifier.size(64.dp), contentDescription = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (keeping) GalliIcon(Icons.Outlined.VerifiedUser, null, Modifier.size(18.dp), tint = safe.onContainer)
                    Text(when {
                        keeping -> "남길 파일 · 유지"
                        restore -> "복원 대상"
                        else -> "휴지통 이동 대상"
                    }, style = MaterialTheme.typography.labelMedium, color = if (keeping) safe.onContainer else Muted)
                }
                Text(file.displayName, style = MaterialTheme.typography.bodyMedium, color = if (keeping) safe.onContainer else Ink)
                Text("$path · ${bytesLabel(file.sizeBytes)}", style = MaterialTheme.typography.titleSmall,
                    color = if (keeping) safe.onContainer else Ink)
                Text(storageVolumeLabel(file.volume), style = MaterialTheme.typography.bodySmall,
                    color = if (keeping) safe.onContainer else Muted)
            }
            if (!keeping && !restore && onRemove != null) {
                IconAction("$path · ${file.displayName} 이동 목록에서 빼기", Icons.Outlined.RemoveCircleOutline) {
                    onRemove(file.uri)
                }
            }
        }
    }
}
