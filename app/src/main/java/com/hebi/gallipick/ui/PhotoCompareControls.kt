package com.hebi.gallipick.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.PhotoReviewDecision
import com.hebi.gallipick.domain.PhotoReviewDecision.*
import com.hebi.gallipick.domain.SimilarPhotoGroup

internal val PhotoReviewDecision?.choiceLabel: String
    get() = when (this) {
        KEEP -> "남김"
        DEFER -> "보류"
        CANDIDATE -> "후보"
        null -> "미선택"
    }

internal class PhotoCompareControls(
    val group: SimilarPhotoGroup,
    val draft: PhotoReviewDraft,
    val activeSlot: String,
    val enabled: Boolean,
    val onFocus: (String) -> Unit,
    val onKeep: (MediaItem) -> Unit,
    val onEdit: (MediaItem) -> Unit,
    val thumbnails: @Composable () -> Unit,
)

@Composable
internal fun ReviewPhotoTile(
    item: MediaItem,
    slot: String,
    vertical: Boolean,
    controls: PhotoCompareControls,
    modifier: Modifier,
    height: Dp,
    image: @Composable (Modifier) -> Unit,
) {
    val choice = controls.draft.decisions[item.uri]
    val kept = choice == KEEP
    val position = controls.group.photos.indexOfFirst { it.item.uri == item.uri } + 1
    val side = if (vertical) {
        if (slot == "A") "위쪽" else "아래쪽"
    } else if (slot == "A") "왼쪽" else "오른쪽"
    val label = "$side 사진, ${controls.group.photos.size}장 중 ${position}번째, ${choice.choiceLabel}"
    val shape = RoundedCornerShape(8.dp)
    Column(modifier) {
        Box(
            Modifier.fillMaxWidth().height(height).clip(shape)
                .then(if (kept) Modifier.border(3.dp, Primary, shape) else Modifier)
                .semantics {
                    contentDescription = label
                    selected = slot == controls.activeSlot
                    role = Role.Button
                }
                .plainClick(controls.enabled) { controls.onFocus(slot) },
        ) {
            image(Modifier.fillMaxSize())
            Box(
                Modifier.align(Alignment.TopEnd).size(48.dp).testTag("review-keep-$slot")
                    .semantics { contentDescription = "$side 사진 남김" }
                    .toggleable(value = kept, enabled = controls.enabled, role = Role.Checkbox) {
                        controls.onFocus(slot)
                        controls.onKeep(item)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(28.dp).background(if (kept) Primary else AppSurface, CircleShape)
                        .border(2.dp, if (kept) AppSurface else Muted, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (kept) GalliIcon(Icons.Outlined.Check, null, Modifier.size(20.dp), OnPrimary)
                }
            }
        }
        ReviewPhotoDecision(item, slot, controls, Modifier.fillMaxWidth())
    }
}

@Composable
internal fun ReviewPhotoDecision(
    item: MediaItem,
    slot: String,
    controls: PhotoCompareControls,
    modifier: Modifier,
) {
    val decision = controls.draft.decisions[item.uri]
    val tint = if (decision == KEEP) Primary else Muted
    TextButton(
        enabled = controls.enabled,
        onClick = { controls.onFocus(slot); controls.onEdit(item) },
        modifier = modifier.heightIn(min = 48.dp).testTag("review-choice-$slot").semantics {
            contentDescription = "$slot 사진, ${decision.choiceLabel}, 상태 바꾸기"
        },
    ) {
        val icon = when (decision) {
            KEEP -> Icons.Outlined.Check
            DEFER -> Icons.Outlined.Schedule
            CANDIDATE -> Icons.Outlined.Inbox
            null -> null
        }
        if (icon != null) {
            GalliIcon(icon, null, Modifier.size(20.dp), tint)
            Spacer(Modifier.width(4.dp))
        }
        Text(decision.choiceLabel, color = tint, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun ReviewZoomToolbar(
    linked: Boolean,
    onLinked: (Boolean) -> Unit,
    activeSlot: String,
    onSlot: (String) -> Unit,
    mode: String,
    onMode: (String) -> Unit,
    percent: Int,
    zoomOut: () -> Unit,
    zoomIn: () -> Unit,
    reset: () -> Unit,
    fullscreen: () -> Unit,
    photos: @Composable () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        GalliIcon(Icons.Outlined.Link, null, Modifier.size(24.dp))
        Spacer(Modifier.width(8.dp))
        Text("함께 확대", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = linked, onCheckedChange = onLinked, modifier = Modifier.semantics {
            contentDescription = "A/B 확대 동기화"
        })
        IconAction("A/B 화면 맞춤", Icons.Outlined.CenterFocusStrong, onClick = reset)
        IconAction("A/B 전체 화면", Icons.Outlined.Fullscreen, onClick = fullscreen)
    }
    photos()
    if (!linked) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("A", "B").forEach { slot ->
                TextButton(onClick = { onSlot(slot) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    .semantics { contentDescription = "$slot 확대 대상"; selected = activeSlot == slot }) {
                    Text("$slot 개별 조절", color = if (activeSlot == slot) Primary else Muted)
                }
            }
        }
    }
    val zoom: @Composable () -> Unit = {
        IconAction("A/B 축소", Icons.Outlined.ZoomOut, onClick = zoomOut)
        Text("$percent%", style = MaterialTheme.typography.labelLarge)
        IconAction("A/B 확대", Icons.Outlined.ZoomIn, onClick = zoomIn)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Keep the actions in one row whenever all labels and touch targets fit.
        if (maxWidth >= 104.dp + 242.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                zoom()
                ReviewComparisonModes(mode, onMode, Modifier.weight(1f))
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically) { zoom() }
                ReviewComparisonModes(mode, onMode)
            }
        }
    }
}

@Composable
internal fun ReviewComparisonModes(
    mode: String,
    onMode: (String) -> Unit,
    modifier: Modifier = Modifier,
    fullscreen: Boolean = false,
) {
    val prefix = if (fullscreen) "전체 화면 " else ""
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf("side" to "나란히", "vertical" to "위아래", "slider" to "슬라이더").forEach { (value, title) ->
            val active = mode == value
            TextButton(
                onClick = { onMode(value) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics {
                    contentDescription = "$prefix$title 비교 모드"
                    selected = active
                },
                shape = MaterialTheme.shapes.small,
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
                colors = ButtonDefaults.textButtonColors(
                    containerColor = if (active) GalliTone.Safe.colors.container else AppSurface,
                    contentColor = if (active) GalliTone.Safe.colors.onContainer else Muted,
                ),
            ) {
                Text(title, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
